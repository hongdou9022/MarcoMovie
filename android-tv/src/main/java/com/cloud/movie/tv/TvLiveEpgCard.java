package com.cloud.movie.tv;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;
import java.util.List;

/** Shared read-only current and upcoming programme content. Actions belong to the host. */
final class TvLiveEpgCard extends LinearLayout {
    enum Mode {
        GUIDE,
        DRAWER,
        BANNER
    }

    private final MainActivity a;
    private final Mode mode;
    private final ImageView logo;
    private final TextView monogram;
    private final TextView header;
    private final TextView number;
    private final TextView meta;
    private final View metaRow;
    private final SpecFlowLayout specRow;
    private final TextView nowHeading;
    private final TextView nowTitle;
    private final TvLiveProgressView progress;
    private final TextView nextHeading;
    private final TextView[] next;
    private String boundLogo;
    private List<String> boundSpecs = Collections.emptyList();

    TvLiveEpgCard(MainActivity a, Mode mode) {
        super(a);
        this.a = a;
        this.mode = mode;
        setOrientation(VERTICAL);
        setGravity(Gravity.TOP);
        boolean overVideo = mode != Mode.GUIDE;

        FrameLayout logoBox = new FrameLayout(a);
        boolean guide = mode == Mode.GUIDE;
        boolean compact = guide && a.windowHeight() < a.dp(505);
        LinearLayout identity = a.row();
        identity.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout captions = guide ? a.vertical() : this;
        int logoWidth = guide ? 56 : 48;
        if (guide) {
            logoBox.setBackground(TvLiveStyle.badge(a, TvLiveStyle.ROW_SELECTED));
            logoBox.setClipToOutline(true);
        }
        monogram = label(TvLiveStyle.T_SUB, TvLiveStyle.TEXT, overVideo);
        monogram.setGravity(Gravity.CENTER);
        monogram.setTypeface(null, Typeface.BOLD);
        monogram.setBackground(TvLiveStyle.badge(a, TvLiveStyle.RAIL));
        logoBox.addView(monogram, new FrameLayout.LayoutParams(-1, -1));
        logo = new ImageView(a);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        logoBox.addView(logo, new FrameLayout.LayoutParams(-1, -1));
        if (mode != Mode.BANNER) {
            LayoutParams lp = new LayoutParams(a.dp(logoWidth), a.dp(logoWidth * 3 / 4));
            if (guide) {
                lp.rightMargin = a.dp(12);
                identity.addView(logoBox, lp);
                identity.addView(captions, new LayoutParams(0, -2, 1f));
                addView(identity, new LayoutParams(-1, -2));
            } else {
                lp.bottomMargin = a.dp(TvLiveStyle.GRID);
                addView(logoBox, lp);
            }
        }

        LinearLayout channelHeader = a.row();
        channelHeader.setGravity(Gravity.CENTER_VERTICAL);
        number = label(TvLiveStyle.T_BODY, TvLiveStyle.MUTED, overVideo);
        number.setTypeface(Typeface.MONOSPACE);
        LayoutParams numberParams = new LayoutParams(-2, -2);
        numberParams.rightMargin = a.dp(8);
        channelHeader.addView(number, numberParams);
        header = label(guide ? TvLiveStyle.T_H2 : TvLiveStyle.T_H1, TvLiveStyle.TEXT, overVideo);
        header.setTypeface(null, Typeface.BOLD);
        channelHeader.addView(header, new LayoutParams(0, -2, 1f));
        if (mode != Mode.BANNER) captions.addView(channelHeader, new LayoutParams(-1, -2));

        LinearLayout live = a.row();
        live.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(a);
        dot.setBackground(TvLiveStyle.rounded(a, TvLiveStyle.LIVE, 4));
        LayoutParams dotParams = new LayoutParams(a.dp(8), a.dp(8));
        dotParams.rightMargin = a.dp(TvLiveStyle.GRID);
        live.addView(dot, dotParams);
        meta = label(TvLiveStyle.T_CAP, TvLiveStyle.MUTED, overVideo);
        live.addView(meta, new LayoutParams(0, -2, 1f));
        metaRow = live;
        if (mode != Mode.BANNER) captions.addView(metaRow, rowParams(4));
        specRow = new SpecFlowLayout(a, a.dp(6), a.dp(4));
        specRow.setTag("live-epg-card-specs");
        specRow.setVisibility(GONE);
        if (mode != Mode.BANNER) addView(specRow, rowParams(guide ? 10 : 6));
        nowHeading = label(TvLiveStyle.T_CAP, TvLiveStyle.MUTED, overVideo);
        if (guide) nowHeading.setTextColor(TvLiveStyle.LIVE);
        addView(nowHeading, rowParams(mode == Mode.BANNER ? 0 : guide && !compact ? 20 : 12));
        nowTitle = label(TvLiveStyle.T_H2, TvLiveStyle.TEXT, overVideo);
        if (guide) {
            nowTitle.setTypeface(null, Typeface.BOLD);
            nowTitle.setSingleLine(false);
            nowTitle.setMaxLines(compact ? 1 : 2);
        }
        addView(nowTitle, rowParams(guide ? 4 : 2));
        progress = new TvLiveProgressView(a);
        LayoutParams progressParams = new LayoutParams(-1, a.dp(guide ? 4 : 2));
        progressParams.topMargin = a.dp(guide ? 8 : 4);
        addView(progress, progressParams);

        nextHeading = label(TvLiveStyle.T_CAP, TvLiveStyle.MUTED, overVideo);
        nextHeading.setText("接下来");
        addView(nextHeading, rowParams(mode == Mode.BANNER ? 4 : 12));
        next = new TextView[mode == Mode.BANNER || compact ? 1 : 3];
        for (int i = 0; i < next.length; i++) {
            next[i] = label(TvLiveStyle.T_SUB, TvLiveStyle.TEXT, overVideo);
            addView(next[i], rowParams(guide ? 6 : 3));
        }
        bind(null);
    }

    private TextView label(float size, int color, boolean overVideo) {
        TextView text = a.text("", size, color);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        if (overVideo) TvLiveStyle.videoShadow(a, text);
        return text;
    }

    private LayoutParams rowParams(int top) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = a.dp(top);
        return lp;
    }

    void bind(ChannelVm vm) {
        boolean empty = vm == null;
        if (mode != Mode.BANNER) {
            number.setText(empty ? "" : vm.numberLabel);
            number.setVisibility(empty || vm.numberLabel.isEmpty() ? GONE : VISIBLE);
            header.setText(empty ? "选择频道" : vm.name);
            meta.setText(empty ? "" : vm.browseMeta());
            metaRow.setVisibility(empty || vm.lineCount == 0 ? GONE : VISIBLE);
            bindSpecs(empty ? Collections.emptyList() : vm.specTags);
            TvLiveStyle.bindMonogram(monogram, empty ? "" : vm.name);
            String image = empty ? "" : vm.logo;
            if (!image.equals(boundLogo)) {
                boundLogo = image;
                TvLiveChannelDrawer.bindChannelLogo(a, logo, monogram, image);
            }
        }
        String range = empty ? "" : vm.nowRange;
        nowHeading.setText(range.isEmpty() ? "正在播出" : "正在播出 · " + range);
        boolean missing = empty || vm.nowTitle.isEmpty();
        String placeholder =
                empty || a.liveSession == null ? "暂无节目单" : a.liveSession.missingProgramme();
        nowTitle.setText(missing ? placeholder : vm.nowTitle);
        if (mode == Mode.GUIDE) {
            nowHeading.setVisibility(missing ? GONE : VISIBLE);
            nowTitle.setTextColor(missing ? TvLiveStyle.MUTED : TvLiveStyle.TEXT);
            ((LayoutParams) nowTitle.getLayoutParams()).topMargin = a.dp(missing ? 16 : 4);
        }
        progress.bind(empty ? 0 : vm.progress, !empty && vm.hasProgress);
        int count = empty ? 0 : Math.min(next.length, vm.upcoming.size());
        nextHeading.setVisibility(count == 0 ? GONE : VISIBLE);
        for (int i = 0; i < next.length; i++) {
            next[i].setText(i < count ? vm.upcoming.get(i) : "");
            next[i].setVisibility(i < count ? VISIBLE : GONE);
        }
    }

    void releaseLogo() {
        ImageLoader.unbindBitmapTarget(a, logo);
        logo.setImageDrawable(null);
        boundLogo = null;
    }

    private void bindSpecs(List<String> specs) {
        List<String> nextSpecs = specs == null ? Collections.emptyList() : specs;
        if (nextSpecs.equals(boundSpecs)) return;
        boundSpecs = nextSpecs;
        specRow.removeAllViews();
        if (nextSpecs.isEmpty()) {
            specRow.setVisibility(GONE);
            return;
        }
        boolean overVideo = mode != Mode.GUIDE;
        int hPad = a.dp(7);
        int vPad = a.dp(2);
        for (String tag : nextSpecs) {
            if (tag == null || tag.isEmpty()) continue;
            boolean scanTag = "隔行".equals(tag) || "逐行".equals(tag);
            int textColor = scanTag ? TvLiveStyle.CATCHUP : TvLiveStyle.TEXT;
            int bgColor = scanTag ? 0x267dd3fc : TvLiveStyle.ROW_SELECTED;
            TextView pill = label(TvLiveStyle.T_CAP, textColor, overVideo);
            pill.setTypeface(null, Typeface.BOLD);
            pill.setText(tag);
            pill.setPadding(hPad, vPad, hPad, vPad);
            pill.setBackground(TvLiveStyle.badge(a, bgColor));
            specRow.addView(pill, new ViewGroup.LayoutParams(-2, -2));
        }
        specRow.setVisibility(specRow.getChildCount() > 0 ? VISIBLE : GONE);
    }

    /** Left-aligned multi-row flow container for channel resolution & interlace tags. */
    private static final class SpecFlowLayout extends ViewGroup {
        private final int hGap;
        private final int vGap;

        SpecFlowLayout(MainActivity a, int hGap, int vGap) {
            super(a);
            this.hGap = hGap;
            this.vGap = vGap;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxWidth = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int avail =
                    widthMode == MeasureSpec.UNSPECIFIED
                            ? Integer.MAX_VALUE
                            : Math.max(0, maxWidth);
            int x = 0;
            int y = 0;
            int rowH = 0;
            int usedW = 0;
            int childSpec = MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST);
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                child.measure(childSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > avail) {
                    y += rowH + vGap;
                    x = 0;
                    rowH = 0;
                }
                x += cw;
                usedW = Math.max(usedW, x);
                x += hGap;
                rowH = Math.max(rowH, ch);
            }
            int totalH = rowH > 0 ? y + rowH : 0;
            int finalW = widthMode == MeasureSpec.EXACTLY ? maxWidth : Math.min(maxWidth, usedW);
            setMeasuredDimension(finalW, resolveSize(totalH, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int avail = Math.max(0, r - l);
            int x = 0;
            int y = 0;
            int rowH = 0;
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > avail) {
                    y += rowH + vGap;
                    x = 0;
                    rowH = 0;
                }
                child.layout(x, y, Math.min(avail, x + cw), y + ch);
                x += cw + hGap;
                rowH = Math.max(rowH, ch);
            }
        }
    }
}
