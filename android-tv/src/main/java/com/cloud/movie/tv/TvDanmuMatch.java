package com.cloud.movie.tv;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative TV selection inside a single provider. Never infers an episode from list order. */
final class TvDanmuMatch {
    private TvDanmuMatch() {}

    private static final String DIGITS = "[0-9零〇一二两三四五六七八九十百千]{1,8}";
    private static final Pattern SEASON =
            Pattern.compile(
                    "(?:第 *("
                            + DIGITS
                            + ") *[季部辑]|(?<![a-z0-9])(?:season|s) *(\\d{1,3})(?=e\\d|[^a-z0-9]|$))",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern PROVIDER =
            Pattern.compile(
                    "^(?:【|\\[)(?:qq|tencent|iqiyi|qiyi|youku|mgtv|imgo|bilibili\\d*|bili|dandan|hanjutv|"
                            + "renren|bahamut|migu|sohu|leshi|xigua|maiduidui|aiyifan|hongguo|animeko|360|custom|local)(?:】|\\]) *",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE =
            Pattern.compile("【[^【】]{0,48}】 *from +[a-z0-9_.&+ -]{1,96}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR =
            Pattern.compile(
                    "[(\\[【] *((?:19|20)\\d{2}|n/a|0|) *[)\\]】]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELEASE = Pattern.compile("^((?:19|20)\\d{2})(?:$|[-./年])");
    private static final String QUALITY = "(?:[248]k|(?:720|1080|2160)p|hd|bd|蓝光|超清|高清|标清)";
    private static final String SPEC = QUALITY + "(?:[ ._-]+(?:hdr(?:10\\+?)?|web-?dl|hevc)){0,3}";
    private static final String BADGE =
            "[(\\[【] *(?:" + SPEC + "|完结|全\\d{1,4}[集期]|更新至第?\\d{1,4}[期集]|(?:国语|粤语)?中字|双语) *[)\\]】]";
    private static final Pattern TAG =
            Pattern.compile(
                    "^" + BADGE + " *|(?:" + BADGE + "| +" + SPEC + ")$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOK = Pattern.compile("《([^《》]+)》");
    private static final Pattern FEATURE =
            Pattern.compile(
                    "(?:电影正片|正片|feature|full movie|" + QUALITY + ")(?: *(?:国语|粤语|原声|中字)版?)?",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE =
            Pattern.compile(
                    "(?<!\\d)(?:第 *|ep? *)?(?:((?:19|20)\\d{2})(?:[-./年](\\d{1,2})[-./月](\\d{1,2})日?|"
                            + "(\\d{2})(\\d{2}))|(\\d{2})(\\d{2})(\\d{2}))(?!\\d)期?",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDINAL =
            Pattern.compile(
                    "(?<![0-9.])(?:第 *("
                            + DIGITS
                            + ") *([集话期])|(\\d{1,5}) *([集话期])|"
                            + "(?<![a-z])(?:episode|ep|e|#) *(\\d{1,5})(?!\\d))",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING = Pattern.compile("^(\\d{1,5})(?=$|[ :、(上中下])");
    private static final Pattern PART =
            Pattern.compile(
                    "^ *(?:[(\\[【] *([上中下]) *[)\\]】]|([上中下])(?:半场|半|集|期|部|篇)?(?=$|[ :、,;。)\\]】]))");
    private static final Pattern ISSUE_CAPTION =
            Pattern.compile(
                    "^[(\\[【]? *(?:第 *)?"
                            + DIGITS
                            + " *期 *(?:[(\\[【]? *[上中下] *[)\\]】]?)? *[)\\]】]? *: *\\S");
    private static final Pattern LABEL_PREFIX =
            Pattern.compile(
                    "^[ .·_—:-]*(?=第 *" + DIGITS + " *[集话期]|(?:e|ep|episode) *\\d|s\\d+e\\d)",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_NUMBER =
            Pattern.compile("^[ .·_—:-]+(\\d{1,3}(?: *[上中下]| *\\([上中下]\\))?)$");
    private static final Pattern FILE_SUFFIX =
            Pattern.compile(
                    "(?:[ ._-]+" + SPEC + ")?\\.(?:mp4|mkv|avi|mov|ts|webm)$",
                    Pattern.CASE_INSENSITIVE);
    // Migu publishes labels such as 1022第1期. This is neither episode 1022
    // nor evidence of the year in which the programme aired.
    private static final Pattern MONTH_DAY_ISSUE =
            Pattern.compile("^([0-9]{2})([0-9]{2})(?=第 *" + DIGITS + " *期)");
    private static final Pattern ZERO_BEFORE_ISSUE =
            Pattern.compile("^第 *0 *集 +(?=第 *" + DIGITS + " *期)");
    private static final Pattern ISSUE_SECTION =
            Pattern.compile("((?:第 *)?" + DIGITS + " *期 *[上中下]) *\\( *(" + DIGITS + ") *\\)");
    private static final Pattern DATED_HALF = Pattern.compile("^([上中下]) *: *\\S");
    private static final Pattern RANGE =
            Pattern.compile(
                    "(?:\\d|[集期话]) *(?:-|~|至|/|、|和|&|\\+|\\.) *(?:第|ep?)? *\\d|"
                            + "[上中下][() /]*[上中下]|合集|全集|合辑|全\\d+集",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern SPECIAL =
            Pattern.compile(
                    "七福陪看记|超前营业|超前彩蛋|直播回放|正片加码|还有加更|裸加更|首映篇|送机篇|陪看记|"
                            + "沉浸|纯享|回顾|花絮|番外|先导|预告|超前|加更|抢鲜|抢先|特辑|彩蛋|未删减|"
                            + "导演剪辑|加长|删减|精编|精简版|助听版|加友站|真心话|片段|特别篇|剧场版|解说|解读|(?<![a-z])(?:sp|ova|oad|pv|trailer)(?![a-z])",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern SEPARATORS =
            Pattern.compile("[\\s.·_\\-—:《》()\\[\\]【】,、!?'\"“”‘’]+");

    private static String text(String value) {
        if (value == null || value.length() > 512) return "";
        return SPACES.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .replaceAll(" ")
                .trim();
    }

    private static String key(String value) {
        return SEPARATORS.matcher(value.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    /** Strip engine display decorations only. Keep sequel digits, edition and season in the query. */
    static String query(String title) {
        return new Title(title, 0).name;
    }

    private static final class Title {
        final String name;
        final int year;

        Title(String raw, int release) {
            String cleaned = SOURCE.matcher(text(raw)).replaceFirst("").trim();
            if (cleaned.contains("://") || cleaned.contains("\\")) cleaned = "";
            for (; ; ) {
                Matcher tag = TAG.matcher(cleaned);
                if (tag.find() && tag.end() - tag.start() < cleaned.length()) {
                    cleaned =
                            (cleaned.substring(0, tag.start()) + cleaned.substring(tag.end()))
                                    .trim();
                    continue;
                }
                Matcher y = YEAR.matcher(cleaned);
                if (!y.find() || y.start() == 0) break;
                int found = number(y.group(1));
                if (found > 0) release = agree(release, found);
                cleaned = cleaned.substring(0, y.start()).trim();
            }
            Matcher book = BOOK.matcher(cleaned);
            name = book.matches() ? book.group(1).trim() : cleaned;
            year = release;
        }
    }

    // Zero means unspecified. Conflicting or malformed coordinates must not degrade to
    // "unspecified".
    private static int agree(int a, int b) {
        if (a < 0 || b < 0 || (a > 0 && b > 0 && a != b)) return -1;
        return Math.max(a, b);
    }

    private static int number(String digits) {
        if (digits == null || digits.isEmpty()) return -1;
        if (digits.charAt(0) >= '0' && digits.charAt(0) <= '9') {
            try {
                return Integer.parseInt(digits);
            } catch (NumberFormatException bad) {
                return -1;
            }
        }
        int total = 0, part = 0, lastUnit = 10000;
        for (int i = 0; i < digits.length(); ++i) {
            char ch = digits.charAt(i);
            int unit = ch == '千' ? 1000 : ch == '百' ? 100 : ch == '十' ? 10 : 0;
            if (unit > 0) {
                if (unit >= lastUnit || part > 9 || (part == 0 && !(unit == 10 && i == 0)))
                    return -1;
                total += Math.max(1, part) * unit;
                lastUnit = unit;
                part = 0;
            } else {
                int digit = ch == '两' ? 2 : ch == '〇' ? 0 : "零一二三四五六七八九".indexOf(ch);
                if (digit < 0) return -1;
                part = part * 10 + digit;
            }
        }
        return part >= lastUnit ? -1 : total + part;
    }

    private static int seasonOf(String value) {
        int found = 0;
        Matcher m = SEASON.matcher(value);
        while (m.find()) {
            int n = number(m.group(m.group(1) != null ? 1 : 2));
            if (n <= 0 || n > 999) return -1;
            found = agree(found, n);
        }
        return found;
    }

    static int season(String title, String label) {
        return agree(seasonOf(text(title)), seasonOf(text(label)));
    }

    // Use the same NFKC normalization and date grammar as series(), including full-width years.
    static String releaseDate(String startDate, String year) {
        String normalized = text(startDate);
        return RELEASE.matcher(normalized).find() ? normalized : text(year);
    }

    static int releaseYear(String title, String year) {
        Matcher date = RELEASE.matcher(text(year));
        return new Title(title, date.find() ? number(date.group(1)) : 0).year;
    }

    private static final Pattern FIRST_SEASON =
            Pattern.compile("(?:第 *(?:一|0*1) *季|(?:s|season) *0*1)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRST_EPISODE_SEASON =
            Pattern.compile("^(?:第 *(?:一|0*1) *季|s0*1(?=e\\d|[ ._-]))", Pattern.CASE_INSENSITIVE);

    /** Pass one platform's titles and optional parallel list of years or ISO start dates. */
    static int series(String title, int season, int year, List<String> names, List<String> years) {
        return series(title, season, year, names, years, "");
    }

    static int series(
            String title,
            int season,
            int year,
            List<String> names,
            List<String> years,
            String label) {
        if (names == null || (years != null && years.size() != names.size())) return -1;
        Title want = new Title(title, year);
        int expected = agree(season, seasonOf(want.name));
        String base = key(SEASON.matcher(want.name).replaceAll(""));
        if (base.isEmpty() || expected < 0 || want.year < 0) return -1;
        boolean firstSeason =
                expected == 1
                        && (FIRST_SEASON.matcher(want.name).find()
                                || seasonOf(want.name) == 0
                                        && FIRST_EPISODE_SEASON.matcher(text(label)).find());
        int selected = -1, best = 0;
        for (int i = 0; i < names.size(); ++i) {
            Matcher date = RELEASE.matcher(years == null ? "" : text(years.get(i)));
            Title candidate = new Title(names.get(i), date.find() ? number(date.group(1)) : 0);
            int actual = seasonOf(candidate.name);
            if (actual < 0 || agree(want.year, candidate.year) < 0) continue;
            if (!base.equals(key(SEASON.matcher(candidate.name).replaceAll("")))) continue;
            boolean sameYear = want.year > 0 && candidate.year == want.year;
            // A distributor can append 第一季 to the original series. Accept this one alias
            // only with an exact release year. Never map an unspecified title to a sequel.
            if (actual != expected
                    && !(sameYear
                            && (expected == 0
                                            && actual == 1
                                            && FIRST_SEASON.matcher(candidate.name).find()
                                    || firstSeason && actual == 0))) continue;
            int score = (sameYear ? 4 : 0) + (actual == expected ? 2 : 1);
            if (score > best) {
                selected = i;
                best = score;
            } else if (score == best) selected = -1;
        }
        return selected;
    }

    private static int date(Matcher m, int year) {
        boolean shortDate = m.group(6) != null;
        int y = shortDate ? 2000 + number(m.group(6)) : number(m.group(1));
        if (shortDate && y != year) return -1;
        int field = shortDate ? 7 : m.group(2) != null ? 2 : 4;
        int month = number(m.group(field)), day = number(m.group(field + 1));
        return calendarDate(y, month, day);
    }

    private static int calendarDate(int y, int month, int day) {
        if (month < 1 || month > 12 || day < 1) return -1;
        boolean leap = y % 4 == 0 && (y % 100 != 0 || y % 400 == 0);
        boolean shortMonth = month == 4 || month == 6 || month == 9 || month == 11;
        int days = month == 2 ? (leap ? 29 : 28) : shortMonth ? 30 : 31;
        return day > days ? -1 : y * 10000 + month * 100 + day;
    }

    private static final class Episode {
        int season, date, monthDay, issue, index, section;
        String part = "", kind = "", detail = "";
        boolean valid = true, datedHalf, caption;

        Episode(String raw, int year) {
            season = seasonOf(raw);
            String s = SEASON.matcher(raw).replaceAll(" ").trim();
            // Some variety catalogues prefix every issue with 第0集. A numbered
            // subpart of an issue is significant even when all rows repeat the same title.
            s = ZERO_BEFORE_ISSUE.matcher(s).replaceFirst("");
            Matcher shortDay = MONTH_DAY_ISSUE.matcher(s);
            if (shortDay.find()) {
                // Use a leap year for validation only. Do not invent a year.
                monthDay =
                        calendarDate(2000, number(shortDay.group(1)), number(shortDay.group(2)))
                                % 10000;
                if (monthDay <= 0) {
                    valid = false;
                    return;
                }
                s = s.substring(shortDay.end());
            }
            Matcher pieces = ISSUE_SECTION.matcher(s);
            while (pieces.find()) {
                int n = number(pieces.group(2));
                if (n < 1 || n > 99) {
                    valid = false;
                    return;
                }
                section = agree(section, n);
            }
            if (section < 0) {
                valid = false;
                return;
            }
            if (section > 0) s = pieces.replaceAll("$1");
            Matcher dates = DATE.matcher(s);
            while (dates.find()) {
                date = agree(date, date(dates, year));
                takePart(s, dates.end());
            }
            // Remove dates before checking ranges such as "01-03".
            s = DATE.matcher(s).replaceAll(" ").trim();
            if (monthDay > 0 && date > 0) {
                if (date % 10000 != monthDay) {
                    valid = false;
                    return;
                }
                monthDay = 0;
            }
            if (date < 0 || season < 0 || RANGE.matcher(s).find()) {
                valid = false;
                return;
            }
            // “上：标题 2024-01-06期” carries no ordinal. Only a full matching
            // date and an explicit matching half may disambiguate this catalogue form.
            if (date > 0 && DATED_HALF.matcher(s).find()) {
                datedHalf = true;
                takePart(s, 0);
            }
            Matcher tags = SPECIAL.matcher(s);
            while (tags.find()) {
                if (!kind.isEmpty()) {
                    valid = false;
                    return;
                }
                kind = tags.group().toLowerCase(Locale.ROOT);
            }
            Matcher ord = ORDINAL.matcher(s);
            while (ord.find()) {
                if (index == 0 && issue == 0 && kind.isEmpty() && date == 0 && ord.start() > 0) {
                    String prefix = key(s.substring(0, ord.start()));
                    if (!prefix.isEmpty() && !prefix.equals("正片")) {
                        valid = false;
                        return;
                    }
                }
                int field = ord.group(1) != null ? 1 : ord.group(3) != null ? 3 : 5;
                int n = number(ord.group(field));
                if (n <= 0 || n > 99999) {
                    valid = false;
                    return;
                }
                if (field != 5 && "期".equals(ord.group(field + 1))) issue = agree(issue, n);
                else index = agree(index, n);
                takePart(s, ord.end());
            }
            if (index == 0 && issue == 0 && date == 0) {
                Matcher bare = LEADING.matcher(s);
                if (bare.find()) {
                    index = number(bare.group(1));
                    takePart(s, bare.end());
                    s = s.substring(bare.end());
                }
            }
            if (index < 0 || issue < 0 || (index > 0 && issue > 0)) valid = false;
            caption = issue > 0 && ISSUE_CAPTION.matcher(s).find();
            s = ORDINAL.matcher(s).replaceAll(" ");
            if (!part.isEmpty()) s = s.replace(part, "");
            detail = key(s);
            if (issue > 0 && "正片".equals(detail)) detail = "";
        }

        private void takePart(String label, int end) {
            Matcher marker = PART.matcher(label.substring(end));
            if (!marker.find()) return;
            String token = marker.group(marker.group(1) != null ? 1 : 2);
            if (!part.isEmpty() && !part.equals(token)) valid = false;
            part = token;
        }

        boolean regular() {
            return valid
                    && index == 0
                    && section == 0
                    && kind.isEmpty()
                    && (detail.isEmpty() || caption);
        }

        boolean accepts(Episode other, int expected) {
            if (!valid || !other.valid || (other.season > 0 && other.season != expected))
                return false;
            if (!part.equals(other.part) || !kind.equals(other.kind) || section != other.section)
                return false;
            if (monthDay > 0 || other.monthDay > 0) {
                if (issue <= 0 || issue != other.issue || !regular() || !other.regular())
                    return false;
                int left = monthDay > 0 ? monthDay : date % 10000;
                int right = other.monthDay > 0 ? other.monthDay : other.date % 10000;
                return left == 0 || left == right;
            }
            if (date > 0 || other.date > 0) {
                if (date != other.date && (date != 0 || issue == 0 || issue != other.issue))
                    return false;
                if (agree(issue, other.issue) < 0 || index != other.index) return false;
                if (other.datedHalf
                        && date == other.date
                        && !part.isEmpty()
                        && kind.isEmpty()
                        && other.issue == 0
                        && index == 0
                        && detail.isEmpty()) return true;
                if (regular()
                        && other.regular()
                        && ((issue > 0 && issue == other.issue)
                                || (date == other.date && !part.isEmpty() && other.issue > 0)))
                    return true;
                return detail.equals(other.detail);
            }
            if (issue != other.issue || index != other.index) return false;
            if (!kind.isEmpty()) return detail.equals(other.detail);
            return (issue > 0 || index > 0)
                    && (detail.isEmpty() || other.detail.isEmpty() || detail.equals(other.detail));
        }
    }

    /** Some catalogues label every episode as "Programme title 01". Strip only the
     * matching programme prefix. A sequel digit, date or edition must not become an ordinal. */
    static String episodeLabel(String programme, String label) {
        if (label != null && label.length() > 512) return label;
        String row =
                FILE_SUFFIX
                        .matcher(PROVIDER.matcher(text(label)).replaceFirst(""))
                        .replaceFirst("");
        String name = query(programme);
        if (name.isEmpty() || row.isEmpty()) return row;
        String base = SEASON.matcher(name).replaceAll("").trim();
        for (String prefix : new String[] {name, base, "《" + name + "》"}) {
            if (prefix.isEmpty() || !row.regionMatches(true, 0, prefix, 0, prefix.length()))
                continue;
            String tail = row.substring(prefix.length());
            Matcher bare = BARE_NUMBER.matcher(tail);
            if (bare.matches()) return bare.group(1);
            Matcher marker = LABEL_PREFIX.matcher(tail);
            if (marker.find()) return tail.substring(marker.end());
            if (DATE.matcher(tail.trim()).lookingAt()) return tail.trim();
        }
        return row;
    }

    static boolean dated(String label) {
        return DATE.matcher(text(label)).find();
    }

    // Stricter than initial lookup: no missing dates, alternate cuts, mismatched
    // captions or issue-number fallbacks when changing an already visible track.
    static boolean sameTimeline(
            String title, String label, String otherTitle, String otherLabel, int year) {
        if (year <= 0 || !key(query(title)).equals(key(query(otherTitle)))) return false;
        String left = episodeLabel(title, label), right = episodeLabel(otherTitle, otherLabel);
        if (left.isEmpty() || right.isEmpty() || left.length() > 512 || right.length() > 512)
            return false;
        Episode a = new Episode(left, year), b = new Episode(right, year);
        return a.valid
                && b.valid
                && a.kind.isEmpty()
                && b.kind.isEmpty()
                && (a.index > 0 || a.issue > 0 || a.date > 0)
                && a.season == b.season
                && a.index == b.index
                && a.issue == b.issue
                && a.date == b.date
                && a.monthDay == b.monthDay
                && a.section == b.section
                && a.part.equals(b.part)
                && a.detail.equals(b.detail);
    }

    // Only corroborated labels from other lines in this detail are hints. Two issues
    // can air on the same day. A bare number, a playlist index or "-01" proves nothing.
    static String withIssue(String title, String label, int year, List<String> hints) {
        if (hints.isEmpty()) return label;
        String source = episodeLabel(title, label);
        Episode target = new Episode(source, year);
        int expected = season(title, label);
        if (expected < 0 || target.date <= 0 || target.issue != 0 || !target.regular())
            return label;
        int issue = 0;
        HashSet<Integer> elsewhere = new HashSet<>();
        for (String hint : hints) {
            if (hint == null || hint.length() > 512 || !hint.contains("期") || !dated(hint))
                continue;
            Episode row = new Episode(episodeLabel(title, hint), year);
            if (!row.regular()
                    || row.issue <= 0
                    || row.date <= 0
                    || !target.part.equals(row.part)
                    || (row.season > 0 && row.season != expected)) continue;
            if (target.date != row.date) elsewhere.add(row.issue);
            else issue = agree(issue, row.issue);
            if (issue < 0) return null;
        }
        return issue > 0 && !elsewhere.contains(issue) ? source + " 第" + issue + "期" : label;
    }

    static int episode(String label, int season, int year, List<String> labels) {
        return episode(label, season, year, labels, "");
    }

    /** A film may have a named feature in place of a numbered episode. No first-row fallback. */
    static int episode(String label, int season, int year, List<String> labels, String movieTitle) {
        if (labels == null || label != null && label.length() > 512) return -1;
        String source = PROVIDER.matcher(text(label)).replaceFirst("");
        Episode want = new Episode(source, year);
        int expected = agree(season, want.season);
        if (expected < 0 || !want.valid) return -1;
        Title movie = new Title(movieTitle, year);
        String film = key(movie.name);
        boolean feature =
                source.isEmpty()
                        || FEATURE.matcher(source).matches()
                        || (!film.isEmpty() && film.equals(key(source)));
        int selected = -1, fallback = -1;
        boolean allowFallback = !feature && want.issue > 0 && want.date > 0 && want.regular();
        boolean dateOnly = want.date > 0 && want.issue == 0 && want.regular();
        int sameDay = 0;
        for (int i = 0; i < labels.size(); ++i) {
            String row = PROVIDER.matcher(text(labels.get(i))).replaceFirst("");
            if (row.isEmpty()) continue;
            boolean hit;
            if (feature) {
                hit = FEATURE.matcher(row).matches();
                if (!hit && !film.isEmpty()) {
                    Title candidate = new Title(row, 0);
                    hit =
                            agree(movie.year, candidate.year) >= 0
                                    && key(candidate.name).equals(film);
                }
            } else {
                Episode other = new Episode(row, year);
                hit = want.accepts(other, expected);
                // A bare date (possibly with a half) cannot distinguish two issues.
                // A caption can prevent a hit, but its absence cannot decide the tie.
                if (dateOnly
                        && other.valid
                        && other.date == want.date
                        && (hit || other.issue > 0)
                        && other.index == 0
                        && other.section == 0
                        && other.kind.isEmpty()
                        && want.part.equals(other.part)
                        && (other.season == 0 || other.season == expected)) {
                    if (++sameDay > 1) return -1;
                }
                // Different issues on the same day are normal. Only a contradictory
                // date for this very issue/half, or multiple undated hits, bars fallback.
                if (allowFallback
                        && other.regular()
                        && want.issue == other.issue
                        && want.part.equals(other.part)
                        && (other.season == 0 || other.season == expected)) {
                    if (other.monthDay != 0) allowFallback = false;
                    else if (other.date == 0 && fallback < 0) fallback = i;
                    else if (other.date != want.date) allowFallback = false;
                }
            }
            if (!hit) continue;
            if (selected >= 0) return -1;
            selected = i;
        }
        return selected < 0 && allowFallback ? fallback : selected;
    }
}
