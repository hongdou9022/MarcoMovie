// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Android TV file manager & direct playback subpage for logged-in netdisk drives and
 * mounted AList libraries.
 *
 * <p>Opened from {@link TvNetdiskCenterScreen} (or directly for a specific logged-in drive). Uses a
 * D-pad-friendly Apple TV split-pane layout: left rail lists all logged-in cloud drives + mounted
 * AList libraries; right pane browses folders recursively with breadcrumb history, natural episode
 * grouping, sibling subtitle discovery, and one-click playback.
 */
final class TvNetdiskFileBrowserScreen {
    static final String PAGE_FOCUS_TAG = "tv-netdisk-files";

    private static WeakReference<TvNetdiskFileBrowserScreen> activeInstance;

    private static final int KIND_DIRECT_DRIVE = 1;
    private static final int KIND_ALIST_MOUNT = 2;
    private static final int KIND_SPIDER_DRIVE = 3;

    static final class DriveEntry {
        final String id;
        final int kind;
        final String driveKey;
        final String title;
        final String subtitle;
        final AlistEngine.MountConfig alistMount;
        final Cms.Site spiderSite;

        DriveEntry(
                String id,
                int kind,
                String driveKey,
                String title,
                String subtitle,
                AlistEngine.MountConfig alistMount,
                Cms.Site spiderSite) {
            this.id = id;
            this.kind = kind;
            this.driveKey = driveKey == null ? "" : driveKey;
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.alistMount = alistMount;
            this.spiderSite = spiderSite;
        }
    }

    private static final class FolderFrame {
        final String folderId;
        final String driveId;
        final String title;

        FolderFrame(String folderId, String driveId, String title) {
            this.folderId = folderId == null ? "" : folderId;
            this.driveId = driveId == null ? "" : driveId;
            this.title = title == null ? "" : title;
        }
    }

    private final MainActivity a;
    private final String preferredDriveKey;
    private int screenTicket;
    private int loadRequestGen;
    private boolean videoOnlyFilter = false;

    private List<DriveEntry> entries = new ArrayList<>();
    private DriveEntry activeEntry;
    private final List<FolderFrame> folderStack = new ArrayList<>();
    private final List<TvNetdiskDriveClient.DriveItem> directItems = new ArrayList<>();
    private final List<Cms.Video> spiderItems = new ArrayList<>();
    private boolean hasMorePages = false;
    private int nextPage = 1;
    private String nextCursor = "";
    private boolean loading = false;

    private LinearLayout leftRailCol;
    private LinearLayout rightListCol;
    private ScrollView rightScroll;
    private TextView breadcrumbTv;
    private TextView statusBannerTv;
    private Button upBtn;
    private Button filterBtn;
    private Button refreshBtn;
    private Button backBtn;
    private final List<View> leftTabViews = new ArrayList<>();
    private final List<View> rightRowViews = new ArrayList<>();

    private TvNetdiskFileBrowserScreen(MainActivity activity, String preferredDriveKey) {
        this.a = activity;
        this.preferredDriveKey =
                preferredDriveKey == null ? "" : preferredDriveKey.trim().toLowerCase(Locale.ROOT);
    }

    static void open(MainActivity a, String preferredDriveKey) {
        if (a == null || a.isFinishing()) return;
        final String normKey =
                preferredDriveKey == null ? "" : preferredDriveKey.trim().toLowerCase(Locale.ROOT);
        MainActivity.Screen page =
                new MainActivity.Screen(() -> new TvNetdiskFileBrowserScreen(a, normKey).render());
        page.focus = PAGE_FOCUS_TAG;
        a.open(page, true);
    }

    /**
     * Intercepts TV Remote Back key when the file browser is active and inside a nested subfolder,
     * ascending one folder level instead of popping the whole screen.
     */
    static boolean handleBackPressed(MainActivity a) {
        TvNetdiskFileBrowserScreen inst = activeInstance != null ? activeInstance.get() : null;
        if (inst == null || a == null || inst.a != a) return false;
        if (a.current == null || !PAGE_FOCUS_TAG.equals(a.current.focus)) return false;
        if (a.generation != inst.screenTicket) return false;
        if (inst.folderStack.size() > 1) {
            inst.navigateUpOneFolder();
            return true;
        }
        return false;
    }

    /** Collects all logged-in personal drives and mounted AList libraries for the left rail. */
    static List<DriveEntry> collectAvailableDrives(MainActivity a) {
        List<DriveEntry> out = new ArrayList<>();
        if (a == null) return out;
        boolean ucTvLogged = AccountPanel.isDriveLoggedIn(a, "uc_tv");
        for (AccountPanel.DriveSpec d : AccountPanel.DRIVES) {
            if ("uc_tv".equals(d.key)) continue; // Paired acceleration token for UC
            boolean logged =
                    AccountPanel.isDriveLoggedIn(a, d.key)
                            || NetdiskCookieSync.hasVaultCredential(a, d.key);
            if (!logged) continue;
            if (TvNetdiskDriveClient.supportsDirectBrowse(d.key)) {
                String sub = "uc".equals(d.key) && ucTvLogged ? "已登录 · TV 双端加速" : "已登录 · 直连文件浏览与播放";
                out.add(
                        new DriveEntry(
                                "drive:" + d.key,
                                KIND_DIRECT_DRIVE,
                                d.key,
                                d.providerName,
                                sub,
                                null,
                                null));
            } else {
                Cms.Site matchedSpider = findPersonalDriveSpider(a, d.key);
                out.add(
                        new DriveEntry(
                                "drive:" + d.key,
                                KIND_SPIDER_DRIVE,
                                d.key,
                                d.providerName,
                                matchedSpider != null
                                        ? ("通过片源「" + matchedSpider.name + "」浏览")
                                        : "已登录 · 需片源云盘或 AList 挂载",
                                null,
                                matchedSpider));
            }
        }
        List<AlistEngine.MountConfig> mounts = AlistAccounts.list(a);
        for (AlistEngine.MountConfig m : mounts) {
            if (m == null) continue;
            out.add(
                    new DriveEntry(
                            "alist:" + m.id,
                            KIND_ALIST_MOUNT,
                            "alist",
                            "AList · " + m.name,
                            m.rootPath,
                            m,
                            null));
        }
        return out;
    }

    private static Cms.Site findPersonalDriveSpider(MainActivity a, String driveKey) {
        if (a == null || a.config == null || a.config.sites == null || driveKey == null)
            return null;
        String key = driveKey.trim().toLowerCase(Locale.ROOT);
        for (Cms.Site s : a.config.sites) {
            if (s == null || AccountPanel.isLikelyConfigCenterSite(s)) continue;
            String combined =
                    ((s.name == null ? "" : s.name)
                                    + " "
                                    + (s.key == null ? "" : s.key)
                                    + " "
                                    + (s.api == null ? "" : s.api))
                            .toLowerCase(Locale.ROOT);
            boolean looksPersonal =
                    combined.contains("我的")
                            || combined.contains("个人")
                            || combined.contains("云盘")
                            || combined.contains("网盘")
                            || combined.contains("mydrive");
            if (!looksPersonal) continue;
            if ("pikpak".equals(key) && (combined.contains("pikpak") || combined.contains("光鸭"))) {
                return s;
            }
            if ("thunder".equals(key)
                    && (combined.contains("迅雷")
                            || combined.contains("thunder")
                            || combined.contains("xunlei"))) {
                return s;
            }
            if ("189".equals(key) && (combined.contains("189") || combined.contains("天翼"))) {
                return s;
            }
            if ("139".equals(key)
                    && (combined.contains("139")
                            || combined.contains("移动")
                            || combined.contains("和彩云"))) {
                return s;
            }
            if ("123".equals(key) && combined.contains("123")) {
                return s;
            }
        }
        return null;
    }

    private void render() {
        a.renderPage("", "", false);
        screenTicket = a.generation;
        activeInstance = new WeakReference<>(this);
        if (a.body != null) {
            a.body.setPadding(a.dp(42), a.dp(20), a.dp(42), a.dp(24));
            a.body.setClipChildren(false);
            a.body.setClipToPadding(false);
        }

        LinearLayout pageRoot = a.vertical();
        pageRoot.setTag("netdisk-file-browser-root");
        pageRoot.setClipChildren(false);
        pageRoot.setClipToPadding(false);
        a.body.addView(pageRoot, new LinearLayout.LayoutParams(-1, -1));

        // 1. Top Header Bar
        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        header.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        backBtn = makeHeaderPill("返回网盘中心", "netdisk-files-back", false, a::onBackPressed);
        TvUiIcon.attach(a, backBtn, TvUiIcon.Kind.CHEVRON_LEFT, 12, 5);
        header.addView(backBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));

        LinearLayout titleCol = a.vertical();
        TextView heading = a.text("已登录网盘文件管理", 22f, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine(true);
        titleCol.addView(heading);

        breadcrumbTv = a.text("选择左侧网盘以浏览文件夹并播放视频", 12f, 0xa8ebebf5);
        breadcrumbTv.setTag("netdisk-files-breadcrumb");
        breadcrumbTv.setSingleLine(true);
        breadcrumbTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        breadcrumbTv.setPadding(0, a.dp(2), 0, 0);
        titleCol.addView(breadcrumbTv);

        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.leftMargin = a.dp(18);
        titleLp.rightMargin = a.dp(12);
        header.addView(titleCol, titleLp);

        upBtn = makeHeaderPill("返回上级", "netdisk-files-up", false, this::navigateUpOneFolder);
        TvUiIcon.attach(a, upBtn, TvUiIcon.Kind.CHEVRON_LEFT, 11, 5);
        upBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        upLp.rightMargin = a.dp(8);
        header.addView(upBtn, upLp);

        filterBtn =
                makeHeaderPill(
                        "仅看视频",
                        "netdisk-files-filter",
                        false,
                        () -> {
                            videoOnlyFilter = !videoOnlyFilter;
                            updateFilterButtonLabel();
                            renderRightList(null);
                        });
        TvUiIcon.attach(a, filterBtn, TvUiIcon.Kind.FILM, 12, 5);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        fLp.rightMargin = a.dp(8);
        header.addView(filterBtn, fLp);

        refreshBtn =
                makeHeaderPill(
                        "刷新",
                        "netdisk-files-refresh",
                        false,
                        () -> {
                            if (activeEntry != null) loadCurrentFolder(false);
                        });
        TvUiIcon.attach(a, refreshBtn, TvUiIcon.Kind.REFRESH, 12, 5);
        header.addView(refreshBtn, new LinearLayout.LayoutParams(-2, a.dp(36)));
        pageRoot.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Subtle divider
        View hDiv = new View(a);
        hDiv.setBackgroundColor(0x1fffffff);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, a.dp(1)));
        divLp.topMargin = a.dp(12);
        divLp.bottomMargin = a.dp(12);
        pageRoot.addView(hDiv, divLp);

        entries = collectAvailableDrives(a);
        if (entries.isEmpty()) {
            renderEmptyNoLoggedDrives(pageRoot);
            return;
        }

        // 2. Dual-Pane Split Body
        LinearLayout split = a.row();
        split.setClipChildren(false);
        split.setClipToPadding(false);
        pageRoot.addView(split, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Left Rail (logged-in drives + AList mounts)
        LinearLayout leftWrap = a.vertical();
        leftWrap.setClipChildren(false);
        leftWrap.setClipToPadding(false);
        leftWrap.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
        leftWrap.setBackground(
                TvGlassTier.createLiquidPanel(a, a.dp(18), TvGlassTier.currentTier(a)));
        split.addView(leftWrap, new LinearLayout.LayoutParams(a.dp(256), -1));

        TextView railHeader = a.text("已登录网盘 (" + entries.size() + ")", 13f, 0xc8ebebf5);
        railHeader.setTypeface(null, Typeface.BOLD);
        railHeader.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(8));
        leftWrap.addView(railHeader);

        ScrollView leftScroll = new TvScrollView(a);
        leftScroll.setVerticalScrollBarEnabled(false);
        leftScroll.setClipChildren(false);
        leftScroll.setClipToPadding(false);
        leftRailCol = a.vertical();
        leftRailCol.setClipChildren(false);
        leftRailCol.setClipToPadding(false);
        leftRailCol.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(8));
        leftScroll.addView(leftRailCol, new FrameLayout.LayoutParams(-1, -2));
        leftWrap.addView(leftScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Right File Pane
        LinearLayout rightWrap = a.vertical();
        rightWrap.setClipChildren(false);
        rightWrap.setClipToPadding(false);
        rightWrap.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12));
        rightWrap.setBackground(
                TvGlassTier.createLiquidPanel(a, a.dp(18), TvGlassTier.currentTier(a)));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -1, 1f);
        rightLp.leftMargin = a.dp(16);
        split.addView(rightWrap, rightLp);

        statusBannerTv = a.text("", 12.5f, 0xb8d8e4f8);
        statusBannerTv.setSingleLine(true);
        statusBannerTv.setEllipsize(TextUtils.TruncateAt.END);
        statusBannerTv.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
        rightWrap.addView(statusBannerTv, new LinearLayout.LayoutParams(-1, -2));

        rightScroll = new TvScrollView(a);
        rightScroll.setVerticalScrollBarEnabled(false);
        rightScroll.setClipChildren(false);
        rightScroll.setClipToPadding(false);
        rightListCol = a.vertical();
        rightListCol.setClipChildren(false);
        rightListCol.setClipToPadding(false);
        rightListCol.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(16));
        rightScroll.addView(rightListCol, new FrameLayout.LayoutParams(-1, -2));
        rightWrap.addView(rightScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Pick initial drive
        activeEntry = entries.get(0);
        if (!preferredDriveKey.isEmpty()) {
            String target = "uc_tv".equals(preferredDriveKey) ? "uc" : preferredDriveKey;
            for (DriveEntry e : entries) {
                if (target.equals(e.driveKey)) {
                    activeEntry = e;
                    break;
                }
            }
        }
        renderLeftRail();
        selectDrive(activeEntry, true);
    }

    private void renderEmptyNoLoggedDrives(LinearLayout pageRoot) {
        LinearLayout box = a.vertical();
        box.setGravity(Gravity.CENTER);
        box.setPadding(a.dp(32), a.dp(64), a.dp(32), a.dp(64));
        box.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a)));

        TextView t = a.text("尚未检测到已登录的网盘账号或 AList 挂载", 18f, MainActivity.WHITE);
        t.setTypeface(null, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        box.addView(t);

        TextView sub =
                a.text(
                        "请先在「网盘中心」扫码登录夸克、UC、阿里云盘、百度网盘或 115，或挂载 AList 媒体库后再回来浏览和播放文件。",
                        13.5f,
                        0xb0ebebf5);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, a.dp(10), 0, a.dp(22));
        box.addView(sub);

        LinearLayout btnRow = a.row();
        btnRow.setGravity(Gravity.CENTER);
        Button goLogin =
                makeHeaderPill("返回网盘中心扫码登录", "netdisk-files-empty-back", true, a::onBackPressed);
        TvUiIcon.attach(a, goLogin, TvUiIcon.Kind.CLOUD, 13, 6);
        btnRow.addView(goLogin, new LinearLayout.LayoutParams(-2, a.dp(42)));

        Button goAlist =
                makeHeaderPill(
                        "挂载 AList 媒体库",
                        "netdisk-files-empty-alist",
                        false,
                        () -> AlistAccounts.openManager(a, this::render));
        TvUiIcon.attach(a, goAlist, TvUiIcon.Kind.FOLDER, 13, 6);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, a.dp(42));
        alp.leftMargin = a.dp(12);
        btnRow.addView(goAlist, alp);
        box.addView(btnRow, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, -2);
        boxLp.topMargin = a.dp(24);
        pageRoot.addView(box, boxLp);
        a.tvInitialFocus = goLogin;
        goLogin.post(goLogin::requestFocus);
    }

    private void updateFilterButtonLabel() {
        if (filterBtn == null) return;
        filterBtn.setText(videoOnlyFilter ? "当前：仅看视频" : "全部文件");
        filterBtn.setSelected(videoOnlyFilter);
        styleHeaderPill(filterBtn, filterBtn.hasFocus(), videoOnlyFilter);
    }

    private void renderLeftRail() {
        if (leftRailCol == null) return;
        leftRailCol.removeAllViews();
        leftTabViews.clear();
        for (int i = 0; i < entries.size(); i++) {
            final DriveEntry entry = entries.get(i);
            final boolean isSelected = activeEntry != null && activeEntry.id.equals(entry.id);
            final LinearLayout row = a.vertical();
            row.setId(View.generateViewId());
            row.setTag("netdisk-drive-tab:" + entry.id);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setClickable(true);
            row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            UiCompat.setDefaultFocusHighlightEnabled(row, false);
            row.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));

            TextView titleTv = a.text(entry.title, 14f, isSelected ? 0xffffffff : 0xffe4eaf6);
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            TvUiIcon.attach(
                    a,
                    titleTv,
                    entry.kind == KIND_ALIST_MOUNT ? TvUiIcon.Kind.FOLDER : TvUiIcon.Kind.CLOUD,
                    13,
                    6);
            row.addView(titleTv);

            TextView subTv = a.text(entry.subtitle, 11f, isSelected ? 0xff9ad0ff : 0x99cbd5e1);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            subTv.setPadding(0, a.dp(3), 0, 0);
            row.addView(subTv);

            styleLeftTab(row, titleTv, subTv, false, isSelected);
            row.setOnFocusChangeListener(
                    (v, focused) ->
                            styleLeftTab(
                                    row,
                                    titleTv,
                                    subTv,
                                    focused,
                                    activeEntry != null && activeEntry.id.equals(entry.id)));
            row.setOnClickListener(
                    v -> {
                        if (activeEntry == null || !activeEntry.id.equals(entry.id)) {
                            selectDrive(entry, false);
                        } else if (!rightRowViews.isEmpty()) {
                            rightRowViews.get(0).requestFocus();
                        }
                    });
            row.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                && !rightRowViews.isEmpty()) {
                            rightRowViews.get(0).requestFocus();
                            return true;
                        }
                        return false;
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) lp.topMargin = a.dp(7);
            leftRailCol.addView(row, lp);
            leftTabViews.add(row);
        }
    }

    private void styleLeftTab(
            LinearLayout row, TextView titleTv, TextView subTv, boolean focused, boolean selected) {
        int bg = focused ? 0xfff5f5f7 : (selected ? 0x360a84ff : 0x16ffffff);
        int border = focused ? 0xffffffff : (selected ? 0x703898ff : 0x1effffff);
        row.setBackground(TvV17Surface.rounded(bg, a.dp(12), border, Math.max(1, a.dp(1))));
        titleTv.setTextColor(focused ? 0xff101218 : (selected ? 0xffffffff : 0xffe4eaf6));
        subTv.setTextColor(focused ? 0xff424956 : (selected ? 0xff9ad0ff : 0x99cbd5e1));
        if (!a.reduced) {
            row.setScaleX(focused ? 1.02f : 1f);
            row.setScaleY(focused ? 1.02f : 1f);
        }
    }

    private void selectDrive(DriveEntry entry, boolean initialFocus) {
        if (entry == null) return;
        this.activeEntry = entry;
        this.folderStack.clear();
        this.directItems.clear();
        this.spiderItems.clear();
        this.hasMorePages = false;
        this.nextPage = 1;
        this.nextCursor = "";

        if (entry.kind == KIND_DIRECT_DRIVE) {
            String rootId =
                    "ali".equals(entry.driveKey)
                            ? TvNetdiskDriveClient.ALI_VIRTUAL_DRIVES_ROOT
                            : TvNetdiskDriveClient.defaultRootFolderId(entry.driveKey);
            folderStack.add(new FolderFrame(rootId, "", entry.title));
        } else if (entry.kind == KIND_ALIST_MOUNT && entry.alistMount != null) {
            folderStack.add(new FolderFrame(entry.alistMount.rootPath, "", entry.title));
        } else {
            folderStack.add(new FolderFrame("", "", entry.title));
        }
        renderLeftRail();
        updateBreadcrumbAndUpBtn();
        if (initialFocus && !leftTabViews.isEmpty()) {
            int idx = entries.indexOf(entry);
            View target =
                    idx >= 0 && idx < leftTabViews.size()
                            ? leftTabViews.get(idx)
                            : leftTabViews.get(0);
            a.tvInitialFocus = target;
            target.post(target::requestFocus);
        }
        loadCurrentFolder(false);
    }

    private void navigateUpOneFolder() {
        if (folderStack.size() <= 1) return;
        folderStack.remove(folderStack.size() - 1);
        updateBreadcrumbAndUpBtn();
        loadCurrentFolder(false);
    }

    private void updateBreadcrumbAndUpBtn() {
        if (breadcrumbTv != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < folderStack.size(); i++) {
                if (i > 0) sb.append("  /  ");
                sb.append(folderStack.get(i).title);
            }
            breadcrumbTv.setText(sb.length() == 0 ? "根目录" : sb.toString());
        }
        if (upBtn != null) {
            upBtn.setVisibility(folderStack.size() > 1 ? View.VISIBLE : View.GONE);
        }
    }

    private void loadCurrentFolder(final boolean appendPage) {
        if (activeEntry == null || folderStack.isEmpty()) return;
        final DriveEntry entry = activeEntry;
        final FolderFrame frame = folderStack.get(folderStack.size() - 1);
        final int reqId = ++loadRequestGen;
        final int reqPage = appendPage ? nextPage : 1;
        final String reqCursor = appendPage ? nextCursor : "";
        loading = true;

        if (!appendPage) {
            directItems.clear();
            spiderItems.clear();
            hasMorePages = false;
            nextPage = 1;
            nextCursor = "";
            if (rightListCol != null) rightListCol.removeAllViews();
            rightRowViews.clear();
        }
        if (statusBannerTv != null) {
            statusBannerTv.setText(appendPage ? "正在加载更多文件…" : ("正在读取「" + frame.title + "」目录…"));
        }

        if (entry.kind == KIND_SPIDER_DRIVE && entry.spiderSite == null) {
            loading = false;
            renderUnsupportedDriveHint(entry);
            return;
        }

        a.worker.execute(
                () -> {
                    if (entry.kind == KIND_DIRECT_DRIVE) {
                        try {
                            TvNetdiskDriveClient.FolderPage pageRes =
                                    TvNetdiskDriveClient.listFolder(
                                            a,
                                            entry.driveKey,
                                            frame.folderId,
                                            frame.driveId,
                                            reqPage,
                                            reqCursor);
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        if (!appendPage) directItems.clear();
                                        directItems.addAll(pageRes.items);
                                        hasMorePages = pageRes.hasMore;
                                        nextPage = pageRes.nextPage;
                                        nextCursor = pageRes.nextCursor;
                                        renderRightList(null);
                                    });
                        } catch (TvNetdiskDriveClient.AuthExpiredException authErr) {
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        renderErrorPane(authErr.getMessage(), true, entry.driveKey);
                                    });
                        } catch (Throwable err) {
                            final String msg = a.message(err);
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        renderErrorPane("目录加载失败：" + msg, false, entry.driveKey);
                                    });
                        }
                    } else if (entry.kind == KIND_ALIST_MOUNT && entry.alistMount != null) {
                        try {
                            Cms.Site alistSite = new Cms.Site();
                            alistSite.key = entry.alistMount.siteKey();
                            alistSite.name = "AList · " + entry.alistMount.name;
                            alistSite.type = 4;
                            alistSite.api = entry.alistMount.apiUri();
                            alistSite.searchable = true;
                            alistSite.quickSearch = true;
                            SourceEngine eng = a.engine(alistSite);
                            String raw = eng.category(frame.folderId, reqPage);
                            Cms.Listing listing = Cms.listing(raw);
                            final List<Cms.Video> vids =
                                    listing != null && listing.videos != null
                                            ? listing.videos
                                            : new ArrayList<>();
                            final boolean more =
                                    listing != null
                                            && listing.pageCount > reqPage
                                            && !vids.isEmpty();
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        if (!appendPage) spiderItems.clear();
                                        spiderItems.addAll(vids);
                                        hasMorePages = more;
                                        nextPage = reqPage + 1;
                                        renderRightList(alistSite);
                                    });
                        } catch (Throwable err) {
                            final String msg = a.message(err);
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        renderErrorPane("AList 目录读取失败：" + msg, false, "");
                                    });
                        }
                    } else if (entry.kind == KIND_SPIDER_DRIVE && entry.spiderSite != null) {
                        try {
                            CspEngine.syncAllPluginActivities(a);
                            SourceEngine eng = a.engine(entry.spiderSite);
                            String raw =
                                    frame.folderId.isEmpty()
                                            ? eng.home()
                                            : eng.category(frame.folderId, reqPage);
                            Cms.Listing listing = Cms.listing(raw);
                            List<Cms.Video> vids =
                                    listing != null && listing.videos != null
                                            ? new ArrayList<>(listing.videos)
                                            : new ArrayList<>();
                            if (vids.isEmpty() && frame.folderId.isEmpty()) {
                                List<Cms.Category> cats = Cms.categories(raw);
                                if (cats != null && !cats.isEmpty()) {
                                    for (Cms.Category c : cats) {
                                        Cms.Video folderVid = new Cms.Video();
                                        folderVid.id = c.id;
                                        folderVid.title = c.name;
                                        folderVid.tag = "folder";
                                        folderVid.remarks = "分类目录";
                                        vids.add(folderVid);
                                    }
                                }
                            }
                            final List<Cms.Video> finalVids = vids;
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        if (!appendPage) spiderItems.clear();
                                        spiderItems.addAll(finalVids);
                                        hasMorePages = false;
                                        renderRightList(entry.spiderSite);
                                    });
                        } catch (Throwable err) {
                            final String msg = a.message(err);
                            a.ui.post(
                                    () -> {
                                        if (stale(reqId)) return;
                                        loading = false;
                                        renderErrorPane("云盘目录读取失败：" + msg, false, entry.driveKey);
                                    });
                        }
                    }
                });
    }

    private boolean stale(int reqId) {
        return a.isFinishing() || a.generation != screenTicket || reqId != loadRequestGen;
    }

    private void renderRightList(final Cms.Site externalSite) {
        if (rightListCol == null) return;
        rightListCol.removeAllViews();
        rightRowViews.clear();
        if (activeEntry == null) return;

        if (activeEntry.kind == KIND_DIRECT_DRIVE) {
            List<TvNetdiskDriveClient.DriveItem> filtered = new ArrayList<>();
            int folderCount = 0;
            int videoCount = 0;
            for (TvNetdiskDriveClient.DriveItem item : directItems) {
                if (item.isDir) {
                    folderCount++;
                    filtered.add(item);
                } else if (item.isVideo()) {
                    videoCount++;
                    filtered.add(item);
                } else if (!videoOnlyFilter) {
                    filtered.add(item);
                }
            }
            statusBannerTv.setText(
                    "共 "
                            + folderCount
                            + " 个文件夹 · "
                            + videoCount
                            + " 个视频"
                            + (videoOnlyFilter ? "（已隐藏非视频文件）" : " · 按确认键直接播放，按菜单键/长按查看剧集详情"));
            if (filtered.isEmpty()) {
                addEmptyFolderBanner();
                return;
            }
            for (int i = 0; i < filtered.size(); i++) {
                final TvNetdiskDriveClient.DriveItem item = filtered.get(i);
                View row = buildDirectItemRow(item, i);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) lp.topMargin = a.dp(7);
                rightListCol.addView(row, lp);
                rightRowViews.add(row);
            }
        } else {
            Cms.Site targetSite = externalSite != null ? externalSite : activeEntry.spiderSite;
            int folderCount = 0;
            int fileCount = 0;
            for (Cms.Video v : spiderItems) {
                if ("folder".equalsIgnoreCase(v.tag)) folderCount++;
                else fileCount++;
            }
            statusBannerTv.setText(
                    "共 " + folderCount + " 个目录 · " + fileCount + " 个媒体项 · 按确认键浏览或播放");
            if (spiderItems.isEmpty()) {
                addEmptyFolderBanner();
                return;
            }
            for (int i = 0; i < spiderItems.size(); i++) {
                final Cms.Video item = spiderItems.get(i);
                View row = buildSpiderItemRow(targetSite, item, i);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) lp.topMargin = a.dp(7);
                rightListCol.addView(row, lp);
                rightRowViews.add(row);
            }
        }

        if (hasMorePages) {
            Button moreBtn =
                    makeHeaderPill(
                            "加载更多文件…",
                            "netdisk-files-load-more",
                            false,
                            () -> loadCurrentFolder(true));
            TvUiIcon.attach(a, moreBtn, TvUiIcon.Kind.CHEVRON_DOWN, 12, 5);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, a.dp(42));
            mlp.topMargin = a.dp(12);
            rightListCol.addView(moreBtn, mlp);
            rightRowViews.add(moreBtn);
        }
    }

    private View buildDirectItemRow(final TvNetdiskDriveClient.DriveItem item, int index) {
        final LinearLayout row = a.row();
        row.setId(View.generateViewId());
        row.setTag("netdisk-file-row:" + index);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);
        row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        UiCompat.setDefaultFocusHighlightEnabled(row, false);
        row.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));

        TvUiIcon.Kind iconKind =
                item.isDir
                        ? TvUiIcon.Kind.FOLDER
                        : (item.isVideo() ? TvUiIcon.Kind.FILM : TvUiIcon.Kind.CLOUD);
        int idleTint = item.isDir ? 0xff7cc4ff : (item.isVideo() ? 0xff4ade80 : 0xff94a3b8);

        final TextView titleTv = a.text(item.name, 14.5f, 0xfff5f5f7);
        titleTv.setTypeface(null, item.isDir || item.isVideo() ? Typeface.BOLD : Typeface.NORMAL);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TvUiIcon.attach(a, titleTv, iconKind, 15, 8);
        row.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        String metaText;
        if (item.isDir) {
            metaText = "文件夹";
        } else if (item.isVideo()) {
            String sz = TvNetdiskDriveClient.formatFileSize(item.size);
            String fmt = TvNetdiskDriveClient.videoFormatTag(item.name);
            metaText = sz.isEmpty() ? fmt : (fmt + " · " + sz);
        } else {
            String sz = TvNetdiskDriveClient.formatFileSize(item.size);
            metaText = item.isSubtitle() ? ("字幕" + (sz.isEmpty() ? "" : " · " + sz)) : sz;
        }
        final TextView metaTv = a.text(metaText, 11.5f, idleTint);
        metaTv.setTypeface(null, Typeface.BOLD);
        metaTv.setSingleLine(true);
        metaTv.setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3));
        metaTv.setBackground(
                TvV17Surface.rounded(
                        item.isDir ? 0x220a84ff : (item.isVideo() ? 0x2230d158 : 0x18ffffff),
                        a.dp(8),
                        Color.TRANSPARENT,
                        0));
        if (item.isDir) {
            TvUiIcon.attach(a, metaTv, null, TvUiIcon.Kind.CHEVRON_RIGHT, 10, 4);
        } else if (item.isVideo()) {
            TvUiIcon.attach(a, metaTv, TvUiIcon.Kind.PLAY, 9, 4);
        }
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-2, -2);
        mLp.leftMargin = a.dp(10);
        row.addView(metaTv, mLp);

        styleFileRow(row, titleTv, metaTv, idleTint, false);
        row.setOnFocusChangeListener(
                (v, focused) -> styleFileRow(row, titleTv, metaTv, idleTint, focused));
        row.setOnClickListener(
                v -> {
                    if (item.isDir) {
                        String nextDriveId =
                                !item.driveId.isEmpty()
                                        ? item.driveId
                                        : (folderStack.isEmpty()
                                                ? ""
                                                : folderStack.get(folderStack.size() - 1).driveId);
                        folderStack.add(new FolderFrame(item.id, nextDriveId, item.name));
                        updateBreadcrumbAndUpBtn();
                        loadCurrentFolder(false);
                    } else if (item.isVideo()) {
                        playDirectVideoItem(item, false);
                    } else if (item.isSubtitle()) {
                        a.toast("字幕文件会在播放同目录视频时自动挂载");
                    } else {
                        a.toast("暂不支持播放此文件格式：" + item.name);
                    }
                });
        row.setOnLongClickListener(
                v -> {
                    if (item.isVideo()) {
                        showDirectVideoActionMenu(item);
                        return true;
                    }
                    return false;
                });
        row.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN
                            && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        focusActiveLeftTab();
                        return true;
                    }
                    if (event.getAction() == KeyEvent.ACTION_UP
                            && keyCode == KeyEvent.KEYCODE_MENU
                            && item.isVideo()) {
                        showDirectVideoActionMenu(item);
                        return true;
                    }
                    return false;
                });
        return row;
    }

    private View buildSpiderItemRow(final Cms.Site site, final Cms.Video item, int index) {
        final boolean isFolder = "folder".equalsIgnoreCase(item.tag);
        final LinearLayout row = a.row();
        row.setId(View.generateViewId());
        row.setTag("netdisk-file-row:" + index);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);
        row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        UiCompat.setDefaultFocusHighlightEnabled(row, false);
        row.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));

        int idleTint = isFolder ? 0xff7cc4ff : 0xff4ade80;
        final TextView titleTv = a.text(item.title, 14.5f, 0xfff5f5f7);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TvUiIcon.attach(a, titleTv, isFolder ? TvUiIcon.Kind.FOLDER : TvUiIcon.Kind.FILM, 15, 8);
        row.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        String rem = item.remarks == null ? "" : item.remarks.trim();
        final TextView metaTv =
                a.text(rem.isEmpty() ? (isFolder ? "文件夹" : "播放") : rem, 11.5f, idleTint);
        metaTv.setTypeface(null, Typeface.BOLD);
        metaTv.setSingleLine(true);
        metaTv.setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3));
        metaTv.setBackground(
                TvV17Surface.rounded(
                        isFolder ? 0x220a84ff : 0x2230d158, a.dp(8), Color.TRANSPARENT, 0));
        TvUiIcon.attach(
                a,
                metaTv,
                isFolder ? null : TvUiIcon.Kind.PLAY,
                isFolder ? TvUiIcon.Kind.CHEVRON_RIGHT : null,
                10,
                4);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-2, -2);
        mLp.leftMargin = a.dp(10);
        row.addView(metaTv, mLp);

        styleFileRow(row, titleTv, metaTv, idleTint, false);
        row.setOnFocusChangeListener(
                (v, focused) -> styleFileRow(row, titleTv, metaTv, idleTint, focused));
        row.setOnClickListener(
                v -> {
                    if (isFolder) {
                        folderStack.add(new FolderFrame(item.id, "", item.title));
                        updateBreadcrumbAndUpBtn();
                        loadCurrentFolder(false);
                    } else if (site != null) {
                        a.openListing(site, item);
                    }
                });
        row.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN
                            && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        focusActiveLeftTab();
                        return true;
                    }
                    return false;
                });
        return row;
    }

    private void playDirectVideoItem(TvNetdiskDriveClient.DriveItem clicked, boolean openDetail) {
        if (activeEntry == null || clicked == null) return;
        String folderTitle =
                folderStack.isEmpty()
                        ? activeEntry.title
                        : folderStack.get(folderStack.size() - 1).title;
        TvNetdiskDriveClient.FolderPlaybackBundle bundle =
                TvNetdiskDriveClient.buildFolderEpisodeVideo(
                        activeEntry.driveKey, activeEntry.title, folderTitle, directItems, clicked);
        if (openDetail || bundle.line == null || bundle.line.episodes.isEmpty()) {
            a.openListing(bundle.site, bundle.video);
            return;
        }
        int safeIdx = Math.max(0, Math.min(bundle.episodeIndex, bundle.line.episodes.size() - 1));
        Cms.Episode ep = bundle.line.episodes.get(safeIdx);
        a.resolvePlayer(bundle.site, bundle.video, bundle.line, ep);
    }

    private void showDirectVideoActionMenu(final TvNetdiskDriveClient.DriveItem item) {
        String[] opts = {"立即播放", "查看目录剧集详情页"};
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle(item.name)
                .setItems(
                        opts,
                        (d, which) -> {
                            d.dismiss();
                            playDirectVideoItem(item, which == 1);
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void styleFileRow(
            LinearLayout row,
            TextView titleTv,
            TextView metaTv,
            int idleMetaColor,
            boolean focused) {
        int bg = focused ? 0xfff5f5f7 : 0x16ffffff;
        int border = focused ? 0xffffffff : 0x1cffffff;
        row.setBackground(TvV17Surface.rounded(bg, a.dp(12), border, Math.max(1, a.dp(1))));
        titleTv.setTextColor(focused ? 0xff101218 : 0xfff5f5f7);
        metaTv.setTextColor(focused ? 0xff1e293b : idleMetaColor);
        if (!a.reduced) {
            row.setScaleX(focused ? 1.012f : 1f);
            row.setScaleY(focused ? 1.012f : 1f);
        }
    }

    private void addEmptyFolderBanner() {
        TextView empty = a.text(videoOnlyFilter ? "当前目录下没有可播放的视频文件" : "当前目录为空", 14.5f, 0xa8ebebf5);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(a.dp(16), a.dp(48), a.dp(16), a.dp(48));
        rightListCol.addView(empty, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderUnsupportedDriveHint(final DriveEntry entry) {
        if (rightListCol == null) return;
        rightListCol.removeAllViews();
        rightRowViews.clear();
        statusBannerTv.setText(entry.title + " · 暂未内置直连文件协议");

        TextView msg =
                a.text(
                        entry.title + " 已登录用于片源网盘线路播放。若需直接管理文件并点播，可挂载 AList 媒体库，或在订阅源中包含对应的个人云盘片源。",
                        14f,
                        0xccebebf5);
        msg.setLineSpacing(a.dp(3), 1.05f);
        msg.setPadding(a.dp(12), a.dp(24), a.dp(12), a.dp(18));
        rightListCol.addView(msg, new LinearLayout.LayoutParams(-1, -2));

        Button alistBtn =
                makeHeaderPill(
                        "挂载 / 管理 AList 媒体库",
                        "netdisk-files-hint-alist",
                        true,
                        () -> AlistAccounts.openManager(a, this::render));
        TvUiIcon.attach(a, alistBtn, TvUiIcon.Kind.FOLDER, 13, 6);
        rightListCol.addView(alistBtn, new LinearLayout.LayoutParams(-2, a.dp(40)));
        rightRowViews.add(alistBtn);
    }

    private void renderErrorPane(String message, boolean authExpired, final String driveKey) {
        if (rightListCol == null) return;
        rightListCol.removeAllViews();
        rightRowViews.clear();
        statusBannerTv.setText(message);

        TextView errTv = a.text(message, 14f, 0xffffb4ab);
        errTv.setPadding(a.dp(8), a.dp(24), a.dp(8), a.dp(18));
        rightListCol.addView(errTv, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout actions = a.row();
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        actions.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        Button retryBtn =
                makeHeaderPill(
                        "重试加载", "netdisk-files-retry", false, () -> loadCurrentFolder(false));
        TvUiIcon.attach(a, retryBtn, TvUiIcon.Kind.REFRESH, 12, 5);
        actions.addView(retryBtn, new LinearLayout.LayoutParams(-2, a.dp(40)));
        rightRowViews.add(retryBtn);

        if (authExpired && driveKey != null && !driveKey.isEmpty()) {
            Button reLoginBtn =
                    makeHeaderPill(
                            "立即重新扫码登录",
                            "netdisk-files-relogin",
                            true,
                            () -> {
                                Runnable afterRelogin = () -> loadCurrentFolder(false);
                                if (TvNetdiskDirectQr.supports(driveKey)) {
                                    NetdiskQrBubble.showNativeDirectQrBubble(
                                            a,
                                            retryBtn,
                                            driveKey,
                                            TvNetdiskDriveClient.driveDisplayName(driveKey),
                                            afterRelogin);
                                } else {
                                    a.onBackPressed();
                                }
                            });
            TvUiIcon.attach(a, reLoginBtn, TvUiIcon.Kind.CLOUD, 12, 5);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, a.dp(40));
            rlp.leftMargin = a.dp(12);
            actions.addView(reLoginBtn, rlp);
            rightRowViews.add(reLoginBtn);
        }
        rightListCol.addView(actions, new LinearLayout.LayoutParams(-1, -2));
    }

    private void focusActiveLeftTab() {
        if (leftTabViews.isEmpty()) return;
        int idx = activeEntry != null ? entries.indexOf(activeEntry) : 0;
        if (idx < 0 || idx >= leftTabViews.size()) idx = 0;
        leftTabViews.get(idx).requestFocus();
    }

    private Button makeHeaderPill(String label, String tag, final boolean accent, Runnable action) {
        final Button btn = a.button(label, tag, action);
        btn.setId(View.generateViewId());
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setTextSize(13f);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setPadding(a.dp(14), 0, a.dp(14), 0);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        styleHeaderPill(btn, false, accent);
        btn.setOnFocusChangeListener((v, f) -> styleHeaderPill(btn, f, accent || btn.isSelected()));
        return btn;
    }

    private void styleHeaderPill(Button btn, boolean focused, boolean active) {
        if (focused) FocusMotion.unclipAncestors(btn);
        int bg = focused ? 0xfff5f5f7 : (active ? 0x3a0a84ff : 0x1effffff);
        int fg = focused ? 0xff101218 : (active ? 0xffd8eeff : MainActivity.WHITE);
        int border = focused ? 0xffffffff : (active ? 0x703898ff : 0x26ffffff);
        btn.setBackground(TvV17Surface.rounded(bg, a.dp(999), border, Math.max(1, a.dp(1))));
        btn.setTextColor(fg);
        if (!a.reduced) {
            btn.setScaleX(focused ? 1.03f : 1f);
            btn.setScaleY(focused ? 1.03f : 1f);
        }
    }
}
