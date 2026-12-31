package com.cloud.movie.tv;

import java.io.IOException;
import java.net.URI;
import org.json.JSONObject;

/** Immutable session-scoped device profile shared by artwork, episode and rating clients. */
final class TvWebsiteMetadata {
    static final TvWebsiteMetadata EMPTY = new TvWebsiteMetadata();
    final String credential, apiProxy, imageProxy, language;
    final String mdbCredential;
    final boolean managed, showDouban, showTmdb, showMdb, showRotten;
    final long revision;

    private TvWebsiteMetadata() {
        revision = -1;
        language = "zh-CN";
        credential = apiProxy = imageProxy = mdbCredential = "";
        managed = showMdb = false;
        showDouban = showTmdb = showRotten = true;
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
        if (value.getInt("schemaVersion") != 1 || revision < 0) throw invalid();
        // Legacy stations only return tmdb. A partial full profile must not reset display policy.
        managed = value.has("ratings") || value.has("mdblist");
        if (managed) {
            JSONObject flags = value.getJSONObject("ratings");
            if (!Boolean.TRUE.equals(flags.get("managed"))) throw invalid();
            showDouban = flag(flags, "douban");
            showTmdb = flag(flags, "tmdb");
            showMdb = flag(flags, "mdblist");
            showRotten = flag(flags, "rotten");
            JSONObject mdb = value.getJSONObject("mdblist");
            if ("enabled".equals(mdb.getString("mode"))) {
                if (!(mdb.get("apiKey") instanceof String)) throw invalid();
                mdbCredential = mdb.getString("apiKey");
                if (!mdbCredential.matches("[A-Za-z0-9._~-]{1,2048}")) throw invalid();
            } else {
                if (!"disabled".equals(mdb.getString("mode")) || mdb.has("apiKey")) throw invalid();
                mdbCredential = "";
            }
        } else {
            mdbCredential = "";
            showDouban = showTmdb = showRotten = true;
            showMdb = false;
        }
        JSONObject service = value.getJSONObject("tmdb");
        String mode = service.getString("mode");
        if (!"enabled".equals(mode)) {
            if (!"disabled".equals(mode) || service.has("apiKey")) throw invalid();
            language = "zh-CN";
            credential = apiProxy = imageProxy = "";
            return;
        }
        if (!(service.get("apiKey") instanceof String)) throw invalid();
        credential = service.getString("apiKey");
        if (!credential.matches("[A-Za-z0-9._~-]{16,2048}")) throw invalid();
        language = service.optString("language", "zh-CN");
        if (!"zh-CN".equals(language) && !"en-US".equals(language) && !"zh-TW".equals(language))
            throw invalid();
        apiProxy = endpoint(service.optString("apiProxy", ""), "/3");
        imageProxy = endpoint(service.optString("imageProxy", ""), "/t/p");
    }

    private static boolean flag(JSONObject flags, String key) throws Exception {
        Object flag = flags.get(key);
        if (!(flag instanceof Boolean)) throw invalid();
        return (Boolean) flag;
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
        while (raw.endsWith("/")) raw = raw.substring(0, raw.length() - 1);
        return raw.endsWith(suffix) ? raw.substring(0, raw.length() - suffix.length()) : raw;
    }

    private static IOException invalid() {
        return new IOException("网站影片资料设置无效");
    }
}
