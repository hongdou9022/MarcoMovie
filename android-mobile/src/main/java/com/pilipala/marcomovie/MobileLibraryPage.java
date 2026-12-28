package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Redesigned Mobile Library Page ({@code 片库}, Day/Night {@link MobileTheme} + {@link MobileIcons} +
 * {@link MobileMotion}): - Spring-sliding 4-way {@link MobileSectionGroup#segmentedControl}: {@code
 * 历史 · 收藏 · 追剧 · 离线} - Top-right 1-tap vector Cloud Sync status capsule (WebDAV & LAN sync) - Clean
 * borderless Inset Grouped {@code bgCard} lists with {@code 0.5dp} inset hairline dividers, {@link
 * MobileBottomSheet#showConfirm} destructive guards, and 1-tap empty-state CTAs.
 */
final class MobileLibraryPage {
    static final int HISTORY_LAYOUT_LIST = 0;
    static final int HISTORY_LAYOUT_GRID = 1;
    static final int HISTORY_LAYOUT_CARDS = 2;
    static final int HISTORY_LAYOUT_TIMELINE = 3;

    private static final int[] HISTORY_LAYOUT_ICONS = {
        MobileIcons.IC_LAYOUT_LIST,
        MobileIcons.IC_LAYOUT_GRID,
        MobileIcons.IC_LAYOUT_CARDS,
        MobileIcons.IC_LAYOUT_TIMELINE
    };
    private static final String[] HISTORY_LAYOUT_NAMES = {"详情列表", "海报墙", "剧照大卡", "时间轴"};

    private static int selectedWeekday = 0;
    private static final int HISTORY_INITIAL_BATCH = 12;
    private static final int HISTORY_CHUNK_BATCH = 12;
    private static int sHistoryRenderSeq = 0;
    private static final java.util.WeakHashMap<android.view.ViewGroup, Runnable>
            CONTENT_REFRESHERS = new java.util.WeakHashMap<>();

    /**
     * Incrementally refreshes ONLY the list body inside a warm Library tab container without
     * rebuilding the profile header, segmented bar, or outer scroll chrome.
     */
    static boolean refreshContentIfAttached(android.view.ViewGroup container) {
        if (container == null || !UiCompat.isAttached(container)) return false;
        if (MobileRootShell.librarySubTab == 3 && MobileDownloads.refreshIfAttached(container)) {
            return true;
        }
        Runnable refresher = CONTENT_REFRESHERS.get(container);
        if (refresher == null) return false;
        refresher.run();
        return true;
    }

    private MobileLibraryPage() {}

    static int clampHistoryLayout(int raw) {
        return raw >= HISTORY_LAYOUT_LIST && raw <= HISTORY_LAYOUT_TIMELINE
                ? raw
                : HISTORY_LAYOUT_LIST;
    }

    static String historyLayoutLabel(int mode) {
        return HISTORY_LAYOUT_NAMES[clampHistoryLayout(mode)];
    }

    static int computeProgressPercent(long positionMs, long durationMs) {
        if (durationMs <= 0L || positionMs <= 0L) return 0;
        int pct = Math.round((positionMs * 100f) / durationMs);
        return Math.max(1, Math.min(100, pct));
    }

    static String classifyTimelineBucket(long updatedMs, long nowMs) {
        if (updatedMs <= 0L) return "更早";
        long diff = Math.max(0L, nowMs - updatedMs);
        Calendar nowCal = Calendar.getInstance();
        nowCal.setTimeInMillis(nowMs);
        nowCal.set(Calendar.HOUR_OF_DAY, 0);
        nowCal.set(Calendar.MINUTE, 0);
        nowCal.set(Calendar.SECOND, 0);
        nowCal.set(Calendar.MILLISECOND, 0);
        long startOfToday = nowCal.getTimeInMillis();
        long startOfYesterday = startOfToday - 86_400_000L;
        long startOfWeek = startOfToday - 6L * 86_400_000L;
        if (updatedMs >= startOfToday) return "今天";
        if (updatedMs >= startOfYesterday) return "昨天";
        if (updatedMs >= startOfWeek || diff < 7L * 86_400_000L) return "本周";
        return "更早";
    }

    static String formatRelativeWatchTime(long updatedMs, long nowMs) {
        if (updatedMs <= 0L) return "";
        long diffSec = Math.max(0L, (nowMs - updatedMs) / 1000L);
        if (diffSec < 90L) return "刚刚";
        long mins = diffSec / 60L;
        if (mins < 60L) return mins + " 分钟前";
        long hrs = mins / 60L;
        if (hrs < 24L) return hrs + " 小时前";
        long days = hrs / 24L;
        if (days == 1L) return "昨天";
        if (days < 7L) return days + " 天前";
        return (days / 7L) + " 周前";
    }

    static List<MobileEditorialChrome.TopActionSpec> buildLibraryTopActions(
            final MainActivity a, final Runnable onSyncDone) {
        List<MobileEditorialChrome.TopActionSpec> specs = new ArrayList<>(2);
        specs.add(
                new MobileEditorialChrome.TopActionSpec(
                        "library-cloud-drives",
                        null,
                        "云盘中心",
                        MobileIcons.IC_FOLDER,
                        "云盘",
                        false,
                        () -> AccountPanel.show(a)));
        specs.add(
                new MobileEditorialChrome.TopActionSpec(
                        "library-cloud-sync",
                        null,
                        "云同步",
                        MobileIcons.IC_CLOUD_SYNC,
                        "同步",
                        true,
                        () -> CloudSyncDialog.show(a, onSyncDone)));
        return specs;
    }

    static void render(final MobileRootShell shell, final FrameLayout container) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobilePostureLayout.AdaptiveShellSpec adaptive = shell.currentAdaptiveSpec();
        if (selectedWeekday <= 0) selectedWeekday = TrackingRatingService.todayWeekday();

        int stageW = shell.getContentStageWidthPx();
        int padH = a.dp(adaptive.horizontalPaddingDp);
        if (adaptive.contentMaxWidthDp > 0) {
            int extraSide = Math.max(0, (stageW - a.dp(adaptive.contentMaxWidthDp)) / 2);
            padH = Math.max(padH, extraSide);
        }
        final int effectiveContentW = Math.max(a.dp(240), stageW - padH * 2);

        final boolean classicStyle = shell.isClassicChromeStyle();
        LinearLayout page = a.vertical();
        page.setPadding(
                padH,
                classicStyle
                        ? (shell.getTopDockClearancePx() + a.dp(10))
                        : (shell.getPersistentTopBarHeightPx() + a.dp(8)),
                padH,
                0);
        container.addView(page, new FrameLayout.LayoutParams(-1, -1));

        final String[] subNames = {"观影历史", "我的收藏", "追剧日历", "下载管理"};
        final String[] subTags = {null, null, null, "my-downloads"};
        final ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        final LinearLayout listBody = a.vertical();
        listBody.setPadding(
                0,
                a.dp(2),
                0,
                classicStyle
                        ? (shell.getBottomDockClearancePx() + a.dp(24))
                        : (a.navigationBarHeight() + a.dp(116)));
        sv.addView(listBody, new ScrollView.LayoutParams(-1, -2));

        final int[] lastRenderedSub = {-1};
        final Runnable refreshSubTab =
                new Runnable() {
                    @Override
                    public void run() {
                        int cur = MobileRootShell.librarySubTab;
                        int prev = lastRenderedSub[0];
                        lastRenderedSub[0] = cur;
                        listBody.removeAllViews();
                        if (cur == 0) {
                            renderHistoryList(a, adaptive, effectiveContentW, listBody, this);
                        } else if (cur == 1) {
                            renderFavoritesList(a, listBody, this);
                        } else if (cur == 2) {
                            renderFollowCalendar(a, listBody);
                        } else {
                            MobileDownloads.render(a, listBody);
                        }
                        if (prev >= 0 && prev != cur) {
                            sv.scrollTo(0, 0);
                            MobileMotion.animatePageSwap(listBody, cur > prev ? 1 : -1, 10f);
                        }
                    }
                };

        // Mount unified frosted top-right actions (云盘 | 同步) in persistent Top Bar, OR classic
        // inline row
        if (classicStyle) {
            LinearLayout topRow = a.row();
            topRow.setTag("library-classic-header");
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = a.text("我的", 22f, p.textPrimary);
            title.setTypeface(null, Typeface.BOLD);
            topRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

            LinearLayout cloudPill = a.row();
            cloudPill.setTag("library-cloud-drives");
            cloudPill.setGravity(Gravity.CENTER_VERTICAL);
            cloudPill.setPadding(a.dp(11), a.dp(7), a.dp(12), a.dp(7));
            cloudPill.setBackground(MobileTheme.cardBg(a, 999));
            if (!p.isDark) UiCompat.setElevation(cloudPill, a.dp(2f));
            MobileIcons.IconView driveIcon =
                    MobileIcons.create(a, MobileIcons.IC_FOLDER, 14f, p.textPrimary);
            LinearLayout.LayoutParams diLp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
            diLp.rightMargin = a.dp(5);
            cloudPill.addView(driveIcon, diLp);
            TextView cloudLbl = a.text("云盘中心", 12.5f, p.textPrimary);
            cloudLbl.setTypeface(null, Typeface.BOLD);
            cloudPill.addView(cloudLbl);
            MobileMotion.bindPress(cloudPill, 0.94f);
            cloudPill.setOnClickListener(v -> AccountPanel.show(a));
            LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(-2, -2);
            cpLp.rightMargin = a.dp(8);
            topRow.addView(cloudPill, cpLp);

            LinearLayout syncPill = a.row();
            syncPill.setTag("library-cloud-sync");
            syncPill.setGravity(Gravity.CENTER_VERTICAL);
            syncPill.setPadding(a.dp(12), a.dp(7), a.dp(13), a.dp(7));
            syncPill.setBackground(MobileTheme.cardBg(a, 999));
            if (!p.isDark) UiCompat.setElevation(syncPill, a.dp(2f));
            MobileIcons.IconView cloudIcon =
                    MobileIcons.create(a, MobileIcons.IC_CLOUD_SYNC, 15f, p.accent);
            LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(a.dp(15), a.dp(15));
            ciLp.rightMargin = a.dp(6);
            syncPill.addView(cloudIcon, ciLp);
            TextView syncLbl = a.text("云同步", 12.5f, p.accent);
            syncLbl.setTypeface(null, Typeface.BOLD);
            syncPill.addView(syncLbl);
            MobileMotion.bindPress(syncPill, 0.94f);
            syncPill.setOnClickListener(v -> CloudSyncDialog.show(a, refreshSubTab));
            topRow.addView(syncPill);

            page.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
            a.gap(page, 10);
        } else {
            shell.setTopBarActions(buildLibraryTopActions(a, refreshSubTab));
        }

        LinearLayout segBar =
                MobileSectionGroup.segmentedControl(
                        a,
                        subNames,
                        subTags,
                        MobileRootShell.librarySubTab,
                        idx -> {
                            MobileRootShell.librarySubTab = idx;
                            refreshSubTab.run();
                        });

        // Adaptive wide header on unfolded foldables & tablets: Airy Welcome + Segmented bar
        if (adaptive.libraryWideHeader) {
            LinearLayout wideHeader = a.row();
            wideHeader.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout profileWrap = a.vertical();
            MobileProfile.addHeader(a, profileWrap, true);
            LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(0, -2, 1f);
            pwLp.rightMargin = a.dp(16);
            wideHeader.addView(profileWrap, pwLp);
            wideHeader.addView(segBar, new LinearLayout.LayoutParams(0, -2, 1.15f));
            page.addView(wideHeader, new LinearLayout.LayoutParams(-1, -2));
            a.gap(page, 14);
        } else {
            MobileProfile.addHeader(a, page, false);
            page.addView(segBar, new LinearLayout.LayoutParams(-1, -2));
            a.gap(page, 14);
        }

        FrameLayout scrollArea = new FrameLayout(a);
        scrollArea.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        shell.bindReturnToTop(
                scrollArea, sv, () -> shell.updateTopBarScrolled(sv.getScrollY() > a.dp(6)));
        page.addView(scrollArea, new LinearLayout.LayoutParams(-1, 0, 1f));

        CONTENT_REFRESHERS.put(
                container,
                () -> {
                    if (!UiCompat.isAttached(listBody)) return;
                    refreshSubTab.run();
                });

        refreshSubTab.run();
    }

    private static LinearLayout createGroupedListCard(MainActivity a, MobileTheme.Palette p) {
        LinearLayout card = a.vertical();
        card.setBackground(MobileTheme.cardBg(a, 16));
        if (Build.VERSION.SDK_INT >= 21) {
            card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            UiCompat.setClipToOutline(card, true);
        }
        if (!p.isDark) UiCompat.setElevation(card, a.dp(1.5f));
        return card;
    }

    private static void addInsetDivider(
            MainActivity a, LinearLayout card, MobileTheme.Palette p, int leftInsetDp) {
        View divider = new View(a);
        divider.setBackgroundColor(p.hairline);
        LinearLayout.LayoutParams dlp =
                new LinearLayout.LayoutParams(-1, MobileTheme.hairlinePx(a));
        dlp.leftMargin = a.dp(leftInsetDp);
        card.addView(divider, dlp);
    }

    private static void renderEmptyState(
            MainActivity a,
            LinearLayout parent,
            int iconId,
            int badgeTint,
            String headline,
            String subtitle,
            String ctaLabel,
            Runnable onCta) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout box = a.vertical();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(a.dp(24), a.dp(52), a.dp(24), a.dp(48));

        FrameLayout badge = MobileIcons.badge(a, iconId, badgeTint, 50, 24);
        box.addView(badge, new LinearLayout.LayoutParams(a.dp(50), a.dp(50)));
        a.gap(box, 14);

        TextView head = a.text(headline, 15.5f, p.textPrimary);
        head.setTypeface(null, Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        box.addView(head);

        if (subtitle != null && !subtitle.isEmpty()) {
            a.gap(box, 6);
            TextView sub = a.text(subtitle, 13f, p.textSecondary);
            sub.setGravity(Gravity.CENTER);
            sub.setLineSpacing(0, 1.35f);
            box.addView(sub);
        }
        if (ctaLabel != null && !ctaLabel.isEmpty() && onCta != null) {
            a.gap(box, 18);
            TextView cta = a.text(ctaLabel, 13.5f, p.accentOnFill);
            cta.setTypeface(null, Typeface.BOLD);
            cta.setGravity(Gravity.CENTER);
            cta.setPadding(a.dp(22), a.dp(10), a.dp(22), a.dp(10));
            cta.setBackground(MobileTheme.accentPillBg(a, 999));
            MobileMotion.bindPress(cta, 0.94f);
            cta.setOnClickListener(v -> onCta.run());
            box.addView(cta, new LinearLayout.LayoutParams(-2, -2));
        }
        parent.addView(box, new LinearLayout.LayoutParams(-1, -2));
    }

    private static String resolveHistoryDisplayTitle(WatchHistory.Entry e) {
        if (e == null) return "未命名影片";
        if (e.title != null && !e.title.trim().isEmpty()) return e.title.trim();
        if (e.episode != null && !e.episode.trim().isEmpty()) return e.episode.trim();
        if (e.id != null && !e.id.trim().isEmpty()) return e.id.trim();
        return "未命名影片";
    }

    private static Runnable buildHistoryRemoveConfirm(
            final MainActivity a,
            final List<WatchHistory.Entry> rawItems,
            final List<Cms.Site> availableSites,
            final WatchHistory.Entry e,
            final Runnable reload) {
        final String displayTitle = resolveHistoryDisplayTitle(e);
        return () ->
                MobileBottomSheet.showConfirm(
                        a,
                        "移除观看记录？",
                        "将从观看历史中移除《" + displayTitle + "》的播放进度。",
                        "确认移除",
                        true,
                        () ->
                                CloudSyncDialog.removeHistoriesWithTombstone(
                                        a,
                                        CrossSourceHistoryMerger.matchingKeysForRemoval(
                                                rawItems,
                                                e,
                                                availableSites,
                                                CrossSourceHistoryMerger.isEnabled(a)),
                                        reload));
    }

    private static View buildSlimProgressBar(
            MainActivity a, MobileTheme.Palette p, int pct, int heightDp, boolean onDarkArt) {
        FrameLayout track = new FrameLayout(a);
        track.setBackground(
                a.bg(onDarkArt ? 0x45FFFFFF : (p.isDark ? 0x26FFFFFF : 0x1A0F172A), 999));
        float frac = pct > 0 ? Math.max(0.05f, Math.min(1f, pct / 100f)) : 0.08f;
        LinearLayout row = a.row();
        View fill = new View(a);
        fill.setBackground(a.bg(p.accent, 999));
        row.addView(fill, new LinearLayout.LayoutParams(0, -1, frac));
        if (frac < 1f) {
            row.addView(new View(a), new LinearLayout.LayoutParams(0, -1, 1f - frac));
        }
        track.addView(row, new FrameLayout.LayoutParams(-1, -1));
        track.setLayoutParams(new LinearLayout.LayoutParams(-1, a.dp(heightDp)));
        return track;
    }

    private static void renderHistoryList(
            final MainActivity a,
            final MobilePostureLayout.AdaptiveShellSpec adaptive,
            final int effectiveContentW,
            final LinearLayout parent,
            final Runnable reload) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final List<Cms.Site> availableSites = a.config != null ? a.config.sites : null;
        final boolean mergeAcrossSources = CrossSourceHistoryMerger.isEnabled(a);
        final List<WatchHistory.Entry> items = a.collapsedWatchHistory(mergeAcrossSources);
        if (items.isEmpty()) {
            renderEmptyState(
                    a,
                    parent,
                    MobileIcons.IC_HISTORY,
                    p.accent,
                    "暂无观看历史",
                    "播放影片后将自动记录进度，随时接着看",
                    "去发现影片",
                    () -> MobileRootShell.openTab(a, MobileRootShell.TAB_HOME));
            return;
        }
        final List<WatchHistory.Entry> rawItems = a.watchHistory();

        final int activeLayout =
                clampHistoryLayout(
                        a.mobilePrefs().getInt(Prefs.LIBRARY_HISTORY_LAYOUT, HISTORY_LAYOUT_LIST));

        // Toolbar: count + 4-mode layout switcher (详情列表 / 海报墙 / 剧照大卡 / 时间轴) + clear button
        LinearLayout bar = a.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(a.dp(2), 0, a.dp(2), a.dp(10));

        TextView countLabel =
                a.text(
                        "共 " + items.size() + " 部 · " + historyLayoutLabel(activeLayout),
                        12f,
                        p.textSecondary);
        countLabel.setSingleLine(true);
        countLabel.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(countLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout layoutSwitcher = a.row();
        layoutSwitcher.setTag("history-layout-switcher");
        layoutSwitcher.setGravity(Gravity.CENTER_VERTICAL);
        layoutSwitcher.setPadding(a.dp(2.5f), a.dp(2.5f), a.dp(2.5f), a.dp(2.5f));
        layoutSwitcher.setBackground(MobileTheme.pillBg(a, false, 999));

        for (int m = 0; m < HISTORY_LAYOUT_ICONS.length; m++) {
            final int mode = m;
            boolean sel = (mode == activeLayout);
            FrameLayout chip = new FrameLayout(a);
            chip.setTag("history-layout-btn-" + mode);
            chip.setContentDescription(HISTORY_LAYOUT_NAMES[mode]);
            if (sel) {
                chip.setBackground(MobileTheme.cardBg(a, 999));
                if (!p.isDark) UiCompat.setElevation(chip, a.dp(1.5f));
            }
            MobileIcons.IconView ic =
                    MobileIcons.create(
                            a, HISTORY_LAYOUT_ICONS[mode], 14.5f, sel ? p.accent : p.textSecondary);
            ic.setStrokeWidthUnits(sel ? 2.1f : 1.8f);
            chip.addView(
                    ic, new FrameLayout.LayoutParams(a.dp(14.5f), a.dp(14.5f), Gravity.CENTER));
            MobileMotion.bindPress(chip, 0.90f);
            chip.setOnClickListener(
                    v -> {
                        if (mode == activeLayout) return;
                        a.mobilePrefs().edit().putInt(Prefs.LIBRARY_HISTORY_LAYOUT, mode).apply();
                        reload.run();
                    });
            layoutSwitcher.addView(chip, new LinearLayout.LayoutParams(a.dp(32), a.dp(26)));
        }
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(-2, -2);
        lsLp.rightMargin = a.dp(8);
        bar.addView(layoutSwitcher, lsLp);

        FrameLayout clearAll = new FrameLayout(a);
        clearAll.setContentDescription("清空观看历史");
        clearAll.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileIcons.IconView trashIc = MobileIcons.create(a, MobileIcons.IC_TRASH, 14f, p.danger);
        clearAll.addView(trashIc, new FrameLayout.LayoutParams(a.dp(14), a.dp(14), Gravity.CENTER));
        MobileMotion.bindPress(clearAll, 0.90f);
        clearAll.setOnClickListener(
                v ->
                        MobileBottomSheet.showConfirm(
                                a,
                                "清空观看历史？",
                                "此操作将移除本机全部观看进度记录（不会影响已收藏影片）。",
                                "清空全部",
                                true,
                                () -> CloudSyncDialog.clearHistoryWithTombstone(a, reload)));
        bar.addView(clearAll, new LinearLayout.LayoutParams(a.dp(31), a.dp(31)));
        parent.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        long nowMs = System.currentTimeMillis();
        switch (activeLayout) {
            case HISTORY_LAYOUT_GRID:
                renderHistoryPosterGrid(
                        a,
                        p,
                        items,
                        rawItems,
                        availableSites,
                        adaptive.historyColumnsForMode(HISTORY_LAYOUT_GRID),
                        effectiveContentW,
                        parent,
                        reload);
                break;
            case HISTORY_LAYOUT_CARDS:
                renderHistoryWideCards(
                        a,
                        p,
                        items,
                        rawItems,
                        availableSites,
                        adaptive.historyColumnsForMode(HISTORY_LAYOUT_CARDS),
                        nowMs,
                        parent,
                        reload);
                break;
            case HISTORY_LAYOUT_TIMELINE:
                renderHistoryTimeline(
                        a,
                        p,
                        items,
                        rawItems,
                        availableSites,
                        adaptive.historyColumnsForMode(HISTORY_LAYOUT_TIMELINE),
                        nowMs,
                        parent,
                        reload);
                break;
            case HISTORY_LAYOUT_LIST:
            default:
                renderHistoryDetailList(
                        a,
                        p,
                        items,
                        rawItems,
                        availableSites,
                        adaptive.historyColumnsForMode(HISTORY_LAYOUT_LIST),
                        nowMs,
                        parent,
                        reload);
                break;
        }
    }

    /** Mode 0 · 详情列表 (1 col on phone, 2 cols on unfolded foldable & tablet). */
    private static void renderHistoryDetailList(
            final MainActivity a,
            final MobileTheme.Palette p,
            final List<WatchHistory.Entry> items,
            final List<WatchHistory.Entry> rawItems,
            final List<Cms.Site> availableSites,
            final int cols,
            final long nowMs,
            final LinearLayout parent,
            final Runnable reload) {
        final int renderTicket = ++sHistoryRenderSeq;
        final int storedCleanMode = a.mobilePrefs().getInt(Prefs.EPISODE_CLEAN_MODE, 1);
        final int cleanMode =
                MobileDetailScreen.effectiveEpisodeCleanMode(
                        storedCleanMode, AiBetaGate.isUnlocked(a));
        if (cols <= 1) {
            final LinearLayout groupCard = createGroupedListCard(a, p);
            parent.addView(groupCard, new LinearLayout.LayoutParams(-1, -2));
            final int total = items.size();
            final int firstEnd = Math.min(total, HISTORY_INITIAL_BATCH);
            for (int i = 0; i < firstEnd; i++) {
                if (i > 0) addInsetDivider(a, groupCard, p, 76);
                groupCard.addView(
                        buildDetailHistoryRow(
                                a,
                                p,
                                items.get(i),
                                rawItems,
                                availableSites,
                                nowMs,
                                reload,
                                false,
                                cleanMode),
                        new LinearLayout.LayoutParams(-1, -2));
            }
            if (firstEnd < total) {
                final int[] cursor = {firstEnd};
                final Runnable appendChunk =
                        new Runnable() {
                            @Override
                            public void run() {
                                if (renderTicket != sHistoryRenderSeq
                                        || a.isFinishing()
                                        || !UiCompat.isAttached(groupCard)) {
                                    return;
                                }
                                int start = cursor[0];
                                int end = Math.min(total, start + HISTORY_CHUNK_BATCH);
                                for (int i = start; i < end; i++) {
                                    addInsetDivider(a, groupCard, p, 76);
                                    groupCard.addView(
                                            buildDetailHistoryRow(
                                                    a,
                                                    p,
                                                    items.get(i),
                                                    rawItems,
                                                    availableSites,
                                                    nowMs,
                                                    reload,
                                                    false,
                                                    cleanMode),
                                            new LinearLayout.LayoutParams(-1, -2));
                                }
                                cursor[0] = end;
                                if (end < total) {
                                    groupCard.post(this);
                                }
                            }
                        };
                groupCard.post(appendChunk);
            }
            return;
        }
        final int gapPx = a.dp(10);
        final int total = items.size();
        final int firstBatchItems = Math.max(cols * 4, HISTORY_INITIAL_BATCH);
        final int firstEnd = Math.min(total, firstBatchItems);
        appendDetailHistoryGridRange(
                a,
                p,
                items,
                rawItems,
                availableSites,
                cols,
                gapPx,
                nowMs,
                reload,
                cleanMode,
                parent,
                0,
                firstEnd);
        if (firstEnd < total) {
            final int[] cursor = {firstEnd};
            final Runnable appendChunk =
                    new Runnable() {
                        @Override
                        public void run() {
                            if (renderTicket != sHistoryRenderSeq
                                    || a.isFinishing()
                                    || !UiCompat.isAttached(parent)) {
                                return;
                            }
                            int start = cursor[0];
                            int end =
                                    Math.min(
                                            total, start + Math.max(cols * 4, HISTORY_CHUNK_BATCH));
                            appendDetailHistoryGridRange(
                                    a,
                                    p,
                                    items,
                                    rawItems,
                                    availableSites,
                                    cols,
                                    gapPx,
                                    nowMs,
                                    reload,
                                    cleanMode,
                                    parent,
                                    start,
                                    end);
                            cursor[0] = end;
                            if (end < total) {
                                parent.post(this);
                            }
                        }
                    };
            parent.post(appendChunk);
        }
    }

    private static void appendDetailHistoryGridRange(
            MainActivity a,
            MobileTheme.Palette p,
            List<WatchHistory.Entry> items,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            int cols,
            int gapPx,
            long nowMs,
            Runnable reload,
            int cleanMode,
            LinearLayout parent,
            int start,
            int end) {
        for (int i = start; i < end; i += cols) {
            LinearLayout row = a.row();
            row.setBaselineAligned(false);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (c + 1 < cols) lp.rightMargin = gapPx;
                if (i + c < end) {
                    LinearLayout card = createGroupedListCard(a, p);
                    card.addView(
                            buildDetailHistoryRow(
                                    a,
                                    p,
                                    items.get(i + c),
                                    rawItems,
                                    availableSites,
                                    nowMs,
                                    reload,
                                    true,
                                    cleanMode),
                            new LinearLayout.LayoutParams(-1, -2));
                    row.addView(card, lp);
                } else {
                    row.addView(new View(a), lp);
                }
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = gapPx;
            parent.addView(row, rlp);
        }
    }

    private static LinearLayout buildDetailHistoryRow(
            final MainActivity a,
            MobileTheme.Palette p,
            final WatchHistory.Entry e,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            long nowMs,
            Runnable reload,
            boolean compactCard,
            int cleanMode) {
        final String displayTitle = resolveHistoryDisplayTitle(e);
        final Runnable confirmRemove =
                buildHistoryRemoveConfirm(a, rawItems, availableSites, e, reload);

        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
        MobileSectionGroup.bindPressHighlight(row, p.bgPressed);
        row.setOnClickListener(v -> a.resumeHistory(e));
        row.setOnLongClickListener(
                v -> {
                    confirmRemove.run();
                    return true;
                });

        ImageView pic = new ImageView(a);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pic.setBackground(MobileTheme.subtleBg(a, 10));
        pic.setClipToOutline(true);
        if (e.poster != null && !e.poster.isEmpty()) a.poster(e.poster, pic);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(a.dp(52), a.dp(74));
        pLp.rightMargin = a.dp(12);
        row.addView(pic, pLp);

        LinearLayout info = a.vertical();
        LinearLayout topLine = a.row();
        topLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = a.text(displayTitle, 14.5f, p.textPrimary);
        t.setTypeface(null, Typeface.BOLD);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        topLine.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));

        String ago = formatRelativeWatchTime(e.updated, nowMs);
        if (!ago.isEmpty()) {
            TextView agoTv = a.text(ago, 10.5f, p.textTertiary);
            agoTv.setSingleLine(true);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-2, -2);
            aLp.leftMargin = a.dp(6);
            topLine.addView(agoTv, aLp);
        }
        info.addView(topLine, new LinearLayout.LayoutParams(-1, -2));

        String rawSub = a.historyLabel(e);
        TextView sub =
                a.text(
                        MobileHomePage.formatCleanHistoryLabel(
                                rawSub, e.episode, e.title, e.index, cleanMode),
                        12f,
                        p.textSecondary);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, a.dp(4), 0, a.dp(6));
        info.addView(sub);

        int pct = computeProgressPercent(e.position, e.duration);
        info.addView(buildSlimProgressBar(a, p, pct, 3, false));
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!compactCard) {
            FrameLayout delBtn = new FrameLayout(a);
            delBtn.setBackground(MobileTheme.pillBg(a, false, 999));
            MobileIcons.IconView delIcon =
                    MobileIcons.create(a, MobileIcons.IC_TRASH, 15f, p.danger);
            delBtn.addView(
                    delIcon, new FrameLayout.LayoutParams(a.dp(15), a.dp(15), Gravity.CENTER));
            MobileMotion.bindPress(delBtn, 0.90f);
            delBtn.setOnClickListener(v -> confirmRemove.run());
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(a.dp(32), a.dp(32));
            dLp.leftMargin = a.dp(10);
            row.addView(delBtn, dLp);
        }
        return row;
    }

    /** Mode 1 · 海报墙 (3 cols on phone, 4 on foldable/tablet portrait, 5 on tablet landscape). */
    private static void renderHistoryPosterGrid(
            final MainActivity a,
            MobileTheme.Palette p,
            List<WatchHistory.Entry> items,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            int cols,
            int effectiveContentW,
            LinearLayout parent,
            Runnable reload) {
        int safeCols = Math.max(2, cols);
        int gapPx = a.dp(10);
        int availW =
                effectiveContentW > 0
                        ? Math.max(a.dp(240), effectiveContentW)
                        : Math.max(a.dp(240), a.windowWidth() - a.dp(36));
        int cellW = Math.max(a.dp(82), (availW - gapPx * (safeCols - 1)) / safeCols);
        int posterH = Math.round(cellW * 1.46f);

        for (int i = 0; i < items.size(); i += safeCols) {
            LinearLayout row = a.row();
            row.setBaselineAligned(false);
            for (int c = 0; c < safeCols; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (c + 1 < safeCols) lp.rightMargin = gapPx;
                if (i + c < items.size()) {
                    final WatchHistory.Entry e = items.get(i + c);
                    final Runnable confirmRemove =
                            buildHistoryRemoveConfirm(a, rawItems, availableSites, e, reload);
                    int pct = computeProgressPercent(e.position, e.duration);

                    LinearLayout cell = a.vertical();
                    FrameLayout posterFrame = new FrameLayout(a);
                    posterFrame.setBackground(MobileTheme.subtleBg(a, 12));
                    if (Build.VERSION.SDK_INT >= 21) {
                        posterFrame.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
                        UiCompat.setClipToOutline(posterFrame, true);
                    }
                    ImageView pic = new ImageView(a);
                    pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    if (e.poster != null && !e.poster.isEmpty()) a.poster(e.poster, pic);
                    posterFrame.addView(pic, new FrameLayout.LayoutParams(-1, -1));

                    View scrim = new View(a);
                    scrim.setBackground(
                            new GradientDrawable(
                                    GradientDrawable.Orientation.TOP_BOTTOM,
                                    new int[] {0x00000000, 0x8A000000}));
                    posterFrame.addView(
                            scrim, new FrameLayout.LayoutParams(-1, a.dp(42), Gravity.BOTTOM));

                    if (e.episode != null && !e.episode.trim().isEmpty()) {
                        TextView epBadge = a.text(e.episode.trim(), 9.5f, Color.WHITE);
                        epBadge.setTypeface(null, Typeface.BOLD);
                        epBadge.setSingleLine(true);
                        epBadge.setMaxWidth(cellW - a.dp(14));
                        epBadge.setEllipsize(TextUtils.TruncateAt.END);
                        epBadge.setPadding(a.dp(6), a.dp(2.5f), a.dp(6), a.dp(2.5f));
                        epBadge.setBackground(a.bg(0xA60E1118, 7));
                        FrameLayout.LayoutParams ebLp =
                                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
                        ebLp.setMargins(a.dp(6), a.dp(6), a.dp(6), 0);
                        posterFrame.addView(epBadge, ebLp);
                    }

                    FrameLayout barHolder = new FrameLayout(a);
                    barHolder.setPadding(a.dp(7), 0, a.dp(7), a.dp(7));
                    barHolder.addView(
                            buildSlimProgressBar(a, p, pct, 3, true),
                            new FrameLayout.LayoutParams(-1, a.dp(3), Gravity.BOTTOM));
                    posterFrame.addView(
                            barHolder, new FrameLayout.LayoutParams(-1, a.dp(14), Gravity.BOTTOM));

                    cell.addView(posterFrame, new LinearLayout.LayoutParams(-1, posterH));

                    TextView title = a.text(resolveHistoryDisplayTitle(e), 12.5f, p.textPrimary);
                    title.setTypeface(null, Typeface.BOLD);
                    title.setSingleLine(true);
                    title.setEllipsize(TextUtils.TruncateAt.END);
                    title.setPadding(a.dp(2), a.dp(6), a.dp(2), 0);
                    cell.addView(title);

                    TextView sub =
                            a.text(pct > 0 ? ("已看 " + pct + "%") : "点击续播", 10.5f, p.textSecondary);
                    sub.setSingleLine(true);
                    sub.setPadding(a.dp(2), a.dp(1.5f), a.dp(2), 0);
                    cell.addView(sub);

                    MobileMotion.bindPress(cell, 0.95f);
                    cell.setOnClickListener(v -> a.resumeHistory(e));
                    cell.setOnLongClickListener(
                            v -> {
                                confirmRemove.run();
                                return true;
                            });
                    row.addView(cell, lp);
                } else {
                    row.addView(new View(a), lp);
                }
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = a.dp(12);
            parent.addView(row, rlp);
        }
    }

    /** Mode 2 · 剧照大卡 (2 cols on phone, 3 on foldable/tablet portrait, 4 on tablet landscape). */
    private static void renderHistoryWideCards(
            final MainActivity a,
            MobileTheme.Palette p,
            List<WatchHistory.Entry> items,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            int cols,
            long nowMs,
            LinearLayout parent,
            Runnable reload) {
        int safeCols = Math.max(2, cols);
        int gapPx = a.dp(10);
        for (int i = 0; i < items.size(); i += safeCols) {
            LinearLayout row = a.row();
            row.setBaselineAligned(false);
            for (int c = 0; c < safeCols; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (c + 1 < safeCols) lp.rightMargin = gapPx;
                if (i + c < items.size()) {
                    final WatchHistory.Entry e = items.get(i + c);
                    final Runnable confirmRemove =
                            buildHistoryRemoveConfirm(a, rawItems, availableSites, e, reload);
                    int pct = computeProgressPercent(e.position, e.duration);

                    LinearLayout card = createGroupedListCard(a, p);
                    FrameLayout artBox = new FrameLayout(a);
                    artBox.setBackgroundColor(p.bgSubtle);
                    ImageView pic = new ImageView(a);
                    pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    if (e.poster != null && !e.poster.isEmpty()) a.poster(e.poster, pic);
                    artBox.addView(pic, new FrameLayout.LayoutParams(-1, -1));

                    View scrim = new View(a);
                    scrim.setBackground(
                            new GradientDrawable(
                                    GradientDrawable.Orientation.TOP_BOTTOM,
                                    new int[] {0x24000000, 0x9E0A0C12}));
                    artBox.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

                    if (e.episode != null && !e.episode.trim().isEmpty()) {
                        TextView ep = a.text(e.episode.trim(), 10f, Color.WHITE);
                        ep.setTypeface(null, Typeface.BOLD);
                        ep.setSingleLine(true);
                        ep.setPadding(a.dp(7), a.dp(3), a.dp(7), a.dp(3));
                        ep.setBackground(a.bg(0x9E0E1118, 8));
                        FrameLayout.LayoutParams epLp =
                                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
                        epLp.setMargins(a.dp(8), a.dp(8), a.dp(8), 0);
                        artBox.addView(ep, epLp);
                    }

                    FrameLayout playOrb = new FrameLayout(a);
                    playOrb.setBackground(MobileTheme.unifiedChromeBg(a, true, 999f));
                    MobileIcons.IconView playIc =
                            MobileIcons.create(a, MobileIcons.IC_PLAY, 12.5f, Color.WHITE);
                    playOrb.addView(
                            playIc,
                            new FrameLayout.LayoutParams(a.dp(12.5f), a.dp(12.5f), Gravity.CENTER));
                    FrameLayout.LayoutParams poLp =
                            new FrameLayout.LayoutParams(
                                    a.dp(30), a.dp(30), Gravity.BOTTOM | Gravity.RIGHT);
                    poLp.setMargins(0, 0, a.dp(8), a.dp(8));
                    artBox.addView(playOrb, poLp);

                    card.addView(artBox, new LinearLayout.LayoutParams(-1, a.dp(106)));

                    LinearLayout meta = a.vertical();
                    meta.setPadding(a.dp(10), a.dp(9), a.dp(10), a.dp(10));
                    TextView title = a.text(resolveHistoryDisplayTitle(e), 13.5f, p.textPrimary);
                    title.setTypeface(null, Typeface.BOLD);
                    title.setSingleLine(true);
                    title.setEllipsize(TextUtils.TruncateAt.END);
                    meta.addView(title);

                    LinearLayout subRow = a.row();
                    subRow.setPadding(0, a.dp(3), 0, a.dp(7));
                    String ago = formatRelativeWatchTime(e.updated, nowMs);
                    TextView agoTv = a.text(ago.isEmpty() ? "近期观看" : ago, 10.5f, p.textSecondary);
                    agoTv.setSingleLine(true);
                    subRow.addView(agoTv, new LinearLayout.LayoutParams(0, -2, 1f));
                    if (pct > 0) {
                        TextView pctTv = a.text(pct + "%", 10.5f, p.accent);
                        pctTv.setTypeface(null, Typeface.BOLD);
                        subRow.addView(pctTv);
                    }
                    meta.addView(subRow, new LinearLayout.LayoutParams(-1, -2));
                    meta.addView(buildSlimProgressBar(a, p, pct, 3, false));
                    card.addView(meta, new LinearLayout.LayoutParams(-1, -2));

                    MobileMotion.bindPress(card, 0.96f);
                    card.setOnClickListener(v -> a.resumeHistory(e));
                    card.setOnLongClickListener(
                            v -> {
                                confirmRemove.run();
                                return true;
                            });
                    row.addView(card, lp);
                } else {
                    row.addView(new View(a), lp);
                }
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = gapPx;
            parent.addView(row, rlp);
        }
    }

    /** Mode 3 · 分组时间轴 (今天 / 昨天 / 本周 / 更早; 1 col phone, 2 cols foldable/tablet). */
    private static void renderHistoryTimeline(
            final MainActivity a,
            MobileTheme.Palette p,
            List<WatchHistory.Entry> items,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            int cols,
            long nowMs,
            LinearLayout parent,
            Runnable reload) {
        Map<String, List<WatchHistory.Entry>> buckets = new LinkedHashMap<>();
        buckets.put("今天", new ArrayList<>());
        buckets.put("昨天", new ArrayList<>());
        buckets.put("本周", new ArrayList<>());
        buckets.put("更早", new ArrayList<>());
        for (WatchHistory.Entry e : items) {
            String key = classifyTimelineBucket(e.updated, nowMs);
            List<WatchHistory.Entry> list = buckets.get(key);
            if (list != null) list.add(e);
        }

        for (Map.Entry<String, List<WatchHistory.Entry>> grp : buckets.entrySet()) {
            List<WatchHistory.Entry> list = grp.getValue();
            if (list.isEmpty()) continue;

            LinearLayout header = a.row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(7));
            View dot = new View(a);
            dot.setBackground(a.bg(p.accent, 999));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(a.dp(7), a.dp(7));
            dotLp.rightMargin = a.dp(8);
            header.addView(dot, dotLp);

            TextView gTitle = a.text(grp.getKey(), 13f, p.textPrimary);
            gTitle.setTypeface(null, Typeface.BOLD);
            header.addView(gTitle);

            TextView gCount = a.text("  " + list.size() + " 部", 11.5f, p.textTertiary);
            header.addView(gCount);
            parent.addView(header, new LinearLayout.LayoutParams(-1, -2));

            if (cols <= 1) {
                LinearLayout card = createGroupedListCard(a, p);
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) addInsetDivider(a, card, p, 58);
                    card.addView(
                            buildTimelineHistoryRow(
                                    a, p, list.get(i), rawItems, availableSites, reload),
                            new LinearLayout.LayoutParams(-1, -2));
                }
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, -2);
                cLp.bottomMargin = a.dp(12);
                parent.addView(card, cLp);
            } else {
                int gapPx = a.dp(10);
                for (int i = 0; i < list.size(); i += cols) {
                    LinearLayout row = a.row();
                    row.setBaselineAligned(false);
                    for (int c = 0; c < cols; c++) {
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                        if (c + 1 < cols) lp.rightMargin = gapPx;
                        if (i + c < list.size()) {
                            LinearLayout card = createGroupedListCard(a, p);
                            card.addView(
                                    buildTimelineHistoryRow(
                                            a,
                                            p,
                                            list.get(i + c),
                                            rawItems,
                                            availableSites,
                                            reload),
                                    new LinearLayout.LayoutParams(-1, -2));
                            row.addView(card, lp);
                        } else {
                            row.addView(new View(a), lp);
                        }
                    }
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                    rlp.bottomMargin = a.dp(10);
                    parent.addView(row, rlp);
                }
            }
        }
    }

    private static LinearLayout buildTimelineHistoryRow(
            final MainActivity a,
            MobileTheme.Palette p,
            final WatchHistory.Entry e,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            Runnable reload) {
        final Runnable confirmRemove =
                buildHistoryRemoveConfirm(a, rawItems, availableSites, e, reload);
        int pct = computeProgressPercent(e.position, e.duration);

        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        MobileSectionGroup.bindPressHighlight(row, p.bgPressed);
        row.setOnClickListener(v -> a.resumeHistory(e));
        row.setOnLongClickListener(
                v -> {
                    confirmRemove.run();
                    return true;
                });

        ImageView pic = new ImageView(a);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pic.setBackground(MobileTheme.subtleBg(a, 8));
        pic.setClipToOutline(true);
        if (e.poster != null && !e.poster.isEmpty()) a.poster(e.poster, pic);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(a.dp(38), a.dp(50));
        pLp.rightMargin = a.dp(11);
        row.addView(pic, pLp);

        LinearLayout col = a.vertical();
        LinearLayout top = a.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = a.text(resolveHistoryDisplayTitle(e), 13.5f, p.textPrimary);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        if (pct > 0) {
            TextView pctTv = a.text(pct + "%", 11f, p.accent);
            pctTv.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams pctLp = new LinearLayout.LayoutParams(-2, -2);
            pctLp.leftMargin = a.dp(8);
            top.addView(pctTv, pctLp);
        }
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout bot = a.row();
        bot.setGravity(Gravity.CENTER_VERTICAL);
        bot.setPadding(0, a.dp(5), 0, 0);
        String epStr = e.episode != null && !e.episode.trim().isEmpty() ? e.episode.trim() : "继续观看";
        TextView epTv = a.text(epStr, 11f, p.textSecondary);
        epTv.setSingleLine(true);
        epTv.setMaxWidth(a.dp(106));
        epTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(-2, -2);
        epLp.rightMargin = a.dp(8);
        bot.addView(epTv, epLp);

        View prog = buildSlimProgressBar(a, p, pct, 3, false);
        bot.addView(prog, new LinearLayout.LayoutParams(0, a.dp(3), 1f));
        col.addView(bot, new LinearLayout.LayoutParams(-1, -2));

        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    private static void renderFavoritesList(
            final MainActivity a, LinearLayout parent, final Runnable reload) {
        MobileTheme.Palette p = MobileTheme.of(a);
        List<Favorites.Entry> favs = Favorites.read(a.prefs.getString(Prefs.FAVORITES, "[]"));
        if (favs.isEmpty()) {
            renderEmptyState(
                    a,
                    parent,
                    MobileIcons.IC_HEART,
                    p.danger,
                    "暂无收藏影片",
                    "看到喜欢的影视作品，点一下详情页右上角爱心即可收藏",
                    "去发现影片",
                    () -> MobileRootShell.openTab(a, MobileRootShell.TAB_HOME));
            return;
        }

        LinearLayout groupCard = createGroupedListCard(a, p);
        for (int i = 0; i < favs.size(); i++) {
            final Favorites.Entry f = favs.get(i);
            if (i > 0) addInsetDivider(a, groupCard, p, 76);

            LinearLayout row = a.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
            MobileSectionGroup.bindPressHighlight(row, p.bgPressed);
            Runnable confirmRemoveFavorite =
                    () ->
                            MobileBottomSheet.showConfirm(
                                    a,
                                    "取消收藏影片？",
                                    "将把《" + f.title + "》移出收藏列表。",
                                    "取消收藏",
                                    true,
                                    () ->
                                            CloudSyncDialog.removeFavoriteWithTombstone(
                                                    a, f.site, f.id, reload));
            final ImageView pic = new ImageView(a);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            pic.setBackground(MobileTheme.subtleBg(a, 10));
            pic.setClipToOutline(true);
            if (f.poster != null && !f.poster.isEmpty()) a.poster(f.poster, pic);

            row.setOnClickListener(
                    v -> {
                        if (PersonalNetdiskBrowser.tryOpenPersonalCloudEntry(a, f.site, f.id)) {
                            return;
                        }
                        Cms.Site targetSite = null;
                        if (a.config != null) {
                            for (Cms.Site s : a.config.sites) {
                                if (s.key.equals(f.site)) {
                                    targetSite = s;
                                    break;
                                }
                            }
                        }
                        if (targetSite == null) {
                            MobileRootShell.openSearch(a, f.title);
                            return;
                        }
                        final Cms.Site resolvedSite = targetSite;
                        final Cms.Video vid = f.video();
                        MobilePosterTransition.openDetailFromCard(
                                a, resolvedSite, vid, pic, 10f, false);
                    });
            row.setOnLongClickListener(
                    v -> {
                        confirmRemoveFavorite.run();
                        return true;
                    });

            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(a.dp(52), a.dp(74));
            pLp.rightMargin = a.dp(12);
            row.addView(pic, pLp);

            LinearLayout info = a.vertical();
            TextView t = a.text(f.title, 14.5f, p.textPrimary);
            t.setTypeface(null, Typeface.BOLD);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(t);

            String siteDisplay = f.site;
            if (a.config != null) {
                for (Cms.Site s : a.config.sites) {
                    if (s.key.equals(f.site)) {
                        siteDisplay = s.name;
                        break;
                    }
                }
            }
            TextView sub = a.text("来源：" + siteDisplay, 12f, p.textSecondary);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setPadding(0, a.dp(4), 0, 0);
            info.addView(sub);
            row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

            FrameLayout removeBtn = new FrameLayout(a);
            removeBtn.setBackground(MobileTheme.pillBg(a, false, 999));
            MobileIcons.IconView heartIcon =
                    MobileIcons.create(a, MobileIcons.IC_HEART_FILLED, 15f, p.danger);
            removeBtn.addView(
                    heartIcon, new FrameLayout.LayoutParams(a.dp(15), a.dp(15), Gravity.CENTER));
            MobileMotion.bindPress(removeBtn, 0.90f);
            removeBtn.setOnClickListener(v -> confirmRemoveFavorite.run());
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(a.dp(32), a.dp(32));
            dLp.leftMargin = a.dp(10);
            row.addView(removeBtn, dLp);

            groupCard.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        parent.addView(groupCard, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void renderFollowCalendar(final MainActivity a, final LinearLayout parent) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final String[] dayLabels = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        HorizontalScrollView dayHsv = new HorizontalScrollView(a);
        dayHsv.setHorizontalScrollBarEnabled(false);
        final LinearLayout dayRow = a.row();
        dayHsv.addView(dayRow);
        parent.addView(dayHsv, new LinearLayout.LayoutParams(-1, -2));
        a.gap(parent, 12);

        final LinearLayout itemsBox = a.vertical();
        parent.addView(itemsBox, new LinearLayout.LayoutParams(-1, -2));
        final java.util.List<TrackingRatingService.CalendarEntry> entries =
                new java.util.ArrayList<>();
        final TextView status = a.text("正在获取本周放送排期…", 12, p.textSecondary);
        final TextView add = a.text("＋ 添加我的追剧排期", 14, p.accent);
        add.setGravity(Gravity.CENTER);
        parent.addView(add, 0, new LinearLayout.LayoutParams(-1, a.dp(42)));
        parent.addView(status, new LinearLayout.LayoutParams(-1, -2));
        final Runnable renderDay =
                new Runnable() {
                    @Override
                    public void run() {
                        dayRow.removeAllViews();
                        for (int d = 1; d <= 7; d++) {
                            final int dayNum = d;
                            boolean sel = (d == selectedWeekday);
                            TextView pill =
                                    a.text(
                                            dayLabels[d - 1],
                                            12.5f,
                                            sel ? p.accent : p.textSecondary);
                            pill.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                            pill.setPadding(a.dp(13), a.dp(6), a.dp(13), a.dp(6));
                            pill.setBackground(MobileTheme.pillBg(a, sel, 999));
                            MobileMotion.bindPress(pill, 0.94f);
                            pill.setOnClickListener(
                                    v -> {
                                        selectedWeekday = dayNum;
                                        run();
                                    });
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                            lp.rightMargin = a.dp(7);
                            dayRow.addView(pill, lp);
                        }

                        itemsBox.removeAllViews();
                        LinearLayout groupCard = createGroupedListCard(a, p);
                        int shown = 0;
                        List<TrackingRatingService.CalendarEntry> all = new java.util.ArrayList<>();
                        org.json.JSONObject saved = savedSchedule(a);
                        for (java.util.Iterator<String> it = saved.keys(); it.hasNext(); ) {
                            String title = it.next();
                            all.add(
                                    new TrackingRatingService.CalendarEntry(
                                            saved.optInt(title), title, "长按编辑排期", "", 0, "我的追剧"));
                        }
                        all.addAll(entries);
                        for (final TrackingRatingService.CalendarEntry ce : all) {
                            if (ce.weekday != selectedWeekday) continue;
                            if (shown > 0) addInsetDivider(a, groupCard, p, 74);
                            shown++;

                            LinearLayout row = a.row();
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
                            MobileSectionGroup.bindPressHighlight(row, p.bgPressed);
                            row.setOnClickListener(v -> MobileRootShell.openSearch(a, ce.title));

                            if ("我的追剧".equals(ce.sourceBadge)) {
                                row.setOnLongClickListener(
                                        v -> {
                                            editSchedule(a, ce.title, ce.weekday, dayLabels, this);
                                            return true;
                                        });
                            }
                            ImageView pic = new ImageView(a);
                            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
                            pic.setBackground(MobileTheme.subtleBg(a, 10));
                            pic.setClipToOutline(true);
                            if (ce.posterUrl != null && !ce.posterUrl.isEmpty()) {
                                a.poster(ce.posterUrl, pic);
                            }
                            LinearLayout.LayoutParams pLp =
                                    new LinearLayout.LayoutParams(a.dp(50), a.dp(70));
                            pLp.rightMargin = a.dp(12);
                            row.addView(pic, pLp);

                            LinearLayout info = a.vertical();
                            TextView t = a.text(ce.title, 14.5f, p.textPrimary);
                            t.setTypeface(null, Typeface.BOLD);
                            t.setSingleLine(true);
                            t.setEllipsize(TextUtils.TruncateAt.END);
                            info.addView(t);

                            String meta =
                                    ce.sourceBadge
                                            + (ce.subtitle.isEmpty() ? "" : (" · " + ce.subtitle))
                                            + (ce.rating > 0
                                                    ? String.format(
                                                            Locale.US, " · %.1f 分", ce.rating)
                                                    : "");
                            TextView sub = a.text(meta, 12f, p.accent);
                            sub.setSingleLine(true);
                            sub.setEllipsize(TextUtils.TruncateAt.END);
                            sub.setPadding(0, a.dp(4), 0, 0);
                            info.addView(sub);
                            row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

                            TextView searchTag = a.text("搜源", 12f, p.textSecondary);
                            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-2, -2);
                            stLp.leftMargin = a.dp(8);
                            stLp.rightMargin = a.dp(4);
                            row.addView(searchTag, stLp);

                            MobileIcons.IconView chev =
                                    MobileIcons.create(
                                            a, MobileIcons.IC_CHEVRON_RIGHT, 13f, p.textTertiary);
                            row.addView(chev, new LinearLayout.LayoutParams(a.dp(13), a.dp(13)));

                            groupCard.addView(row, new LinearLayout.LayoutParams(-1, -2));
                        }
                        if (shown == 0) {
                            renderEmptyState(
                                    a,
                                    itemsBox,
                                    MobileIcons.IC_STAR,
                                    p.accent,
                                    "当天暂无追剧排期",
                                    "可以添加自己追的剧，或切换星期查看放送安排",
                                    null,
                                    null);
                        } else {
                            itemsBox.addView(groupCard, new LinearLayout.LayoutParams(-1, -2));
                        }
                    }
                };
        add.setOnClickListener(v -> editSchedule(a, "", selectedWeekday, dayLabels, renderDay));
        renderDay.run();
        Runnable fetch =
                () -> {
                    status.setText("正在获取本周放送排期…");
                    status.setEnabled(false);
                    TrackingRatingService.fetchFollowCalendarAsync(
                            a,
                            result -> {
                                if (!UiCompat.isAttached(itemsBox)) return;
                                entries.clear();
                                entries.addAll(result);
                                status.setText(
                                        result.isEmpty() ? "未取得在线排期 · 点击重试" : "本周在线排期 · 点击刷新");
                                status.setEnabled(true);
                                renderDay.run();
                            });
                };
        status.setOnClickListener(v -> fetch.run());
        fetch.run();
    }

    private static org.json.JSONObject savedSchedule(MainActivity a) {
        try {
            return new org.json.JSONObject(a.mobilePrefs().getString("follow_weekly", "{}"));
        } catch (org.json.JSONException ignored) {
            return new org.json.JSONObject();
        }
    }

    private static void editSchedule(
            MainActivity a, String original, int day, String[] labels, Runnable refresh) {
        LinearLayout fields = a.vertical();
        fields.setPadding(a.dp(20), 0, a.dp(20), 0);
        android.widget.AutoCompleteTextView title = new android.widget.AutoCompleteTextView(a);
        title.setSingleLine(true);
        title.setHint("输入剧名或选择收藏");
        java.util.List<String> favorites = new java.util.ArrayList<>();
        for (Favorites.Entry entry : Favorites.read(a.prefs.getString(Prefs.FAVORITES, "[]")))
            favorites.add(entry.title);
        title.setAdapter(
                new android.widget.ArrayAdapter<>(
                        a, android.R.layout.simple_dropdown_item_1line, favorites));
        title.setOnClickListener(v -> title.showDropDown());
        title.setText(original, false);
        fields.addView(title);
        android.widget.Spinner days = new android.widget.Spinner(a);
        days.setAdapter(
                new android.widget.ArrayAdapter<>(
                        a, android.R.layout.simple_spinner_dropdown_item, labels));
        days.setSelection(day - 1);
        fields.addView(days);
        android.app.AlertDialog.Builder editor =
                new android.app.AlertDialog.Builder(a)
                        .setTitle(original.isEmpty() ? "添加每周追剧" : "编辑每周追剧")
                        .setView(fields)
                        .setNegativeButton("取消", null)
                        .setPositiveButton("保存", null);
        if (!original.isEmpty())
            editor.setNeutralButton(
                    "移除",
                    (d, w) -> {
                        org.json.JSONObject saved = savedSchedule(a);
                        saved.remove(original);
                        a.mobilePrefs().edit().putString("follow_weekly", saved.toString()).apply();
                        refresh.run();
                    });
        android.app.AlertDialog dialog = editor.create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().getDecorView().setTag("app-dialog");
        }
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().getDecorView().setTag("app-dialog");
        }
        dialog.getButton(-1)
                .setOnClickListener(
                        v -> {
                            String value = title.getText().toString().trim();
                            if (value.isEmpty()) {
                                title.setError("请输入剧名");
                                return;
                            }
                            int next = days.getSelectedItemPosition() + 1;
                            org.json.JSONObject saved = savedSchedule(a);
                            if (!original.isEmpty()) saved.remove(original);
                            try {
                                saved.put(value, next);
                            } catch (org.json.JSONException e) {
                                return;
                            }
                            a.mobilePrefs()
                                    .edit()
                                    .putString("follow_weekly", saved.toString())
                                    .apply();
                            selectedWeekday = next;
                            dialog.dismiss();
                            refresh.run();
                        });
    }
}
