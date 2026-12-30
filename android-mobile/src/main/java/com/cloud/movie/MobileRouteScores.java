package com.cloud.movie;

import com.pilipala.source.PlaybackRouteStats;
import org.json.JSONArray;
import org.json.JSONObject;

/** Plain text for the per-source score report. */
final class MobileRouteScores {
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
            JSONArray row = rows.optJSONArray(i);
            if (row == null) continue;
            int kind = row.optInt(1, -1);
            String ep = row.optString(kind == 3 ? 4 : 5);
            text.append("\n")
                    .append(ep.substring(0, Math.min(8, ep.length())))
                    .append(" · ")
                    .append(kind == 0 ? "失败" : kind == 1 ? "成功" : kind == 2 ? "卡顿" : "搜索")
                    .append(" · ")
                    .append(
                            kind == 3
                                    ? measured(row.optLong(7, -1), " ms")
                                    : row.optString(8, "旧样本"));
        }
        return text.toString();
    }
}
