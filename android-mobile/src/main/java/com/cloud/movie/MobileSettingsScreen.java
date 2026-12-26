package com.cloud.movie;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure Android Mobile & Tablet Settings Center ({@code MobileSettingsScreen}):
 *
 * <ul>
 *   <li>Clean iOS / BieCuiLe Inset Grouped Section architecture via {@link MobileSectionGroup}
 *       with full Day/Night {@link MobileTheme} tokens and pure {@link MobileIcons} vectors.
 *   <li>Non-disruptive live theme/accent switching preserving exact scroll position via {@link
 *       MainActivity#pendingSettingsScrollY}.
 *   <li>Progressive disclosure folding advanced/debug options into collapsible {@code 高级与调试选项}
 *       groups (auto-expanded when non-default or targeted via {@link MobileSettingsIndex} search).
 *   <li>Destructive action safety via {@link MobileBottomSheet#showConfirm} and fluid push/pop
 *       sub-page motion via {@link MobileMotion} &amp; {@link MotionTokens}.
 * </ul>
 */
final class MobileSettingsScreen {
    private static final int TINT_BLUE = 0xFF007AFF;
    private static final int TINT_GREEN = 0xFF10B981;
    private static final int TINT_VIOLET = 0xFF8B5CF6;
    private static final int TINT_AMBER = 0xFFF59E0B;
    private static final int TINT_ROSE = 0xFFFF2D55;
    private static final int TINT_TEAL = 0xFF14B8A6;
    private static final int TINT_SLATE = 0xFF64748B;
    private static final int TINT_CORAL = 0xFFF97316;

    private static int lastRenderedSubPage = 0;
    private static final Set<Integer> EXPANDED_ADVANCED = new HashSet<>();
    private static Runnable activeSubSheetRefresher;

    private MobileSettingsScreen() {}

    /** Pure-JVM descriptor of the deduplicated 4-cluster / 8-entry root overview layout. */
    static final class RootClusterSpec {
        final String title;
        final int[] subPages;
        final boolean rightColumnOnWide;

        RootClusterSpec(String title, int[] subPages, boolean rightColumnOnWide) {
            this.title = title;
            this.subPages = subPages;
            this.rightColumnOnWide = rightColumnOnWide;
        }
    }

    private static final List<RootClusterSpec> ROOT_CLUSTERS =
            java.util.Collections.unmodifiableList(Arrays.asList(
                    new RootClusterSpec("账号", new int[] {MobileSettingsIndex.SUB_ACCOUNT}, false),
                    new RootClusterSpec("观影偏好", new int[] {MobileSettingsIndex.SUB_PLAYBACK,
                            MobileSettingsIndex.SUB_SUBTITLE, MobileSettingsIndex.SUB_APPEARANCE}, false),
                    new RootClusterSpec("内容与服务", new int[] {MobileSettingsIndex.SUB_SOURCES,
                            MobileSettingsIndex.SUB_SERVICES}, true),
                    new RootClusterSpec("系统", new int[] {MobileSettingsIndex.SUB_SYNC,
                            MobileSettingsIndex.SUB_STORAGE}, true)));

    static List<RootClusterSpec> rootOverviewClusters() {
        return ROOT_CLUSTERS;
    }

    /** Pure-JVM directional push/pop resolver for settings root <-> sub-page navigation. */
    static int computeTransitionDirection(int prevSubPage, int nextSubPage) {
        if (prevSubPage == nextSubPage) return 0;
        if (prevSubPage == 0) return 2;
        if (nextSubPage == 0) return -2;
        return nextSubPage > prevSubPage ? 2 : -2;
    }

    /** Pure-JVM progressive-disclosure helper for collapsible advanced/debug groups. */
    static boolean shouldAutoExpandAdvanced(
            boolean userExpanded, boolean hasNonDefault, String highlightKey, String... keys) {
        if (userExpanded || hasNonDefault) return true;
        if (highlightKey != null && !highlightKey.isEmpty() && keys != null) {
            for (String k : keys) {
                if (highlightKey.equals(k)) return true;
            }
        }
        return false;
    }

    static void render(final MobileRootShell shell, final FrameLayout container) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        sv.setBackgroundColor(p.bgCanvas);
        shell.bindScrollBehavior(sv);

        final LinearLayout body = a.vertical();
        final MobilePostureLayout.AdaptiveShellSpec adaptive = shell.currentAdaptiveSpec();
        int stageW = shell.getContentStageWidthPx();
        int padH = a.dp(adaptive.horizontalPaddingDp);
        if (adaptive.contentMaxWidthDp > 0) {
            int maxW = a.dp(adaptive.contentMaxWidthDp);
            int extraSide = Math.max(0, (stageW - maxW) / 2);
            padH = Math.max(padH, extraSide);
        }
        int topPad =
                shell.isClassicChromeStyle()
                        ? (shell.getTopDockClearancePx() + a.dp(12))
                        : (a.statusBarHeight() + a.dp(12));
        int bottomPad =
                shell.isClassicChromeStyle()
                        ? (shell.getBottomDockClearancePx() + a.dp(24))
                        : (a.navigationBarHeight() + a.dp(116));
        body.setPadding(padH, topPad, padH, bottomPad);
        sv.addView(body, new ScrollView.LayoutParams(-1, -2));
        container.addView(sv, new FrameLayout.LayoutParams(-1, -1));

        int curSub = MobileRootShell.settingsSubPage;
        int transitionDir = computeTransitionDirection(lastRenderedSubPage, curSub);
        lastRenderedSubPage = curSub;

        populate(shell, body, sv);

        if (transitionDir != 0 && container.getChildCount() <= 1) {
            MobileMotion.animatePageSwap(sv, transitionDir, 28f);
        }
    }

    private static void reloadPreservingScroll(MobileRootShell shell, ScrollView sv) {
        if (shell == null
                || shell.a == null
                || shell.a.isFinishing()
                || (android.os.Build.VERSION.SDK_INT >= 17 && shell.a.isDestroyed())
                || shell.a.mobileShell != shell
                || shell.a.root != shell.shellRoot
                || MobileRootShell.activeTab != MobileRootShell.TAB_SETTINGS) {
            return;
        }
        if (sv != null) {
            if (!UiCompat.isAttached(sv)) {
                return;
            }
            if (sv.getChildCount() > 0 && sv.getChildAt(0) instanceof LinearLayout) {
                // Repopulate the existing settings ScrollView in-place instead of tearing down and
                // rebuilding the whole tab container, eliminating the 1-frame scrollY=0 flash and
                // page-swap twitch when dismissing settings bottom sheets.
                final int savedY = Math.max(0, sv.getScrollY());
                final LinearLayout body = (LinearLayout) sv.getChildAt(0);
                shell.a.pendingSettingsScrollY = savedY;
                populate(shell, body, sv);
                return;
            }
            shell.a.pendingSettingsScrollY = sv.getScrollY();
        }
        shell.switchTab(MobileRootShell.TAB_SETTINGS);
    }

    private static void applyThemePreservingScroll(MainActivity a, ScrollView sv) {
        if (sv != null) {
            a.pendingSettingsScrollY = sv.getScrollY();
        }
        a.applyMobileThemeNow();
    }

    private static void openSubPage(MobileRootShell shell, int subPage, String highlightKey) {
        if (subPage == MobileSettingsIndex.SUB_ACCOUNT) {
            MobileAccountPage.open(shell.a);
            return;
        }
        shell.a.pendingSettingsScrollY = -1;
        MobileRootShell.settingsSubPage = subPage;
        MobileRootShell.settingsHighlightKey = highlightKey == null ? "" : highlightKey;
        shell.switchTab(MobileRootShell.TAB_SETTINGS);
    }

    private static void populate(
            final MobileRootShell shell, final LinearLayout body, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        body.removeAllViews();
        int sub = MobileRootShell.settingsSubPage;

        if (sub == 0) {
            renderRootOverview(shell, body, sv);
            restorePendingScrollIfNeeded(a, body, sv);
            return;
        }

        final String activeHighlightKey =
                MobileRootShell.settingsHighlightKey == null
                        ? ""
                        : MobileRootShell.settingsHighlightKey;

        // Sub-page top bar with vector back button & spring press feedback
        String[] subTitles = {
            "", "搜索与直播", "外观与导航", "播放与手势", "字幕与弹幕", "媒体库与刮削", "局域网", "存储与关于", "账号与设备"
        };
        LinearLayout navRow = a.row();
        navRow.setGravity(Gravity.CENTER_VERTICAL);
        navRow.setPadding(0, 0, 0, a.dp(16));

        FrameLayout backBtn = new FrameLayout(a);
        backBtn.setBackground(MobileTheme.subtleBg(a, 999));
        MobileIcons.IconView backIcon =
                MobileIcons.create(a, MobileIcons.IC_BACK, 18f, p.textPrimary);
        backIcon.setStrokeWidthUnits(2.2f);
        backBtn.addView(backIcon, new FrameLayout.LayoutParams(a.dp(18), a.dp(18), Gravity.CENTER));
        MobileMotion.bindPress(backBtn, 0.90f);
        backBtn.setOnClickListener(v -> openSubPage(shell, 0, ""));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(a.dp(36), a.dp(36));
        bLp.rightMargin = a.dp(12);
        navRow.addView(backBtn, bLp);

        String subTitle =
                sub >= 0 && sub < subTitles.length
                        ? subTitles[sub]
                        : subTitles[subTitles.length - 1];
        TextView title = a.text(subTitle, 22f, p.textPrimary);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        navRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        body.addView(navRow, new LinearLayout.LayoutParams(-1, -2));

        switch (sub) {
            case MobileSettingsIndex.SUB_ACCOUNT:
                MobileAccountPage.open(a);
                openSubPage(shell, 0, "");
                break;
            case MobileSettingsIndex.SUB_SOURCES:
                renderSubSourcesAndLive(shell, body, sv, activeHighlightKey);
                break;
            case MobileSettingsIndex.SUB_APPEARANCE:
                renderSubAppearanceAndNav(shell, body, sv, activeHighlightKey);
                break;
            case MobileSettingsIndex.SUB_PLAYBACK:
                renderSubPlaybackAndGesture(shell, body, sv, activeHighlightKey);
                break;
            case MobileSettingsIndex.SUB_SUBTITLE:
                renderSubSubtitleAndDanmaku(shell, body, sv, activeHighlightKey);
                break;
            case MobileSettingsIndex.SUB_SERVICES:
                renderSubMediaServices(shell, body, sv);
                break;
            case MobileSettingsIndex.SUB_SYNC:
                renderSubSyncAndTvConnect(shell, body, sv, activeHighlightKey);
                break;
            case MobileSettingsIndex.SUB_STORAGE:
            default:
                renderSubStorageUpdateAndAbout(shell, body, sv);
                break;
        }

        // Scroll to & flash target setting row when navigated from Instant Settings Search
        if (!activeHighlightKey.isEmpty()) {
            MobileRootShell.settingsHighlightKey = "";
            a.pendingSettingsScrollY = -1;
            body.post(
                    () -> {
                        View target = body.findViewWithTag(activeHighlightKey);
                        if (target != null) {
                            int y = computeOffsetInAncestor(target, body);
                            sv.smoothScrollTo(0, Math.max(0, y - a.dp(72)));
                            flashSettingRow(a, target);
                        }
                    });
        } else {
            restorePendingScrollIfNeeded(a, body, sv);
        }
    }

    private static void restorePendingScrollIfNeeded(
            MainActivity a, LinearLayout body, final ScrollView sv) {
        if (a.pendingSettingsScrollY < 0 || sv == null) return;
        final int targetY = Math.max(0, a.pendingSettingsScrollY);
        a.pendingSettingsScrollY = -1;
        final android.view.ViewTreeObserver vto = sv.getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            vto.addOnPreDrawListener(
                    new android.view.ViewTreeObserver.OnPreDrawListener() {
                        @Override
                        public boolean onPreDraw() {
                            if (vto.isAlive()) {
                                vto.removeOnPreDrawListener(this);
                            }
                            android.view.ViewTreeObserver cur = sv.getViewTreeObserver();
                            if (cur != null && cur != vto && cur.isAlive()) {
                                cur.removeOnPreDrawListener(this);
                            }
                            if (!UiCompat.isAttached(sv)) {
                                return true;
                            }
                            int maxScroll =
                                    sv.getChildCount() > 0
                                            ? Math.max(
                                                    0,
                                                    sv.getChildAt(0).getHeight()
                                                            - sv.getHeight())
                                            : targetY;
                            int clamped = Math.min(targetY, maxScroll);
                            if (sv.getScrollY() != clamped) {
                                sv.scrollTo(0, clamped);
                            }
                            return true;
                        }
                    });
        } else {
            body.post(
                    () -> {
                        if (UiCompat.isAttached(sv)) sv.scrollTo(0, targetY);
                    });
        }
    }

    // =========================================================================
    // ROOT OVERVIEW: 4 CLUSTERS · 8 ENTRIES + INSTANT GROUPED SEARCH
    // =========================================================================
    private static void renderRootOverview(
            final MobileRootShell shell, final LinearLayout body, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobilePostureLayout.AdaptiveShellSpec adaptive = shell.currentAdaptiveSpec();

        LinearLayout headerRow = a.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        if (!shell.isClassicChromeStyle()) {
            FrameLayout backBtn = new FrameLayout(a);
            backBtn.setTag("settings-back-btn");
            backBtn.setContentDescription("返回");
            backBtn.setBackground(MobileTheme.unifiedChromeBg(a, false, 999f));
            MobileIcons.IconView backIc =
                    MobileIcons.create(a, MobileIcons.IC_BACK, 17f, p.textPrimary);
            backIc.setStrokeWidthUnits(2.1f);
            backBtn.addView(
                    backIc, new FrameLayout.LayoutParams(a.dp(17), a.dp(17), Gravity.CENTER));
            MobileMotion.bindPress(backBtn, 0.90f);
            backBtn.setOnClickListener(v -> shell.returnFromOverlayTab());
            LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(a.dp(36), a.dp(36));
            bkLp.rightMargin = a.dp(12);
            headerRow.addView(backBtn, bkLp);
        }

        TextView heading = a.text("设置", 24f, p.textPrimary);
        heading.setTypeface(null, Typeface.BOLD);
        headerRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));
        body.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 12);

        final EditText searchInput = new EditText(a);
        final LinearLayout searchHitsBox = a.vertical();
        searchHitsBox.setVisibility(View.GONE);
        final LinearLayout groupsBox = a.vertical();
        final boolean[] inSearchMode = {false};

        LinearLayout searchBar =
                MobileSectionGroup.searchBar(
                        a,
                        searchInput,
                        "搜索设置项",
                        () -> {
                            inSearchMode[0] = false;
                            MobileMotion.crossfadeVisibility(searchHitsBox, false, -4f, 1f);
                            MobileMotion.crossfadeVisibility(groupsBox, true, 0f, 1f);
                        });
        body.addView(searchBar, new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 18);

        body.addView(searchHitsBox, new LinearLayout.LayoutParams(-1, -2));
        body.addView(groupsBox, new LinearLayout.LayoutParams(-1, -2));

        searchInput.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        String q = s == null ? "" : s.toString().trim();
                        if (q.isEmpty()) {
                            if (inSearchMode[0]) {
                                inSearchMode[0] = false;
                                MobileMotion.crossfadeVisibility(searchHitsBox, false, -4f, 1f);
                                MobileMotion.crossfadeVisibility(groupsBox, true, 0f, 1f);
                            } else {
                                searchHitsBox.setVisibility(View.GONE);
                                groupsBox.setVisibility(View.VISIBLE);
                            }
                            return;
                        }
                        List<MobileSettingsIndex.Entry> hits =
                                MobileSettingsIndex.search(
                                        q,
                                        false,
                                        MobileRootShell.isTabletOrFoldable(a));
                        MobileWebsiteMetadata web = TmdbService.website(a);
                        for (int index = hits.size() - 1; index >= 0; index--) {
                            String key = hits.get(index).key;
                            if ((("ms-tmdb-enabled".equals(key) || "ms-tmdb-key".equals(key)) && web.ownsTmdb())
                                    || ("ms-mdblist-key".equals(key) && web.ownsList())
                                    || ("ms-detail-ratings".equals(key) && web.ratings)) hits.remove(index);
                        }
                        if (!inSearchMode[0]) {
                            inSearchMode[0] = true;
                            groupsBox.setVisibility(View.GONE);
                            MobileMotion.crossfadeVisibility(searchHitsBox, true, 4f, 1f);
                        } else {
                            groupsBox.setVisibility(View.GONE);
                            searchHitsBox.setVisibility(View.VISIBLE);
                        }
                        searchHitsBox.removeAllViews();
                        if (hits.isEmpty()) {
                            LinearLayout emptyCard = a.vertical();
                            emptyCard.setGravity(Gravity.CENTER);
                            emptyCard.setPadding(a.dp(16), a.dp(28), a.dp(16), a.dp(28));
                            emptyCard.setBackground(MobileTheme.cardBg(a, 16));
                            TextView emptyTv = a.text("未找到包含“" + q + "”的设置项", 14f, p.textSecondary);
                            emptyTv.setGravity(Gravity.CENTER);
                            emptyCard.addView(emptyTv);
                            searchHitsBox.addView(emptyCard, new LinearLayout.LayoutParams(-1, -2));
                            return;
                        }
                        Map<String, List<MobileSettingsIndex.Entry>> grouped =
                                new LinkedHashMap<>();
                        for (MobileSettingsIndex.Entry hit : hits) {
                            List<MobileSettingsIndex.Entry> bucket = grouped.get(hit.groupName);
                            if (bucket == null) {
                                bucket = new ArrayList<>();
                                grouped.put(hit.groupName, bucket);
                            }
                            bucket.add(hit);
                        }
                        for (Map.Entry<String, List<MobileSettingsIndex.Entry>> entry :
                                grouped.entrySet()) {
                            List<View> rows = new ArrayList<>();
                            for (final MobileSettingsIndex.Entry hit : entry.getValue()) {
                                rows.add(
                                        MobileSectionGroup.navRow(
                                                a,
                                                iconForSubPage(hit.subPage),
                                                tintForSubPage(hit.subPage, p),
                                                hit.title,
                                                null,
                                                () -> openSubPage(shell, hit.subPage, hit.key)));
                            }
                            addSection(a, searchHitsBox, entry.getKey(), null, rows);
                        }
                    }
                });

        // Adaptive 1-column (phone) vs 2-column (unfolded foldable / landscape tablet) overview
        LinearLayout leftCol = groupsBox;
        LinearLayout rightCol = groupsBox;
        if (adaptive.settingsColumns >= 2) {
            LinearLayout splitRow = a.row();
            splitRow.setBaselineAligned(false);
            leftCol = a.vertical();
            rightCol = a.vertical();
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, -2, 1f);
            lLp.rightMargin = a.dp(14);
            splitRow.addView(leftCol, lLp);
            splitRow.addView(rightCol, new LinearLayout.LayoutParams(0, -2, 1f));
            groupsBox.addView(splitRow, new LinearLayout.LayoutParams(-1, -2));
        }

        // Single-entry 4-cluster / 8-sub-page root overview (zero duplicated leaf shortcuts).
        for (RootClusterSpec cluster : ROOT_CLUSTERS) {
            List<View> clusterRows = new ArrayList<>(cluster.subPages.length);
            for (int subId : cluster.subPages) {
                clusterRows.add(buildRootSubPageEntryRow(shell, p, subId));
            }
            addSection(
                    a,
                    cluster.rightColumnOnWide ? rightCol : leftCol,
                    cluster.title,
                    null,
                    clusterRows);
        }
    }

    private static View buildRootSubPageEntryRow(
            final MobileRootShell shell, MobileTheme.Palette p, final int subPage) {
        final MainActivity a = shell.a;
        switch (subPage) {
            case MobileSettingsIndex.SUB_ACCOUNT:
                String username = CloudTvSession.get(a).username();
                return tagged(MobileSectionGroup.subtitleNavRow(a, MobileIcons.IC_LINK, TINT_BLUE,
                        "账号与设备", username.isEmpty() ? "登录网站账号" : username,
                        () -> MobileAccountPage.open(a)), "ms-grp-account");
            case MobileSettingsIndex.SUB_SOURCES:
                return tagged(MobileSectionGroup.navRow(a, MobileIcons.IC_SWITCH_SOURCE, TINT_GREEN,
                        "搜索与直播", null, () -> openSubPage(shell, MobileSettingsIndex.SUB_SOURCES, "")), "ms-grp-1");
            case MobileSettingsIndex.SUB_APPEARANCE:
                {
                    String themeLabel = MobileTheme.themeModeLabel(MobileTheme.themeMode(a));
                    String styleLabel =
                            MobileRootShell.shellChromeStyleLabel(
                                    MobileRootShell.resolveShellChromeStyle(a));
                    return tagged(
                            MobileSectionGroup.navRow(
                                    a,
                                    MobileIcons.IC_PALETTE,
                                    p.accent,
                                    "外观与导航",
                                    themeLabel + " · " + styleLabel,
                                    () ->
                                            openSubPage(
                                                    shell, MobileSettingsIndex.SUB_APPEARANCE, "")),
                            "ms-grp-2");
                }
            case MobileSettingsIndex.SUB_PLAYBACK:
                {
                    String engineVal = shortEngineName(a.prefs.getInt(Prefs.PLAYER_ENGINE, 0));
                    return tagged(
                            MobileSectionGroup.navRow(
                                    a,
                                    MobileIcons.IC_PLAY,
                                    TINT_BLUE,
                                    "播放与手势",
                                    engineVal,
                                    () ->
                                            openSubPage(
                                                    shell, MobileSettingsIndex.SUB_PLAYBACK, "")),
                            "ms-grp-3");
                }
            case MobileSettingsIndex.SUB_SUBTITLE:
                {
                    boolean danmuOn = a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true);
                    String subDanmuVal = "字幕 / " + (danmuOn ? "弹幕" : "关闭弹幕");
                    return tagged(
                            MobileSectionGroup.navRow(
                                    a,
                                    MobileIcons.IC_SUBTITLE,
                                    TINT_VIOLET,
                                    "字幕与弹幕",
                                    subDanmuVal,
                                    () ->
                                            openSubPage(
                                                    shell, MobileSettingsIndex.SUB_SUBTITLE, "")),
                            "ms-grp-4");
                }
            case MobileSettingsIndex.SUB_SERVICES:
                {
                    String serviceVal = buildServiceSummary(a);
                    return tagged(
                            MobileSectionGroup.navRow(
                                    a,
                                    MobileIcons.IC_SPARKLE,
                                    TINT_AMBER,
                                    "媒体库与刮削",
                                    serviceVal,
                                    () ->
                                            openSubPage(
                                                    shell, MobileSettingsIndex.SUB_SERVICES, "")),
                            "ms-grp-5");
                }
            case MobileSettingsIndex.SUB_SYNC:
                {
                    SpiderGatewayServer gateway = a.spiderGateway;
                    String syncVal = !a.prefs.getBoolean(Prefs.SPIDER_GATEWAY_ENABLED, false)
                            ? "网关已关闭" : gateway != null && !gateway.closed
                            ? "网关运行中" : "网关启动中";
                    return tagged(
                            MobileSectionGroup.navRow(
                                    a,
                                    MobileIcons.IC_CLOUD_SYNC,
                                    TINT_TEAL,
                                    "局域网",
                                    syncVal,
                                    () -> openSubPage(shell, MobileSettingsIndex.SUB_SYNC, "")),
                            "ms-grp-6");
                }
            case MobileSettingsIndex.SUB_STORAGE:
            default:
                {
                    String verVal = formatUpdateBadge(a);
                    return tagged(
                            MobileSectionGroup.navRow(
                                    a,
                                    MobileIcons.IC_STORAGE,
                                    TINT_SLATE,
                                    "存储与关于",
                                    verVal,
                                    () -> openSubPage(shell, MobileSettingsIndex.SUB_STORAGE, "")),
                            "ms-grp-7");
                }
        }
    }

    static String formatUpdateBadge(MainActivity a) {
        UpdateManager.Release pendingUpdate = UpdateManager.get(a).available;
        return pendingUpdate != null
                ? ("新版 v" + pendingUpdate.version)
                : ("v" + UpdateManager.installedVersion(a));
    }

    static void refreshUpdateBadges(MainActivity a) {
        if (a == null
                || a.isTvDevice()
                || a.updateScreen != null
                || MobileRootShell.activeTab != MobileRootShell.TAB_SETTINGS) {
            return;
        }
        String badge = formatUpdateBadge(a);
        refreshUpdateBadgesInRoot(a.root, badge);
        if (a.mobileShell != null
                && a.mobileShell.shellRoot != null
                && a.mobileShell.shellRoot != a.root) {
            refreshUpdateBadgesInRoot(a.mobileShell.shellRoot, badge);
        }
    }

    private static void refreshUpdateBadgesInRoot(View root, String badge) {
        if (root == null) return;
        for (String rowTag : new String[] {"ms-updates", "ms-grp-7"}) {
            View row = root.findViewWithTag(rowTag);
            if (row != null) {
                View valView = row.findViewWithTag("nav-row-value");
                if (valView instanceof TextView) {
                    TextView tv = (TextView) valView;
                    if (!badge.equals(String.valueOf(tv.getText()))) {
                        tv.setText(badge);
                    }
                }
            }
        }
    }

    // =========================================================================
    // SUB 2: 外观与导航 (Cluster 1 — 个性化)
    // =========================================================================
    private static void renderSubAppearanceAndNav(
            MobileRootShell shell,
            LinearLayout body,
            final ScrollView sv,
            String activeHighlightKey) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);

        // Section ①: 主题与色彩 (non-disruptive live theme/accent switching preserving scrollY)
        int curMode = MobileTheme.themeMode(a);
        LinearLayout themeRow = a.vertical();
        themeRow.setTag("ms-theme-mode");
        themeRow.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        themeRow.addView(
                buildInlineControlHeader(
                        a,
                        p,
                        curMode == MobileTheme.MODE_LIGHT
                                ? MobileIcons.IC_SUN
                                : (curMode == MobileTheme.MODE_DARK
                                        ? MobileIcons.IC_MOON
                                        : MobileIcons.IC_THEME_AUTO),
                        p.accent,
                        "外观模式",
                        MobileTheme.themeModeLabel(curMode)),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(themeRow, 10);
        LinearLayout modeSeg =
                MobileSectionGroup.segmentedControl(
                        a,
                        new String[] {"跟随系统", "浅色日间", "深色夜间"},
                        curMode,
                        idx -> {
                            a.mobilePrefs().edit().putInt(Prefs.THEME_MODE, idx).apply();
                            applyThemePreservingScroll(a, sv);
                        });
        themeRow.addView(modeSeg, new LinearLayout.LayoutParams(-1, -2));

        int curAccent = a.mobilePrefs().getInt(Prefs.ACCENT_PRESET, 0);
        LinearLayout accentRow = a.vertical();
        accentRow.setTag("ms-accent");
        accentRow.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(4));
        accentRow.addView(
                buildInlineControlHeader(
                        a,
                        p,
                        MobileIcons.IC_PALETTE,
                        p.accent,
                        "主题强调色",
                        MobileTheme.accentName(curAccent)),
                new LinearLayout.LayoutParams(-1, -2));
        LinearLayout swatches =
                MobileSectionGroup.accentSwatchRow(
                        a,
                        curAccent,
                        idx -> {
                            a.mobilePrefs().edit().putInt(Prefs.ACCENT_PRESET, idx).apply();
                            applyThemePreservingScroll(a, sv);
                        });
        accentRow.addView(swatches, new LinearLayout.LayoutParams(-1, -2));

        int curScale =
                Prefs.clampMobileUiScale(
                        a.mobilePrefs().getInt(Prefs.MOBILE_UI_SCALE_PERCENT, 100));
        View scaleRow =
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SLIDERS,
                                TINT_BLUE,
                                "界面整体缩放",
                                curScale + "%",
                                () -> {
                                    String[] labels = {
                                        "紧凑 · 90%", "标准 · 100%", "舒展 · 110%", "大字 · 120%"
                                    };
                                    int[] vals = {90, 100, 110, 120};
                                    int sel = 1;
                                    for (int i = 0; i < vals.length; i++) {
                                        if (vals[i] == curScale) sel = i;
                                    }
                                    MobileBottomSheet.showPicker(
                                            a,
                                            "界面整体缩放",
                                            "调整手机与平板全局文字与控件大小，选择后立即生效",
                                            labels,
                                            sel,
                                            idx -> {
                                                a.mobilePrefs()
                                                        .edit()
                                                        .putInt(
                                                                Prefs.MOBILE_UI_SCALE_PERCENT,
                                                                vals[idx])
                                                        .apply();
                                                a.recreate();
                                            });
                                }),
                        "ms-ui-scale");

        View reducedMotionRow =
                coreToggleRow(
                        a,
                        "ms-reduced-motion",
                        MobileIcons.IC_SPEED,
                        TINT_SLATE,
                        "减弱界面动态效果",
                        Prefs.REDUCED,
                        false,
                        () -> a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false));

        addSection(
                a,
                body,
                "主题与显示",
                null,
                Arrays.<View>asList(themeRow, accentRow, scaleRow, reducedMotionRow));

        // Section ②: 首页与布局
        List<View> homeNavRows = new ArrayList<>();
        int curChromeStyle = MobileRootShell.resolveShellChromeStyle(a);
        LinearLayout chromeStyleRow = a.vertical();
        chromeStyleRow.setTag("ms-shell-chrome-style");
        chromeStyleRow.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        chromeStyleRow.addView(
                buildInlineControlHeader(
                        a,
                        p,
                        MobileIcons.IC_SLIDERS,
                        TINT_BLUE,
                        "首页顶栏与底部导航样式",
                        MobileRootShell.shellChromeStyleLabel(curChromeStyle)),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(chromeStyleRow, 10);
        LinearLayout chromeStyleSeg =
                MobileSectionGroup.segmentedControl(
                        a,
                        new String[] {"灵动胶囊", "经典悬浮"},
                        curChromeStyle,
                        idx -> shell.applyShellChromeStyle(idx, sv));
        chromeStyleRow.addView(chromeStyleSeg, new LinearLayout.LayoutParams(-1, -2));
        homeNavRows.add(chromeStyleRow);
        homeNavRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_LIBRARY,
                                TINT_VIOLET,
                                "首页栏目与展示",
                                MobileHomeSections.visibleCount(a)
                                        + " / "
                                        + MobileHomeSections.DEFAULT_ORDER.size()
                                        + " 项",
                                () ->
                                        MobileHomeSections.showSettingsSheet(
                                                a, () -> reloadPreservingScroll(shell, sv))),
                        "ms-home-sections"));
        homeNavRows.add(
                coreIntRow(
                        shell,
                        sv,
                        "ms-poster-density",
                        MobileIcons.IC_LIBRARY,
                        TINT_GREEN,
                        "海报墙排布密度",
                        Prefs.MOBILE_POSTER_DENSITY,
                        new String[] {"紧凑（同屏更多影片）", "标准（均衡推荐）", "宽敞（更大海报封面）"},
                        new String[] {"紧凑", "标准", "宽敞"},
                        new int[] {0, 1, 2},
                        1,
                        false));
        homeNavRows.add(
                coreIntRow(
                        shell,
                        sv,
                        "ms-card-subtitle",
                        MobileIcons.IC_SUBTITLE,
                        TINT_SLATE,
                        "海报下方信息",
                        Prefs.MOBILE_CARD_SUBTITLE,
                        new String[] {"片名与角标", "仅更新角标", "仅片名"},
                        new String[] {"全部", "仅角标", "纯片名"},
                        new int[] {0, 1, 2},
                        0,
                        false));
        addSection(
                a,
                body,
                "首页与布局",
                "灵动胶囊：顶部常驻标签栏 + 底部灵动胶囊；经典悬浮：首页顶部三键（多仓 / 换源 / 配置）+ 经典悬浮底栏。长按底部「设置」图标也可随时快捷切换。",
                homeNavRows);
    }

    // =========================================================================
    // SUB 1: 片源与直播 (Cluster 2 — 内容与观影)
    // =========================================================================
    private static void renderSubSourcesAndLive(
            MobileRootShell shell, LinearLayout body, final ScrollView sv, String activeHighlightKey) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);

        // Section ②: 电视直播
        List<View> liveRows = new ArrayList<>();
        liveRows.add(
                coreToggleRow(
                        a,
                        "ms-live-hq",
                        MobileIcons.IC_SPARKLE,
                        TINT_GREEN,
                        "直播优先高画质与 IPv6",
                        Prefs.LIVE_HIGH_QUALITY,
                        true,
                        LiveController::clearCatalogCache));
        liveRows.add(
                coreToggleRow(
                        a,
                        "ms-live-merge",
                        MobileIcons.IC_SWITCH_SOURCE,
                        TINT_VIOLET,
                        "同名频道多线路合并",
                        Prefs.LIVE_MERGE_SOURCES,
                        true,
                        LiveController::clearCatalogCache));
        int liveStallSec =
                LiveQualityPolicy.normalizeStallSwitchSeconds(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.LIVE_STALL_SWITCH_SECONDS,
                                        LiveQualityPolicy.DEFAULT_STALL_SWITCH_SECONDS));
        liveRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_TIMER,
                                TINT_AMBER,
                                "卡顿自动换源超时",
                                LiveQualityPolicy.formatStallSwitchLabel(liveStallSec),
                                () ->
                                        showLiveStallTimeoutPicker(
                                                a, () -> reloadPreservingScroll(shell, sv))),
                        "ms-live-stall-timeout"));
        addSection(a, body, "电视直播", null, liveRows);

        // Section ③: 聚合搜索
        List<View> searchRows = new ArrayList<>();
        searchRows.add(mobileToggleRow(a, "ms-search-clean-title", MobileIcons.IC_SEARCH,
                TINT_TEAL, "净化搜索结果标题", Prefs.AI_CLEAN_SEARCH, false, null));
        int searchGroupCount = MobileSearchPage.activeSearchGroupCount(a);
        searchRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_FOLDER,
                                TINT_AMBER,
                                "搜索片源分组",
                                searchGroupCount > 0 ? (searchGroupCount + " 个分组") : "自定义",
                                () ->
                                        MobileSearchPage.showSearchGroupManagerSheet(
                                                a, () -> reloadPreservingScroll(shell, sv))),
                        "ms-search-groups"));
        searchRows.add(
                mobileToggleRow(
                        a,
                        "ms-search-sidebar",
                        MobileIcons.IC_SEARCH,
                        TINT_TEAL,
                        "搜索页左侧片源筛选栏",
                        Prefs.SEARCH_PLATFORM_SIDEBAR,
                        true,
                        null));
        searchRows.add(
                coreIntRow(
                        shell,
                        sv,
                        "ms-search-threads",
                        MobileIcons.IC_SPEED,
                        TINT_CORAL,
                        "聚合搜索并发片源数",
                        Prefs.SEARCH_THREADS,
                        new String[] {"4 个片源 · 省电", "6 个片源 · 均衡", "10 个片源 · 极速（推荐）", "14 个片源 · 满速"},
                        new String[] {"4 个", "6 个", "10 个", "14 个"},
                        new int[] {4, 6, 10, 14},
                        10,
                        false));
        addSection(a, body, "聚合搜索", null, searchRows);

        // Collapsible Section ④: 高级与扩展内核 (progressive disclosure)
        String epg = a.prefs.getString(Prefs.LIVE_EPG_URL, "").trim();
        String udpxy = a.prefs.getString(Prefs.LIVE_UDPXY_URL, "").trim();
        boolean cspOn = a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true);
        boolean jsOn = a.prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true);
        boolean pyOn = a.prefs.getBoolean(Prefs.NATIVE_PYTHON_ENABLED, true);
        boolean httpsOnly = a.prefs.getBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false);
        boolean nonDefault =
                !epg.isEmpty() || !udpxy.isEmpty() || !cspOn || !jsOn || !pyOn || httpsOnly;
        boolean expandAdv =
                shouldAutoExpandAdvanced(
                        EXPANDED_ADVANCED.contains(MobileSettingsIndex.SUB_SOURCES),
                        nonDefault,
                        activeHighlightKey,
                        "ms-live-epg",
                        "ms-live-udpxy",
                        "ms-ext-csp",
                        "ms-ext-js",
                        "ms-ext-py",
                        "ms-https-only");

        List<View> advRows = new ArrayList<>();
        advRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_BELL,
                                TINT_BLUE,
                                "直播节目单 (EPG)",
                                epg.isEmpty() ? "跟随列表" : "已配置",
                                () -> SourceController.showEpgDialog(a)),
                        "ms-live-epg"));
        advRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_TV_LINK,
                                TINT_TEAL,
                                "组播转单播 (udpxy)",
                                udpxy.isEmpty() ? "未配置" : "已配置",
                                () -> SourceController.showUdpxyDialog(a)),
                        "ms-live-udpxy"));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-ext-csp",
                        MobileIcons.IC_ENGINE,
                        TINT_AMBER,
                        "启用来源扩展",
                        Prefs.EXPERIMENTAL_CSP,
                        true,
                        a::closeEngines));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-ext-js",
                        MobileIcons.IC_LINK,
                        TINT_BLUE,
                        "WebView JS 兼容兜底",
                        Prefs.WEBVIEW_JS_FALLBACK,
                        true,
                        a::closeEngines));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-ext-py",
                        MobileIcons.IC_SLIDERS,
                        TINT_GREEN,
                        "内置 Python 运行引擎",
                        Prefs.NATIVE_PYTHON_ENABLED,
                        true,
                        a::closeEngines));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-https-only",
                        MobileIcons.IC_PRIVACY,
                        TINT_ROSE,
                        "仅允许 HTTPS 插件",
                        Prefs.ONLY_ALLOW_HTTPS_PLUGINS,
                        false,
                        a::closeEngines));
        addCollapsibleAdvancedSection(
                a, body, MobileSettingsIndex.SUB_SOURCES, expandAdv, nonDefault, null, advRows);
    }

    // =========================================================================
    // SUB 3: 播放与手势 (Cluster 2 — 内容与观影)
    // =========================================================================
    private static void renderSubPlaybackAndGesture(
            MobileRootShell shell,
            LinearLayout body,
            final ScrollView sv,
            String activeHighlightKey) {
        final MainActivity a = shell.a;
        addSection(a, body, "续播", null, Arrays.<View>asList(
                coreToggleRow(a, "ms-cloudtv-resume", MobileIcons.IC_REFRESH, TINT_BLUE,
                        "自动恢复上次播放位置", "cloudtv.resume", true, null)));


        // Primary Section ①: 起播与连播
        List<View> startRows = new ArrayList<>();
        startRows.add(
                mobileIntRow(
                        shell,
                        sv,
                        "ms-detail-tap",
                        MobileIcons.IC_PLAY,
                        TINT_BLUE,
                        "点选剧集起播方式",
                        Prefs.DETAIL_TAP_MODE,
                        new String[] {"顶部内嵌小窗（推荐）", "直接横屏全屏", "仅选中剧集"},
                        new String[] {"内嵌小窗", "直接全屏", "仅选中"},
                        new int[] {0, 1, 2},
                        0,
                        false));
        startRows.add(
                coreToggleRow(
                        a,
                        "ms-auto-next",
                        MobileIcons.IC_NEXT_EP,
                        TINT_GREEN,
                        "播完自动连播",
                        Prefs.AUTO_NEXT,
                        true,
                        null));
        startRows.add(
                mobileToggleRow(
                        a,
                        "ms-history-cross-source",
                        MobileIcons.IC_HISTORY,
                        TINT_TEAL,
                        "历史记录跨源合并",
                        Prefs.HISTORY_CROSS_SOURCE_MERGE,
                        true,
                        () -> WatchHistory.bumpRevision()));
        startRows.add(
                mobileToggleRow(
                        a,
                        "ms-skip-intro",
                        MobileIcons.IC_SKIP,
                        TINT_BLUE,
                        "自动跳过片头",
                        Prefs.THEINTRODB_AUTO_SKIP,
                        true,
                        null));
        addSection(
                a,
                body,
                "起播与连播",
                "开启「历史记录跨源合并」后，同一影片在不同片源或网盘线路下的进度会依据 TMDB / 豆瓣自动打通并续播。",
                startRows);

        // Primary Section ②: 播放内核与解码
        // NOTE: Engine mapping MUST preserve exact `new int[] {0, 1, 2, 3}` (Media3=0, System=1,
        // IJK=2, MPV=3).
        List<View> coreRows = new ArrayList<>();
        coreRows.add(
                coreIntRow(
                        shell,
                        sv,
                        "ms-player-engine",
                        MobileIcons.IC_ENGINE,
                        TINT_BLUE,
                        "默认播放内核",
                        Prefs.PLAYER_ENGINE,
                        new String[] {"智能推荐 (Media3)", "系统原生播放器", "兼容内核 (IJK)", "高画质影院 (MPV)"},
                        new String[] {"Media3", "系统原生", "IJK", "MPV"},
                        new int[] {0, 1, 2, 3},
                        0,
                        false));
        coreRows.add(
                mobileToggleRow(
                        a,
                        "ms-auto-switch-kernel",
                        MobileIcons.IC_REFRESH,
                        TINT_GREEN,
                        "起播失败自动切核",
                        Prefs.AUTO_SWITCH_KERNEL,
                        true,
                        null));
        coreRows.add(
                coreIntRow(
                        shell,
                        sv,
                        "ms-decoder-mode",
                        MobileIcons.IC_SLIDERS,
                        TINT_TEAL,
                        "视频解码方式",
                        Prefs.DECODER_MODE,
                        new String[] {"自动选择（推荐）", "硬件解码优先", "软件解码优先"},
                        new String[] {"自动", "硬解优先", "软解优先"},
                        new int[] {0, 1, 2},
                        0,
                        false));
        addSection(a, body, "播放内核与解码", null, coreRows);

        // Primary Section ③: 触控手势与状态栏
        List<View> hudGestureRows = new ArrayList<>();
        hudGestureRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SLIDERS,
                                TINT_BLUE,
                                "全屏分区手势",
                                "双击与长按",
                                () -> editFullscreenGestures(a)),
                        "ms-zone-gestures"));
        float curBoost = a.mobilePrefs().getFloat(Prefs.LONG_PRESS_SPEED, 2.0f);
        hudGestureRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SPEED,
                                TINT_BLUE,
                                "长按加速倍速",
                                String.format(Locale.US, "%.1f×", curBoost),
                                () -> {
                                    String[] labels = {"1.5×", "2.0×（推荐）", "2.5×", "3.0×", "4.0×"};
                                    float[] vals = {1.5f, 2.0f, 2.5f, 3.0f, 4.0f};
                                    int sel = 1;
                                    for (int i = 0; i < vals.length; i++) {
                                        if (Math.abs(vals[i] - curBoost) < 0.1f) sel = i;
                                    }
                                    MobileBottomSheet.showPicker(
                                            a,
                                            "长按加速倍速",
                                            "长按画面右滑可平滑提速，松手恢复原速",
                                            labels,
                                            sel,
                                            idx -> {
                                                a.mobilePrefs()
                                                        .edit()
                                                        .putFloat(Prefs.LONG_PRESS_SPEED, vals[idx])
                                                        .apply();
                                                reloadPreservingScroll(shell, sv);
                                            });
                                }),
                        "ms-long-speed"));
        int hudMask = a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD, 7);
        int hudAnchor =
                MobilePlayerOverlay.clampAnchor(
                        a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, 0));
        int hudOffX =
                MobilePlayerOverlay.clampOffsetXDp(
                        a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0));
        int hudOffY =
                MobilePlayerOverlay.clampOffsetYDp(
                        a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0));
        boolean hudFollowHide =
                a.mobilePrefs().getBoolean(Prefs.PLAYER_CORNER_HUD_FOLLOW_CONTROLS, false);
        String hudSummary = describeHudMaskCompact(hudMask);
        if ((hudMask & MobilePlayerOverlay.REAL_CORNER_HUD_MASK) != 0 && hudFollowHide) {
            hudSummary = hudSummary + " · 仅随HUD";
        }
        if (MobilePlayerOverlay.hasCustomCornerHudPosition(hudAnchor, hudOffX, hudOffY)) {
            hudSummary =
                    hudSummary
                            + " · "
                            + MobilePlayerOverlay.describeCornerPosition(
                                    hudAnchor, hudOffX, hudOffY);
        }
        hudGestureRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_BATTERY,
                                TINT_GREEN,
                                "状态信息与角落位置",
                                hudSummary,
                                () -> showCornerHudConfigSheet(shell, sv)),
                        "ms-corner-hud"));
        String wmSummary =
                MobilePlayerOverlay.describeWatermarkSummary(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_MODE,
                                        MobilePlayerOverlay.WATERMARK_MODE_ALWAYS),
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_POS,
                                        MobilePlayerOverlay.WATERMARK_POS_TOP_LEFT),
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_SCALE,
                                        MobilePlayerOverlay.WATERMARK_SCALE_DEFAULT));
        hudGestureRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SPARKLE,
                                TINT_VIOLET,
                                "播放页透明艺术字",
                                wmSummary,
                                () -> showArtisticWatermarkConfigSheet(shell, sv)),
                        "ms-artistic-watermark"));
        hudGestureRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SORT,
                                TINT_SLATE,
                                "自定义 HUD 按钮",
                                MobilePlayerHudButtons.summary(
                                        a.mobilePrefs().getString(Prefs.MOBILE_HUD_BUTTONS, ""),
                                        a.mobilePrefs()
                                                .getString(
                                                        Prefs.PLAYER_BUTTON_ORDER,
                                                        Prefs.DEFAULT_PLAYER_BUTTON_ORDER),
                                        a.mobilePrefs()
                                                .getInt(
                                                        Prefs.MOBILE_HUD_TOGGLES,
                                                        MobilePlayerHudButtons.TOGGLE_ALL)),
                                () -> showPlayerButtonOrderDialog(shell, sv)),
                        "ms-btn-order"));
        hudGestureRows.add(
                mobileToggleRow(
                        a,
                        "ms-pip-bg",
                        MobileIcons.IC_PIP,
                        TINT_GREEN,
                        "播放时返回桌面自动画中画",
                        Prefs.AUTO_PIP,
                        true,
                        () -> a.syncAutoPip()));
        addSection(a, body, "触控手势与状态栏", null, hudGestureRows);

        // Section ④: 进阶观影调校 (2 concise entries opening focused bottom sheets)
        float curSpeed = a.prefs.getFloat(Prefs.PLAY_SPEED, 1.0f);
        boolean nonDefaultAv =
                Math.abs(curSpeed - 1.0f) >= 0.05f
                        || a.prefs.getInt(Prefs.ASPECT, 0) != 0
                        || !a.prefs.getBoolean(Prefs.HDR_TONE_MAPPING, true)
                        || a.prefs.getBoolean(Prefs.ANIME4K_ENABLED, false)
                        || a.prefs.getBoolean(Prefs.LETTERBOX_BLUR, false)
                        || a.prefs.getInt(Prefs.LOUDNESS_BOOST, 0) != 0
                        || a.prefs.getInt(Prefs.PICTURE_EFFECT, 0) != 0
                        || a.prefs.getInt(Prefs.AUDIO_EFFECT, 0) != 0
                        || a.prefs.getInt(Prefs.BUFFER_SECONDS, 30) != 30;
        int sIntro = Prefs.clampSkipSeconds(a.prefs.getInt(Prefs.SKIP_INTRO, 0));
        int sOutro = Prefs.clampSkipSeconds(a.prefs.getInt(Prefs.SKIP_OUTRO, 0));
        boolean reconciledSlimOn =
                com.cloud.movie.hud.PlayerHudPrefs.isUnifiedSlimProgressEnabled(
                        a, a.mobilePrefs());
        boolean nonDefaultExtra =
                a.mobilePrefs().getInt(Prefs.EPISODE_CLEAN_MODE, 0) != 0
                        || a.prefs.getInt(Prefs.REPEAT_MODE, 0) != 0
                        || sIntro != 0
                        || sOutro != 0
                        || a.mobilePrefs().getBoolean(Prefs.BACKGROUND_PLAY, false)
                        || a.mobilePrefs().getBoolean(Prefs.SWIPE_SWAP_LR, false)
                        || a.mobilePrefs().getBoolean(Prefs.REMEMBER_SOURCE_BRIGHTNESS, false)
                        || a.mobilePrefs().getInt(Prefs.VERTICAL_SWIPE_EPISODE, 1) != 1
                        || !reconciledSlimOn
                        || !a.mobilePrefs().getBoolean(Prefs.FOLDABLE_TABLETOP_SPLIT_HUD, true);

        List<View> tuneRows = new ArrayList<>();
        tuneRows.add(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_SPARKLE,
                        TINT_AMBER,
                        "音画增强与缓冲",
                        nonDefaultAv ? "已自定义" : formatSpeed(curSpeed) + " · 默认",
                        () -> showPlaybackAvSheet(shell, sv, null)));
        tuneRows.add(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_GESTURE,
                        TINT_VIOLET,
                        "手势、集名整理与后台",
                        nonDefaultExtra ? "已自定义" : "双指换集",
                        () -> showPlaybackExtraSheet(shell, sv, null)));
        tuneRows.add(
                coreToggleRow(
                        a,
                        "ms-hls-ad",
                        MobileIcons.IC_FILTER,
                        TINT_CORAL,
                        "自动跳过广告",
                        Prefs.HLS_AD_STRIP,
                        false,
                        () ->
                                MediaDiskCache.hlsAdStripEnabled =
                                        a.prefs.getBoolean(Prefs.HLS_AD_STRIP, false)));
        addSection(a, body, "进阶观影调校", null, tuneRows);

        // Collapsible Section ⑤: 高级内核调试 (progressive disclosure)
        boolean tunneled = a.prefs.getBoolean(Prefs.TUNNELED_PLAYBACK, false);
        boolean swAudio = a.prefs.getBoolean(Prefs.SOFTWARE_AUDIO, false);
        boolean preferAac = a.prefs.getBoolean(Prefs.PREFER_AAC, false);
        int videoOut = a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0);
        boolean hlsProxy = a.prefs.getBoolean(Prefs.HLS_PROXY_ENABLED, true);
        boolean nonDefault = tunneled || swAudio || preferAac || videoOut != 0 || !hlsProxy;
        boolean expandAdv =
                shouldAutoExpandAdvanced(
                        EXPANDED_ADVANCED.contains(MobileSettingsIndex.SUB_PLAYBACK),
                        nonDefault,
                        activeHighlightKey,
                        "ms-tunneled",
                        "ms-sw-audio",
                        "ms-prefer-aac",
                        "ms-video-output",
                        "ms-hls-proxy");

        List<View> advRows = new ArrayList<>();
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-tunneled",
                        MobileIcons.IC_LIVE,
                        TINT_VIOLET,
                        "4K HDR 硬件直通",
                        Prefs.TUNNELED_PLAYBACK,
                        false,
                        null));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-sw-audio",
                        MobileIcons.IC_AUDIO_TRACK,
                        TINT_SLATE,
                        "兼容音频软解码",
                        Prefs.SOFTWARE_AUDIO,
                        false,
                        null));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-prefer-aac",
                        MobileIcons.IC_VOLUME,
                        TINT_SLATE,
                        "优先选择 AAC 音轨",
                        Prefs.PREFER_AAC,
                        false,
                        null));
        advRows.add(
                coreIntRow(
                        shell,
                        sv,
                        "ms-video-output",
                        MobileIcons.IC_FULLSCREEN,
                        TINT_BLUE,
                        "画面渲染输出模式",
                        Prefs.VIDEO_OUTPUT,
                        new String[] {"画质保真优先", "兼容调色模式"},
                        new String[] {"画质保真", "兼容调色"},
                        new int[] {0, 1},
                        0,
                        false));
        advRows.add(
                coreToggleRow(
                        a,
                        "ms-hls-proxy",
                        MobileIcons.IC_LINK,
                        TINT_TEAL,
                        "防盗链视频流修复",
                        Prefs.HLS_PROXY_ENABLED,
                        true,
                        null));
        addCollapsibleAdvancedSection(
                a,
                body,
                MobileSettingsIndex.SUB_PLAYBACK,
                MobileIcons.IC_ENGINE,
                TINT_SLATE,
                "高级内核调试",
                expandAdv,
                nonDefault,
                null,
                advRows);

        if (activeHighlightKey != null && !activeHighlightKey.isEmpty()) {
            if ("ms-play-speed".equals(activeHighlightKey)
                    || "ms-aspect".equals(activeHighlightKey)
                    || "ms-hdr-tone".equals(activeHighlightKey)
                    || "ms-anime4k".equals(activeHighlightKey)
                    || "ms-letterbox".equals(activeHighlightKey)
                    || "ms-loudness".equals(activeHighlightKey)
                    || "ms-picture-effect".equals(activeHighlightKey)
                    || "ms-audio-effect".equals(activeHighlightKey)
                    || "ms-buffer-sec".equals(activeHighlightKey)) {
                final String targetKey = activeHighlightKey;
                body.post(() -> showPlaybackAvSheet(shell, sv, targetKey));
            } else if ("ms-ep-clean".equals(activeHighlightKey)
                    || "ms-repeat-mode".equals(activeHighlightKey)
                    || "ms-manual-skip".equals(activeHighlightKey)
                    || "ms-bg-audio".equals(activeHighlightKey)
                    || "ms-swipe-swap".equals(activeHighlightKey)
                    || "ms-src-bright".equals(activeHighlightKey)
                    || "ms-vert-ep".equals(activeHighlightKey)
                    || "ms-mini-bar".equals(activeHighlightKey)
                    || "ms-foldable-split".equals(activeHighlightKey)) {
                final String targetKey = activeHighlightKey;
                body.post(() -> showPlaybackExtraSheet(shell, sv, targetKey));
            }
        }
    }

    private static void showPlaybackAvSheet(
            final MobileRootShell shell, final ScrollView sv, final String highlightKey) {
        final MainActivity a = shell.a;
        final LinearLayout container = a.vertical();
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] =
                () -> {
                    container.removeAllViews();
                    float curSpeed = a.prefs.getFloat(Prefs.PLAY_SPEED, 1.0f);
                    List<View> avRows = new ArrayList<>();
                    avRows.add(
                            tagged(
                                    MobileSectionGroup.navRow(
                                            a,
                                            MobileIcons.IC_SPEED,
                                            TINT_TEAL,
                                            "默认播放倍速",
                                            formatSpeed(curSpeed),
                                            () -> {
                                                String[] labels = {
                                                    "0.5×",
                                                    "0.75×",
                                                    "1.0×（标准）",
                                                    "1.25×",
                                                    "1.5×",
                                                    "2.0×"
                                                };
                                                float[] vals = {
                                                    0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f
                                                };
                                                int sel = 2;
                                                for (int i = 0; i < vals.length; i++) {
                                                    if (Math.abs(vals[i] - curSpeed) < 0.05f) {
                                                        sel = i;
                                                    }
                                                }
                                                MobileBottomSheet.showPicker(
                                                        a,
                                                        "默认播放倍速",
                                                        "新起播影片默认使用该速度",
                                                        labels,
                                                        sel,
                                                        idx -> {
                                                            a.prefs
                                                                    .edit()
                                                                    .putFloat(
                                                                            Prefs.PLAY_SPEED,
                                                                            vals[idx])
                                                                    .apply();
                                                            if (rebuild[0] != null)
                                                                rebuild[0].run();
                                                            reloadPreservingScroll(shell, sv);
                                                        });
                                            }),
                                    "ms-play-speed"));
                    avRows.add(
                            coreIntRow(
                                    shell,
                                    sv,
                                    "ms-aspect",
                                    MobileIcons.IC_ASPECT,
                                    TINT_BLUE,
                                    "默认画面比例",
                                    Prefs.ASPECT,
                                    new String[] {"自适应", "拉伸铺满", "16:9 宽屏", "4:3 经典", "裁切填充"},
                                    new String[] {"自适应", "铺满", "16:9", "4:3", "裁切"},
                                    new int[] {0, 1, 2, 3, 4},
                                    0,
                                    false));
                    avRows.add(
                            coreToggleRow(
                                    a,
                                    "ms-hdr-tone",
                                    MobileIcons.IC_SUN,
                                    TINT_AMBER,
                                    "HDR 亮暗自适应 (MPV)",
                                    Prefs.HDR_TONE_MAPPING,
                                    true,
                                    () -> reloadPreservingScroll(shell, sv)));
                    avRows.add(
                            coreToggleRow(
                                    a,
                                    "ms-anime4k",
                                    MobileIcons.IC_SPARKLE,
                                    TINT_VIOLET,
                                    "动漫超分增强 (Anime4K)",
                                    Prefs.ANIME4K_ENABLED,
                                    false,
                                    () -> reloadPreservingScroll(shell, sv)));
                    avRows.add(
                            mobileToggleRow(
                                    a,
                                    "ms-letterbox",
                                    MobileIcons.IC_PALETTE,
                                    TINT_CORAL,
                                    "上下黑边柔光填充",
                                    Prefs.LETTERBOX_BLUR,
                                    false,
                                    () -> reloadPreservingScroll(shell, sv)));
                    avRows.add(
                            coreIntRow(
                                    shell,
                                    sv,
                                    "ms-loudness",
                                    MobileIcons.IC_VOLUME,
                                    TINT_ROSE,
                                    "音量响度增益",
                                    Prefs.LOUDNESS_BOOST,
                                    new String[] {"关闭", "+3 dB", "+6 dB", "+10 dB", "+15 dB"},
                                    new String[] {"关闭", "+3 dB", "+6 dB", "+10 dB", "+15 dB"},
                                    new int[] {0, 3, 6, 10, 15},
                                    0,
                                    false));
                    avRows.add(
                            coreIntRow(
                                    shell,
                                    sv,
                                    "ms-picture-effect",
                                    MobileIcons.IC_BRIGHTNESS,
                                    TINT_AMBER,
                                    "画面色彩风格",
                                    Prefs.PICTURE_EFFECT,
                                    new String[] {"原始色彩", "明亮鲜活", "影院质感", "柔和护眼"},
                                    new String[] {"原始", "明亮", "影院", "柔和"},
                                    new int[] {0, 1, 2, 3},
                                    0,
                                    false));
                    avRows.add(
                            coreIntRow(
                                    shell,
                                    sv,
                                    "ms-audio-effect",
                                    MobileIcons.IC_AUDIO_TRACK,
                                    TINT_GREEN,
                                    "音频均衡音效",
                                    Prefs.AUDIO_EFFECT,
                                    new String[] {"原声输出", "影院环绕", "人声清晰", "柔和低音"},
                                    new String[] {"原声", "影院", "人声清晰", "柔和低音"},
                                    new int[] {0, 1, 2, 3},
                                    0,
                                    false));
                    avRows.add(
                            coreIntRow(
                                    shell,
                                    sv,
                                    "ms-buffer-sec",
                                    MobileIcons.IC_TIMER,
                                    TINT_SLATE,
                                    "网络预缓冲时长",
                                    Prefs.BUFFER_SECONDS,
                                    new String[] {"15 秒 · 省内存", "30 秒 · 推荐", "50 秒 · 防卡顿"},
                                    new String[] {"15 秒", "30 秒", "50 秒"},
                                    new int[] {15, 30, 50},
                                    30,
                                    false));
                    container.addView(
                            MobileSectionGroup.create(a, null, null, avRows),
                            new LinearLayout.LayoutParams(-1, -2));
                };
        rebuild[0].run();
        activeSubSheetRefresher = rebuild[0];
        MobileBottomSheet.SheetHandle handle =
                MobileBottomSheet.showHandle(
                        a, "音画增强与缓冲", "按需调校画面比例、HDR、音效与缓冲", null, null, container, true);
        handle.dialog.setOnDismissListener(
                d -> {
                    if (activeSubSheetRefresher == rebuild[0]) {
                        activeSubSheetRefresher = null;
                    }
                });
        revealSheetSetting(a, container, highlightKey);
    }

    private static void showPlaybackExtraSheet(
            final MobileRootShell shell, final ScrollView sv, final String highlightKey) {
        final MainActivity a = shell.a;
        final LinearLayout container = a.vertical();
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] =
                () -> {
                    container.removeAllViews();
                    int sIntro = Prefs.clampSkipSeconds(a.prefs.getInt(Prefs.SKIP_INTRO, 0));
                    int sOutro = Prefs.clampSkipSeconds(a.prefs.getInt(Prefs.SKIP_OUTRO, 0));
                    String skipVal =
                            (sIntro == 0 && sOutro == 0) ? "未设置" : (sIntro + "s / " + sOutro + "s");
                    boolean reconciledSlimOn =
                            com.cloud.movie.hud.PlayerHudPrefs.isUnifiedSlimProgressEnabled(
                                    a, a.mobilePrefs());
                    List<View> extraRows = new ArrayList<>();
                    extraRows.add(
                            mobileIntRow(shell, sv, "ms-ep-clean", MobileIcons.IC_SPARKLE,
                                    TINT_VIOLET, "自动整理清晰集名", Prefs.EPISODE_CLEAN_MODE,
                                    new String[] {"本地智能净化（毫秒级）", "关闭（显示原名）"},
                                    new String[] {"本地净化", "关闭"}, new int[] {0, 1},
                                    0,
                                    false));
                    extraRows.add(
                            coreIntRow(
                                    shell,
                                    sv,
                                    "ms-repeat-mode",
                                    MobileIcons.IC_REPEAT,
                                    TINT_AMBER,
                                    "循环播放模式",
                                    Prefs.REPEAT_MODE,
                                    new String[] {"关闭循环", "单集循环", "列表循环"},
                                    new String[] {"关闭", "单集循环", "列表循环"},
                                    new int[] {0, 1, 2},
                                    0,
                                    false));
                    extraRows.add(
                            tagged(
                                    MobileSectionGroup.navRow(
                                            a,
                                            MobileIcons.IC_TIMER,
                                            TINT_AMBER,
                                            "跳过片头 / 片尾秒数",
                                            skipVal,
                                            () ->
                                                    MobileBottomSheet.showPicker(
                                                            a,
                                                            "片头 / 片尾跳过设置",
                                                            "当前全局片头 "
                                                                    + sIntro
                                                                    + " 秒 · 片尾 "
                                                                    + sOutro
                                                                    + " 秒",
                                                            new String[] {
                                                                "调节全局跳过片头秒数",
                                                                "调节全局跳过片尾秒数",
                                                                "单部影片独立记录 ("
                                                                        + PlaybackControls
                                                                                .countVideoSkipRecords(
                                                                                        a)
                                                                        + ")",
                                                                "清零全局片头片尾"
                                                            },
                                                            0,
                                                            idx -> {
                                                                if (idx == 0) {
                                                                    PlaybackControls
                                                                            .showSkipAdjuster(
                                                                                    a,
                                                                                    true,
                                                                                    0,
                                                                                    0,
                                                                                    () -> {
                                                                                        if (rebuild[
                                                                                                        0]
                                                                                                != null) {
                                                                                            rebuild[
                                                                                                    0]
                                                                                                    .run();
                                                                                        }
                                                                                        reloadPreservingScroll(
                                                                                                shell,
                                                                                                sv);
                                                                                    });
                                                                } else if (idx == 1) {
                                                                    PlaybackControls
                                                                            .showSkipAdjuster(
                                                                                    a,
                                                                                    false,
                                                                                    0,
                                                                                    0,
                                                                                    () -> {
                                                                                        if (rebuild[
                                                                                                        0]
                                                                                                != null) {
                                                                                            rebuild[
                                                                                                    0]
                                                                                                    .run();
                                                                                        }
                                                                                        reloadPreservingScroll(
                                                                                                shell,
                                                                                                sv);
                                                                                    });
                                                                } else if (idx == 2) {
                                                                    PlaybackControls
                                                                            .showVideoSkipRecordsDialog(
                                                                                    a,
                                                                                    () -> {
                                                                                        if (rebuild[
                                                                                                        0]
                                                                                                != null) {
                                                                                            rebuild[
                                                                                                    0]
                                                                                                    .run();
                                                                                        }
                                                                                        reloadPreservingScroll(
                                                                                                shell,
                                                                                                sv);
                                                                                    });
                                                                } else {
                                                                    a.prefs
                                                                            .edit()
                                                                            .putInt(
                                                                                    Prefs
                                                                                            .SKIP_INTRO,
                                                                                    0)
                                                                            .putInt(
                                                                                    Prefs
                                                                                            .SKIP_OUTRO,
                                                                                    0)
                                                                            .apply();
                                                                    if (rebuild[0] != null) {
                                                                        rebuild[0].run();
                                                                    }
                                                                    reloadPreservingScroll(
                                                                            shell, sv);
                                                                }
                                                            })),
                                    "ms-manual-skip"));
                    extraRows.add(
                            mobileToggleRow(
                                    a,
                                    "ms-bg-audio",
                                    MobileIcons.IC_AUDIO_TRACK,
                                    TINT_VIOLET,
                                    "后台与锁屏继续听剧",
                                    Prefs.BACKGROUND_PLAY,
                                    false,
                                    () -> reloadPreservingScroll(shell, sv)));
                    extraRows.add(
                            mobileToggleRow(
                                    a,
                                    "ms-swipe-swap",
                                    MobileIcons.IC_GESTURE,
                                    TINT_CORAL,
                                    "互换左右滑动手势",
                                    Prefs.SWIPE_SWAP_LR,
                                    false,
                                    () -> reloadPreservingScroll(shell, sv)));
                    extraRows.add(
                            mobileToggleRow(
                                    a,
                                    "ms-src-bright",
                                    MobileIcons.IC_BRIGHTNESS,
                                    TINT_AMBER,
                                    "按片源记忆亮度",
                                    Prefs.REMEMBER_SOURCE_BRIGHTNESS,
                                    false,
                                    () -> reloadPreservingScroll(shell, sv)));
                    extraRows.add(
                            mobileIntRow(
                                    shell,
                                    sv,
                                    "ms-vert-ep",
                                    MobileIcons.IC_GESTURE,
                                    TINT_VIOLET,
                                    "上下滑动切换上下集",
                                    Prefs.VERTICAL_SWIPE_EPISODE,
                                    new String[] {"关闭上下滑换集", "双指上下滑（防误触）", "中区单指上下滑"},
                                    new String[] {"关闭", "双指", "单指"},
                                    new int[] {0, 1, 2},
                                    1,
                                    false));
                    extraRows.add(
                            mobileToggleRow(
                                    a,
                                    "ms-mini-bar",
                                    MobileIcons.IC_SLIDERS,
                                    TINT_TEAL,
                                    "隐藏按钮时保留进度线",
                                    Prefs.MINI_PROGRESS_BAR,
                                    reconciledSlimOn,
                                    () -> {
                                        boolean on =
                                                a.mobilePrefs()
                                                        .getBoolean(Prefs.MINI_PROGRESS_BAR, true);
                                        com.cloud.movie.hud.PlayerHudPrefs
                                                .setUnifiedSlimProgressEnabled(
                                                        a, a.mobilePrefs(), on);
                                        if (a.mobilePlayerOverlay != null) {
                                            a.mobilePlayerOverlay.syncControlsVisibility();
                                        }
                                        if (a.playerChrome != null) {
                                            a.playerChrome.update();
                                        }
                                        reloadPreservingScroll(shell, sv);
                                    }));
                    extraRows.add(
                            mobileToggleRow(
                                    a,
                                    "ms-foldable-split",
                                    MobileIcons.IC_ASPECT,
                                    TINT_VIOLET,
                                    "折叠屏半折分屏",
                                    Prefs.FOLDABLE_TABLETOP_SPLIT_HUD,
                                    true,
                                    () -> {
                                        if (a.foldableTabletop != null) {
                                            a.foldableTabletop.onPreferenceChanged();
                                        }
                                        reloadPreservingScroll(shell, sv);
                                    }));
                    container.addView(
                            MobileSectionGroup.create(a, null, null, extraRows),
                            new LinearLayout.LayoutParams(-1, -2));
                };
        rebuild[0].run();
        activeSubSheetRefresher = rebuild[0];
        MobileBottomSheet.SheetHandle handle =
                MobileBottomSheet.showHandle(
                        a, "手势、集名整理与后台", "手势偏好、连播规则与折叠屏体验", null, null, container, true);
        handle.dialog.setOnDismissListener(
                d -> {
                    if (activeSubSheetRefresher == rebuild[0]) {
                        activeSubSheetRefresher = null;
                    }
                });
        revealSheetSetting(a, container, highlightKey);
    }

    // =========================================================================
    // SUB 4: 字幕与弹幕 (Cluster 2 — 内容与观影)
    // =========================================================================
    private static void renderSubSubtitleAndDanmaku(
            MobileRootShell shell,
            LinearLayout body,
            final ScrollView sv,
            String activeHighlightKey) {
        final MainActivity a = shell.a;

        // Primary Section ①: 字幕
        int subSize = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, 45));
        int subBot = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24));
        boolean hasSubKeys =
                !a.secretsPrefs().getString(Prefs.SECRET_ASSRT_TOKEN, "").trim().isEmpty()
                        || !a.secretsPrefs()
                                .getString(Prefs.SECRET_OPENSUBTITLES_KEY, "")
                                .trim()
                                .isEmpty();
        List<View> subRows = new ArrayList<>();
        subRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SUBTITLE,
                                TINT_VIOLET,
                                "字幕样式与预览调校",
                                subSize + " / " + subBot + "dp",
                                () ->
                                        PlaybackControls.showSubtitleAdjuster(
                                                a, null, () -> reloadPreservingScroll(shell, sv))),
                        "ms-sub-adjust"));
        subRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_LINK,
                                TINT_BLUE,
                                "在线字幕搜刮凭据",
                                hasSubKeys ? "已配置" : "未配置",
                                () -> showOnlineSubtitleCredentialDialog(shell, sv)),
                        "ms-online-sub"));
        addSection(a, body, "字幕", null, subRows);

        // Primary Section ②: 弹幕
        List<View> dmRows = new ArrayList<>();
        dmRows.add(
                coreToggleRow(
                        a,
                        "ms-danmaku-def",
                        MobileIcons.IC_DANMAKU,
                        TINT_GREEN,
                        "播放时默认开启弹幕",
                        Prefs.DANMAKU_DEFAULT,
                        true,
                        () -> {
                            boolean on = a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true);
                            DanmuSettingsPanel.DanmuConfig cur =
                                    DanmuSettingsPanel.loadConfig(a, false);
                            DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
                            b.enabled = on;
                            DanmuSettingsPanel.saveConfig(a, b.build());
                        }));
        dmRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_SLIDERS,
                                TINT_VIOLET,
                                "弹幕样式与屏蔽设置",
                                DanmuSettingsPanel.formatCompactStatus(
                                        DanmuSettingsPanel.loadConfig(a, false)),
                                () -> {
                                    Dialog dlg = DanmuSettingsPanel.showDialog(a, false, null);
                                    dlg.setOnDismissListener(
                                            d -> {
                                                if (!a.isFinishing()
                                                        && (Build.VERSION.SDK_INT < 17
                                                                || !a.isDestroyed())) {
                                                    reloadPreservingScroll(shell, sv);
                                                }
                                            });
                                }),
                        "ms-danmu-panel"));
        List<OnlineSubtitleDanmakuService.DanmakuSource> dmList =
                OnlineSubtitleDanmakuService.loadDanmakuSources(a);
        dmRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_REFRESH,
                                TINT_CORAL,
                                "弹幕源管理与测速",
                                dmList.size() + " 个",
                                () -> showDanmakuSourcesDialog(shell, sv)),
                        "ms-danmaku-src"));
        addSection(a, body, "弹幕", null, dmRows);
    }

    // =========================================================================
    // SUB 5: 媒体库与刮削
    // =========================================================================
    private static void renderSubMediaServices(
            MobileRootShell shell, LinearLayout body, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);


        // Section ①: 云盘与媒体库
        int loggedDrives = AccountPanel.loggedDriveCount(a);
        int alistCount = AlistAccounts.list(a).size();
        int embyCount = MobileEmbyAccounts.listSaved(a).size();
        List<View> driveRows = new ArrayList<>();
        driveRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_NETDISK,
                                TINT_BLUE,
                                "我的云盘",
                                loggedDrives > 0 ? ("已登 " + loggedDrives + " 项") : "扫码授权",
                                () -> AccountPanel.show(a, null)),
                        "ms-netdisk"));
        driveRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_FOLDER,
                                TINT_GREEN,
                                "AList 网盘挂载",
                                alistCount > 0 ? (alistCount + " 个") : "未挂载",
                                () ->
                                        AlistAccounts.openManager(
                                                a, () -> reloadPreservingScroll(shell, sv))),
                        "ms-alist"));
        driveRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_LIVE,
                                TINT_VIOLET,
                                "Emby 私有媒体库",
                                embyCount > 0 ? (embyCount + " 台") : "未连接",
                                () -> EmbyEngine.openManager(a)),
                        "ms-emby"));
        addSection(a, body, "云盘与私有媒体库", null, driveRows);

        // Section ②: 影片资料、评分与追剧 (single canonical home for metadata, ratings & badges)
        String bgmUser = a.secretsPrefs().getString(Prefs.SECRET_BANGUMI_USERNAME, "").trim();
        boolean traktBound =
                !a.secretsPrefs().getString(Prefs.SECRET_TRAKT_TOKEN, "").trim().isEmpty()
                        && !a.secretsPrefs()
                                .getString(Prefs.SECRET_TRAKT_CLIENT_ID, "")
                                .trim()
                                .isEmpty();
        int boundTrackers = (bgmUser.isEmpty() ? 0 : 1) + (traktBound ? 1 : 0);

        List<View> trackerRows = new ArrayList<>();
        trackerRows.add(tagged(MobileSectionGroup.navRow(a, MobileIcons.IC_STAR, TINT_BLUE,
                "网站影视元数据", "TMDB / MDBList / 评分", () -> MobileAccountPage.openMedia(a)),
                "ms-web-metadata"));
        MobileWebsiteMetadata web = TmdbService.website(a);
        if (!web.ownsTmdb()) {
            trackerRows.add(mobileToggleRow(a, "ms-tmdb-enabled", MobileIcons.IC_STAR,
                    TINT_GREEN, "使用 TMDB 影片资料", Prefs.TMDB_ENABLED, true, null));
            trackerRows.add(tmdbPersonalApiRow(shell, sv));
        }
        if (!web.ownsList()) trackerRows.add(mdblistApiRow(shell, sv));
        if (!web.ratings) trackerRows.add(detailRatingsRow(shell, sv));
        trackerRows.add(mediaBadgesRow(shell, sv));
        trackerRows.add(
                tagged(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_REPEAT,
                                TINT_GREEN,
                                "Bangumi / Trakt 追剧",
                                boundTrackers > 0 ? ("已绑定 " + boundTrackers + " 项") : "未绑定",
                                () -> showTrackingAccountsDialog(shell, sv)),
                        "ms-bgm-trakt"));
        addSection(a, body, "影片资料、评分与追剧", null, trackerRows);

    }

    private static void renderSubSyncAndTvConnect(
            MobileRootShell shell, LinearLayout body, final ScrollView sv, String activeHighlightKey) {
        MainActivity a = shell.a;
        addSection(a, body, "电视与局域网", null, Arrays.<View>asList(tagged(
                MobileSectionGroup.navRow(a, MobileIcons.IC_LIVE, TINT_TEAL,
                        "电视遥控器与推送", "扫码配对、遥控和远程推送", () -> MobileTvRemote.show(a)),
                "ms-tv-remote"), tagged(
                MobileSectionGroup.navRow(a, MobileIcons.IC_LINK, TINT_VIOLET,
                        "局域网爬虫网关 (Spider)", SpiderGatewayDialog.statusSummary(a),
                        () -> SpiderGatewayDialog.show(a, () -> reloadPreservingScroll(shell, sv))),
                "ms-spider-gw")));
    }

    private static void renderSubStorageUpdateAndAbout(
            MobileRootShell shell, LinearLayout body, final ScrollView sv) {
        MainActivity a = shell.a;
        addSection(a, body, "存储", null, Arrays.<View>asList(
                coreIntRow(shell, sv, "ms-disk-cache", MobileIcons.IC_STORAGE, TINT_AMBER,
                        "视频缓存上限", Prefs.MEDIA_CACHE_MB,
                        new String[] {"关闭磁盘视频缓存", "128 MB", "256 MB · 推荐", "512 MB", "1024 MB"},
                        new String[] {"关闭", "128 MB", "256 MB", "512 MB", "1024 MB"},
                        new int[] {0, 128, 256, 512, 1024}, 256, false),
                tagged(MobileSectionGroup.navRow(a, MobileIcons.IC_TRASH, TINT_ROSE,
                        "清理缓存", null, () -> showCacheCleanupSheet(a)),
                        "ms-clear-caches")));
        addSection(a, body, "记录管理", null, Arrays.<View>asList(
                tagged(MobileSectionGroup.navRow(a, MobileIcons.IC_HISTORY, TINT_BLUE,
                        "观看历史", "续播与历史管理", () -> MobileHistorySettings.show(a)), "ms-watch-history"),
                tagged(MobileSectionGroup.actionRow(a, MobileIcons.IC_SEARCH, TINT_ROSE,
                        "清空搜索历史", null, MobileTheme.of(a).danger, () ->
                        MobileBottomSheet.showConfirm(a, "清空全部搜索历史？",
                                "将永久清除本机搜索关键词记录。", "清空搜索历史", true, () -> {
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    a.toast("已清空搜索历史");
                                })), "ms-clear-search")));
        addSection(a, body, "关于", null, Arrays.<View>asList(
                tagged(MobileSectionGroup.navRow(a, MobileIcons.IC_CLOUD_SYNC, TINT_BLUE,
                        "检查软件更新", formatUpdateBadge(a),
                        () -> a.open(new MainActivity.Screen(() -> new UpdateScreen(a).show()), true)),
                        "ms-updates"),
                tagged(versionInfoRow(a), "ms-version")));
    }

    private static View versionInfoRow(MainActivity a) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(a.dp(56));
        row.setPadding(a.dp(14), a.dp(13), a.dp(14), a.dp(13));
        row.addView(a.text("当前版本号", 15f, p.textPrimary),
                new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(a.text("v" + UpdateManager.installedVersion(a), 13f, p.textTertiary));
        return row;
    }

    private static void showCacheCleanupSheet(final MainActivity a) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];

        LinearLayout content = a.vertical();
        content.setPadding(0, a.dp(4), 0, a.dp(4));

        // Safe temporary caches (zero personal data impact)
        List<View> safeRows = new ArrayList<>();
        safeRows.add(
                MobileSectionGroup.actionRow(
                        a,
                        MobileIcons.IC_PALETTE,
                        TINT_BLUE,
                        "清理图片与首页快照缓存",
                        null,
                        p.textPrimary,
                        () -> {
                            a.images.evictAll();
                            a.homeData.clear();
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            a.toast("已清理图片与首页快照缓存");
                        }));
        View mediaRow =
                MobileSectionGroup.actionRow(
                        a,
                        MobileIcons.IC_STORAGE,
                        TINT_AMBER,
                        "清理边播边存视频缓存",
                        "统计中…",
                        p.textPrimary,
                        () -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            clearDiskCaches(a, true, false);
                        });
        safeRows.add(mediaRow);
        View metadataRow =
                MobileSectionGroup.actionRow(
                        a,
                        MobileIcons.IC_SPARKLE,
                        TINT_VIOLET,
                        "清理推荐榜单与评分缓存",
                        "统计中…",
                        p.textPrimary,
                        () -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            clearDiskCaches(a, false, true);
                        });
        safeRows.add(metadataRow);
        safeRows.add(
                MobileSectionGroup.actionRow(
                        a,
                        MobileIcons.IC_REFRESH,
                        TINT_GREEN,
                        "一键清理全部临时缓存",
                        null,
                        p.accent,
                        () -> {
                            a.images.evictAll();
                            a.homeData.clear();
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            clearDiskCaches(a, true, true);
                        }));
        addSection(a, content, "临时缓存", "保留收藏、观看记录和离线下载。使用中的缓存可能会重新生成。", safeRows);

        handleRef[0] = MobileBottomSheet.showHandle(
                a, "清理缓存", "仅清理临时缓存", null, null, content, true);
        if (handleRef[0].dialog == null) return;
        a.worker.execute(() -> {
            String media = cacheLabel(a, true);
            String metadata = cacheLabel(a, false);
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed() || !handleRef[0].dialog.isShowing()) return;
                ((TextView) mediaRow.findViewWithTag("nav-row-value")).setText(media);
                ((TextView) metadataRow.findViewWithTag("nav-row-value")).setText(metadata);
            });
        });
    }

    private static String cacheLabel(MainActivity a, boolean media) {
        try {
            return cacheSizeLabel(media ? estimateMediaCacheBytes(a) : metadataCacheBytes(a));
        } catch (RuntimeException failed) {
            return "无法统计";
        }
    }

    static String cacheSizeLabel(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return bytes / 1024 + " KB";
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    private static long metadataCacheBytes(MainActivity a) {
        return TmdbService.cacheBytes(a) + MobileCuratedDiscovery.cacheBytes(a.getCacheDir())
                + TrackingRatingService.mdblistCacheBytes(a.getCacheDir());
    }

    private static void clearDiskCaches(MainActivity a, boolean media, boolean metadata) {
        a.worker.execute(() -> {
            boolean cleared;
            try {
                if (media) clearMediaDiskCache(a);
                if (metadata) {
                    MobileCuratedDiscovery.clearCache(a.getCacheDir());
                    TmdbService.clearCache(a);
                    TrackingRatingService.clearMdblistCache(a);
                }
                cleared = (!media || estimateMediaCacheBytes(a) == 0)
                        && (!metadata || metadataCacheBytes(a) == 0);
            } catch (RuntimeException failed) {
                cleared = false;
            }
            String result = cleared ? "缓存清理完成" : "部分缓存仍在使用或未能清理";
            a.runOnUiThread(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) a.toast(result);
            });
        });
    }

    private static void editFullscreenGestures(MainActivity a) {
        String[] regions = {"左侧", "中央", "右侧"};
        String[] keys = {"left", "center", "right"};
        String[] actions = {
            "play_pause", "back_10s", "forward_10s", "controls", "fullscreen", "none", "speed"
        };
        String[] labels = {"播放 / 暂停", "后退 10 秒", "前进 10 秒", "显示 / 隐藏控制栏", "切换横竖屏", "关闭", "按住加速"};
        String[] options = new String[6];
        for (int i = 0; i < options.length; i++)
            options[i] = regions[i % 3] + (i < 3 ? "双击" : "长按");
        MobileBottomSheet.showPicker(
                a,
                "全屏分区手势",
                "选择要设置的区域",
                options,
                -1,
                i -> {
                    boolean hold = i >= 3;
                    String key = "gesture_" + (hold ? "hold_" : "tap_") + keys[i % 3];
                    String[] names = new String[(hold ? actions.length : actions.length - 1) + 1];
                    names[0] = "使用默认设置";
                    System.arraycopy(labels, 0, names, 1, names.length - 1);
                    String current = a.mobilePrefs().getString(key, "");
                    int selected = java.util.Arrays.asList(actions).indexOf(current) + 1;
                    MobileBottomSheet.showPicker(
                            a,
                            options[i],
                            "选择快捷操作",
                            names,
                            selected,
                            j -> {
                                SharedPreferences.Editor ed = a.mobilePrefs().edit();
                                if (j == 0) ed.remove(key);
                                else ed.putString(key, actions[j - 1]);
                                ed.apply();
                                a.toast(options[i] + " · " + names[j]);
                            });
                });
    }

    private static void showTrackingAccountsDialog(
            final MobileRootShell shell, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final SharedPreferences sec = a.secretsPrefs();
        LinearLayout form = a.vertical();
        form.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4));

        final EditText bgmUser =
                formField(
                        a,
                        form,
                        "Bangumi 用户名 / UID（同步「在看」番剧列表）",
                        "例如：sai",
                        sec.getString(Prefs.SECRET_BANGUMI_USERNAME, ""),
                        false);
        final EditText bgmToken =
                formField(
                        a,
                        form,
                        "Bangumi Access Token（可选，读取私有收藏需要）",
                        "Bearer Token",
                        sec.getString(Prefs.SECRET_BANGUMI_TOKEN, ""),
                        true);
        final EditText traktClient =
                formField(
                        a,
                        form,
                        "Trakt Client ID",
                        "Client ID",
                        sec.getString(Prefs.SECRET_TRAKT_CLIENT_ID, ""),
                        false);
        final EditText traktToken =
                formField(
                        a,
                        form,
                        "Trakt 个人访问令牌",
                        "Access Token",
                        sec.getString(Prefs.SECRET_TRAKT_TOKEN, ""),
                        true);
        final EditText doubanCookie =
                formField(
                        a,
                        form,
                        "豆瓣 Cookie（可选，用于同步豆瓣个人在看与想看）",
                        "dbcl2=…",
                        sec.getString(Prefs.SECRET_DOUBAN_COOKIE, ""),
                        true);

        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];
        Runnable onSave =
                () -> {
                    sec.edit()
                            .putString(
                                    Prefs.SECRET_TRAKT_CLIENT_ID,
                                    traktClient.getText().toString().trim())
                            .putString(
                                    Prefs.SECRET_TRAKT_TOKEN,
                                    traktToken.getText().toString().trim())
                            .putString(
                                    Prefs.SECRET_BANGUMI_USERNAME,
                                    bgmUser.getText().toString().trim())
                            .putString(
                                    Prefs.SECRET_BANGUMI_TOKEN,
                                    bgmToken.getText().toString().trim())
                            .putString(
                                    Prefs.SECRET_DOUBAN_COOKIE,
                                    doubanCookie.getText().toString().trim())
                            .apply();
                    if (hRef[0] != null) hRef[0].dismiss();
                    a.toast("追剧账号已保存");
                    reloadPreservingScroll(shell, sv);
                };
        a.gap(form, 4);
        form.addView(
                buildSheetActionPill(a, p, "保存追剧账号", true, onSave),
                new LinearLayout.LayoutParams(-1, a.dp(44)));

        hRef[0] =
                MobileBottomSheet.showHandle(
                        a, "追剧账号配置", "仅保存在本机，用于同步个人在看追剧日历", "保存", onSave, form, true);
    }

    private static void showOnlineSubtitleCredentialDialog(
            final MobileRootShell shell, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final SharedPreferences sec = a.secretsPrefs();
        LinearLayout form = a.vertical();
        form.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4));

        TextView note =
                a.text(
                        "SubHD 免密钥可用；下方填写个人免费 Token 可启用射手网与 OpenSubtitles 在线检索。",
                        12f,
                        p.textSecondary);
        note.setLineSpacing(a.dp(2f), 1f);
        form.addView(note);
        a.gap(form, 10);

        final EditText assrt =
                formField(
                        a,
                        form,
                        "射手网(伪) Assrt API Token (assrt.net 个人中心获取)",
                        "32位 Token",
                        sec.getString(Prefs.SECRET_ASSRT_TOKEN, ""),
                        true);
        final EditText osKey =
                formField(
                        a,
                        form,
                        "OpenSubtitles REST v1 API Key (opensubtitles.com)",
                        "API Key",
                        sec.getString(Prefs.SECRET_OPENSUBTITLES_KEY, ""),
                        true);

        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];
        Runnable onSave =
                () -> {
                    sec.edit()
                            .putString(Prefs.SECRET_ASSRT_TOKEN, assrt.getText().toString().trim())
                            .putString(
                                    Prefs.SECRET_OPENSUBTITLES_KEY,
                                    osKey.getText().toString().trim())
                            .apply();
                    if (hRef[0] != null) hRef[0].dismiss();
                    a.toast("在线字幕凭据已保存在本机");
                    reloadPreservingScroll(shell, sv);
                };
        a.gap(form, 4);
        form.addView(
                buildSheetActionPill(a, p, "保存凭据", true, onSave),
                new LinearLayout.LayoutParams(-1, a.dp(44)));

        hRef[0] =
                MobileBottomSheet.showHandle(
                        a, "在线字幕站凭据", "仅保存在本机，用于解锁射手网与 OpenSubtitles", "保存", onSave, form, true);
    }

    private static void showDanmakuSourcesDialog(final MobileRootShell shell, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final List<OnlineSubtitleDanmakuService.DanmakuSource> list =
                OnlineSubtitleDanmakuService.loadDanmakuSources(a);
        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];
        LinearLayout box = a.vertical();
        box.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4));

        if (list.isEmpty()) {
            box.addView(a.text("未添加自定义服务。开启弹幕后，网站点播会使用片名搜索内置平台。", 12.5f, p.textSecondary));
        } else {
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final OnlineSubtitleDanmakuService.DanmakuSource s = list.get(i);
                LinearLayout r = a.row();
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(a.dp(12), a.dp(9), a.dp(10), a.dp(9));
                r.setBackground(MobileTheme.subtleBg(a, 12));
                String lat =
                        s.latencyMs > 0
                                ? (s.latencyMs >= 9999 ? "超时" : (s.latencyMs + "ms"))
                                : "未测速";
                LinearLayout col = a.vertical();
                TextView nameTv = a.text((i + 1) + ". " + s.name + " · " + lat, 13f, p.textPrimary);
                nameTv.setTypeface(null, Typeface.BOLD);
                col.addView(nameTv);
                TextView urlTv = a.text(s.baseUrl, 11.5f, p.textSecondary);
                urlTv.setSingleLine(true);
                urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(urlTv);
                r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView del = a.text("删除", 12.5f, p.danger);
                del.setTypeface(null, Typeface.BOLD);
                del.setPadding(a.dp(10), a.dp(6), a.dp(6), a.dp(6));
                MobileMotion.bindPress(del, 0.92f);
                del.setOnClickListener(
                        v ->
                                MobileBottomSheet.showConfirm(
                                        a,
                                        "删除该弹幕源？",
                                        "将移除自定义弹幕源“" + s.name + "”，不影响内置弹弹Play 接口。",
                                        "删除弹幕源",
                                        true,
                                        () -> {
                                            if (idx >= 0 && idx < list.size()) {
                                                list.remove(idx);
                                                OnlineSubtitleDanmakuService.saveDanmakuSources(
                                                        a, list);
                                            }
                                            if (hRef[0] != null) {
                                                hRef[0].dismiss();
                                            }
                                            a.toast("已删除弹幕源");
                                            reloadPreservingScroll(shell, sv);
                                        }));
                r.addView(del);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = a.dp(6);
                box.addView(r, lp);
            }
        }
        a.gap(box, 10);
        final EditText nameIn = formField(a, box, "新增弹幕源名称", "例如：自建弹幕库", "", false);
        final EditText urlIn =
                formField(
                        a, box, "弹幕 API 根地址 (兼容 /api/v2/search/episodes)", "https://…", "", false);

        Runnable onBenchmark =
                () -> {
                    a.toast("正在并发测速全部弹幕源…");
                    OnlineSubtitleDanmakuService.benchmarkDanmakuSourcesAsync(
                            a,
                            sorted -> {
                                if (hRef[0] != null) hRef[0].dismiss();
                                a.toast("已按响应延迟从快到慢完成自动排序");
                                reloadPreservingScroll(shell, sv);
                            });
                };
        Runnable onAdd =
                () -> {
                    String u =
                            DanmuSourceManager.normalizeServiceOrigin(
                                    urlIn.getText().toString().trim());
                    if (u == null || u.isEmpty()) {
                        a.toast("请输入有效的 HTTP / HTTPS 弹幕源地址（保留端口与 /dm 等子路径）");
                        return;
                    }
                    String n = nameIn.getText().toString().trim();
                    DanmuSourceManager.addOrUpdateSource(
                            a, n.isEmpty() ? DanmuSourceManager.defaultSourceName(u) : n, u, -1L);
                    if (hRef[0] != null) hRef[0].dismiss();
                    a.toast("已添加弹幕源（设置与自动播放已同步）");
                    reloadPreservingScroll(shell, sv);
                };
        Runnable onDiscover =
                () -> {
                    if (hRef[0] != null) hRef[0].dismiss();
                    DanmuSourceManager.showDiscoverAndAddServiceSheet(
                            a, () -> reloadPreservingScroll(shell, sv));
                };

        box.addView(
                buildSheetActionPill(a, p, "搜索并添加新弹幕源（探测端口与子路径）", false, onDiscover),
                new LinearLayout.LayoutParams(-1, a.dp(42)));
        a.gap(box, 8);
        LinearLayout footerRow = a.row();
        footerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, a.dp(44), 1f);
        blp.rightMargin = a.dp(8);
        footerRow.addView(buildSheetActionPill(a, p, "一键测速排序", false, onBenchmark), blp);
        footerRow.addView(
                buildSheetActionPill(a, p, "添加弹幕源", true, onAdd),
                new LinearLayout.LayoutParams(0, a.dp(44), 1.2f));
        a.gap(box, 4);
        box.addView(footerRow, new LinearLayout.LayoutParams(-1, -2));

        hRef[0] =
                MobileBottomSheet.showHandle(
                        a, "弹幕源管理与测速", "支持自定义 LogVar 兼容弹幕源并自动择优排序", null, null, box, true);
    }

    private static void showArtisticWatermarkConfigSheet(
            final MobileRootShell shell, final ScrollView sv) {
        final MainActivity a = shell.a;
        LinearLayout content =
                PlaybackControls.buildArtisticWatermarkConfigContent(a, false, "MARCO 影院", null);
        MobileBottomSheet.SheetHandle handle =
                MobileBottomSheet.showHandle(
                        a, "播放页透明艺术字", "自定义常显 / 渐隐 / 不显、角落位置与线性大小", null, null, content, true);
        if (handle != null && handle.dialog != null) {
            handle.dialog.setOnDismissListener(d -> reloadPreservingScroll(shell, sv));
        }
    }

    private static void showCornerHudConfigSheet(final MobileRootShell shell, final ScrollView sv) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final int[] mask = {
            a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD, 7)
                    & MobilePlayerOverlay.REAL_CORNER_HUD_MASK
        };
        final int[] flags = {
            Prefs.HUD_CLOCK, Prefs.HUD_PROGRESS, Prefs.HUD_BATTERY, Prefs.HUD_NET_SPEED
        };
        final int[] icons = {
            MobileIcons.IC_TIMER, MobileIcons.IC_PLAY, MobileIcons.IC_BATTERY, MobileIcons.IC_SPEED
        };
        final int[] tints = {TINT_BLUE, TINT_VIOLET, TINT_GREEN, TINT_TEAL};
        final String[] names = {
            "电视同款时间 (HH:mm)", "播放时间进度 (00:00 / 00:00)", "实时电池电量 (%)", "实时网速 (KB/s · MB/s)"
        };

        final UiWidgets.IosSwitchView[] masterSwRef = new UiWidgets.IosSwitchView[1];
        final UiWidgets.IosSwitchView[] subSwRefs = new UiWidgets.IosSwitchView[flags.length];
        final View[] previewRowRef = new View[1];
        final TextView[] previewProgressRef = new TextView[1];
        final View[] previewSep0Ref = new View[1];
        final TextView[] previewSpeedRef = new TextView[1];
        final View[] previewSep1Ref = new View[1];
        final View[] previewBatSlotRef = new View[1];
        final MobileIcons.IconView[] previewBatIcRef = new MobileIcons.IconView[1];
        final TextView[] previewBatTvRef = new TextView[1];
        final View[] previewSep2Ref = new View[1];
        final TextView[] previewClockRef = new TextView[1];
        final TextView[] previewEmptyRef = new TextView[1];

        final Runnable updatePreviewPillText =
                () -> {
                    if (previewRowRef[0] == null) return;
                    boolean showProg = (mask[0] & Prefs.HUD_PROGRESS) != 0;
                    boolean showNet = (mask[0] & Prefs.HUD_NET_SPEED) != 0;
                    boolean showBat = (mask[0] & Prefs.HUD_BATTERY) != 0;
                    boolean showClk = (mask[0] & Prefs.HUD_CLOCK) != 0;
                    boolean any = showProg || showNet || showBat || showClk;
                    previewEmptyRef[0].setVisibility(any ? View.GONE : View.VISIBLE);
                    previewProgressRef[0].setVisibility(showProg ? View.VISIBLE : View.GONE);
                    previewSep0Ref[0].setVisibility(
                            showProg && (showNet || showBat || showClk) ? View.VISIBLE : View.GONE);
                    previewSpeedRef[0].setVisibility(showNet ? View.VISIBLE : View.GONE);
                    previewSep1Ref[0].setVisibility(
                            showNet && (showBat || showClk) ? View.VISIBLE : View.GONE);
                    if (previewBatSlotRef[0] != null) {
                        previewBatSlotRef[0].setVisibility(showBat ? View.VISIBLE : View.GONE);
                    }
                    previewBatIcRef[0].setVisibility(showBat ? View.VISIBLE : View.GONE);
                    previewBatTvRef[0].setVisibility(showBat ? View.VISIBLE : View.GONE);
                    previewSep2Ref[0].setVisibility(showBat && showClk ? View.VISIBLE : View.GONE);
                    previewClockRef[0].setVisibility(showClk ? View.VISIBLE : View.GONE);
                };

        final Runnable persistMaskAndSync =
                () -> {
                    int m = mask[0] & MobilePlayerOverlay.REAL_CORNER_HUD_MASK;
                    boolean followHide =
                            a.mobilePrefs()
                                    .getBoolean(Prefs.PLAYER_CORNER_HUD_FOLLOW_CONTROLS, false);
                    android.content.SharedPreferences.Editor ed =
                            a.mobilePrefs().edit().putInt(Prefs.PLAYER_CORNER_HUD, m);
                    if (m != 0) {
                        ed.putInt(Prefs.PLAYER_CORNER_HUD_SAVED_MASK, m);
                    }
                    ed.apply();
                    boolean clockOn = !followHide && (m & Prefs.HUD_CLOCK) != 0;
                    a.prefs.edit().putBoolean(Prefs.PLAYER_ALWAYS_SHOW_CLOCK, clockOn).apply();
                    boolean animate = !MobileMotion.isReduced(a);
                    if (masterSwRef[0] != null && masterSwRef[0].isChecked() != (m != 0)) {
                        masterSwRef[0].setChecked(m != 0, animate);
                    }
                    for (int idx = 0; idx < flags.length; idx++) {
                        boolean bitOn = (m & flags[idx]) != 0;
                        if (subSwRefs[idx] != null && subSwRefs[idx].isChecked() != bitOn) {
                            subSwRefs[idx].setChecked(bitOn, animate);
                        }
                    }
                    updatePreviewPillText.run();
                    if (a.mobilePlayerOverlay != null) {
                        a.mobilePlayerOverlay.syncControlsVisibility();
                    }
                    if (a.playerChrome != null) {
                        a.playerChrome.syncClockViews();
                    }
                };

        List<View> rows = new ArrayList<>();
        View masterRow =
                MobileSectionGroup.toggleRow(
                        a,
                        MobileIcons.IC_INFO,
                        TINT_AMBER,
                        "显示小悬浮窗状态信息（一键总开关）",
                        mask[0] != 0,
                        checked -> {
                            int prev = mask[0] & MobilePlayerOverlay.REAL_CORNER_HUD_MASK;
                            if (!checked && prev != 0) {
                                a.mobilePrefs()
                                        .edit()
                                        .putInt(Prefs.PLAYER_CORNER_HUD_SAVED_MASK, prev)
                                        .apply();
                            }
                            int saved =
                                    a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_SAVED_MASK, 7);
                            mask[0] =
                                    MobilePlayerOverlay.toggleCornerHudMasterMask(
                                            prev, saved, checked);
                            persistMaskAndSync.run();
                        });
        masterSwRef[0] = MobileSectionGroup.findSwitch(masterRow);
        rows.add(masterRow);

        boolean keepAfterHudHide =
                MobilePlayerOverlay.isKeepVisibleAfterHudHide(
                        a.mobilePrefs().getBoolean(Prefs.PLAYER_CORNER_HUD_FOLLOW_CONTROLS, false));
        rows.add(
                MobileSectionGroup.toggleRow(
                        a,
                        MobileIcons.IC_SLIDERS,
                        TINT_BLUE,
                        "HUD 隐藏后保持显示",
                        keepAfterHudHide,
                        checked -> {
                            a.mobilePrefs()
                                    .edit()
                                    .putBoolean(Prefs.PLAYER_CORNER_HUD_FOLLOW_CONTROLS, !checked)
                                    .apply();
                            persistMaskAndSync.run();
                        }));

        for (int i = 0; i < flags.length; i++) {
            final int bit = flags[i];
            boolean on = (mask[0] & bit) != 0;
            View subRow =
                    MobileSectionGroup.toggleRow(
                            a,
                            icons[i],
                            tints[i],
                            names[i],
                            on,
                            checked -> {
                                if (checked) mask[0] |= bit;
                                else mask[0] &= ~bit;
                                persistMaskAndSync.run();
                            });
            subSwRefs[i] = MobileSectionGroup.findSwitch(subRow);
            rows.add(subRow);
        }

        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        LinearLayout content = a.vertical();
        TextView desc =
                a.text(
                        "悬浮信息随播放栏 (HUD) 一起显示，各项采用独立固定空间位置，网速或参数波动不影响其他项；关闭「HUD 隐藏后保持显示」即可随播放控件显示或隐藏。",
                        12.5f,
                        p.textSecondary);
        desc.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
        content.addView(desc);
        content.addView(MobileSectionGroup.create(a, null, null, rows));
        a.gap(content, 14);

        final int[] curAnchor = {
            MobilePlayerOverlay.clampAnchor(
                    a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, 0))
        };
        final int[] curX = {
            MobilePlayerOverlay.clampOffsetXDp(
                    a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0))
        };
        final int[] curY = {
            MobilePlayerOverlay.clampOffsetYDp(
                    a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0))
        };

        TextView posHeader = a.text("显示位置与手动微调", 13f, p.textPrimary);
        posHeader.setTypeface(null, Typeface.BOLD);
        posHeader.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
        content.addView(posHeader);

        // Live scaled 16:9 mini preview stage with frameless TV-style typography (zero floating
        // box)
        final FrameLayout previewStage = new FrameLayout(a);
        previewStage.setBackground(a.bg(0xFF0C1018, 12));
        final LinearLayout previewPill = a.row();
        previewPill.setGravity(Gravity.CENTER_VERTICAL);
        previewPill.setBackground(null);
        previewPill.setPadding(0, 0, 0, 0);

        TextView pvProg = a.text("", 10.5f, MobilePlayerOverlay.HUD_PROGRESS_COLOR_IDLE);
        pvProg.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        pvProg.setTypeface(Typeface.create(PlayerChrome.HUD_PROGRESS_FONT_FAMILY, Typeface.NORMAL));
        pvProg.setFontFeatureSettings("tnum");
        pvProg.setShadowLayer(a.dp(1.8f), 0, a.dp(0.8f), 0x92000000);
        pvProg.setText(PlayerChrome.formatMobileHudProgress("12:34", "45:00"));
        previewPill.addView(pvProg, new LinearLayout.LayoutParams(-2, -2));

        View pvSep0 = PlayerChrome.createHudHairlineDivider(a, 10f);
        previewPill.addView(pvSep0);

        TextView pvNet = a.text("12.4 MB/s", 10.5f, MobilePlayerOverlay.HUD_META_COLOR_IDLE);
        pvNet.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        pvNet.setTypeface(Typeface.create(PlayerChrome.HUD_PROGRESS_FONT_FAMILY, Typeface.NORMAL));
        pvNet.setFontFeatureSettings("tnum");
        pvNet.setShadowLayer(a.dp(1.8f), 0, a.dp(0.8f), 0x92000000);
        previewPill.addView(pvNet, new LinearLayout.LayoutParams(-2, -2));

        View pvSep1 = PlayerChrome.createHudHairlineDivider(a, 10f);
        previewPill.addView(pvSep1);

        LinearLayout pvBatSlot = a.row();
        pvBatSlot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        MobileIcons.IconView pvBatIc =
                MobileIcons.create(
                        a, MobileIcons.IC_BATTERY, 13f, MobilePlayerOverlay.HUD_META_COLOR_IDLE);
        pvBatIc.setStrokeWidthUnits(1.5f);
        pvBatIc.setLevel(86, false);
        LinearLayout.LayoutParams pvBatLp = new LinearLayout.LayoutParams(a.dp(13f), a.dp(13f));
        pvBatLp.rightMargin = a.dp(3);
        pvBatSlot.addView(pvBatIc, pvBatLp);

        TextView pvBatTv = a.text("86%", 10.5f, MobilePlayerOverlay.HUD_META_COLOR_IDLE);
        pvBatTv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        pvBatTv.setTypeface(
                Typeface.create(PlayerChrome.HUD_PROGRESS_FONT_FAMILY, Typeface.NORMAL));
        pvBatTv.setFontFeatureSettings("tnum");
        pvBatTv.setShadowLayer(a.dp(1.8f), 0, a.dp(0.8f), 0x92000000);
        pvBatSlot.addView(pvBatTv, new LinearLayout.LayoutParams(-2, -2));
        previewPill.addView(pvBatSlot, new LinearLayout.LayoutParams(-2, -2));

        View pvSep2 = PlayerChrome.createHudHairlineDivider(a, 10f);
        previewPill.addView(pvSep2);

        TextView pvClock = a.text("", 15f, MobilePlayerOverlay.HUD_CLOCK_COLOR_IDLE);
        pvClock.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        pvClock.setTypeface(Typeface.create(PlayerChrome.HUD_CLOCK_FONT_FAMILY, Typeface.BOLD));
        pvClock.setFontFeatureSettings("tnum");
        if (Build.VERSION.SDK_INT >= 21) pvClock.setLetterSpacing(0.04f);
        pvClock.setShadowLayer(a.dp(2.2f), 0, a.dp(0.9f), 0x9A000000);
        pvClock.setText(PlayerChrome.styledWallTime("20:30"));
        previewPill.addView(pvClock, new LinearLayout.LayoutParams(-2, -2));
        MobilePlayerOverlay.applyFixedTelemetrySlotWidths(
                a, pvProg, pvNet, null, pvBatSlot, pvBatIc, pvBatTv, pvClock, false);

        TextView pvEmpty = a.text("状态信息已关闭", 11f, 0x88FFFFFF);
        pvEmpty.setVisibility(View.GONE);
        previewPill.addView(pvEmpty);

        previewRowRef[0] = previewPill;
        previewProgressRef[0] = pvProg;
        previewSep0Ref[0] = pvSep0;
        previewSpeedRef[0] = pvNet;
        previewSep1Ref[0] = pvSep1;
        previewBatSlotRef[0] = pvBatSlot;
        previewBatIcRef[0] = pvBatIc;
        previewBatTvRef[0] = pvBatTv;
        previewSep2Ref[0] = pvSep2;
        previewClockRef[0] = pvClock;
        previewEmptyRef[0] = pvEmpty;
        updatePreviewPillText.run();
        FrameLayout.LayoutParams pvPillLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        previewStage.addView(previewPill, pvPillLp);
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(-1, a.dp(116));
        stageLp.bottomMargin = a.dp(10);
        content.addView(previewStage, stageLp);

        final TextView posSummary =
                a.text(
                        MobilePlayerOverlay.describeCornerPosition(curAnchor[0], curX[0], curY[0]),
                        12.5f,
                        p.textSecondary);
        posSummary.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
        content.addView(posSummary);

        final int[] anchors = {
            MobilePlayerOverlay.ANCHOR_TOP_RIGHT,
            MobilePlayerOverlay.ANCHOR_TOP_LEFT,
            MobilePlayerOverlay.ANCHOR_TOP_CENTER,
            MobilePlayerOverlay.ANCHOR_BOTTOM_RIGHT,
            MobilePlayerOverlay.ANCHOR_BOTTOM_LEFT
        };
        final TextView[] chipViews = new TextView[anchors.length];
        LinearLayout chipRow = a.row();
        chipRow.setGravity(Gravity.CENTER_VERTICAL);

        final Runnable updatePreviewAndChips =
                () -> {
                    posSummary.setText(
                            "当前："
                                    + MobilePlayerOverlay.describeCornerPosition(
                                            curAnchor[0], curX[0], curY[0]));
                    for (int i = 0; i < anchors.length; i++) {
                        boolean sel = anchors[i] == curAnchor[0];
                        chipViews[i].setTextColor(sel ? p.accentOnFill : p.textPrimary);
                        chipViews[i].setBackground(
                                sel ? a.bg(p.accent, 999) : MobileTheme.subtleBg(a, 999));
                    }
                    previewStage.post(
                            () -> {
                                int sw = previewStage.getWidth();
                                int sh = previewStage.getHeight();
                                if (sw <= 0 || sh <= 0) return;
                                int pw = Math.max(a.dp(60), previewPill.getWidth());
                                int ph = Math.max(a.dp(18), previewPill.getHeight());
                                int sxPx = Math.round(a.dp(curX[0]) * 0.36f);
                                int syPx = Math.round(a.dp(curY[0]) * 0.36f);
                                MobilePlayerOverlay.CornerPlacement cp =
                                        MobilePlayerOverlay.computeCornerPlacement(
                                                sw,
                                                sh,
                                                pw,
                                                ph,
                                                0,
                                                0,
                                                0,
                                                0,
                                                curAnchor[0],
                                                sxPx,
                                                syPx,
                                                a.dp(8),
                                                a.dp(8));
                                FrameLayout.LayoutParams flp =
                                        (FrameLayout.LayoutParams) previewPill.getLayoutParams();
                                flp.gravity = Gravity.TOP | Gravity.LEFT;
                                flp.setMargins(cp.leftPx, cp.topPx, 0, 0);
                                previewPill.setLayoutParams(flp);
                            });
                };

        final Runnable savePos =
                () -> {
                    a.mobilePrefs()
                            .edit()
                            .putInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, curAnchor[0])
                            .putInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, curX[0])
                            .putInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, curY[0])
                            .apply();
                    updatePreviewAndChips.run();
                    if (a.mobilePlayerOverlay != null) {
                        a.mobilePlayerOverlay.applyPositionPrefsNow();
                    }
                };

        for (int i = 0; i < anchors.length; i++) {
            final int anchorVal = anchors[i];
            TextView chip =
                    a.text(MobilePlayerOverlay.anchorLabel(anchorVal), 11.5f, p.textPrimary);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(a.dp(4), a.dp(7), a.dp(4), a.dp(7));
            MobileMotion.bindPress(chip, 0.94f);
            chip.setOnClickListener(
                    v -> {
                        curAnchor[0] = anchorVal;
                        savePos.run();
                    });
            chipViews[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) clp.leftMargin = a.dp(5);
            chipRow.addView(chip, clp);
        }
        LinearLayout.LayoutParams chipRowLp = new LinearLayout.LayoutParams(-1, -2);
        chipRowLp.bottomMargin = a.dp(10);
        content.addView(chipRow, chipRowLp);

        final TextView xLbl =
                a.text(
                        "左右偏移 (X)：" + (curX[0] >= 0 ? "+" : "") + curX[0] + " dp",
                        12f,
                        p.textSecondary);
        content.addView(xLbl);
        final SeekBar xBar = new SeekBar(a);
        xBar.setMax(MobilePlayerOverlay.MAX_OFFSET_X_DP - MobilePlayerOverlay.MIN_OFFSET_X_DP);
        xBar.setProgress(curX[0] - MobilePlayerOverlay.MIN_OFFSET_X_DP);
        UiCompat.tintSeekBar(xBar, p.accent, Color.WHITE);
        xBar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar sb, int prog, boolean fromUser) {
                        if (!fromUser) return;
                        curX[0] =
                                MobilePlayerOverlay.clampOffsetXDp(
                                        prog + MobilePlayerOverlay.MIN_OFFSET_X_DP);
                        xLbl.setText("左右偏移 (X)：" + (curX[0] >= 0 ? "+" : "") + curX[0] + " dp");
                        savePos.run();
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar sb) {}

                    @Override
                    public void onStopTrackingTouch(SeekBar sb) {}
                });
        content.addView(xBar, new LinearLayout.LayoutParams(-1, a.dp(30)));

        final TextView yLbl =
                a.text(
                        "上下偏移 (Y)：" + (curY[0] >= 0 ? "+" : "") + curY[0] + " dp",
                        12f,
                        p.textSecondary);
        content.addView(yLbl);
        final SeekBar yBar = new SeekBar(a);
        yBar.setMax(MobilePlayerOverlay.MAX_OFFSET_Y_DP - MobilePlayerOverlay.MIN_OFFSET_Y_DP);
        yBar.setProgress(curY[0] - MobilePlayerOverlay.MIN_OFFSET_Y_DP);
        UiCompat.tintSeekBar(yBar, p.accent, Color.WHITE);
        yBar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar sb, int prog, boolean fromUser) {
                        if (!fromUser) return;
                        curY[0] =
                                MobilePlayerOverlay.clampOffsetYDp(
                                        prog + MobilePlayerOverlay.MIN_OFFSET_Y_DP);
                        yLbl.setText("上下偏移 (Y)：" + (curY[0] >= 0 ? "+" : "") + curY[0] + " dp");
                        savePos.run();
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar sb) {}

                    @Override
                    public void onStopTrackingTouch(SeekBar sb) {}
                });
        content.addView(yBar, new LinearLayout.LayoutParams(-1, a.dp(30)));

        a.gap(content, 8);
        LinearLayout footer = a.row();
        TextView resetPosBtn =
                buildSheetActionPill(
                        a,
                        p,
                        "位置恢复默认",
                        false,
                        () -> {
                            curAnchor[0] = MobilePlayerOverlay.ANCHOR_TOP_RIGHT;
                            curX[0] = 0;
                            curY[0] = 0;
                            xBar.setProgress(-MobilePlayerOverlay.MIN_OFFSET_X_DP);
                            yBar.setProgress(-MobilePlayerOverlay.MIN_OFFSET_Y_DP);
                            xLbl.setText("左右偏移 (X)：+0 dp");
                            yLbl.setText("上下偏移 (Y)：+0 dp");
                            savePos.run();
                        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        rlp.rightMargin = a.dp(8);
        footer.addView(resetPosBtn, rlp);

        TextView doneBtn =
                buildSheetActionPill(
                        a,
                        p,
                        "完成",
                        true,
                        () -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                        });
        footer.addView(doneBtn, new LinearLayout.LayoutParams(0, a.dp(42), 1.2f));
        content.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        updatePreviewAndChips.run();
        handleRef[0] =
                MobileBottomSheet.showCustom(
                        a, "播放页状态信息与位置", content, () -> reloadPreservingScroll(shell, sv));
    }

    /**
     * Pure-JVM filter for player toolbar button-order tokens: hides {@code ai-sub} while AI Lab is
     * locked without mutating the underlying saved preference.
     */
    static List<String> visiblePlayerButtonOrderTokens(String savedOrder, boolean aiUnlocked) {
        String raw = Prefs.sanitizeButtonOrder(savedOrder);
        List<String> out = new ArrayList<>();
        for (String tk : raw.split(",")) {
            if (!aiUnlocked && "ai-sub".equals(tk)) continue;
            if (!tk.isEmpty()) out.add(tk);
        }
        return out;
    }

    /**
     * Pure-JVM merger preserving the user's hidden {@code ai-sub} relative slot when reordering
     * toolbar buttons in locked state so re-unlocking AI Lab restores their prior button order.
     */
    static String mergePlayerButtonOrderPreservingHidden(
            String previousSavedOrder, List<String> visibleReordered, boolean aiUnlocked) {
        List<String> merged = new ArrayList<>(visibleReordered);
        if (!aiUnlocked && !merged.contains("ai-sub")) {
            String prev = Prefs.sanitizeButtonOrder(previousSavedOrder);
            List<String> prevTokens = Arrays.asList(prev.split(","));
            int oldIdx = prevTokens.indexOf("ai-sub");
            if (oldIdx >= 0) {
                int insertAt = merged.size();
                for (int j = oldIdx + 1; j < prevTokens.size(); j++) {
                    int pos = merged.indexOf(prevTokens.get(j));
                    if (pos >= 0) {
                        insertAt = pos;
                        break;
                    }
                }
                merged.add(Math.max(0, Math.min(merged.size(), insertAt)), "ai-sub");
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < merged.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(merged.get(i));
        }
        return Prefs.sanitizeButtonOrder(sb.toString());
    }

    private static void showPlayerButtonOrderDialog(final MobileRootShell shell) {
        showPlayerButtonOrderDialog(shell, null);
    }

    private static void showPlayerButtonOrderDialog(
            final MobileRootShell shell, final ScrollView sv) {
        final MainActivity a = shell.a;
        final boolean aiUnlocked = false;
        final String customCsv = a.mobilePrefs().getString(Prefs.MOBILE_HUD_BUTTONS, "");
        final String savedRaw =
                a.mobilePrefs()
                        .getString(Prefs.PLAYER_BUTTON_ORDER, Prefs.DEFAULT_PLAYER_BUTTON_ORDER);
        final List<String> visibleLegacy = visiblePlayerButtonOrderTokens(savedRaw, aiUnlocked);
        final String legacyCsv = TextUtils.join(",", visibleLegacy);
        final List<String> tokens =
                MobilePlayerHudButtons.resolveEditableButtons(customCsv, legacyCsv);
        final int[] toggleMask = {
            MobilePlayerHudButtons.clampToggles(
                    a.mobilePrefs()
                            .getInt(Prefs.MOBILE_HUD_TOGGLES, MobilePlayerHudButtons.TOGGLE_ALL))
        };
        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];

        Runnable onSave =
                () -> {
                    a.mobilePrefs()
                            .edit()
                            .putString(
                                    Prefs.MOBILE_HUD_BUTTONS, MobilePlayerHudButtons.encode(tokens))
                            .putInt(
                                    Prefs.MOBILE_HUD_TOGGLES,
                                    MobilePlayerHudButtons.clampToggles(toggleMask[0]))
                            .apply();
                    if (hRef[0] != null) hRef[0].dismiss();
                    a.toast("已更新播放页 HUD 按钮配置");
                    if (sv != null) reloadPreservingScroll(shell, sv);
                };
        Runnable onReset =
                () -> {
                    a.mobilePrefs()
                            .edit()
                            .putString(Prefs.MOBILE_HUD_BUTTONS, "")
                            .putString(Prefs.PLAYER_BUTTON_ORDER, Prefs.DEFAULT_PLAYER_BUTTON_ORDER)
                            .putInt(Prefs.MOBILE_HUD_TOGGLES, MobilePlayerHudButtons.TOGGLE_ALL)
                            .apply();
                    if (hRef[0] != null) hRef[0].dismiss();
                    a.toast("已恢复默认播放页 HUD 按钮");
                    if (sv != null) reloadPreservingScroll(shell, sv);
                };

        LinearLayout rootBox =
                PlaybackControls.buildHudButtonsEditorContent(
                        a, false, tokens, toggleMask, onSave, onReset);

        hRef[0] =
                MobileBottomSheet.showHandle(
                        a, "播放页 HUD 按钮自定义", "添加、移除或调整播放器 HUD 按钮显示顺序", "保存", onSave, rootBox, true);
    }

    private static TextView buildSheetActionPill(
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
        btn.setOnClickListener(
                v -> {
                    if (onClick != null) onClick.run();
                });
        return btn;
    }

    private static View detailRatingsRow(MobileRootShell shell, ScrollView sv) {
        MainActivity a = shell.a;
        return tagged(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_STAR,
                        TINT_AMBER,
                        "详情页评分铭牌",
                        (TmdbService.website(a).ratings ? "网站配置 · " : "") + MobileRatingBadges.settingsSummary(a),
                        () ->
                                MobileRatingBadges.showRatingSettingsSheet(
                                        a, () -> reloadPreservingScroll(shell, sv), false)),
                "ms-detail-ratings");
    }

    private static View mdblistApiRow(MobileRootShell shell, ScrollView sv) {
        MainActivity a = shell.a;
        return tagged(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_SPARKLE,
                        TINT_VIOLET,
                        "MDBList 评分 API",
                        TrackingRatingService.mdblistStatusSummary(a),
                        () ->
                                MobileRatingBadges.showMdblistApiSheet(
                                        a, () -> reloadPreservingScroll(shell, sv))),
                "ms-mdblist-key");
    }

    private static View mediaBadgesRow(MobileRootShell shell, ScrollView sv) {
        MainActivity a = shell.a;
        return tagged(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_SPARKLE,
                        TINT_TEAL,
                        "媒体徽章",
                        MobileMediaBadgePacks.settingsSummary(a),
                        () ->
                                MobileMediaBadgePacks.showMediaBadgeSettingsSheet(
                                        a, () -> reloadPreservingScroll(shell, sv))),
                "ms-media-badges");
    }

    private static View tmdbPersonalApiRow(MobileRootShell shell, ScrollView sv) {
        MainActivity a = shell.a;
        boolean saved = !a.secretsPrefs().getString(Prefs.SECRET_TMDB_API_KEY, "").trim().isEmpty();
        return tagged(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_STAR,
                        TINT_BLUE,
                        "TMDB 个人 API 与反代",
                        TmdbService.statusSummary(a),
                        () -> showTmdbPersonalApi(shell, sv, saved)),
                "ms-tmdb-key");
    }

    static void openTmdbPersonalApiFromDetail(MainActivity a, Runnable onChanged) {
        if (a == null || a.isFinishing()) return;
        boolean saved = !a.secretsPrefs().getString(Prefs.SECRET_TMDB_API_KEY, "").trim().isEmpty();
        showTmdbPersonalApiSheet(a, saved, true, onChanged);
    }

    private static void showTmdbPersonalApi(MobileRootShell shell, ScrollView sv, boolean saved) {
        showTmdbPersonalApiSheet(shell.a, saved, false, () -> reloadPreservingScroll(shell, sv));
    }

    private static void showTmdbPersonalApiSheet(
            final MainActivity a,
            final boolean saved,
            final boolean showEnableToggle,
            final Runnable onChanged) {
        if (TmdbService.website(a).ownsTmdb()) {
            a.toast("TMDB 由网站管理，请在影视元数据中修改");
            return;
        }
        final MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout box = a.vertical();
        box.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4));
        if (showEnableToggle) {
            box.addView(
                    mobileToggleRow(
                            a,
                            "tmdb-api-use",
                            MobileIcons.IC_STAR,
                            TINT_GREEN,
                            "使用 TMDB 影片资料",
                            Prefs.TMDB_ENABLED,
                            true,
                            onChanged));
            a.gap(box, 10);
        }
        final EditText input =
                formField(
                        a,
                        box,
                        "API Key 或 API Read Access Token",
                        saved ? "已保存（留空保留原密钥，输入新密钥替换）" : "粘贴你的个人密钥",
                        "",
                        true);
        input.setTag("tmdb-key-input");
        final EditText apiProxyInput =
                formField(
                        a,
                        box,
                        "TMDB API 反代域名（选填）",
                        "留空直连官方（内置 DoH），如 https://tmdb-proxy.example",
                        TmdbService.getApiProxy(a),
                        false);
        apiProxyInput.setTag("tmdb-api-proxy-input");
        final EditText imgProxyInput =
                formField(
                        a,
                        box,
                        "TMDB 图片反代域名（选填）",
                        "留空直连官方图床，如 https://tmdb-img.example",
                        TmdbService.getImageProxy(a),
                        false);
        imgProxyInput.setTag("tmdb-image-proxy-input");

        final TextView testStatus = a.text("", 12.5f, p.textSecondary);
        testStatus.setTag("tmdb-test-status");
        testStatus.setVisibility(View.GONE);
        testStatus.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(6));
        box.addView(testStatus, new LinearLayout.LayoutParams(-1, -2));

        final TextView testBtn =
                buildSheetActionPill(
                        a,
                        p,
                        "测试连接",
                        false,
                        () -> {
                            String typedKey = input.getText().toString().trim();
                            final String effectiveKey =
                                    typedKey.isEmpty()
                                            ? a.secretsPrefs()
                                                    .getString(Prefs.SECRET_TMDB_API_KEY, "")
                                                    .trim()
                                            : typedKey;
                            final String rawProxy = apiProxyInput.getText().toString().trim();
                            if (effectiveKey.isEmpty()) {
                                input.setError("请先填写 API Key 或 Read Access Token");
                                return;
                            }
                            String proxyErr = TmdbService.validateProxyInput(rawProxy);
                            if (proxyErr != null) {
                                apiProxyInput.setError(proxyErr);
                                return;
                            }
                            testStatus.setVisibility(View.VISIBLE);
                            testStatus.setTextColor(p.textSecondary);
                            testStatus.setText("正在测试连接…");
                            final int ticket = a.generation;
                            a.worker.execute(
                                    () -> {
                                        final String err =
                                                TmdbService.testConnectivity(
                                                        effectiveKey, rawProxy);
                                        final boolean usingProxy =
                                                !TmdbService.normalizeProxyBase(rawProxy).isEmpty();
                                        a.ui.post(
                                                () -> {
                                                    if (a.isFinishing() || ticket != a.generation) {
                                                        return;
                                                    }
                                                    testStatus.setVisibility(View.VISIBLE);
                                                    if (err == null) {
                                                        testStatus.setTextColor(p.success);
                                                        testStatus.setText(
                                                                usingProxy
                                                                        ? "✓ 连接成功（已通过反代域名连通 TMDB）"
                                                                        : "✓ 连接成功（已通过内置 DoH 直连 TMDB）");
                                                    } else {
                                                        testStatus.setTextColor(p.danger);
                                                        testStatus.setText("✕ " + err);
                                                    }
                                                });
                                    });
                        });
        testBtn.setTag("tmdb-test-btn");
        box.addView(testBtn, new LinearLayout.LayoutParams(-1, a.dp(42)));
        a.gap(box, 10);

        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];
        Runnable finish =
                () -> {
                    if (hRef[0] != null) hRef[0].dismiss();
                    if (onChanged != null) onChanged.run();
                };
        Runnable onSave =
                () -> {
                    String value = input.getText().toString().trim();
                    String rawApiProxy = apiProxyInput.getText().toString().trim();
                    String rawImgProxy = imgProxyInput.getText().toString().trim();
                    String apiProxyErr = TmdbService.validateProxyInput(rawApiProxy);
                    if (apiProxyErr != null) {
                        apiProxyInput.setError(apiProxyErr);
                        return;
                    }
                    String imgProxyErr = TmdbService.validateProxyInput(rawImgProxy);
                    if (imgProxyErr != null) {
                        imgProxyInput.setError(imgProxyErr);
                        return;
                    }
                    if (value.isEmpty()
                            && !saved
                            && rawApiProxy.isEmpty()
                            && rawImgProxy.isEmpty()) {
                        input.setError("请先填写 API Key 或 Read Access Token");
                        return;
                    }
                    if (!value.isEmpty()) {
                        a.secretsPrefs().edit().putString(Prefs.SECRET_TMDB_API_KEY, value).apply();
                    }
                    a.mobilePrefs()
                            .edit()
                            .putString(
                                    Prefs.TMDB_API_PROXY,
                                    TmdbService.normalizeProxyBase(rawApiProxy))
                            .putString(
                                    Prefs.TMDB_IMAGE_PROXY,
                                    TmdbService.normalizeProxyBase(rawImgProxy))
                            .apply();
                    TmdbService.clearCache(a);
                    a.toast("TMDB API 与反代设置已保存");
                    finish.run();
                };
        TextView hint =
                a.text(
                        "获取密钥：登录 TMDB 官网，打开「账户设置 → API」，复制 API Key 或 Read Access Token。若直连受阻，可填写个人自建的 API 与图片反代域名（与 TV 版规则一致，自动补全 /3 与 /t/p）。",
                        12.5f,
                        p.textSecondary);
        hint.setLineSpacing(a.dp(3), 1f);
        box.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        if (saved) {
            a.gap(box, 10);
            box.addView(
                    buildSheetActionPill(
                            a,
                            p,
                            "移除已保存的密钥",
                            false,
                            () ->
                                    MobileBottomSheet.showConfirm(
                                            a,
                                            "移除 TMDB 个人密钥？",
                                            "之后可以重新填写。",
                                            "移除",
                                            true,
                                            () -> {
                                                a.secretsPrefs()
                                                        .edit()
                                                        .remove(Prefs.SECRET_TMDB_API_KEY)
                                                        .apply();
                                                TmdbService.clearCache(a);
                                                finish.run();
                                            })),
                    new LinearLayout.LayoutParams(-1, a.dp(44)));
        }
        hRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "TMDB 个人 API 与反代",
                        "密钥保存在本机应用私有偏好中，不加密，不随系统备份或云同步上传；反代留空将自动使用内置 DoH 直连。",
                        "保存",
                        onSave,
                        box,
                        true);
    }

    // =========================================================================
    // PROGRESSIVE DISCLOSURE COLLAPSIBLE GROUP & INSET GROUPED ROW BUILDERS
    // =========================================================================
    private static void addCollapsibleAdvancedSection(
            final MainActivity a,
            LinearLayout parent,
            final int subPageId,
            boolean initialExpanded,
            final boolean hasNonDefault,
            String footerText,
            List<View> rows) {
        addCollapsibleAdvancedSection(
                a,
                parent,
                subPageId,
                MobileIcons.IC_SLIDERS,
                TINT_SLATE,
                "高级与调试选项",
                initialExpanded,
                hasNonDefault,
                footerText,
                rows);
    }

    private static void addCollapsibleAdvancedSection(
            final MainActivity a,
            LinearLayout parent,
            final int expandKeyId,
            int headerIcon,
            int headerTint,
            String headerTitle,
            boolean initialExpanded,
            final boolean hasNonDefault,
            String footerText,
            List<View> rows) {
        if (rows == null || rows.isEmpty()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final boolean[] expanded = {initialExpanded};
        if (initialExpanded) {
            EXPANDED_ADVANCED.add(expandKeyId);
        }

        LinearLayout outer = a.vertical();
        LinearLayout card = a.vertical();
        card.setBackground(MobileTheme.cardBg(a, 16));
        if (Build.VERSION.SDK_INT >= 21) {
            card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            UiCompat.setClipToOutline(card, true);
        }

        // Collapsible header row with rotating chevron (0° <-> 180°)
        LinearLayout headerRow = a.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setMinimumHeight(a.dp(50));
        headerRow.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));

        FrameLayout badge = MobileIcons.badge(a, headerIcon, headerTint, 28, 16);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(a.dp(28), a.dp(28));
        blp.rightMargin = a.dp(10);
        headerRow.addView(badge, blp);

        TextView titleView =
                a.text(headerTitle == null ? "高级与调试选项" : headerTitle, 15f, p.textPrimary);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        headerRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        final String collapsedStatus =
                hasNonDefault ? ("已自定义 · " + rows.size() + " 项") : (rows.size() + " 项");
        final TextView statusView =
                a.text(initialExpanded ? "收起" : collapsedStatus, 13f, p.textSecondary);
        statusView.setSingleLine(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.leftMargin = a.dp(8);
        slp.rightMargin = a.dp(6);
        headerRow.addView(statusView, slp);

        final MobileIcons.IconView chevron =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_DOWN, 14f, p.textTertiary);
        chevron.setRotation(initialExpanded ? 180f : 0f);
        headerRow.addView(chevron, new LinearLayout.LayoutParams(a.dp(14), a.dp(14)));

        MobileSectionGroup.bindPressHighlight(headerRow, p.bgPressed);
        card.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

        // Collapsible rows body
        final LinearLayout contentWrap = a.vertical();
        contentWrap.setVisibility(initialExpanded ? View.VISIBLE : View.GONE);
        int hairlinePx = MobileTheme.hairlinePx(a);
        int insetPx = a.dp(52);
        for (View row : rows) {
            if (row == null) continue;
            View divider = new View(a);
            divider.setBackgroundColor(p.hairline);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, hairlinePx);
            dlp.leftMargin = insetPx;
            contentWrap.addView(divider, dlp);
            if (row.getParent() instanceof ViewGroup) {
                ((ViewGroup) row.getParent()).removeView(row);
            }
            contentWrap.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        card.addView(contentWrap, new LinearLayout.LayoutParams(-1, -2));
        outer.addView(card, new LinearLayout.LayoutParams(-1, -2));

        final TextView footerView;
        if (footerText != null && !footerText.trim().isEmpty()) {
            footerView = a.text(footerText.trim(), 12f, p.textSecondary);
            footerView.setLineSpacing(a.dp(2.5f), 1f);
            footerView.setPadding(a.dp(16), a.dp(8), a.dp(16), 0);
            footerView.setVisibility(initialExpanded ? View.VISIBLE : View.GONE);
            outer.addView(footerView, new LinearLayout.LayoutParams(-1, -2));
        } else {
            footerView = null;
        }

        headerRow.setOnClickListener(
                v -> {
                    boolean next = !expanded[0];
                    expanded[0] = next;
                    if (next) EXPANDED_ADVANCED.add(expandKeyId);
                    else EXPANDED_ADVANCED.remove(expandKeyId);

                    chevron.animate().cancel();
                    if (MobileMotion.isReduced(a)) {
                        chevron.setRotation(next ? 180f : 0f);
                    } else {
                        chevron.animate()
                                .rotation(next ? 180f : 0f)
                                .setDuration(MotionTokens.DURATION_FAST_MS)
                                .setInterpolator(MotionTokens.createStandardInterpolator())
                                .start();
                    }
                    MobileMotion.crossfadeText(statusView, next ? "收起" : collapsedStatus);
                    MobileMotion.animateExpandCollapse(contentWrap, next);
                    if (footerView != null) {
                        MobileMotion.animateExpandCollapse(footerView, next);
                    }
                });

        parent.addView(outer, sectionLayoutParams(a));
    }

    private static void addSection(
            MainActivity a,
            LinearLayout parent,
            String headerTitle,
            String footerText,
            List<View> rows) {
        LinearLayout section = MobileSectionGroup.create(a, headerTitle, footerText, rows);
        parent.addView(section, sectionLayoutParams(a));
    }

    private static LinearLayout.LayoutParams sectionLayoutParams(MainActivity a) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(20);
        return lp;
    }

    private static View tagged(View v, String key) {
        if (v != null && key != null) {
            v.setTag(key);
        }
        return v;
    }

    private static View mobileToggleRow(
            MainActivity a,
            String tagKey,
            int icon,
            int tint,
            String title,
            String prefKey,
            boolean defVal,
            Runnable after) {
        return toggleRowInternal(
                a, a.mobilePrefs(), tagKey, icon, tint, title, prefKey, defVal, after);
    }

    private static View coreToggleRow(
            MainActivity a,
            String tagKey,
            int icon,
            int tint,
            String title,
            String prefKey,
            boolean defVal,
            Runnable after) {
        return toggleRowInternal(a, a.prefs, tagKey, icon, tint, title, prefKey, defVal, after);
    }

    private static View toggleRowInternal(
            MainActivity a,
            final SharedPreferences sp,
            String tagKey,
            int icon,
            int tint,
            String title,
            final String prefKey,
            boolean defVal,
            final Runnable after) {
        boolean init = sp.getBoolean(prefKey, defVal);
        View row =
                MobileSectionGroup.toggleRow(
                        a,
                        icon,
                        tint,
                        title,
                        init,
                        checked -> {
                            sp.edit().putBoolean(prefKey, checked).apply();
                            if (after != null) after.run();
                        });
        row.setTag(tagKey);
        return row;
    }

    private static View mobileIntRow(
            MobileRootShell shell,
            ScrollView sv,
            String tagKey,
            int icon,
            int tint,
            String title,
            String prefKey,
            String[] fullLabels,
            String[] shortLabels,
            int[] values,
            int fallback,
            boolean reRenderShell) {
        return intRowInternal(
                shell,
                sv,
                shell.a.mobilePrefs(),
                tagKey,
                icon,
                tint,
                title,
                prefKey,
                fullLabels,
                shortLabels,
                values,
                fallback,
                reRenderShell);
    }

    private static View coreIntRow(
            MobileRootShell shell,
            ScrollView sv,
            String tagKey,
            int icon,
            int tint,
            String title,
            String prefKey,
            String[] fullLabels,
            String[] shortLabels,
            int[] values,
            int fallback,
            boolean reRenderShell) {
        return intRowInternal(
                shell,
                sv,
                shell.a.prefs,
                tagKey,
                icon,
                tint,
                title,
                prefKey,
                fullLabels,
                shortLabels,
                values,
                fallback,
                reRenderShell);
    }

    private static View intRowInternal(
            final MobileRootShell shell,
            final ScrollView sv,
            final SharedPreferences sp,
            String tagKey,
            int icon,
            int tint,
            final String title,
            final String prefKey,
            final String[] fullLabels,
            final String[] shortLabels,
            final int[] values,
            int fallback,
            final boolean reRenderShell) {
        final MainActivity a = shell.a;
        int cur = sp.getInt(prefKey, fallback);
        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == cur) sel = i;
        }
        final int selectedIdx = sel;
        String displayVal =
                shortLabels != null && selectedIdx < shortLabels.length
                        ? shortLabels[selectedIdx]
                        : fullLabels[selectedIdx];
        View row =
                MobileSectionGroup.navRow(
                        a,
                        icon,
                        tint,
                        title,
                        displayVal,
                        () ->
                                MobileBottomSheet.showPicker(
                                        a,
                                        title,
                                        "选择后立即生效",
                                        fullLabels,
                                        selectedIdx,
                                        idx -> {
                                            int chosenVal = values[idx];
                                            sp.edit().putInt(prefKey, chosenVal).apply();
                                            if (a.prefs != null) {
                                                if (Prefs.DANMAKU_AREA.equals(prefKey)) {
                                                    float[] areas = {0.25f, 0.50f, 0.75f, 1.00f};
                                                    a.prefs
                                                            .edit()
                                                            .putFloat(
                                                                    DanmuSettingsPanel
                                                                            .KEY_DISPLAY_AREA,
                                                                    areas[
                                                                            Math.max(
                                                                                    0,
                                                                                    Math.min(
                                                                                            3,
                                                                                            chosenVal))])
                                                            .apply();
                                                } else if (Prefs.DANMAKU_OPACITY.equals(prefKey)) {
                                                    a.prefs
                                                            .edit()
                                                            .putFloat(
                                                                    DanmuSettingsPanel.KEY_OPACITY,
                                                                    Math.max(
                                                                                    0,
                                                                                    Math.min(
                                                                                            100,
                                                                                            chosenVal))
                                                                            / 100f)
                                                            .apply();
                                                } else if (Prefs.DANMAKU_SPEED.equals(prefKey)) {
                                                    float mult =
                                                            chosenVal == 0
                                                                    ? 0.75f
                                                                    : (chosenVal == 2
                                                                            ? 1.25f
                                                                            : 1.00f);
                                                    a.prefs
                                                            .edit()
                                                            .putFloat(
                                                                    DanmuSettingsPanel
                                                                            .KEY_SPEED_MULTIPLIER,
                                                                    mult)
                                                            .apply();
                                                }
                                            }
                                            if (reRenderShell) {
                                                applyThemePreservingScroll(a, sv);
                                            } else {
                                                if (activeSubSheetRefresher != null) {
                                                    activeSubSheetRefresher.run();
                                                }
                                                reloadPreservingScroll(shell, sv);
                                            }
                                        }));
        row.setTag(tagKey);
        return row;
    }

    private static LinearLayout buildInlineControlHeader(
            MainActivity a,
            MobileTheme.Palette p,
            int icon,
            int tint,
            String title,
            String valueText) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout badge = MobileIcons.badge(a, icon, tint, 28, 16);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(a.dp(28), a.dp(28));
        blp.rightMargin = a.dp(10);
        row.addView(badge, blp);

        TextView label = a.text(title, 15f, p.textPrimary);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

        if (valueText != null && !valueText.isEmpty()) {
            TextView val = a.text(valueText, 13.5f, p.textSecondary);
            val.setSingleLine(true);
            row.addView(val, new LinearLayout.LayoutParams(-2, -2));
        }
        return row;
    }

    private static LinearLayout buildDropdownButton(
            MainActivity a, String labelText, TextView[] outLabel, Runnable onClick) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout btn = a.row();
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        btn.setBackground(MobileTheme.subtleBg(a, 12));

        TextView tv = a.text(labelText, 13.5f, p.textPrimary);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        if (outLabel != null && outLabel.length > 0) {
            outLabel[0] = tv;
        }
        btn.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

        MobileIcons.IconView down =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_DOWN, 14f, p.textSecondary);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
        dlp.leftMargin = a.dp(8);
        btn.addView(down, dlp);

        MobileMotion.bindPress(btn, 0.97f);
        btn.setOnClickListener(
                v -> {
                    if (onClick != null) onClick.run();
                });
        return btn;
    }

    private static EditText formField(
            MainActivity a,
            LinearLayout parent,
            String label,
            String hint,
            String initial,
            boolean password) {
        MobileTheme.Palette p = MobileTheme.of(a);
        TextView lbl = a.text(label, 12f, p.textSecondary);
        lbl.setLineSpacing(a.dp(2f), 1f);
        parent.addView(lbl);
        a.gap(parent, 5);
        EditText et = new EditText(a);
        et.setHint(hint);
        et.setHintTextColor(p.textTertiary);
        et.setTextColor(p.textPrimary);
        et.setTextSize(13.5f);
        et.setSingleLine(true);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        et.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        et.setBackground(MobileTheme.subtleBg(a, 12));
        if (initial != null && !initial.isEmpty()) {
            et.setText(initial);
            et.setSelection(initial.length());
        }
        parent.addView(et, new LinearLayout.LayoutParams(-1, -2));
        a.gap(parent, 10);
        return et;
    }

    private static int computeOffsetInAncestor(View target, View ancestor) {
        int y = 0;
        View cur = target;
        while (cur != null && cur != ancestor) {
            y += cur.getTop();
            ViewParent parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return y;
    }

    private static void revealSheetSetting(MainActivity a, LinearLayout container, String key) {
        if (key == null || key.isEmpty()) return;
        container.post(() -> {
            if (!UiCompat.isAttached(container)) return;
            View row = container.findViewWithTag(key);
            if (row == null) return;
            row.requestRectangleOnScreen(new android.graphics.Rect(0, 0, row.getWidth(), row.getHeight()), true);
            flashSettingRow(a, row);
        });
    }

    /** Keep the original control background intact when highlighting a search result. */
    private static void flashSettingRow(final MainActivity a, final View row) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        android.graphics.drawable.ColorDrawable tint = new android.graphics.drawable.ColorDrawable(p.accent);
        tint.setBounds(0, 0, row.getWidth(), row.getHeight());
        tint.setAlpha(p.isDark ? 0x38 : 0x26);
        row.getOverlay().add(tint);
        if (MobileMotion.isReduced(a)) {
            row.postDelayed(() -> row.getOverlay().remove(tint), 900);
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(1f, 0.2f, 1f, 0f);
        anim.setDuration(1300);
        anim.setInterpolator(MotionTokens.createStandardInterpolator());
        anim.addUpdateListener(
                va -> {
                    float f = (Float) va.getAnimatedValue();
                    int maxAlpha = p.isDark ? 0x48 : 0x30;
                    int alpha = Math.round(maxAlpha * f);
                    tint.setAlpha(alpha);
                });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                row.getOverlay().remove(tint);
            }
        });
        anim.start();
    }

    private static int iconForSubPage(int subPage) {
        switch (subPage) {
            case MobileSettingsIndex.SUB_ACCOUNT:
                return MobileIcons.IC_LINK;
            case MobileSettingsIndex.SUB_SOURCES:
                return MobileIcons.IC_SWITCH_SOURCE;
            case MobileSettingsIndex.SUB_APPEARANCE:
                return MobileIcons.IC_PALETTE;
            case MobileSettingsIndex.SUB_PLAYBACK:
                return MobileIcons.IC_PLAY;
            case MobileSettingsIndex.SUB_SUBTITLE:
                return MobileIcons.IC_SUBTITLE;
            case MobileSettingsIndex.SUB_SERVICES:
                return MobileIcons.IC_SPARKLE;
            case MobileSettingsIndex.SUB_SYNC:
                return MobileIcons.IC_CLOUD_SYNC;
            case MobileSettingsIndex.SUB_STORAGE:
            default:
                return MobileIcons.IC_STORAGE;
        }
    }

    private static int tintForSubPage(int subPage, MobileTheme.Palette p) {
        switch (subPage) {
            case MobileSettingsIndex.SUB_ACCOUNT:
                return TINT_BLUE;
            case MobileSettingsIndex.SUB_SOURCES:
                return TINT_GREEN;
            case MobileSettingsIndex.SUB_APPEARANCE:
                return p.accent;
            case MobileSettingsIndex.SUB_PLAYBACK:
                return TINT_BLUE;
            case MobileSettingsIndex.SUB_SUBTITLE:
                return TINT_VIOLET;
            case MobileSettingsIndex.SUB_SERVICES:
                return TINT_AMBER;
            case MobileSettingsIndex.SUB_SYNC:
                return TINT_TEAL;
            case MobileSettingsIndex.SUB_STORAGE:
            default:
                return TINT_SLATE;
        }
    }

    private static String shortEngineName(int engine) {
        switch (engine) {
            case 1:
                return "系统原生";
            case 2:
                return "IJK";
            case 3:
                return "MPV";
            case 0:
            default:
                return "Media3";
        }
    }

    static String buildSubtitleDanmuSummary(
            boolean aiUnlocked, boolean bilingualOn, boolean danmuOn) {
        String subPart = aiUnlocked ? (bilingualOn ? "双语" : "单语") : "字幕";
        return subPart + " / " + (danmuOn ? "弹幕" : "关弹幕");
    }

    private static String buildServiceSummary(MainActivity a) {
        return "影视资料与本机媒体服务";
    }

    private static String describeHudMaskCompact(int mask) {
        int visible =
                mask
                        & (Prefs.HUD_PROGRESS
                                | Prefs.HUD_CLOCK
                                | Prefs.HUD_BATTERY
                                | Prefs.HUD_NET_SPEED);
        if (visible <= 0) return "已关闭";
        List<String> on = new ArrayList<>();
        if ((visible & Prefs.HUD_PROGRESS) != 0) on.add("进度");
        if ((visible & Prefs.HUD_CLOCK) != 0) on.add("时间");
        if ((visible & Prefs.HUD_BATTERY) != 0) on.add("电量");
        if ((visible & Prefs.HUD_NET_SPEED) != 0) on.add("网速");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < on.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(on.get(i));
        }
        return sb.toString();
    }

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return String.format(Locale.US, "%.1f×", speed);
        }
        if (Math.abs(speed * 4f - Math.round(speed * 4f)) < 0.01f
                && Math.abs(speed * 2f - Math.round(speed * 2f)) > 0.01f) {
            return String.format(Locale.US, "%.2f×", speed);
        }
        return String.format(Locale.US, "%.1f×", speed);
    }

    private static String trimCompact(String text, int maxLen) {
        if (text == null) return "";
        String s = text.trim();
        return s.length() <= maxLen ? s : (s.substring(0, maxLen) + "…");
    }

    private static long estimateMediaCacheBytes(MainActivity a) {
        MediaDiskCache cur = MediaDiskCache.currentInstance();
        if (cur != null) return cur.totalCachedBytes();
        return dirSizeBytes(new File(a.getCacheDir(), "media-cache"));
    }

    private static void clearMediaDiskCache(MainActivity a) {
        MediaDiskCache cur = MediaDiskCache.currentInstance();
        if (cur != null) {
            cur.clear();
            return;
        }
        deleteChildren(new File(a.getCacheDir(), "media-cache"));
    }

    private static long dirSizeBytes(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return file.length();
        long sum = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                sum += dirSizeBytes(child);
            }
        }
        return sum;
    }

    private static void deleteChildren(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                deleteChildren(child);
            }
            child.delete();
        }
    }

    static void showLiveStallTimeoutPicker(final MainActivity a, final Runnable onSaved) {
        if (a == null || a.isFinishing()) return;
        final int currentSec =
                LiveQualityPolicy.normalizeStallSwitchSeconds(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.LIVE_STALL_SWITCH_SECONDS,
                                        LiveQualityPolicy.DEFAULT_STALL_SWITCH_SECONDS));
        final int[] presetVals = {0, 3, 5, 8, 10, 15, -1};
        String customItem =
                (currentSec > 0
                                && currentSec != 3
                                && currentSec != 5
                                && currentSec != 8
                                && currentSec != 10
                                && currentSec != 15)
                        ? ("自定义秒数（当前 " + currentSec + " 秒）…")
                        : "自定义秒数…";
        String[] labels = {
            "关闭（仅手动换线）",
            "3 秒 · 极速换源",
            "5 秒 · 推荐",
            "8 秒 · 均衡",
            "10 秒",
            "15 秒 · 弱网容错",
            customItem
        };
        int selected = presetVals.length - 1;
        for (int i = 0; i < presetVals.length - 1; i++) {
            if (presetVals[i] == currentSec) {
                selected = i;
                break;
            }
        }
        MobileBottomSheet.showPicker(
                a,
                "直播卡顿自动换源超时",
                "同一频道存在多条线路时，连接或缓冲卡住超过设定时间将自动切到下一条线路",
                labels,
                selected,
                idx -> {
                    if (idx < 0 || idx >= presetVals.length) return;
                    int chosen = presetVals[idx];
                    if (chosen < 0) {
                        showCustomLiveStallTimeoutSheet(a, currentSec, onSaved);
                        return;
                    }
                    a.mobilePrefs()
                            .edit()
                            .putInt(Prefs.LIVE_STALL_SWITCH_SECONDS, chosen)
                            .apply();
                    a.toast(
                            chosen <= 0
                                    ? "已关闭直播卡顿自动换源"
                                    : ("已设为卡顿 " + chosen + " 秒后自动换源"));
                    if (onSaved != null) onSaved.run();
                });
    }

    private static void showCustomLiveStallTimeoutSheet(
            final MainActivity a, final int currentSec, final Runnable onSaved) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout form = a.vertical();
        form.setPadding(0, a.dp(4), 0, a.dp(6));
        String initial =
                currentSec > 0
                        ? String.valueOf(currentSec)
                        : String.valueOf(LiveQualityPolicy.DEFAULT_STALL_SWITCH_SECONDS);
        final EditText input =
                formField(
                        a,
                        form,
                        "超时秒数（2–60 秒，填 0 关闭自动换源）",
                        "例如 4 或 6",
                        initial,
                        false);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);

        final MobileBottomSheet.SheetHandle[] handleRef = {null};
        Runnable saveAction =
                () -> {
                    String raw = input.getText() == null ? "" : input.getText().toString().trim();
                    int parsed;
                    try {
                        parsed = Integer.parseInt(raw);
                    } catch (NumberFormatException ignored) {
                        MobileMotion.shakeInvalid(input);
                        a.toast("请输入 0 或 2–60 之间的整数秒数");
                        return;
                    }
                    if (parsed < 0
                            || (parsed > 0 && parsed < LiveQualityPolicy.MIN_STALL_SWITCH_SECONDS)
                            || parsed > LiveQualityPolicy.MAX_STALL_SWITCH_SECONDS) {
                        MobileMotion.shakeInvalid(input);
                        a.toast(
                                "请输入 0（关闭）或 "
                                        + LiveQualityPolicy.MIN_STALL_SWITCH_SECONDS
                                        + "–"
                                        + LiveQualityPolicy.MAX_STALL_SWITCH_SECONDS
                                        + " 秒");
                        return;
                    }
                    int normalized = LiveQualityPolicy.normalizeStallSwitchSeconds(parsed);
                    a.mobilePrefs()
                            .edit()
                            .putInt(Prefs.LIVE_STALL_SWITCH_SECONDS, normalized)
                            .apply();
                    if (handleRef[0] != null) handleRef[0].dismiss();
                    a.toast(
                            normalized <= 0
                                    ? "已关闭直播卡顿自动换源"
                                    : ("已设为卡顿 " + normalized + " 秒后自动换源"));
                    if (onSaved != null) onSaved.run();
                };
        input.setOnEditorActionListener(
                (tv, actionId, event) -> {
                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                        saveAction.run();
                        return true;
                    }
                    return false;
                });

        TextView confirmBtn = a.text("保存设置", 14.5f, p.accentOnFill);
        confirmBtn.setTypeface(null, Typeface.BOLD);
        confirmBtn.setGravity(Gravity.CENTER);
        confirmBtn.setPadding(a.dp(18), a.dp(12), a.dp(18), a.dp(12));
        confirmBtn.setBackground(MobileTheme.accentPillBg(a, 999));
        MobileMotion.bindPress(confirmBtn, 0.96f);
        confirmBtn.setOnClickListener(v -> saveAction.run());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-1, -2);
        btnLp.topMargin = a.dp(6);
        form.addView(confirmBtn, btnLp);

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "自定义直播换源超时",
                        "连接直播流或播放缓冲卡顿超过该时长后自动切到下一线路",
                        null,
                        null,
                        form,
                        true);
    }
}
