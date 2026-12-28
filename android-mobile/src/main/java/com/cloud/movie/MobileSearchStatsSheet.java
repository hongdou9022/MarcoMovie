package com.cloud.movie;

import android.view.View;
import java.util.List;

/** Recycled, multiline choices in the phone/tablet settings sheet. */
final class MobileSearchStatsSheet {
    private final MainActivity a;
    private final View page;
    private final MobileSearchStats stats;

    private MobileSearchStatsSheet(MainActivity a, View page) {
        this.a = a;
        this.page = page;
        stats = new MobileSearchStats(a);
    }

    static void show(MainActivity a, View page) {
        new MobileSearchStatsSheet(a, page).load();
    }

    private boolean current() {
        return a.foreground
                && !a.isFinishing()
                && !a.isDestroyed()
                && !a.switchingPrivacy
                && UiCompat.isAttached(page)
                && MobileRootShell.activeTab == MobileRootShell.TAB_SETTINGS
                && MobileRootShell.settingsSubPage == MobileSettingsIndex.SUB_SOURCES
                && stats.current();
    }

    private void load() {
        if (!stats.current()) {
            a.toast("当前账号或连接不可用，搜索统计未知");
            return;
        }
        List<Cms.Site> sites = MobileSearchPage.collectAvailableSearchableSites(a, a.config);
        if (sites.isEmpty()) {
            a.toast("当前网站没有可搜索的线路");
            return;
        }
        MobileSearchStats.background(
                () -> {
                    List<MobileSearchStats.Row> rows = stats.review(sites);
                    String[] labels = new String[rows.size()];
                    for (int i = 0; i < labels.length; i++) {
                        MobileSearchStats.Row row = rows.get(i);
                        labels[i] = (i + 1) + ". " + row.site.name + "\n" + row.summary();
                    }
                    a.ui.post(
                            () -> {
                                if (!current()
                                        || rows.isEmpty()
                                        || MobileBottomSheet.hasActiveDialog(a)) return;
                                new MobileWebsiteDialog(a)
                                        .setTitle("搜索源统计 · 本机当前账号与连接")
                                        .setItems(labels, (d, i) -> detail(rows.get(i), labels[i]))
                                        .show();
                            });
                });
    }

    private void detail(MobileSearchStats.Row row, String label) {
        if (!current()) return;
        MobileWebsiteDialog detail =
                new MobileWebsiteDialog(a)
                        .setTitle("搜索源统计")
                        .setMessage(
                                label
                                        + "\n\n有效空结果算响应成功，耗时只计成功响应。"
                                        + "未发起搜索（如繁忙、引擎未就绪）、缓存、取消和需验证均不计。")
                        .setPositiveButton(
                                "返回列表",
                                (d, w) -> {
                                    if (current()) load();
                                });
        if (row.total() > 0) {
            detail.setNeutralButton(
                    "重置此源统计",
                    (d, w) -> {
                        if (!current()) return;
                        MobileBottomSheet.showConfirm(
                                a,
                                "重置此源搜索统计？",
                                "仅清除「" + row.site.name + "」在当前账号与连接的搜索统计。" + "线路评分、手选偏好和历史记录保留。",
                                "重置",
                                true,
                                () -> reset(row));
                    });
        }
        detail.show();
    }

    private void reset(MobileSearchStats.Row row) {
        if (!current()) return;
        MobileSearchStats.background(
                () -> {
                    boolean cleared = stats.reset(row);
                    a.ui.post(
                            () -> {
                                if (!current()) return;
                                a.toast(cleared ? "已重置此源搜索统计" : "统计已更新，请重新选择");
                                load();
                            });
                });
    }
}
