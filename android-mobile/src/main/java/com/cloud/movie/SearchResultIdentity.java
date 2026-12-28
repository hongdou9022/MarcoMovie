package com.cloud.movie;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Conservative grouping for display only. Each source hit remains independently accessible. */
final class SearchResultIdentity {
    private SearchResultIdentity() {}

    // Display candidates only: no persistence, no network, no implication that two clocks are
    // interchangeable.
    private static String clean(String s) {
        return java.text.Normalizer.normalize(s == null ? "" : s, java.text.Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    private static final java.util.regex.Pattern SEASON =
            java.util.regex.Pattern.compile(
                    "(?i)(?:第\\s*([零〇一二两三四五六七八九十百\\d]+)\\s*季|(?<![a-z0-9])(?:season\\s*|s)0*(\\d{1,3})(?![a-z0-9]))");

    private static String title(Cms.Video v) {
        String s = SEASON.matcher(clean(v.title)).replaceAll(" ");
        return s.replaceAll(
                        "(?i)(?:\\[|【|\\()?\\s*(?:2160p|1080p|720p|4k|超清|高清|国语版?|粤语版?|双语版?|更新至\\s*第?\\s*\\d+\\s*[集话期])\\s*(?:\\]|】|\\))?\\s*$",
                        "")
                .replaceAll("[\\s\\p{Punct}·]+", "");
    }

    private static int season(Cms.Video v) {
        return HistoryResumeMatcher.extractSeasonNumber(clean(v.title));
    }

    private static String id(String val, String regex) {
        String x = clean(val);
        return x.matches(regex) ? x : "";
    }

    private static boolean clash(String x, String y) {
        return !x.isEmpty() && !y.isEmpty() && !x.equals(y);
    }

    private static java.util.Set<String> names(String list) {
        java.util.Set<String> r = new java.util.HashSet<>();
        for (String n : clean(list).split("[,，、/;；|]+")) {
            n = n.trim();
            if (n.length() > 0 && !"未知".equals(n) && !"暂无".equals(n) && !"unknown".equals(n))
                r.add(n);
        }
        return r;
    }

    private static boolean overlap(String a, String b, int n) {
        java.util.Set<String> x = names(a);
        x.retainAll(names(b));
        return x.size() >= n;
    }

    private static boolean extra(Cms.Video v) {
        return (clean(v.title) + " " + clean(v.tag))
                .matches(".*(?:访谈|采访|预告|花絮|总集篇|幕后|特典|trailer|interview|making.of).*");
    }

    private static final java.util.regex.Pattern EDITION_TAG =
            java.util.regex.Pattern.compile(
                    "番外|特[别別]篇|导演版|导演剪辑|剪辑版|精简版|加长版|director[’']?s?[ ._-]+cut|extended[ ._-]+cut");

    private static String editionTag(Cms.Video v) {
        String tag = clean(v.tag);
        return EDITION_TAG.matcher(tag).find() ? tag : "";
    }

    static boolean same(Cms.Video a, Cms.Video b) {
        if (a == null
                || b == null
                || extra(a) != extra(b)
                || title(a).isEmpty()
                || !title(a).equals(title(b))) return false;
        int s = season(a);
        if (s != season(b) || !editionTag(a).equals(editionTag(b))) return false;
        String ax = id(a.doubanId, "\\d{5,12}"),
                bx = id(b.doubanId, "\\d{5,12}"),
                at = id(a.tmdbSeriesId, "[1-9]\\d{0,9}"),
                bt = id(b.tmdbSeriesId, "[1-9]\\d{0,9}"),
                am = id(a.tmdbMovieId, "[1-9]\\d{0,9}"),
                bm = id(b.tmdbMovieId, "[1-9]\\d{0,9}");
        String ay = id(a.year, "(?:19|20)\\d{2}"), by = id(b.year, "(?:19|20)\\d{2}");
        if (clash(ax, bx)
                || clash(at, bt)
                || clash(am, bm)
                || clash(ay, by)
                || !at.isEmpty() && !bm.isEmpty()
                || !am.isEmpty() && !bt.isEmpty()) return false;
        boolean
                strong =
                        !ax.isEmpty() && ax.equals(bx)
                                || !at.isEmpty() && at.equals(bt)
                                || !am.isEmpty() && am.equals(bm),
                bothYear = !ay.isEmpty() && ay.equals(by);
        boolean directors = overlap(a.director, b.director, 1), cast = overlap(a.actor, b.actor, 2);
        if (!strong
                && !names(a.director).isEmpty()
                && !names(b.director).isEmpty()
                && !directors
                && !cast) return false;
        if (strong) return s > 0 || bothYear || directors || !am.isEmpty();
        return (s > 0 && bothYear && ((ax + bx + at + bt + am + bm).isEmpty() || directors || cast))
                || (directors && (bothYear || s > 0 && cast));
    }

    static String key(Cms.Video v) {
        if (v == null) return "";
        int s = season(v);
        String tag =
                id(v.doubanId, "\\d{5,12}")
                        + "|"
                        + id(v.tmdbSeriesId, "[1-9]\\d{0,9}")
                        + "|"
                        + id(v.tmdbMovieId, "[1-9]\\d{0,9}");
        return s > 0 && !tag.equals("||") ? title(v) + "|" + s + "|" + tag : "";
    }

    interface VideoOf<T> {
        Cms.Video video(T item);
    }

    static <T> List<List<T>> group(List<T> hits, VideoOf<T> get) {
        List<List<T>> out = new ArrayList<>();
        Map<String, List<List<T>>> buckets = new LinkedHashMap<>();
        for (T h : hits) {
            Cms.Video v = get.video(h);
            String titleKey = v == null ? "" : title(v);
            List<List<T>> candidates = buckets.get(titleKey);
            if (candidates == null) {
                candidates = new ArrayList<>();
                buckets.put(titleKey, candidates);
            }
            List<T> selected = null;
            for (List<T> g : candidates) {
                boolean ok = true;
                for (T member : g)
                    if (!same(get.video(member), v)) {
                        ok = false;
                        break;
                    }
                if (ok) {
                    if (selected != null) {
                        selected = null;
                        break;
                    }
                    selected = g;
                }
            }
            if (selected == null) {
                selected = new ArrayList<>();
                candidates.add(selected);
                out.add(selected);
            }
            selected.add(h);
        }
        return out;
    }
}
