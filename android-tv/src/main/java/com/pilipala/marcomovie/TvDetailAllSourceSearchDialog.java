// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Compact, scaled-down Global Search popup dialog launched from every TV detail screen's
 * {@code ⌕ 全源搜索} action button.
 *
 * <p>Runs concurrent multi-source search via {@link SearchCoordinator} + {@link TvSearchMatcher}
 * across all enabled searchable sites, streaming live source filter capsules and a grid of landscape result cards directly in a floating TV modal without leaving the detail context.
 */
final class TvDetailAllSourceSearchDialog {

    interface OnResultSelected {
        void onSelected(Cms.Site site, Cms.Video video);
    }

    private static final int BG_DIALOG = 0xf2101520;
    private static final int BORDER_DIALOG = 0x38ffffff;
    private static final int BG_PILL = 0x24ffffff;
    private static final int BG_PILL_SELECTED = 0x523b82f6;
    private static final int BORDER_PILL_SELECTED = 0xaa60a5fa;
    private static final int BG_CARD = 0x1effffff;
    private static final int TEXT_PRIMARY = 0xfff5f5f7;
    private static final int TEXT_SECONDARY = 0xc8d7e0ec;
    private static final int TEXT_MUTED = 0x99aeb8c7;
    private static final int TEXT_ON_LIGHT = 0xff0b0e14;

    private TvDetailAllSourceSearchDialog() {}

    static String cleanPopupSearchQuery(String rawTitle) {
        if (rawTitle == null) return "";
        String trimmed = rawTitle.trim();
        if (trimmed.isEmpty()) return "";
        String cleaned =
                trimmed.replaceAll(
                                "(?i)\\s*[\\[【(（](?:4k|2160p|1080p|720p|hdr|dv|杜比|高清|国语|粤语|中字|完结|更新中)[^\\]】)）]*[\\]】)）]",
                                "")
                        .replaceAll("\\s{2,}", " ")
                        .trim();
        return cleaned.isEmpty() ? trimmed : cleaned;
    }

    static int computePopupColumns(float dialogWidthDp, float fontScale) {
        float effective = dialogWidthDp / Math.max(1f, fontScale);
        if (effective >= 1080f) return 6;
        if (effective >= 740f) return 5;
        if (effective >= 440f) return 4;
        if (effective >= 300f) return 3;
        return 2;
    }

    static int[] computeDialogBoundsPx(int screenW, int screenH) {
        int w = Math.max(1, Math.round(screenW * 0.93f));
        int h = Math.max(1, Math.round(screenH * 0.91f));
        return new int[] {w, h};
    }

    static final class ResultCardSize {
        final int width, height, posterWidth, posterHeight, gap, inset;
        final float focusScale;

        ResultCardSize(int gridWidth, int columns, float density, float fontScale) {
            inset = Math.max(1, Math.round(5f * density));
            gap = Math.max(2, Math.round(7f * density));
            width = Math.max(1, gridWidth / Math.max(1, columns) - gap);
            // At large text sizes reserve room for two title lines, a release line and a source.
            int textHeight = Math.round((58f * Math.max(1f, fontScale) + 4f) * density);
            height = Math.max(Math.round(width / 1.98f), textHeight + inset * 2);
            // Even while two focus animations overlap, keep at least 3dp between their edges.
            focusScale = 1f + Math.min(.025f, 4f * density / Math.max(width, height));
            int textSpace = Math.round(7f * density) + (int) Math.ceil(52f * fontScale * density);
            posterWidth =
                    Math.max(
                            1,
                            Math.min(
                                    width - inset * 2 - textSpace,
                                    Math.min(
                                            Math.round((height - inset * 2) * 2f / 3f),
                                            Math.round(width * 0.34f))));
            posterHeight = Math.min(height - inset * 2, Math.round(posterWidth * 1.5f));
        }
    }

    private static final java.util.regex.Pattern SOURCE_DECOR =
            java.util.regex.Pattern.compile(
                    "^[\\p{So}\\p{Sk}\\p{Cf}\\s\\uFE0F]+|[\\p{So}\\p{Sk}\\p{Cf}\\s\\uFE0F]+$");
    private static final java.util.regex.Pattern SOURCE_DIVIDER =
            java.util.regex.Pattern.compile("\\s*[┃│丨|]+\\s*");

    static String resultSourceLabel(Cms.Site site) {
        if (site == null) return "未知片源";
        String label = site.name == null ? "" : site.name.trim();
        if (label.isEmpty()) label = TvMultiSourceStore.extractRawKeyFromStable(site.key);
        if (label == null || label.trim().isEmpty()) return "未知片源";
        String trimmed =
                SOURCE_DIVIDER
                        .matcher(SOURCE_DECOR.matcher(label).replaceAll(""))
                        .replaceAll(" · ")
                        .trim();
        return trimmed.isEmpty() ? label : trimmed;
    }

    private static final java.util.regex.Pattern EPISODE_COUNT =
            java.util.regex.Pattern.compile(
                    "(?<!\\d)(?:更新至?|全|共|第)?\\s*\\d{1,4}(?:\\s*[-–~至]\\s*\\d{1,4})?\\s*[集期话話](?:全)?");
    private static final java.util.regex.Pattern DATE_NUMBER =
            java.util.regex.Pattern.compile("(?<!\\d)\\d{8}(?!\\d)");

    static String resultMeta(Cms.Video video) {
        String remarks = video.remarks == null ? "" : video.remarks.trim();
        int year = TvCuratedHome.extractYearInt(video.year);
        if (DATE_NUMBER.matcher(remarks).find()) return year > 0 ? Integer.toString(year) : "";
        java.util.regex.Matcher match = EPISODE_COUNT.matcher(remarks);
        String count = "";
        if (match.find()) count = match.group().trim();
        else {
            int size = 0;
            for (Cms.Line line : video.lines) {
                if (line != null && !Cms.pendingLine(line))
                    size = Math.max(size, line.episodes.size());
            }
            if (size > 1) count = size + "集";
            else if ("全集".equals(remarks) || "完结".equals(remarks) || "已完结".equals(remarks))
                count = remarks;
        }
        if (year <= 0) return count;
        return count.isEmpty() ? Integer.toString(year) : count + " · " + year;
    }

    static String formatPopupStatus(int finished, int total, int matchedSources, int totalHits) {
        if (total <= 0) {
            return "当前配置暂无可搜索来源，请先导入配置或切换仓库";
        }
        String progress = finished >= total ? "已完成" : "搜索中";
        return progress
                + " "
                + finished
                + "/"
                + total
                + " 来源 · "
                + matchedSources
                + " 个命中 · 共 "
                + totalHits
                + " 项";
    }

    static List<Cms.Site> resolvePopupSitesForMode(
            MainActivity a, List<Cms.Site> subscriptionSites, int mode, String activeSearchGroup) {
        int resolvedMode =
                mode == PanSearchHub.MODE_PAN_SEARCH
                        ? PanSearchHub.MODE_PAN_SEARCH
                        : PanSearchHub.MODE_SUBSCRIPTION;
        String scope = activeSearchGroup == null ? "" : activeSearchGroup.trim();
        if (resolvedMode == PanSearchHub.MODE_PAN_SEARCH) {
            List<Cms.Site> allPan =
                    PanSearchHub.partitionSitesForMode(a, subscriptionSites, resolvedMode);
            if (!scope.isEmpty() && !GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(scope)) {
                List<Cms.Site> scoped = GlobalSearchScreen.filterSitesByScope(a, allPan, scope);
                if (!scoped.isEmpty()) return scoped;
            }
            return allPan;
        }
        if (!scope.isEmpty() && !GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(scope)) {
            List<Cms.Site> scoped =
                    GlobalSearchScreen.filterSitesByScope(a, subscriptionSites, scope);
            if (TvSearchGroupStore.isCustomGroupScope(scope)) {
                // Keep every site the user explicitly selected into their custom search group.
                return scoped;
            }
            return PanSearchHub.partitionSitesForMode(a, scoped, resolvedMode);
        }
        List<Cms.Site> partitioned =
                PanSearchHub.partitionSitesForMode(a, subscriptionSites, resolvedMode);
        return GlobalSearchScreen.filterSitesByScope(a, partitioned, scope);
    }

    static SearchVariants.VideoMatch matcherForPopupSite(
            String keyword, int activeSearchMode, Cms.Site site) {
        if (activeSearchMode == PanSearchHub.MODE_PAN_SEARCH || PanSearchHub.isManagedSite(site)) {
            return TvSearchMatcher.tvBoxSearchMatcher(keyword, false);
        }
        return TvSearchMatcher.queryRelevantMatcher(keyword);
    }

    static Dialog show(
            final MainActivity a, final String rawTitle, final OnResultSelected callback) {
        if (a == null || a.isFinishing()) return null;
        final String query = cleanPopupSearchQuery(rawTitle);
        if (query.isEmpty()) {
            a.toast("缺少片名，无法发起全源搜索");
            return null;
        }
        final PopupSession session = new PopupSession(a, query, callback);
        return session.show();
    }

    private static final class PopupSession {
        final MainActivity a;
        final String query;
        final OnResultSelected callback;
        final int pageTicket;
        TvSearchContext searchContext;
        final int artworkScope;

        Dialog dialog;
        TvDialogFocusCoordinator.Token focusToken;
        int activeSearchMode = PanSearchHub.MODE_SUBSCRIPTION;
        String activeSearchGroup = "";
        String activeFilter = "";
        boolean closed = false;
        boolean navigatedToResult = false;
        boolean userMovedFocus = false;
        boolean suppressFocusTrack = false;
        boolean initialCardFocused = false;
        String lastFocusedResultTag = "";
        int lastFocusedResultPos = -1;
        int searchSerial = 0;
        int sourceCount = 0;
        int finished = 0;
        int matched = 0;
        int columns = 5;
        ResultCardSize cardSize;

        final List<Cms.Site> allAvailableSites = new ArrayList<>();
        final List<Cms.Site> searchSites = new ArrayList<>();
        final Map<String, GlobalSearchScreen.SourceResult> results = new LinkedHashMap<>();
        final Map<String, Button> filterButtons = new LinkedHashMap<>();
        final Map<String, List<TvSearchMatcher.Hit>> rankedBySite = new LinkedHashMap<>();
        List<TvSearchMatcher.Hit> rankedResults;
        String renderedFilter;

        SearchCoordinator coordinator;
        Runnable pendingRender;

        TextView headerMeta;
        TextView statusView;
        Button subModeBtn;
        Button panModeBtn;
        Button groupBtn;
        Button panConfigBtn;
        Button closeBtn;
        HorizontalScrollView filterScroll;
        LinearLayout filterRow;
        TvScrollView emptyScroll;
        TextView emptyText;
        Button retryBtn;
        RecyclerView recycler;
        GridLayoutManager gridLayout;
        CompactResultAdapter adapter;

        PopupSession(MainActivity a, String query, OnResultSelected callback) {
            this.a = a;
            this.query = query;
            this.callback = callback;
            this.pageTicket = a.generation;
            this.searchContext = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
            this.artworkScope = ImageLoader.newScope();
        }

        void refreshSearchContext() {
            this.searchContext = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        }

        boolean alive() {
            return !closed
                    && !a.isFinishing()
                    && pageTicket == a.generation
                    && searchContext.matches(a.config, a.privateMode, a.engineEpoch);
        }

        Dialog show() {
            float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
            float fontScale = Math.max(1f, a.getResources().getConfiguration().fontScale);
            int[] bounds = computeDialogBoundsPx(a.windowWidth(), a.windowHeight());
            int dialogW = bounds[0];
            int dialogH = bounds[1];
            float dialogWDp = dialogW / density;
            columns = computePopupColumns(dialogWDp, fontScale);
            int innerPadPx = a.dp(18);
            int gridContentWidth = dialogW - innerPadPx * 2 - a.dp(4) * 2;
            cardSize = new ResultCardSize(gridContentWidth, columns, density, fontScale);

            dialog = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(true);
            if (dialog.getWindow() != null) {
                dialog.getWindow().getDecorView().setTag("app-dialog");
            }

            FrameLayout backdrop = new FrameLayout(a);
            backdrop.setTag("app-dialog");
            backdrop.setBackgroundColor(0xb804070d);
            backdrop.setClickable(true);
            backdrop.setFocusable(false);
            backdrop.setFocusableInTouchMode(false);
            backdrop.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            backdrop.setOnClickListener(
                    v -> {
                        if (dialog != null) dialog.dismiss();
                    });

            LinearLayout root = a.vertical();
            root.setTag("detail-all-source-search-dialog");
            root.setClickable(true);
            root.setFocusable(false);
            root.setFocusableInTouchMode(false);
            root.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            root.setClipChildren(false);
            root.setClipToPadding(false);
            root.setPadding(innerPadPx, a.dp(12), innerPadPx, a.dp(10));
            root.setBackground(
                    TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a)));

            // Header with title, result count, source group and close action.
            LinearLayout header = a.row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setClipChildren(false);
            header.setClipToPadding(false);
            header.setPadding(a.dp(2), a.dp(4), a.dp(4), a.dp(4));

            TextView titleTv = a.text("全源搜索 · " + query, 17f, TEXT_PRIMARY);
            TvUiIcon.attach(a, titleTv, TvUiIcon.Kind.SEARCH, 15, 7);
            titleTv.setTag("popup-search-title");
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleTv.setIncludeFontPadding(false);
            header.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

            subModeBtn =
                    makeHeaderPill(
                            "订阅源",
                            "popup-search-mode-sub",
                            () -> switchSearchMode(PanSearchHub.MODE_SUBSCRIPTION));
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
            subLp.leftMargin = a.dp(8);
            subLp.rightMargin = a.dp(6);
            header.addView(subModeBtn, subLp);

            panModeBtn =
                    makeHeaderPill(
                            "盘搜",
                            "popup-search-mode-pan",
                            () -> switchSearchMode(PanSearchHub.MODE_PAN_SEARCH));
            LinearLayout.LayoutParams panLp = new LinearLayout.LayoutParams(-2, -2);
            panLp.rightMargin = a.dp(8);
            header.addView(panModeBtn, panLp);

            headerMeta = a.text("搜索中…", 11.5f, TEXT_SECONDARY);
            headerMeta.setSingleLine(true);
            headerMeta.setIncludeFontPadding(false);
            headerMeta.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
            GradientDrawable metaBg = new GradientDrawable();
            metaBg.setColor(0x1effffff);
            metaBg.setCornerRadius(a.dp(12));
            headerMeta.setBackground(metaBg);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-2, -2);
            metaLp.rightMargin = a.dp(8);
            header.addView(headerMeta, metaLp);

            groupBtn = makeHeaderPill("全部分组", "popup-search-group", this::chooseGroup);
            TvUiIcon.attach(a, groupBtn, null, TvUiIcon.Kind.CHEVRON_DOWN, 11, 5);
            groupBtn.setMaxWidth(Math.min(a.dp(176), Math.max(a.dp(56), dialogW / 4)));
            LinearLayout.LayoutParams gpLp = new LinearLayout.LayoutParams(-2, -2);
            gpLp.rightMargin = a.dp(6);
            header.addView(groupBtn, gpLp);

            panConfigBtn =
                    makeHeaderPill(
                            "盘搜配置",
                            "popup-search-pan-config",
                            () ->
                                    PanSearchHub.showConfigDialog(
                                            a,
                                            () -> {
                                                refreshSearchContext();
                                                if (!alive()) return;
                                                refreshGroupButton();
                                                startSearch();
                                            }));
            panConfigBtn.setVisibility(View.GONE);
            LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(-2, -2);
            pcLp.rightMargin = a.dp(6);
            header.addView(panConfigBtn, pcLp);

            closeBtn =
                    makeHeaderPill(
                            "关闭",
                            "popup-search-close",
                            () -> {
                                if (dialog != null) dialog.dismiss();
                            });
            TvUiIcon.attach(a, closeBtn, TvUiIcon.Kind.CLOSE, 11, 5);
            header.addView(closeBtn, new LinearLayout.LayoutParams(-2, -2));

            root.addView(header, new LinearLayout.LayoutParams(-1, -2));

            // 2. Horizontal Source Filter Capsule Rail
            filterScroll = new HorizontalScrollView(a);
            filterScroll.setTag("popup-search-filters");
            filterScroll.setFocusable(false);
            filterScroll.setFocusableInTouchMode(false);
            filterScroll.setHorizontalScrollBarEnabled(false);
            filterScroll.setClipChildren(true);
            filterScroll.setClipToPadding(true);
            filterRow = a.row();
            filterRow.setGravity(Gravity.CENTER_VERTICAL);
            filterRow.setClipChildren(false);
            filterRow.setClipToPadding(false);
            filterRow.setPadding(a.dp(6), a.dp(6), a.dp(8), a.dp(6));
            filterScroll.addView(filterRow, new FrameLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams fsLp = new LinearLayout.LayoutParams(-1, -2);
            fsLp.topMargin = a.dp(4);
            root.addView(filterScroll, fsLp);

            // 3. Status Line
            statusView = a.text("正在并发检索全部来源…", 11.5f, TEXT_MUTED);
            statusView.setSingleLine(true);
            statusView.setEllipsize(TextUtils.TruncateAt.END);
            statusView.setIncludeFontPadding(false);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
            stLp.topMargin = a.dp(2);
            stLp.bottomMargin = a.dp(4);
            root.addView(statusView, stLp);

            // 4. Body (Empty / Searching State + Scaled-down Poster Grid)
            FrameLayout bodyWrap = new FrameLayout(a);
            bodyWrap.setClipChildren(false);
            bodyWrap.setClipToPadding(false);

            LinearLayout emptyBox = a.vertical();
            emptyBox.setGravity(Gravity.CENTER_VERTICAL);
            emptyBox.setPadding(a.dp(18), a.dp(18), a.dp(18), a.dp(18));
            GradientDrawable emptyBg = new GradientDrawable();
            emptyBg.setColor(0x16ffffff);
            emptyBg.setCornerRadius(a.dp(14));
            emptyBox.setBackground(emptyBg);
            emptyText = a.text("正在全源并发检索「" + query + "」…", 13.5f, TEXT_SECONDARY);
            emptyText.setLineSpacing(a.dp(3), 1.12f);
            emptyText.setMaxLines(3);
            emptyText.setEllipsize(TextUtils.TruncateAt.END);
            emptyBox.addView(emptyText, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout emptyActions = a.row();
            emptyActions.setGravity(Gravity.CENTER_VERTICAL);
            emptyActions.setClipChildren(false);
            emptyActions.setClipToPadding(false);
            emptyActions.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
            LinearLayout.LayoutParams eaLp = new LinearLayout.LayoutParams(-1, -2);
            eaLp.topMargin = a.dp(12);
            emptyBox.addView(emptyActions, eaLp);

            retryBtn = makeHeaderPill("重新搜索", "popup-search-retry", this::startSearch);
            retryBtn.setVisibility(View.GONE);
            emptyActions.addView(retryBtn, new LinearLayout.LayoutParams(-2, a.dp(36)));

            emptyScroll = new TvScrollView(a);
            emptyScroll.setFocusable(false);
            emptyScroll.setVerticalScrollBarEnabled(false);
            emptyScroll.addView(emptyBox, new android.widget.ScrollView.LayoutParams(-1, -2));
            bodyWrap.addView(emptyScroll, new FrameLayout.LayoutParams(-1, -1));

            recycler = new RecyclerView(a);
            recycler.setTag("popup-search-grid");
            recycler.setFocusable(false);
            recycler.setFocusableInTouchMode(false);
            recycler.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            recycler.setHasFixedSize(true);
            recycler.setItemViewCacheSize(8);
            recycler.setItemAnimator(null);
            recycler.setClipToPadding(false);
            recycler.setClipChildren(true);
            recycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
            recycler.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(10));
            gridLayout = new GridLayoutManager(a, columns);
            recycler.setLayoutManager(gridLayout);
            recycler.addItemDecoration(
                    new RecyclerView.ItemDecoration() {
                        @Override
                        public void getItemOffsets(
                                Rect out,
                                View view,
                                RecyclerView parent,
                                RecyclerView.State state) {
                            int half = cardSize.gap / 2;
                            out.set(half, half, cardSize.gap - half, cardSize.gap - half);
                        }
                    });
            adapter = new CompactResultAdapter();
            recycler.setAdapter(adapter);
            recycler.setVisibility(View.GONE);
            bodyWrap.addView(recycler, new FrameLayout.LayoutParams(-1, -1));

            root.addView(bodyWrap, new LinearLayout.LayoutParams(-1, 0, 1f));

            TextView footerHint = a.text("↑↓←→ 选择结果  ·  确认键直达该源详情  ·  返回键关闭弹窗", 11.5f, TEXT_MUTED);
            footerHint.setMaxLines(2);
            footerHint.setEllipsize(TextUtils.TruncateAt.END);
            footerHint.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams fhLp = new LinearLayout.LayoutParams(-1, -2);
            fhLp.topMargin = a.dp(6);
            root.addView(footerHint, fhLp);

            backdrop.addView(root, new FrameLayout.LayoutParams(dialogW, dialogH, Gravity.CENTER));
            dialog.setContentView(
                    backdrop,
                    new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));

            dialog.setOnDismissListener(d -> cleanup());

            allAvailableSites.clear();
            allAvailableSites.addAll(TvDetailHost.collectAllEligibleUserSearchableSites(a));
            String persistedScope = TvSearchGroupStore.activeScope(a);
            activeSearchGroup = persistedScope == null ? "" : persistedScope.trim();
            List<Cms.Site> initialSubSites =
                    resolvePopupSitesForMode(
                            a,
                            allAvailableSites,
                            PanSearchHub.MODE_SUBSCRIPTION,
                            activeSearchGroup);
            List<Cms.Site> initialPanSites =
                    resolvePopupSitesForMode(
                            a, allAvailableSites, PanSearchHub.MODE_PAN_SEARCH, activeSearchGroup);
            activeSearchMode =
                    initialSubSites.isEmpty() && !initialPanSites.isEmpty()
                            ? PanSearchHub.MODE_PAN_SEARCH
                            : PanSearchHub.MODE_SUBSCRIPTION;
            refreshGroupButton();

            focusToken =
                    TvDialogFocusCoordinator.captureAndRegister(
                            a, dialog, null, "detail-all-source-search");
            dialog.show();
            Window win = dialog.getWindow();
            if (win != null) {
                win.getDecorView().setTag("app-dialog");
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT);
                if (a.isTvDevice()) {
                    win.getDecorView().setSystemUiVisibility(5894);
                }
            }
            startSearch();
            Button initialTab = filterButtons.get("");
            suppressFocusTrack = true;
            try {
                TvDialogFocusCoordinator.ensureDialogInitialFocus(
                        dialog, initialTab != null ? initialTab : closeBtn);
            } finally {
                suppressFocusTrack = false;
            }
            return dialog;
        }

        private Button makeHeaderPill(String label, String tag, Runnable action) {
            final Button b = new Button(a);
            b.setText(label);
            b.setTag(tag);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setGravity(Gravity.CENTER);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setIncludeFontPadding(false);
            b.setStateListAnimator(null);
            b.setOutlineProvider(null);
            b.setMinWidth(a.dp(56));
            b.setMinimumWidth(a.dp(56));
            b.setMinHeight(a.dp(36));
            b.setMinimumHeight(a.dp(36));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            b.setTypeface(null, Typeface.BOLD);
            b.setPadding(a.dp(12), 0, a.dp(12), 0);
            final GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(a.dp(16));
            bg.setColor(BG_PILL);
            b.setBackground(bg);
            b.setTextColor(TEXT_PRIMARY);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            b.setClickable(true);
            b.setOnClickListener(
                    v -> {
                        if (alive() && action != null) action.run();
                    });
            b.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused && !suppressFocusTrack) userMovedFocus = true;
                        stylePill(b, focused, b.isSelected());
                    });
            b.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (b == subModeBtn
                                    || b == panModeBtn
                                    || b == groupBtn
                                    || b == panConfigBtn
                                    || b == closeBtn) {
                                if (focusActiveFilterPill() || focusFirstGridCard()) return true;
                                if (retryBtn != null && retryBtn.getVisibility() == View.VISIBLE) {
                                    retryBtn.requestFocus();
                                    return true;
                                }
                            }
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && b == retryBtn) {
                            return focusActiveFilterPill() || focusActiveHeaderModeButton();
                        }
                        return false;
                    });
            return b;
        }

        private void stylePill(Button b, boolean focused, boolean selected) {
            if (b == null || !(b.getBackground() instanceof GradientDrawable)) return;
            GradientDrawable bg = (GradientDrawable) b.getBackground();
            if (focused) {
                bg.setColor(TvV17Theme.FOCUS);
                bg.setStroke(0, Color.TRANSPARENT);
                b.setTextColor(TEXT_ON_LIGHT);
                float sc = a.reduced ? 1f : 1.025f;
                b.animate().scaleX(sc).scaleY(sc).setDuration(a.reduced ? 0 : 110).start();
            } else {
                bg.setColor(selected ? BG_PILL_SELECTED : BG_PILL);
                bg.setStroke(
                        selected ? Math.max(1, a.dp(1)) : 0,
                        selected ? BORDER_PILL_SELECTED : Color.TRANSPARENT);
                b.setTextColor(TEXT_PRIMARY);
                b.animate().scaleX(1f).scaleY(1f).setDuration(a.reduced ? 0 : 110).start();
            }
        }

        private void switchSearchMode(int nextMode) {
            int resolved =
                    nextMode == PanSearchHub.MODE_PAN_SEARCH
                            ? PanSearchHub.MODE_PAN_SEARCH
                            : PanSearchHub.MODE_SUBSCRIPTION;
            if (resolved == activeSearchMode) return;
            activeSearchMode = resolved;
            refreshGroupButton();
            startSearch();
        }

        private boolean focusActiveHeaderModeButton() {
            Button preferred =
                    activeSearchMode == PanSearchHub.MODE_PAN_SEARCH ? panModeBtn : subModeBtn;
            if (preferred != null && preferred.isShown()) {
                preferred.requestFocus();
                return true;
            }
            if (groupBtn != null && groupBtn.isShown()) {
                groupBtn.requestFocus();
                return true;
            }
            if (panConfigBtn != null && panConfigBtn.isShown()) {
                panConfigBtn.requestFocus();
                return true;
            }
            if (closeBtn != null && closeBtn.isShown()) {
                closeBtn.requestFocus();
                return true;
            }
            return false;
        }

        private void refreshGroupButton() {
            boolean isPanMode = activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
            if (subModeBtn != null) {
                subModeBtn.setSelected(!isPanMode);
                stylePill(subModeBtn, subModeBtn.hasFocus(), subModeBtn.isSelected());
            }
            if (panModeBtn != null) {
                panModeBtn.setSelected(isPanMode);
                stylePill(panModeBtn, panModeBtn.hasFocus(), panModeBtn.isSelected());
            }
            if (panConfigBtn != null) {
                panConfigBtn.setVisibility(isPanMode && !a.privateMode ? View.VISIBLE : View.GONE);
                stylePill(panConfigBtn, panConfigBtn.hasFocus(), false);
            }
            if (groupBtn == null) return;
            if (isPanMode && activeSearchGroup.isEmpty()) {
                groupBtn.setVisibility(View.GONE);
                return;
            }
            List<Cms.Site> subSites =
                    PanSearchHub.partitionSitesForMode(
                            a, allAvailableSites, PanSearchHub.MODE_SUBSCRIPTION);
            TvSearchGroupStore.State customState = TvSearchGroupStore.load(a);
            List<String> groups = GlobalSearchScreen.collectSearchableGroups(allAvailableSites);
            boolean multiDepots = GlobalSearchScreen.hasMultipleDepots(a.config);
            boolean allDepotsSelected =
                    GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup);
            boolean customSelected = TvSearchGroupStore.isCustomGroupScope(activeSearchGroup);
            TvSearchGroupStore.SearchGroup activeCustom =
                    customSelected ? customState.findByScope(activeSearchGroup) : null;
            if (allDepotsSelected && !multiDepots) {
                activeSearchGroup = "";
                allDepotsSelected = false;
            } else if (customSelected && activeCustom == null) {
                activeSearchGroup = "";
                customSelected = false;
            } else if (!allDepotsSelected
                    && !customSelected
                    && !activeSearchGroup.isEmpty()
                    && !groups.contains(activeSearchGroup)) {
                activeSearchGroup = "";
            }
            if (isPanMode && activeSearchGroup.isEmpty()) {
                groupBtn.setVisibility(View.GONE);
                return;
            }
            groupBtn.setVisibility(View.VISIBLE);
            String groupLabel =
                    allDepotsSelected
                            ? ("全部子仓(" + GlobalSearchScreen.depotCount(a.config) + ")")
                            : (customSelected && activeCustom != null
                                    ? ("分组：" + activeCustom.name)
                                    : (activeSearchGroup.isEmpty()
                                            ? "全部分组"
                                            : ("分组：" + activeSearchGroup)));
            groupBtn.setText(groupLabel);
            TvUiIcon.attach(a, groupBtn, null, TvUiIcon.Kind.CHEVRON_DOWN, 11, 5);
            groupBtn.setContentDescription("搜索范围：" + groupLabel);
            groupBtn.setSelected(!activeSearchGroup.isEmpty());
            stylePill(groupBtn, groupBtn.hasFocus(), groupBtn.isSelected());
        }

        private void chooseGroup() {
            List<Cms.Site> subSites =
                    PanSearchHub.partitionSitesForMode(
                            a, allAvailableSites, PanSearchHub.MODE_SUBSCRIPTION);
            TvSearchGroupStore.State customState = TvSearchGroupStore.load(a);
            List<String> groups = GlobalSearchScreen.collectSearchableGroups(subSites);
            boolean multiDepots = GlobalSearchScreen.hasMultipleDepots(a.config);
            final String MANAGE_SENTINEL = "__manage_groups__";
            List<String> labels = new ArrayList<>();
            final List<String> values = new ArrayList<>();
            labels.add(
                    (activeSearchGroup.isEmpty() ? "● " : "")
                            + "当前仓库全部分组（"
                            + subSites.size()
                            + "）");
            values.add("");
            if (multiDepots) {
                labels.add(
                        (GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup)
                                        ? "● "
                                        : "")
                                + "全部子仓合并搜索（共 "
                                + GlobalSearchScreen.depotCount(a.config)
                                + " 仓）");
                values.add(GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS);
            }
            for (TvSearchGroupStore.SearchGroup cg : customState.groups) {
                int cnt = TvSearchGroupStore.countActiveMembers(allAvailableSites, cg);
                String tok = cg.scopeToken();
                labels.add(
                        (tok.equals(activeSearchGroup) ? "● " : "")
                                + "★ "
                                + cg.name
                                + "（"
                                + cnt
                                + " / "
                                + cg.siteKeys.size()
                                + "）");
                values.add(tok);
            }
            labels.add("⚙ 管理搜索分组…");
            values.add(MANAGE_SENTINEL);
            if (groups.size() >= 2) {
                for (int i = 0; i < groups.size(); i++) {
                    String g = groups.get(i);
                    int cnt = 0;
                    for (Cms.Site s : subSites) {
                        if (g.equals(SourcePicker.siteGroup(s))) cnt++;
                    }
                    labels.add((g.equals(activeSearchGroup) ? "● " : "") + g + "（" + cnt + "）");
                    values.add(g);
                }
            }
            new AppDialog.Builder(a)
                    .setTitle("选择搜索范围")
                    .setItems(
                            labels.toArray(new String[0]),
                            (d, which) -> {
                                if (which < 0 || which >= values.size()) return;
                                String next = values.get(which);
                                if (MANAGE_SENTINEL.equals(next)) {
                                    TvSearchGroupDialog.show(
                                            a,
                                            () -> {
                                                if (!alive()) return;
                                                activeSearchGroup =
                                                        TvSearchGroupStore.activeScope(a);
                                                refreshGroupButton();
                                                startSearch();
                                            });
                                    return;
                                }
                                TvSearchGroupStore.setActiveScope(a, next);
                                TvDetailHost.onSearchGroupsChanged(a);
                                GlobalSearchScreen.onSearchGroupsChanged(a);
                                if (!next.equals(activeSearchGroup)) {
                                    activeSearchGroup = next;
                                    refreshGroupButton();
                                    startSearch();
                                }
                            })
                    .setNegativeButton("取消", null)
                    .show();
        }

        private void startSearch() {
            if (!alive()) return;
            cancelInFlight();
            final int serial = ++searchSerial;
            results.clear();
            rankedResults = null;
            filterButtons.clear();
            if (filterRow != null) filterRow.removeAllViews();
            activeFilter = "";
            finished = 0;
            matched = 0;
            initialCardFocused = false;
            userMovedFocus = false;
            lastFocusedResultTag = "";
            lastFocusedResultPos = -1;

            if (activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION
                    && GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup)
                    && GlobalSearchScreen.hasMultipleDepots(a.config)) {
                searchSites.clear();
                sourceCount = 0;
                statusView.setText("正在汇集全部 " + GlobalSearchScreen.depotCount(a.config) + " 个子仓站点…");
                emptyText.setText("正在汇集多仓子仓库并发检索「" + query + "」…");
                emptyScroll.setVisibility(View.VISIBLE);
                recycler.setVisibility(View.GONE);
                GlobalSearchScreen.loadAllDepotSearchSitesAsync(
                        a,
                        allAvailableSites,
                        merged -> {
                            if (!alive() || serial != searchSerial) return;
                            startSearchWithSites(
                                    PanSearchHub.partitionSitesForMode(
                                            a, merged, PanSearchHub.MODE_SUBSCRIPTION),
                                    serial);
                        });
                return;
            }
            startSearchWithSites(
                    resolvePopupSitesForMode(
                            a, allAvailableSites, activeSearchMode, activeSearchGroup),
                    serial);
        }

        private void startSearchWithSites(List<Cms.Site> targetSites, final int serial) {
            searchSites.clear();
            List<Cms.Site> deduped =
                    GlobalSearchScreen.deduplicateSearchSites(a.config, targetSites);
            String preferredSite = a.prefs.getString(Prefs.SELECTED_SITE, "");
            if (a.isTvDevice() && a.tvSourceCheck != null && !deduped.isEmpty()) {
                a.tvSourceCheck.loadPersistedTimings(a.prefs, a.config, a.privateMode);
                deduped =
                        a.tvSourceCheck.prioritizeSearch(
                                a.config,
                                a.privateMode,
                                a.engineEpoch,
                                GlobalSearchScreen.tierColdSearchSites(a, deduped),
                                preferredSite,
                                android.os.SystemClock.elapsedRealtime());
            }
            searchSites.addAll(deduped);
            sourceCount = searchSites.size();
            renderSearch();

            if (sourceCount == 0) {
                boolean isPan = activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
                boolean grouped =
                        !activeSearchGroup.isEmpty()
                                && !GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(
                                        activeSearchGroup);
                String scopeName =
                        grouped
                                ? TvSearchGroupStore.formatScopeLabel(
                                        TvSearchGroupStore.load(a), activeSearchGroup)
                                : "";
                statusView.setText(
                        grouped
                                ? ("当前" + scopeName + "暂无匹配此模式的可用源，可点击上方分组按钮切换范围")
                                : (isPan
                                        ? "暂无可用盘搜源，可点击「盘搜配置」添加 PanSou 或自定义盘搜接口"
                                        : formatPopupStatus(0, 0, 0, 0)));
                headerMeta.setText("0 项");
                emptyText.setText(
                        grouped
                                ? ("当前已启用搜索隔离（"
                                        + scopeName
                                        + "），分组内暂无可用站点。可点击上方分组按钮勾选站点线路或切回「全部分组」。")
                                : (isPan
                                        ? "当前没有可用的盘搜来源。点击右上角「盘搜配置」添加 PanSou 实例或开启订阅盘搜提取。"
                                        : "当前仓库没有可搜索来源，请检查订阅配置。"));
                emptyScroll.setVisibility(View.VISIBLE);
                recycler.setVisibility(View.GONE);
                retryBtn.setVisibility(View.GONE);
                return;
            }

            int threads =
                    GlobalSearchScreen.computeRuntimeSearchThreads(
                            a, a.prefs.getInt(Prefs.SEARCH_THREADS, 8), true, true);
            SearchCoordinator.configureMaxPoolThreads(16);
            SearchCoordinator.configureThreads(threads);
            long rawTimeoutMs =
                    Prefs.clampSearchTimeoutSeconds(a.prefs.getInt(Prefs.SEARCH_TIMEOUT, 20))
                            * 1000L;
            long perSourceMs =
                    activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                            ? Math.max(15_000L, rawTimeoutMs)
                            : (sourceCount >= 200
                                    ? Math.min(3500L, rawTimeoutMs)
                                    : sourceCount >= 40
                                            ? Math.min(4500L, rawTimeoutMs)
                                            : Math.min(6000L, rawTimeoutMs));
            long sessionMs =
                    SearchCoordinator.computeSessionTimeoutMs(sourceCount, perSourceMs, threads);
            final java.util.concurrent.ConcurrentHashMap<String, Long> latency =
                    new java.util.concurrent.ConcurrentHashMap<>();

            coordinator =
                    new SearchCoordinator(
                            (site, keyword) -> {
                                long started = android.os.SystemClock.elapsedRealtime();
                                try {
                                    return searchSingleSite(site, keyword);
                                } finally {
                                    latency.put(
                                            site.key,
                                            1L
                                                    + android.os.SystemClock.elapsedRealtime()
                                                    - started);
                                }
                            },
                            (site, videos, outcome) ->
                                    a.ui.post(
                                            () -> {
                                                if (!alive() || serial != searchSerial) {
                                                    return;
                                                }
                                                List<Cms.Video> retained =
                                                        videos == null
                                                                ? Collections.emptyList()
                                                                : new ArrayList<>(videos);
                                                if (!retained.isEmpty()) {
                                                    rankedResults = null;
                                                }
                                                SearchCoordinator.Outcome eff =
                                                        outcome == SearchCoordinator.Outcome.RESULT
                                                                        && retained.isEmpty()
                                                                ? SearchCoordinator.Outcome.EMPTY
                                                                : outcome;
                                                Long observedMs = latency.remove(site.key);
                                                if (a.isTvDevice() && a.tvSourceCheck != null) {
                                                    a.tvSourceCheck.recordSearchTiming(
                                                            site,
                                                            eff,
                                                            observedMs == null ? 0L : observedMs,
                                                            android.os.SystemClock
                                                                    .elapsedRealtime());
                                                    if ((finished + 1) % 15 == 0
                                                            || finished + 1 >= sourceCount) {
                                                        a.tvSourceCheck.savePersistedTimings(
                                                                a.prefs, a.config, a.privateMode);
                                                    }
                                                }
                                                results.put(
                                                        site.key,
                                                        new GlobalSearchScreen.SourceResult(
                                                                site, retained, eff, null));
                                                finished++;
                                                if (eff == SearchCoordinator.Outcome.RESULT
                                                        && !retained.isEmpty()) {
                                                    matched++;
                                                }
                                                scheduleRender(serial);
                                            }),
                            perSourceMs,
                            sessionMs,
                            24);
            coordinator.start(searchSites, query);
        }

        private List<Cms.Video> searchSingleSite(Cms.Site site, String keyword) throws Exception {
            if (Thread.currentThread().isInterrupted() || !alive()) return Collections.emptyList();
            Cms.Listing listing = TvNativeCheckClient.fetchPage(a, searchContext, site, keyword, 1);
            if (listing == null || listing.videos == null) return Collections.emptyList();
            SearchVariants.VideoMatch matcher =
                    matcherForPopupSite(keyword, activeSearchMode, site);
            List<Cms.Video> videos = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Cms.Video video : listing.videos) {
                if (matcher.test(video) && seen.add(video.id)) videos.add(video);
            }
            if (videos.size() > 1 && matcher instanceof SearchVariants.VideoRanker) {
                ((SearchVariants.VideoRanker) matcher).rank(videos, site != null ? site.name : "");
            }
            return videos;
        }

        private void scheduleRender(final int serial) {
            if (pendingRender != null) return;
            pendingRender =
                    () -> {
                        pendingRender = null;
                        if (!alive() || serial != searchSerial) return;
                        renderSearch();
                    };
            a.ui.postDelayed(pendingRender, 160L);
        }

        private void renderSearch() {
            boolean newResults = rankedResults == null;
            if (newResults) {
                rankedResults = TvSearchMatcher.sourceHits(results.values(), "");
                rankedBySite.clear();
                for (TvSearchMatcher.Hit hit : rankedResults) {
                    List<TvSearchMatcher.Hit> group = rankedBySite.get(hit.site.key);
                    if (group == null) {
                        group = new ArrayList<>();
                        rankedBySite.put(hit.site.key, group);
                    }
                    group.add(hit);
                }
            }
            if (newResults || !activeFilter.equals(renderedFilter)) renderFilters();
            renderedFilter = activeFilter;
            renderResults();
        }

        private void renderFilters() {
            if (filterRow == null) return;
            int allCount = rankedResults.size();
            String allLabel = "全部 (" + allCount + ")";
            Button allBtn = filterButtons.get("");
            if (allBtn == null) {
                allBtn = addFilterPill("", allLabel);
            } else if (!allLabel.equals(String.valueOf(allBtn.getText()))) {
                allBtn.setText(allLabel);
            }
            allBtn.setSelected(activeFilter.isEmpty());
            stylePill(allBtn, allBtn.hasFocus(), allBtn.isSelected());

            for (GlobalSearchScreen.SourceResult source : results.values()) {
                Cms.Site site = source.site;
                List<TvSearchMatcher.Hit> group = rankedBySite.get(site.key);
                if (group == null) continue;
                int count = group.size();
                String baseName =
                        site.name == null || site.name.trim().isEmpty()
                                ? site.key
                                : site.name.trim();
                if (baseName.length() > 10) baseName = baseName.substring(0, 10);
                String label = baseName + " (" + count + ")";
                Button btn = filterButtons.get(site.key);
                if (btn == null) {
                    btn = addFilterPill(site.key, label);
                } else if (!label.equals(String.valueOf(btn.getText()))) {
                    btn.setText(label);
                }
                btn.setSelected(site.key.equals(activeFilter));
                stylePill(btn, btn.hasFocus(), btn.isSelected());
            }
        }

        private Button addFilterPill(final String key, String label) {
            final Button b = new Button(a);
            b.setText(label);
            b.setTag("popup-filter:" + (key.isEmpty() ? "all" : key));
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setGravity(Gravity.CENTER);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setIncludeFontPadding(false);
            b.setStateListAnimator(null);
            b.setOutlineProvider(null);
            b.setMinWidth(a.dp(54));
            b.setMinimumWidth(a.dp(54));
            b.setMinHeight(a.dp(36));
            b.setMinimumHeight(a.dp(36));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            b.setTypeface(null, Typeface.BOLD);
            b.setPadding(a.dp(12), 0, a.dp(12), 0);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(a.dp(15));
            bg.setColor(BG_PILL);
            b.setBackground(bg);
            b.setTextColor(TEXT_PRIMARY);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            b.setOnClickListener(
                    v -> {
                        if (!alive()) return;
                        if (!key.equals(activeFilter)) {
                            activeFilter = key;
                            renderSearch();
                        }
                    });
            b.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) {
                            if (!suppressFocusTrack) userMovedFocus = true;
                            ensureFilterVisible(b);
                        }
                        stylePill(b, focused, key.equals(activeFilter));
                    });
            b.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            return focusActiveHeaderModeButton();
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (focusFirstGridCard()) return true;
                            if (retryBtn != null && retryBtn.getVisibility() == View.VISIBLE) {
                                retryBtn.requestFocus();
                                return true;
                            }
                        }
                        return false;
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(30));
            lp.rightMargin = a.dp(7);
            filterRow.addView(b, lp);
            filterButtons.put(key, b);
            return b;
        }

        private void ensureFilterVisible(final View target) {
            if (filterScroll == null || target == null) return;
            filterScroll.post(
                    () -> {
                        if (filterScroll == null) return;
                        int tx =
                                Math.max(
                                        0,
                                        target.getLeft()
                                                - (filterScroll.getWidth() - target.getWidth())
                                                        / 2);
                        filterScroll.smoothScrollTo(tx, 0);
                    });
        }

        private boolean focusActiveFilterPill() {
            Button tab = filterButtons.get(activeFilter);
            if (tab == null) tab = filterButtons.get("");
            if (tab != null && tab.isShown()) {
                tab.requestFocus();
                return true;
            }
            return false;
        }

        private boolean focusFirstGridCard() {
            if (recycler == null
                    || recycler.getVisibility() != View.VISIBLE
                    || adapter == null
                    || adapter.getItemCount() == 0) {
                return false;
            }
            RecyclerView.ViewHolder vh = recycler.findViewHolderForAdapterPosition(0);
            if (vh != null && vh.itemView != null) {
                vh.itemView.requestFocus();
                return true;
            }
            recycler.scrollToPosition(0);
            recycler.post(
                    () -> {
                        if (!alive() || recycler == null) return;
                        RecyclerView.ViewHolder delayed =
                                recycler.findViewHolderForAdapterPosition(0);
                        if (delayed != null && delayed.itemView != null) {
                            delayed.itemView.requestFocus();
                        }
                    });
            return true;
        }

        private boolean isDescendantOf(View view, View ancestor) {
            if (view == null || ancestor == null) return false;
            View cur = view;
            while (cur != null) {
                if (cur == ancestor) return true;
                if (!(cur.getParent() instanceof View)) return false;
                cur = (View) cur.getParent();
            }
            return false;
        }

        private void restoreGridFocus(
                final String targetTag, final int fallbackPos, final int serial) {
            if (!alive() || serial != searchSerial || recycler == null || adapter == null) return;
            if (recycler.findFocus() != null) return;
            int targetIdx = -1;
            if (targetTag != null && targetTag.startsWith("popup-result:")) {
                String wantedKey = targetTag.substring("popup-result:".length());
                targetIdx = adapter.indexOfStableKey(wantedKey);
            }
            if (targetIdx < 0 && fallbackPos >= 0 && adapter.getItemCount() > 0) {
                targetIdx = Math.min(fallbackPos, adapter.getItemCount() - 1);
            }
            if (targetIdx < 0) {
                if (!focusFirstGridCard()) {
                    focusActiveFilterPill();
                }
                return;
            }
            final int focusIndex = targetIdx;
            RecyclerView.ViewHolder vh = recycler.findViewHolderForAdapterPosition(focusIndex);
            if (vh != null && vh.itemView != null && vh.itemView.isFocusable()) {
                vh.itemView.requestFocus();
                return;
            }
            recycler.scrollToPosition(focusIndex);
            recycler.post(
                    () -> {
                        if (!alive() || serial != searchSerial || recycler == null) return;
                        if (recycler.findFocus() != null) return;
                        RecyclerView.ViewHolder delayed =
                                recycler.findViewHolderForAdapterPosition(focusIndex);
                        if (delayed != null && delayed.itemView != null) {
                            delayed.itemView.requestFocus();
                        } else if (!focusFirstGridCard()) {
                            focusActiveFilterPill();
                        }
                    });
        }

        private void renderResults() {
            final int serial = searchSerial;
            List<TvSearchMatcher.Hit> hits =
                    activeFilter.isEmpty() ? rankedResults : rankedBySite.get(activeFilter);
            if (hits == null) hits = Collections.emptyList();
            int allHitsCount = rankedResults.size();
            statusView.setText(formatPopupStatus(finished, sourceCount, matched, allHitsCount));
            headerMeta.setText(
                    finished < sourceCount
                            ? (allHitsCount > 0 ? allHitsCount + " 项 · 搜索中" : "搜索中…")
                            : (allHitsCount + " 项"));

            if (hits.isEmpty()) {
                View curFocus = dialog != null ? dialog.getCurrentFocus() : null;
                boolean lostGridFocus = curFocus != null && isDescendantOf(curFocus, recycler);
                recycler.setVisibility(View.GONE);
                emptyScroll.setVisibility(View.VISIBLE);
                if (finished < sourceCount) {
                    String scopeLabel =
                            activeSearchMode == PanSearchHub.MODE_PAN_SEARCH ? "盘搜" : "订阅源";
                    emptyText.setText(
                            "正在"
                                    + scopeLabel
                                    + "搜索「"
                                    + query
                                    + "」（已完成 "
                                    + finished
                                    + "/"
                                    + sourceCount
                                    + " 个来源）…");
                    retryBtn.setVisibility(View.GONE);
                } else {
                    emptyText.setText(
                            activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                                    ? ("当前盘搜来源没有返回「" + query + "」的结果。")
                                    : ("当前范围内没有片源返回「" + query + "」的结果。"));
                    retryBtn.setVisibility(View.VISIBLE);
                }
                adapter.setItems(Collections.emptyList());
                if (lostGridFocus) {
                    if (!focusActiveFilterPill() && closeBtn != null) {
                        closeBtn.requestFocus();
                    }
                }
                return;
            }

            View curFocus = dialog != null ? dialog.getCurrentFocus() : null;
            boolean focusInGrid = curFocus != null && isDescendantOf(curFocus, recycler);
            String focusedTag =
                    focusInGrid && curFocus.getTag() instanceof String
                            ? (String) curFocus.getTag()
                            : lastFocusedResultTag;
            int focusedPos =
                    focusInGrid ? recycler.getChildAdapterPosition(curFocus) : lastFocusedResultPos;
            boolean hadNoFocus = curFocus == null;

            emptyScroll.setVisibility(View.GONE);
            recycler.setVisibility(View.VISIBLE);
            adapter.setItems(hits);
            if (focusInGrid) {
                if (recycler.findFocus() == null) {
                    restoreGridFocus(focusedTag, focusedPos, serial);
                } else {
                    final String snapTag = focusedTag;
                    final int snapPos = focusedPos;
                    recycler.post(
                            () -> {
                                if (!alive() || serial != searchSerial) return;
                                View after = dialog != null ? dialog.getCurrentFocus() : null;
                                if (after == null || !after.isShown()) {
                                    restoreGridFocus(snapTag, snapPos, serial);
                                }
                            });
                }
            } else if (!initialCardFocused && !userMovedFocus) {
                initialCardFocused = true;
                recycler.post(
                        () -> {
                            if (alive() && serial == searchSerial && !userMovedFocus) {
                                suppressFocusTrack = true;
                                try {
                                    focusFirstGridCard();
                                } finally {
                                    suppressFocusTrack = false;
                                }
                            }
                        });
            } else if (hadNoFocus && userMovedFocus) {
                restoreGridFocus(focusedTag, focusedPos, serial);
            }
        }

        private void cancelInFlight() {
            if (pendingRender != null) {
                a.ui.removeCallbacks(pendingRender);
                pendingRender = null;
            }
            if (coordinator != null) {
                coordinator.close();
                coordinator = null;
            }
        }

        private void cleanup() {
            if (closed) return;
            closed = true;
            cancelInFlight();
            ImageLoader.cancelScope(a, artworkScope);
            if (recycler != null) {
                for (int i = 0; i < recycler.getChildCount(); i++) {
                    View child = recycler.getChildAt(i);
                    ImageLoader.unbindBitmapTarget(child);
                }
            }
            TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, navigatedToResult);
        }

        private final class CompactCardHolder extends RecyclerView.ViewHolder {
            final ImageView posterImg;
            final TextView sourceBadge;
            final TextView noPoster;
            final TextView titleView;
            final TextView metaView;
            final GradientDrawable cardBg;
            int bindSeq = 0;

            CompactCardHolder(
                    LinearLayout card,
                    GradientDrawable cardBg,
                    ImageView posterImg,
                    TextView sourceBadge,
                    TextView noPoster,
                    TextView titleView,
                    TextView metaView) {
                super(card);
                this.cardBg = cardBg;
                this.posterImg = posterImg;
                this.sourceBadge = sourceBadge;
                this.noPoster = noPoster;
                this.titleView = titleView;
                this.metaView = metaView;
            }

            void applyFocus(boolean focused) {
                if (focused) {
                    cardBg.setColor(0x36ffffff);
                    cardBg.setStroke(Math.max(2, a.dp(2)), TvV17Theme.FOCUS);
                    titleView.setTextColor(0xffffffff);
                    float sc = a.reduced ? 1f : cardSize.focusScale;
                    itemView.animate()
                            .scaleX(sc)
                            .scaleY(sc)
                            .setDuration(a.reduced ? 0 : 115)
                            .start();
                    if (Build.VERSION.SDK_INT >= 21) itemView.setZ(a.dp(6));
                } else {
                    cardBg.setColor(BG_CARD);
                    cardBg.setStroke(Math.max(1, a.dp(1)), 0x1effffff);
                    titleView.setTextColor(0xffe2e8f0);
                    itemView.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(a.reduced ? 0 : 115)
                            .start();
                    if (Build.VERSION.SDK_INT >= 21) itemView.setZ(0f);
                }
            }
        }

        private final class CompactResultAdapter extends RecyclerView.Adapter<CompactCardHolder> {
            List<TvSearchMatcher.Hit> items = Collections.emptyList();
            private final Map<String, Long> stableIds = new LinkedHashMap<>();
            private long nextId = 1L;

            CompactResultAdapter() {
                setHasStableIds(true);
            }

            @Override
            public long getItemId(int position) {
                if (position < 0 || position >= items.size()) return RecyclerView.NO_ID;
                String key = items.get(position).stableKey();
                Long existing = stableIds.get(key);
                if (existing != null) return existing;
                long assigned = nextId++;
                stableIds.put(key, assigned);
                return assigned;
            }

            int indexOfStableKey(String key) {
                if (key == null || key.isEmpty()) return -1;
                for (int i = 0; i < items.size(); i++) {
                    if (key.equals(items.get(i).stableKey())) return i;
                }
                return -1;
            }

            void setItems(List<TvSearchMatcher.Hit> next) {
                final List<TvSearchMatcher.Hit> oldList = items;
                final List<TvSearchMatcher.Hit> newList =
                        next == null || next.isEmpty()
                                ? Collections.emptyList()
                                : new ArrayList<>(next);
                if (oldList.isEmpty() && newList.isEmpty()) return;
                if (oldList.isEmpty()) {
                    items = newList;
                    notifyItemRangeInserted(0, newList.size());
                    return;
                }
                if (newList.isEmpty()) {
                    int prev = oldList.size();
                    items = newList;
                    notifyItemRangeRemoved(0, prev);
                    return;
                }
                DiffUtil.DiffResult diff =
                        DiffUtil.calculateDiff(
                                new DiffUtil.Callback() {
                                    @Override
                                    public int getOldListSize() {
                                        return oldList.size();
                                    }

                                    @Override
                                    public int getNewListSize() {
                                        return newList.size();
                                    }

                                    @Override
                                    public boolean areItemsTheSame(int oldPos, int newPos) {
                                        return oldList.get(oldPos)
                                                .stableKey()
                                                .equals(newList.get(newPos).stableKey());
                                    }

                                    @Override
                                    public boolean areContentsTheSame(int oldPos, int newPos) {
                                        TvSearchMatcher.Hit aHit = oldList.get(oldPos);
                                        TvSearchMatcher.Hit bHit = newList.get(newPos);
                                        return TextUtils.equals(aHit.video.title, bHit.video.title)
                                                && TextUtils.equals(
                                                        aHit.video.poster, bHit.video.poster)
                                                && TextUtils.equals(
                                                        aHit.video.remarks, bHit.video.remarks)
                                                && TextUtils.equals(
                                                        resultSourceLabel(aHit.site),
                                                        resultSourceLabel(bHit.site));
                                    }
                                },
                                true);
                items = newList;
                diff.dispatchUpdatesTo(this);
            }

            @Override
            public int getItemCount() {
                return items.size();
            }

            @Override
            public CompactCardHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                LinearLayout card = a.row();
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(cardSize.inset, cardSize.inset, cardSize.inset, cardSize.inset);
                card.setFocusable(true);
                card.setFocusableInTouchMode(true);
                card.setClickable(true);
                UiCompat.setDefaultFocusHighlightEnabled(card, false);
                GradientDrawable cardBg = new GradientDrawable();
                cardBg.setColor(BG_CARD);
                cardBg.setCornerRadius(a.dp(11));
                cardBg.setStroke(Math.max(1, a.dp(1)), 0x1effffff);
                card.setBackground(cardBg);

                FrameLayout posterFrame = new FrameLayout(a);
                GradientDrawable placeholder = new GradientDrawable();
                placeholder.setColor(0xff1b2230);
                placeholder.setCornerRadius(a.dp(8));
                posterFrame.setBackground(placeholder);
                if (Build.VERSION.SDK_INT >= 21) {
                    posterFrame.setOutlineProvider(
                            new ViewOutlineProvider() {
                                @Override
                                public void getOutline(View v, Outline outline) {
                                    outline.setRoundRect(
                                            0, 0, v.getWidth(), v.getHeight(), a.dp(8));
                                }
                            });
                    posterFrame.setClipToOutline(true);
                }

                posterFrame.setTag("popup-result-art");
                TextView noPoster = a.text("暂无海报", 9.5f, TEXT_MUTED);
                noPoster.setTag("popup-result-art-fallback");
                noPoster.setGravity(Gravity.CENTER);
                posterFrame.addView(noPoster, new FrameLayout.LayoutParams(-1, -1));
                ImageView posterImg = new ImageView(a);
                posterImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
                posterFrame.addView(posterImg, new FrameLayout.LayoutParams(-1, -1));
                card.addView(
                        posterFrame,
                        new LinearLayout.LayoutParams(cardSize.posterWidth, cardSize.posterHeight));

                LinearLayout copy = a.vertical();
                copy.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, -1, 1f);
                copyLp.leftMargin = a.dp(7);
                card.addView(copy, copyLp);

                TextView titleTv = a.text("", 13f, TEXT_PRIMARY);
                titleTv.setTag("popup-result-title");
                titleTv.setTypeface(null, Typeface.BOLD);
                titleTv.setMaxLines(2);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                titleTv.setIncludeFontPadding(false);
                copy.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));

                TextView metaTv = a.text("", 10.5f, TEXT_SECONDARY);
                metaTv.setTag("popup-result-meta");
                metaTv.setSingleLine(true);
                metaTv.setEllipsize(TextUtils.TruncateAt.END);
                metaTv.setIncludeFontPadding(false);
                LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
                metaLp.topMargin = a.dp(3);
                copy.addView(metaTv, metaLp);

                TextView sourceBadge = a.text("", 10.5f, 0xffa8d3e4);
                sourceBadge.setTag("popup-result-source");
                sourceBadge.setSingleLine(true);
                sourceBadge.setEllipsize(TextUtils.TruncateAt.END);
                sourceBadge.setIncludeFontPadding(false);
                LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(-1, -2);
                srcLp.topMargin = a.dp(2);
                copy.addView(sourceBadge, srcLp);

                card.setLayoutParams(
                        new RecyclerView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, cardSize.height));
                return new CompactCardHolder(
                        card, cardBg, posterImg, sourceBadge, noPoster, titleTv, metaTv);
            }

            @Override
            public void onBindViewHolder(final CompactCardHolder holder, int position) {
                final TvSearchMatcher.Hit hit = items.get(position);
                final Cms.Site site = hit.site;
                final Cms.Video video = hit.video;
                final int seq = ++holder.bindSeq;

                holder.itemView.setTag("popup-result:" + hit.stableKey());
                holder.sourceBadge.setText(resultSourceLabel(site));
                holder.titleView.setText(video.title == null ? "" : video.title);
                String meta = resultMeta(video);
                if (meta.isEmpty()
                        && (activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                                || PanSearchHub.isManagedSite(site))
                        && video.remarks != null
                        && !video.remarks.trim().isEmpty()) {
                    meta = video.remarks.trim();
                }
                holder.metaView.setText(meta);
                holder.metaView.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);
                ImageLoader.unbindBitmapTarget(holder.posterImg);
                Bitmap cached =
                        ImageLoader.cachedPosterBitmap(
                                a, video.poster, cardSize.posterWidth, cardSize.posterHeight);
                holder.noPoster.setVisibility(cached == null ? View.VISIBLE : View.GONE);
                holder.posterImg.setImageBitmap(cached);
                if (cached == null && video.poster != null && !video.poster.isEmpty()) {
                    ImageLoader.loadPosterBitmap(
                            a,
                            video.poster,
                            cardSize.posterWidth,
                            cardSize.posterHeight,
                            pageTicket,
                            artworkScope,
                            holder.posterImg,
                            bmp -> {
                                if (alive()
                                        && holder.bindSeq == seq
                                        && !ImageLoader.isScopeCancelled(artworkScope)) {
                                    holder.posterImg.setImageBitmap(bmp);
                                    holder.noPoster.setVisibility(
                                            bmp == null ? View.VISIBLE : View.GONE);
                                }
                            });
                }

                holder.applyFocus(holder.itemView.hasFocus());
                holder.itemView.setOnFocusChangeListener(
                        (v, focused) -> {
                            if (focused) {
                                if (!suppressFocusTrack) userMovedFocus = true;
                                Object t = v.getTag();
                                if (t instanceof String) lastFocusedResultTag = (String) t;
                                int p = holder.getBindingAdapterPosition();
                                if (p != RecyclerView.NO_POSITION) lastFocusedResultPos = p;
                            }
                            holder.applyFocus(focused);
                        });
                holder.itemView.setOnClickListener(
                        v -> {
                            if (!alive()) return;
                            navigatedToResult = true;
                            if (dialog != null) dialog.dismiss();
                            if (callback != null) {
                                callback.onSelected(site, video);
                            }
                        });
                holder.itemView.setOnKeyListener(
                        (v, keyCode, event) -> {
                            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                            int pos = holder.getBindingAdapterPosition();
                            if (pos == RecyclerView.NO_POSITION) return false;
                            int col = pos % Math.max(1, columns);
                            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && pos < columns) {
                                return focusActiveFilterPill();
                            }
                            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && col == 0) {
                                return true;
                            }
                            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                    && (col == columns - 1 || pos == items.size() - 1)) {
                                return true;
                            }
                            return false;
                        });
            }

            @Override
            public void onViewRecycled(CompactCardHolder holder) {
                super.onViewRecycled(holder);
                holder.bindSeq++;
                ImageLoader.unbindBitmapTarget(holder.posterImg);
                holder.posterImg.setImageBitmap(null);
            }
        }
    }
}
