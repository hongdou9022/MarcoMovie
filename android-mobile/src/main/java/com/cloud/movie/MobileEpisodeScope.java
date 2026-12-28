package com.cloud.movie;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.*;
import org.json.*;

/** Local projection, never a search side effect. Do not infer an offset from list order. */
final class MobileEpisodeScope {
    static String text(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKC)
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    static final Pattern S =
            Pattern.compile(
                    "^(?:第\\s*(\\d+)季\\s*第?(\\d+)[集话]?|s0*(\\d+)[ ._-]*e0*(\\d+))$",
                    Pattern.CASE_INSENSITIVE);
    static final Pattern D =
            Pattern.compile(
                    "^(?:第\\s*)?(20\\d{2})[-./年]?(\\d{2})[-./月]?(\\d{2})(?:日|期)?\\s*(上集|下集|上|下|加更|纯享|完整版|整期|full|a|b|extra|pure)?$");

    static String nice(String input, String fallback) {
        String a = text(input);
        Matcher d = D.matcher(a);
        if (d.matches()) {
            String day = d.group(1) + d.group(2) + d.group(3);
            try {
                java.util.GregorianCalendar c = new java.util.GregorianCalendar();
                c.clear();
                c.setLenient(false);
                c.set(
                        Integer.parseInt(day.substring(0, 4)),
                        Integer.parseInt(day.substring(4, 6)) - 1,
                        Integer.parseInt(day.substring(6)));
                c.getTimeInMillis();
            } catch (Exception ex) {
                return fallback;
            }
            String z = d.group(4);
            return "d"
                    + day
                    + (z == null
                            ? ""
                            : z.matches("上集|上|a")
                                    ? "-a"
                                    : z.matches("下集|下|b")
                                            ? "-b"
                                            : z.matches("加更|extra")
                                                    ? "-extra"
                                                    : z.matches("纯享|pure") ? "-pure" : "-full");
        }
        Matcher r =
                Pattern.compile("^(?:第)?(\\d{1,5})\\s*(?:[-~～至])\\s*(\\d{1,5})[集话]?$").matcher(a);
        if (r.matches()) {
            int x = num(r.group(1)), y = num(r.group(2));
            return x > 0 && x < y ? String.format(Locale.ROOT, "r%03d-%03d", x, y) : fallback;
        }
        Matcher f = Pattern.compile("^(?:第)?(\\d{1,4})\\.(\\d{1,2})[集话]?$").matcher(a);
        if (f.matches()) return String.format(Locale.ROOT, "e%03d-%s", num(f.group(1)), f.group(2));
        Matcher e =
                Pattern.compile("^(sp|ova|oad|特别篇|预告|访谈|总集篇)\\s*[-_#]?\\s*(\\d{0,3})$").matcher(a);
        if (e.matches()) {
            if (e.group(2).isEmpty()) return fallback;
            String kind = e.group(1);
            if (kind.equals("特别篇")) kind = "sp";
            if (kind.equals("预告")) kind = "trailer";
            if (kind.equals("访谈")) kind = "interview";
            if (kind.equals("总集篇")) kind = "recap";
            return String.format(
                    Locale.ROOT, "%s-%03d", kind, e.group(2).isEmpty() ? 1 : num(e.group(2)));
        }
        Matcher se = S.matcher(a);
        if (se.matches()) {
            int s = num(se.group(1) != null ? se.group(1) : se.group(3)),
                    n = num(se.group(2) != null ? se.group(2) : se.group(4));
            return s > 0 && n > 0 ? String.format(Locale.ROOT, "s%02d-e%03d", s, n) : fallback;
        }
        return fallback;
    }

    static int num(String n) {
        try {
            return Integer.parseInt(n);
        } catch (Exception e) {
            return -1;
        }
    }

    private static final Pattern NUMBER =
            Pattern.compile("(?:第|ep(?:isode)?\\s*)?([0-9]{1,7})[集话話期]?");
    private static final Pattern SEASON_KEY = Pattern.compile("s([0-9]+)-?e([0-9]+)");
    private static final Pattern ABSOLUTE_KEY = Pattern.compile("(?:e|ep-)?([0-9]+)");
    private static final Pattern DAY_KEY =
            Pattern.compile("d([0-9]{8})(?:-(?:a|b|full|extra|pure))?");

    static String coordinate(JSONObject row) {
        return coordinate(row.optString("episode"));
    }

    private static String coordinate(String label) {
        String value = text(label);
        Matcher number = NUMBER.matcher(value);
        return number.matches() ? String.valueOf(num(number.group(1))) : nice(value, value);
    }

    private static boolean contains(JSONObject scope, int n) {
        return n > 0 && n >= scope.optInt("from") && n <= scope.optInt("to");
    }

    private static boolean validDay(JSONObject scope, String day) {
        if (day.compareTo(scope.optString("from")) < 0 || day.compareTo(scope.optString("to")) > 0)
            return false;
        try {
            java.util.GregorianCalendar cal = new java.util.GregorianCalendar();
            cal.clear();
            cal.setLenient(false);
            cal.set(num(day.substring(0, 4)), num(day.substring(4, 6)) - 1, num(day.substring(6)));
            cal.getTimeInMillis();
            return true;
        } catch (IllegalArgumentException impossible) {
            return false;
        }
    }

    /** A canonical episode from a snapshot is already on the output side of the rule. */
    static boolean covers(JSONObject src, String episodeId) {
        if (src == null
                || "disputed".equals(src.optString("status"))
                || episodeId == null
                || episodeId.isEmpty()) return false;
        JSONObject mapping = src.optJSONObject("mapping"), scope = src.optJSONObject("scope");
        if (mapping != null) {
            JSONArray exceptions = mapping.optJSONArray("exceptions");
            for (int i = 0; exceptions != null && i < exceptions.length(); i++) {
                JSONObject e = exceptions.optJSONObject(i);
                if (e != null && episodeId.equals(e.optString("to"))) return true;
            }
            String mode = mapping.optString("mode");
            if ("explicit".equals(mode)) return false;
            if ("linear".equals(mode)) {
                Matcher id = SEASON_KEY.matcher(episodeId);
                if (!id.matches() || !episodeId.contains("-e")) return false;
                int season = num(id.group(1)), episode = num(id.group(2));
                JSONArray segments = mapping.optJSONArray("segments");
                for (int i = 0; segments != null && i < segments.length(); i++) {
                    JSONObject segment = segments.optJSONObject(i);
                    if (segment == null || season != segment.optInt("season")) continue;
                    int offset = episode - segment.optInt("first");
                    if (offset >= 0 && offset <= segment.optInt("to") - segment.optInt("from"))
                        return true;
                }
                return false;
            }
        }
        return directCoverage(scope, episodeId);
    }

    private static boolean directCoverage(JSONObject scope, String episodeId) {
        if (scope == null || "whole".equals(scope.optString("kind"))) return true;
        switch (scope.optString("kind")) {
            case "season":
                Matcher id = SEASON_KEY.matcher(episodeId);
                return id.matches() && num(id.group(1)) == scope.optInt("season");
            case "absolute":
                Matcher n = ABSOLUTE_KEY.matcher(episodeId);
                return n.matches() && contains(scope, num(n.group(1)));
            case "date":
                Matcher day = DAY_KEY.matcher(episodeId);
                return day.matches() && validDay(scope, day.group(1));
            default:
                return false;
        }
    }

    /** Only an unchanged identity may borrow the older LibraryWire key. */
    static boolean allowLegacy(JSONObject src, String label) {
        if (src == null || label == null || "disputed".equals(src.optString("status")))
            return false;
        JSONObject scope = src.optJSONObject("scope"), mapping = src.optJSONObject("mapping");
        String kind = scope == null ? "whole" : scope.optString("kind");
        String old = label.trim().toLowerCase(Locale.ROOT);
        Matcher numeric = NUMBER.matcher(old);
        if (numeric.matches() && numeric.group(1).length() <= 5)
            old = "ep-" + num(numeric.group(1));
        else if (!"whole".equals(kind) && !old.matches("s[0-9]{1,3}e[0-9]{1,5}")) return false;
        if (!directCoverage(scope, old)) return false;
        if (mapping == null) return true;
        if (!"identity".equals(mapping.optString("mode"))) return false;
        JSONArray exceptions = mapping.optJSONArray("exceptions");
        if (exceptions == null || exceptions.length() == 0) return true;
        String key = coordinate(label);
        for (int i = 0; i < exceptions.length(); i++) {
            JSONObject e = exceptions.optJSONObject(i);
            if (e == null
                    || key.equals(coordinate(e.optString("from")))
                    || old.equals(e.optString("to"))) return false;
        }
        return true;
    }

    static String target(JSONObject src, String upstream, String fallback) {
        if (src == null || "disputed".equals(src.optString("status"))) return "";
        JSONObject scope = src.optJSONObject("scope"), mapping = src.optJSONObject("mapping");
        String kind = scope == null ? "whole" : scope.optString("kind");
        int n = num(upstream);
        switch (kind) {
            case "absolute":
                if (!contains(scope, n) || !upstream.matches("[0-9]+")) return "";
                upstream = String.valueOf(n);
                fallback = "ep-" + n;
                break;
            case "season":
                Matcher season = SEASON_KEY.matcher(upstream);
                if (!season.matches() || num(season.group(1)) != scope.optInt("season")) return "";
                // Check the season before using its episode number as a segment coordinate.
                n = num(season.group(2));
                if (n < 1) return "";
                upstream =
                        fallback =
                                String.format(
                                        Locale.ROOT, "s%02d-e%03d", scope.optInt("season"), n);
                break;
            case "date":
                // The wire key has no 'd' prefix. Its canonical projection does.
                if (upstream.startsWith("d")) upstream = upstream.substring(1);
                if (!upstream.matches("[0-9]{8}(?:-[A-Za-z0-9._-]+)?")
                        || !validDay(scope, upstream.substring(0, 8))) return "";
                fallback = DAY_KEY.matcher("d" + upstream).matches() ? "d" + upstream : "";
                break;
            case "whole":
                break;
            default:
                return "";
        }
        if (mapping == null) return fallback;
        JSONArray exceptions = mapping.optJSONArray("exceptions");
        String explicit = null;
        boolean reserved = false;
        for (int i = 0; exceptions != null && i < exceptions.length(); i++) {
            JSONObject e = exceptions.optJSONObject(i);
            if (e == null) return "";
            String from = e.optString("from");
            if (!"date".equals(kind)) from = coordinate(from);
            if (upstream.equals(from)) {
                if (explicit != null)
                    return ""; // Distinct wire labels normalized to the same input.
                explicit = e.optString("to");
            }
            if (fallback.equals(e.optString("to"))) reserved = true;
        }
        String mode = mapping.optString("mode");
        if (!"linear".equals(mode)) {
            if (explicit != null) return explicit;
            return "explicit".equals(mode) || reserved ? "" : fallback;
        }
        JSONArray ranges = mapping.optJSONArray("segments");
        for (int i = 0; ranges != null && i < ranges.length(); i++) {
            JSONObject segment = ranges.optJSONObject(i);
            if (segment == null || !contains(segment, n)) continue;
            if (explicit != null
                    || ("season".equals(kind)
                            && segment.optInt("season") != scope.optInt("season"))) return "";
            explicit =
                    String.format(
                            Locale.ROOT,
                            "s%02d-e%03d",
                            segment.optInt("season"),
                            segment.optInt("first") + n - segment.optInt("from"));
        }
        return explicit == null ? "" : explicit;
    }
}
