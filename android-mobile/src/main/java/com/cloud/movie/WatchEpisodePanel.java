package com.cloud.movie;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Player bottom sheet for landscape VOD. Holds a single page even for very long series. */
final class WatchEpisodePanel {
    private MobileBottomSheet.SheetHandle handle;
    private static final int PAGE = 50;
    private final MainActivity a;
    private final PlaybackControls controls;
    private final Cms.Line line;
    private final boolean tv;
    private final int count, current, ink = 0xfff2f5fc;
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
        panel.handle =
                MobileBottomSheet.showPlayerHandle(a, "选集", panel.content(), false, null, false);
        Dialog window = panel.handle.dialog();
        if (window == null) return;
        controls.dialogOpen = true;
        controls.activeDialog = window;
        window.setOnDismissListener(
                dialog -> {
                    if (controls.activeDialog != window) return;
                    controls.activeDialog = null;
                    controls.dialogOpen = false;
                    if (a.playbackControls == controls && !a.isFinishing() && !a.isDestroyed()) {
                        if (restore != null) restore.run();
                        a.scheduleHide();
                    }
                });
        panel.render(false);
    }

    private WatchEpisodePanel(PlaybackControls controls, Cms.Line line, int current) {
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
        reverse = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
        page = displayIndex(Math.max(0, current)) / PAGE;
    }

    private int displayIndex(int i) {
        return reverse ? count - 1 - i : i;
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
        v.setOnClickListener(
                view -> {
                    if (handle != null
                            && handle.isActive()
                            && controls.activeDialog == handle.dialog()) {
                        trigger.run();
                    }
                });
        v.setOnFocusChangeListener((view, on) -> active(v, selected, cell, on));
        active(v, selected, cell, false);
        return v;
    }

    private LinearLayout content() {
        LinearLayout sheet = a.vertical();
        sheet.setTag("watch-episodes-sheet");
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
                            page = displayIndex(Math.max(0, current)) / PAGE;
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
            // Leave vertical room for episodes on short landscape phones.
            if (a.windowWidth() >= px(540)) {
                meta.addView(groups, lp(px(296), px(40)));
            } else {
                sheet.addView(groups, lp(-1, px(46)));
            }
        }
        grid = a.vertical();
        grid.setPadding(0, px(4), 0, 0);
        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        sheet.addView(scroll, lp(-1, -2));
        return sheet;
    }

    private void change(int delta) {
        int groups = (count + PAGE - 1) / PAGE;
        page = (page + delta + groups) % groups;
        render(false);
    }

    private void choose(int index) {
        if (!handle.isActive() || controls.activeDialog != handle.dialog()) return;
        if (a.playbackControls != controls
                || a.activeLine != line
                || index < 0
                || index >= line.episodes.size()) {
            handle.dismiss();
            return;
        }
        handle.dismiss();
        if (index == current) return;
        PlaybackControls.markSleepTimerInPlaceSwitch();
        a.changeEpisode(controls.site, controls.video, line, line.episodes.get(index), 0);
    }

    private void render(boolean sorted) {
        sort.setText(reverse ? "⇅  倒序" : "⇅  正序");
        int start = page * PAGE, end = Math.min(count, start + PAGE);
        if (range != null)
            range.setText((displayIndex(start) + 1) + "–" + (displayIndex(end - 1) + 1));
        grid.removeAllViews();
        scroll.scrollTo(0, 0);
        selection = null;
        int cols =
                MobileEpisodeLabel.columns(
                        controls.video,
                        line,
                        start,
                        end,
                        reverse,
                        5,
                        Math.min(480, Math.round(a.windowWidth() / unit) - 36));
        List<TextView> cells = new ArrayList<>();
        for (int r = start; r < end; r += cols) {
            LinearLayout row = new WatchEpisodeRow(a, cols);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, px(tv ? 40 : 44), 1);
                if (c > 0) p.leftMargin = px(7);
                int offset = r + c;
                if (offset >= end) {
                    row.addView(new View(a), p);
                    continue;
                }
                int index = displayIndex(offset);
                Cms.Episode episode = line.episodes.get(index);
                String name = WatchSpecs.clean(episode.name);
                String label = MobileEpisodeLabel.cell(controls.video, name, index, 4);
                boolean playing = index == current;
                TextView item =
                        action((playing ? "▸ " : "") + label, playing, true, () -> choose(index));
                if (cols < 5) {
                    WatchEpisodeRow.wrapLabel(item, px(7), p.height);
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
                    if (!handle.isActive()
                            || controls.activeDialog != handle.dialog()
                            || focus.getParent() == null) return;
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
