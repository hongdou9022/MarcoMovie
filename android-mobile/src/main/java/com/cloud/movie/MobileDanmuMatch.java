package com.cloud.movie;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative automatic selection inside a single provider. Never infers an episode from list order. */
final class MobileDanmuMatch {
    private MobileDanmuMatch() {}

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
    private static final String TECH = "(?:" + QUALITY + "|hdr(?:10\\+?)?|web-?dl|hevc|[hx]26[45])";
    private static final String MEDIA = TECH + "(?:[ ._-]+" + TECH + "){0,5}|(?:国语|粤语)?中字|双语";
    private static final Pattern TITLE_TAG = tags(MEDIA + "|完结|全\\d{1,4}[集期]|更新至第?\\d{1,4}[集期]");
    private static final Pattern EPISODE_TAG = tags(MEDIA);
    private static final Pattern BOOK_TITLE = Pattern.compile("《([^《》]+)》");
    private static final Pattern EXTENSION =
            Pattern.compile("\\.(?:mp4|mkv|avi|mov|ts|m4v|webm)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRST_SEASON =
            Pattern.compile("(?:第 *(?:一|0*1) *季|(?:s|season) *0*1)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRST_EPISODE_SEASON =
            Pattern.compile("^(?:第 *(?:一|0*1) *季|s0*1(?=e\\d|[ ._-]))", Pattern.CASE_INSENSITIVE);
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
                            + ") *([集话話期])|(\\d{1,5}) *([集话話期])|"
                            + "(?<![a-z])(?:episode|ep|e|#) *(\\d{1,5})(?!\\d))",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING = Pattern.compile("^(\\d{1,5})(?=$|[ :、(上中下])");
    private static final Pattern PART =
            Pattern.compile(
                    "^ *(?:[(\\[【] *([上中下]) *[)\\]】]|([上中下])(?:半场|半|集|期|部|篇)?(?=$|[ :、,;。)\\]】]))");
    private static final Pattern NUMBERED_TAIL =
            Pattern.compile("^[ ._·:—-]+(\\d{1,3}[集话話期]?(?: *[上中下]| *\\([上中下]\\))?)$");
    private static final Pattern LABEL_TAIL =
            Pattern.compile(
                    "^[ ._·:—-]*(?=第 *" + DIGITS + " *[集话話期]|(?:episode|ep|e|#) *\\d|s\\d+ *e\\d)",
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
    private static final Pattern CAPTION =
            Pattern.compile(
                    "^[(\\[【]? *(?:第 *)?"
                            + DIGITS
                            + " *期 *(?:[(\\[【]? *[上中下] *[)\\]】]?)? *[)\\]】]? *: *\\S");
    private static final Pattern RANGE =
            Pattern.compile(
                    "(?:\\d|[集期话話]) *(?:-|~|至|/|、|和|&|\\+|\\.) *(?:第|ep?)? *\\d|"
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

    // Match whole, known badges only. A mixed tag such as [4K 加长版] is part of the identity.
    private static Pattern tags(String allowed) {
        String badge = "[(\\[【] *(?:" + allowed + ") *[)\\]】]";
        return Pattern.compile(
                "^" + badge + " *|(?:" + badge + "|[ ._-]+" + TECH + ")$",
                Pattern.CASE_INSENSITIVE);
    }

    private static String untag(String value, Pattern tags) {
        while (!value.isEmpty()) {
            Matcher tag = tags.matcher(value);
            if (!tag.find() || tag.end() - tag.start() == value.length()) break;
            value = (value.substring(0, tag.start()) + value.substring(tag.end())).trim();
        }
        return value;
    }

    /** Keep sequel digits, edition and season in the query. */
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
                cleaned = untag(cleaned, TITLE_TAG);
                Matcher y = YEAR.matcher(cleaned);
                if (!y.find() || y.start() == 0) break;
                int found = number(y.group(1));
                if (found > 0) release = agree(release, found);
                cleaned = cleaned.substring(0, y.start()).trim();
            }
            Matcher book = BOOK_TITLE.matcher(cleaned);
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
        Matcher release = RELEASE.matcher(text(year));
        return new Title(title, release.find() ? number(release.group(1)) : 0).year;
    }

    // A locally bound title is useful for an alternate translation. It must not
    // turn a dated variety show, a special or an ambiguous label into an episode.
    static String regularLabel(String title, String label, int year, boolean movie) {
        if (label == null || label.length() > 512) return null;
        String clean = episodeLabel(title, label);
        if (movie
                && (clean.isEmpty()
                        || FEATURE.matcher(clean).matches()
                        || key(clean).equals(key(query(title))))) return "正片";
        Episode ep = new Episode(clean, year);
        return ep.valid
                        && ep.index > 0
                        && ep.date == 0
                        && ep.issue == 0
                        && ep.kind.isEmpty()
                        && ep.part.isEmpty()
                ? clean
                : null;
    }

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
        boolean valid = true, datedHalf, captionedIssue;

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
            if (date < 0) valid = false; // Still collect explicit issue conflicts for the fallback.
            if (season < 0 || RANGE.matcher(s).find()) {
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
                // A bare ordinal can have a subtitle after it. An unrecognised programme
                // before it must not qualify merely because the other row has no subtitle.
                if (ord.start() > 0 && index == 0 && issue == 0 && kind.isEmpty() && date == 0) {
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
            captionedIssue = issue > 0 && CAPTION.matcher(s).find();
            s = ORDINAL.matcher(s).replaceAll(" ");
            if (!part.isEmpty()) s = s.replace(part, "");
            detail = key(s);
            if (issue > 0 && detail.equals("正片")) detail = "";
        }

        private void takePart(String label, int end) {
            Matcher marker = PART.matcher(label.substring(end));
            if (!marker.find()) return;
            String token = marker.group(marker.group(1) != null ? 1 : 2);
            if (!part.isEmpty() && !part.equals(token)) valid = false;
            part = token;
        }

        boolean plainIssue() {
            return valid
                    && index == 0
                    && section == 0
                    && kind.isEmpty()
                    && (detail.isEmpty() || captionedIssue);
        }

        boolean accepts(Episode other, int expected) {
            if (!valid || !other.valid || (other.season > 0 && other.season != expected))
                return false;
            if (!part.equals(other.part) || !kind.equals(other.kind) || section != other.section)
                return false;
            if (monthDay > 0 || other.monthDay > 0) {
                if (issue <= 0 || issue != other.issue || !plainIssue() || !other.plainIssue())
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
                // A provider may append its own caption after a complete issue heading.
                // An unqualified day alone cannot identify the programme within that day.
                if (plainIssue()
                        && other.plainIssue()
                        && other.issue > 0
                        && (issue == other.issue || (date == other.date && !part.isEmpty())))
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
        return new EpisodeLabels(programme).clean(label);
    }

    static final class EpisodeLabels {
        private final String[] prefixes;

        EpisodeLabels(String programme) {
            String name = query(programme);
            String base = SEASON.matcher(name).replaceAll("").trim();
            if (name.isEmpty()) prefixes = new String[0];
            else if (name.equals(base) || base.isEmpty())
                prefixes = new String[] {name, "《" + name + "》"};
            else prefixes = new String[] {name, "《" + name + "》", base, "《" + base + "》"};
        }

        String clean(String label) {
            if (label != null && label.length() > 512) return label;
            String raw = PROVIDER.matcher(text(label)).replaceFirst("");
            String row = untag(EXTENSION.matcher(raw).replaceFirst(""), EPISODE_TAG);
            for (String prefix : prefixes) {
                if (!row.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
                String tail = row.substring(prefix.length());
                Matcher bare = NUMBERED_TAIL.matcher(tail);
                if (bare.matches()) return bare.group(1);
                Matcher explicit = LABEL_TAIL.matcher(tail);
                if (explicit.find()) return tail.substring(explicit.end());
                if (DATE.matcher(tail.trim()).lookingAt()) return tail.trim();
            }
            return row;
        }
    }

    static boolean needsIssue(String label) {
        return DATE.matcher(text(label)).find();
    }

    // Replacing a playing track requires stronger evidence than finding a first
    // match. A date-only fallback, movie feature label or ambiguous edition is
    // still available in the picker, but cannot certify another cut's clock.
    static boolean sameEdition(
            String title, String label, String otherTitle, String otherLabel, int year) {
        if (year <= 0
                || !key(query(title)).equals(key(query(otherTitle)))
                || SPECIAL.matcher(title).find()
                || SPECIAL.matcher(otherTitle).find()) return false;
        Episode a = new Episode(episodeLabel(title, label), year);
        Episode b = new Episode(episodeLabel(otherTitle, otherLabel), year);
        return a.valid
                && b.valid
                && (a.index > 0 || a.issue > 0)
                && a.kind.isEmpty()
                && b.kind.isEmpty()
                && a.season == b.season
                && a.index == b.index
                && a.issue == b.issue
                && a.section == b.section
                && a.date == b.date
                && a.monthDay == b.monthDay
                && a.part.equals(b.part)
                && a.detail.equals(b.detail);
    }

    // A second line in this very detail may supply the missing issue. Check the
    // mapping both ways. Never derive it from the line order or from the URL.
    static String withIssue(String title, String label, int year, List<String> hints) {
        if (hints.isEmpty()) return label;
        EpisodeLabels labels = new EpisodeLabels(title);
        String source = labels.clean(label);
        Episode target = new Episode(source, year);
        int expected = season(title, label);
        if (expected < 0 || target.date == 0 || target.issue != 0 || !target.plainIssue())
            return label;
        int issue = 0;
        HashSet<Integer> otherDates = new HashSet<>();
        for (String hint : hints) {
            if (hint == null || !hint.contains("期") || hint.length() > 512) continue;
            Episode other = new Episode(labels.clean(hint), year);
            if (!other.plainIssue()
                    || other.issue <= 0
                    || other.date <= 0
                    || !target.part.equals(other.part)
                    || other.season > 0 && other.season != expected) continue;
            if (other.date != target.date) otherDates.add(other.issue);
            else issue = agree(issue, other.issue);
            // One day can contain two different issues. Without a part even a partial
            // catalogue containing just one of them cannot prove which was requested.
            if (issue < 0) return target.part.isEmpty() ? null : label;
        }
        return issue > 0 && !otherDates.contains(issue) ? source + " 第" + issue + "期" : label;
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
        boolean allowIssue = !feature && want.date > 0 && want.issue > 0 && want.plainIssue();
        boolean dateWithoutIssue = want.date > 0 && want.issue == 0 && want.plainIssue();
        boolean seenOnDate = false;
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
                // Count plausible same-day entries before matching captions. A missing
                // subtitle must not break a tie between two issues on the same date.
                if (dateWithoutIssue
                        && other.valid
                        && other.date == want.date
                        && other.index == 0
                        && other.section == 0
                        && other.kind.isEmpty()
                        && (other.issue > 0 || other.detail.isEmpty())
                        && want.part.equals(other.part)
                        && (other.season == 0 || other.season == expected)) {
                    if (seenOnDate) return -1;
                    seenOnDate = true;
                }
                hit = want.accepts(other, expected);
                if (allowIssue
                        && (other.season == 0 || other.season == expected)
                        && want.part.equals(other.part)
                        && other.kind.isEmpty()
                        && other.issue > 0) {
                    if (other.monthDay != 0) {
                        if (other.issue == want.issue) allowIssue = false;
                    } else if (other.date != 0) {
                        if (other.issue == want.issue && other.date != want.date
                                || !want.part.isEmpty()
                                        && other.date == want.date
                                        && other.issue != want.issue) allowIssue = false;
                    } else if (other.issue == want.issue && other.plainIssue()) {
                        if (fallback >= 0) allowIssue = false;
                        else fallback = i;
                    }
                }
            }
            if (!hit) continue;
            if (selected >= 0) return -1;
            selected = i;
        }
        return selected < 0 && allowIssue ? fallback : selected;
    }
}
