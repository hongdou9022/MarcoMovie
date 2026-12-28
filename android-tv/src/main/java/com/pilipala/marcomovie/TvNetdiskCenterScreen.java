// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full-screen standalone Android TV Netdisk & Config Center page.
 *
 * <p>Replaces the legacy modal popup on Android TV while preserving 100% of existing netdisk QR
 * logins, credential sync, priority sorting, AList/CatPaw management, and embedded subscription
 * Config Center capabilities. Adds a dedicated entry to {@link TvNetdiskFileBrowserScreen} for
 * browsing and playing files in logged-in drives, plus first-class compatibility with source-level
 * netdisk enablement toggles ({@code pankaiguan}, {@code LoginShow}, and embedded enable cards).
 */
final class TvNetdiskCenterScreen {
    static final String PAGE_FOCUS_TAG = "tv-netdisk-center";

    private interface EmbedCategoryLoader {
        void load(String catId, String folderTitle);
    }

    private final MainActivity a;
    private int screenTicket;
    private WeakReference<View> savedFocusRef;
    private Runnable liveRefreshHook;

    private TvNetdiskCenterScreen(MainActivity activity) {
        this.a = activity;
    }

    static void open(MainActivity a) {
        if (a == null || a.isFinishing()) return;
        if (a.current != null
                && a.body != null
                && a.body.findViewWithTag("account-panel") != null) {
            new TvNetdiskCenterScreen(a).render();
            return;
        }
        MainActivity.Screen page =
                new MainActivity.Screen(() -> new TvNetdiskCenterScreen(a).render());
        page.focus = "account-drive:quark";
        a.open(page, true);
    }

    /**
     * Finds an explicit source-level netdisk enable/switch card (e.g. "启用网盘" / "网盘开关" /
     * {@code pankaiguan}) from the currently loaded Config Center items.
     */
    static Cms.Video findSourceNetdiskEnableCard(List<Cms.Video> items) {
        if (items == null || items.isEmpty()) return null;
        for (Cms.Video item : items) {
            if (AccountPanel.isSourceNetdiskEnableCard(item)) {
                return item;
            }
        }
        return null;
    }

    private void render() {
        a.renderPage("", "");
        screenTicket = a.generation;
        if (a.body != null) {
            a.body.setPadding(a.dp(44), a.dp(22), a.dp(44), a.dp(44));
            a.body.setClipChildren(false);
            a.body.setClipToPadding(false);
        }

        a.worker.execute(
                () -> {
                    try {
                        a.ensureProxy(a.config);
                        TvLanConfigBridge.arm(
                                a.getApplication(),
                                a.config,
                                CspEngine::proxy,
                                ProxyAddress.port,
                                TvLanConfigBridge.DEFAULT_ARM_MS);
                    } catch (Throwable ignored) {
                    }
                });

        final List<Cms.Site> allConfigCenters = AccountPanel.findAllConfigCenterSites(a);
        final Cms.Site[] activeSiteRef =
                new Cms.Site[] {allConfigCenters.isEmpty() ? null : allConfigCenters.get(0)};

        int availW = Math.max(a.dp(640), a.windowWidth() - a.dp(88));
        int gridColumns = Math.max(2, Math.min(4, availW / a.dp(230)));

        // 1. Top Full-Screen Header Bar
        LinearLayout headRow = a.row();
        headRow.setTag("account-panel");
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setClipChildren(false);
        headRow.setClipToPadding(false);
        headRow.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        Button backBtn =
                makeHeaderPill(
                        "返回", "account-close", 0x1effffff, MainActivity.WHITE, a::onBackPressed);
        TvUiIcon.attach(a, backBtn, TvUiIcon.Kind.CHEVRON_LEFT, 12, 5);
        headRow.addView(backBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));

        LinearLayout titleCol = a.vertical();
        TextView heading = a.text("网盘中心", 26f, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(heading);

        final TextView note = a.text("", 12.5f, 0xb2ebebf5);
        note.setSingleLine(true);
        note.setEllipsize(TextUtils.TruncateAt.END);
        note.setPadding(0, a.dp(2), 0, 0);
        titleCol.addView(note);

        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.leftMargin = a.dp(18);
        titleLp.rightMargin = a.dp(12);
        headRow.addView(titleCol, titleLp);

        // Prominent File Manager Subpage Entry Pill
        final Button fileBrowserBtn =
                makeHeaderPill(
                        "网盘文件管理",
                        "account-open-file-browser",
                        0x3a0a84ff,
                        0xffd8eeff,
                        () -> TvNetdiskFileBrowserScreen.open(a, ""));
        TvUiIcon.attach(a, fileBrowserBtn, TvUiIcon.Kind.FOLDER, 13, 6);
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        fbLp.rightMargin = a.dp(10);
        headRow.addView(fileBrowserBtn, fbLp);

        if (!a.privateMode) {
            final Button wechatQrBtn =
                    makeHeaderPill(
                            "微信扫码",
                            "account-wechat-qr-config",
                            0x2e30d158,
                            0xff6ee7b7,
                            () -> TvRemoteConfigDialog.show(a, "netdisk", a::refresh));
            wechatQrBtn.setPadding(a.dp(12), 0, a.dp(12), 0);
            LinearLayout.LayoutParams wxLp = new LinearLayout.LayoutParams(-2, a.dp(38));
            wxLp.rightMargin = a.dp(10);
            headRow.addView(wechatQrBtn, wxLp);
        }

        // Storage permission badge pill (fast non-blocking check on UI thread; probe FUSE
        // asynchronously)
        final boolean fastPermOk =
                a.hasFullStoragePermission()
                        || (Build.VERSION.SDK_INT < 30
                                && (Build.VERSION.SDK_INT < 23
                                        || a.checkSelfPermission(
                                                        android.Manifest.permission
                                                                .WRITE_EXTERNAL_STORAGE)
                                                == android.content.pm.PackageManager
                                                        .PERMISSION_GRANTED));
        final Button permBtn =
                makeHeaderPill(
                        fastPermOk ? "存储权限已就绪" : "未开启存储权限 · 去授权",
                        "account-storage-permission",
                        fastPermOk ? 0x2e30d158 : 0x38ff453a,
                        fastPermOk ? 0xff4ade80 : 0xffff8a80,
                        () -> {
                            if (Build.VERSION.SDK_INT >= 30) {
                                a.openTvStoragePermissionSettings();
                            } else {
                                a.requestRuntimeStoragePermission(() -> open(a));
                            }
                        });
        TvUiIcon.attach(
                a, permBtn, fastPermOk ? TvUiIcon.Kind.CHECK : TvUiIcon.Kind.WARNING, 12, 5);
        headRow.addView(permBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));
        if (!fastPermOk && Build.VERSION.SDK_INT >= 30) {
            a.worker.execute(
                    () -> {
                        final boolean legacyOk = a.hasLegacyStorageWritePermission();
                        if (legacyOk) {
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing() || a.generation != screenTicket) return;
                                        permBtn.setText("存储权限已就绪");
                                        AccountPanel.styleTvCompatPill(
                                                a, permBtn, 0x2e30d158, 0xff4ade80);
                                        TvUiIcon.attach(a, permBtn, TvUiIcon.Kind.CHECK, 12, 5);
                                    });
                        }
                    });
        }
        a.body.addView(headRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(a.body, 14);

        final Map<String, Button> driveButtons = new LinkedHashMap<>();
        final Button[] syncAllBtnRef = new Button[1];
        final Runnable[] refreshDriveStatesRef = new Runnable[1];
        final Runnable[] reloadEmbeddedConfigRef = new Runnable[1];
        final List<Cms.Video> currentEmbedVideos = new ArrayList<>();

        // 2. Section 1: Core Netdisk Accounts Grid
        a.body.addView(
                buildSectionHeader("核心网盘账号区", "点击已登录网盘可直接浏览播放或管理 · 未登录直接扫码 · 菜单键/长按更多选项"),
                new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout multiSubMergeSlot = a.vertical();
        multiSubMergeSlot.setClipChildren(false);
        multiSubMergeSlot.setClipToPadding(false);
        a.body.addView(multiSubMergeSlot, new LinearLayout.LayoutParams(-1, -2));

        for (int rowIdx = 0; rowIdx < AccountPanel.DRIVES.length; rowIdx += gridColumns) {
            LinearLayout gridRow = a.row();
            gridRow.setWeightSum(gridColumns);
            gridRow.setClipChildren(false);
            gridRow.setClipToPadding(false);
            for (int col = 0; col < gridColumns; col++) {
                int idx = rowIdx + col;
                if (idx >= AccountPanel.DRIVES.length) break;
                final AccountPanel.DriveSpec drive = AccountPanel.DRIVES[idx];
                final Button driveCard = a.button("", "account-drive:" + drive.key, () -> {});
                driveCard.setOnClickListener(
                        v ->
                                onDriveCardClick(
                                        driveCard,
                                        drive,
                                        activeSiteRef[0],
                                        refreshDriveStatesRef,
                                        reloadEmbeddedConfigRef));
                driveCard.setOnLongClickListener(
                        v -> {
                            savedFocusRef = new WeakReference<>(driveCard);
                            showDriveCardMenu(
                                    driveCard,
                                    drive,
                                    activeSiteRef[0],
                                    refreshDriveStatesRef[0],
                                    reloadEmbeddedConfigRef[0]);
                            return true;
                        });
                driveCard.setOnKeyListener(
                        (v, keyCode, event) -> {
                            if (event.getAction() == KeyEvent.ACTION_UP
                                    && keyCode == KeyEvent.KEYCODE_MENU) {
                                savedFocusRef = new WeakReference<>(driveCard);
                                showDriveCardMenu(
                                        driveCard,
                                        drive,
                                        activeSiteRef[0],
                                        refreshDriveStatesRef[0],
                                        reloadEmbeddedConfigRef[0]);
                                return true;
                            }
                            return false;
                        });
                UiCompat.setDefaultFocusHighlightEnabled(driveCard, false);
                driveCard.setSingleLine(false);
                driveCard.setMaxLines(2);
                driveCard.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                driveCard.setTextSize(15f);
                TvPageSurface.button(a, driveCard, 15);
                driveCard.setLineSpacing(a.dp(2.5f), 1f);
                driveCard.setPadding(a.dp(15), a.dp(9), a.dp(15), a.dp(9));
                driveCard.setMinHeight(a.dp(68));
                driveCard.setMinimumHeight(a.dp(68));
                driveButtons.put(drive.key, driveCard);
                LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (col + 1 < gridColumns) dLp.rightMargin = a.dp(11);
                dLp.bottomMargin = a.dp(9);
                gridRow.addView(driveCard, dLp);
            }
            a.body.addView(gridRow, new LinearLayout.LayoutParams(-1, -2));
        }

        final boolean[] refreshQueued = {false};
        final Runnable applyDriveStatesNow =
                () -> {
                    refreshQueued[0] = false;
                    if (a.isFinishing() || a.generation != screenTicket) return;
                    Cms.Site cs = activeSiteRef[0];
                    int browseableCount =
                            TvNetdiskFileBrowserScreen.collectAvailableDrives(a).size();
                    fileBrowserBtn.setText(
                            browseableCount > 0 ? ("网盘文件管理 (" + browseableCount + ")") : "网盘文件管理");
                    note.setText(
                            cs != null
                                    ? ("同步全部源需先确认 · 配置中心 ["
                                            + SourcePicker.siteGroup(cs)
                                            + "] "
                                            + cs.name
                                            + " · 按菜单键/长按可填 Cookie、浏览文件或启停网盘")
                                    : "点击网盘扫码登录，登录后可进入「网盘文件管理」浏览并播放资源");

                    boolean needsSync =
                            NetdiskCookieSync.hasSitesNeedingSyncConfirmation(a, a.config);
                    if (syncAllBtnRef[0] != null) {
                        syncAllBtnRef[0].setText(needsSync ? "同步到全部源 · 待同步" : "同步到全部源");
                    }

                    boolean ucWebLogged = AccountPanel.isDriveLoggedIn(a, "uc");
                    boolean ucTvLogged = AccountPanel.isDriveLoggedIn(a, "uc_tv");
                    for (AccountPanel.DriveSpec drive : AccountPanel.DRIVES) {
                        Button btn = driveButtons.get(drive.key);
                        if (btn == null) continue;
                        boolean loggedIn = AccountPanel.isDriveLoggedIn(a, drive.key);
                        boolean inVault = NetdiskCookieSync.hasVaultCredential(a, drive.key);
                        boolean srcEnabled = AccountPanel.isDriveEnabled(a, drive.key);
                        String titleLine =
                                drive.providerName.equals(drive.tvAlias)
                                        ? drive.providerName
                                        : (drive.providerName + " · " + drive.tvAlias);
                        String stateBadge;
                        if ("uc".equals(drive.key)) {
                            if (inVault) {
                                stateBadge =
                                        ucTvLogged ? "已入库 · 双端加速 · 可浏览播放" : "已入库 · 可浏览播放 / 扫②加速";
                            } else if (loggedIn) {
                                stateBadge = "当前源已登录 · 可浏览播放";
                            } else {
                                stateBadge = "未登录 · 点击扫码①登录";
                            }
                        } else if ("uc_tv".equals(drive.key)) {
                            stateBadge =
                                    loggedIn
                                            ? (ucWebLogged ? "已入库 · 双端加速已就绪" : "已入库 · 请同时扫①优汐")
                                            : "未配置 · 点击扫码②加速";
                        } else if (inVault) {
                            stateBadge =
                                    TvNetdiskDriveClient.supportsDirectBrowse(drive.key)
                                            ? "已入库 · 可浏览播放与全源同步"
                                            : "已入库 · 可同步全源";
                        } else if (loggedIn) {
                            stateBadge =
                                    TvNetdiskDriveClient.supportsDirectBrowse(drive.key)
                                            ? "当前源已登录 · 可浏览播放"
                                            : "当前源已登录 · 点「同步到全部源」";
                        } else {
                            stateBadge = "未登录 · 点击扫码登录";
                        }
                        if (loggedIn && srcEnabled) {
                            stateBadge = stateBadge + " · 源内已启用";
                        }
                        android.text.SpannableString label =
                                new android.text.SpannableString(titleLine + "\n" + stateBadge);
                        label.setSpan(
                                new android.text.style.StyleSpan(Typeface.BOLD),
                                0,
                                titleLine.length(),
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        label.setSpan(
                                new android.text.style.RelativeSizeSpan(.76f),
                                titleLine.length() + 1,
                                label.length(),
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        btn.setText(label);
                        btn.setSelected(loggedIn);
                    }
                };
        refreshDriveStatesRef[0] =
                () -> {
                    if (refreshQueued[0]) return;
                    refreshQueued[0] = true;
                    a.ui.post(applyDriveStatesNow);
                };
        applyDriveStatesNow.run();

        // 3. Section 2: Global Tools + Source Netdisk Enable Compatibility
        a.gap(a.body, 8);
        a.body.addView(
                buildSectionHeader("全局工具与源内网盘启用区", "多源凭据同步、源内网盘开关与线路优先级排序"),
                new LinearLayout.LayoutParams(-1, -2));

        List<String> toolLabels = new ArrayList<>();
        List<String> toolActions = new ArrayList<>();
        toolLabels.add("同步到全部源");
        toolActions.add("syncAllSources");
        if (activeSiteRef[0] != null) {
            toolLabels.add("源内网盘启用开关");
            toolActions.add("enableNetdiskToggle");
        }
        toolLabels.add("Cookie 凭据");
        toolActions.add("pushCkShow");
        toolLabels.add("网盘优先顺序");
        toolActions.add("panSortShow");
        toolLabels.add("网盘搜索顺序");
        toolActions.add("panSourceSortShow");
        toolLabels.add("盘搜配置");
        toolActions.add("panSearchConfig");

        LinearLayout actRow = a.row();
        actRow.setClipChildren(false);
        actRow.setClipToPadding(false);
        actRow.setWeightSum(toolLabels.size());
        for (int c = 0; c < toolLabels.size(); c++) {
            final String action = toolActions.get(c);
            final boolean highlightTool =
                    "enableNetdiskToggle".equals(action) || "syncAllSources".equals(action);
            final Button item = a.button(toolLabels.get(c), "account-action:" + action, () -> {});
            if ("syncAllSources".equals(action)) {
                syncAllBtnRef[0] = item;
            }
            item.setOnClickListener(
                    v -> {
                        savedFocusRef = new WeakReference<>(item);
                        a.ensureStoragePermissionForNetdisk(
                                () -> {
                                    if ("syncAllSources".equals(action)) {
                                        AccountPanel.requestSyncAllSources(a);
                                        return;
                                    }
                                    if ("enableNetdiskToggle".equals(action)) {
                                        openSourceNetdiskEnablement(
                                                activeSiteRef[0], currentEmbedVideos);
                                        return;
                                    }
                                    if ("panSearchConfig".equals(action)) {
                                        PanSearchHub.showConfigDialog(a, null);
                                        return;
                                    }
                                    if ("panSortShow".equals(action)) {
                                        showDrivePriorityDialog(activeSiteRef[0]);
                                        return;
                                    }
                                    if ("panSourceSortShow".equals(action)) {
                                        showPanSearchOrderDialog(activeSiteRef[0]);
                                        return;
                                    }
                                    PluginDialogStyler.clearDirectDriveForward();
                                    PluginDialogStyler.watch(a);
                                    new SettingsScreen(a).accountAction(action, activeSiteRef[0]);
                                });
                    });
            UiCompat.setDefaultFocusHighlightEnabled(item, false);
            item.setMinWidth(0);
            item.setMinimumWidth(0);
            item.setSingleLine(true);
            item.setEllipsize(TextUtils.TruncateAt.END);
            item.setTextSize(13f);
            item.setPadding(a.dp(10), 0, a.dp(10), 0);
            final int normalBg = highlightTool ? 0x2a0a84ff : 0x1effffff;
            final int normalFg = highlightTool ? 0xffd8eeff : MainActivity.WHITE;
            item.setBackground(a.bg(normalBg, 14));
            item.setTextColor(normalFg);
            item.setOnFocusChangeListener(
                    (v, f) ->
                            FocusMotion.style(
                                    a,
                                    item,
                                    f,
                                    normalBg,
                                    MainActivity.WHITE,
                                    14,
                                    normalFg,
                                    MainActivity.DARK,
                                    false,
                                    1.015f));
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, a.dp(44), 1f);
            if (c + 1 < toolLabels.size()) aLp.rightMargin = a.dp(10);
            aLp.bottomMargin = a.dp(10);
            actRow.addView(item, aLp);
        }
        a.body.addView(actRow, new LinearLayout.LayoutParams(-1, -2));

        // 4. Section 3: Embedded Auto-Compatible Subscription Source Config Center + AList + CatPaw
        a.gap(a.body, 6);
        a.body.addView(
                buildSectionHeader("订阅源配置扩展区", "完整兼容源内网盘启用开关、扩展菜单、AList 挂载与本机配置"),
                new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout configEmbedBox = a.vertical();
        configEmbedBox.setTag("account-config-center-embed");
        configEmbedBox.setClipChildren(false);
        configEmbedBox.setClipToPadding(false);
        if (activeSiteRef[0] != null) {
            a.body.addView(configEmbedBox, new LinearLayout.LayoutParams(-1, -2));
        }

        final int[] embedReqGen = new int[] {0};
        final List<Cms.Category> cachedCategories = new ArrayList<>();
        final boolean[] homeReturnedVideos = new boolean[] {false};
        final String[] activeCatId = new String[] {""};
        final List<String[]> folderStack = new ArrayList<>();

        final Runnable[] renderEmbedCardsRef = new Runnable[1];
        final Runnable[] renderCenterTabsRef = new Runnable[1];
        final TextView embedStatusTv = a.text("", 12.5f, MainActivity.MUTED);
        final LinearLayout centerTabsRow = a.row();
        centerTabsRow.setClipChildren(false);
        final LinearLayout embedCatsRow = a.row();
        embedCatsRow.setClipChildren(false);
        final LinearLayout embedGridHost = a.vertical();
        embedGridHost.setClipChildren(false);

        final EmbedCategoryLoader loadEmbedCategory =
                (catId, folderTitle) -> {
                    final Cms.Site cs = activeSiteRef[0];
                    if (cs == null) return;
                    final int req = ++embedReqGen[0];
                    embedStatusTv.setText(
                            folderTitle != null && !folderTitle.isEmpty()
                                    ? ("正在加载 " + folderTitle + "…")
                                    : "正在读取订阅源配置中心…");
                    embedStatusTv.setVisibility(View.VISIBLE);
                    a.worker.execute(
                            () -> {
                                List<Cms.Category> cats = new ArrayList<>();
                                List<Cms.Video> vids = new ArrayList<>();
                                String err = "";
                                try {
                                    CspEngine.syncAllPluginActivities(a);
                                    SourceEngine eng = a.engine(cs);
                                    if (catId == null || catId.isEmpty()) {
                                        String homeRaw = eng.home();
                                        if (homeRaw != null && !homeRaw.trim().isEmpty()) {
                                            List<Cms.Category> parsedCats = Cms.categories(homeRaw);
                                            if (parsedCats != null) cats.addAll(parsedCats);
                                            Cms.Listing homeList = Cms.listing(homeRaw);
                                            if (homeList != null && homeList.videos != null) {
                                                vids.addAll(homeList.videos);
                                            }
                                        }
                                        if (vids.isEmpty()) {
                                            try {
                                                String hvRaw = eng.homeVideos();
                                                if (hvRaw != null && !hvRaw.trim().isEmpty()) {
                                                    Cms.Listing hv = Cms.listing(hvRaw);
                                                    if (hv != null && hv.videos != null) {
                                                        vids.addAll(hv.videos);
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        if (vids.isEmpty() && !cats.isEmpty()) {
                                            String firstRaw = eng.category(cats.get(0).id, 1);
                                            if (firstRaw != null && !firstRaw.trim().isEmpty()) {
                                                Cms.Listing first = Cms.listing(firstRaw);
                                                if (first != null && first.videos != null) {
                                                    vids.addAll(first.videos);
                                                }
                                            }
                                        }
                                    } else {
                                        String catRaw = eng.category(catId, 1);
                                        if (catRaw != null && !catRaw.trim().isEmpty()) {
                                            Cms.Listing listing = Cms.listing(catRaw);
                                            if (listing != null && listing.videos != null) {
                                                vids.addAll(listing.videos);
                                            }
                                        }
                                    }
                                } catch (Throwable t) {
                                    err = a.message(t);
                                }
                                final String finalErr = err;
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || a.generation != screenTicket
                                                    || req != embedReqGen[0]) {
                                                return;
                                            }
                                            if (catId == null || catId.isEmpty()) {
                                                cachedCategories.clear();
                                                cachedCategories.addAll(cats);
                                                homeReturnedVideos[0] = !vids.isEmpty();
                                                activeCatId[0] =
                                                        vids.isEmpty() && !cats.isEmpty()
                                                                ? cats.get(0).id
                                                                : "";
                                            }
                                            currentEmbedVideos.clear();
                                            for (Cms.Video item : vids) {
                                                if (item != null) {
                                                    currentEmbedVideos.add(item);
                                                }
                                            }
                                            if (AccountPanel.findConfigCenterSite(a) == cs) {
                                                AccountPanel.harvestConfigCenterVideos(a, vids);
                                            }
                                            if (refreshDriveStatesRef[0] != null) {
                                                refreshDriveStatesRef[0].run();
                                            }
                                            if (!finalErr.isEmpty() && vids.isEmpty()) {
                                                embedStatusTv.setText("配置中心加载失败：" + finalErr);
                                                embedStatusTv.setVisibility(View.VISIBLE);
                                            } else {
                                                embedStatusTv.setVisibility(View.GONE);
                                            }
                                            if (renderEmbedCardsRef[0] != null) {
                                                renderEmbedCardsRef[0].run();
                                            }
                                        });
                            });
                };

        reloadEmbeddedConfigRef[0] =
                () -> {
                    if (activeSiteRef[0] == null) return;
                    if (!folderStack.isEmpty()) {
                        String[] top = folderStack.get(folderStack.size() - 1);
                        loadEmbedCategory.load(top[0], top[1]);
                    } else {
                        loadEmbedCategory.load(activeCatId[0], "");
                    }
                };

        renderEmbedCardsRef[0] =
                () -> {
                    embedCatsRow.removeAllViews();
                    if (!folderStack.isEmpty()) {
                        Button backFolder =
                                a.button(
                                        "返回上级",
                                        "account-embed-back",
                                        () -> {
                                            folderStack.remove(folderStack.size() - 1);
                                            reloadEmbeddedConfigRef[0].run();
                                        });
                        TvUiIcon.attach(a, backFolder, TvUiIcon.Kind.CHEVRON_LEFT, 11, 5);
                        AccountPanel.styleTvCompatPill(a, backFolder, 0x285ac8fa, 0xffd8f3ff);
                        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, a.dp(34));
                        blp.rightMargin = a.dp(8);
                        embedCatsRow.addView(backFolder, blp);
                    }
                    if (!cachedCategories.isEmpty()) {
                        if (homeReturnedVideos[0]) {
                            boolean homeSel = folderStack.isEmpty() && activeCatId[0].isEmpty();
                            Button homePill =
                                    a.button(
                                            "全部功能",
                                            "account-embed-cat:home",
                                            () -> {
                                                folderStack.clear();
                                                activeCatId[0] = "";
                                                loadEmbedCategory.load("", "");
                                            });
                            AccountPanel.styleTvCompatPill(
                                    a,
                                    homePill,
                                    homeSel ? 0x385ac8fa : 0x18ffffff,
                                    homeSel ? 0xffffffff : 0xffcfd8e6);
                            LinearLayout.LayoutParams hlp =
                                    new LinearLayout.LayoutParams(-2, a.dp(34));
                            hlp.rightMargin = a.dp(6);
                            embedCatsRow.addView(homePill, hlp);
                        }
                        for (int ci = 0; ci < cachedCategories.size(); ci++) {
                            final Cms.Category cat = cachedCategories.get(ci);
                            boolean sel =
                                    folderStack.isEmpty()
                                            && (cat.id.equals(activeCatId[0])
                                                    || (!homeReturnedVideos[0]
                                                            && activeCatId[0].isEmpty()
                                                            && ci == 0));
                            Button pill =
                                    a.button(
                                            cat.name,
                                            "account-embed-cat:" + cat.id,
                                            () -> {
                                                folderStack.clear();
                                                activeCatId[0] = cat.id;
                                                loadEmbedCategory.load(cat.id, cat.name);
                                            });
                            AccountPanel.styleTvCompatPill(
                                    a,
                                    pill,
                                    sel ? 0x385ac8fa : 0x18ffffff,
                                    sel ? 0xffffffff : 0xffcfd8e6);
                            LinearLayout.LayoutParams clp =
                                    new LinearLayout.LayoutParams(-2, a.dp(34));
                            clp.rightMargin = a.dp(6);
                            embedCatsRow.addView(pill, clp);
                        }
                    }

                    embedGridHost.removeAllViews();
                    int embedCols = gridColumns >= 3 ? 3 : 2;
                    int total = currentEmbedVideos.size();
                    for (int i = 0; i < total; i += embedCols) {
                        LinearLayout row = a.row();
                        row.setClipChildren(false);
                        for (int col = 0; col < embedCols; col++) {
                            int idx = i + col;
                            if (idx >= total) {
                                row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
                                continue;
                            }
                            final Cms.Video item = currentEmbedVideos.get(idx);
                            final boolean isFolder = "folder".equalsIgnoreCase(item.tag);
                            String titleLine = item.title == null ? "" : item.title.trim();
                            String rem = item.remarks == null ? "" : item.remarks.trim();
                            String cardLabel = rem.isEmpty() ? titleLine : (titleLine + "\n" + rem);
                            boolean cardLogged =
                                    rem.contains("已登录")
                                            || rem.contains("已绑定")
                                            || rem.contains("已启用")
                                            || rem.contains("VIP")
                                            || titleLine.contains("已登录");
                            boolean isEnableCard = AccountPanel.isSourceNetdiskEnableCard(item);
                            final int cBg =
                                    cardLogged
                                            ? 0x2430d158
                                            : (isEnableCard ? 0x260a84ff : 0x16ffffff);
                            final int cFg =
                                    cardLogged
                                            ? 0xffdcfce7
                                            : (isEnableCard ? 0xffd8eeff : MainActivity.WHITE);
                            final Button actBtn =
                                    a.button(cardLabel, "account-embed-item:" + idx, () -> {});
                            if (isFolder) {
                                TvUiIcon.attach(
                                        a,
                                        actBtn,
                                        TvUiIcon.Kind.FOLDER,
                                        TvUiIcon.Kind.CHEVRON_RIGHT,
                                        12,
                                        6);
                            }
                            actBtn.setOnClickListener(
                                    v -> {
                                        Cms.Site cs = activeSiteRef[0];
                                        if (cs == null) return;
                                        if (isFolder) {
                                            folderStack.add(new String[] {item.id, item.title});
                                            loadEmbedCategory.load(item.id, item.title);
                                            return;
                                        }
                                        if ((item.action == null || item.action.trim().isEmpty())
                                                && !SourceController.isConfigOrNetdiskActionCard(
                                                        cs, item)
                                                && (!folderStack.isEmpty()
                                                        || SourceController
                                                                .looksLikePersonalNetdiskMediaFile(
                                                                        item.title,
                                                                        item.remarks,
                                                                        item.id))) {
                                            NetdiskQrBubble.dismissActive(false);
                                            a.openListing(cs, item);
                                            return;
                                        }
                                        a.ensureStoragePermissionForNetdisk(
                                                () -> {
                                                    savedFocusRef = new WeakReference<>(actBtn);
                                                    String detectedDrive =
                                                            PluginDialogStyler
                                                                    .detectDriveKeyFromLabel(
                                                                            item.title
                                                                                    + " "
                                                                                    + item.remarks);
                                                    if (AccountPanel.shouldArmQrBubbleForEmbedItem(
                                                            item, detectedDrive)) {
                                                        NetdiskQrBubble.arm(
                                                                a,
                                                                actBtn,
                                                                detectedDrive == null
                                                                        ? ""
                                                                        : detectedDrive,
                                                                item.title,
                                                                cs,
                                                                () -> {
                                                                    if (refreshDriveStatesRef[0]
                                                                            != null) {
                                                                        refreshDriveStatesRef[0]
                                                                                .run();
                                                                    }
                                                                    if (reloadEmbeddedConfigRef[0]
                                                                            != null) {
                                                                        reloadEmbeddedConfigRef[0]
                                                                                .run();
                                                                    }
                                                                });
                                                    } else {
                                                        NetdiskQrBubble.dismissActive(false);
                                                    }
                                                    String actCode =
                                                            item.action != null
                                                                            && !item.action
                                                                                    .trim()
                                                                                    .isEmpty()
                                                                    ? item.action.trim()
                                                                    : (item.id == null
                                                                            ? ""
                                                                            : item.id.trim());
                                                    PluginDialogStyler.clearDirectDriveForward();
                                                    PluginDialogStyler.watch(a);
                                                    SourceController.sourceAction(
                                                            a, cs, actCode, true);
                                                });
                                    });
                            UiCompat.setDefaultFocusHighlightEnabled(actBtn, false);
                            actBtn.setSingleLine(false);
                            actBtn.setMaxLines(2);
                            actBtn.setEllipsize(TextUtils.TruncateAt.END);
                            actBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                            actBtn.setTextSize(13f);
                            actBtn.setLineSpacing(a.dp(2), 1f);
                            actBtn.setPadding(a.dp(13), a.dp(9), a.dp(13), a.dp(9));
                            actBtn.setMinHeight(a.dp(54));
                            actBtn.setMinimumHeight(a.dp(54));
                            actBtn.setBackground(a.bg(cBg, 14));
                            actBtn.setTextColor(cFg);
                            actBtn.setOnFocusChangeListener(
                                    (v, f) ->
                                            FocusMotion.style(
                                                    a,
                                                    actBtn,
                                                    f,
                                                    cBg,
                                                    MainActivity.WHITE,
                                                    14,
                                                    cFg,
                                                    MainActivity.DARK,
                                                    false,
                                                    1.015f));
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                            if (col + 1 < embedCols) lp.rightMargin = a.dp(10);
                            lp.bottomMargin = a.dp(8);
                            row.addView(actBtn, lp);
                        }
                        embedGridHost.addView(row, new LinearLayout.LayoutParams(-1, -2));
                    }
                    boolean showEmbedSection =
                            !currentEmbedVideos.isEmpty()
                                    || !cachedCategories.isEmpty()
                                    || !folderStack.isEmpty()
                                    || allConfigCenters.size() > 1
                                    || embedStatusTv.getVisibility() == View.VISIBLE;
                    configEmbedBox.setVisibility(showEmbedSection ? View.VISIBLE : View.GONE);
                };

        renderCenterTabsRef[0] =
                () -> {
                    centerTabsRow.removeAllViews();
                    if (allConfigCenters.size() <= 1) return;
                    Cms.Site cur = activeSiteRef[0];
                    for (int i = 0; i < allConfigCenters.size(); i++) {
                        final Cms.Site candidate = allConfigCenters.get(i);
                        final boolean isCurrent = cur != null && cur.key.equals(candidate.key);
                        String grp = SourcePicker.siteGroup(candidate);
                        String tabLabel =
                                SourcePicker.DEFAULT_GROUP.equals(grp)
                                        ? candidate.name
                                        : ("[" + grp + "] " + candidate.name);
                        Button tabBtn =
                                a.button(
                                        tabLabel,
                                        "account-center-tab:" + candidate.key,
                                        () -> {
                                            if (activeSiteRef[0] != null
                                                    && activeSiteRef[0].key.equals(candidate.key)) {
                                                return;
                                            }
                                            NetdiskQrBubble.dismissActive(false);
                                            activeSiteRef[0] = candidate;
                                            if (a.prefs != null) {
                                                a.prefs
                                                        .edit()
                                                        .putString(
                                                                Prefs.ACCOUNT_CONFIG_CENTER_KEY,
                                                                candidate.key)
                                                        .apply();
                                            }
                                            folderStack.clear();
                                            cachedCategories.clear();
                                            homeReturnedVideos[0] = false;
                                            activeCatId[0] = "";
                                            refreshDriveStatesRef[0].run();
                                            renderCenterTabsRef[0].run();
                                            loadEmbedCategory.load("", "");
                                        });
                        if (isCurrent) {
                            TvUiIcon.attach(a, tabBtn, TvUiIcon.Kind.CHECK, 11, 5);
                        }
                        AccountPanel.styleTvCompatPill(
                                a,
                                tabBtn,
                                isCurrent ? 0x420a84ff : 0x1affffff,
                                isCurrent ? 0xffffffff : 0xffcfd8e6);
                        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, a.dp(34));
                        tlp.rightMargin = a.dp(8);
                        centerTabsRow.addView(tabBtn, tlp);
                    }
                };

        if (activeSiteRef[0] != null) {
            LinearLayout embedHeader = a.row();
            embedHeader.setGravity(Gravity.CENTER_VERTICAL);
            embedHeader.setClipChildren(false);
            embedHeader.setClipToPadding(false);
            embedHeader.setPadding(a.dp(2), a.dp(4), a.dp(4), a.dp(8));
            TextView embedTitle =
                    a.text(
                            allConfigCenters.size() > 1
                                    ? ("订阅源配置中心 · 已识别 " + allConfigCenters.size() + " 个订阅源")
                                    : "订阅源配置中心 · 全部功能自动兼容",
                            13.5f,
                            0xffd8e4f8);
            embedTitle.setTypeface(null, Typeface.BOLD);
            embedHeader.addView(embedTitle, new LinearLayout.LayoutParams(0, -2, 1f));
            if (allConfigCenters.size() > 1) {
                Button switchCenterBtn =
                        a.button(
                                "切换配置中心 (" + allConfigCenters.size() + ")",
                                "account-action:switch-config-center",
                                () ->
                                        AccountPanel.showConfigCenterSwitcher(
                                                a, allConfigCenters, activeSiteRef[0], null));
                AccountPanel.styleTvCompatPill(a, switchCenterBtn, 0x265ac8fa, 0xffd8f3ff);
                embedHeader.addView(switchCenterBtn, new LinearLayout.LayoutParams(-2, a.dp(34)));
            }
            configEmbedBox.addView(embedHeader, new LinearLayout.LayoutParams(-1, -2));

            if (allConfigCenters.size() > 1) {
                HorizontalScrollView centerScroll = new HorizontalScrollView(a);
                centerScroll.setTag("account-config-center-tabs");
                centerScroll.setHorizontalScrollBarEnabled(false);
                centerScroll.setClipChildren(false);
                centerScroll.setClipToPadding(false);
                centerTabsRow.setClipChildren(false);
                centerTabsRow.setClipToPadding(false);
                centerTabsRow.setPadding(a.dp(4), a.dp(4), a.dp(6), a.dp(4));
                centerScroll.addView(centerTabsRow, new FrameLayout.LayoutParams(-2, -2));
                LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(-1, -2);
                cslp.bottomMargin = a.dp(8);
                configEmbedBox.addView(centerScroll, cslp);
                renderCenterTabsRef[0].run();
            }

            HorizontalScrollView catScroll = new HorizontalScrollView(a);
            catScroll.setHorizontalScrollBarEnabled(false);
            catScroll.setClipChildren(false);
            catScroll.setClipToPadding(false);
            embedCatsRow.setClipChildren(false);
            embedCatsRow.setClipToPadding(false);
            embedCatsRow.setPadding(a.dp(4), a.dp(4), a.dp(6), a.dp(4));
            catScroll.addView(embedCatsRow, new FrameLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(-1, -2);
            csLp.bottomMargin = a.dp(8);
            configEmbedBox.addView(catScroll, csLp);

            embedStatusTv.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(8));
            configEmbedBox.addView(embedStatusTv, new LinearLayout.LayoutParams(-1, -2));
            configEmbedBox.addView(embedGridHost, new LinearLayout.LayoutParams(-1, -2));

            Button refreshEmbedBtn =
                    a.button(
                            "刷新配置中心状态",
                            "account-action:refresh-config-center",
                            () -> {
                                refreshDriveStatesRef[0].run();
                                reloadEmbeddedConfigRef[0].run();
                                a.toast("正在刷新配置中心与登录状态…");
                            });
            TvUiIcon.attach(a, refreshEmbedBtn, TvUiIcon.Kind.REFRESH, 12, 5);
            AccountPanel.styleTvCompatPill(a, refreshEmbedBtn, 0x1effffff, MainActivity.WHITE);
            LinearLayout.LayoutParams ocLp = new LinearLayout.LayoutParams(-1, a.dp(38));
            ocLp.bottomMargin = a.dp(10);
            configEmbedBox.addView(refreshEmbedBtn, ocLp);
        }

        // Bottom Extensions Row (AList + CatPaw)
        LinearLayout extRow = a.row();
        extRow.setClipChildren(false);
        extRow.setClipToPadding(false);

        final Button alistBtn =
                a.button(
                        "挂载 AList 网盘 / 媒体库  ·  " + AlistAccounts.list(a).size() + " 个已挂载",
                        "account-action:alist",
                        () -> AlistAccounts.openManager(a, () -> open(a)));
        TvUiIcon.attach(a, alistBtn, TvUiIcon.Kind.CLOUD, 13, 6);
        AccountPanel.styleTvCompatPill(a, alistBtn, 0x240a84ff, 0xffcce6ff);
        LinearLayout.LayoutParams alistLp = new LinearLayout.LayoutParams(0, a.dp(44), 1f);
        if (CatPawSettings.available(a)) alistLp.rightMargin = a.dp(10);
        extRow.addView(alistBtn, alistLp);

        if (CatPawSettings.available(a)) {
            final Button catItem =
                    a.button(
                            "CatPaw 本机配置", "account-action:catpaw", () -> CatPawSettings.choose(a));
            AccountPanel.styleTvCompatPill(a, catItem, 0x1effffff, MainActivity.WHITE);
            extRow.addView(catItem, new LinearLayout.LayoutParams(0, a.dp(44), 1f));
        }
        a.body.addView(extRow, new LinearLayout.LayoutParams(-1, -2));

        backBtn.setOnClickListener(
                v -> {
                    if (!folderStack.isEmpty()) {
                        folderStack.remove(folderStack.size() - 1);
                        if (reloadEmbeddedConfigRef[0] != null) {
                            reloadEmbeddedConfigRef[0].run();
                        }
                        return;
                    }
                    a.onBackPressed();
                });

        // Register live-refresh callback so QR logins & plugin dialogs refresh states live
        final long[] lastEmbedAutoRefreshAt = {0L};
        liveRefreshHook =
                () -> {
                    if (a.isFinishing() || a.generation != screenTicket) return;
                    if (refreshDriveStatesRef[0] != null) refreshDriveStatesRef[0].run();
                    long now = android.os.SystemClock.uptimeMillis();
                    if (reloadEmbeddedConfigRef[0] != null
                            && activeSiteRef[0] != null
                            && now - lastEmbedAutoRefreshAt[0] >= 900L) {
                        lastEmbedAutoRefreshAt[0] = now;
                        reloadEmbeddedConfigRef[0].run();
                    }
                };
        AccountPanel.setActivePageRefresh(liveRefreshHook);
        a.body.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {}

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        AccountPanel.clearActivePageRefresh(liveRefreshHook);
                        NetdiskQrBubble.dismissActive(false);
                    }
                });

        // Initial focus: immediately focus first drive card on Frame 1 so remote D-pad responds at
        // 0ms
        String initFocusTag = fastPermOk ? "account-drive:quark" : "account-storage-permission";
        View initialFocus = a.body.findViewWithTag(initFocusTag);
        if (initialFocus == null) {
            initialFocus = a.body.findViewWithTag("account-drive:quark");
            initFocusTag = "account-drive:quark";
        }
        if (a.current != null) {
            a.current.focus = initFocusTag;
        }
        if (initialFocus != null) {
            a.tvInitialFocus = initialFocus;
            initialFocus.requestFocus();
        }

        if (activeSiteRef[0] != null) {
            // Defer heavy Config Center spider cold-load until after Frame 1 & initial D-pad
            // readiness
            a.ui.postDelayed(
                    () -> {
                        if (!a.isFinishing() && a.generation == screenTicket) {
                            loadEmbedCategory.load("", "");
                        }
                    },
                    220L);
        }

        // Async probe for multiple unmerged subscriptions saved in ConfigLibrary
        if (a.configStore != null) {
            final Cms.Config snapCfg = a.config;
            a.worker.execute(
                    () -> {
                        try {
                            ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                            List<ConfigLibrary.Entry> mergeable = new ArrayList<>();
                            for (ConfigLibrary.Entry e : lib.entries()) {
                                if (e != null && !SubscriptionManager.isMergedOrigin(e.origin)) {
                                    mergeable.add(e);
                                }
                            }
                            int activeMergedCount =
                                    snapCfg != null && snapCfg.raw != null
                                            ? SubscriptionManager.readMultiSourceMeta(snapCfg.raw)
                                                    .size()
                                            : 0;
                            if (mergeable.size() >= 2 && activeMergedCount < mergeable.size()) {
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || a.generation != screenTicket
                                                    || multiSubMergeSlot.getChildCount() > 0) {
                                                return;
                                            }
                                            Button mergeAllBtn =
                                                    a.button(
                                                            "检测到 "
                                                                    + mergeable.size()
                                                                    + " 个已添加订阅源 · 点击合并显示全部线路与配置中心",
                                                            "account-merge-all-subscriptions",
                                                            () ->
                                                                    SourceController
                                                                            .mergeSavedSubscriptions(
                                                                                    a, mergeable));
                                            TvUiIcon.attach(
                                                    a, mergeAllBtn, TvUiIcon.Kind.BOLT, 13, 6);
                                            AccountPanel.styleTvCompatPill(
                                                    a, mergeAllBtn, 0x300a84ff, 0xffd8eeff);
                                            LinearLayout.LayoutParams mlp =
                                                    new LinearLayout.LayoutParams(-1, a.dp(40));
                                            mlp.bottomMargin = a.dp(10);
                                            multiSubMergeSlot.addView(mergeAllBtn, mlp);
                                        });
                            }
                        } catch (Throwable ignored) {
                        }
                    });
        }
    }

    private void onDriveCardClick(
            Button driveCard,
            AccountPanel.DriveSpec drive,
            Cms.Site activeSite,
            Runnable[] refreshDriveStatesRef,
            Runnable[] reloadEmbeddedConfigRef) {
        savedFocusRef = new WeakReference<>(driveCard);
        boolean logged =
                AccountPanel.isDriveLoggedIn(a, drive.key)
                        || NetdiskCookieSync.hasVaultCredential(a, drive.key);
        if (logged) {
            showDriveCardMenu(
                    driveCard,
                    drive,
                    activeSite,
                    refreshDriveStatesRef[0],
                    reloadEmbeddedConfigRef[0]);
            return;
        }
        launchDriveQrLogin(
                driveCard, drive, activeSite, refreshDriveStatesRef[0], reloadEmbeddedConfigRef[0]);
    }

    private void launchDriveQrLogin(
            Button driveCard,
            AccountPanel.DriveSpec drive,
            Cms.Site activeSite,
            Runnable refreshDriveStates,
            Runnable reloadEmbeddedConfig) {
        a.ensureStoragePermissionForNetdisk(
                () -> {
                    Runnable afterChange =
                            () -> {
                                if (refreshDriveStates != null) refreshDriveStates.run();
                                if (reloadEmbeddedConfig != null) reloadEmbeddedConfig.run();
                                promptSyncAfterInteractiveLoginIfNeeded();
                            };
                    if ("uc_tv".equals(drive.key)) {
                        if (!NetdiskQrBubble.showNativeUcTvQrBubble(a, driveCard, afterChange)) {
                            a.toast("无法打开 UC TV 原画扫码，请稍后重试");
                            driveCard.post(driveCard::requestFocus);
                        }
                        return;
                    }
                    if (TvNetdiskDirectQr.supports(drive.key)) {
                        if (!NetdiskQrBubble.showNativeDirectQrBubble(
                                a, driveCard, drive.key, drive.providerName, afterChange)) {
                            a.toast("无法打开 " + drive.providerName + " 扫码，请稍后重试");
                            driveCard.post(driveCard::requestFocus);
                        }
                        return;
                    }
                    NetdiskQrBubble.arm(
                            a, driveCard, drive.key, drive.providerName, activeSite, afterChange);
                    AccountPanel.dispatchDriveLoginAction(a, activeSite, drive, false);
                });
    }

    private void showDriveCardMenu(
            final Button driveCard,
            final AccountPanel.DriveSpec drive,
            final Cms.Site activeSite,
            final Runnable refreshDriveStates,
            final Runnable reloadEmbeddedConfig) {
        final boolean logged =
                AccountPanel.isDriveLoggedIn(a, drive.key)
                        || NetdiskCookieSync.hasVaultCredential(a, drive.key);
        final boolean isUcTv = "uc_tv".equals(drive.key);
        final boolean isUcWeb = "uc".equals(drive.key);
        final boolean canBrowse =
                logged
                        && (TvNetdiskDriveClient.supportsDirectBrowse(drive.key)
                                || (isUcTv && AccountPanel.isDriveLoggedIn(a, "uc")));
        final boolean hasNativeQr = TvNetdiskDirectQr.supports(drive.key);

        final List<String> opts = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        final Runnable afterChange =
                () -> {
                    if (refreshDriveStates != null) refreshDriveStates.run();
                    if (reloadEmbeddedConfig != null) reloadEmbeddedConfig.run();
                    promptSyncAfterInteractiveLoginIfNeeded();
                };

        if (canBrowse) {
            final String browseKey = isUcTv ? "uc" : drive.key;
            opts.add("浏览并播放 " + (isUcTv ? "UC 网盘" : drive.providerName) + " 文件");
            actions.add(() -> TvNetdiskFileBrowserScreen.open(a, browseKey));
        }
        if (isUcTv) {
            opts.add("UC TV 原画扫码（内置双端加速）");
            actions.add(
                    () ->
                            a.ensureStoragePermissionForNetdisk(
                                    () ->
                                            NetdiskQrBubble.showNativeUcTvQrBubble(
                                                    a, driveCard, afterChange)));
        } else if (hasNativeQr) {
            opts.add("官方扫码登录（推荐 · 支持全源同步）");
            actions.add(
                    () ->
                            a.ensureStoragePermissionForNetdisk(
                                    () ->
                                            NetdiskQrBubble.showNativeDirectQrBubble(
                                                    a,
                                                    driveCard,
                                                    drive.key,
                                                    drive.providerName,
                                                    afterChange)));
        }
        if (isUcWeb) {
            opts.add("扫码② UC TV 双端加速（免会员原画）");
            actions.add(
                    () ->
                            a.ensureStoragePermissionForNetdisk(
                                    () ->
                                            NetdiskQrBubble.showNativeUcTvQrBubble(
                                                    a, driveCard, afterChange)));
        }
        if (activeSite != null) {
            opts.add("源内启用 / 停用该网盘（兼容片源开关）");
            actions.add(() -> AccountPanel.dispatchDriveLoginAction(a, activeSite, drive, true));
            opts.add("通过配置中心扫码（当前片源插件）");
            actions.add(
                    () ->
                            a.ensureStoragePermissionForNetdisk(
                                    () -> {
                                        NetdiskQrBubble.arm(
                                                a,
                                                driveCard,
                                                drive.key,
                                                drive.providerName,
                                                activeSite,
                                                afterChange);
                                        AccountPanel.dispatchDriveLoginAction(
                                                a, activeSite, drive, false);
                                    }));
        }
        opts.add("手机扫码粘贴 Cookie / Token");
        actions.add(
                () ->
                        a.ensureStoragePermissionForNetdisk(
                                () ->
                                        NetdiskQrBubble.showLanCookieBubble(
                                                a,
                                                driveCard,
                                                drive.key,
                                                drive.providerName,
                                                afterChange)));
        if (logged) {
            opts.add("清除该网盘登录凭据");
            actions.add(
                    () ->
                            NetdiskCookieSync.purgeDriveCredentialsEverywhere(
                                    a, drive.key, afterChange));
        }

        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle(drive.providerName + " · 操作选项")
                .setItems(
                        opts.toArray(new String[0]),
                        (d, idx) -> {
                            d.dismiss();
                            if (idx >= 0 && idx < actions.size()) {
                                actions.get(idx).run();
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * Dispatches source-level netdisk enablement cleanly across all spider ecosystems:
     * 1) Explicit embedded enable card (e.g. "启用网盘" / "网盘开关" / {@code pankaiguan}),
     * 2) {@code csp_Wexconfig}/{@code csp_Wexokconfig} ({@code pankaiguan}),
     * 3) {@code csp_MyDrive*} ({@code LoginShow} enable/disable rows),
     * 4) Generic Config Center dynamic action fallback.
     */
    private void openSourceNetdiskEnablement(Cms.Site configSite, List<Cms.Video> loadedEmbeds) {
        if (configSite == null) {
            a.toast("当前订阅源未提供网盘启用开关");
            return;
        }
        Cms.Video enableCard = findSourceNetdiskEnableCard(loadedEmbeds);
        if (enableCard != null) {
            String actCode =
                    enableCard.action != null && !enableCard.action.trim().isEmpty()
                            ? enableCard.action.trim()
                            : (enableCard.id == null ? "" : enableCard.id.trim());
            if (!actCode.isEmpty()) {
                NetdiskQrBubble.dismissActive(false);
                PluginDialogStyler.clearDirectDriveForward();
                PluginDialogStyler.watch(a);
                SourceController.sourceAction(a, configSite, actCode, true);
                return;
            }
        }
        String api = configSite.api == null ? "" : configSite.api.toLowerCase(Locale.ROOT);
        String key = configSite.key == null ? "" : configSite.key.toLowerCase(Locale.ROOT);
        NetdiskQrBubble.dismissActive(false);
        PluginDialogStyler.clearDirectDriveForward();
        PluginDialogStyler.watch(a);
        if (api.contains("wexconfig")
                || api.contains("wexokconfig")
                || key.contains("wexconfig")
                || key.contains("wexokconfig")) {
            a.sourceAction(configSite, "pankaiguan");
            return;
        }
        if (api.contains("mydrive") || key.contains("mydrive")) {
            a.sourceAction(configSite, "LoginShow");
            return;
        }
        new SettingsScreen(a).openDirectDriveConfigAction(configSite, "quark", true);
    }

    private View buildSectionHeader(String title, String subtitle) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(8));
        TextView t = a.text(title, 14f, 0xffd8e4f8);
        t.setTypeface(null, Typeface.BOLD);
        t.setSingleLine(true);
        row.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = a.text("  ·  " + subtitle, 11.5f, 0x99ebebf5);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(sub, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        return row;
    }

    private void showDrivePriorityDialog(final Cms.Site configSite) {
        String summary = TvNetdiskOrderStore.driveSummary(a, 10);
        List<String> opts = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        opts.add("📱 微信扫码调整网盘优先排序（推荐 · 关码不断联）");
        acts.add(() -> TvRemoteConfigDialog.show(a, "netdisk", a::refresh));
        opts.add("遥控器快捷置顶 / 微调网盘顺序");
        acts.add(() -> showRemoteDriveReorderDialog(configSite));
        if (configSite != null) {
            opts.add("调用当前源插件原生盘序设置");
            acts.add(
                    () -> {
                        PluginDialogStyler.clearDirectDriveForward();
                        PluginDialogStyler.watch(a);
                        new SettingsScreen(a).accountAction("panSortShow", configSite);
                    });
        }
        new AppDialog.Builder(a)
                .setTitle("网盘优先顺序")
                .setMessage("当前顺序：" + summary + "\n推荐使用微信扫码拖动排序，关闭二维码后手机仍可继续调整。")
                .setItems(
                        opts.toArray(new String[0]),
                        (d, which) -> {
                            if (which >= 0 && which < acts.size()) acts.get(which).run();
                        })
                .setNegativeButton("返回", null)
                .show();
    }

    private void showRemoteDriveReorderDialog(final Cms.Site configSite) {
        final List<String> order = TvNetdiskOrderStore.loadDriveOrder(a);
        String[] labels = new String[order.size()];
        for (int i = 0; i < order.size(); i++) {
            TvNetdiskOrderStore.DriveSpec spec = TvNetdiskOrderStore.specOf(order.get(i));
            labels[i] = (i + 1) + ". " + (spec != null ? spec.label : order.get(i)) + "  ·  按确认置顶";
        }
        new AppDialog.Builder(a)
                .setTitle("遥控器微调网盘优先顺序")
                .setMessage("选择任意网盘按确认键即可将其置顶为最高优先级。")
                .setItems(
                        labels,
                        (d, which) -> {
                            if (which <= 0 || which >= order.size()) return;
                            String picked = order.remove(which);
                            order.add(0, picked);
                            TvNetdiskOrderStore.saveDriveOrder(a, order);
                            a.toast("已置顶，当前：" + TvNetdiskOrderStore.driveSummary(a, 5));
                            showRemoteDriveReorderDialog(configSite);
                        })
                .setNeutralButton(
                        "恢复默认",
                        (d, w) -> {
                            TvNetdiskOrderStore.resetDriveOrder(a);
                            a.toast("已恢复默认网盘优先顺序");
                            showDrivePriorityDialog(configSite);
                        })
                .setNegativeButton("完成", null)
                .show();
    }

    private void showPanSearchOrderDialog(final Cms.Site configSite) {
        int customCnt = PanSearchHub.totalConfiguredCount(a);
        List<String> opts = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        opts.add("📱 微信扫码调整盘搜顺序与配置（推荐 · 关码不断联）");
        acts.add(() -> TvRemoteConfigDialog.show(a, "netdisk", a::refresh));
        opts.add("遥控器管理 PanSou / 自定义盘搜（已自配 " + customCnt + " 个）");
        acts.add(() -> PanSearchHub.showConfigDialog(a, a::refresh));
        if (configSite != null) {
            opts.add("调用当前源插件原生搜索排序");
            acts.add(
                    () -> {
                        PluginDialogStyler.clearDirectDriveForward();
                        PluginDialogStyler.watch(a);
                        new SettingsScreen(a).accountAction("panSourceSortShow", configSite);
                    });
        }
        new AppDialog.Builder(a)
                .setTitle("网盘搜索顺序")
                .setMessage("推荐通过微信扫码拖动排列全部盘搜源顺序并管理 PanSou / 自定义接口，关码不断联。")
                .setItems(
                        opts.toArray(new String[0]),
                        (d, which) -> {
                            if (which >= 0 && which < acts.size()) acts.get(which).run();
                        })
                .setNegativeButton("返回", null)
                .show();
    }

    private void promptSyncAfterInteractiveLoginIfNeeded() {
        if (a == null || a.isFinishing()) return;
        a.ui.postDelayed(
                () -> {
                    if (a.isFinishing() || a.generation != screenTicket) return;
                    if (NetdiskCookieSync.hasSitesNeedingSyncConfirmation(a, a.config)) {
                        AccountPanel.requestSyncAllSources(a);
                    }
                },
                450L);
    }

    private Button makeHeaderPill(
            String label, String tag, final int normalBg, final int normalFg, Runnable action) {
        final Button btn = a.button(label, tag, action);
        btn.setId(View.generateViewId());
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        btn.setTextSize(13f);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setPadding(a.dp(14), 0, a.dp(14), 0);
        btn.setBackground(a.bg(normalBg, 999));
        btn.setTextColor(normalFg);
        btn.setOnFocusChangeListener(
                (v, f) ->
                        FocusMotion.style(
                                a,
                                btn,
                                f,
                                normalBg,
                                MainActivity.WHITE,
                                999,
                                normalFg,
                                MainActivity.DARK,
                                false,
                                1.025f));
        return btn;
    }
}
