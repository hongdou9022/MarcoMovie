package com.cloud.movie.tv;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Side sheet for landscape VOD. Holds a single page even for very long series. */
final class WatchEpisodePanel extends Dialog {
    private static final int PAGE = 50;
    private final MainActivity a;
    private final PlaybackControls controls;
    private final Cms.Line line;
    private final boolean tv;
    private final int count, current, bg, ink = 0xfff2f5fc;
    private final float unit;
    private boolean reverse;
    private int page;
    private LinearLayout grid;
    private TextView sort, range, selection, focus;
    private ScrollView scroll;

    static void open(PlaybackControls controls, Cms.Line line, int current, Runnable restore) {
        MainActivity a = controls.a;
        if (line == null
                || line.episodes.isEmpty()
                || a.isFinishing()
                || a.isDestroyed()
                || a.playbackControls != controls) return;
        if (controls.activeDialog != null) controls.activeDialog.dismiss();
        if (controls.skipCountdownPill != null) controls.skipCountdownPill.dismissSilently();
        if (a.touchPlayerGesture != null) a.touchPlayerGesture.onDialogOpened();
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        controls.hideButtonTooltip(true);
        WatchEpisodePanel panel = new WatchEpisodePanel(controls, line, current);
        controls.dialogOpen = true;
        controls.activeDialog = panel;
        panel.setOnDismissListener(
                dialog -> {
                    if (controls.activeDialog != panel) return;
                    controls.activeDialog = null;
                    controls.dialogOpen = false;
                    if (a.playbackControls == controls && !a.isFinishing() && !a.isDestroyed()) {
                        if (restore != null) restore.run();
                        a.scheduleHide();
                    }
                });
        panel.getWindow().getDecorView().setTag("app-dialog");
        panel.show();
        panel.present();
    }

    private WatchEpisodePanel(PlaybackControls controls, Cms.Line line, int current) {
        super(controls.a, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        this.a = controls.a;
        this.line = line;
        this.controls = controls;
        tv = a.isTvDevice();
        this.count = line.episodes.size();
        this.current = current;
        unit =
                tv
                        ? Math.min(a.windowWidth() / 960f, a.windowHeight() / 540f)
                        : a.getResources().getDisplayMetrics().density;
        bg = tv ? 0xff1b2230 : 0xff171a23;
        reverse = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
        page = EpisodeSelection.pageFor(Math.max(0, current), count, reverse);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCancelable(true);
        setOwnerActivity(a);
    }

    /** One bounded side-sheet page. Focus, playback and tags all use the same source index. */
    static final class Page {
        final int[] indices;
        final String[] labels;
        final int columns;

        Page(Cms.Video video, Cms.Line line, int page, boolean reverse) {
            int total = line.episodes.size();
            int start = EpisodeSelection.boundPage(page, total) * PAGE;
            int size = Math.min(PAGE, total - start);
            indices = new int[size];
            labels = new String[size];
            int cols = 5;
            for (int offset = 0; offset < size; offset++) {
                int index = reverse ? total - 1 - start - offset : start + offset;
                indices[offset] = index;
                String name = WatchSpecs.clean(line.episodes.get(index).name);
                if (TvSeriesScraper.namedIssue(video, name)) {
                    labels[offset] = name;
                    // The TV side sheet has 318 layout units after padding.
                    cols = Math.min(cols, name.length() > 14 ? 1 : 2);
                } else {
                    String number = name.replaceFirst("^(?:第\\s*)?0*(\\d+)(?:\\s*[集话期])?$", "$1");
                    labels[offset] =
                            number.isEmpty() || number.length() > 4
                                    ? Integer.toString(index + 1)
                                    : number;
                }
            }
            columns = cols;
        }
    }

    private int px(float value) {
        return Math.max(1, Math.round(value * unit));
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private GradientDrawable tile(int color) {
        GradientDrawable border = new GradientDrawable();
        border.setColor(color);
        border.setCornerRadius(px(9));
        return border;
    }

    private TextView text(String label, int size, int shade, boolean strong) {
        TextView v = new TextView(a);
        v.setText(label);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        v.setTextColor(shade);
        v.setSingleLine(true);
        v.setIncludeFontPadding(false);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setTypeface(Typeface.create("sans-serif", strong ? Typeface.BOLD : Typeface.NORMAL));
        return v;
    }

    private void active(TextView v, boolean selected, boolean cell, boolean focused) {
        v.setBackground(
                tile(
                        focused
                                ? Color.WHITE
                                : selected
                                        ? 0xff15375a
                                        : cell
                                                ? (tv ? 0xff252e3e : 0xff232733)
                                                : Color.TRANSPARENT));
        v.setTextColor(focused ? 0xff101520 : selected ? 0xff53adff : cell ? ink : 0xffb8c3d5);
    }

    private TextView action(String name, boolean selected, boolean cell, Runnable trigger) {
        TextView v = text(name, cell ? 15 : 14, ink, selected);
        v.setId(View.generateViewId());
        v.setGravity(Gravity.CENTER);
        v.setFocusable(true);
        v.setOnClickListener(view -> trigger.run());
        v.setOnFocusChangeListener((view, on) -> active(v, selected, cell, on));
        active(v, selected, cell, false);
        return v;
    }

    private void present() {
        Window window = getWindow();
        if (window == null) {
            dismiss();
            return;
        }
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.getDecorView()
                .setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(0x50000000);
        root.setOnClickListener(view -> dismiss());
        LinearLayout sheet = a.vertical();
        sheet.setTag("watch-episodes-sheet");
        sheet.setGravity(Gravity.CENTER_VERTICAL);
        sheet.setClickable(true);
        GradientDrawable surface = tile(bg);
        float corner = px(17);
        surface.setCornerRadii(new float[] {corner, corner, 0, 0, 0, 0, corner, corner});
        sheet.setBackground(surface);
        sheet.setPadding(px(18), px(12), px(18), px(12));
        int panel =
                tv
                        ? px(354)
                        : Math.min(
                                Math.round(a.windowWidth() * .86f),
                                Math.max(
                                        px(324),
                                        Math.min(px(430), Math.round(a.windowWidth() * .37f))));
        root.addView(sheet, new FrameLayout.LayoutParams(panel, -1, Gravity.RIGHT));
        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text("选集", 18, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = action("×", false, true, this::dismiss);
        close.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(21));
        close.setContentDescription("关闭选集");
        header.addView(close, lp(px(38), px(38)));
        sheet.addView(header, lp(-1, px(44)));
        LinearLayout meta = a.row();
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.addView(
                text("共 " + count + " 集", 14, 0xffaeb8c9, false),
                new LinearLayout.LayoutParams(0, -2, 1));
        sort =
                action(
                        "",
                        false,
                        false,
                        () -> {
                            reverse = !reverse;
                            page = EpisodeSelection.pageFor(Math.max(0, current), count, reverse);
                            render(true);
                        });
        sort.setTag("watch-episode-sort");
        meta.addView(sort, lp(px(75), px(40)));
        sheet.addView(meta, lp(-1, px(42)));
        if (count > PAGE) {
            LinearLayout groups = a.row();
            groups.setGravity(Gravity.CENTER_VERTICAL);
            groups.addView(action("上一组", false, true, () -> change(-1)), lp(px(78), px(36)));
            range = text("", 13, 0xffb1bccd, false);
            range.setGravity(Gravity.CENTER);
            groups.addView(range, new LinearLayout.LayoutParams(0, -2, 1));
            groups.addView(action("下一组", false, true, () -> change(1)), lp(px(78), px(36)));
            sheet.addView(groups, lp(-1, px(46)));
        }
        grid = a.vertical();
        grid.setPadding(0, px(4), 0, 0);
        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        sheet.addView(scroll, lp(-1, -2));
        setContentView(root);
        window.setLayout(-1, -1);
        render(false);
    }

    private void change(int delta) {
        int groups = (count + PAGE - 1) / PAGE;
        page = (page + delta + groups) % groups;
        render(false);
    }

    private void choose(int index) {
        if (a.playbackControls != controls
                || a.activeLine != line
                || index < 0
                || index >= line.episodes.size()) {
            dismiss();
            return;
        }
        dismiss();
        if (index == current) return;
        PlaybackControls.markSleepTimerInPlaceSwitch();
        a.changeEpisode(controls.site, controls.video, line, line.episodes.get(index), 0);
    }

    private void render(boolean sorted) {
        sort.setText(reverse ? "⇅  倒序" : "⇅  正序");
        Page visible = new Page(controls.video, line, page, reverse);
        int end = visible.indices.length;
        if (range != null && end > 0)
            range.setText((visible.indices[0] + 1) + "–" + (visible.indices[end - 1] + 1));
        grid.removeAllViews();
        scroll.scrollTo(0, 0);
        selection = null;
        int cols = visible.columns;
        List<TextView> cells = new ArrayList<>();
        for (int r = 0; r < end; r += cols) {
            LinearLayout row = new WatchEpisodeRow(a, cols);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, px(tv ? 40 : 44), 1);
                if (c > 0) p.leftMargin = px(7);
                int offset = r + c;
                if (offset >= end) {
                    row.addView(new View(a), p);
                    continue;
                }
                int index = visible.indices[offset];
                Cms.Episode episode = line.episodes.get(index);
                String name = WatchSpecs.clean(episode.name);
                boolean playing = index == current;
                TextView item =
                        action(
                                (playing ? "▸ " : "") + visible.labels[offset],
                                playing,
                                true,
                                () -> choose(index));
                if (cols < 5) {
                    item.setSingleLine(false);
                    item.setMaxLines(3);
                    item.setPadding(px(7), px(6), px(7), px(6));
                    item.setMinimumHeight(p.height);
                    p.height = -2;
                }
                item.setTag("watch-panel-episode-" + index);
                item.setContentDescription(
                        (playing ? "正在播放 " : "")
                                + (name.isEmpty() ? "第 " + (index + 1) + " 集" : name));
                if (playing) selection = item;
                row.addView(item, p);
                cells.add(item);
            }
            LinearLayout.LayoutParams gap = lp(-1, -2);
            gap.bottomMargin = px(7);
            grid.addView(row, gap);
        }
        for (int i = 0; i < cells.size(); i++) {
            TextView v = cells.get(i);
            if (i % cols != 0) v.setNextFocusLeftId(cells.get(i - 1).getId());
            if (i % cols != cols - 1 && i + 1 < cells.size())
                v.setNextFocusRightId(cells.get(i + 1).getId());
            if (i >= cols) v.setNextFocusUpId(cells.get(i - cols).getId());
            else if (range == null) v.setNextFocusUpId(sort.getId());
            if (i + cols < cells.size()) v.setNextFocusDownId(cells.get(i + cols).getId());
        }
        if (cells.isEmpty()) return;
        focus = selection != null ? selection : cells.get(0);
        if (range == null) sort.setNextFocusDownId(focus.getId());
        scroll.post(
                () -> {
                    if (!isShowing() || focus.getParent() == null) return;
                    if (tv) {
                        if (sorted) sort.requestFocus();
                        else if (!focus.requestFocus()) focus.requestFocusFromTouch();
                    }
                    View row = (View) focus.getParent();
                    scroll.scrollTo(
                            0,
                            Math.max(0, row.getTop() - (scroll.getHeight() - row.getHeight()) / 2));
                });
    }
}
