package com.cloud.movie;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Manual v2 edits. Only confirmed coordinates and revision references leave the device. */
final class MobileSourceRules {
    private static final Pattern LINE =
            Pattern.compile("(\\d{1,7})-(\\d{1,7})\\s+(\\d{1,3})\\s+(\\d{1,7})");
    private static final Pattern EP =
            Pattern.compile("s(\\d{1,3})-?e(\\d{1,7})", Pattern.CASE_INSENSITIVE);

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }

    static JSONObject scope(JSONObject source) throws JSONException {
        JSONObject scope = source.optJSONObject("scope");
        return scope == null ? new JSONObject().put("kind", "whole") : scope;
    }

    static String scopeLabel(JSONObject source) {
        JSONObject sc = source.optJSONObject("scope");
        if (sc == null || "whole".equals(sc.optString("kind"))) return "全部";
        if ("season".equals(sc.optString("kind"))) return "第 " + sc.optInt("season") + " 季";
        return ("date".equals(sc.optString("kind")) ? "日期 " : "总集 ")
                + sc.optString("from")
                + "–"
                + sc.optString("to");
    }

    private static String editionKind(JSONObject media, String edition) {
        if ("main".equals(edition)) return "main";
        JSONObject profile = media.optJSONObject("profile");
        JSONArray editions = profile == null ? null : profile.optJSONArray("editions");
        for (int i = 0; editions != null && i < editions.length(); i++) {
            JSONObject item = editions.optJSONObject(i);
            if (item != null && edition.equals(item.optString("editionId")))
                return item.optString("kind");
        }
        return "";
    }

    static boolean eligible(JSONObject media, String edition) {
        return media != null
                && !media.optString("mediaId").isEmpty()
                && media.optLong("_rev") > 0
                && !editionKind(media, edition).isEmpty();
    }

    private static String verifiedSeriesId(JSONObject media, String namespace) {
        JSONObject profile = media.optJSONObject("profile"),
                ids = media.optJSONObject("externalIds");
        JSONObject provenance = profile == null ? null : profile.optJSONObject("idProvenance");
        JSONObject proof = provenance == null ? null : provenance.optJSONObject(namespace);
        return ids != null && proof != null && "series".equals(proof.optString("type"))
                ? ids.optString(namespace)
                : "";
    }

    private static void compatible(JSONObject origin, JSONObject target, String edition) {
        require(editionKind(origin, edition).equals(editionKind(target, edition)), "所选影片的版本类型不同");
        String a = origin.optString("mediaType", "other"),
                b = target.optString("mediaType", "other");
        require(a.equals(b) || "other".equals(a) || "other".equals(b), "所选影片的内容类型不同");
        for (String namespace : new String[] {"tmdb", "imdb", "douban"}) {
            String id = verifiedSeriesId(origin, namespace),
                    other = verifiedSeriesId(target, namespace);
            require(id.isEmpty() || other.isEmpty() || id.equals(other), "已核实的总剧编号冲突，请核对来源");
        }
    }

    /** Recheck each observed entity before sending a queued draft. Never rebase it. */
    static boolean current(JSONObject op, JSONObject source, List<JSONObject> media, long observed)
            throws JSONException {
        if (source == null
                || !"active".equals(source.optString("status", "active"))
                || !op.getString("sourceId").equals(source.optString("sourceId"))
                || !op.getString("mediaId").equals(source.optString("mediaId"))
                || op.getLong("baseRevision") != source.optLong("_rev")
                || source.optLong("_rev") > observed) return false;
        JSONArray parts = op.optJSONArray("parts");
        if (parts == null
                ? !"source.map".equals(op.optString("type")) || media.size() != 1
                : !"source.split".equals(op.optString("type"))
                        || parts.length() != media.size()
                        || parts.length() < 2
                        || parts.length() > 5) return false;
        int kept = 0;
        for (int i = 0; i < media.size(); i++) {
            JSONObject target = media.get(i), ref = parts == null ? op : parts.getJSONObject(i);
            if (!eligible(target, source.optString("editionId", "main"))
                    || !ref.getString("mediaId").equals(target.getString("mediaId"))
                    || ref.getLong("mediaRevision") != target.getLong("_rev")
                    || target.getLong("_rev") > observed) return false;
            if (ref.getString("mediaId").equals(source.getString("mediaId"))) kept++;
        }
        return kept == 1;
    }

    private static JSONObject start(JSONObject source, String type) throws JSONException {
        require(
                "active".equals(source.optString("status", "active")) && source.optLong("_rev") > 0,
                "来源已变更或有争议，请先核实");
        return LibraryWire.op(type, source.getString("mediaId"), source.getLong("_rev"))
                .put("sourceId", source.getString("sourceId"));
    }

    private static void season(JSONObject media, int n) {
        require(
                n >= 1 && n <= 999 && (media.isNull("season") || media.optInt("season") == n),
                "季号必须在 1–999 内，且与已知季号一致");
    }

    private static JSONArray evidence() {
        return new JSONArray().put("manual").put("confirmed_mapping");
    }

    private static JSONObject segment(String value, JSONObject media) throws JSONException {
        Matcher m = LINE.matcher(value);
        require(m.matches(), "每行填写总集起止、目标季和起始集，如 13-24 2 1");
        int from = Integer.parseInt(m.group(1)), to = Integer.parseInt(m.group(2));
        int season = Integer.parseInt(m.group(3)), first = Integer.parseInt(m.group(4));
        require(
                from > 0
                        && from <= to
                        && to <= 1000000
                        && first > 0
                        && first + to - from <= 1000000,
                "集数范围无效，请检查起止顺序和上限");
        season(media, season);
        return new JSONObject()
                .put("from", from)
                .put("to", to)
                .put("season", season)
                .put("first", first);
    }

    private static boolean overlap(int from, int to, int otherFrom, int otherTo) {
        return from <= otherTo && otherFrom <= to;
    }

    private static int last(JSONObject s) {
        return s.optInt("first") + s.optInt("to") - s.optInt("from");
    }

    private static void validateOrigin(String key, JSONObject sc) {
        String kind = sc.optString("kind");
        if ("date".equals(kind)) {
            require(
                    key.matches("20\\d{6}(?:-(?:a|b|full|pure|extra))?")
                            && day(key.substring(0, 8))
                            && key.substring(0, 8).compareTo(sc.optString("from")) >= 0
                            && key.substring(0, 8).compareTo(sc.optString("to")) <= 0,
                    "日期例外无效或超出来源范围");
        } else if ("absolute".equals(kind)) {
            int n = MobileEpisodeScope.num(key);
            require(
                    key.equals(String.valueOf(n)) && n >= sc.optInt("from") && n <= sc.optInt("to"),
                    "总集例外必须是范围内的原站集号");
        } else if ("season".equals(kind)) {
            Matcher m = EP.matcher(key);
            require(
                    m.matches()
                            && Integer.parseInt(m.group(1)) == sc.optInt("season")
                            && key.equals(MobileEpisodeScope.nice(key, "")),
                    "请填写本季规范来源键，如 s02-e005");
        } else {
            require(
                    key.equals(MobileEpisodeScope.coordinate(row(key))),
                    "请填写规范来源键，如 17、s02-e005 或 d20261218-a");
        }
    }

    private static JSONObject row(String episode) {
        try {
            return new JSONObject().put("episode", episode);
        } catch (JSONException invalid) {
            throw new IllegalArgumentException("来源分集无效");
        }
    }

    private static boolean day(String value) {
        return value.matches("20\\d{6}")
                && ("d" + value).equals(MobileEpisodeScope.nice(value, ""));
    }

    private static JSONObject mapping(JSONObject sc, JSONObject media, String lines, String pairs)
            throws JSONException {
        String kind = sc.getString("kind");
        JSONArray segments = new JSONArray(), exceptions = new JSONArray();
        for (String raw : lines.split("\n")) {
            if (raw.trim().isEmpty()) continue;
            require(segments.length() < 8, "连续区间最多 8 段");
            require(
                    "whole".equals(kind) || "absolute".equals(kind) || "season".equals(kind),
                    "按日期绑定时，请使用单集例外");
            JSONObject s = segment(raw.trim(), media);
            int a = s.getInt("from"), b = s.getInt("to");
            if ("season".equals(kind))
                require(sc.getInt("season") == s.getInt("season"), "区间必须属于原站标明的季");
            if ("absolute".equals(kind))
                require(a >= sc.getInt("from") && b <= sc.getInt("to"), "区间超出来源范围");
            for (int i = 0; i < segments.length(); i++) {
                JSONObject prev = segments.getJSONObject(i);
                require(
                        !overlap(a, b, prev.getInt("from"), prev.getInt("to"))
                                && (s.getInt("season") != prev.getInt("season")
                                        || !overlap(
                                                s.getInt("first"),
                                                last(s),
                                                prev.getInt("first"),
                                                last(prev))),
                        "原站总集或目标集不能重叠");
            }
            segments.put(s);
        }
        Set<String> keys = new HashSet<>();
        for (String raw : pairs.split("\n")) {
            if (raw.trim().isEmpty()) continue;
            require(exceptions.length() < 16, "单集例外最多 16 条");
            String[] pair = raw.trim().split("\\s+");
            require(
                    pair.length == 2
                            && pair[0].matches("[A-Za-z0-9._-]{1,64}")
                            && pair[1].matches("[A-Za-z0-9._-]{1,64}"),
                    "每行填写原站集键和目标集键，用空格分开");
            String from = pair[0], to = pair[1];
            require(keys.add(from) && keys.add(to), "单集例外不可重复或相互引用");
            validateOrigin(from, sc);
            Matcher target = EP.matcher(to);
            int n = MobileEpisodeScope.num(from), destSeason = -1, destEpisode = -1;
            if ("season".equals(kind))
                n = MobileEpisodeScope.num(from.substring(from.indexOf("-e") + 2));
            if (target.matches()) {
                destSeason = Integer.parseInt(target.group(1));
                destEpisode = Integer.parseInt(target.group(2));
                season(media, destSeason);
                if ("season".equals(kind)) require(sc.getInt("season") == destSeason, "单集例外不可跨季");
                require(destEpisode > 0 && destEpisode <= 1000000, "目标集号无效");
            }
            if (to.matches("d\\d{8}.*")) require(day(to.substring(1, 9)), "目标日期无效");
            for (int i = 0; i < segments.length(); i++) {
                JSONObject s = segments.getJSONObject(i);
                require(
                        !(n >= s.getInt("from") && n <= s.getInt("to"))
                                && !(s.getInt("season") == destSeason
                                        && destEpisode >= s.getInt("first")
                                        && destEpisode <= last(s)),
                        "例外与连续区间重叠，请先拆开区间");
            }
            exceptions.put(new JSONObject().put("from", from).put("to", to));
        }
        String mode =
                segments.length() > 0
                        ? "linear"
                        : exceptions.length() > 0 ? "explicit" : "identity";
        return new JSONObject()
                .put("formatVersion", 1)
                .put("mode", mode)
                .put("segments", segments)
                .put("exceptions", exceptions);
    }

    private static void limit(
            JSONObject source, JSONObject scope, JSONObject mapping, boolean split)
            throws JSONException {
        JSONObject extra =
                new JSONObject()
                        .put("scope", scope)
                        .put("mapping", mapping)
                        .put("status", "active")
                        .put("ruleVersion", split ? source.optInt("ruleVersion", 1) : 1)
                        .put("evidence", evidence());
        if (!split && source.has("reasonCode")) extra.put("reasonCode", source.get("reasonCode"));
        require(
                extra.toString().getBytes(StandardCharsets.UTF_8).length <= 2048,
                "映射超过 2 KiB，请缩小已核实范围");
    }

    static JSONObject map(JSONObject source, JSONObject media, String segments, String exceptions)
            throws JSONException {
        JSONObject op = start(source, "source.map");
        require(
                eligible(media, source.optString("editionId", "main"))
                        && source.getString("mediaId").equals(media.getString("mediaId")),
                "原影片或版本已变化");
        JSONObject sc = scope(source), mapping = mapping(sc, media, segments, exceptions);
        limit(source, sc, mapping, false);
        return op.put("mediaRevision", media.getLong("_rev"))
                .put("mapping", mapping)
                .put("ruleVersion", 1)
                .put("evidence", evidence());
    }

    private static JSONObject partScope(String kind, JSONObject media, String range)
            throws JSONException {
        JSONObject sc = new JSONObject().put("kind", kind);
        if ("absolute".equals(kind)) {
            JSONObject s = segment(range, media);
            return sc.put("from", s.getInt("from")).put("to", s.getInt("to"));
        }
        if ("season".equals(kind)) {
            require(range.matches("\\d{1,3}"), "填写来源的明确季号");
            int n = Integer.parseInt(range);
            season(media, n);
            return sc.put("season", n);
        }
        require(
                "date".equals(kind) && range.matches("\\d{8}-\\d{8}"),
                "请填写日期范围，如 20260101-20261231");
        String from = range.substring(0, 8), to = range.substring(9);
        require(day(from) && day(to) && from.compareTo(to) <= 0, "请检查日期和起止顺序");
        return sc.put("from", from).put("to", to);
    }

    static JSONObject split(JSONObject source, JSONObject[] targets, String kind, String[] ranges)
            throws JSONException {
        JSONObject op = start(source, "source.split");
        JSONObject prev = scope(source);
        require(
                targets.length >= 2 && targets.length <= 5 && targets.length == ranges.length,
                "一次拆分需要 2–5 段");
        require(
                "whole".equals(prev.optString("kind"))
                        || kind.equals(prev.optString("kind")) && !"season".equals(kind),
                "只能在原有的总集或日期范围内拆分");
        JSONArray parts = new JSONArray();
        int kept = 0;
        JSONObject origin = null;
        for (int i = 0; i < targets.length; i++) {
            JSONObject media = targets[i];
            require(eligible(media, source.optString("editionId", "main")), "请为每段选择已存在的同版影片");
            if (media.getString("mediaId").equals(source.getString("mediaId"))) {
                kept++;
                origin = media;
            }
            String value = ranges[i].trim();
            JSONObject sc = partScope(kind, media, value);
            JSONObject rule = mapping(sc, media, "absolute".equals(kind) ? value : "", "");
            limit(source, sc, rule, true);
            if (kind.equals(prev.optString("kind")))
                require(
                        sc.getInt("from") >= prev.getInt("from")
                                && sc.getInt("to") <= prev.getInt("to"),
                        "拆分超出原有范围");
            for (int j = 0; j < parts.length(); j++) {
                JSONObject other = parts.getJSONObject(j).getJSONObject("scope");
                require(
                        "season".equals(kind)
                                ? sc.getInt("season") != other.getInt("season")
                                : !overlap(
                                        sc.getInt("from"),
                                        sc.getInt("to"),
                                        other.getInt("from"),
                                        other.getInt("to")),
                        "拆分范围不能重叠，首尾均包含在内");
            }
            parts.put(
                    new JSONObject()
                            .put("mediaId", media.getString("mediaId"))
                            .put("mediaRevision", media.getLong("_rev"))
                            .put("scope", sc)
                            .put("mapping", rule)
                            .put("matchType", "confirmed")
                            .put("evidence", evidence()));
        }
        require(kept == 1, "必须且只能保留原影片一段");
        for (JSONObject media : targets)
            compatible(origin, media, source.optString("editionId", "main"));
        return op.put("parts", parts);
    }
}
