package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Apple TV Liquid Glass dual-pane source and playback-line selector drawer.
 *
 * <p>Focusing a source on the left pane previews its lines on the right pane without triggering a
 * network reload. Pressing OK/Enter on a line card explicitly confirms and switches source/line.
 * Long-press or Menu on a line card saves it as the preferred default line.
 */
final class TvDetailSourceDrawer extends TvRemoteDialog {

    interface Callback {
        void onSelectSameSiteLine(int lineIndex);

        void onSelectCandidateAndLine(TvDetailHost.SourceCandidate candidate, int lineIndex);

        void onWarehouseSwitch();

        void onAllSourceSearch();
    }

    private final MainActivity host;
    private final Cms.Site activeSite;
    private final Cms.Video activeVideo;
    private final int activeLineIdx;
    private final String warehouseLabel;
    private final List<TvDetailHost.SourceCandidate> displayCandidates;
    private final Callback callback;

    private final LinearLayout sourceListCol;
    private final LinearLayout lineListCol;
    private final TextView rightTitleView;
    private final Button warehouseBtn;
    private final Button allSearchBtn;
    private final Button closeBtn;

    private final List<LinearLayout> sourceRows = new ArrayList<>();
    private final List<LinearLayout> lineRows = new ArrayList<>();
    private int previewIndex = 0;

    static void show(
            MainActivity a,
            View anchor,
            Cms.Site activeSite,
            Cms.Video activeVideo,
            int activeLineIdx,
            String warehouseLabel,
            List<TvDetailHost.SourceCandidate> rawCandidates,
            Callback callback) {
        if (a == null || a.isFinishing()) return;
        TvDetailSourceDrawer drawer =
                new TvDetailSourceDrawer(
                        a,
                        anchor,
                        activeSite,
                        activeVideo,
                        activeLineIdx,
                        warehouseLabel,
                        rawCandidates,
                        callback);
        drawer.show();
    }

    /** Pure-JVM helper: builds deduplicated display candidate list with active site pinned first. */
    static List<TvDetailHost.SourceCandidate> buildDisplayCandidates(
            Cms.Site activeSite,
            Cms.Video activeVideo,
            List<TvDetailHost.SourceCandidate> rawCandidates) {
        List<TvDetailHost.SourceCandidate> out = new ArrayList<>();
        java.util.Set<String> seenSiteKeys = new java.util.HashSet<>();
        String activeKey =
                activeSite != null && activeSite.key != null ? activeSite.key.trim() : "";
        boolean hasActive = false;
        if (rawCandidates != null) {
            for (TvDetailHost.SourceCandidate c : rawCandidates) {
                if (c == null || c.site == null) continue;
                String siteKey = c.site.key == null ? "" : c.site.key.trim();
                if (!siteKey.isEmpty() && !seenSiteKeys.add(siteKey)) continue;
                if (!activeKey.isEmpty() && activeKey.equals(siteKey)) {
                    Cms.Video resolved = activeVideo != null ? activeVideo : c.effectiveVideo();
                    out.add(
                            0,
                            new TvDetailHost.SourceCandidate(
                                    activeSite,
                                    c.listing != null ? c.listing : resolved,
                                    resolved,
                                    c.matchScore,
                                    c.latencyMs));
                    hasActive = true;
                } else {
                    out.add(c);
                }
            }
        }
        if (!hasActive
                && activeSite != null
                && activeVideo != null
                && !TvCuratedHome.isCuratedSite(activeSite)) {
            out.add(
                    0,
                    new TvDetailHost.SourceCandidate(
                            activeSite, activeVideo, activeVideo, 1000, 0L));
        }
        return out;
    }

    static String formatHeroTriggerLabel(
            Cms.Site site, Cms.Video video, int activeLineIdx, int matchedSourceCount) {
        String siteName =
                site != null && site.name != null && !site.name.trim().isEmpty()
                        ? site.name.trim()
                        : "切换片源";
        String lineName = "";
        if (video != null && video.lines != null && !video.lines.isEmpty()) {
            int safe = Math.max(0, Math.min(activeLineIdx, video.lines.size() - 1));
            Cms.Line ln = video.lines.get(safe);
            if (ln != null) {
                lineName = TvSeriesScraper.cleanLineDisplayName(ln.name);
            }
        }
        if (siteName.length() > 10) siteName = siteName.substring(0, 10);
        if (lineName.length() > 10) lineName = lineName.substring(0, 10);
        StringBuilder sb = new StringBuilder();
        sb.append(siteName);
        if (!lineName.isEmpty() && !lineName.equalsIgnoreCase(siteName)) {
            sb.append(" · ").append(lineName);
        }
        if (matchedSourceCount > 1) {
            sb.append(" (").append(matchedSourceCount).append("源)");
        }
        return sb.toString();
    }

    private TvDetailSourceDrawer(
            MainActivity a,
            View anchor,
            Cms.Site activeSite,
            Cms.Video activeVideo,
            int activeLineIdx,
            String warehouseLabel,
            List<TvDetailHost.SourceCandidate> rawCandidates,
            Callback callback) {
        super(a);
        this.host = a;
        this.activeSite = activeSite;
        this.activeVideo = activeVideo;
        this.activeLineIdx = Math.max(0, activeLineIdx);
        this.warehouseLabel =
                warehouseLabel == null || warehouseLabel.trim().isEmpty()
                        ? "默认片库"
                        : warehouseLabel.trim();
        this.displayCandidates = buildDisplayCandidates(activeSite, activeVideo, rawCandidates);
        this.callback = callback;

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCancelable(true);
        setCanceledOnTouchOutside(true);

        int winW = Math.max(a.dp(600), a.windowWidth());
        int winH = Math.max(a.dp(360), a.windowHeight());
        final int panelW = Math.min(a.dp(860), Math.max(a.dp(560), winW - a.dp(64)));
        final int panelH = Math.min(a.dp(500), Math.max(a.dp(340), winH - a.dp(64)));

        final LinearLayout root = a.vertical();
        root.setTag("detail-source-drawer");
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(a.dp(22), a.dp(18), a.dp(22), a.dp(18));
        root.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(20), TvGlassTier.currentTier(a)));
        FocusMotion.applyZeroShadowOutline(root);

        // Header bar
        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);

        TextView title = a.text("选择片源与播放线路", 18f, 0xfff5f5f7);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        header.addView(title, new LinearLayout.LayoutParams(-2, -2));

        TextView hint = a.text("焦点预览线路 · 按确认键才切换", 11f, 0xff9dc4ff);
        hint.setSingleLine(true);
        hint.setIncludeFontPadding(false);
        hint.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x220a84ff);
        hintBg.setCornerRadius(a.dp(999));
        hintBg.setStroke(Math.max(1, a.dp(0.8f)), 0x483898ff);
        hint.setBackground(hintBg);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-2, -2);
        hintLp.leftMargin = a.dp(12);
        header.addView(hint, hintLp);

        View spacer = new View(a);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        closeBtn = makePillButton(a, "关闭", "drawer-close", false, this::dismiss);
        TvUiIcon.attach(a, closeBtn, TvUiIcon.Kind.CLOSE, 11, 5);
        header.addView(closeBtn, new LinearLayout.LayoutParams(-2, a.dp(34)));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Subtle horizontal divider
        View hDiv = new View(a);
        hDiv.setBackgroundColor(0x20ffffff);
        LinearLayout.LayoutParams hDivLp = new LinearLayout.LayoutParams(-1, Math.max(1, a.dp(1)));
        hDivLp.topMargin = a.dp(12);
        hDivLp.bottomMargin = a.dp(12);
        root.addView(hDiv, hDivLp);

        // Dual-pane body
        LinearLayout split = a.row();
        split.setClipChildren(false);
        split.setClipToPadding(false);
        root.addView(split, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Left Pane (~38%): Warehouse + Source List + All-Source Search
        LinearLayout leftPane = a.vertical();
        leftPane.setClipChildren(false);
        leftPane.setClipToPadding(false);
        split.addView(leftPane, new LinearLayout.LayoutParams(0, -1, 0.39f));

        LinearLayout leftHeader = a.row();
        leftHeader.setGravity(Gravity.CENTER_VERTICAL);
        leftHeader.setClipChildren(false);
        leftHeader.setClipToPadding(false);
        leftHeader.setPadding(a.dp(2), a.dp(4), a.dp(4), a.dp(4));
        TextView leftTitle = a.text("片源列表 (" + displayCandidates.size() + ")", 13f, 0xc8ebebf5);
        leftTitle.setTypeface(null, Typeface.BOLD);
        leftTitle.setSingleLine(true);
        leftHeader.addView(leftTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        warehouseBtn =
                makePillButton(
                        a,
                        truncate(this.warehouseLabel, 8),
                        "drawer-warehouse-switch",
                        false,
                        () -> {
                            dismiss();
                            if (callback != null) callback.onWarehouseSwitch();
                        });
        TvUiIcon.attach(
                a, warehouseBtn, TvUiIcon.Kind.WAREHOUSE, TvUiIcon.Kind.CHEVRON_DOWN, 11, 5);
        leftHeader.addView(warehouseBtn, new LinearLayout.LayoutParams(-2, a.dp(32)));
        leftPane.addView(leftHeader, new LinearLayout.LayoutParams(-1, -2));

        final FrameLayout leftViewport =
                new FrameLayout(a) {
                    @Override
                    protected void dispatchDraw(android.graphics.Canvas c) {
                        int save = c.save();
                        c.clipRect(0, 0, getWidth(), getHeight());
                        super.dispatchDraw(c);
                        c.restoreToCount(save);
                    }
                };
        leftViewport.setTag("scroll-viewport-clip");
        leftViewport.setClipChildren(true);
        leftViewport.setClipToPadding(true);
        GradientDrawable leftWellBg = new GradientDrawable();
        leftWellBg.setColor(0x26060911);
        leftWellBg.setCornerRadius(a.dp(14));
        leftWellBg.setStroke(Math.max(1, a.dp(0.8f)), 0x1effffff);
        leftViewport.setBackground(leftWellBg);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            leftViewport.setClipToOutline(true);
        }

        ScrollView leftScroll = new ScrollView(a);
        leftScroll.setVerticalScrollBarEnabled(false);
        leftScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        leftScroll.setVerticalFadingEdgeEnabled(true);
        leftScroll.setFadingEdgeLength(a.dp(16));
        leftScroll.setClipChildren(true);
        leftScroll.setClipToPadding(true);
        sourceListCol = a.vertical();
        sourceListCol.setClipChildren(false);
        sourceListCol.setClipToPadding(false);
        sourceListCol.setPadding(a.dp(7), a.dp(7), a.dp(7), a.dp(7));
        leftScroll.addView(sourceListCol, new FrameLayout.LayoutParams(-1, -2));
        leftViewport.addView(leftScroll, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams leftScrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        leftScrollLp.topMargin = a.dp(8);
        leftPane.addView(leftViewport, leftScrollLp);

        allSearchBtn =
                makePillButton(
                        a,
                        "全源聚合搜索更多片源…",
                        "drawer-all-source-search",
                        false,
                        () -> {
                            dismiss();
                            if (callback != null) callback.onAllSourceSearch();
                        });
        TvUiIcon.attach(a, allSearchBtn, TvUiIcon.Kind.SEARCH, 13, 6);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, a.dp(38));
        searchLp.topMargin = a.dp(10);
        leftPane.addView(allSearchBtn, searchLp);

        // Vertical hairline divider
        View vDiv = new View(a);
        vDiv.setBackgroundColor(0x20ffffff);
        LinearLayout.LayoutParams vDivLp = new LinearLayout.LayoutParams(Math.max(1, a.dp(1)), -1);
        vDivLp.leftMargin = a.dp(14);
        vDivLp.rightMargin = a.dp(14);
        split.addView(vDiv, vDivLp);

        // Right Pane (~61%): Previewed source's lines with genuine spec badges & real sizes
        LinearLayout rightPane = a.vertical();
        rightPane.setClipChildren(false);
        rightPane.setClipToPadding(false);
        split.addView(rightPane, new LinearLayout.LayoutParams(0, -1, 0.61f));

        LinearLayout rightHeader = a.row();
        rightHeader.setGravity(Gravity.CENTER_VERTICAL);
        rightHeader.setClipChildren(false);
        rightHeader.setClipToPadding(false);
        rightHeader.setPadding(a.dp(2), a.dp(4), a.dp(4), a.dp(4));
        rightTitleView = a.text("播放线路", 13.5f, 0xfff5f5f7);
        rightTitleView.setTypeface(null, Typeface.BOLD);
        rightTitleView.setSingleLine(true);
        rightTitleView.setEllipsize(TextUtils.TruncateAt.END);
        rightHeader.addView(rightTitleView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView menuHint = a.text("长按 / 菜单键设默认", 11f, 0x90d0daeb);
        menuHint.setSingleLine(true);
        rightHeader.addView(menuHint, new LinearLayout.LayoutParams(-2, -2));
        rightPane.addView(rightHeader, new LinearLayout.LayoutParams(-1, -2));

        final FrameLayout rightViewport =
                new FrameLayout(a) {
                    @Override
                    protected void dispatchDraw(android.graphics.Canvas c) {
                        int save = c.save();
                        c.clipRect(0, 0, getWidth(), getHeight());
                        super.dispatchDraw(c);
                        c.restoreToCount(save);
                    }
                };
        rightViewport.setTag("scroll-viewport-clip");
        rightViewport.setClipChildren(true);
        rightViewport.setClipToPadding(true);
        GradientDrawable rightWellBg = new GradientDrawable();
        rightWellBg.setColor(0x1f060911);
        rightWellBg.setCornerRadius(a.dp(14));
        rightWellBg.setStroke(Math.max(1, a.dp(0.8f)), 0x1affffff);
        rightViewport.setBackground(rightWellBg);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            rightViewport.setClipToOutline(true);
        }

        ScrollView rightScroll = new ScrollView(a);
        rightScroll.setVerticalScrollBarEnabled(false);
        rightScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rightScroll.setVerticalFadingEdgeEnabled(true);
        rightScroll.setFadingEdgeLength(a.dp(16));
        rightScroll.setClipChildren(true);
        rightScroll.setClipToPadding(true);
        lineListCol = a.vertical();
        lineListCol.setClipChildren(false);
        lineListCol.setClipToPadding(false);
        lineListCol.setPadding(a.dp(7), a.dp(7), a.dp(7), a.dp(7));
        rightScroll.addView(lineListCol, new FrameLayout.LayoutParams(-1, -2));
        rightViewport.addView(rightScroll, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams rightScrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        rightScrollLp.topMargin = a.dp(8);
        rightPane.addView(rightViewport, rightScrollLp);

        renderSourceList();
        renderRightLines(0);
        wireFocus();

        final TvDialogFocusCoordinator.Token focusToken =
                TvDialogFocusCoordinator.captureAndRegister(a, this, anchor, null);
        setContentView(root);
        setOnDismissListener(d -> TvDialogFocusCoordinator.onDismiss(a, this, focusToken, false));

        Window w = getWindow();
        if (w != null) {
            w.getDecorView().setTag("app-dialog");
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(panelW, panelH);
            w.setGravity(Gravity.CENTER);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.34f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setAttributes(lp);
        }

        root.post(
                () -> {
                    if (!a.reduced) {
                        root.setScaleX(0.95f);
                        root.setScaleY(0.95f);
                        root.setAlpha(0f);
                        root.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .alpha(1f)
                                .setDuration(150)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                    }
                    if (!lineRows.isEmpty()) {
                        int target = Math.max(0, Math.min(this.activeLineIdx, lineRows.size() - 1));
                        lineRows.get(target).requestFocus();
                    } else if (!sourceRows.isEmpty()) {
                        sourceRows.get(0).requestFocus();
                    } else {
                        allSearchBtn.requestFocus();
                    }
                });
    }

    private void renderSourceList() {
        sourceListCol.removeAllViews();
        sourceRows.clear();
        String activeKey =
                activeSite != null && activeSite.key != null ? activeSite.key.trim() : "";

        for (int i = 0; i < displayCandidates.size(); i++) {
            final int idx = i;
            final TvDetailHost.SourceCandidate cand = displayCandidates.get(i);
            final boolean isCurrent =
                    !activeKey.isEmpty() && cand.site != null && activeKey.equals(cand.site.key);

            final LinearLayout row = host.vertical();
            row.setId(View.generateViewId());
            row.setTag("drawer-source:" + (cand.site != null ? cand.site.key : i));
            row.setFocusable(true);
            row.setFocusableInTouchMode(host.isTvDevice());
            row.setClickable(true);
            row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            UiCompat.setDefaultFocusHighlightEnabled(row, false);
            row.setPadding(host.dp(13), host.dp(10), host.dp(13), host.dp(10));

            LinearLayout top = host.row();
            top.setGravity(Gravity.CENTER_VERTICAL);
            String sName =
                    cand.site != null && cand.site.name != null && !cand.site.name.trim().isEmpty()
                            ? cand.site.name.trim()
                            : (cand.site != null ? cand.site.key : "未知源");
            TextView nameTv = host.text(sName, 14f, 0xfff5f5f7);
            nameTv.setTypeface(null, Typeface.BOLD);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

            if (isCurrent) {
                TextView curTag = host.text("使用中", 10f, 0xff7cc4ff);
                curTag.setTypeface(null, Typeface.BOLD);
                curTag.setSingleLine(true);
                curTag.setPadding(host.dp(7), host.dp(2), host.dp(7), host.dp(2));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0x2e0a84ff);
                bg.setCornerRadius(host.dp(999));
                curTag.setBackground(bg);
                top.addView(curTag, new LinearLayout.LayoutParams(-2, -2));
            }
            row.addView(top, new LinearLayout.LayoutParams(-1, -2));

            String meta = buildSourceSubtitle(cand);
            if (!meta.isEmpty()) {
                TextView subTv = host.text(meta, 11.5f, 0x9cd0daeb);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
                subLp.topMargin = host.dp(3);
                row.addView(subTv, subLp);
            }

            styleCard(row, false, isCurrent, idx == previewIndex);
            row.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused && previewIndex != idx) {
                            previewIndex = idx;
                            renderRightLines(idx);
                            refreshSourceHighlightStyles();
                            wireFocus();
                        } else {
                            styleCard(row, focused, isCurrent, idx == previewIndex);
                        }
                    });
            row.setOnClickListener(
                    v -> {
                        previewIndex = idx;
                        renderRightLines(idx);
                        wireFocus();
                        if (!lineRows.isEmpty()) {
                            lineRows.get(0).requestFocus();
                        } else {
                            dismiss();
                            if (callback != null) {
                                callback.onSelectCandidateAndLine(cand, 0);
                            }
                        }
                    });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) lp.topMargin = host.dp(7);
            sourceListCol.addView(row, lp);
            sourceRows.add(row);
        }
    }

    private void refreshSourceHighlightStyles() {
        String activeKey =
                activeSite != null && activeSite.key != null ? activeSite.key.trim() : "";
        for (int i = 0; i < sourceRows.size() && i < displayCandidates.size(); i++) {
            TvDetailHost.SourceCandidate cand = displayCandidates.get(i);
            boolean isCurrent =
                    !activeKey.isEmpty() && cand.site != null && activeKey.equals(cand.site.key);
            LinearLayout row = sourceRows.get(i);
            styleCard(row, row.hasFocus(), isCurrent, i == previewIndex);
        }
    }

    private void renderRightLines(int candidateIndex) {
        lineListCol.removeAllViews();
        lineRows.clear();
        if (displayCandidates.isEmpty()
                || candidateIndex < 0
                || candidateIndex >= displayCandidates.size()) {
            rightTitleView.setText("暂无可切换线路");
            return;
        }
        final TvDetailHost.SourceCandidate cand = displayCandidates.get(candidateIndex);
        final String siteName =
                cand.site != null && cand.site.name != null && !cand.site.name.trim().isEmpty()
                        ? cand.site.name.trim()
                        : "当前片源";
        final boolean isCurrentSite =
                activeSite != null
                        && activeSite.key != null
                        && cand.site != null
                        && activeSite.key.equals(cand.site.key);
        Cms.Video eff = cand.effectiveVideo();
        List<Cms.Line> lines = eff != null && eff.lines != null ? eff.lines : null;

        if (lines == null || lines.isEmpty()) {
            rightTitleView.setText(siteName + " · 待加载线路");
            LinearLayout loadCard = host.vertical();
            loadCard.setId(View.generateViewId());
            loadCard.setTag("drawer-load-source");
            loadCard.setFocusable(true);
            loadCard.setFocusableInTouchMode(host.isTvDevice());
            loadCard.setClickable(true);
            loadCard.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            UiCompat.setDefaultFocusHighlightEnabled(loadCard, false);
            loadCard.setPadding(host.dp(16), host.dp(16), host.dp(16), host.dp(16));

            TextView title = host.text("确认切换到「" + siteName + "」并加载线路", 14.5f, 0xfff5f5f7);
            title.setTypeface(null, Typeface.BOLD);
            TvUiIcon.attach(host, title, TvUiIcon.Kind.BOLT, 14, 6);
            loadCard.addView(title, new LinearLayout.LayoutParams(-1, -2));

            String sub = buildSourceSubtitle(cand);
            TextView note =
                    host.text(
                            sub.isEmpty() ? "该片源线路尚未拉取，按下确认键立即切换" : sub + " · 按下确认键立即加载",
                            12f,
                            0x9cd0daeb);
            LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
            noteLp.topMargin = host.dp(6);
            loadCard.addView(note, noteLp);

            styleCard(loadCard, false, false, false);
            loadCard.setOnFocusChangeListener((v, f) -> styleCard(loadCard, f, false, false));
            loadCard.setOnClickListener(
                    v -> {
                        dismiss();
                        if (callback != null) callback.onSelectCandidateAndLine(cand, 0);
                    });
            lineListCol.addView(loadCard, new LinearLayout.LayoutParams(-1, -2));
            lineRows.add(loadCard);
            return;
        }

        rightTitleView.setText(siteName + " · 共 " + lines.size() + " 条线路");
        String prefLine = host.prefs != null ? host.prefs.getString(Prefs.PREFERRED_LINE, "") : "";
        float badgeUnit = Math.max(0.60f, PlayerChrome.modernUnit(host) * 0.66f);

        for (int n = 0; n < lines.size(); n++) {
            final int lineIdx = n;
            final Cms.Line line = lines.get(n);
            if (line == null) continue;
            final boolean isActiveLine = isCurrentSite && lineIdx == activeLineIdx;
            final boolean isPreferred =
                    !prefLine.isEmpty()
                            && line.name != null
                            && prefLine.trim().equals(line.name.trim());

            final LinearLayout card = host.vertical();
            card.setId(View.generateViewId());
            card.setTag("drawer-line:" + lineIdx);
            card.setFocusable(true);
            card.setFocusableInTouchMode(host.isTvDevice());
            card.setClickable(true);
            card.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            UiCompat.setDefaultFocusHighlightEnabled(card, false);
            card.setPadding(host.dp(15), host.dp(12), host.dp(15), host.dp(12));

            // Row 1: Line Name + Status Pill
            LinearLayout top = host.row();
            top.setGravity(Gravity.CENTER_VERTICAL);
            String cleanName = TvSeriesScraper.cleanLineDisplayName(line.name);
            if (cleanName.isEmpty()) cleanName = "线路 " + (lineIdx + 1);
            TextView nameTv = host.text(cleanName, 14.5f, 0xfff5f5f7);
            nameTv.setTypeface(null, Typeface.BOLD);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            if (isPreferred) {
                TvUiIcon.attach(host, nameTv, TvUiIcon.Kind.STAR, 13, 6);
            }
            top.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView actionPill =
                    host.text(
                            isActiveLine ? "使用中" : "确认切换",
                            11f,
                            isActiveLine ? 0xff7cc4ff : 0xcce2eaf8);
            actionPill.setTypeface(null, Typeface.BOLD);
            actionPill.setSingleLine(true);
            actionPill.setPadding(host.dp(9), host.dp(3), host.dp(9), host.dp(3));
            TvUiIcon.attach(
                    host,
                    actionPill,
                    isActiveLine ? TvUiIcon.Kind.CHECK : null,
                    isActiveLine ? null : TvUiIcon.Kind.CHEVRON_RIGHT,
                    10,
                    4);
            GradientDrawable apBg = new GradientDrawable();
            apBg.setColor(isActiveLine ? 0x320a84ff : 0x1effffff);
            apBg.setCornerRadius(host.dp(999));
            apBg.setStroke(Math.max(1, host.dp(0.8f)), isActiveLine ? 0x703898ff : 0x26ffffff);
            actionPill.setBackground(apBg);
            LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(-2, -2);
            apLp.leftMargin = host.dp(10);
            top.addView(actionPill, apLp);
            card.addView(top, new LinearLayout.LayoutParams(-1, -2));

            // Row 2: Genuine Spec Badges (TvMediaBadgePacks) + Real Avg Size + Episode Count
            LinearLayout metaRow = host.row();
            metaRow.setGravity(Gravity.CENTER_VERTICAL);
            metaRow.setClipChildren(false);
            metaRow.setClipToPadding(false);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
            metaLp.topMargin = host.dp(7);

            int added = 0;
            List<MediaBadges.Badge> badges = MediaBadgeView.extractForLineOnly(host, line, null);
            if (badges != null) {
                for (int bIdx = 0; bIdx < Math.min(3, badges.size()); bIdx++) {
                    MediaBadges.Badge b = badges.get(bIdx);
                    if (b == null || b.label == null || b.label.trim().isEmpty()) continue;
                    TvSpecBadgeView bv = new TvSpecBadgeView(host, b.label.trim(), badgeUnit);
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
                    if (added > 0) bLp.leftMargin = host.dp(6);
                    metaRow.addView(bv, bLp);
                    added++;
                }
            }

            String avgSize = TvEpisodeFocusCard.extractAverageLineFileSizeLabel(line);
            if (!avgSize.isEmpty()) {
                TextView sizeTv = host.text(avgSize, 10.5f, 0xffe2eaf8);
                sizeTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                sizeTv.setSingleLine(true);
                sizeTv.setIncludeFontPadding(false);
                sizeTv.setPadding(host.dp(7), host.dp(2.5f), host.dp(7), host.dp(2.5f));
                GradientDrawable sBg = new GradientDrawable();
                sBg.setColor(0x24ffffff);
                sBg.setCornerRadius(host.dp(6));
                sizeTv.setBackground(sBg);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-2, -2);
                if (added > 0) sLp.leftMargin = host.dp(7);
                metaRow.addView(sizeTv, sLp);
                added++;
            }

            int epCount = line.episodes == null ? 0 : line.episodes.size();
            if (epCount > 0) {
                TextView cntTv = host.text("共 " + epCount + " 集", 11.5f, 0xa8d0daeb);
                cntTv.setSingleLine(true);
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-2, -2);
                if (added > 0) cLp.leftMargin = host.dp(8);
                metaRow.addView(cntTv, cLp);
                added++;
            }
            if (added > 0) {
                card.addView(metaRow, metaLp);
            }

            styleCard(card, false, isActiveLine, false);
            card.setOnFocusChangeListener((v, f) -> styleCard(card, f, isActiveLine, false));
            card.setOnClickListener(
                    v -> {
                        dismiss();
                        if (callback != null) {
                            if (isCurrentSite) {
                                callback.onSelectSameSiteLine(lineIdx);
                            } else {
                                callback.onSelectCandidateAndLine(cand, lineIdx);
                            }
                        }
                    });
            Runnable savePreferred =
                    () -> {
                        if (host.prefs != null
                                && line.name != null
                                && !line.name.trim().isEmpty()) {
                            host.prefs
                                    .edit()
                                    .putString(Prefs.PREFERRED_LINE, line.name.trim())
                                    .apply();
                            host.toast(
                                    "已将「"
                                            + TvSeriesScraper.cleanLineDisplayName(line.name)
                                            + "」设为默认优先线路");
                            renderRightLines(candidateIndex);
                            wireFocus();
                            if (lineIdx < lineRows.size()) lineRows.get(lineIdx).requestFocus();
                        }
                    };
            card.setOnLongClickListener(
                    v -> {
                        savePreferred.run();
                        return true;
                    });
            card.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() == KeyEvent.ACTION_UP
                                && keyCode == KeyEvent.KEYCODE_MENU) {
                            savePreferred.run();
                            return true;
                        }
                        return false;
                    });

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
            if (!lineRows.isEmpty()) cardLp.topMargin = host.dp(8);
            lineListCol.addView(card, cardLp);
            lineRows.add(card);
        }
    }

    private void wireFocus() {
        int firstSourceId = sourceRows.isEmpty() ? allSearchBtn.getId() : sourceRows.get(0).getId();
        int firstLineId = lineRows.isEmpty() ? closeBtn.getId() : lineRows.get(0).getId();
        int activePreviewSourceId =
                previewIndex >= 0 && previewIndex < sourceRows.size()
                        ? sourceRows.get(previewIndex).getId()
                        : firstSourceId;

        closeBtn.setNextFocusUpId(closeBtn.getId());
        closeBtn.setNextFocusRightId(closeBtn.getId());
        closeBtn.setNextFocusLeftId(warehouseBtn.getId());
        closeBtn.setNextFocusDownId(firstLineId);

        warehouseBtn.setNextFocusUpId(warehouseBtn.getId());
        warehouseBtn.setNextFocusLeftId(warehouseBtn.getId());
        warehouseBtn.setNextFocusRightId(closeBtn.getId());
        warehouseBtn.setNextFocusDownId(firstSourceId);

        for (int i = 0; i < sourceRows.size(); i++) {
            View row = sourceRows.get(i);
            row.setNextFocusLeftId(row.getId());
            row.setNextFocusRightId(firstLineId);
            row.setNextFocusUpId(i == 0 ? warehouseBtn.getId() : sourceRows.get(i - 1).getId());
            row.setNextFocusDownId(
                    i == sourceRows.size() - 1
                            ? allSearchBtn.getId()
                            : sourceRows.get(i + 1).getId());
        }

        allSearchBtn.setNextFocusLeftId(allSearchBtn.getId());
        allSearchBtn.setNextFocusRightId(firstLineId);
        allSearchBtn.setNextFocusUpId(
                sourceRows.isEmpty()
                        ? warehouseBtn.getId()
                        : sourceRows.get(sourceRows.size() - 1).getId());
        allSearchBtn.setNextFocusDownId(allSearchBtn.getId());

        for (int i = 0; i < lineRows.size(); i++) {
            View row = lineRows.get(i);
            row.setNextFocusLeftId(activePreviewSourceId);
            row.setNextFocusRightId(row.getId());
            row.setNextFocusUpId(i == 0 ? closeBtn.getId() : lineRows.get(i - 1).getId());
            row.setNextFocusDownId(
                    i == lineRows.size() - 1 ? row.getId() : lineRows.get(i + 1).getId());
        }
    }

    private void styleCard(View card, boolean focused, boolean active, boolean previewed) {
        FocusMotion.unclipAncestors(card);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(host.dp(13));
        if (focused) {
            d.setColor(0xe0253048);
            d.setStroke(Math.max(2, host.dp(2.2f)), 0xfff5f5f7);
            float scale = host.reduced ? 1f : 1.016f;
            card.animate().scaleX(scale).scaleY(scale).setDuration(host.reduced ? 0 : 120).start();
        } else if (active) {
            d.setColor(0x3a0a84ff);
            d.setStroke(Math.max(1, host.dp(1.2f)), 0x803898ff);
            card.animate().scaleX(1f).scaleY(1f).setDuration(host.reduced ? 0 : 120).start();
        } else if (previewed) {
            d.setColor(0x2cffffff);
            d.setStroke(Math.max(1, host.dp(1)), 0x48ffffff);
            card.animate().scaleX(1f).scaleY(1f).setDuration(host.reduced ? 0 : 120).start();
        } else {
            d.setColor(0x16ffffff);
            d.setStroke(Math.max(1, host.dp(1)), 0x1effffff);
            card.animate().scaleX(1f).scaleY(1f).setDuration(host.reduced ? 0 : 120).start();
        }
        card.setBackground(d);
    }

    private static Button makePillButton(
            MainActivity a, String text, String tag, boolean active, Runnable action) {
        Button b = a.button(text, tag, action);
        b.setId(View.generateViewId());
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setPadding(a.dp(13), a.dp(6), a.dp(13), a.dp(6));
        b.setSelected(active);
        DetailScreen.styleAppleShelfPill(a, b, false, active);
        b.setOnFocusChangeListener(
                (v, focused) -> DetailScreen.styleAppleShelfPill(a, b, focused, b.isSelected()));
        return b;
    }

    private static String buildSourceSubtitle(TvDetailHost.SourceCandidate cand) {
        if (cand == null) return "";
        List<String> parts = new ArrayList<>();
        if (cand.qualityTag != null && !cand.qualityTag.isEmpty()) parts.add(cand.qualityTag);
        if (cand.deliveryTag != null && !cand.deliveryTag.isEmpty()) parts.add(cand.deliveryTag);
        int epCount = cand.episodeCount();
        Cms.Video eff = cand.effectiveVideo();
        int lineCount = eff != null && eff.lines != null ? eff.lines.size() : 0;
        if (cand.detailLoading) {
            parts.add("加载中…");
        } else {
            if (lineCount > 0) parts.add(lineCount + "条线路");
            if (epCount > 0) parts.add(epCount + "集");
        }
        if (cand.latencyMs > 0) parts.add(cand.latencyMs + "ms");
        return TextUtils.join(" · ", parts);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }
}
