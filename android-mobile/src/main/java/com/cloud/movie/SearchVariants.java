package com.cloud.movie;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keep the first useful response; expand sequel numeral forms so '2' also matches 'II' / '第二季'. */
final class SearchVariants {
    private static final String[] ROMAN = {
        "", "", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"
    };
    private static final String[] CN_NUM = {"", "", "二", "三", "四", "五", "六", "七", "八", "九"};

    private static final Pattern TRAILING_ARABIC_SEQUEL =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·]{0,18}?[\\u4e00-\\u9fa5A-Za-z])\\s*([2-9])\\s*$");
    private static final Pattern EMBEDDED_ARABIC_SEQUEL =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5]{2,14})\\s*([2-9])\\s*([：:·\\-—\\s]*[\\u4e00-\\u9fa5]{2,14})$");
    private static final Pattern TRAILING_ROMAN_SEQUEL =
            Pattern.compile(
                    "(?i)^([\\u4e00-\\u9fa5]{2,16})\\s*(VIII|VII|III|IX|IV|VI|II|V)\\s*([：:·\\-—\\s]*[\\u4e00-\\u9fa5]{0,14})\\s*$");
    private static final Pattern EXPLICIT_CN_SEASON =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z]{2,16})\\s*第\\s*([二三四五六七八九2-9])\\s*[季部]\\s*$");
    private static final Pattern COMIC_OR_DERIVATIVE_PATTERN =
            Pattern.compile("(短漫|漫剧|动态漫|漫画|有声漫|爽文短剧|女频短剧|男频短剧|解说|速看|一口气看完)");

    interface Match {
        boolean test(String title);
    }

    interface Fetch {
        List<Cms.Video> get(String term) throws Exception;
    }

    static String normalizeUnicodeRoman(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = null;
        int from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'Ⅱ' || c > 'Ⅸ') continue;
            if (out == null) out = new StringBuilder(s.length());
            out.append(s, from, i).append(ROMAN[c - 'Ⅰ' + 1]);
            from = i + 1;
        }
        return out == null ? s : out.append(s, from, s.length()).toString();
    }

    private static final class SequelSyntax {
        static final Pattern QUALITY = Pattern.compile("(?i).*(?:1080|720|2160|4k)$");
        static final Pattern LEADING_PUNCTUATION = Pattern.compile("^[：:·\\-—\\s]+");
    }

    static boolean hasQualitySuffix(String prefix) {
        return SequelSyntax.QUALITY.matcher(prefix).matches();
    }

    private static int romanToInt(String r) {
        if (r == null) return 0;
        String u = r.trim().toUpperCase(Locale.ROOT);
        for (int i = 2; i < ROMAN.length; i++) {
            if (ROMAN[i].equals(u)) return i;
        }
        return 0;
    }

    private static int cnOrDigitToInt(String s) {
        if (s == null || s.isEmpty()) return 0;
        char c = s.trim().charAt(0);
        if (c >= '2' && c <= '9') return c - '0';
        for (int i = 2; i < CN_NUM.length; i++) {
            if (CN_NUM[i].charAt(0) == c) return i;
        }
        return 0;
    }

    /**
     * Expand sequel numeral forms (e.g. "斗罗大陆2" -> ["斗罗大陆2", "斗罗大陆II", "斗罗大陆第二季", "斗罗大陆二"]) so
     * literal-substring CMS/netdisk spiders return the canonical anime/series instead of only
     * comic-drama spin-offs.
     */
    static List<String> sequelVariants(String query) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (query == null) return Collections.emptyList();
        String trimmed = query.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();
        out.add(trimmed);
        String norm = normalizeUnicodeRoman(trimmed);
        if (!norm.equals(trimmed)) out.add(norm);

        Matcher mTrail = TRAILING_ARABIC_SEQUEL.matcher(norm);
        if (mTrail.matches()) {
            String prefix = mTrail.group(1).trim();
            int n = mTrail.group(2).charAt(0) - '0';
            if (n >= 2 && n <= 9 && !hasQualitySuffix(prefix)) {
                out.add(prefix + ROMAN[n]);
                out.add(prefix + "第" + CN_NUM[n] + "季");
                out.add(prefix + CN_NUM[n]);
            }
            return new ArrayList<>(out);
        }

        Matcher mEmbed = EMBEDDED_ARABIC_SEQUEL.matcher(norm);
        if (mEmbed.matches()) {
            String prefix = mEmbed.group(1).trim();
            int n = mEmbed.group(2).charAt(0) - '0';
            String suffix = mEmbed.group(3).trim();
            String cleanSuffix = SequelSyntax.LEADING_PUNCTUATION.matcher(suffix).replaceFirst("");
            if (n >= 2 && n <= 9) {
                out.add(prefix + ROMAN[n] + cleanSuffix);
                out.add(prefix + ROMAN[n]);
            }
            return new ArrayList<>(out);
        }

        Matcher mRoman = TRAILING_ROMAN_SEQUEL.matcher(norm);
        if (mRoman.matches()) {
            String prefix = mRoman.group(1).trim();
            int n = romanToInt(mRoman.group(2));
            String suffix = mRoman.group(3) == null ? "" : mRoman.group(3).trim();
            String cleanSuffix = SequelSyntax.LEADING_PUNCTUATION.matcher(suffix).replaceFirst("");
            if (n >= 2 && n <= 9) {
                if (cleanSuffix.isEmpty()) {
                    out.add(prefix + n);
                    out.add(prefix + "第" + CN_NUM[n] + "季");
                } else {
                    out.add(prefix + n + cleanSuffix);
                    out.add(prefix + n);
                }
            }
            return new ArrayList<>(out);
        }

        Matcher mSeason = EXPLICIT_CN_SEASON.matcher(norm);
        if (mSeason.matches()) {
            String prefix = mSeason.group(1).trim();
            int n = cnOrDigitToInt(mSeason.group(2));
            if (n >= 2 && n <= 9) {
                out.add(prefix + n);
                out.add(prefix + ROMAN[n]);
            }
        }
        return new ArrayList<>(out);
    }

    static List<String> mergeTerms(String query, List<String> baseTerms) {
        LinkedHashSet<String> merged = new LinkedHashSet<>(sequelVariants(query));
        if (baseTerms != null) {
            for (String t : baseTerms) {
                if (t != null && !t.trim().isEmpty()) merged.add(t.trim());
            }
        }
        return new ArrayList<>(merged);
    }

    static boolean wantsComicOrShortDrama(String query) {
        if (query == null || query.isEmpty()) return false;
        return COMIC_OR_DERIVATIVE_PATTERN.matcher(query).find() || query.contains("短剧");
    }

    static boolean isComicOrShortDrama(Cms.Video v) {
        return isComicOrShortDrama(v, "");
    }

    static boolean isComicOrShortDrama(Cms.Video v, String siteName) {
        if (v == null) return false;
        String tag = v.tag == null ? "" : v.tag;
        String title = v.title == null ? "" : v.title;
        String remarks = v.remarks == null ? "" : v.remarks;
        if (COMIC_OR_DERIVATIVE_PATTERN.matcher(tag).find() || tag.contains("短剧")) return true;
        if (COMIC_OR_DERIVATIVE_PATTERN.matcher(title).find()) return true;
        if (COMIC_OR_DERIVATIVE_PATTERN.matcher(remarks).find()) return true;
        if (siteName != null && !siteName.isEmpty()) {
            if (siteName.contains("短漫") || siteName.contains("漫剧")) return true;
        }
        return false;
    }

    // Load each group only when needed. A replacement can expose a later rule
    // (e.g. 第第二季季 -> 第2季 -> 2), so the passes must stay in this order.
    private static final class RomanSequel {
        static final Pattern NUMBER =
                Pattern.compile(
                        "(?<=[\\u4e00-\\u9fa5])\\s*(IX|VIII|VII|VI|V|IV|III|II)(?![A-Za-z])");
    }

    private static final class ChineseSeason {
        static final Pattern NUMBER = Pattern.compile("第\\s*([二三四五六七八九]|十[一二三四五]?)\\s*[季部]");
        static final Pattern DIGITS = Pattern.compile("第\\s*(1[0-5]|[2-9])\\s*[季部]");
        static final Pattern FIRST = Pattern.compile("第\\s*[一1]\\s*[季部]");

        static int value(String token) {
            if (token.equals("十")) return 10;
            if (token.length() == 2) return 11 + "一二三四五".indexOf(token.charAt(1));
            return 2 + "二三四五六七八九".indexOf(token.charAt(0));
        }
    }

    private static final class SearchKey {
        static final Pattern SEASON =
                Pattern.compile(
                        "(?i)(?<=[\\u4e00-\\u9fa5])\\s*(?:season\\s*0*|s0*)(1[0-5]|[2-9])(?![0-9A-Za-z])");
        static final Pattern FIRST =
                Pattern.compile(
                        "(?i)(?<=[\\u4e00-\\u9fa5])\\s*(?:season\\s*0*1|s0*1)(?![0-9A-Za-z])");
        static final Pattern PUNCTUATION =
                Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/\\\\]");
    }

    private static String replaceNumerals(String s, Matcher numbers, boolean roman) {
        if (!numbers.find()) return s;
        StringBuilder out = new StringBuilder(s.length());
        int from = 0;
        do {
            String token = numbers.group(1);
            int n = roman ? romanToInt(token) : ChineseSeason.value(token);
            out.append(s, from, numbers.start()).append(n);
            from = numbers.end();
        } while (numbers.find());
        return out.append(s, from, s.length()).toString();
    }

    static String canonicalSearchKey(String text) {
        if (text == null) return "";
        String s = normalizeUnicodeRoman(text.trim());
        if (s.isEmpty()) return "";
        if (s.indexOf('I') >= 0 || s.indexOf('V') >= 0) {
            s = replaceNumerals(s, RomanSequel.NUMBER.matcher(s), true);
        }
        if (s.indexOf('第') >= 0) {
            s = replaceNumerals(s, ChineseSeason.NUMBER.matcher(s), false);
            s = ChineseSeason.DIGITS.matcher(s).replaceAll("$1");
        }
        s = SearchKey.SEASON.matcher(s).replaceAll("$1");
        if (s.indexOf('第') >= 0) s = ChineseSeason.FIRST.matcher(s).replaceAll("");
        if (s.indexOf('1') >= 0) s = SearchKey.FIRST.matcher(s).replaceAll("");
        return SearchKey.PUNCTUATION.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    static int scoreVideo(String query, Cms.Video v, String siteName, boolean preferredSite) {
        if (v == null) return Integer.MIN_VALUE / 2;
        return scoreVideo(
                canonicalSearchKey(query),
                wantsComicOrShortDrama(query),
                v,
                siteName,
                preferredSite);
    }

    private static int scoreVideo(
            String qKey, boolean wantsComic, Cms.Video v, String siteName, boolean preferredSite) {
        if (v == null) return Integer.MIN_VALUE / 2;
        int score = 0;
        if (preferredSite) score += 180;
        String tKey = canonicalSearchKey(v.title);
        if (!qKey.isEmpty() && !tKey.isEmpty()) {
            if (tKey.equals(qKey)) score += 320;
            else if (tKey.startsWith(qKey)) score += 240;
            else if (tKey.contains(qKey)) score += 140;
        }
        String tag = v.tag == null ? "" : v.tag;
        boolean media =
                tag.contains("动漫") || tag.contains("番") || tag.contains("剧") || tag.contains("影");
        boolean comic = (media || !wantsComic) && isComicOrShortDrama(v, siteName);
        if (media && !comic) score += 45;
        if (!wantsComic && comic) score -= 600;
        return score;
    }

    static void rankVideos(final String query, List<Cms.Video> videos, final String siteName) {
        if (videos == null || videos.size() <= 1) return;
        String qKey = canonicalSearchKey(query);
        boolean wantsComic = wantsComicOrShortDrama(query);
        // Comparator calls revisit the same rows. Keep scores only for this one stable sort.
        Map<Cms.Video, Integer> scores = new IdentityHashMap<>(videos.size());
        for (Cms.Video video : videos) {
            scores.put(video, scoreVideo(qKey, wantsComic, video, siteName, false));
        }
        Collections.sort(videos, (a, b) -> Integer.compare(scores.get(b), scores.get(a)));
    }

    static List<Cms.Video> run(String query, List<String> variants, Match matches, Fetch fetch)
            throws Exception {
        Exception failure = null;
        int attempts = 0;
        Set<String> sequelSet = new LinkedHashSet<>(sequelVariants(query));
        boolean hasSequelForms = sequelSet.size() > 1;
        boolean allowComic = wantsComicOrShortDrama(query);

        List<Cms.Video> merged = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        boolean foundPrimaryMedia = false;
        int sequelQueriesDone = 0;

        for (String term : variants) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (++attempts > 3) break;
            boolean isSequelTerm = sequelSet.contains(term);
            try {
                List<Cms.Video> batch = fetch.get(term);
                if (isSequelTerm) sequelQueriesDone++;
                if (batch != null) {
                    for (Cms.Video v : batch) {
                        if (v != null
                                && v.id != null
                                && !v.id.isEmpty()
                                && (term.equalsIgnoreCase(query)
                                        || isSequelTerm
                                        || matches.test(v.title))
                                && ids.add(v.id)) {
                            merged.add(v);
                            if (allowComic || !isComicOrShortDrama(v)) {
                                foundPrimaryMedia = true;
                            }
                        }
                    }
                }
                if (!merged.isEmpty() && foundPrimaryMedia) {
                    rankVideos(query, merged, "");
                    return merged;
                }
                if (!merged.isEmpty() && !hasSequelForms) {
                    rankVideos(query, merged, "");
                    return merged;
                }
            } catch (SearchCoordinator.VerificationRequiredException e) {
                throw e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                failure = e;
            }
        }
        if (!merged.isEmpty()) {
            rankVideos(query, merged, "");
            return merged;
        }
        if (failure != null) throw failure;
        return Collections.emptyList();
    }
}
