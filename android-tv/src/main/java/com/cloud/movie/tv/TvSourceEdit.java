package com.cloud.movie.tv;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Manual TV edits. Inputs come from one account's snapshot, never search results. */
final class TvSourceEdit {
    private static final Pattern SEASON_EPISODE = Pattern.compile("(?i)^s(\\d+)-?e(\\d+)$");
    private static final int MAX_NUMBER = 1000000;

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    static int number(String value) {
        int n = value.matches("[0-9]{1,7}") ? Integer.parseInt(value) : 0;
        require(n > 0 && n <= MAX_NUMBER, "请填写 1 到 1000000 之间的整数");
        return n;
    }

    static JSONObject absolute(int from, int to) throws JSONException {
        return new JSONObject().put("kind", "absolute").put("from", from).put("to", to);
    }

    static JSONObject mapping(String mode, JSONArray segments, JSONArray exceptions)
            throws JSONException {
        return new JSONObject()
                .put("formatVersion", 1)
                .put("mode", mode)
                .put("segments", segments)
                .put("exceptions", exceptions);
    }

    static JSONObject linear(int from, int to, int season, int first) throws JSONException {
        JSONObject segment =
                new JSONObject()
                        .put("from", from)
                        .put("to", to)
                        .put("season", season)
                        .put("first", first);
        return mapping("linear", new JSONArray().put(segment), new JSONArray());
    }

    static JSONObject scope(JSONObject source) throws JSONException {
        JSONObject scope = source.optJSONObject("scope");
        return scope == null ? new JSONObject().put("kind", "whole") : scope;
    }

    private static boolean date(String day) {
        return day.matches("20[0-9]{6}") && ("d" + day).equals(TvSourceEdition.canonical(day, ""));
    }

    private static int season(int n) {
        require(n > 0 && n <= 999, "季号应为 1 到 999");
        return n;
    }

    private static void checkSeason(int n, int known) {
        require(known <= 0 || known == n, "目标季号与影片资料不符");
    }

    private static void checkScope(JSONObject s) throws JSONException {
        switch (s.getString("kind")) {
            case "whole":
                return;
            case "season":
                season(s.getInt("season"));
                return;
            case "date":
                require(date(s.getString("from")) && date(s.getString("to")), "日期应为有效的 8 位年月日");
                require(s.getString("from").compareTo(s.getString("to")) <= 0, "结束日期早于开始日期");
                return;
            case "absolute":
                require(number(s.optString("from")) <= number(s.optString("to")), "末集不能早于首集");
                return;
            default:
                throw new IllegalArgumentException("不支持此范围");
        }
    }

    private static boolean overlaps(int from, int to, int otherFrom, int otherTo) {
        return from <= otherTo && otherFrom <= to;
    }

    private static void checkSegment(JSONObject s, JSONObject media, JSONArray segments, int i)
            throws JSONException {
        String kind = s.getString("kind");
        require(!"date".equals(kind), "日期范围请按单集指定");
        JSONObject seg = segments.getJSONObject(i);
        int from = number(seg.optString("from")), to = number(seg.optString("to"));
        int season = season(seg.getInt("season")), first = number(seg.optString("first"));
        int last = first + to - from;
        require(from <= to && last <= MAX_NUMBER, "请核对原站和目标集号范围");
        checkSeason(season, media.optInt("season"));
        if ("season".equals(kind)) checkSeason(season, s.getInt("season"));
        if ("absolute".equals(kind)) {
            require(s.getInt("from") <= from && s.getInt("to") >= to, "超出来源范围");
        }
        for (int j = 0; j < i; j++) {
            JSONObject prev = segments.getJSONObject(j);
            int a = prev.getInt("from"), b = prev.getInt("to"), start = prev.getInt("first");
            require(!overlaps(from, to, a, b), "原站区间重叠");
            require(
                    season != prev.getInt("season") || !overlaps(first, last, start, start + b - a),
                    "目标区间重叠");
        }
    }

    private static void checkException(
            JSONObject s, JSONObject media, JSONArray segments, JSONObject e) throws JSONException {
        String from = e.getString("from"), to = e.getString("to");
        require(
                from.matches("[A-Za-z0-9._-]{1,64}") && to.matches("[A-Za-z0-9._-]{1,64}"),
                "集键限 1 到 64 位字母、数字、点、横线或下划线");
        String kind = s.getString("kind");
        int n = -1;
        if ("date".equals(kind)) {
            require(
                    from.matches("[0-9]{8}(-(?:a|b|full|extra|pure))?")
                            && date(from.substring(0, 8)),
                    "日期请用 20261218 或 20261218-a 格式");
        } else if ("season".equals(kind)) {
            Matcher input = SEASON_EPISODE.matcher(from);
            require(
                    input.matches() && from.equals(TvSourceEdition.canonical(from, "")),
                    "原站集键需带季号，如 s02-e005");
            n = number(input.group(2));
        } else if (from.matches("[0-9]+")) {
            n = number(from);
            require(Integer.toString(n).equals(from), "原站集号不要补零");
        } else {
            require(
                    from.equals(TvSourceEdition.sourceKey(new JSONObject().put("episode", from))),
                    "请使用原站规范集键，如 s02-e005");
        }
        require(
                !TvSourceEdition.resolve(new JSONObject().put("scope", s), from, "in").isEmpty(),
                "原站集键超出来源范围");
        Matcher target = SEASON_EPISODE.matcher(to);
        int season = -1, episode = -1;
        if (target.matches()) {
            season = season(number(target.group(1)));
            episode = number(target.group(2));
            checkSeason(season, media.optInt("season"));
        }
        if (to.matches("d[0-9]{8}.*")) {
            require(
                    to.matches("d[0-9]{8}(-(?:a|b|full|extra|pure))?") && date(to.substring(1, 9)),
                    "目标日期或分段无效");
        }
        for (int i = 0; i < segments.length(); i++) {
            JSONObject seg = segments.getJSONObject(i);
            int a = seg.getInt("from"), b = seg.getInt("to"), first = seg.getInt("first");
            require(n < a || n > b, "此集已在原站区间内，请先分开连续区间");
            require(
                    season != seg.getInt("season") || episode < first || episode > first + b - a,
                    "目标集已在连续区间内");
        }
    }

    static void validate(JSONObject s, JSONObject media, JSONObject m) throws JSONException {
        checkScope(s);
        if ("season".equals(s.getString("kind")))
            checkSeason(s.getInt("season"), media.optInt("season"));
        JSONArray segments = m.getJSONArray("segments"), exceptions = m.getJSONArray("exceptions");
        String mode = m.getString("mode");
        require(
                m.getInt("formatVersion") == 1
                        && mode.matches("identity|date|linear|explicit|range|special"),
                "无法编辑该映射格式");
        require((segments.length() > 0) == "linear".equals(mode), "连续映射需要区间");
        require(!"explicit".equals(mode) || exceptions.length() > 0, "请先指定分集");
        require(segments.length() <= 8 && exceptions.length() <= 16, "最多 8 个连续区间和 16 个单集例外");
        for (int i = 0; i < segments.length(); i++) checkSegment(s, media, segments, i);
        Set<String> from = new HashSet<>(), to = new HashSet<>();
        for (int i = 0; i < exceptions.length(); i++) {
            JSONObject e = exceptions.getJSONObject(i);
            checkException(s, media, segments, e);
            require(from.add(e.getString("from")) && to.add(e.getString("to")), "原站或目标集键重复");
        }
        require(java.util.Collections.disjoint(from, to), "集键不能重复或循环引用");
    }

    private static String editionKind(JSONObject media, String edition) {
        if ("main".equals(edition)) return "main";
        JSONObject profile = media.optJSONObject("profile");
        JSONArray editions = profile == null ? null : profile.optJSONArray("editions");
        for (int i = 0; editions != null && i < editions.length(); i++) {
            JSONObject entry = editions.optJSONObject(i);
            if (entry != null && edition.equals(entry.optString("editionId")))
                return entry.optString("kind");
        }
        return "";
    }

    static boolean eligible(JSONObject original, JSONObject target, String edition) {
        String kind = editionKind(original, edition);
        if (kind.isEmpty() || !kind.equals(editionKind(target, edition))) return false;
        String type = original.optString("mediaType"), other = target.optString("mediaType");
        if (!type.equals(other) && !"other".equals(type) && !"other".equals(other)) return false;
        JSONObject a = original.optJSONObject("externalIds"),
                b = target.optJSONObject("externalIds");
        if (a != null && b != null) {
            for (String key : new String[] {"tmdb", "douban", "imdb"}) {
                if (!a.isNull(key) && !b.isNull(key) && !a.optString(key).equals(b.optString(key)))
                    return false;
            }
        }
        return true;
    }

    private static JSONArray evidence() {
        return new JSONArray().put("manual").put("confirmed_mapping");
    }

    private static JSONObject op(String type, JSONObject source, long observed)
            throws JSONException {
        long rev = source.getLong("_rev");
        require(rev > 0 && rev <= observed, "来源已更新，请重新选择");
        require("active".equals(source.optString("status", "active")), "请先核实此来源");
        return LibraryWire.op(type, source.getString("mediaId"), rev)
                .put("sourceId", source.getString("sourceId"))
                .put("observedRevision", observed);
    }

    private static void size(JSONObject s, JSONObject mapping, JSONObject source)
            throws JSONException {
        JSONObject extra =
                new JSONObject()
                        .put("scope", s)
                        .put("mapping", mapping)
                        .put("ruleVersion", source.optInt("ruleVersion", 1))
                        .put("status", "active")
                        .put("evidence", evidence())
                        .put("reasonCode", source.opt("reasonCode"));
        require(
                extra.toString().getBytes(StandardCharsets.UTF_8).length <= 2048,
                "范围与映射超过 2 KiB，请缩短后重试");
    }

    static JSONObject map(JSONObject source, JSONObject media, long observed, JSONObject mapping)
            throws JSONException {
        JSONObject s = scope(source);
        require(
                source.getString("mediaId").equals(media.getString("mediaId"))
                        && media.getLong("_rev") > 0
                        && media.getLong("_rev") <= observed
                        && !editionKind(media, source.optString("editionId", "main")).isEmpty(),
                "影片或版本已变化");
        validate(s, media, mapping);
        size(s, mapping, source);
        return op("source.map", source, observed)
                .put("mediaRevision", media.getLong("_rev"))
                .put("mapping", mapping)
                .put("ruleVersion", 1)
                .put("evidence", evidence());
    }

    static JSONObject part(JSONObject media, JSONObject scope, JSONObject mapping)
            throws JSONException {
        validate(scope, media, mapping);
        return new JSONObject()
                .put("mediaId", media.getString("mediaId"))
                .put("mediaRevision", media.getLong("_rev"))
                .put("scope", scope)
                .put("mapping", mapping)
                .put("matchType", "confirmed")
                .put("evidence", evidence());
    }

    static JSONObject split(JSONObject source, long observed, JSONArray parts)
            throws JSONException {
        require(parts.length() >= 2 && parts.length() <= 5, "请选择 2 到 5 段");
        JSONObject prior = scope(source);
        String parent = prior.getString("kind");
        Set<String> media = new HashSet<>();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.getJSONObject(i), s = p.getJSONObject("scope");
            require(media.add(p.getString("mediaId")), "每部影片请只指定一段");
            require(
                    p.getLong("mediaRevision") > 0 && p.getLong("mediaRevision") <= observed,
                    "目标影片已更新，请重新选择");
            checkScope(s);
            String kind = s.getString("kind");
            require(!"whole".equals(kind), "请明确指定范围");
            if (!"whole".equals(parent)) {
                require(
                        parent.equals(kind)
                                && !"season".equals(kind)
                                && s.getInt("from") >= prior.getInt("from")
                                && s.getInt("to") <= prior.getInt("to"),
                        "不得超出原范围或改变类型");
            }
            for (int j = 0; j < i; j++) {
                JSONObject prev = parts.getJSONObject(j).getJSONObject("scope");
                require(prev.getString("kind").equals(kind), "各段的范围类型应相同");
                require(
                        "season".equals(kind)
                                ? prev.getInt("season") != s.getInt("season")
                                : !overlaps(
                                        prev.getInt("from"),
                                        prev.getInt("to"),
                                        s.getInt("from"),
                                        s.getInt("to")),
                        "原站范围不能重叠");
            }
            size(s, p.getJSONObject("mapping"), source);
        }
        require(media.contains(source.getString("mediaId")), "必须保留一段给原影片");
        return op("source.split", source, observed).put("parts", parts);
    }
}
