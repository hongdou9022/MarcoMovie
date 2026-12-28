// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Android TV online subtitle API configuration, search, download, ZIP extraction, and charset
 * normalization engine.
 *
 * <p>Supports user-supplied credentials for ASSRT (射手网伪, {@code api.assrt.net}), OpenSubtitles
 * REST v1 ({@code api.opensubtitles.com}), and any custom HTTP/HTTPS JSON subtitle API endpoint.
 * Zero built-in API keys or hardcoded third-party pirate URLs. Credentials are stored encrypted in
 * the dedicated {@code tv_online_subtitle_api} SharedPreferences file (keeping {@link Prefs#KEYS}
 * untouched) and strictly disabled while Privacy Space is active.
 */
final class TvOnlineSubtitleService {
    static final String PREF_FILE = "tv_online_subtitle_api";
    private static final String KEY_ASSRT_TOKEN = "assrt_token_enc";
    private static final String KEY_OPENSUBTITLES_KEY = "opensubtitles_key_enc";
    private static final String KEY_CUSTOM_URL = "custom_api_url";
    private static final String KEY_CUSTOM_KEY = "custom_api_key_enc";
    private static final String KEY_CUSTOM_NAME = "custom_api_name";

    static final String DEFAULT_ASSRT_BASE = "https://api.assrt.net";
    static final String DEFAULT_OPENSUBTITLES_BASE = "https://api.opensubtitles.com";
    static final int MAX_SUBTITLE_BYTES = 6 * 1024 * 1024;
    static final int MAX_CACHED_SUBTITLE_FILES = 24;
    private static final String SUBTITLE_UA = "MarcoMovieTV/1.0";

    private static final Pattern SRT_DOT_TIME =
            Pattern.compile("(\\d{2}:\\d{2}:\\d{2})\\.(\\d{3})");
    private static final Pattern EPISODE_TOKEN =
            Pattern.compile(
                    "(?i)(?:\\bS\\d{1,2}E0*(\\d{1,4})\\b|\\bEP?0*(\\d{1,4})\\b|第\\s*0*(\\d{1,4})\\s*[集话話])");

    static final class Config {
        final String assrtToken;
        final String openSubtitlesKey;
        final String customApiUrl;
        final String customApiKey;
        final String customApiName;

        Config(
                String assrtToken,
                String openSubtitlesKey,
                String customApiUrl,
                String customApiKey,
                String customApiName) {
            this.assrtToken = cleanSecret(assrtToken);
            this.openSubtitlesKey = cleanSecret(openSubtitlesKey);
            this.customApiUrl = normalizeEndpointUrl(customApiUrl);
            this.customApiKey = cleanSecret(customApiKey);
            String nm = customApiName == null ? "" : customApiName.trim();
            this.customApiName = nm.isEmpty() ? "自定义字幕源" : nm;
        }

        boolean hasAssrt() {
            return !assrtToken.isEmpty();
        }

        boolean hasOpenSubtitles() {
            return !openSubtitlesKey.isEmpty();
        }

        boolean hasCustom() {
            return !customApiUrl.isEmpty();
        }

        boolean hasAnyProvider() {
            return hasAssrt() || hasOpenSubtitles() || hasCustom();
        }

        int configuredCount() {
            int n = 0;
            if (hasAssrt()) n++;
            if (hasOpenSubtitles()) n++;
            if (hasCustom()) n++;
            return n;
        }

        String summaryLabel() {
            List<String> active = new ArrayList<>(3);
            if (hasAssrt()) active.add("射手网(ASSRT)");
            if (hasOpenSubtitles()) active.add("OpenSubtitles");
            if (hasCustom()) active.add(customApiName);
            if (active.isEmpty()) return "未配置 · 可配射手网 / OpenSubtitles / 自定义 API";
            StringBuilder sb = new StringBuilder("已配置：");
            for (int i = 0; i < active.size(); i++) {
                if (i > 0) sb.append(" + ");
                sb.append(active.get(i));
            }
            return sb.toString();
        }
    }

    static final class SubtitleCandidate {
        final String provider; // "assrt", "opensubtitles", "custom"
        final String providerLabel;
        final String id;
        final String title;
        final String language;
        final String format;
        final String directUrl;
        final int rankScore;

        SubtitleCandidate(
                String provider,
                String providerLabel,
                String id,
                String title,
                String language,
                String format,
                String directUrl,
                int rankScore) {
            this.provider = provider == null ? "" : provider;
            this.providerLabel = providerLabel == null ? "" : providerLabel;
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.language = language == null ? "" : language;
            this.format = format == null ? "" : format;
            this.directUrl = directUrl == null ? "" : directUrl;
            this.rankScore = rankScore;
        }

        String displayBadge() {
            StringBuilder sb = new StringBuilder(providerLabel);
            if (!language.isEmpty()) sb.append(" · ").append(language);
            if (!format.isEmpty()) sb.append(" · ").append(format.toUpperCase(Locale.ROOT));
            return sb.toString();
        }
    }

    static final class StagedSubtitle {
        final File file;
        final String mime;
        final String displayName;

        StagedSubtitle(File file, String mime, String displayName) {
            this.file = file;
            this.mime = mime;
            this.displayName = displayName;
        }
    }

    static final class ProbeResult {
        final String provider;
        final boolean ok;
        final String message;
        final long latencyMs;

        ProbeResult(String provider, boolean ok, String message, long latencyMs) {
            this.provider = provider;
            this.ok = ok;
            this.message = message;
            this.latencyMs = latencyMs;
        }
    }

    private TvOnlineSubtitleService() {}

    static Config loadConfig(Context ctx) {
        if (ctx == null || PrivacySpace.active) {
            return new Config("", "", "", "", "");
        }
        SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        String assrt = decryptSafe(sp.getString(KEY_ASSRT_TOKEN, ""));
        String osKey = decryptSafe(sp.getString(KEY_OPENSUBTITLES_KEY, ""));
        String customUrl = sp.getString(KEY_CUSTOM_URL, "");
        String customKey = decryptSafe(sp.getString(KEY_CUSTOM_KEY, ""));
        String customName = sp.getString(KEY_CUSTOM_NAME, "");
        return new Config(assrt, osKey, customUrl, customKey, customName);
    }

    static void saveConfig(
            Context ctx,
            String assrtToken,
            String openSubtitlesKey,
            String customApiUrl,
            String customApiKey,
            String customApiName) {
        if (ctx == null || PrivacySpace.active) return;
        Config clean =
                new Config(assrtToken, openSubtitlesKey, customApiUrl, customApiKey, customApiName);
        SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_ASSRT_TOKEN, encryptSafe(clean.assrtToken))
                .putString(KEY_OPENSUBTITLES_KEY, encryptSafe(clean.openSubtitlesKey))
                .putString(KEY_CUSTOM_URL, clean.customApiUrl)
                .putString(KEY_CUSTOM_KEY, encryptSafe(clean.customApiKey))
                .putString(KEY_CUSTOM_NAME, clean.hasCustom() ? clean.customApiName : "")
                .apply();
    }

    static void clearConfig(Context ctx) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit().clear().apply();
    }

    private static String encryptSafe(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            String enc = SecureStorage.encrypt(plain);
            return enc != null ? enc : plain;
        } catch (Throwable ignored) {
            return plain;
        }
    }

    private static String decryptSafe(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        try {
            String dec = SecureStorage.decrypt(stored);
            return cleanSecret(dec);
        } catch (Throwable ignored) {
            return cleanSecret(stored);
        }
    }

    static String cleanSecret(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\r", "").replace("\n", "").trim();
        if (s.regionMatches(true, 0, "Bearer ", 0, 7)) {
            s = s.substring(7).trim();
        }
        return s;
    }

    static String normalizeEndpointUrl(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\r", "").replace("\n", "").trim();
        if (s.isEmpty()) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (s.contains("://")) return "";
            s = "https://" + s;
        }
        try {
            // Allow placeholder tokens like {query} during validation
            String check =
                    s.replace("{query}", "test").replace("{title}", "test").replace("{q}", "test");
            URL u = new URL(check);
            String host = u.getHost();
            if (host == null || host.trim().isEmpty()) return "";
            return s;
        } catch (Exception ignored) {
            return "";
        }
    }

    static String defaultSubtitleQuery(String rawTitle, String episodeName) {
        String cleanTitle = TvTitleNormalizer.normalizeTitleForBackdrop(rawTitle);
        if (cleanTitle.isEmpty()) {
            cleanTitle = rawTitle == null ? "" : rawTitle.trim();
        }
        if (cleanTitle.isEmpty()) return "";
        int ep = extractEpisodeNumber(episodeName);
        if (ep > 0) {
            return cleanTitle + " " + String.format(Locale.US, "E%02d", ep);
        }
        return cleanTitle;
    }

    static String normalizeManualQuery(String raw) {
        if (raw == null) return "";
        String norm = raw.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
        return norm.length() > 120 ? norm.substring(0, 120).trim() : norm;
    }

    static int extractEpisodeNumber(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        Matcher m = EPISODE_TOKEN.matcher(text);
        if (m.find()) {
            for (int g = 1; g <= m.groupCount(); g++) {
                String v = m.group(g);
                if (v != null && !v.isEmpty()) {
                    try {
                        int n = Integer.parseInt(v);
                        if (n > 0 && n <= 2000) return n;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return 0;
    }

    static List<SubtitleCandidate> searchSubtitlesSync(
            Config cfg, String rawQuery, int episodeNumber) {
        return searchSubtitlesSync(
                cfg, rawQuery, episodeNumber, DEFAULT_ASSRT_BASE, DEFAULT_OPENSUBTITLES_BASE);
    }

    static List<SubtitleCandidate> searchSubtitlesSync(
            Config cfg, String rawQuery, int episodeNumber, String assrtBase, String openSubBase) {
        List<SubtitleCandidate> results = new ArrayList<>();
        if (cfg == null || !cfg.hasAnyProvider() || PrivacySpace.active) return results;
        String query = normalizeManualQuery(rawQuery);
        if (query.isEmpty()) return results;
        int effectiveEp = episodeNumber > 0 ? episodeNumber : extractEpisodeNumber(query);

        if (cfg.hasAssrt()) {
            results.addAll(searchAssrt(cfg.assrtToken, query, effectiveEp, assrtBase));
        }
        if (cfg.hasOpenSubtitles()) {
            results.addAll(
                    searchOpenSubtitles(cfg.openSubtitlesKey, query, effectiveEp, openSubBase));
        }
        if (cfg.hasCustom()) {
            results.addAll(searchCustomApi(cfg, query, effectiveEp));
        }
        Collections.sort(results, (a, b) -> Integer.compare(b.rankScore, a.rankScore));
        return results;
    }

    private static List<SubtitleCandidate> searchAssrt(
            String token, String query, int episodeNumber, String base) {
        List<SubtitleCandidate> out = new ArrayList<>();
        try {
            String origin =
                    trimTrailingSlash(base == null || base.isEmpty() ? DEFAULT_ASSRT_BASE : base);
            String url =
                    origin
                            + "/v1/sub/search?token="
                            + URLEncoder.encode(token, "UTF-8")
                            + "&q="
                            + URLEncoder.encode(query, "UTF-8")
                            + "&cnt=15&no_muxer=1";
            HttpReply reply = httpRequest("GET", url, null, null, 7000, 10000);
            if (!reply.isOk()) return out;
            String body = new String(reply.body, StandardCharsets.UTF_8).trim();
            if (!body.startsWith("{")) return out;
            JSONObject root = new JSONObject(body);
            if (root.optInt("status", 0) != 0) return out;
            JSONObject sub = root.optJSONObject("sub");
            JSONArray subs = sub != null ? sub.optJSONArray("subs") : null;
            if (subs == null) return out;
            for (int i = 0; i < subs.length(); i++) {
                JSONObject item = subs.optJSONObject(i);
                if (item == null) continue;
                String id = String.valueOf(item.optLong("id", 0L));
                if ("0".equals(id)) continue;
                String title = item.optString("native_name", "").trim();
                if (title.isEmpty()) title = item.optString("videoname", "").trim();
                if (title.isEmpty()) title = "射手字幕 #" + id;
                String format = item.optString("subtype", "").trim();
                String lang = "";
                JSONObject langObj = item.optJSONObject("lang");
                if (langObj != null) lang = langObj.optString("desc", "").trim();
                int score = scoreCandidate(title, lang, format, episodeNumber) + 15;
                out.add(new SubtitleCandidate("assrt", "射手网", id, title, lang, format, "", score));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<SubtitleCandidate> searchOpenSubtitles(
            String apiKey, String query, int episodeNumber, String base) {
        List<SubtitleCandidate> out = new ArrayList<>();
        try {
            String origin =
                    trimTrailingSlash(
                            base == null || base.isEmpty() ? DEFAULT_OPENSUBTITLES_BASE : base);
            String url =
                    origin
                            + "/api/v1/subtitles?query="
                            + URLEncoder.encode(query, "UTF-8")
                            + "&languages=zh-cn,zh-tw,en";
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Api-Key", apiKey);
            headers.put("Accept", "application/json");
            HttpReply reply = httpRequest("GET", url, headers, null, 7000, 10000);
            if (!reply.isOk()) return out;
            String body = new String(reply.body, StandardCharsets.UTF_8).trim();
            if (!body.startsWith("{")) return out;
            JSONObject root = new JSONObject(body);
            JSONArray data = root.optJSONArray("data");
            if (data == null) return out;
            for (int i = 0; i < data.length() && out.size() < 15; i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null) continue;
                JSONObject attr = item.optJSONObject("attributes");
                if (attr == null) continue;
                JSONArray files = attr.optJSONArray("files");
                if (files == null || files.length() == 0) continue;
                JSONObject fileObj = files.optJSONObject(0);
                if (fileObj == null) continue;
                long fileId = fileObj.optLong("file_id", 0L);
                if (fileId <= 0L) continue;
                String title = attr.optString("release", "").trim();
                if (title.isEmpty()) title = fileObj.optString("file_name", "").trim();
                if (title.isEmpty()) title = "OpenSubtitles #" + fileId;
                String lang = attr.optString("language", "").trim();
                String fmt = extractExt(fileObj.optString("file_name", ""));
                if (fmt.isEmpty()) fmt = "srt";
                int score = scoreCandidate(title, lang, fmt, episodeNumber);
                out.add(
                        new SubtitleCandidate(
                                "opensubtitles",
                                "OpenSubtitles",
                                String.valueOf(fileId),
                                title,
                                lang,
                                fmt,
                                "",
                                score));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<SubtitleCandidate> searchCustomApi(
            Config cfg, String query, int episodeNumber) {
        List<SubtitleCandidate> out = new ArrayList<>();
        try {
            String url = buildCustomSearchUrl(cfg.customApiUrl, query);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Accept", "application/json");
            if (!cfg.customApiKey.isEmpty()) {
                headers.put("Authorization", "Bearer " + cfg.customApiKey);
                headers.put("X-API-Key", cfg.customApiKey);
            }
            HttpReply reply = httpRequest("GET", url, headers, null, 7000, 10000);
            if (!reply.isOk()) return out;
            String body = new String(reply.body, StandardCharsets.UTF_8).trim();
            JSONArray arr = extractJsonArray(body);
            if (arr == null) return out;
            for (int i = 0; i < arr.length() && out.size() < 20; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String directUrl =
                        firstNonEmpty(
                                item.optString("url", ""),
                                item.optString("download_url", ""),
                                item.optString("downloadUrl", ""),
                                item.optString("link", ""),
                                item.optString("file_url", ""));
                if (directUrl.isEmpty()
                        || (!directUrl.startsWith("http://")
                                && !directUrl.startsWith("https://"))) {
                    continue;
                }
                String title =
                        firstNonEmpty(
                                item.optString("title", ""),
                                item.optString("name", ""),
                                item.optString("filename", ""),
                                item.optString("native_name", ""),
                                item.optString("release", ""));
                if (title.isEmpty()) title = cfg.customApiName + " #" + (i + 1);
                String lang =
                        firstNonEmpty(item.optString("language", ""), item.optString("lang", ""));
                String fmt =
                        firstNonEmpty(
                                item.optString("format", ""),
                                item.optString("subtype", ""),
                                item.optString("ext", ""),
                                extractExt(title),
                                extractExt(directUrl));
                String id = firstNonEmpty(item.optString("id", ""), String.valueOf(i + 1));
                int score = scoreCandidate(title, lang, fmt, episodeNumber) + 10;
                out.add(
                        new SubtitleCandidate(
                                "custom",
                                cfg.customApiName,
                                id,
                                title,
                                lang,
                                fmt,
                                directUrl,
                                score));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String buildCustomSearchUrl(String template, String query) throws IOException {
        String encoded = URLEncoder.encode(query, "UTF-8");
        if (template.contains("{query}")
                || template.contains("{title}")
                || template.contains("{q}")) {
            return template.replace("{query}", encoded)
                    .replace("{title}", encoded)
                    .replace("{q}", encoded);
        }
        return template + (template.contains("?") ? "&" : "?") + "q=" + encoded;
    }

    private static JSONArray extractJsonArray(String body) {
        try {
            if (body.startsWith("[")) return new JSONArray(body);
            if (!body.startsWith("{")) return null;
            JSONObject root = new JSONObject(body);
            for (String key : new String[] {"results", "data", "subs", "list", "items"}) {
                JSONArray a = root.optJSONArray(key);
                if (a != null) return a;
            }
            JSONObject sub = root.optJSONObject("sub");
            if (sub != null && sub.optJSONArray("subs") != null) {
                return sub.optJSONArray("subs");
            }
            JSONObject dataObj = root.optJSONObject("data");
            if (dataObj != null) {
                for (String key : new String[] {"subs", "list", "items", "results"}) {
                    JSONArray a = dataObj.optJSONArray(key);
                    if (a != null) return a;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static int scoreCandidate(String title, String lang, String fmt, int episodeNumber) {
        int score = 0;
        String combined =
                ((title == null ? "" : title) + " " + (lang == null ? "" : lang))
                        .toLowerCase(Locale.ROOT);
        if (episodeNumber > 0) {
            int candEp = extractEpisodeNumber(title);
            if (candEp == episodeNumber) score += 50;
            else if (candEp > 0) score -= 25;
        }
        if (combined.contains("双语") || combined.contains("中英") || combined.contains("简英")) {
            score += 36;
        } else if (combined.contains("简")
                || combined.contains("chs")
                || combined.contains("zh-cn")
                || combined.contains("zh_cn")
                || combined.contains("sc")) {
            score += 32;
        } else if (combined.contains("中")
                || combined.contains("繁")
                || combined.contains("cht")
                || combined.contains("zh")) {
            score += 24;
        } else if (combined.contains("en")) {
            score += 8;
        }
        String f = fmt == null ? "" : fmt.toLowerCase(Locale.ROOT);
        if (f.contains("ass") || f.contains("ssa")) score += 12;
        else if (f.contains("srt")) score += 10;
        else if (f.contains("vtt")) score += 6;
        return score;
    }

    static StagedSubtitle downloadAndStageSubtitleSync(
            Config cfg, SubtitleCandidate cand, File cacheDir, int episodeNumber)
            throws IOException {
        return downloadAndStageSubtitleSync(
                cfg, cand, cacheDir, episodeNumber, DEFAULT_ASSRT_BASE, DEFAULT_OPENSUBTITLES_BASE);
    }

    static StagedSubtitle downloadAndStageSubtitleSync(
            Config cfg,
            SubtitleCandidate cand,
            File cacheDir,
            int episodeNumber,
            String assrtBase,
            String openSubBase)
            throws IOException {
        if (cfg == null || cand == null || cacheDir == null || PrivacySpace.active) {
            throw new IOException("在线字幕下载条件不满足");
        }
        String downloadUrl = cand.directUrl;
        String suggestedName = cand.title;
        Map<String, String> downloadHeaders = new LinkedHashMap<>();

        if ("assrt".equals(cand.provider)) {
            if (!cfg.hasAssrt()) throw new IOException("未配置射手网 Token");
            String origin =
                    trimTrailingSlash(
                            assrtBase == null || assrtBase.isEmpty()
                                    ? DEFAULT_ASSRT_BASE
                                    : assrtBase);
            String detailUrl =
                    origin
                            + "/v1/sub/detail?token="
                            + URLEncoder.encode(cfg.assrtToken, "UTF-8")
                            + "&id="
                            + URLEncoder.encode(cand.id, "UTF-8");
            HttpReply detailReply = httpRequest("GET", detailUrl, null, null, 7000, 12000);
            if (!detailReply.isOk()) {
                throw new IOException("射手网字幕详情请求失败 (HTTP " + detailReply.code + ")");
            }
            String[] picked =
                    pickAssrtDownloadUrl(
                            new String(detailReply.body, StandardCharsets.UTF_8), episodeNumber);
            downloadUrl = picked[0];
            if (!picked[1].isEmpty()) suggestedName = picked[1];
        } else if ("opensubtitles".equals(cand.provider)) {
            if (!cfg.hasOpenSubtitles()) throw new IOException("未配置 OpenSubtitles API Key");
            String origin =
                    trimTrailingSlash(
                            openSubBase == null || openSubBase.isEmpty()
                                    ? DEFAULT_OPENSUBTITLES_BASE
                                    : openSubBase);
            String dlApi = origin + "/api/v1/download";
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Api-Key", cfg.openSubtitlesKey);
            headers.put("Accept", "application/json");
            headers.put("Content-Type", "application/json");
            long fileId;
            try {
                fileId = Long.parseLong(cand.id);
            } catch (NumberFormatException e) {
                throw new IOException("无效的 OpenSubtitles 文件 ID");
            }
            byte[] payload = ("{\"file_id\":" + fileId + "}").getBytes(StandardCharsets.UTF_8);
            HttpReply dlReply = httpRequest("POST", dlApi, headers, payload, 7000, 12000);
            if (!dlReply.isOk()) {
                throw new IOException("OpenSubtitles 下载授权失败 (HTTP " + dlReply.code + ")");
            }
            try {
                JSONObject json = new JSONObject(new String(dlReply.body, StandardCharsets.UTF_8));
                downloadUrl = json.optString("link", "").trim();
                String fn = json.optString("file_name", "").trim();
                if (!fn.isEmpty()) suggestedName = fn;
            } catch (Exception e) {
                throw new IOException("解析 OpenSubtitles 下载地址失败");
            }
        } else if ("custom".equals(cand.provider)) {
            if (!cfg.customApiKey.isEmpty() && sameOrigin(cfg.customApiUrl, downloadUrl)) {
                downloadHeaders.put("Authorization", "Bearer " + cfg.customApiKey);
                downloadHeaders.put("X-API-Key", cfg.customApiKey);
            }
        }

        if (downloadUrl == null
                || downloadUrl.isEmpty()
                || (!downloadUrl.startsWith("http://") && !downloadUrl.startsWith("https://"))) {
            throw new IOException("未获取到有效字幕下载地址");
        }
        HttpReply fileReply = httpRequest("GET", downloadUrl, downloadHeaders, null, 8000, 15000);
        if (!fileReply.isOk() || fileReply.body == null || fileReply.body.length == 0) {
            throw new IOException("字幕文件下载失败 (HTTP " + fileReply.code + ")");
        }
        return stageSubtitleBytes(
                fileReply.body, suggestedName, cand.format, episodeNumber, cacheDir);
    }

    static String[] pickAssrtDownloadUrl(String detailJson, int episodeNumber) throws IOException {
        try {
            JSONObject root = new JSONObject(detailJson);
            if (root.optInt("status", 0) != 0) {
                throw new IOException(root.optString("errmsg", "射手网接口返回错误"));
            }
            JSONObject sub = root.optJSONObject("sub");
            JSONArray subs = sub != null ? sub.optJSONArray("subs") : null;
            if (subs == null || subs.length() == 0) {
                throw new IOException("射手网未返回字幕详情");
            }
            JSONObject first = subs.getJSONObject(0);
            JSONArray filelist = first.optJSONArray("filelist");
            String bestFileUrl = "";
            String bestFileName = "";
            int bestScore = Integer.MIN_VALUE;
            if (filelist != null) {
                for (int i = 0; i < filelist.length(); i++) {
                    JSONObject f = filelist.optJSONObject(i);
                    if (f == null) continue;
                    String fn = f.optString("f", "").trim();
                    String fu = f.optString("url", "").trim();
                    if (fu.isEmpty()) continue;
                    String ext = extractExt(fn);
                    if (!isSupportedSubtitleExt(ext)) continue;
                    int sc = scoreCandidate(fn, "", ext, episodeNumber);
                    if (sc > bestScore) {
                        bestScore = sc;
                        bestFileUrl = fu;
                        bestFileName = fn;
                    }
                }
            }
            if (!bestFileUrl.isEmpty()) {
                return new String[] {bestFileUrl, bestFileName};
            }
            String archiveUrl = first.optString("url", "").trim();
            String archiveName = first.optString("filename", "").trim();
            return new String[] {archiveUrl, archiveName};
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("解析射手网字幕详情失败");
        }
    }

    /**
     * Pure-JVM subtitle staging: handles ZIP archives (with UTF-8/GB18030 filenames and path
     * traversal protection), transcodes GB18030/Big5/UTF-16/UTF-8 to clean UTF-8, sniffs the
     * actual format (.ass/.ssa/.srt/.vtt/.ttml), and writes into a bounded cache directory.
     */
    static StagedSubtitle stageSubtitleBytes(
            byte[] rawBytes,
            String suggestedName,
            String hintedFormat,
            int episodeNumber,
            File cacheDir)
            throws IOException {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IOException("字幕内容为空");
        }
        if (rawBytes.length > MAX_SUBTITLE_BYTES) {
            throw new IOException("字幕文件体积超过 6MB 上限");
        }
        byte[] contentBytes = rawBytes;
        String effectiveName = suggestedName == null ? "" : suggestedName.trim();

        if (isZipArchive(rawBytes)) {
            ExtractedEntry extracted = extractBestSubtitleFromZip(rawBytes, episodeNumber);
            if (extracted == null || extracted.bytes.length == 0) {
                throw new IOException("压缩包内未找到支持的字幕文件（.srt / .ass / .ssa / .vtt）");
            }
            contentBytes = extracted.bytes;
            if (!extracted.name.isEmpty()) effectiveName = extracted.name;
        } else if (isRarArchive(rawBytes)) {
            throw new IOException("该字幕为 RAR 压缩包，请选择单文件或 ZIP 格式的字幕条目");
        }

        String text = decodeSubtitleText(contentBytes);
        if (text.trim().isEmpty()) {
            throw new IOException("字幕文本解码为空");
        }
        String ext = sniffSubtitleExtension(text, effectiveName, hintedFormat);
        if ("srt".equals(ext)) {
            text = SRT_DOT_TIME.matcher(text).replaceAll("$1,$2");
        }
        String mime = mimeForExt(ext);

        File subDir = new File(cacheDir, "tv_online_subtitles");
        if (!subDir.exists()) subDir.mkdirs();
        pruneOldFiles(subDir, MAX_CACHED_SUBTITLE_FILES - 1);

        String hash = sha1Short(text.getBytes(StandardCharsets.UTF_8));
        File outFile = new File(subDir, "sub_" + hash + "." + ext);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        String cleanLabel = effectiveName.isEmpty() ? ("在线字幕." + ext) : baseName(effectiveName);
        if (cleanLabel.length() > 48) cleanLabel = cleanLabel.substring(0, 48) + "…";
        return new StagedSubtitle(outFile, mime, cleanLabel);
    }

    static List<ProbeResult> testConnectivitySync(Config cfg) {
        return testConnectivitySync(cfg, DEFAULT_ASSRT_BASE, DEFAULT_OPENSUBTITLES_BASE);
    }

    static List<ProbeResult> testConnectivitySync(
            Config cfg, String assrtBase, String openSubBase) {
        List<ProbeResult> results = new ArrayList<>();
        if (cfg == null || !cfg.hasAnyProvider()) {
            results.add(new ProbeResult("在线字幕", false, "尚未配置任何字幕 API", 0L));
            return results;
        }
        if (cfg.hasAssrt()) {
            long t0 = System.currentTimeMillis();
            try {
                String origin =
                        trimTrailingSlash(
                                assrtBase == null || assrtBase.isEmpty()
                                        ? DEFAULT_ASSRT_BASE
                                        : assrtBase);
                String url =
                        origin
                                + "/v1/sub/search?token="
                                + URLEncoder.encode(cfg.assrtToken, "UTF-8")
                                + "&q=Matrix&cnt=1";
                HttpReply r = httpRequest("GET", url, null, null, 6000, 8000);
                long dt = Math.max(1L, System.currentTimeMillis() - t0);
                if (!r.isOk()) {
                    results.add(new ProbeResult("射手网 (ASSRT)", false, "HTTP " + r.code, dt));
                } else {
                    JSONObject obj = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
                    int st = obj.optInt("status", -1);
                    if (st == 0) {
                        results.add(new ProbeResult("射手网 (ASSRT)", true, "Token 有效，连接正常", dt));
                    } else {
                        String em = obj.optString("errmsg", "status=" + st);
                        results.add(new ProbeResult("射手网 (ASSRT)", false, em, dt));
                    }
                }
            } catch (Exception e) {
                results.add(
                        new ProbeResult(
                                "射手网 (ASSRT)",
                                false,
                                e.getMessage() == null ? "网络异常" : e.getMessage(),
                                Math.max(1L, System.currentTimeMillis() - t0)));
            }
        }
        if (cfg.hasOpenSubtitles()) {
            long t0 = System.currentTimeMillis();
            try {
                String origin =
                        trimTrailingSlash(
                                openSubBase == null || openSubBase.isEmpty()
                                        ? DEFAULT_OPENSUBTITLES_BASE
                                        : openSubBase);
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Api-Key", cfg.openSubtitlesKey);
                headers.put("Accept", "application/json");
                HttpReply r =
                        httpRequest(
                                "GET",
                                origin + "/api/v1/subtitles?query=Matrix&languages=zh-cn",
                                headers,
                                null,
                                6000,
                                8000);
                long dt = Math.max(1L, System.currentTimeMillis() - t0);
                if (r.isOk()) {
                    results.add(new ProbeResult("OpenSubtitles", true, "API Key 有效，连接正常", dt));
                } else if (r.code == 401 || r.code == 403) {
                    results.add(
                            new ProbeResult(
                                    "OpenSubtitles",
                                    false,
                                    "API Key 无效或被拒 (HTTP " + r.code + ")",
                                    dt));
                } else {
                    results.add(new ProbeResult("OpenSubtitles", false, "HTTP " + r.code, dt));
                }
            } catch (Exception e) {
                results.add(
                        new ProbeResult(
                                "OpenSubtitles",
                                false,
                                e.getMessage() == null ? "网络异常" : e.getMessage(),
                                Math.max(1L, System.currentTimeMillis() - t0)));
            }
        }
        if (cfg.hasCustom()) {
            long t0 = System.currentTimeMillis();
            try {
                String url = buildCustomSearchUrl(cfg.customApiUrl, "Matrix");
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Accept", "application/json");
                if (!cfg.customApiKey.isEmpty()) {
                    headers.put("Authorization", "Bearer " + cfg.customApiKey);
                    headers.put("X-API-Key", cfg.customApiKey);
                }
                HttpReply r = httpRequest("GET", url, headers, null, 6000, 8000);
                long dt = Math.max(1L, System.currentTimeMillis() - t0);
                if (!r.isOk()) {
                    results.add(new ProbeResult(cfg.customApiName, false, "HTTP " + r.code, dt));
                } else {
                    JSONArray arr =
                            extractJsonArray(new String(r.body, StandardCharsets.UTF_8).trim());
                    if (arr != null) {
                        results.add(
                                new ProbeResult(
                                        cfg.customApiName,
                                        true,
                                        "返回有效 JSON（" + arr.length() + " 条）",
                                        dt));
                    } else {
                        results.add(new ProbeResult(cfg.customApiName, false, "返回非预期 JSON 结构", dt));
                    }
                }
            } catch (Exception e) {
                results.add(
                        new ProbeResult(
                                cfg.customApiName,
                                false,
                                e.getMessage() == null ? "网络异常" : e.getMessage(),
                                Math.max(1L, System.currentTimeMillis() - t0)));
            }
        }
        return results;
    }

    // =========================================================================
    // ZIP, Charset & Format Helpers
    // =========================================================================

    private static boolean isZipArchive(byte[] b) {
        return b != null && b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
    }

    private static boolean isRarArchive(byte[] b) {
        return b != null
                && b.length >= 4
                && b[0] == 'R'
                && b[1] == 'a'
                && b[2] == 'r'
                && b[3] == '!';
    }

    private static final class ExtractedEntry {
        final String name;
        final byte[] bytes;

        ExtractedEntry(String name, byte[] bytes) {
            this.name = name;
            this.bytes = bytes;
        }
    }

    private static ExtractedEntry extractBestSubtitleFromZip(byte[] zipBytes, int episodeNumber) {
        Charset[] charsets = {StandardCharsets.UTF_8, safeCharset("GB18030")};
        for (Charset cs : charsets) {
            if (cs == null) continue;
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), cs)) {
                ExtractedEntry best = null;
                int bestScore = Integer.MIN_VALUE;
                ZipEntry entry;
                int guardCount = 0;
                while ((entry = zis.getNextEntry()) != null && ++guardCount <= 128) {
                    if (entry.isDirectory()) continue;
                    String entryName = entry.getName();
                    if (entryName == null
                            || entryName.contains("..")
                            || entryName.startsWith("/")
                            || entryName.startsWith("\\")
                            || entryName.startsWith("__MACOSX/")) {
                        continue;
                    }
                    String ext = extractExt(entryName);
                    if (!isSupportedSubtitleExt(ext)) continue;
                    byte[] data = readBounded(zis, MAX_SUBTITLE_BYTES);
                    if (data.length == 0) continue;
                    int score = scoreCandidate(entryName, "", ext, episodeNumber);
                    if (score > bestScore) {
                        bestScore = score;
                        best = new ExtractedEntry(baseName(entryName), data);
                    }
                }
                if (best != null) return best;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static String decodeSubtitleText(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        int offset = 0;
        if (raw.length >= 3
                && (raw[0] & 0xFF) == 0xEF
                && (raw[1] & 0xFF) == 0xBB
                && (raw[2] & 0xFF) == 0xBF) {
            offset = 3;
            return new String(raw, offset, raw.length - offset, StandardCharsets.UTF_8);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
        }
        String strictUtf8 = tryDecodeStrict(raw, StandardCharsets.UTF_8);
        if (strictUtf8 != null) return stripBom(strictUtf8);
        Charset gb = safeCharset("GB18030");
        if (gb != null) {
            String decoded = tryDecodeStrict(raw, gb);
            if (decoded != null) return stripBom(decoded);
        }
        Charset big5 = safeCharset("Big5");
        if (big5 != null) {
            String decoded = tryDecodeStrict(raw, big5);
            if (decoded != null) return stripBom(decoded);
        }
        return stripBom(new String(raw, StandardCharsets.UTF_8));
    }

    private static String tryDecodeStrict(byte[] raw, Charset cs) {
        try {
            CharsetDecoder dec =
                    cs.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer cb = dec.decode(ByteBuffer.wrap(raw));
            return cb.toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static String stripBom(String s) {
        if (s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF') {
            return s.substring(1);
        }
        return s == null ? "" : s;
    }

    static String sniffSubtitleExtension(String text, String name, String hintedFormat) {
        String head = text.length() > 1024 ? text.substring(0, 1024) : text;
        String headLower = head.toLowerCase(Locale.ROOT);
        if (headLower.contains("[script info]") || headLower.contains("[v4+ styles]")) {
            return "ass";
        }
        if (headLower.contains("[v4 styles]")) {
            return "ssa";
        }
        if (head.trim().startsWith("WEBVTT")) {
            return "vtt";
        }
        if (headLower.contains("<tt") && headLower.contains("ns/ttml")) {
            return "ttml";
        }
        if (head.contains("-->")) {
            return "srt";
        }
        String ext = extractExt(name);
        if (isSupportedSubtitleExt(ext)) return ext;
        String hint = hintedFormat == null ? "" : hintedFormat.trim().toLowerCase(Locale.ROOT);
        if (isSupportedSubtitleExt(hint)) return hint;
        return "srt";
    }

    static String mimeForExt(String ext) {
        if ("ass".equals(ext) || "ssa".equals(ext)) return "text/x-ssa";
        if ("vtt".equals(ext)) return "text/vtt";
        if ("ttml".equals(ext) || "xml".equals(ext)) return "application/ttml+xml";
        return "application/x-subrip";
    }

    static boolean isSupportedSubtitleExt(String ext) {
        if (ext == null) return false;
        String e = ext.toLowerCase(Locale.ROOT);
        return "srt".equals(e)
                || "ass".equals(e)
                || "ssa".equals(e)
                || "vtt".equals(e)
                || "ttml".equals(e);
    }

    private static String extractExt(String nameOrUrl) {
        if (nameOrUrl == null || nameOrUrl.isEmpty()) return "";
        String clean = nameOrUrl;
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int dot = clean.lastIndexOf('.');
        if (dot < 0 || dot + 1 >= clean.length()) return "";
        String ext = clean.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
        return ext.length() <= 6 ? ext : "";
    }

    private static String baseName(String path) {
        if (path == null) return "";
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static Charset safeCharset(String name) {
        try {
            return Charset.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void pruneOldFiles(File dir, int maxKeep) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= maxKeep) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int toDelete = files.length - maxKeep;
        for (int i = 0; i < toDelete; i++) {
            files[i].delete();
        }
    }

    private static String sha1Short(byte[] data) {
        try {
            byte[] dig = MessageDigest.getInstance("SHA-1").digest(data);
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < dig.length; i++) {
                sb.append(String.format(Locale.US, "%02x", dig[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Long.toHexString(System.currentTimeMillis());
        }
    }

    // =========================================================================
    // Minimal Safe HTTP Client (strips credentials on cross-origin redirect)
    // =========================================================================

    private static final class HttpReply {
        final int code;
        final byte[] body;

        HttpReply(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }

        boolean isOk() {
            return code >= 200 && code < 300;
        }
    }

    private static HttpReply httpRequest(
            String method,
            String urlStr,
            Map<String, String> headers,
            byte[] postBody,
            int connectTimeoutMs,
            int readTimeoutMs)
            throws IOException {
        String current = urlStr;
        String originalOrigin = originOf(urlStr);
        String currentMethod = method;
        byte[] currentBody = postBody;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(current);
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(connectTimeoutMs);
                conn.setReadTimeout(readTimeoutMs);
                conn.setRequestMethod(currentMethod);
                conn.setRequestProperty("User-Agent", SUBTITLE_UA);
                boolean keepCreds = originalOrigin.equalsIgnoreCase(originOf(current));
                if (headers != null) {
                    for (Map.Entry<String, String> e : headers.entrySet()) {
                        String k = e.getKey();
                        String v = e.getValue();
                        if (k == null || v == null) continue;
                        if (!keepCreds
                                && ("Authorization".equalsIgnoreCase(k)
                                        || "Api-Key".equalsIgnoreCase(k)
                                        || "X-API-Key".equalsIgnoreCase(k)
                                        || "Cookie".equalsIgnoreCase(k))) {
                            continue;
                        }
                        conn.setRequestProperty(k, v);
                    }
                }
                if ("POST".equals(currentMethod) && currentBody != null) {
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(currentBody.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(currentBody);
                        os.flush();
                    }
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        return new HttpReply(code, new byte[0]);
                    }
                    URL next = new URL(u, loc.trim());
                    String proto = next.getProtocol();
                    if (!"http".equalsIgnoreCase(proto) && !"https".equalsIgnoreCase(proto)) {
                        throw new IOException("不支持的重定向协议");
                    }
                    current = next.toString();
                    if (code == 303 || code == 301 || code == 302) {
                        currentMethod = "GET";
                        currentBody = null;
                    }
                    continue;
                }
                InputStream is =
                        code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
                byte[] bytes = is != null ? readBounded(is, MAX_SUBTITLE_BYTES) : new byte[0];
                return new HttpReply(code, bytes);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    private static byte[] readBounded(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("响应体积超过 6MB 上限");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String originOf(String urlStr) {
        try {
            URL u = new URL(urlStr);
            int port = u.getPort() > 0 ? u.getPort() : u.getDefaultPort();
            return u.getProtocol().toLowerCase(Locale.ROOT)
                    + "://"
                    + u.getHost().toLowerCase(Locale.ROOT)
                    + ":"
                    + port;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static boolean sameOrigin(String a, String b) {
        String oa = originOf(a);
        return !oa.isEmpty() && oa.equalsIgnoreCase(originOf(b));
    }

    private static String trimTrailingSlash(String s) {
        String out = s;
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
