package com.cloud.movie.tv;

import java.util.HashMap;
import java.util.Map;

public final class TvPushPageChecks {
    private static int checks;

    private static void check(boolean condition) {
        checks++;
        if (!condition) throw new AssertionError("check " + checks);
    }

    private static Map<String, Object> page() {
        Map<String, Object> p = new HashMap<>();
        p.put("kind", "vod");
        p.put("lineId", "abc-123");
        p.put("vodId", "film:42");
        p.put("title", "示例");
        p.put("groupId", "线路");
        p.put("episodeId", "第 2 集");
        p.put("positionMs", 12345);
        return p;
    }

    private static void invalid(Map<String, Object> p) {
        try {
            TvPushPage.parse(p);
            throw new AssertionError("accepted invalid page");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    public static void main(String[] args) {
        TvPushPage valid = TvPushPage.parse(page());
        check(valid.positionMs == 12345 && valid.episodeId.equals("第 2 集"));
        Map<String, Object> p = page();
        p.remove("episodeId");
        invalid(p);
        p = page();
        p.put("positionMs", -1);
        invalid(p);
        p = page();
        p.put("positionMs", 1.5);
        invalid(p);
        p = page();
        p.put("lineId", "../other");
        invalid(p);
        p = page();
        p.put("vodId", new String(new char[513]).replace('\0', 'x'));
        invalid(p);
        p = page();
        p.put("title", "line\nother");
        invalid(p);
        p = new HashMap<>();
        p.put("kind", "search");
        p.put("query", "");
        check(TvPushPage.parse(p).query.isEmpty());
        p.put("query", new String(new char[81]).replace('\0', 'x'));
        invalid(p);
        p = new HashMap<>();
        p.put("kind", "url");
        p.put("url", "https://fixture.invalid");
        invalid(p);
        System.out.println("PASS " + checks + " TV page validation checks");
    }
}
