package com.cloud.movie;

import com.pilipala.source.PlaybackRouteStats;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Touch/tablet entry. Reads and resets run away from playback and the UI thread. */
final class MobileRouteScoreSheet {
    private final MainActivity a;
    private final Cms.Config config;
    private final String net;
    private final long generation;
    private final Object screen;

    private MobileRouteScoreSheet(MainActivity a) {
        this.a = a;
        config = a.config;
        net = MobileLineJournal.network(a);
        generation = CloudTvSession.get(a).generation();
        screen = a.current;
    }

    private boolean current() {
        return !a.isFinishing()
                && !a.isDestroyed()
                && !a.privateMode
                && a.config == config
                && generation == CloudTvSession.get(a).generation()
                && a.current == screen
                && net.equals(MobileLineJournal.network(a));
    }

    static void show(MainActivity a) {
        new MobileRouteScoreSheet(a).load();
    }

    private void load() {
        if (a.privateMode || config == null || net == null) {
            a.toast("当前账号或网络暂无可用评分");
            return;
        }
        final List<Cms.Site> sites = new ArrayList<>(config.sites);
        MobileLineJournal.background(
                () -> {
                    if (!MobileLineJournal.verify(a, net)) return;
                    List<Cms.Site> visible = new ArrayList<>();
                    List<String> labels = new ArrayList<>();
                    List<String> reports = new ArrayList<>();
                    for (Cms.Site site : sites) {
                        JSONArray rows = MobileLineJournal.review(a, site, net);
                        if (rows.length() == 0) continue;
                        JSONObject summary =
                                PlaybackRouteStats.summary(rows, System.currentTimeMillis());
                        visible.add(site);
                        labels.add(site.name + " · " + summary.optInt("score") + " 分");
                        reports.add(
                                MobileRouteScores.report(
                                        rows, MobileLineJournal.reviewRoutes(a, site, net)));
                    }
                    a.ui.post(
                            () -> {
                                if (!current()) return;
                                if (visible.isEmpty()) {
                                    a.toast("当前账号与连接尚无评分，播放后可查看");
                                    return;
                                }
                                MobileBottomSheet.showPicker(
                                        a,
                                        "线路评分",
                                        "当前账号与连接 · 点击查看观测与重置",
                                        labels.toArray(new String[0]),
                                        -1,
                                        index -> detail(visible.get(index), reports.get(index)));
                            });
                });
    }

    private void detail(Cms.Site site, String report) {
        if (!current()) return;
        new MobileWebsiteDialog(a)
                .setTitle(site.name + " · 线路评分")
                .setMessage(report)
                .setPositiveButton("关闭", null)
                .setNeutralButton(
                        "重置此源评分",
                        (d, w) -> {
                            if (!current()) return;
                            MobileBottomSheet.showConfirm(
                                    a,
                                    "重置此源评分",
                                    "清除此源及其同账号备用来源在当前连接的评分。播放历史和手选偏好保留。",
                                    "重置",
                                    true,
                                    () ->
                                            MobileLineJournal.background(
                                                    () -> {
                                                        if (!current()) return;
                                                        MobileLineJournal.reset(a, site, net);
                                                        a.ui.post(
                                                                () -> {
                                                                    if (!current()) return;
                                                                    a.toast("已重置此源当前连接评分");
                                                                    show(a);
                                                                });
                                                    }));
                        })
                .show();
    }
}
