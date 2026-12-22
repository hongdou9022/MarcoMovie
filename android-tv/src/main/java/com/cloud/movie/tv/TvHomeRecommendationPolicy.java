package com.cloud.movie.tv;

import java.util.Locale;
import java.util.regex.Pattern;

/** Metadata-only editorial policy. Not a parental lock or a playback restriction. */
final class TvHomeRecommendationPolicy {
    static final String CATEGORY_KEY = "tv_immersive_recommendation_category";
    static final String GREEN_KEY = "tv_green_home_recommendations";

    static final int ALL = 0, MOVIE = 1, DRAMA = 2, VARIETY = 3, ANIME = 4;

    private static final Pattern RISK =
            Pattern.compile(
                    "血腥|暴力|虐杀|虐待|屠杀|杀戮|血浆|血战|凶杀|谋杀|杀人|尸体|恐怖|惊悚|僵尸|犯罪|战争|打斗|枪战|动作|武侠|格斗|\\b(?:violent|violence|gore|gory|horror|thriller|war|crime|action|murder|torture|slasher)\\b");
    private static final Pattern KNOWN_LOW_RISK_GENRE =
            Pattern.compile(
                    "家庭|儿童|亲子|音乐|歌舞|美食|旅行|旅游|喜剧|爱情|生活|益智|真人秀|综艺|治愈|青春|校园|励志|纪录片|传记|运动|体育|脱口秀|文化|自然|动物|\\b(?:family|kids|children|music|musical|cooking|travel|comedy|romance|lifestyle|documentary|biography|sport|sports|youth|school|healing)\\b");

    private TvHomeRecommendationPolicy() {}

    enum Assessment {
        ELIGIBLE,
        RISK,
        INSUFFICIENT_METADATA
    }

    static boolean matchesCategory(int preference, String category) {
        switch (preference) {
            case MOVIE:
                return "电影".equals(category);
            case DRAMA:
                return "剧集".equals(category) || "电视剧".equals(category);
            case VARIETY:
                return "综艺".equals(category);
            case ANIME:
                return "动漫".equals(category);
            default:
                return true;
        }
    }

    static Assessment assess(String title, String genre, String synopsis) {
        String genres = normalized(genre);
        String plot = normalized(synopsis);
        if (RISK.matcher(normalized(title) + " " + genres + " " + plot).find()) {
            return Assessment.RISK;
        }
        // Content without a useful synopsis or known suitable genre is not promoted.
        if (plot.codePointCount(0, plot.length()) < 12
                || !KNOWN_LOW_RISK_GENRE.matcher(genres).find()) {
            return Assessment.INSUFFICIENT_METADATA;
        }
        return Assessment.ELIGIBLE;
    }

    private static String normalized(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
