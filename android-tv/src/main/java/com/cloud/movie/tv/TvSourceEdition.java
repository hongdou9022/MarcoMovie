package com.cloud.movie.tv;

import org.json.*;
import java.util.*;
import java.util.regex.*;
import java.text.Normalizer;

/** TV library projection: calendar/collections are parsed before positive, unambiguous episode numbers. */
final class TvSourceEdition {
    private static Matcher match(String regex, String s) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(s);
    }

    private static int n(String s) {
        try {
            return Integer.parseInt(s);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String key(int season, int episode) {
        return String.format(Locale.ROOT, "s%02d-e%03d", season, episode);
    }

    private static String raw(String s) {
        return Normalizer.normalize(s == null ? "" : s.trim(), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
    }

    static String canonical(String label, String otherwise) {
        String t = raw(label);
        Matcher m =
                match(
                        "^(?:第\\s*)?(20\\d\\d)[.年/-]?(\\d{2})[.月/-]?(\\d{2})(?:日|期)?\\s*(上集|下集|上|下|加更|纯享|完整版|整期|full|a|b|extra|pure)?$",
                        t);
        if (m.matches()) {
            String date = m.group(1) + m.group(2) + m.group(3);
            java.text.SimpleDateFormat fmt =
                    new java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT);
            fmt.setLenient(false);
            try {
                if (!fmt.format(fmt.parse(date)).equals(date)) return otherwise;
            } catch (Exception no) {
                return otherwise;
            }
            String tag = m.group(4);
            if (tag == null) return "d" + date;
            String suffix =
                    tag.matches("上集|上|a")
                            ? "a"
                            : tag.matches("下集|下|b")
                                    ? "b"
                                    : tag.matches("加更|extra")
                                            ? "extra"
                                            : tag.matches("纯享|pure") ? "pure" : "full";
            return "d" + date + "-" + suffix;
        }
        m = match("^(?:第)?(\\d{1,5})\\s*[-~～至]\\s*(\\d{1,5})[集话]?$", t);
        if (m.matches()) {
            int a = n(m.group(1)), z = n(m.group(2));
            return a > 0 && z > a ? String.format(Locale.ROOT, "r%03d-%03d", a, z) : otherwise;
        }
        m = match("^第?(\\d{1,4})\\.(\\d{1,2})[集话]?$", t);
        if (m.matches()) return String.format(Locale.ROOT, "e%03d-%s", n(m.group(1)), m.group(2));
        String[][] specials = {
            {"sp|特别篇", "sp"},
            {"ova", "ova"},
            {"oad", "oad"},
            {"预告", "trailer"},
            {"访谈", "interview"},
            {"总集篇", "recap"}
        };
        for (String[] s : specials) {
            m = match("^(?:" + s[0] + ")\\s*[-_#]?\\s*(\\d{0,3})$", t);
            if (m.matches())
                return m.group(1).isEmpty()
                        ? otherwise
                        : String.format(Locale.ROOT, "%s-%03d", s[1], n(m.group(1)));
        }
        m = match("^s(\\d{1,3})[ ._-]*e(\\d{1,7})$", t);
        if (!m.matches()) m = match("^第\\s*(\\d+)季\\s*第?(\\d+)[集话]?$", t);
        if (m.matches() && n(m.group(1)) > 0 && n(m.group(2)) > 0)
            return key(n(m.group(1)), n(m.group(2)));
        return otherwise;
    }

    private static final Pattern ORDINAL =
            Pattern.compile("(?:第|ep(?:isode)?\\s*)?([0-9]{1,7})[期集话話]?");
    private static final Pattern SEASON = Pattern.compile("s([0-9]+)-?e([0-9]+)");
    private static final Pattern DATE = Pattern.compile("d([0-9]{8})(?:-(?:a|b|full|extra|pure))?");

    static String sourceKey(JSONObject row) {
        return sourceKey(row.optString("episode"));
    }

    private static String sourceKey(String label) {
        String value = raw(label);
        Matcher ordinal = ORDINAL.matcher(value);
        if (ordinal.matches()) return String.valueOf(n(ordinal.group(1)));
        return canonical(value, value);
    }

    private static boolean inCalendar(JSONObject scope, String day) {
        if (scope.optString("from").compareTo(day) > 0 || scope.optString("to").compareTo(day) < 0)
            return false;
        java.text.SimpleDateFormat ymd = new java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT);
        ymd.setLenient(false);
        try {
            return day.equals(ymd.format(ymd.parse(day)));
        } catch (java.text.ParseException invalid) {
            return false;
        }
    }

    private static boolean inScope(JSONObject scope, String episode) {
        if (scope == null) return true;
        switch (scope.optString("kind")) {
            case "whole":
                return true;
            case "absolute":
                Matcher absolute = Pattern.compile("(?:e|ep-)?([0-9]+)").matcher(episode);
                if (!absolute.matches()) return false;
                int value = n(absolute.group(1));
                return value >= scope.optInt("from") && value <= scope.optInt("to");
            case "season":
                Matcher series = SEASON.matcher(episode);
                return series.matches() && n(series.group(1)) == scope.optInt("season");
            case "date":
                Matcher date = DATE.matcher(episode);
                return date.matches() && inCalendar(scope, date.group(1));
            default:
                return false;
        }
    }

    /** Check the stored episode against segment outputs, never against the station's input range. */
    static boolean covers(JSONObject src, String episodeId) {
        if (src == null
                || episodeId == null
                || episodeId.isEmpty()
                || "disputed".equals(src.optString("status"))) return false;
        JSONObject map = src.optJSONObject("mapping");
        if (map == null) return inScope(src.optJSONObject("scope"), episodeId);
        JSONArray exceptions = map.optJSONArray("exceptions");
        for (int i = 0; exceptions != null && i < exceptions.length(); ++i) {
            JSONObject entry = exceptions.optJSONObject(i);
            if (entry != null && episodeId.equals(entry.optString("to"))) return true;
        }
        switch (map.optString("mode")) {
            case "explicit":
                return false;
            case "linear":
                Matcher target = Pattern.compile("s([0-9]+)-e([0-9]+)").matcher(episodeId);
                if (!target.matches()) return false;
                int season = n(target.group(1)), episode = n(target.group(2));
                JSONArray rules = map.optJSONArray("segments");
                for (int i = 0; rules != null && i < rules.length(); ++i) {
                    JSONObject part = rules.optJSONObject(i);
                    if (part == null || part.optInt("season") != season) continue;
                    int start = part.optInt("first"),
                            end = start + part.optInt("to") - part.optInt("from");
                    if (episode >= start && episode <= end) return true;
                }
                return false;
            default:
                return inScope(src.optJSONObject("scope"), episodeId);
        }
    }

    static boolean allowLegacy(JSONObject src, String label) {
        if (src == null || label == null || "disputed".equals(src.optString("status")))
            return false;
        JSONObject map = src.optJSONObject("mapping"), scope = src.optJSONObject("scope");
        if (map != null && !"identity".equals(map.optString("mode"))) return false;
        // The original bookmark parser only produced numeric ep-N or compact sNeN keys.
        // All other scoped old labels were local hashes, which the Worker cannot place.
        String old = label.trim().toLowerCase(Locale.ROOT);
        Matcher number = ORDINAL.matcher(old);
        if (number.matches() && number.group(1).length() <= 5) old = "ep-" + n(number.group(1));
        else if (scope != null
                && !"whole".equals(scope.optString("kind"))
                && !old.matches("s[0-9]{1,3}e[0-9]{1,5}")) return false;
        if (!inScope(scope, old)) return false;
        JSONArray entries = map == null ? null : map.optJSONArray("exceptions");
        if (entries != null && entries.length() > 0) {
            String input = sourceKey(label);
            for (int i = 0; i < entries.length(); ++i) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null
                        || sourceKey(item.optString("from")).equals(input)
                        || old.equals(item.optString("to"))) return false;
            }
        }
        return true;
    }

    static String resolve(JSONObject source, String input, String fallback) {
        if (source == null || "disputed".equals(source.optString("status"))) return "";
        JSONObject scope = source.optJSONObject("scope"), map = source.optJSONObject("mapping");
        String kind = scope == null ? "whole" : scope.optString("kind");
        int position = n(input);
        if ("date".equals(kind)) {
            Matcher day = match("d?([0-9]{8})(-[A-Za-z0-9._-]+)?", input);
            if (!day.matches() || !inCalendar(scope, day.group(1))) return "";
            input = day.group(1) + (day.group(2) == null ? "" : day.group(2));
            fallback = DATE.matcher("d" + input).matches() ? "d" + input : "";
        } else {
            if (!inScope(scope, input)) return "";
            if ("season".equals(kind)) {
                Matcher season = SEASON.matcher(input);
                if (!season.matches()) return "";
                // Keep the season-qualified key for exceptions; only segments take an ordinal.
                position = n(season.group(2));
                if (position <= 0) return "";
                input = key(scope.optInt("season"), position);
                fallback = input;
            } else if ("absolute".equals(kind)) {
                if (position <= 0) return "";
                input = String.valueOf(position);
                fallback = "ep-" + position;
            }
        }
        if (map == null) return fallback;
        String selected = null;
        if ("linear".equals(map.optString("mode"))) {
            JSONArray segments = map.optJSONArray("segments");
            for (int i = 0; segments != null && i < segments.length(); ++i) {
                JSONObject rule = segments.optJSONObject(i);
                if (rule == null || position < rule.optInt("from") || position > rule.optInt("to"))
                    continue;
                if (selected != null
                        || ("season".equals(kind)
                                && scope.optInt("season") != rule.optInt("season"))) return "";
                selected =
                        key(
                                rule.optInt("season"),
                                position - rule.optInt("from") + rule.optInt("first"));
            }
        }
        JSONArray exceptions = map.optJSONArray("exceptions");
        for (int i = 0; exceptions != null && i < exceptions.length(); ++i) {
            JSONObject entry = exceptions.optJSONObject(i);
            if (entry == null) return "";
            String from = entry.optString("from"), to = entry.optString("to");
            if (input.equals("date".equals(kind) ? from : sourceKey(from))) {
                if (selected != null) return "";
                selected = to;
            }
            // The implicit identity cannot reuse a target reserved for another upstream label.
            if (to.equals(fallback)) fallback = "";
        }
        if (selected != null) return selected;
        String mode = map.optString("mode");
        return "explicit".equals(mode) || "linear".equals(mode) ? "" : fallback;
    }
}
