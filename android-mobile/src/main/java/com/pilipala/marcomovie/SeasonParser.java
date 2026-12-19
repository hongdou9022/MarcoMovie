package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared artwork ambient palette extraction and season metadata parser used by presentation layers.
 */
final class SeasonParser {
    private static final Pattern QUALITY_TAIL_PATTERN =
            Pattern.compile(
                    "(?i)\\s*[\\[【(（](?:4K|2160P|1080P|720P|HD|BD|国语|粤语|中字|双语|完结|全集)[^\\]】)）]*[\\]】)）]\\s*$");
    private static final Pattern SEASON_CN_PATTERN =
            Pattern.compile(
                    "^(.+?)\\s*(?:[（(\\[【·:：\\-—]\\s*)?第\\s*([一二三四五六七八九十百零两\\d]+)\\s*([季部辑篇])(?:\\s*[)）\\]】])?\\s*$");
    private static final Pattern SEASON_EN_PATTERN =
            Pattern.compile(
                    "(?i)^(.+?)\\s*(?:[（(\\[【·:：\\-—]\\s*)?(?:Season\\s*0*(\\d{1,2})|S0*(\\d{1,2}))(?:\\s*[)）\\]】])?\\s*$");
    private static final Pattern SEASON_YEAR_PATTERN =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z0-9·\\s]{1,20}?)\\s*(?:[（(\\[【·\\-]\\s*)?(20[123]\\d)\\s*[季期年]?(?:\\s*[)）\\]】])?\\s*$");
    private static final Pattern SEASON_DIGIT_PATTERN =
            Pattern.compile("^([\\u4e00-\\u9fa5]{2,16})\\s*([1-9])\\s*$");
    private static final Pattern EDITION_BRACKET_PATTERN =
            Pattern.compile(
                    "(?:\\s*[（(【\\[]\\s*(?:沪语版|粤语版|国语版|原声版|台配版|日配版|剧版|电视剧版|动画版|真人版|未删减版|加长版|导演剪辑版|精编版|纯享版|贺岁版|典藏版|先导版|高能版|周年纪念版|重映版|修复版|年番)\\s*[）)】\\]])");
    private static final Pattern EDITION_ONLY_SUFFIX_PATTERN =
            Pattern.compile(
                    "(?i)(?:\\s*(?:沪语版|粤语版|国语版|原声版|台配版|日配版|剧版|电视剧版|动画版|真人版|未删减版|加长版|导演剪辑版|精编版|纯享版|贺岁版|典藏版|先导版|高能版|周年纪念版|重映版|修复版|年番|全\\d+集|更新至?\\d+集?|Part\\s*\\d+))+$");
    private static final Pattern EDITION_SUFFIX_PATTERN =
            Pattern.compile(
                    "(?:\\s*(?:沪语版|粤语版|国语版|原声版|台配版|日配版|剧版|电视剧版|动画版|真人版|未删减版|加长版|导演剪辑版|精编版|纯享版|贺岁版|典藏版|先导版|高能版|周年纪念版|重映版|修复版|年番|全\\d+集|更新至\\d+集?)|\\s*第\\s*[一二三四五六七八九十0-9]+\\s*[季部]|\\s*(?i)Season\\s*\\d+|\\s*(?i)Part\\s*\\d+)$");
    private static final Pattern BASE_KEY_STRIP_PATTERN =
            Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。]");

    static final class SeasonMeta {
        final String baseTitle;
        final int seasonNumber;
        final String seasonLabel;
        final boolean explicit;

        SeasonMeta(String baseTitle, int seasonNumber, String seasonLabel, boolean explicit) {
            this.baseTitle = baseTitle;
            this.seasonNumber = seasonNumber;
            this.seasonLabel = seasonLabel;
            this.explicit = explicit;
        }
    }

    private SeasonParser() {}

    static int defaultAmbientForTitle(String title) {
        int[] palette = {
            0xff1a341e, // Deep forest green
            0xff182638, // Deep midnight blue
            0xff2a1d33, // Deep plum
            0xff2e2118, // Deep warm umber
            0xff162e2e, // Deep teal
            0xff291c24 // Deep burgundy
        };
        int h = title == null ? 0 : Math.abs(title.hashCode());
        return palette[h % palette.length];
    }

    static int extractAmbientColor(Bitmap bmp, int fallback) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 4 || bmp.getHeight() < 4) {
            return fallback;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        long rSum = 0, gSum = 0, bSum = 0, weightSum = 0;
        int startY = (int) (h * 0.35f);
        int stepX = Math.max(1, w / 24);
        int stepY = Math.max(1, (h - startY) / 24);
        float[] hsv = new float[3];
        for (int y = startY; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                int alpha = Color.alpha(c);
                if (alpha < 128) continue;
                Color.colorToHSV(c, hsv);
                long weight = 1 + (long) (hsv[1] * 8f);
                if (hsv[2] > 0.12f && hsv[2] < 0.92f) weight += 3;
                rSum += Color.red(c) * weight;
                gSum += Color.green(c) * weight;
                bSum += Color.blue(c) * weight;
                weightSum += weight;
            }
        }
        if (weightSum <= 0) return fallback;
        int r = (int) (rSum / weightSum);
        int g = (int) (gSum / weightSum);
        int b = (int) (bSum / weightSum);
        Color.RGBToHSV(r, g, b, hsv);
        if (hsv[1] < 0.22f && hsv[1] > 0.04f) {
            hsv[1] = 0.28f;
        } else {
            hsv[1] = Math.min(0.65f, hsv[1] * 1.15f);
        }
        hsv[2] = Math.max(0.18f, Math.min(0.28f, hsv[2] * 0.42f));
        return Color.HSVToColor(hsv);
    }

    static int parseChineseNumber(String raw) {
        return EpisodeNameCleaner.parseChineseInt(raw, 1);
    }

    static SeasonMeta parseSeasonMeta(String rawTitle) {
        String t = rawTitle == null ? "" : rawTitle.trim();
        t = QUALITY_TAIL_PATTERN.matcher(t).replaceAll("").trim();
        if (t.isEmpty() && rawTitle != null) t = rawTitle.trim();

        Matcher m1 = SEASON_CN_PATTERN.matcher(t);
        if (m1.matches()) {
            String base = m1.group(1).trim();
            int num = parseChineseNumber(m1.group(2));
            String unit = m1.group(3);
            if (!base.isEmpty()) {
                return new SeasonMeta(base, num, "第 " + num + " " + unit, true);
            }
        }

        Matcher m2 = SEASON_EN_PATTERN.matcher(t);
        if (m2.matches()) {
            String base = m2.group(1).trim();
            String numStr = m2.group(2) != null ? m2.group(2) : m2.group(3);
            int num = parseChineseNumber(numStr);
            if (!base.isEmpty()) {
                return new SeasonMeta(base, num, "第 " + num + " 季", true);
            }
        }

        Matcher m3 = SEASON_YEAR_PATTERN.matcher(t);
        if (m3.matches()) {
            String base = m3.group(1).trim();
            int yr = parseChineseNumber(m3.group(2));
            if (!base.isEmpty()) {
                return new SeasonMeta(base, yr, yr + " 季", true);
            }
        }

        Matcher m4 = SEASON_DIGIT_PATTERN.matcher(t);
        if (m4.matches()) {
            String base = m4.group(1).trim();
            int num = parseChineseNumber(m4.group(2));
            if (!base.isEmpty()) {
                return new SeasonMeta(base, num, "第 " + num + " 季", true);
            }
        }

        return new SeasonMeta(t, 1, "第 1 季", false);
    }

    /**
     * Strips ONLY bracketed/trailing edition and release-variant tags (e.g. {@code 国语版}, {@code
     * 粤语版}, {@code 周年纪念版}, {@code 年番}, {@code Part 2}) while preserving explicit season
     * markers ({@code 第二季}, {@code S02}) and movie sequel digits ({@code 流浪地球2}).
     */
    static String stripEditionTagsOnly(String rawTitle) {
        if (rawTitle == null || rawTitle.isEmpty()) return "";
        String cleaned = EDITION_BRACKET_PATTERN.matcher(rawTitle).replaceAll("").trim();
        cleaned = EDITION_ONLY_SUFFIX_PATTERN.matcher(cleaned).replaceAll("").trim();
        return cleaned.isEmpty() ? rawTitle.trim() : cleaned;
    }

    static boolean isBareSequelDigitMatch(String rawTitle) {
        if (rawTitle == null) return false;
        String t = QUALITY_TAIL_PATTERN.matcher(rawTitle.trim()).replaceAll("").trim();
        if (t.isEmpty()) t = rawTitle.trim();
        if (SEASON_CN_PATTERN.matcher(t).matches()
                || SEASON_EN_PATTERN.matcher(t).matches()
                || SEASON_YEAR_PATTERN.matcher(t).matches()) {
            return false;
        }
        return SEASON_DIGIT_PATTERN.matcher(t).matches();
    }

    /**
     * Strips TV-series season numbers and Chinese edition tags (e.g. {@code 庆余年 第二季}, {@code 繁花
     * 沪语版}) down to the canonical series title for Douban fallback matching.
     */
    static String stripSeriesEditionSuffix(String rawTitle) {
        if (rawTitle == null || rawTitle.isEmpty()) return "";
        String cleaned = EDITION_BRACKET_PATTERN.matcher(rawTitle).replaceAll("");
        cleaned = EDITION_SUFFIX_PATTERN.matcher(cleaned).replaceAll("").trim();
        if (cleaned.isEmpty()) return rawTitle.trim();
        SeasonMeta sm = parseSeasonMeta(cleaned);
        String base = sm != null && sm.baseTitle != null ? sm.baseTitle.trim() : cleaned;
        return base.isEmpty() ? cleaned : base;
    }

    static String normalizeBaseKey(String s) {
        if (s == null) return "";
        return BASE_KEY_STRIP_PATTERN.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("").trim();
    }
}
