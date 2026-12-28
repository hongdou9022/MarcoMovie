package com.cloud.movie.tv;

import java.util.Locale;

/** Short, display-only labels shared by both players. Unknown fields stay absent. */
final class WatchSpecs {
    private WatchSpecs() {}

    static String clean(String text) {
        return text == null ? "" : text.trim().replaceAll("[\\r\\n\\t]+", " ");
    }

    static String episode(String value) {
        String name = clean(value);
        if (!name.matches("^(?:第\\s*)?0*\\d{1,5}(?:\\s*[集话])?$")) return name;
        return name.replaceFirst("^(?:第\\s*)?0*(\\d{1,5})(?:\\s*[集话])?$", "第 $1 集");
    }

    static String source(String site, String line) {
        String name = clean(line);
        return name.isEmpty() ? clean(site) : name;
    }

    static String resolution(int width, int height) {
        if (width <= 0 || height <= 0) return "";
        int w = Math.max(width, height), h = Math.min(width, height);
        if (w >= 7680 || h >= 4320) return "8K";
        if (w >= 3840 || h >= 2160) return "4K";
        if (w >= 2560 || h >= 1440) return "1440P";
        if (w >= 1920 || h >= 1080) return "1080P";
        if (w >= 1280 || h >= 720) return "720P";
        return h + "P";
    }

    static String codec(String mime) {
        String value = clean(mime).toLowerCase(Locale.ROOT);
        if (value.startsWith("video/")) value = value.substring(6);
        switch (value) {
            case "avc":
            case "avc1":
            case "h264":
            case "h.264":
                return "H.264";
            case "hevc":
            case "h265":
            case "h.265":
            case "hev1":
            case "hvc1":
                return "H.265";
            case "av01":
            case "av1":
                return "AV1";
            case "x-vnd.on2.vp9":
            case "vp9":
                return "VP9";
            case "x-vnd.on2.vp8":
            case "vp8":
                return "VP8";
            case "dolby-vision":
                return "Dolby Vision";
            case "mpeg2":
                return "MPEG-2";
            case "mp4v-es":
            case "mpeg4":
                return "MPEG-4";
            default:
                return "";
        }
    }

    static String language(String lang) {
        String code = clean(lang).toLowerCase(Locale.ROOT);
        if (code.startsWith("zh-yue")) return "粤语";
        switch (code.split("[-_]", 2)[0]) {
            case "zh":
            case "zho":
            case "chi":
                return "中文";
            case "yue":
                return "粤语";
            case "cmn":
                return "普通话";
            case "en":
            case "eng":
                return "英语";
            case "ja":
            case "jpn":
                return "日语";
            case "ko":
            case "kor":
                return "韩语";
            case "fr":
            case "fra":
            case "fre":
                return "法语";
            case "de":
            case "deu":
            case "ger":
                return "德语";
            case "es":
            case "spa":
                return "西班牙语";
            case "ru":
            case "rus":
                return "俄语";
            default:
                return "";
        }
    }

    static String channels(int n) {
        if (n == 1) return "单声道";
        if (n == 2) return "立体声";
        return n > 2 && n <= 32 ? n + " 声道" : "";
    }

    static String fps(double rate) {
        if (!(rate > 0 && rate <= 1000)) return "";
        return String.format(Locale.US, "%.2f", rate).replaceFirst("\\.?0+$", "") + " fps";
    }

    static String summary(
            String source, String res, String mime, double rate, String lang, int channels) {
        StringBuilder out = new StringBuilder();
        for (String item :
                new String[] {
                    clean(source), res, codec(mime), fps(rate), language(lang), channels(channels)
                }) {
            if (item == null || item.isEmpty()) continue;
            if (out.length() > 0) out.append("   ");
            out.append(item);
        }
        return out.toString();
    }
}
