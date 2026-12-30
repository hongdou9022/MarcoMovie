package com.cloud.movie.tv;

import java.util.Map;

/** Validates page requests before any network or UI operation. */
final class TvPushPage {
    final String kind, title, query, lineId, vodId, groupId, episodeId;
    final int positionMs;

    private TvPushPage(Map<String, ?> p) {
        kind = field(p, "kind", 12, true);
        title = field(p, "title", 200, false);
        query = field(p, "query", 80, false);
        lineId = field(p, "lineId", 128, false);
        vodId = field(p, "vodId", 512, false);
        groupId = field(p, "groupId", 200, false);
        episodeId = field(p, "episodeId", 200, false);
        Object pos = p.get("positionMs");
        if (pos != null
                && (!(pos instanceof Number)
                        || ((Number) pos).doubleValue() != ((Number) pos).longValue()
                        || ((Number) pos).longValue() < 0
                        || ((Number) pos).longValue() > Integer.MAX_VALUE)) throw invalid();
        positionMs = pos == null ? 0 : ((Number) pos).intValue();
        if ("search".equals(kind)) {
            if (!(p.get("query") instanceof String)) throw invalid();
        } else if ("vod".equals(kind)) {
            if (!lineId.matches("[A-Za-z0-9_-]{1,128}") || vodId.isEmpty()) throw invalid();
            if (groupId.isEmpty() != episodeId.isEmpty()) throw invalid();
        } else throw invalid();
    }

    static TvPushPage parse(Map<String, ?> p) {
        if (p == null) throw invalid();
        return new TvPushPage(p);
    }

    private static String field(Map<String, ?> p, String key, int max, boolean required) {
        Object value = p.get(key);
        if (value == null && !required) return "";
        if (!(value instanceof String)) throw invalid();
        String s = ((String) value).trim();
        if (s.length() > max || required && s.isEmpty()) throw invalid();
        for (int i = 0; i < s.length(); i++)
            if (s.charAt(i) < 0x20 || s.charAt(i) == 0x7f) throw invalid();
        return s;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid page");
    }
}
