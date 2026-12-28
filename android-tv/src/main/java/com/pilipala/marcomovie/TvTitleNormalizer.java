package com.pilipala.marcomovie;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java media title normalizer and release-year extractor shared across artwork, ClearLogo,
 * and public gallery lookups without initializing Android bitmap caches.
 */
final class TvTitleNormalizer {
    private static final Pattern YEAR_PATTERN = Pattern.compile("((?:19|20)\\d{2})");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");
    private static final Pattern TITLE_LEADING_CLOUD_PREFIX =
            Pattern.compile(
                    "(?i)^\\s*(?:夸克|阿里|迅雷|百度|UC|115|天翼|移动)(?:网盘|云盘)?\\s*[:：\\-—–_|/·]+\\s*");
    private static final Pattern TITLE_NON_ESSENTIAL_BRACKETS =
            Pattern.compile(
                    "[【\\[](?![^】\\]]*(?:动态漫|漫剧|短漫|漫画|真人|第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^】\\]]*[】\\]]"
                            + "|[（(](?![^)）]*(?:动态漫|漫剧|短漫|漫画|真人|第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^)）]*[)）]");
    private static final Pattern TITLE_STATUS_MODIFIERS =
            Pattern.compile(
                    "(?i)(?:更新至\\s*第?\\s*\\d+\\s*[集话期]?.*|更新至.*|更至\\s*第?\\s*\\d+\\s*[集话期]?.*|更新中|连载至\\s*\\d+.*|连载中?|全\\s*\\d+\\s*[集话期]|\\d+\\s*[集话期]全|共\\s*\\d+\\s*[集话期]|第\\s*\\d+\\s*[-~至到]\\s*\\d+\\s*[集话期]|(?<![A-Za-z0-9])(?:S\\d{1,2})?EP?\\d{1,3}\\s*[-~]\\s*(?:EP?)?\\d{1,3}(?![A-Za-z0-9]))");
    private static final Pattern TITLE_ASCII_TECH_MODIFIERS =
            Pattern.compile(
                    "(?i)(?<![A-Za-z0-9])("
                            + "(?:3840|2560|1920|1440|1280|720)\\s*[xX×*]\\s*(?:2160|1440|1080|720|576|480)[pi]?"
                            + "|(?:2160|1440|1080|720|576|480)[pi](?:24|25|30|50|60)?"
                            + "|(?:8|4|2)k(?:\\s*(?:hdr|max|pro|uhd))?"
                            + "|(?:24|25|30|48|50|60|120)\\s*(?:fps|hz|帧)"
                            + "|(?:8|10|12)\\s*bit"
                            + "|hdr\\s*vivid|audio\\s*vivid|dolby\\s*vision|hdr10\\+|hdr10|hdr|hlg|sdr|dovi(?:\\.p[578])?|dv|imax"
                            + "|atmos|truehd|dts(?:-?hd)?|ddp\\s*5\\.?1|ddp\\s*2\\.?0|dd\\+?\\s*5\\.?1|aac(?:\\s*2\\.?0)?|flac|eac3|ac3"
                            + "|h\\.?265|h\\.?264|x\\.?265|x\\.?264|hevc|avc|av1|vp9|avs[23]"
                            + "|web-?dl|webrip|blu-?ray|bdrip|hdrip|hdtv|dvdrip|remux|uhd|fhd|hdtc|hdts|hq|hd|bd"
                            + "|mp4|mkv|avi|flv|iso|\\d+(?:\\.\\d+)?\\s*(?:gb|gib|mb|mib)"
                            + ")(?![A-Za-z0-9])");
    private static final Pattern TITLE_CAM_MODIFIERS =
            Pattern.compile(
                    "(?i)(?<=[\\s._\\-·•—–|/+\\u4e00-\\u9fa5])(?:tc|ts|cam)(?![A-Za-z0-9])");
    private static final Pattern TITLE_CJK_LINE_MODIFIERS =
            Pattern.compile(
                    "(?i)(?:臻彩(?:视听|超高清|高清|max|pro|版)?|臻享(?:视听|超高清|4k|版)?|帧享(?:影音|超高清|4k|版)?|帧绮映画(?:max)?|菁彩(?:hdr|视听|超高清)?|极光4k|奇异果4k|"
                            + "杜比(?:视界|全景声|音效|版)?|高码率?|高帧率?|蓝光(?:原盘|高清|版)?|原盘|超高清|超清|高清(?:修复版?)?|标清|修复版|ai修复|"
                            + "未删减版?|无删减版?|完整版|加长版|未分级版?|导演剪辑版|导剪版|院线版|抢先版?|枪版|尝鲜版|珍藏版|典藏版|重制版|"
                            + "国粤双语|国英双语|国语中字|粤语中字|中英双字|中英字幕|中文字幕|双语字幕|特效字幕|硬字幕|双字|中字|简繁|简中|繁中|内封|内嵌|国语|粤语|台语|双语|多语|"
                            + "无水印|去水印|纯净版|无广告|全集|已完结|完结|大结局|"
                            + "夸克(?:网盘|资源|线路?)?|阿里云盘|阿里网盘|迅雷(?:云盘|资源)?|百度网盘|uc网盘|115网盘|天翼云盘|移动云盘|网盘资源|"
                            + "主线路|备用线路|线路\\s*\\d+)");
    private static final Pattern TITLE_DELIMITED_LINE_WORDS =
            Pattern.compile(
                    "(?i)(?<=[\\s._\\-·•—–|/+])(?:原画|原声|网盘|线路|主线|备用|专线|官采|秒播|云播|极速版?|直连|流畅|max|pro)(?=$|[\\s._\\-·•—–|/+])");
    private static final Pattern TITLE_DELIMITED_YEAR_TAIL =
            Pattern.compile("[\\s._\\-·•—–|/+]+(?:19[4-9]\\d|20[0-2]\\d|203[0-2])\\s*$");
    private static final Pattern TITLE_ATTACHED_RECENT_YEAR_TAIL =
            Pattern.compile("(?<=[\\u4e00-\\u9fa5])(?:20[2-3]\\d)\\s*$");
    private static final Pattern TITLE_DANGLING_SEPARATORS =
            Pattern.compile(
                    "^[\\s._\\-·•—–|/+,:：*★☆~#^+=《》「」『』〈〉]+|[\\s._\\-·•—–|/+,:：*★☆~#^+=《》「」『』〈〉]+$");
    private static final Pattern TITLE_DECORATIVE_SYMBOLS =
            Pattern.compile(
                    "[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\uFE0E\\uFE0F\\u200B-\\u200D\\uFEFF]");
    private static final Pattern TITLE_BOOK_QUOTES = Pattern.compile("[《》「」『』〈〉]");
    // Non-interpunct obfuscation symbols inserted between CJK chars: 庆*余*年, 庆_余_年, 庆/余/年, 庆#余#年
    private static final Pattern TITLE_CJK_INNER_OBFUSCATION =
            Pattern.compile(
                    "(?<=[\\u4e00-\\u9fa5])[*★☆•●◆■▲▼♥⚡~#^+=_|/\\\\,，、\\-]+(?=[\\u4e00-\\u9fa5])");
    // Single-character CJK splitting via · / . / spaces (e.g. 庆·余·年, 庆.余.年, 庆 余 年, 狂 飙),
    // while strictly preserving multi-char transliterations like "哈利·波特" and "庆余年 第二季".
    private static final Pattern TITLE_CJK_SINGLE_CHAR_RUN =
            Pattern.compile(
                    "(?<![\\u4e00-\\u9fa5])[\\u4e00-\\u9fa5](?:[\\s·.。]+[\\u4e00-\\u9fa5])+(?![\\u4e00-\\u9fa5])");
    private static final Pattern TITLE_PUNCTUATED_INITIALS =
            Pattern.compile(
                    "^(?:[A-Za-z](?:[\\s._\\-·•/|+~*]+[A-Za-z])+)(?:[\\s._\\-·•]*([0-9]{1,2}))?$");
    private static final Pattern TITLE_EPISODE_FILENAME_CUT =
            Pattern.compile(
                    "(?i)(?:[\\s._\\-·]+(?:S\\d{1,2}E\\d{1,3}|EP?\\d{1,3}|第\\s*\\d+\\s*[集话期]|\\d{4}[pi]|(?:2160|1080|720)[pi]|4k|2k|hdr|web-?dl|bluray|remux|hevc|x26[45]|h26[45]).*|\\.(?:mp4|mkv|avi|mov|flv|ts|m2ts|webm|wmv|m4v|rmvb|iso)$)");
    private static final Pattern TITLE_GENERIC_PAN_PLACEHOLDER =
            Pattern.compile(
                    "(?i)^(?:网盘|云盘|夸克|阿里|阿里云?|百度|迅雷|天翼|移动|115|123|UC|PikPak|分享|视频|影视|剧集|电影|动漫|短剧|高清|超清|4K|2K|1080P|蓝光|原盘|合集|全集|资源|未命名影片|播放分享|新剧|热剧|热门|精选|\\s|[-_·•.|/])+$");
    private static final java.util.Set<String> COMMON_SHORT_ENGLISH_TITLES =
            new java.util.HashSet<>(
                    java.util.Arrays.asList(
                            "from", "lost", "dark", "dune", "hero", "home", "love", "life", "fire",
                            "soul", "star", "wars", "time", "game", "king", "wolf", "bear", "lion",
                            "host", "wall", "moon", "nope", "mars", "rome", "troy", "fury", "heat",
                            "rush", "rage", "salt", "saw", "her", "him", "run", "one", "two", "six",
                            "ten", "red", "bad", "big", "old", "new", "boy", "man", "god", "dog",
                            "cat", "car", "war", "spy", "cop", "top", "gun", "ice", "age", "end",
                            "day", "sun", "sky", "sea", "air", "art", "fbi", "csi", "cia", "ncis",
                            "ufo", "halo", "jaws", "cars", "coco", "luca", "soul", "bolt", "rio",
                            "ted", "alf", "glee", "boys", "beef", "silo", "fall", "prey", "lift",
                            "trap", "salt", "dune2", "f1"));
    private static final Pattern TITLE_EXTRACTABLE_YEAR =
            Pattern.compile(
                    "(?:[\\[【(（]|[\\s._\\-·•—–|/+])(19[4-9]\\d|20[0-2]\\d|203[0-2])(?=[\\]】)）]|[\\s._\\-·•—–|/+]|$)");

    private TvTitleNormalizer() {}

    static String extractFourDigitYear(String raw) {
        if (raw == null) return "";
        Matcher m = YEAR_PATTERN.matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    static String extractYearFallback(String explicitYear, String rawTitle) {
        String direct = extractFourDigitYear(explicitYear);
        if (!direct.isEmpty()) return direct;
        if (rawTitle == null || rawTitle.trim().isEmpty()) return "";
        Matcher m = TITLE_EXTRACTABLE_YEAR.matcher(rawTitle);
        String found = "";
        while (m.find()) {
            found = m.group(1);
        }
        return found;
    }

    static String normalizeTitleForBackdrop(String rawTitle) {
        if (rawTitle == null) return "";
        String original = rawTitle.trim();
        if (original.isEmpty()) return "";
        String s = TITLE_DECORATIVE_SYMBOLS.matcher(original).replaceAll(" ");
        s = TITLE_LEADING_CLOUD_PREFIX.matcher(s).replaceFirst("");
        s = TITLE_NON_ESSENTIAL_BRACKETS.matcher(s).replaceAll(" ");
        s = TITLE_BOOK_QUOTES.matcher(s).replaceAll(" ");
        String beforeModifiers = s;
        s = TITLE_STATUS_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_CJK_LINE_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_ASCII_TECH_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_CAM_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_DELIMITED_LINE_WORDS.matcher(s).replaceAll(" ");
        boolean strippedModifiers = !s.equals(beforeModifiers);

        // Repeat cleanup pass in case removing middle modifiers exposed trailing route words or
        // years.
        for (int pass = 0; pass < 2; pass++) {
            s = TITLE_DANGLING_SEPARATORS.matcher(s).replaceAll("").trim();
            String withoutDelims = TITLE_DELIMITED_LINE_WORDS.matcher(s).replaceAll(" ");
            if (!withoutDelims.equals(s)) {
                strippedModifiers = true;
                s = TITLE_DANGLING_SEPARATORS.matcher(withoutDelims).replaceAll("").trim();
            }
            String withoutYear = TITLE_DELIMITED_YEAR_TAIL.matcher(s).replaceFirst("");
            if (!withoutYear.equals(s) && !withoutYear.trim().isEmpty()) {
                s = withoutYear;
            } else if (strippedModifiers) {
                String withoutAttachedYear =
                        TITLE_ATTACHED_RECENT_YEAR_TAIL.matcher(s).replaceFirst("");
                if (!withoutAttachedYear.equals(s) && !withoutAttachedYear.trim().isEmpty()) {
                    s = withoutAttachedYear;
                }
            }
        }
        s = deobfuscateInnerCjkSeparators(s);
        s = TITLE_DANGLING_SEPARATORS.matcher(s).replaceAll("").trim();
        if (strippedModifiers && s.contains("_")) {
            s = s.replace('_', ' ');
        }
        String base = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        return base.isEmpty() ? original : base;
    }

    static String deobfuscateInnerCjkSeparators(String input) {
        if (input == null || input.isEmpty()) return "";
        String s = TITLE_CJK_INNER_OBFUSCATION.matcher(input).replaceAll("");
        Matcher m = TITLE_CJK_SINGLE_CHAR_RUN.matcher(s);
        if (!m.find()) return s;
        StringBuffer sb = new StringBuffer(s.length());
        do {
            String run = m.group();
            String collapsed = run.replaceAll("[\\s·.。]+", "");
            m.appendReplacement(sb, Matcher.quoteReplacement(collapsed));
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }

    static String compactPunctuatedInitials(String raw) {
        if (raw == null) return "";
        String t = normalizeTitleForBackdrop(raw).trim();
        if (t.isEmpty()) return "";
        Matcher m = TITLE_PUNCTUATED_INITIALS.matcher(t);
        if (m.matches()) {
            return t.replaceAll("[^A-Za-z0-9]", "");
        }
        return t;
    }

    static boolean isLikelyObfuscatedInitials(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        String norm = normalizeTitleForBackdrop(raw).trim();
        if (norm.isEmpty()) return false;
        boolean punctuated = TITLE_PUNCTUATED_INITIALS.matcher(norm).matches();
        String compact = punctuated ? norm.replaceAll("[^A-Za-z0-9]", "") : norm;
        if (compact.length() < 2 || compact.length() > 12) return false;
        if (!compact.matches("[A-Za-z]+[0-9]{0,2}")) return false;
        String lower = compact.toLowerCase(java.util.Locale.ROOT);
        if (COMMON_SHORT_ENGLISH_TITLES.contains(lower)) return false;
        if (punctuated) return true;
        String letters = lower.replaceAll("[0-9]+$", "");
        if (letters.length() < 2) return false;
        // All-uppercase abbreviations (QYN, TCGSL, LLDQ2, KB) or consonant-heavy lowercase initials
        // (qyn, tcgsl, ckdsh) are almost always Chinese pinyin initials rather than English words.
        boolean allUpper =
                compact.replaceAll("[0-9]+$", "")
                        .equals(letters.toUpperCase(java.util.Locale.ROOT));
        int vowels = 0;
        for (int i = 0; i < letters.length(); i++) {
            char c = letters.charAt(i);
            if (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u') vowels++;
        }
        if (vowels == 0 && letters.length() >= 2) return true;
        if (allUpper && letters.length() >= 2 && letters.length() <= 7) return true;
        return letters.length() >= 3 && vowels * 4 < letters.length();
    }

    static boolean looksLikeRawShareUrl(String raw) {
        if (raw == null) return false;
        String s = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty()) return false;
        if (s.startsWith("http://")
                || s.startsWith("https://")
                || s.startsWith("push://")
                || s.startsWith("magnet:")
                || s.startsWith("ed2k://")
                || s.startsWith("ftp://")
                || s.startsWith("thunder://")) {
            return true;
        }
        return s.contains("://") && !containsAnyCjk(s);
    }

    static boolean isGenericPanPlaceholderTitle(String raw) {
        if (raw == null) return true;
        if (looksLikeRawShareUrl(raw)) return true;
        String norm = normalizeTitleForBackdrop(raw).trim();
        if (norm.isEmpty()) return true;
        if (looksLikeRawShareUrl(norm)) return true;
        return TITLE_GENERIC_PAN_PLACEHOLDER.matcher(norm).matches();
    }

    static String extractTitleHintFromEpisodeName(String episodeName) {
        if (episodeName == null || episodeName.trim().isEmpty()) return "";
        String s = episodeName.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < s.length()) s = s.substring(slash + 1).trim();
        s = TITLE_EPISODE_FILENAME_CUT.matcher(s).replaceFirst("").trim();
        if (s.isEmpty()) return "";
        s = normalizeTitleForBackdrop(s);
        if (s.isEmpty() || isGenericPanPlaceholderTitle(s)) return "";
        // Reject pure episode numbers like "01", "E01", "第1集"
        if (s.matches("(?i)^(?:第?\\s*\\d+\\s*[集话期]?|ep?\\s*\\d+|s\\d{1,2}e\\d{1,3}|\\d+)$")) {
            return "";
        }
        if (s.contains(".") && !s.matches(".*[\\u4e00-\\u9fa5].*")) {
            s = s.replace('.', ' ').replaceAll("\\s{2,}", " ").trim();
        }
        return s.length() >= 2 ? s : "";
    }

    private static boolean containsAnyCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') return true;
        }
        return false;
    }

    static boolean isPhoneticallyCompatibleTitle(
            PhoneticSearchIndex index, String rawResourceTitle, String rawCleanQuery) {
        if (rawCleanQuery == null || rawCleanQuery.trim().isEmpty()) return false;
        if (isGenericPanPlaceholderTitle(rawResourceTitle)) return true;
        String cleanRes = normalizeTitleForBackdrop(rawResourceTitle);
        String cleanQuery = normalizeTitleForBackdrop(rawCleanQuery);
        if (cleanRes.isEmpty() || cleanQuery.isEmpty()) return false;
        PhoneticSearchIndex effective = index != null ? index : PhoneticSearchIndex.activeShared();
        if (effective != null) {
            return effective.isPhoneticallyCompatible(cleanRes, cleanQuery);
        }
        String a = PhoneticSearchIndex.normalize(compactPunctuatedInitials(cleanRes));
        String b = PhoneticSearchIndex.normalize(compactPunctuatedInitials(cleanQuery));
        return !a.isEmpty() && !b.isEmpty() && (a.contains(b) || b.contains(a));
    }

    static String resolveObfuscatedTitle(PhoneticSearchIndex index, String rawResourceTitle) {
        if (rawResourceTitle == null || rawResourceTitle.trim().isEmpty()) return "";
        if (isGenericPanPlaceholderTitle(rawResourceTitle)) return "";
        String norm = normalizeTitleForBackdrop(rawResourceTitle);
        if (norm.isEmpty()) return "";
        if (!containsAnyCjk(norm) && !isLikelyObfuscatedInitials(norm) && norm.length() < 6) {
            return "";
        }
        PhoneticSearchIndex effective = index != null ? index : PhoneticSearchIndex.activeShared();
        if (effective == null) return "";
        return effective.resolveObfuscatedTitleFromDictionary(norm);
    }

    /**
     * Checks whether {@code cleanPrimary} is a strictly more specific CJK title that already
     * contains a shorter CJK {@code cleanQuery} (for example, primary {@code "哈利波特与魔法石"} vs
     * search query {@code "哈利波特"}). In that case the shorter query must neither jump ahead of
     * the specific title nor leak in as an artwork fallback.
     */
    static boolean isMoreSpecificCjkTitleThanQuery(String cleanPrimary, String cleanQuery) {
        if (cleanPrimary == null || cleanQuery == null) return false;
        if (!containsAnyCjk(cleanPrimary) || !containsAnyCjk(cleanQuery)) return false;
        String p =
                PhoneticSearchIndex.normalize(cleanPrimary)
                        .replaceAll("[\\s·・•‧∙:：\\-—–()（）《》「」【】]+", "");
        String q =
                PhoneticSearchIndex.normalize(cleanQuery)
                        .replaceAll("[\\s·・•‧∙:：\\-—–()（）《》「」【】]+", "");
        return !q.isEmpty() && p.length() > q.length() && p.contains(q);
    }

    static java.util.List<String> resolveArtworkCandidateTitles(
            PhoneticSearchIndex index,
            Cms.Video item,
            String rawPrimaryTitle,
            java.util.List<String> explicitAltTitles,
            String episodeName) {
        PhoneticSearchIndex effectiveIndex =
                index != null ? index : PhoneticSearchIndex.activeShared();
        String primaryRaw =
                rawPrimaryTitle != null && !rawPrimaryTitle.trim().isEmpty()
                        ? rawPrimaryTitle.trim()
                        : (item != null && item.title != null ? item.title.trim() : "");
        String cleanPrimary = normalizeTitleForBackdrop(primaryRaw);
        boolean primaryGeneric = isGenericPanPlaceholderTitle(cleanPrimary);
        boolean primaryObfuscatedInitials = isLikelyObfuscatedInitials(cleanPrimary);

        String searchQuery =
                item != null && item.searchQuery != null ? item.searchQuery.trim() : "";
        String cleanQuery = searchQuery.isEmpty() ? "" : normalizeTitleForBackdrop(searchQuery);
        if (!cleanQuery.isEmpty() && isLikelyObfuscatedInitials(cleanQuery)) {
            String expandedQuery = resolveObfuscatedTitle(effectiveIndex, cleanQuery);
            if (!expandedQuery.isEmpty()) cleanQuery = expandedQuery;
        }

        boolean queryCompatible =
                !cleanQuery.isEmpty()
                        && !isGenericPanPlaceholderTitle(cleanQuery)
                        && isPhoneticallyCompatibleTitle(effectiveIndex, cleanPrimary, cleanQuery);
        boolean primaryMoreSpecificCjk =
                !primaryGeneric
                        && !primaryObfuscatedInitials
                        && isMoreSpecificCjkTitleThanQuery(cleanPrimary, cleanQuery);

        String dictResolved =
                primaryGeneric ? "" : resolveObfuscatedTitle(effectiveIndex, cleanPrimary);

        String epHint = extractTitleHintFromEpisodeName(episodeName);

        java.util.LinkedHashSet<String> ordered = new java.util.LinkedHashSet<>();
        boolean primaryDiffersFromQuery =
                queryCompatible && !cleanQuery.equalsIgnoreCase(cleanPrimary);
        boolean promoteQueryFirst =
                queryCompatible
                        && !primaryMoreSpecificCjk
                        && (primaryGeneric
                                || primaryObfuscatedInitials
                                || (primaryDiffersFromQuery && containsAnyCjk(cleanQuery)));
        if (promoteQueryFirst) {
            ordered.add(cleanQuery);
        }
        if (!dictResolved.isEmpty() && !dictResolved.equalsIgnoreCase(cleanPrimary)) {
            ordered.add(dictResolved);
        }
        if (!cleanPrimary.isEmpty() && !primaryGeneric) {
            ordered.add(cleanPrimary);
        }
        if (queryCompatible && !primaryMoreSpecificCjk && !cleanQuery.isEmpty()) {
            ordered.add(cleanQuery);
        }
        if (!epHint.isEmpty() && !epHint.equalsIgnoreCase(cleanPrimary)) {
            ordered.add(epHint);
        }
        if (explicitAltTitles != null) {
            for (String alt : explicitAltTitles) {
                if (alt == null) continue;
                String cleanAlt = normalizeTitleForBackdrop(alt);
                if (!cleanAlt.isEmpty() && !isGenericPanPlaceholderTitle(cleanAlt)) {
                    ordered.add(cleanAlt);
                }
            }
        }
        if (item != null && item.aliases != null) {
            for (String alt : item.aliases) {
                if (alt == null) continue;
                String cleanAlt = normalizeTitleForBackdrop(alt);
                if (!cleanAlt.isEmpty() && !isGenericPanPlaceholderTitle(cleanAlt)) {
                    ordered.add(cleanAlt);
                }
            }
        }
        if (ordered.isEmpty() && !cleanPrimary.isEmpty()) {
            ordered.add(cleanPrimary);
        }
        java.util.List<String> out = new java.util.ArrayList<>(Math.min(5, ordered.size()));
        for (String cand : ordered) {
            out.add(cand);
            if (out.size() >= 5) break;
        }
        return out;
    }
}
