package com.cloud.movie;

import com.cloud.movie.schedule.SeriesSchedule;
import com.cloud.movie.schedule.SeriesSchedule.Entry;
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
 * 历史 · 收藏 · 追剧 · 离线} - History management actions - Clean
 * borderless Inset Grouped {@code bgCard} lists with {@code 0.5dp} inset hairline dividers, {@link
 * MobileBottomSheet#showConfirm} destructive guards, and 1-tap empty-state CTAs.
 */
final class MobileLibraryPage {
    static final String FAVORITE_GUIDE = "点开海报，在播放器下方点「收藏」星标。全屏时先点左上角返回。";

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

    // Reserve room for the three tabs or the classic title. Drop decorations before labels.
    static List<MobileEditorialChrome.TopActionSpec> buildLibraryTopActions(
            Runnable browse, Runnable onRecords, boolean classic, float widthDp, float fontScale) {
        float scale = Math.max(1f, fontScale);
        boolean icons = widthDp >= (classic ? 100 + 96 * scale : 120 + 140 * scale);
        boolean longDrive = classic && widthDp >= 100 + 122 * scale;
        List<MobileEditorialChrome.TopActionSpec> specs = new ArrayList<>(2);
        if (browse != null) {
            specs.add(
                    new MobileEditorialChrome.TopActionSpec(
                            "library-cloud-drives",
                            null,
                            "我的云盘",
                            icons ? MobileIcons.IC_FOLDER : 0,
                            longDrive ? "云盘文件" : "云盘",
                            false,
                            browse));
        }
        specs.add(
                new MobileEditorialChrome.TopActionSpec(
                        "library-cloud-sync",
                        null,
                        "同步，记录与同步",
                        icons ? MobileIcons.IC_HISTORY : 0,
                        "同步",
                        true,
                        onRecords));
        return specs;
    }

    private static View classicAction(
            MainActivity a, MobileTheme.Palette p, MobileEditorialChrome.TopActionSpec action) {
        LinearLayout pill = a.row();
        pill.setTag(action.rootTag);
        pill.setContentDescription(action.contentDesc);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(a.dp(11), a.dp(7), a.dp(11), a.dp(7));
        pill.setMinimumHeight(a.dp(48));
        pill.setMinimumWidth(a.dp(48));
        pill.setFocusable(true);
        pill.setBackground(MobileTheme.cardBg(a, 999));
        if (!p.isDark) UiCompat.setElevation(pill, a.dp(2f));
        int ink =
                action.accentHighlight
                        ? MobileTheme.readableText(p.accent, p.bgCard)
                        : p.textPrimary;
        TextView label = a.text(action.label, 12.5f, ink);
        if (action.iconId != 0) {
            pill.addView(
                    MobileIcons.create(a, action.iconId, 15f, ink),
                    new LinearLayout.LayoutParams(a.dp(15), a.dp(15)));
            label.setPadding(a.dp(5), 0, 0, 0);
        }
        label.setSingleLine(true);
        label.setTypeface(null, Typeface.BOLD);
        pill.addView(label);
        MobileMotion.bindPress(pill, 0.94f);
        pill.setOnClickListener(v -> action.onClick.run());
        return pill;
    }

    static void render(final MobileRootShell shell, final FrameLayout container) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobilePostureLayout.AdaptiveShellSpec adaptive = shell.currentAdaptiveSpec();
        // Day zero is the account watch list, independent of the public weekly schedule.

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
                        shell.refreshDynamicPill(false);
                        int cur = MobileRootShell.librarySubTab;
                        int prev = lastRenderedSub[0];
                        lastRenderedSub[0] = cur;
                        View focused = prev == cur ? listBody.findFocus() : null;
                        Object tag = focused == null ? null : focused.getTag();
                        int offset = sv.getScrollY();
                        shell.bindLibraryList(this);
                        ImageLoader.detachImageViews(listBody);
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
                        if (prev == cur) {
                            View target = tag == null ? null : listBody.findViewWithTag(tag);
                            if (target != null) target.requestFocus();
                            sv.scrollTo(0, offset);
                        } else if (prev >= 0) {
                            sv.scrollTo(0, 0);
                            MobileMotion.animatePageSwap(listBody, cur > prev ? 1 : -1, 10f);
                        }
                    }
                };

        Runnable records =
                () -> {
                    if (!UiCompat.isAttached(listBody)) return;
                    // The projection may have already refreshed this tab before the manual reply.
                    MobileHistorySettings.showFromLibrary(a, shell::refreshVisibleLibrary);
                };
        final LinearLayout topRow = classicStyle ? a.row() : null;
        if (classicStyle) {
            topRow.setTag("library-classic-header");
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = a.text("我的", 22f, p.textPrimary);
            title.setTypeface(null, Typeface.BOLD);
            topRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
            page.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
            a.gap(page, 10);
        }
        final float headerWidth =
                (stageW - 2 * padH) / a.getResources().getDisplayMetrics().density;
        MobileDriveFiles.bind(
                a,
                page,
                browse -> {
                    List<MobileEditorialChrome.TopActionSpec> actions =
                            buildLibraryTopActions(
                                    browse,
                                    records,
                                    classicStyle,
                                    headerWidth,
                                    a.getResources().getConfiguration().fontScale);
                    if (!classicStyle) {
                        shell.setLibraryTopActions(actions);
                        return;
                    }
                    if (topRow.getChildCount() > 1)
                        topRow.removeViews(1, topRow.getChildCount() - 1);
                    for (int i = 0; i < actions.size(); i++) {
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                        if (i > 0) lp.leftMargin = a.dp(8);
                        topRow.addView(classicAction(a, p, actions.get(i)), lp);
                    }
                });

        LinearLayout segBar =
                MobileSectionGroup.segmentedControl(
                        a,
                        subNames,
                        subTags,
                        MobileRootShell.librarySubTab,
                        idx -> {
                            shell.selectLibrarySubTab(idx);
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
        final List<WatchHistory.Entry> rawItems = a.watchHistory();
        final List<WatchHistory.Entry> items =
                CrossSourceHistoryMerger.collapseForDisplay(
                        rawItems, availableSites, CrossSourceHistoryMerger.isEnabled(a));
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
        layoutSwitcher.setBackground(MobileTheme.subtleBg(a, 999));

        for (int m = 0; m < HISTORY_LAYOUT_ICONS.length; m++) {
            final int mode = m;
            boolean sel = (mode == activeLayout);
            FrameLayout chip = new FrameLayout(a);
            chip.setTag("history-layout-btn-" + mode);
            chip.setContentDescription(HISTORY_LAYOUT_NAMES[mode]);
            chip.setSelected(sel);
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
        clearAll.setBackground(MobileTheme.subtleBg(a, 999));
        MobileIcons.IconView trashIc = MobileIcons.create(a, MobileIcons.IC_TRASH, 14f, p.danger);
        clearAll.addView(trashIc, new FrameLayout.LayoutParams(a.dp(14), a.dp(14), Gravity.CENTER));
        MobileMotion.bindPress(clearAll, 0.90f);
        clearAll.setOnClickListener(
                v ->
                        MobileBottomSheet.showConfirm(
                                a,
                                "清空观看历史？",
                                a.privateMode
                                        ? "清空此空间的观看历史，收藏不受影响。"
                                        : MobileHistorySettings.CLEAR_NOTE,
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
            MobileTheme.Palette p,
            List<WatchHistory.Entry> items,
            List<WatchHistory.Entry> rawItems,
            List<Cms.Site> availableSites,
            int cols,
            long nowMs,
            LinearLayout parent,
            Runnable reload) {
        if (cols <= 1) {
            LinearLayout groupCard = createGroupedListCard(a, p);
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) addInsetDivider(a, groupCard, p, 76);
                groupCard.addView(
                        buildDetailHistoryRow(
                                a, p, items.get(i), rawItems, availableSites, nowMs, reload, false),
                        new LinearLayout.LayoutParams(-1, -2));
            }
            parent.addView(groupCard, new LinearLayout.LayoutParams(-1, -2));
            return;
        }
        int gapPx = a.dp(10);
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = a.row();
            row.setBaselineAligned(false);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (c + 1 < cols) lp.rightMargin = gapPx;
                if (i + c < items.size()) {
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
                                    true),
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
            boolean compactCard) {
        final String displayTitle = resolveHistoryDisplayTitle(e);
        final Runnable confirmRemove =
                buildHistoryRemoveConfirm(a, rawItems, availableSites, e, reload);

        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
        MobileSectionGroup.bindPressHighlight(row, p.bgPressed);
        row.setTag("history:" + e.key());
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
        FavoritesScreen.posterWhenVisible(a, e.poster, e.site, e.id, pic);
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

        TextView sub =
                a.text(MobileHomePage.formatCleanHistorySubtitle(a, e), 12f, p.textSecondary);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, a.dp(4), 0, a.dp(6));
        info.addView(sub);

        int pct = computeProgressPercent(e.position, e.duration);
        info.addView(buildSlimProgressBar(a, p, pct, 3, false));
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!compactCard) {
            FrameLayout delBtn = new FrameLayout(a);
            delBtn.setBackground(MobileTheme.subtleBg(a, 999));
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
                    FavoritesScreen.posterWhenVisible(a, e.poster, e.site, e.id, pic);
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
                    cell.setTag("history:" + e.key());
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
                    FavoritesScreen.posterWhenVisible(a, e.poster, e.site, e.id, pic);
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
                    card.setTag("history:" + e.key());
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
        row.setTag("history:" + e.key());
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
        FavoritesScreen.posterWhenVisible(a, e.poster, e.site, e.id, pic);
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
        final CloudSyncDialog.FavoriteRemoval action = new CloudSyncDialog.FavoriteRemoval(a);
        List<Favorites.Entry> favorites = Favorites.read(action.shown.visible);
        TextView count =
                a.text(
                        "共 " + favorites.size() + " / " + Favorites.LIMIT + " 部收藏",
                        13f,
                        p.textSecondary);
        count.setPadding(0, 0, 0, a.dp(12));
        parent.addView(count);
        if (favorites.isEmpty()) {
            renderEmptyState(
                    a,
                    parent,
                    MobileIcons.IC_HEART,
                    p.danger,
                    "暂无收藏影片",
                    FAVORITE_GUIDE,
                    "去发现影片",
                    () -> MobileRootShell.openTab(a, MobileRootShell.TAB_HOME));
            return;
        }
        int columns = a.windowWidth() / a.getResources().getDisplayMetrics().density >= 600 ? 5 : 3;
        int width = Math.max(a.dp(60), (a.windowWidth() - a.dp(64 + columns * 8)) / columns);
        LinearLayout row = null;
        for (int i = 0; i < favorites.size(); i++) {
            final Favorites.Entry f = favorites.get(i);
            if (i % columns == 0) {
                row = a.row();
                row.setGravity(Gravity.TOP);
                parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout card = a.vertical();
            ImageView pic = new ImageView(a);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            pic.setBackground(MobileTheme.subtleBg(a, 10));
            pic.setClipToOutline(true);
            card.addView(pic, new LinearLayout.LayoutParams(-1, Math.round(width * 1.5f)));
            FavoritesScreen.posterWhenVisible(a, f.poster, f.site, f.id, pic);
            card.setTag("favorite:" + f.key());
            String title = (ViewingLibrary.pinned(a, f.site, f.id) ? "置顶 · " : "") + f.title;
            TextView label = a.text(title, 13f, p.textPrimary);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setPadding(0, a.dp(6), 0, a.dp(10));
            card.addView(label);
            card.setOnClickListener(
                    v -> {
                        if (PersonalNetdiskBrowser.tryOpenPersonalCloudEntry(a, f.site, f.id))
                            return;
                        Cms.Site site = null;
                        if (a.config != null)
                            for (Cms.Site candidate : a.config.sites)
                                if (CloudTvManagedSites.matchesStored(candidate, f.site)) {
                                    site = candidate;
                                    break;
                                }
                        if (site == null) {
                            if (!ViewingLibrary.recoverFavorite(a, f))
                                MobileRootShell.openSearch(a, f.title);
                            return;
                        }
                        MobilePosterTransition.openDetailFromCard(
                                a, site, f.video(), pic, 10f, false);
                    });
            card.setOnLongClickListener(
                    v -> {
                        boolean pinned = ViewingLibrary.pinned(a, f.site, f.id);
                        new MobileWebsiteDialog(a)
                                .setTitle(f.title)
                                .setItems(
                                        new String[] {pinned ? "取消置顶" : "置顶收藏", "取消收藏"},
                                        (dialog, index) -> {
                                            if (index == 0) {
                                                ViewingLibrary.pin(a, f.site, f.id, reload);
                                            } else {
                                                MobileBottomSheet.showConfirm(
                                                        a,
                                                        "取消收藏影片？",
                                                        "将把《" + f.title + "》移出收藏列表。",
                                                        "取消收藏",
                                                        true,
                                                        () ->
                                                                CloudSyncDialog
                                                                        .removeFavoriteWithTombstone(
                                                                                action, f.site,
                                                                                f.id, reload));
                                            }
                                        })
                                .setNegativeButton("返回", null)
                                .show();
                        return true;
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(a.dp(4), 0, a.dp(4), a.dp(5));
            row.addView(card, lp);
        }
        if (row != null)
            for (int n = favorites.size() % columns; n > 0 && n < columns; n++)
                row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
    }

    private static void renderFollowCalendar(final MainActivity a, final LinearLayout parent) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        if (a.privateMode) {
            parent.addView(a.text("退出隐私空间后可查看追剧", 14, p.textSecondary));
            return;
        }
        final MobileSeries series = new MobileSeries(a);
        final String[] dayLabels = SeriesSchedule.DAYS;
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
        LinearLayout toolbar = a.row();
        toolbar.addView(add, new LinearLayout.LayoutParams(0, a.dp(44), 1));
        TextView check = a.text("检查更新", 14, p.accent);
        check.setGravity(Gravity.CENTER);
        toolbar.addView(check, new LinearLayout.LayoutParams(a.dp(96), a.dp(44)));
        parent.addView(toolbar, 0, new LinearLayout.LayoutParams(-1, -2));
        TextView progress = a.text("", 12, p.textSecondary);
        progress.setPadding(0, 0, 0, a.dp(10));
        parent.addView(progress, 1, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(status, new LinearLayout.LayoutParams(-1, -2));
        final Runnable[] loadOnline = new Runnable[1];
        final boolean[] loaded = {false};
        final Runnable renderDay =
                new Runnable() {
                    @Override
                    public void run() {
                        dayRow.removeAllViews();
                        if (!series.valid()) return;
                        progress.setText(series.state() + "  ·  长按编辑");
                        status.setVisibility(selectedWeekday == 0 ? View.GONE : View.VISIBLE);
                        for (int d = 0; d <= 7; d++) {
                            final int dayNum = d;
                            boolean sel = (d == selectedWeekday);
                            TextView pill =
                                    a.text(
                                            d == 0 ? "我的追剧" : dayLabels[d - 1],
                                            12.5f,
                                            sel ? p.accent : p.textSecondary);
                            pill.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                            pill.setPadding(a.dp(13), a.dp(6), a.dp(13), a.dp(6));
                            pill.setBackground(MobileTheme.pillBg(a, sel, 999));
                            MobileMotion.bindPress(pill, 0.94f);
                            pill.setOnClickListener(
                                    v -> {
                                        selectedWeekday = dayNum;
                                        if (dayNum != 0 && !loaded[0]) loadOnline[0].run();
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
                        Map<String, Entry> personal = new LinkedHashMap<>();
                        for (Entry e : series.store.list())
                            if (e.on(selectedWeekday)) {
                                personal.put(e.title, e);
                                all.add(
                                        new TrackingRatingService.CalendarEntry(
                                                selectedWeekday,
                                                e.title,
                                                e.when() + " · " + series.status(e),
                                                series.artwork(e),
                                                0,
                                                "我的追剧"));
                            }
                        if (selectedWeekday != 0) all.addAll(entries);
                        for (final TrackingRatingService.CalendarEntry ce : all) {
                            if (ce.weekday != selectedWeekday) continue;
                            if (shown > 0) addInsetDivider(a, groupCard, p, 74);
                            shown++;

                            LinearLayout row = a.row();
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
                            MobileSectionGroup.bindPressHighlight(row, p.bgPressed);
                            Entry local =
                                    "我的追剧".equals(ce.sourceBadge) ? personal.get(ce.title) : null;
                            if (local != null) {
                                row.setOnClickListener(v -> series.open(local));
                                row.setOnLongClickListener(
                                        v -> {
                                            editSchedule(a, series, local, null, null, this);
                                            return true;
                                        });
                            } else
                                row.setOnClickListener(
                                        v -> MobileRootShell.openSearch(a, ce.title));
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
                            if (ce.posterUrl != null && !ce.posterUrl.isEmpty())
                                row.addView(pic, pLp);
                            else {
                                TextView initial =
                                        a.text(
                                                ce.title.isEmpty()
                                                        ? "剧"
                                                        : ce.title.substring(
                                                                0,
                                                                ce.title.offsetByCodePoints(0, 1)),
                                                22,
                                                p.accent);
                                initial.setGravity(Gravity.CENTER);
                                initial.setBackground(a.bg(p.accentSoft, 10));
                                row.addView(initial, pLp);
                            }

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

                            TextView searchTag =
                                    a.text(
                                            local != null && series.canPlay(local) ? "播放" : "搜源",
                                            12f,
                                            p.textSecondary);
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
                                    selectedWeekday == 0 ? "还没有在追的剧" : "当天暂无追剧排期",
                                    "可以添加自己追的剧，或切换星期查看放送安排",
                                    null,
                                    null);
                        } else {
                            itemsBox.addView(groupCard, new LinearLayout.LayoutParams(-1, -2));
                        }
                    }
                };
        add.setOnClickListener(v -> editSchedule(a, series, null, null, null, renderDay));
        check.setOnClickListener(v -> series.refresh(true, renderDay));
        series.offerLegacyImport(parent, renderDay);
        series.refresh(false, renderDay);
        toolbar.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    public void onViewAttachedToWindow(View v) {}

                    public void onViewDetachedFromWindow(View v) {
                        series.cancel();
                    }
                });
        loadOnline[0] =
                () -> {
                    loaded[0] = true;
                    status.setText("正在获取本周放送排期…");
                    status.setEnabled(false);
                    TrackingRatingService.fetchFollowCalendarAsync(
                            a,
                            result -> {
                                if (!series.valid() || !UiCompat.isAttached(itemsBox)) return;
                                entries.clear();
                                entries.addAll(result);
                                status.setText(
                                        result.isEmpty() ? "未取得在线排期 · 点击重试" : "本周在线排期 · 点击刷新");
                                status.setEnabled(true);
                                renderDay.run();
                            });
                };
        status.setOnClickListener(v -> loadOnline[0].run());
        if (selectedWeekday != 0) loadOnline[0].run();
    }

    static void editSchedule(
            MainActivity a,
            MobileSeries series,
            Entry existing,
            Cms.Site site,
            Cms.Video video,
            Runnable refresh) {
        if (!series.valid()) return;
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout fields = a.vertical();
        fields.setPadding(0, a.dp(10), 0, a.dp(16));
        MobileBottomSheet.SheetHandle[] sheet = new MobileBottomSheet.SheetHandle[1];
        android.widget.EditText title = new android.widget.EditText(a);
        TextView titleError = a.text("请输入剧名", 13, p.danger);
        titleError.setVisibility(View.GONE);
        if (video == null) {
            title.setSingleLine(true);
            title.setTextColor(p.textPrimary);
            title.setHintTextColor(p.textSecondary);
            title.setHint("输入剧名或选择收藏");
            List<String> favorites = new ArrayList<>();
            for (Favorites.Entry f : Favorites.read(a.prefs.getString(Prefs.FAVORITES, "[]")))
                favorites.add(f.title);
            title.setText(existing == null ? "" : existing.title);
            title.setBackgroundTintList(android.content.res.ColorStateList.valueOf(p.accent));
            title.setMinimumHeight(a.dp(48));
            fields.addView(title, new LinearLayout.LayoutParams(-1, -2));
            fields.addView(titleError);
            title.addTextChangedListener(
                    new android.text.TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence s, int start, int count, int after) {}

                        public void onTextChanged(
                                CharSequence s, int start, int before, int count) {
                            if (s.length() > 0) titleError.setVisibility(View.GONE);
                        }

                        public void afterTextChanged(android.text.Editable s) {}
                    });
            if (!favorites.isEmpty()) {
                TextView pick = a.text("从收藏选择", 14, p.accent);
                pick.setGravity(Gravity.CENTER);
                pick.setOnClickListener(
                        v -> {
                            if (!series.valid() || !sheet[0].isActive()) return;
                            String query = title.getText().toString().trim();
                            if (existing != null && query.equals(existing.title)) query = "";
                            List<String> matches = new ArrayList<>();
                            for (String name : favorites) {
                                if (name != null && name.contains(query)) matches.add(name);
                            }
                            String[] names =
                                    (matches.isEmpty() ? favorites : matches)
                                            .toArray(new String[0]);
                            new MobileWebsiteDialog(a)
                                    .setTitle("从收藏选择")
                                    .setItems(
                                            names,
                                            (d, i) -> {
                                                if (!series.valid() || !sheet[0].isActive()) return;
                                                title.setText(names[i]);
                                                title.setSelection(title.length());
                                            })
                                    .setNegativeButton("取消", null)
                                    .show();
                        });
                pick.setMinimumHeight(a.dp(48));
                fields.addView(pick, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        String summary = video == null ? "长按片单可编辑，播放时可关联片源" : "《" + video.title + "》";
        fields.addView(a.text(summary, 15, p.textPrimary));
        TextView hint = a.text("每周更新日可多选，留空则只加入片单", 13, p.textSecondary);
        hint.setPadding(0, a.dp(8), 0, a.dp(12));
        fields.addView(hint);
        int[] mask = {
            existing != null
                    ? existing.days
                    : video == null && selectedWeekday > 0 ? 1 << (selectedWeekday - 1) : 0
        };
        LinearLayout week = null;
        for (int i = 0; i < 7; i++) {
            if (i % 4 == 0) {
                week = a.row();
                fields.addView(week, new LinearLayout.LayoutParams(-1, -2));
            }
            int bit = 1 << i;
            TextView day = a.text(SeriesSchedule.DAYS[i], 14, p.textPrimary);
            day.setGravity(Gravity.CENTER);
            Runnable render =
                    () -> {
                        boolean on = (mask[0] & bit) != 0;
                        day.setSelected(on);
                        day.setTextColor(on ? p.accentOnFill : p.textPrimary);
                        day.setBackground(a.bg(on ? p.accent : p.bgCanvas, 11));
                    };
            render.run();
            day.setOnClickListener(
                    v -> {
                        mask[0] ^= bit;
                        render.run();
                    });
            day.setMinimumHeight(a.dp(48));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(a.dp(3), a.dp(3), a.dp(3), a.dp(3));
            week.addView(day, lp);
        }
        week.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
        TextView save = a.text(existing == null ? "加入追剧" : "保存排期", 15, p.accentOnFill);
        save.setGravity(Gravity.CENTER);
        save.setBackground(a.bg(p.accent, 14));
        save.setOnClickListener(
                v -> {
                    if (!sheet[0].isActive()) return;
                    String name =
                            video == null ? title.getText().toString().trim() : video.title.trim();
                    if (name.isEmpty()) {
                        if (video == null) {
                            titleError.setVisibility(View.VISIBLE);
                            title.requestFocus();
                        } else a.toast("缺少剧名");
                        return;
                    }
                    if (!series.save(existing, name, mask[0], site, video)) return;
                    sheet[0].dismiss();
                    if (video == null) selectedWeekday = 0;
                    refresh.run();
                });
        a.gap(fields, 14);
        save.setMinimumHeight(a.dp(48));
        fields.addView(save, new LinearLayout.LayoutParams(-1, -2));
        if (existing != null) {
            TextView remove = a.text("取消追剧", 14, p.danger);
            remove.setGravity(Gravity.CENTER);
            remove.setOnClickListener(
                    v -> {
                        if (!series.valid() || !sheet[0].isActive()) return;
                        MobileBottomSheet.showConfirm(
                                a,
                                "取消追剧？",
                                "将《" + existing.title + "》移出追剧片单。",
                                "取消追剧",
                                true,
                                () -> {
                                    if (!series.valid() || !sheet[0].isActive()) return;
                                    series.remove(existing);
                                    sheet[0].dismiss();
                                    refresh.run();
                                });
                    });
            remove.setMinimumHeight(a.dp(48));
            fields.addView(remove, new LinearLayout.LayoutParams(-1, -2));
        }
        sheet[0] =
                MobileBottomSheet.showHandle(
                        a, existing == null ? "加入追剧" : "管理追剧", null, null, null, fields, true);
    }
}
