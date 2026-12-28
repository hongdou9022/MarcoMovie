package com.cloud.movie.tv;

import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.cloud.movie.schedule.SeriesSchedule;
import com.cloud.movie.schedule.SeriesSchedule.Entry;

/** Remote-first account schedule. Fetching and episode counts stay on this TV. */
final class TvSeriesPage {
    private final MainActivity a;
    private final TvSeries series;
    private final LinearLayout list;
    private final TextView status;
    private int filter;

    TvSeriesPage(MainActivity a) {
        this.a = a;
        series = new TvSeries(a);
        list = a.vertical();
        status = a.text("", 14, TvV17Theme.MUTED);
    }

    void show() {
        a.renderPage("我的追剧", "按确定播放，向右管理排期");
        if (a.privateMode) {
            a.paragraph("退出隐私空间后可查看追剧");
            return;
        }
        LinearLayout bar = a.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Button day = a.button("全部排期", "series-day", () -> {});
        day.setOnClickListener(
                v -> {
                    String[] labels = {"全部排期", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
                    new AppDialog.Builder(a)
                            .setTitle("每周排期")
                            .setItems(
                                    labels,
                                    (dialog, n) -> {
                                        filter = n;
                                        day.setText(labels[n]);
                                        draw();
                                    })
                            .show();
                });
        bar.addView(day);
        Button check = a.button("检查更新", "series-refresh", () -> series.refresh(true, this::draw));
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
        space.leftMargin = a.dp(12);
        bar.addView(check, space);
        status.setPadding(a.dp(16), 0, 0, 0);
        bar.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        a.body.addView(bar);
        a.gap(a.body, 12);
        a.body.addView(list, new LinearLayout.LayoutParams(-1, -2));
        list.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    public void onViewAttachedToWindow(View v) {}

                    public void onViewDetachedFromWindow(View v) {
                        series.cancel();
                    }
                });
        day.requestFocus();
        series.refresh(false, this::draw);
    }

    private void draw() {
        if (!series.valid()) return;
        View focus = a.getCurrentFocus();
        Object restore = focus == null ? null : focus.getTag();
        list.removeAllViews();
        status.setText(series.state());
        for (Entry entry : series.store.list()) {
            if (!entry.on(filter)) continue;
            String label =
                    entry.title + "     " + entry.when() + "    ·    " + series.status(entry);
            String id = "series-" + entry.title;
            Button open = a.button(label, id, () -> series.open(entry));
            open.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
            open.setOnLongClickListener(
                    v -> {
                        edit(a, series, entry, null, null, this::draw);
                        return true;
                    });
            LinearLayout row = a.row();
            row.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
            String editId = "edit-" + id;
            Button manage =
                    a.button("管理", editId, () -> edit(a, series, entry, null, null, this::draw));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(88), -2);
            lp.leftMargin = a.dp(8);
            row.addView(manage, lp);
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
            a.gap(list, 8);
            if (id.equals(restore)) open.requestFocus();
            if (editId.equals(restore)) manage.requestFocus();
        }
        if (list.getChildCount() == 0)
            list.addView(
                    a.text(filter == 0 ? "播放剧集时，在「更多」里选择「加入追剧」" : "当天暂无排期", 16, TvV17Theme.MUTED));
    }

    static void edit(
            MainActivity a,
            TvSeries series,
            Entry entry,
            Cms.Site site,
            Cms.Video video,
            Runnable redraw) {
        if (!series.valid()) return;
        String title = video != null ? video.title : entry.title;
        LinearLayout panel = a.vertical();
        TextView summary = a.text("选择每周更新日，可多选。留空则只加入片单。", 14, TvV17Theme.MUTED);
        panel.addView(summary);
        int[] mask = {entry == null ? 0 : entry.days};
        for (int start = 0; start < 7; start += 4) {
            LinearLayout row = a.row();
            for (int i = start; i < Math.min(start + 4, 7); i++) {
                int day = i;
                int bit = 1 << day;
                Button b = a.button("", "schedule-day-" + day, () -> {});
                Runnable render =
                        () -> {
                            boolean selected = (mask[0] & bit) != 0;
                            b.setSelected(selected);
                            b.setText((selected ? "✓ " : "") + SeriesSchedule.DAYS[day]);
                        };
                render.run();
                b.setOnClickListener(
                        v -> {
                            mask[0] ^= bit;
                            render.run();
                        });
                row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
            }
            if (start == 4) row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
            panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .setTitle(title)
                        .setView(panel)
                        .setPositiveButton(
                                entry == null ? "加入追剧" : "保存排期",
                                (d, w) -> {
                                    if (series.save(entry, title, mask[0], site, video))
                                        redraw.run();
                                })
                        .setNegativeButton("返回", null);
        if (entry != null)
            builder.setNeutralButton(
                    "取消追剧",
                    (d, w) -> {
                        series.remove(entry);
                        redraw.run();
                    });
        builder.show();
    }
}
