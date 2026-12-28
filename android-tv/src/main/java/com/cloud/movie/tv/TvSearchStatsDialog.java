package com.cloud.movie.tv;

import android.content.DialogInterface;
import java.util.ArrayList;
import java.util.List;

/** Bounded choice pages for remote navigation, including sources without observations. */
final class TvSearchStatsDialog {
    interface Active {
        boolean inSources();
    }

    private static final int PAGE = 10;
    private final MainActivity a;
    private final int screen;
    private final Active active;
    private final TvSearchStats stats;

    private TvSearchStatsDialog(MainActivity a, Active active) {
        this.a = a;
        screen = a.generation;
        this.active = active;
        stats = new TvSearchStats(a);
    }

    static void show(MainActivity a, Active active) {
        new TvSearchStatsDialog(a, active).load(-1);
    }

    private boolean current() {
        return a.foreground
                && !a.isFinishing()
                && !a.isDestroyed()
                && a.generation == screen
                && active.inSources()
                && stats.current();
    }

    private void load(int selected) {
        if (!stats.current()) {
            a.toast("当前账号或连接不可用，搜索统计未知");
            return;
        }
        List<Cms.Site> sites = new ArrayList<>();
        for (Cms.Site site : a.config.sites) {
            if (TvSourceCheck.eligible(a, site)) sites.add(site);
        }
        if (sites.isEmpty()) {
            a.toast("当前网站没有可搜索的来源");
            return;
        }
        TvSearchStats.background(
                () -> {
                    List<TvSearchStats.Source> rows = stats.review(sites);
                    a.ui.post(
                            () -> {
                                if (!current()
                                        || rows.isEmpty()
                                        || TvDialogFocusCoordinator.peekTopShowingDialog(a, null)
                                                != null) return;
                                page(rows, selected < rows.size() ? selected : -1);
                            });
                });
    }

    private void page(List<TvSearchStats.Source> rows, int selected) {
        if (!current()) return;
        int start = Math.max(0, selected) / PAGE * PAGE;
        int end = Math.min(rows.size(), start + PAGE);
        String[] labels = new String[end - start];
        for (int i = start; i < end; i++) {
            TvSearchStats.Source item = rows.get(i);
            labels[i - start] = (i + 1) + ". " + item.site.name + "\n" + item.rates();
        }
        AppDialog.Builder list =
                new AppDialog.Builder(a)
                        .wrapChoices()
                        .setTitle("搜索源统计 · 当前账号与连接")
                        .setMessage(
                                "本机记录 · 第 "
                                        + (start / PAGE + 1)
                                        + "/"
                                        + ((rows.size() + PAGE - 1) / PAGE)
                                        + " 页 · 选择来源查看耗时与重置")
                        .setSingleChoiceItems(
                                labels, selected - start, (d, i) -> detail(rows, start + i))
                        .setNegativeButton("返回", null);
        if (start > 0) list.setNeutralButton("上一页", (d, w) -> page(rows, start - PAGE));
        if (end < rows.size()) list.setPositiveButton("下一页", (d, w) -> page(rows, end));
        list.show();
    }

    private void detail(List<TvSearchStats.Source> rows, int index) {
        if (!current()) return;
        TvSearchStats.Source item = rows.get(index);
        AppDialog.Builder dialog =
                new AppDialog.Builder(a)
                        .setTitle((index + 1) + ". " + item.site.name)
                        .setMessage(
                                item.detail()
                                        + "\n\n按实际请求页数统计。有效空页算成功，耗时只计成功响应。"
                                        + "未发起请求、缓存、取消和需验证均不计。")
                        .setNegativeButton("返回列表", (d, w) -> page(rows, index))
                        .setOnCancelListener(d -> page(rows, index))
                        .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE);
        if (item.count() > 0) {
            dialog.setPositiveButton(
                    "重置此源统计",
                    (d, w) -> {
                        if (!current()) return;
                        new AppDialog.Builder(a)
                                .setTitle("重置此源搜索统计？")
                                .setMessage(
                                        "仅清除「"
                                                + item.site.name
                                                + "」在当前账号与连接的搜索统计。"
                                                + "线路评分、手选偏好和历史记录保留。")
                                .setNegativeButton("取消", (c, which) -> detail(rows, index))
                                .setOnCancelListener(c -> detail(rows, index))
                                .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                                .setPositiveButton("重置", (c, which) -> reset(item, index))
                                .show();
                    });
        }
        dialog.show();
    }

    private void reset(TvSearchStats.Source item, int index) {
        if (!current()) return;
        TvSearchStats.background(
                () -> {
                    boolean cleared = stats.reset(item);
                    a.ui.post(
                            () -> {
                                if (!current()) return;
                                a.toast(cleared ? "已重置此源搜索统计" : "统计已更新，请重新选择");
                                load(index);
                            });
                });
    }
}
