package com.cloud.movie;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mobile poster and logo matching. Only immutable patterns are shared across requests. */
final class MobileTitleMatch {
    private MobileTitleMatch() {}

    private static final Pattern YEAR_PATTERN = Pattern.compile("((?:19|20)\\d{2})");

    private static final class Cleanup {
        static final Pattern HTML = Pattern.compile("<[^>]*>");
        static final Pattern YEAR_SUFFIX =
                Pattern.compile("(?<=[\\u4e00-\\u9fa5A-Za-z])\\s*(?:19|20)\\d{2}\\s*$");
        static final Pattern NOISE = Pattern.compile("(全集|高清|超清|未删减|国语|粤语|双语|中字|特效字幕|完结|更新至.*)");
        static final Pattern FORMAT = Pattern.compile("(?:动态漫|短漫|漫剧|漫画|真人版|真人剧)");
    }

    private static final class SeasonBrackets {
        static final Pattern OTHER =
                Pattern.compile(
                        "【(?![^】]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^】]*】|\\[(?![^\\]]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^\\]]*\\]|\\((?![^)]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^)]*\\)|（(?![^）]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^）]*）");
    }

    private static final class Logo {
        static final Pattern QUALITY =
                Pattern.compile(
                        "(?i)\\b(2160p|1080p|720p|4k|hdr10\\+?|hdr|dv|hq|hd|bd|remux|bluray|web-?dl|webrip|mp4|mkv|x264|x265|hevc|h264|h265)\\b");
    }

    private static final class Sequel {
        static final Pattern PREFIX =
                Pattern.compile(
                        "^([\\u4e00-\\u9fa5A-Za-z]{2,14}\\s*(?:[2-9]|VIII|VII|III|IX|IV|VI|II|V|第\\s*[二三四五六七八九2-9]\\s*[季部]))\\s*(?:[：:·\\-—]\\s*|\\s+)[\\u4e00-\\u9fa5A-Za-z0-9]{2,}.*$");
    }

    static String extractFourDigitYear(String raw) {
        if (raw == null) return "";
        Matcher m = YEAR_PATTERN.matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    static boolean hasBrackets(String s) {
        return (s.indexOf('【') >= 0 && s.indexOf('】') >= 0)
                || (s.indexOf('[') >= 0 && s.indexOf(']') >= 0)
                || (s.indexOf('(') >= 0 && s.indexOf(')') >= 0)
                || (s.indexOf('（') >= 0 && s.indexOf('）') >= 0);
    }

    static String stripHtml(String s, String replacement) {
        if (s.indexOf('<') < 0 || s.indexOf('>') < 0) return s;
        return Cleanup.HTML.matcher(s).replaceAll(replacement);
    }

    static String stripYearSuffix(String s) {
        return Cleanup.YEAR_SUFFIX.matcher(s).replaceAll("");
    }

    static String stripNoise(String s) {
        return Cleanup.NOISE.matcher(s).replaceAll("");
    }

    private static String extractMediaFormatQualifier(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        if (text.contains("动态漫")) sb.append("#dongtaiman");
        else if (text.contains("短漫") || text.contains("漫剧")) sb.append("#manju");
        else if (text.contains("漫画")) sb.append("#manhua");
        if (text.contains("真人")) sb.append("#liveaction");
        return sb.toString();
    }

    static String sequelPrefix(String s) {
        if (s == null) return "";
        String noHtml = stripHtml(s, "").trim();
        Matcher m = Sequel.PREFIX.matcher(SearchVariants.normalizeUnicodeRoman(noHtml));
        return m.matches() ? m.group(1).trim() + extractMediaFormatQualifier(noHtml) : s;
    }

    static String strictKey(String raw, boolean forLogo) {
        if (raw == null || raw.isEmpty()) return "";
        // Logo candidates separate HTML runs and discard quality/edition noise.
        // Poster comparisons join runs and keep that noise unless cleaned by the caller.
        String s = stripHtml(raw, forLogo ? " " : "");
        String formatTag = extractMediaFormatQualifier(s);
        if (forLogo) s = Logo.QUALITY.matcher(s).replaceAll(" ");
        if (hasBrackets(s)) s = SeasonBrackets.OTHER.matcher(s).replaceAll(" ");
        if (!formatTag.isEmpty()) s = Cleanup.FORMAT.matcher(s).replaceAll("");
        if (forLogo) s = stripNoise(s);
        return (SearchVariants.canonicalSearchKey(stripYearSuffix(s)) + formatTag).trim();
    }
}
