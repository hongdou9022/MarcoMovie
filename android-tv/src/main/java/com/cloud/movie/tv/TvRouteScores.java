package com.cloud.movie.tv;

import com.pilipala.source.PlaybackRouteStats;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Remote-control entry with a separate TV dialog and object telemetry format. */
final class TvRouteScores {
    private static boolean current(MainActivity a, TvRouteHistory.Scope scope) {
        return !a.isFinishing() && scope.current(a);
    }

    static void show(MainActivity a) {
        final Cms.Config config = a.config;
        final TvRouteHistory.Scope scope = new TvRouteHistory.Scope(a);
        final String net = scope.net;
        if (a.privateMode || config == null || net == null) {
            a.toast("当前账号或网络暂无可用评分");
            return;
        }
        final List<Cms.Site> sites = new ArrayList<>(config.sites);
        TvRouteHistory.background(
                () -> {
                    if (!scope.verified(a)) return;
                    List<Cms.Site> visible = new ArrayList<>();
                    List<String> labels = new ArrayList<>();
                    List<String> reports = new ArrayList<>();
                    for (Cms.Site site : sites) {
                        JSONArray rows = TvRouteHistory.review(a, site, net);
                        if (rows.length() == 0) continue;
                        JSONObject summary =
                                PlaybackRouteStats.summary(rows, System.currentTimeMillis());
                        visible.add(site);
                        labels.add(site.name + " · " + summary.optInt("score") + " 分");
                        reports.add(report(rows, TvRouteHistory.reviewRoutes(a, site, net)));
                    }
                    a.ui.post(
                            () -> {
                                if (!current(a, scope)) return;
                                if (visible.isEmpty()) {
                                    a.toast("当前账号与连接尚无评分，播放后可查看");
                                    return;
                                }
                                new AppDialog.Builder(a)
                                        .wrapChoices()
                                        .setTitle("线路评分 · 当前账号与连接")
                                        .setItems(
                                                labels.toArray(new String[0]),
                                                (d, index) ->
                                                        detail(
                                                                a,
                                                                scope,
                                                                visible.get(index),
                                                                reports.get(index)))
                                        .setNegativeButton("返回", null)
                                        .show();
                            });
                });
    }

    private static void detail(
            MainActivity a, TvRouteHistory.Scope scope, Cms.Site site, String report) {
        if (!current(a, scope)) return;
        new AppDialog.Builder(a)
                .setTitle(site.name + " · 线路评分")
                .setMessage(report)
                .setPositiveButton("关闭", null)
                .setNeutralButton(
                        "重置此源评分",
                        (d, w) -> {
                            if (!current(a, scope)) return;
                            new AppDialog.Builder(a)
                                    .setTitle("重置此源评分")
                                    .setMessage("清除此源及其同账号备用来源在当前连接的评分。播放历史和手选偏好保留。")
                                    .setNegativeButton("取消", null)
                                    .setPositiveButton(
                                            "重置",
                                            (confirm, which) ->
                                                    TvRouteHistory.background(
                                                            () -> {
                                                                if (!current(a, scope)
                                                                        || !scope.verified(a))
                                                                    return;
                                                                TvRouteHistory.reset(
                                                                        a, site, scope.net);
                                                                a.ui.post(
                                                                        () -> {
                                                                            if (current(a, scope)) {
                                                                                a.toast(
                                                                                        "已重置此源当前连接评分");
                                                                                show(a);
                                                                            }
                                                                        });
                                                            }))
                                    .show();
                        })
                .show();
    }

    private static String measured(long value, String unit) {
        return value < 0 ? "未测" : value + unit;
    }

    private static String metrics(JSONObject s) {
        return s.optInt("score")
                + " 分 · 成功 "
                + s.optInt("wins")
                + " / 失败 "
                + s.optInt("failures")
                + " / 卡顿 "
                + s.optInt("stalls")
                + "\n平均首帧 "
                + measured(s.optLong("startupMs"), " ms")
                + " · 实测短边 "
                + measured(s.optLong("pixels"), " px")
                + "\n平均搜索匹配 "
                + measured(s.optLong("searchMs"), " ms")
                + "（"
                + s.optInt("searches")
                + " 次）";
    }

    static String report(JSONArray rows, JSONArray routes) {
        long now = System.currentTimeMillis();
        rows = PlaybackRouteStats.active(rows, now);
        StringBuilder text =
                new StringBuilder(
                                "最近 14 天，每源及每线最多 24 条（搜索最多 6 条）；重连或重启后重新积累。\n显示通用得分，选线时同片同集样本优先。手动指定与续播优先。\n\n")
                        .append(metrics(PlaybackRouteStats.summary(rows, now)));
        for (int i = 0; i < routes.length(); i++) {
            JSONObject route = routes.optJSONObject(i);
            if (route == null) continue;
            text.append("\n\n")
                    .append(route.optString("name"))
                    .append("\n")
                    .append(
                            metrics(
                                    PlaybackRouteStats.summary(
                                            route.optJSONArray("samples"), now)));
        }
        text.append("\n\n观测顺序（同一片集使用相同匿名编号）");
        for (int i = Math.max(0, rows.length() - 12); i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            int kind = row.optInt("k", -1);
            String ep = row.optString(kind == 3 ? "f" : "e");
            text.append("\n")
                    .append(ep.substring(0, Math.min(8, ep.length())))
                    .append(" · ")
                    .append(kind == 0 ? "失败" : kind == 1 ? "成功" : kind == 2 ? "卡顿" : "搜索")
                    .append(" · ")
                    .append(
                            kind == 3
                                    ? measured(row.optLong("search", -1), " ms")
                                    : row.optString("line", "旧样本"));
        }
        return text.toString();
    }
}
