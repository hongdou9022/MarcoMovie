package com.cloud.movie;

import java.util.regex.Pattern;

/** Presentation only. An issue's date, part and title all belong to the source label. */
final class MobileEpisodeLabel {
    private static final Pattern VARIETY = Pattern.compile("综艺|綜藝|真人秀|脱口秀|脫口秀");
    private static final Pattern ISSUE =
            Pattern.compile(
                    "(?:19|20)\\d{2}(?:\\d{4}|[-./年]\\d{1,2}[-./月]\\d{1,2})"
                            + "|^\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])(?!\\d)"
                            + "|\\d{1,2}月\\d{1,2}日|[\\d零〇一二三四五六七八九十百两]\\s*期"
                            + "|加更|纯享|純享|先导片|先導片|嘉宾|嘉賓|[（(][上中下][）)]"
                            + "|(?:^|\\d)\\s*[上中下](?:$|半场|半場|[：:])");
    private static final Pattern NUMBER = Pattern.compile("^(?:第\\s*)?0*(\\d+)(?:\\s*[集话期])?$");

    private MobileEpisodeLabel() {}

    static String issue(Cms.Video video, String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.equals("正片") || name.equals("播放")) return "";
        // A date-like string is displayed verbatim. Never supply a year or derive a date from
        // order.
        if (ISSUE.matcher(name).find()) return WatchSpecs.clean(name);
        if (video == null || (!isVariety(video.genre) && !isVariety(video.tag))) return "";
        return NUMBER.matcher(name).matches() ? "" : WatchSpecs.clean(name);
    }

    private static boolean isVariety(String text) {
        return text != null && VARIETY.matcher(text).find();
    }

    static String cell(Cms.Video video, String raw, int index, int limit) {
        String issue = issue(video, raw);
        if (!issue.isEmpty()) return issue;
        String label = NUMBER.matcher(raw == null ? "" : raw.trim()).replaceFirst("$1");
        if (limit == 0) return label.isEmpty() ? "播放正片" : label;
        return label.isEmpty() || label.length() > limit ? Integer.toString(index + 1) : label;
    }

    // Inspect only the visible range. Widening a cell must not change page boundaries or order.
    static int columns(
            Cms.Video video,
            Cms.Line line,
            int start,
            int end,
            boolean reverse,
            int compactColumns,
            int widthDp) {
        int columns = compactColumns;
        for (int i = start; i < end; i++) {
            int index = reverse ? line.episodes.size() - 1 - i : i;
            String name = issue(video, line.episodes.get(index).name);
            if (name.isEmpty()) continue;
            if (name.length() > 16 || widthDp < 300) return 1;
            columns = Math.min(compactColumns, Math.min(3, widthDp / 150));
        }
        return columns;
    }
}
