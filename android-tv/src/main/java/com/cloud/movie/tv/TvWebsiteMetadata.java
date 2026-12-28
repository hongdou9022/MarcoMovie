package com.cloud.movie.tv;

import java.io.IOException;
import java.net.URI;
import org.json.JSONObject;

/** Only the TV artwork and episode clients consume this immutable session-scoped profile. */
final class TvWebsiteMetadata {
    static final TvWebsiteMetadata EMPTY = new TvWebsiteMetadata();
    final String credential, apiProxy, imageProxy, language;
    final long revision;

    private TvWebsiteMetadata() {
        revision = -1;
        language = "zh-CN";
        credential = apiProxy = imageProxy = "";
    }

    String languageName() {
        return "zh-TW".equals(language) ? "繁體中文" : "en-US".equals(language) ? "English" : "简体中文";
    }

    static TvWebsiteMetadata read(JSONObject value) throws Exception {
        if (value == null) return EMPTY;
        return new TvWebsiteMetadata(value);
    }

    private TvWebsiteMetadata(JSONObject value) throws Exception {
        revision = value.getLong("revision");
        if (value.getInt("schemaVersion") != 1 || revision < 0 || value.has("mdblist"))
            throw invalid();
        JSONObject service = value.getJSONObject("tmdb");
        String mode = service.getString("mode");
        if (!"enabled".equals(mode)) {
            if (!"disabled".equals(mode) || service.has("apiKey")) throw invalid();
            language = "zh-CN";
            credential = apiProxy = imageProxy = "";
            return;
        }
        credential = service.getString("apiKey");
        if (!credential.matches("[A-Za-z0-9._~-]{16,2048}")) throw invalid();
        language = service.optString("language", "zh-CN");
        if (!"zh-CN".equals(language) && !"en-US".equals(language) && !"zh-TW".equals(language))
            throw invalid();
        apiProxy = endpoint(service.optString("apiProxy", ""), "/3");
        imageProxy = endpoint(service.optString("imageProxy", ""), "/t/p");
    }

    private static String endpoint(String raw, String suffix) throws Exception {
        if (raw.isEmpty()) return "";
        URI url;
        try {
            url = new URI(raw);
        } catch (Exception e) {
            throw invalid();
        }
        if (raw.length() > 1024
                || !"https".equals(url.getScheme())
                || url.getHost() == null
                || url.getUserInfo() != null
                || url.getRawQuery() != null
                || url.getFragment() != null) throw invalid();
        // The TV client appends its own path segments to both service bases.
        return raw.endsWith(suffix) ? raw.substring(0, raw.length() - suffix.length()) : raw;
    }

    private static IOException invalid() {
        return new IOException("网站影片资料设置无效");
    }
}
