package com.cloud.movie.tv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Conservative grouping for display only. Each source hit remains independently accessible. */
final class SearchResultIdentity {
    private SearchResultIdentity() {}

    private static String normal(String s) {
        return java.text.Normalizer.normalize(s == null ? "" : s, java.text.Normalizer.Form.NFKC)
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    private static final java.util.regex.Pattern EDITION_TAG =
            java.util.regex.Pattern.compile(
                    "番外|特[别別]篇|导演版|导演剪辑|剪辑版|精简版|加长版|extended[ ._-]+cut|director['’]?s?[ ._-]+cut");

    private static final class Token {
        final String title, year, db, tv, film, editionTag;
        final int season;
        final boolean extra;
        final java.util.Set<String> people, makers;

        Token(Cms.Video v) {
            String raw = normal(v.title);
            season = HistoryResumeMatcher.extractSeasonNumber(raw);
            raw =
                    raw.replaceAll(
                            "(?i)第\\s*[零〇一二两三四五六七八九十百0-9]+\\s*季|(?<![a-z0-9])(?:season\\s*|s)0*[0-9]{1,3}(?![a-z0-9])",
                            " ");
            raw =
                    raw.replaceAll(
                            "(?i)[\\s\\[【(]*(?:2160p|1080p|720p|4k|高清|超清|国语版?|粤语版?|双语版?|更新至\\s*第?\\s*\\d+\\s*[集期话])[\\s\\]】)]*$",
                            "");
            title = raw.replaceAll("[\\s\\p{Punct}·]+", "");
            year = valid(v.year, "(?:19|20)\\d{2}");
            db = valid(v.doubanId, "\\d{5,12}");
            tv = valid(v.tmdbSeriesId, "[1-9]\\d{0,9}");
            film = valid(v.tmdbMovieId, "[1-9]\\d{0,9}");
            extra =
                    (normal(v.title) + " " + normal(v.tag))
                            .matches(".*(?:预告|访谈|采访|幕后|花絮|特典|总集篇|trailer|interview|making.of).*");
            String tag = normal(v.tag);
            editionTag = EDITION_TAG.matcher(tag).find() ? tag : "";
            people = parts(v.actor);
            makers = parts(v.director);
        }

        private static String valid(String s, String re) {
            s = normal(s);
            return s.matches(re) ? s : "";
        }

        private static java.util.Set<String> parts(String s) {
            java.util.Set<String> r = new java.util.LinkedHashSet<>();
            for (String q : normal(s).split("[/|,，;；、]+"))
                if (!q.trim().isEmpty() && !q.trim().matches("未知|暂无|unknown")) r.add(q.trim());
            return r;
        }

        int namespace(String a, String b) {
            return a.isEmpty() || b.isEmpty() ? 0 : a.equals(b) ? 1 : -1;
        }

        boolean matches(Token b) {
            int d = namespace(db, b.db),
                    t = namespace(tv, b.tv),
                    f = namespace(film, b.film),
                    y = namespace(year, b.year);
            if (title.isEmpty()
                    || !title.equals(b.title)
                    || season != b.season
                    || extra != b.extra
                    || !editionTag.equals(b.editionTag)
                    || Math.min(Math.min(d, t), Math.min(f, y)) < 0
                    || (!tv.isEmpty() && !b.film.isEmpty())
                    || (!film.isEmpty() && !b.tv.isEmpty())) return false;
            boolean director = !java.util.Collections.disjoint(makers, b.makers);
            int cast = 0;
            for (String n : people) if (b.people.contains(n)) cast++;
            if (d + t + f > 0) return season > 0 || y == 1 || director || !film.isEmpty();
            if (!makers.isEmpty() && !b.makers.isEmpty() && !director && cast < 2) return false;
            boolean missing =
                    db.isEmpty()
                            && b.db.isEmpty()
                            && tv.isEmpty()
                            && b.tv.isEmpty()
                            && film.isEmpty()
                            && b.film.isEmpty();
            return season > 0 && y == 1 && (missing || director || cast >= 2)
                    || director && (y == 1 || season > 0 && cast >= 2);
        }
    }

    static String key(Cms.Video v) {
        if (v == null) return "";
        Token t = new Token(v);
        return t.season > 0 && !(t.db + t.tv + t.film).isEmpty()
                ? t.title + "|" + t.season + "|" + t.db + "|" + t.tv + "|" + t.film
                : "";
    }

    static boolean same(Cms.Video a, Cms.Video b) {
        return a != null && b != null && new Token(a).matches(new Token(b));
    }

    interface VideoOf<T> {
        Cms.Video video(T item);
    }

    static <T> List<List<T>> group(List<T> hits, VideoOf<T> get) {
        final List<List<T>> groups = new ArrayList<>();
        final Map<String, List<Integer>> byTitle = new LinkedHashMap<>();
        final List<List<Token>> facts = new ArrayList<>();
        for (T h : hits) {
            Cms.Video v = get.video(h);
            if (v == null) {
                List<T> lone = new ArrayList<>();
                lone.add(h);
                groups.add(lone);
                facts.add(new ArrayList<>());
                continue;
            }
            Token t = new Token(v);
            List<Integer> possible = byTitle.get(t.title);
            if (possible == null) {
                possible = new ArrayList<>();
                byTitle.put(t.title, possible);
            }
            int dest = -1;
            for (int i : possible) {
                boolean agree = true;
                for (Token old : facts.get(i))
                    if (!old.matches(t)) {
                        agree = false;
                        break;
                    }
                if (agree) {
                    if (dest != -1) {
                        dest = -1;
                        break;
                    }
                    dest = i;
                }
            }
            if (dest == -1) {
                dest = groups.size();
                facts.add(new ArrayList<>());
                groups.add(new ArrayList<>());
                possible.add(dest);
            }
            facts.get(dest).add(t);
            groups.get(dest).add(h);
        }
        return groups;
    }
}
