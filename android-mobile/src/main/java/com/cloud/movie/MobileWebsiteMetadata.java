package com.cloud.movie;

import java.io.IOException;
import java.net.URI;
import org.json.JSONObject;

/** Immutable, account-scoped read overlay. Never copy this data into portable or local preferences. */
final class MobileWebsiteMetadata {
    static final int MAX_PROXY_LENGTH = 1024;
    static final MobileWebsiteMetadata EMPTY = new MobileWebsiteMetadata();
    final String tmdbMode, tmdbKey, apiProxy, imageProxy, language;
    final String listMode, listKey;
    final boolean ratings, douban, tmdb, list, rotten;
    final long revision;

    private MobileWebsiteMetadata() {
        revision = -1;
        tmdbMode = listMode = "disabled";
        tmdbKey = apiProxy = imageProxy = listKey = "";
        language = "zh-CN";
        ratings = false;
        douban = tmdb = list = rotten = false;
    }

    String languageName() {
        return "zh-TW".equals(language) ? "繁體中文" : "en-US".equals(language) ? "English" : "简体中文";
    }

    static MobileWebsiteMetadata read(JSONObject profile) throws Exception {
        if (profile == null) return EMPTY;
        return new MobileWebsiteMetadata(profile);
    }

    private MobileWebsiteMetadata(JSONObject profile) throws Exception {
        revision = profile.getLong("revision");
        if (profile.getInt("schemaVersion") != 1 || revision < 0) throw invalid();
        JSONObject movie = profile.getJSONObject("tmdb"), scores = profile.getJSONObject("mdblist");
        tmdbMode = mode(movie);
        listMode = mode(scores);
        tmdbKey = credential(movie, tmdbMode, 16);
        listKey = credential(scores, listMode, 1);
        apiProxy = endpoint(movie, "apiProxy");
        imageProxy = endpoint(movie, "imageProxy");
        language = movie.optString("language", "zh-CN");
        if (!"zh-CN".equals(language) && !"en-US".equals(language) && !"zh-TW".equals(language))
            throw invalid();
        JSONObject flags = profile.getJSONObject("ratings");
        ratings = flags.getBoolean("managed");
        if (!ratings) throw invalid();
        douban = flags.getBoolean("douban");
        tmdb = flags.getBoolean("tmdb");
        list = flags.getBoolean("mdblist");
        rotten = flags.getBoolean("rotten");
    }

    private static String mode(JSONObject part) throws Exception {
        String v = part.getString("mode");
        if (!"disabled".equals(v) && !"enabled".equals(v)) throw invalid();
        return v;
    }

    private static String credential(JSONObject part, String mode, int min) throws Exception {
        if (!"enabled".equals(mode)) {
            if (part.has("apiKey")) throw invalid();
            return "";
        }
        String v = part.getString("apiKey");
        if (v.length() < min || v.length() > 2048 || !v.matches("[A-Za-z0-9._~-]+"))
            throw invalid();
        return v;
    }

    private static String endpoint(JSONObject o, String field) throws Exception {
        String raw = o.optString(field, "");
        if (raw.isEmpty()) return "";
        if (raw.length() > MAX_PROXY_LENGTH || !"enabled".equals(o.getString("mode")))
            throw invalid();
        URI uri;
        try {
            uri = new URI(raw);
        } catch (Exception e) {
            throw invalid();
        }
        if (!"https".equals(uri.getScheme())
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getFragment() != null) throw invalid();
        return raw;
    }

    private static IOException invalid() {
        return new IOException("网站影视元数据配置无效");
    }

    String summary() {
        return revision < 0
                ? "等待网站同步"
                : "enabled".equals(tmdbMode) ? "网站已配置 · " + language : "网站未配置";
    }
}
