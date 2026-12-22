package com.cloud.movie;

import android.net.Uri;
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
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Online subtitle search/download + AI bilingual subtitle synthesizer (Assrt & OpenSubtitles REST
 * v1) and multi-source Danmaku resolver (LogVar-compatible endpoints + DandanPlay v2 API + latency
 * speed test sorting). Zero built-in API keys or third-party pirate URLs.
 */
final class OnlineSubtitleDanmakuService {
    interface Callback<T> {
        void onResult(T value);
    }

    static final class SubtitleCandidate {
        final String provider; // "assrt" | "opensubtitles"
        final String id;
        final String title;
        final String language;
        final String format;

        SubtitleCandidate(
                String provider, String id, String title, String language, String format) {
            this.provider = provider;
            this.id = id;
            this.title = title;
            this.language = language;
            this.format = format;
        }
    }

    static final class DanmakuSource {
        String name;
        String baseUrl;
        boolean enabled = true;
        long latencyMs = -1;

        DanmakuSource(String name, String baseUrl, boolean enabled, long latencyMs) {
            this.name = name;
            this.baseUrl = baseUrl;
            this.enabled = enabled;
            this.latencyMs = latencyMs;
        }

        JSONObject toJson() throws Exception {
            return new JSONObject()
                    .put("name", name)
                    .put("url", baseUrl)
                    .put("enabled", enabled)
                    .put("latencyMs", latencyMs);
        }
    }

    private static final Pattern SRT_BLOCK =
            Pattern.compile(
                    "(?m)^(\\d+)\\s*\\n(\\d{2}:\\d{2}:\\d{2}[,.]\\d{3}\\s*-->\\s*\\d{2}:\\d{2}:\\d{2}[,.]\\d{3}[^\\n]*)\\n([\\s\\S]*?)(?=\\n\\n|\\z)");

    private OnlineSubtitleDanmakuService() {}

    static List<DanmakuSource> loadDanmakuSources(MainActivity a) {
        return DanmuSourceManager.loadUnifiedSources(a);
    }

    static void saveDanmakuSources(MainActivity a, List<DanmakuSource> list) {
        DanmuSourceManager.saveUnifiedSources(a, list);
    }

    /**
     * Pure-JVM testable protocol-aware benchmark: only counts sources passing real Dandanplay v2
     * JSON validation (rejecting HTTP 404/401/403 and business auth failures).
     */
    static List<DanmakuSource> benchmarkSourcesSync(
            List<DanmakuSource> sources, String sampleKeyword) {
        if (sources == null || sources.isEmpty()) return new ArrayList<>();
        String kw =
                sampleKeyword == null || sampleKeyword.trim().isEmpty()
                        ? "三体"
                        : sampleKeyword.trim();
        for (DanmakuSource src : sources) {
            if (src == null) continue;
            DanmuSourceManager.ProbeResult probe =
                    DanmuSourceManager.probeSingleOrigin(src.baseUrl, kw);
            src.latencyMs = probe.ok ? Math.max(1L, probe.latencyMs) : 9999L;
        }
        Collections.sort(
                sources,
                new Comparator<DanmakuSource>() {
                    @Override
                    public int compare(DanmakuSource a1, DanmakuSource b1) {
                        long la = a1.latencyMs < 0 ? 9998L : a1.latencyMs;
                        long lb = b1.latencyMs < 0 ? 9998L : b1.latencyMs;
                        return Long.compare(la, lb);
                    }
                });
        return sources;
    }

    /** Benchmarks all user-configured Danmaku sources and sorts fastest reachable endpoints first. */
    static void benchmarkDanmakuSourcesAsync(
            final MainActivity a, final Callback<List<DanmakuSource>> callback) {
        final List<DanmakuSource> sources = loadDanmakuSources(a);
        if (sources.isEmpty()) {
            if (callback != null) callback.onResult(sources);
            return;
        }
        a.worker.execute(
                () -> {
                    benchmarkSourcesSync(sources, "三体");
                    saveDanmakuSources(a, sources);
                    a.ui.post(
                            () -> {
                                if (!a.isFinishing() && callback != null)
                                    callback.onResult(sources);
                            });
                });
    }

    /** Resolves Danmaku JSON text from the unified configured Danmaku sources via DandanplayProvider. */
    static void searchAndLoadDanmakuAsync(
            final MainActivity a,
            final String videoTitle,
            final String episodeName,
            final Callback<String> onDanmakuBody) {
        if (a == null || videoTitle == null || onDanmakuBody == null) return;
        final SeasonParser.SeasonMeta sm = SeasonParser.parseSeasonMeta(videoTitle);
        final String cleanSeries = EpisodeNameCleaner.cleanSearchTitle(sm.baseTitle);
        final EpisodeNameCleaner.CleanedEpisode cleanEp =
                EpisodeNameCleaner.clean(episodeName, cleanSeries, 0);

        a.worker.execute(
                () -> {
                    try {
                        DanmuSettingsPanel.DanmuConfig cfg =
                                DanmuSettingsPanel.loadConfig(a, a.isTvDevice());
                        List<DanmakuSource> unified = loadDanmakuSources(a);
                        String origins = DanmuSourceManager.enabledOriginsMultiline(unified);
                        if (!origins.isEmpty()) {
                            String appId = cfg.appId;
                            String appSecret = cfg.appSecret;
                            if (appId.isEmpty()) {
                                appId =
                                        a.secretsPrefs()
                                                .getString(Prefs.SECRET_DANDAN_APP_ID, "")
                                                .trim();
                            }
                            if (appSecret.isEmpty()) {
                                appSecret =
                                        a.secretsPrefs()
                                                .getString(Prefs.SECRET_DANDAN_SECRET, "")
                                                .trim();
                            }
                            DandanplayProvider provider =
                                    new DandanplayProvider(origins, appId, appSecret);
                            DanmuProvider.MatchQuery query =
                                    new DanmuProvider.MatchQuery(
                                            cleanSeries,
                                            episodeName == null ? "" : episodeName,
                                            sm.seasonNumber,
                                            cleanEp.episodeNumber,
                                            0L);
                            DanmuProvider.CancellationToken token =
                                    new DanmuProvider.CancellationToken();
                            List<DanmuProvider.Candidate> candidates =
                                    provider.matchOrSearch(query, token);
                            if (candidates != null && !candidates.isEmpty()) {
                                DanmuProvider.EpisodeSession session =
                                        provider.openSession(
                                                candidates.get(0).boundEpisodeId, token);
                                List<DanmuProvider.DanmuItem> items = session.preloadComments;
                                if (items != null && !items.isEmpty()) {
                                    JSONArray commentsArr = new JSONArray();
                                    for (DanmuProvider.DanmuItem item : items) {
                                        String pField =
                                                String.format(
                                                        Locale.US,
                                                        "%.2f,%d,%d",
                                                        item.timeMs / 1000.0,
                                                        item.mode,
                                                        item.rgbColor & 0xFFFFFF);
                                        commentsArr.put(
                                                new JSONObject()
                                                        .put("cid", item.id)
                                                        .put("p", pField)
                                                        .put("m", item.text));
                                    }
                                    final String payload =
                                            new JSONObject()
                                                    .put("comments", commentsArr)
                                                    .toString();
                                    a.ui.post(() -> onDanmakuBody.onResult(payload));
                                    return;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    a.ui.post(() -> onDanmakuBody.onResult(null));
                });
    }

    private static String extractDandanComments(String base, String searchRaw) throws Exception {
        return extractDandanCommentsWithHeaders(base, searchRaw, Collections.emptyMap());
    }

    private static String extractDandanCommentsWithHeaders(
            String base, String searchRaw, Map<String, String> headers) throws Exception {
        if (searchRaw == null || !searchRaw.startsWith("{")) return null;
        JSONArray animes = new JSONObject(searchRaw).optJSONArray("animes");
        if (animes == null || animes.length() == 0) return null;
        JSONArray eps = animes.getJSONObject(0).optJSONArray("episodes");
        if (eps == null || eps.length() == 0) return null;
        long epId = eps.getJSONObject(0).optLong("episodeId", 0);
        if (epId <= 0) return null;
        return TmdbService.httpGet(
                base + "/api/v2/comment/" + epId + "?withRelated=true&chConvert=1", headers);
    }

    private static final Pattern EXTRA_SUBTITLE_MODIFIER_BRACKETS =
            Pattern.compile(
                    "(?i)\\s*[\\[【(（][^\\]】)）]*(?:4k|8k|2160p|1080p|720p|hdr|dv|杜比|臻彩|原盘|蓝光|高码|修复|未删减|加长|导剪|导演剪辑|国粤|双语|国语|粤语|中字|台配|日配|沪语|高清|超清|抢先|完整版|全集|合集|更新|完结|夸克|阿里|百度|迅雷|115|uc|web-?dl|remux|hevc|x265|x264)[^\\]】)）]*[\\]】)）]");
    private static final Pattern TRAILING_SUBTITLE_MODIFIERS =
            Pattern.compile(
                    "(?i)(?:[\\s·•\\-_/:：]+(?:未删减版?|加长版|导演剪辑版|导剪版|修复版|蓝光原盘|原盘|蓝光|杜比视界|臻彩|高码率?|国粤双语|双语版?|国语版?|粤语版?|台配版?|日配版?|沪语版?|完整版|抢先版|纯享版|高清版?|超清版?|全\\d+集|更新至\\d+集?|4k|8k|2160p|1080p|720p|hdr10?\\+?|dv|hd|bd|tc|ts))+\\s*$");

    /**
     * Computes a clean default show/movie title for pre-filling the online subtitle search box,
     * stripping common quality, edition, language, and promotional modifiers while keeping the
     * core title intact.
     */
    static String defaultOnlineSubtitleQuery(String rawTitle) {
        if (rawTitle == null) return "";
        String cleaned = EpisodeNameCleaner.cleanSearchTitle(rawTitle);
        String stripped = EXTRA_SUBTITLE_MODIFIER_BRACKETS.matcher(cleaned).replaceAll(" ");
        stripped = TRAILING_SUBTITLE_MODIFIERS.matcher(stripped).replaceAll("");
        stripped = stripped.replaceAll("\\s+", " ").trim();
        if (!stripped.isEmpty()) return stripped;
        return cleaned;
    }

    /**
     * Gently normalizes a manually edited online subtitle query without stripping intentional
     * user-typed tokens such as years, English names, or {@code S01E01} season/episode markers.
     */
    static String normalizeManualSubtitleQuery(String rawInput) {
        if (rawInput == null) return "";
        String norm = rawInput.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
        if (norm.length() > 120) {
            norm = norm.substring(0, 120).trim();
        }
        return norm;
    }

    static String resolveOnlineSubtitleQuery(String queryTitle, boolean manualQuery) {
        return manualQuery
                ? normalizeManualSubtitleQuery(queryTitle)
                : defaultOnlineSubtitleQuery(queryTitle);
    }

    /** Searches Assrt & OpenSubtitles REST APIs using user-supplied tokens. */
    static void searchOnlineSubtitlesAsync(
            final MainActivity a,
            final String queryTitle,
            final Callback<List<SubtitleCandidate>> callback) {
        searchOnlineSubtitlesAsync(a, queryTitle, false, callback);
    }

    /**
     * Searches Assrt & OpenSubtitles REST APIs using user-supplied tokens. When {@code manualQuery}
     * is {@code true}, preserves the user's edited show title verbatim after gentle whitespace
     * normalization.
     */
    static void searchOnlineSubtitlesAsync(
            final MainActivity a,
            final String queryTitle,
            final boolean manualQuery,
            final Callback<List<SubtitleCandidate>> callback) {
        if (a == null || callback == null) return;
        final String q = resolveOnlineSubtitleQuery(queryTitle, manualQuery);
        final String assrtToken = a.secretsPrefs().getString(Prefs.SECRET_ASSRT_TOKEN, "").trim();
        final String osApiKey =
                a.secretsPrefs().getString(Prefs.SECRET_OPENSUBTITLES_KEY, "").trim();

        a.worker.execute(
                () -> {
                    final List<SubtitleCandidate> list = new ArrayList<>();
                    if (!assrtToken.isEmpty() && !q.isEmpty()) {
                        try {
                            String url =
                                    "https://api.assrt.net/v1/sub/search?token="
                                            + URLEncoder.encode(assrtToken, "UTF-8")
                                            + "&q="
                                            + URLEncoder.encode(q, "UTF-8")
                                            + "&cnt=12&no_muxer=1";
                            String raw = TmdbService.httpGet(url, Collections.emptyMap());
                            JSONObject subObj =
                                    raw == null ? null : new JSONObject(raw).optJSONObject("sub");
                            JSONArray subs = subObj == null ? null : subObj.optJSONArray("subs");
                            if (subs != null) {
                                for (int i = 0; i < subs.length(); i++) {
                                    JSONObject item = subs.getJSONObject(i);
                                    String id = String.valueOf(item.optInt("id", 0));
                                    String name =
                                            item.optString(
                                                    "native_name", item.optString("videoname", q));
                                    String fmt = item.optString("subtype", "SRT");
                                    JSONObject langObj = item.optJSONObject("lang");
                                    String lang =
                                            langObj == null
                                                    ? "简繁双语"
                                                    : langObj.optString("desc", "中文");
                                    list.add(new SubtitleCandidate("assrt", id, name, lang, fmt));
                                }
                            }
                        } catch (Exception e) {
                            AppLog.w("OnlineSub", "Assrt search failed", e);
                        }
                    }

                    if (!osApiKey.isEmpty() && !q.isEmpty()) {
                        try {
                            Map<String, String> headers = new HashMap<>();
                            headers.put("Api-Key", osApiKey);
                            String url =
                                    "https://api.opensubtitles.com/api/v1/subtitles?query="
                                            + URLEncoder.encode(q, "UTF-8")
                                            + "&languages=zh-cn,zh-tw,en";
                            String raw = TmdbService.httpGet(url, headers);
                            JSONArray data =
                                    raw == null ? null : new JSONObject(raw).optJSONArray("data");
                            if (data != null) {
                                for (int i = 0; i < Math.min(12, data.length()); i++) {
                                    JSONObject attr =
                                            data.getJSONObject(i).optJSONObject("attributes");
                                    if (attr == null) continue;
                                    JSONArray files = attr.optJSONArray("files");
                                    if (files == null || files.length() == 0) continue;
                                    int fileId = files.getJSONObject(0).optInt("file_id", 0);
                                    if (fileId <= 0) continue;
                                    list.add(
                                            new SubtitleCandidate(
                                                    "opensubtitles",
                                                    String.valueOf(fileId),
                                                    attr.optString("release", q),
                                                    attr.optString("language", "zh"),
                                                    "SRT"));
                                }
                            }
                        } catch (Exception e) {
                            AppLog.w("OnlineSub", "OpenSubtitles search failed", e);
                        }
                    }

                    a.ui.post(
                            () -> {
                                if (!a.isFinishing()) callback.onResult(list);
                            });
                });
    }

    /** Immutable selection token captured synchronously the moment the user picks an online sub. */
    static final class SubtitleSelectionToken {
        final long sessionId;
        final int playbackGeneration;
        final String episodeIdentity;

        SubtitleSelectionToken(long sessionId, int playbackGeneration, String episodeIdentity) {
            this.sessionId = sessionId;
            this.playbackGeneration = playbackGeneration;
            this.episodeIdentity = episodeIdentity == null ? "" : episodeIdentity;
        }
    }

    /** API-23-safe live playback state reader for validating async online subtitle deliveries. */
    interface PlaybackStateProbe {
        boolean isExiting();

        int currentGeneration();

        String currentEpisodeIdentity();
    }

    /** Pure-JVM downloader + delivery callbacks for testing delayed online subtitle invalidation. */
    interface SubtitleDownloadExecutor {
        String downloadSrt() throws Exception;
    }

    interface SubtitleDeliverySink {
        void runAiTranslation(String srtText, SubtitleSelectionToken token) throws Exception;

        void mountPlainSubtitle(String srtText, SubtitleSelectionToken token) throws Exception;
    }

    static String captureEpisodeIdentity(MainActivity a) {
        if (a == null) return "";
        String siteKey =
                a.playbackControls != null && a.playbackControls.site != null
                        ? String.valueOf(a.playbackControls.site.key)
                        : "";
        String vidId =
                a.playbackControls != null && a.playbackControls.video != null
                        ? String.valueOf(a.playbackControls.video.id)
                        : "";
        String lineId = a.activeLine != null ? a.activeLine.lineId() : "";
        String epName =
                a.activeEpisode != null && a.activeEpisode.name != null ? a.activeEpisode.name : "";
        String epUrl =
                a.activeEpisode != null && a.activeEpisode.url != null ? a.activeEpisode.url : "";
        return siteKey + "|" + vidId + "|" + lineId + "|" + epName + "|" + epUrl;
    }

    static SubtitleSelectionToken beginSubtitleSelection(
            int playbackGeneration, String episodeIdentity) {
        return new SubtitleSelectionToken(
                AiSubtitleTranslator.beginActiveTranslationSession(),
                playbackGeneration,
                episodeIdentity);
    }

    static boolean isSelectionStillActive(SubtitleSelectionToken token, PlaybackStateProbe probe) {
        if (token == null || probe == null) return false;
        if (probe.isExiting()) return false;
        if (!AiSubtitleTranslator.isTranslationSessionActive(token.sessionId)) return false;
        if (probe.currentGeneration() != token.playbackGeneration) return false;
        String curEp = probe.currentEpisodeIdentity();
        return token.episodeIdentity.equals(curEp == null ? "" : curEp);
    }

    /**
     * Pure-JVM delayed download coordinator: binds {@code token} BEFORE downloading and re-checks
     * it before/after network fetch so turning off subtitles, switching tracks, switching episodes,
     * or exiting playback while downloading produces 0 model calls, 0 overlay writes, and 0 mounts.
     */
    static boolean completeSubtitleSelectionAfterDownload(
            SubtitleSelectionToken token,
            PlaybackStateProbe probe,
            boolean bilingualAiTranslate,
            SubtitleDownloadExecutor downloader,
            SubtitleDeliverySink sink)
            throws Exception {
        if (!isSelectionStillActive(token, probe) || downloader == null || sink == null) {
            return false;
        }
        String srt = downloader.downloadSrt();
        if (!isSelectionStillActive(token, probe)) {
            return false;
        }
        if (bilingualAiTranslate) {
            sink.runAiTranslation(srt, token);
        } else {
            sink.mountPlainSubtitle(srt, token);
        }
        return true;
    }

    static final String ORIGINAL_SUBTITLE_CACHE_DIR = "online_subs_v1";
    static final String AI_DERIVED_SUBTITLE_CACHE_DIR = "online_subs_ai_v1";

    /** Linux ext4 / f2fs single path component ceiling (NAME_MAX = 255 UTF-8 bytes). */
    static final int MAX_SUBTITLE_FILENAME_UTF8_BYTES = 255;

    private static final String AI_SUFFIX_BI = "__marco_ai_bi";
    private static final String AI_SUFFIX_ZH = "__marco_ai_zh";
    private static final int RESERVED_AI_SUFFIX_BYTES =
            Math.max(AI_SUFFIX_BI.length(), AI_SUFFIX_ZH.length());

    static String sanitizeSubtitleCacheName(String fileName) {
        String base =
                fileName == null || fileName.trim().isEmpty() ? "subtitle.srt" : fileName.trim();
        String safe = base.replaceAll("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]", "_");
        return safe.isEmpty() ? "subtitle.srt" : safe;
    }

    private static int utf8ByteLength(String text) {
        return text == null ? 0 : text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    /** Truncates {@code text} cleanly on a Unicode codepoint boundary to at most {@code maxBytes} UTF-8 bytes. */
    private static String truncateUtf8Bytes(String text, int maxBytes) {
        if (text == null || text.isEmpty() || maxBytes <= 0) return "";
        if (utf8ByteLength(text) <= maxBytes) return text;
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            int charCount = Character.charCount(cp);
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (used + cpBytes > maxBytes) break;
            sb.append(text, i, i + charCount);
            used += cpBytes;
            i += charCount;
        }
        return sb.toString();
    }

    /**
     * Bounds a cache filename's stem so {@code prefix + boundedStem + reservedSuffix + ext} NEVER
     * exceeds {@link #MAX_SUBTITLE_FILENAME_UTF8_BYTES} (255 UTF-8 bytes) on Android ext4/f2fs,
     * while preserving candidate prefix, extension, UTF-8 validity, and collision resistance via an
     * 8-hex hash tail whenever truncation occurs.
     */
    private static String buildBoundedCacheFileName(
            String prefixWithSep, String safeBaseName, String suffix, int extraReservedBytes) {
        String prefix = prefixWithSep == null ? "" : prefixWithSep;
        String safe = sanitizeSubtitleCacheName(safeBaseName);
        String stem = safe;
        String ext = ".srt";
        int dot = safe.lastIndexOf('.');
        if (dot > 0 && dot < safe.length() - 1) {
            String candExt = safe.substring(dot);
            if (utf8ByteLength(candExt) <= 16) {
                stem = safe.substring(0, dot);
                ext = candExt;
            }
        }
        String effSuffix = suffix == null ? "" : suffix;
        int fixedBytes =
                utf8ByteLength(prefix)
                        + utf8ByteLength(effSuffix)
                        + Math.max(0, extraReservedBytes)
                        + utf8ByteLength(ext);
        int maxStemBytes = Math.max(12, MAX_SUBTITLE_FILENAME_UTF8_BYTES - fixedBytes);
        String boundedStem = stem;
        if (utf8ByteLength(stem) > maxStemBytes) {
            String disambig = "_" + AiAssistantService.sha256(safe).substring(0, 8);
            int headBudget = Math.max(1, maxStemBytes - disambig.length());
            boundedStem = truncateUtf8Bytes(stem, headBudget) + disambig;
        }
        return prefix + boundedStem + effSuffix + ext;
    }

    /**
     * Computes a stable per-candidate cache namespace prefix from {@code (provider, id)} (or
     * fallback download URL) so two distinct online subtitle candidates sharing the same remote
     * filename (e.g. {@code movie.srt}) NEVER overwrite each other's cached original or AI files.
     */
    static String buildCandidateCachePrefix(SubtitleCandidate cand, String fallbackIdentity) {
        String provider =
                cand != null && cand.provider != null
                        ? cand.provider.trim().toLowerCase(Locale.ROOT)
                        : "";
        String id = cand != null && cand.id != null ? cand.id.trim() : "";
        String rawKey;
        if (!provider.isEmpty() || !id.isEmpty()) {
            rawKey = provider + "|" + id;
        } else if (fallbackIdentity != null && !fallbackIdentity.trim().isEmpty()) {
            rawKey = "file|" + fallbackIdentity.trim();
        } else {
            rawKey = "anon";
        }
        String cleanProvider = provider.replaceAll("[^a-z0-9]", "");
        if (cleanProvider.isEmpty()) cleanProvider = "sub";
        if (cleanProvider.length() > 16) cleanProvider = cleanProvider.substring(0, 16);
        return cleanProvider + "_" + AiAssistantService.sha256(rawKey).substring(0, 12);
    }

    /**
     * Resolves the cache file for a downloaded plain/original online subtitle. Original subtitle
     * files live under {@code online_subs_v1/} keyed by candidate identity + filename, strictly
     * bounded so both the original file and any sibling AI-derived file fit within the 255-byte
     * UTF-8 Android filesystem filename limit.
     */
    static File resolveOriginalSubtitleCacheFile(File cacheDir, String fileName) {
        return resolveOriginalSubtitleCacheFile(cacheDir, null, fileName);
    }

    static File resolveOriginalSubtitleCacheFile(
            File cacheDir, SubtitleCandidate cand, String fileName) {
        File subDir = new File(cacheDir, ORIGINAL_SUBTITLE_CACHE_DIR);
        if (!subDir.exists()) subDir.mkdirs();
        String safeName = sanitizeSubtitleCacheName(fileName);
        String prefixWithSep =
                cand == null ? "" : (buildCandidateCachePrefix(cand, safeName) + "__");
        // Reserve RESERVED_AI_SUFFIX_BYTES so AiSubtitleTranslator.resolveSafeDerivedTargetFile
        // appending __marco_ai_bi / __marco_ai_zh always produces the exact same <=255-byte name.
        String bounded =
                buildBoundedCacheFileName(prefixWithSep, safeName, "", RESERVED_AI_SUFFIX_BYTES);
        return new File(subDir, bounded);
    }

    /**
     * Resolves a dedicated cache file for an AI-translated derived subtitle under {@code
     * online_subs_ai_v1/}, strictly separate from {@link #resolveOriginalSubtitleCacheFile}, scoped
     * to candidate identity, and bounded to at most 255 UTF-8 bytes.
     */
    static File resolveAiDerivedSubtitleCacheFile(
            File cacheDir, String fileName, boolean bilingual) {
        return resolveAiDerivedSubtitleCacheFile(cacheDir, null, fileName, bilingual);
    }

    static File resolveAiDerivedSubtitleCacheFile(
            File cacheDir, SubtitleCandidate cand, String fileName, boolean bilingual) {
        File aiDir = new File(cacheDir, AI_DERIVED_SUBTITLE_CACHE_DIR);
        if (!aiDir.exists()) aiDir.mkdirs();
        String safeName = sanitizeSubtitleCacheName(fileName);
        String prefixWithSep =
                cand == null ? "" : (buildCandidateCachePrefix(cand, safeName) + "__");
        String suffix = bilingual ? AI_SUFFIX_BI : AI_SUFFIX_ZH;
        String bounded = buildBoundedCacheFileName(prefixWithSep, safeName, suffix, 0);
        return new File(aiDir, bounded);
    }

    static File buildDerivedAiFileFromSafeName(File aiDir, String safeBaseName, boolean bilingual) {
        if (!aiDir.exists()) aiDir.mkdirs();
        String suffix = bilingual ? AI_SUFFIX_BI : AI_SUFFIX_ZH;
        String bounded = buildBoundedCacheFileName("", safeBaseName, suffix, 0);
        return new File(aiDir, bounded);
    }

    /** Downloads a selected online subtitle candidate, optionally AI-translates it, and attaches. */
    static void downloadAndAttachSubtitleAsync(
            final MainActivity a,
            final SubtitleCandidate cand,
            final boolean bilingualAiTranslate) {
        if (a == null || cand == null) return;
        // Bind selection session, playback generation, and episode identity SYNCHRONOUSLY at tap
        // time BEFORE submitting background work so subtitle-off / track-switch / episode-switch /
        // exit during slow download strictly invalidates this request.
        final SubtitleSelectionToken selection =
                beginSubtitleSelection(a.generation, captureEpisodeIdentity(a));
        final PlaybackStateProbe stateProbe =
                new PlaybackStateProbe() {
                    @Override
                    public boolean isExiting() {
                        return a.isFinishing() || a.player == null || a.playbackControls == null;
                    }

                    @Override
                    public int currentGeneration() {
                        return a.generation;
                    }

                    @Override
                    public String currentEpisodeIdentity() {
                        return captureEpisodeIdentity(a);
                    }
                };
        a.toast("正在下载字幕：" + cand.title);
        a.worker.execute(
                () -> {
                    try {
                        if (!isSelectionStillActive(selection, stateProbe)) return;
                        String downloadUrl = "";
                        String fileName = "subtitle_" + cand.id + ".srt";
                        if ("assrt".equals(cand.provider)) {
                            String token =
                                    a.secretsPrefs().getString(Prefs.SECRET_ASSRT_TOKEN, "").trim();
                            String detailRaw =
                                    TmdbService.httpGet(
                                            "https://api.assrt.net/v1/sub/detail?token="
                                                    + URLEncoder.encode(token, "UTF-8")
                                                    + "&id="
                                                    + URLEncoder.encode(cand.id, "UTF-8"),
                                            Collections.emptyMap());
                            JSONArray subs =
                                    new JSONObject(detailRaw)
                                            .getJSONObject("sub")
                                            .getJSONArray("subs");
                            if (subs.length() > 0) {
                                JSONObject first = subs.getJSONObject(0);
                                JSONArray fileList = first.optJSONArray("filelist");
                                if (fileList != null && fileList.length() > 0) {
                                    for (int i = 0; i < fileList.length(); i++) {
                                        JSONObject f = fileList.getJSONObject(i);
                                        String fn = f.optString("f", "");
                                        String fnLower = fn.toLowerCase(Locale.ROOT);
                                        if (fnLower.endsWith(".srt")
                                                || fnLower.endsWith(".ass")
                                                || fnLower.endsWith(".ssa")
                                                || fnLower.endsWith(".vtt")) {
                                            downloadUrl = f.optString("url", "");
                                            fileName = fn;
                                            break;
                                        }
                                    }
                                }
                                if (downloadUrl.isEmpty()) {
                                    downloadUrl = first.optString("url", "");
                                }
                            }
                        } else if ("opensubtitles".equals(cand.provider)) {
                            String osKey =
                                    a.secretsPrefs()
                                            .getString(Prefs.SECRET_OPENSUBTITLES_KEY, "")
                                            .trim();
                            HttpURLConnection conn =
                                    (HttpURLConnection)
                                            new URL("https://api.opensubtitles.com/api/v1/download")
                                                    .openConnection();
                            try {
                                conn.setConnectTimeout(12000);
                                conn.setReadTimeout(20000);
                                conn.setRequestMethod("POST");
                                conn.setDoOutput(true);
                                conn.setRequestProperty("Api-Key", osKey);
                                conn.setRequestProperty("Content-Type", "application/json");
                                conn.setRequestProperty("Accept", "application/json");
                                conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                                byte[] req =
                                        new JSONObject()
                                                .put("file_id", Integer.parseInt(cand.id))
                                                .toString()
                                                .getBytes("UTF-8");
                                try (OutputStream out = conn.getOutputStream()) {
                                    out.write(req);
                                }
                                try (InputStream in = conn.getInputStream()) {
                                    JSONObject resp = new JSONObject(Cms.read(in, 65536));
                                    downloadUrl = resp.optString("link", "");
                                    String fn = resp.optString("file_name", "");
                                    if (!fn.isEmpty()) fileName = fn;
                                }
                            } finally {
                                conn.disconnect();
                            }
                        }

                        if (!isSelectionStillActive(selection, stateProbe)) return;
                        if (downloadUrl.isEmpty()) throw new java.io.IOException("未获取到直链字幕文件");

                        HttpURLConnection dl =
                                (HttpURLConnection) new URL(downloadUrl).openConnection();
                        dl.setConnectTimeout(12000);
                        dl.setReadTimeout(20000);
                        dl.setRequestProperty("User-Agent", Cms.USER_AGENT);
                        byte[] bytes;
                        try (InputStream in = dl.getInputStream();
                                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) != -1) {
                                if (!isSelectionStillActive(selection, stateProbe)) return;
                                if (bos.size() + n > MAX_LOCAL_SUBTITLE_BYTES) {
                                    throw new java.io.IOException("字幕文件超过 6MB 上限，无法在线加载");
                                }
                                bos.write(buf, 0, n);
                            }
                            bytes = bos.toByteArray();
                        } finally {
                            dl.disconnect();
                        }

                        if (!isSelectionStillActive(selection, stateProbe)) return;

                        final StagedLocalSubtitle staged =
                                stageOnlineSubtitleBytes(
                                        a.getCacheDir(), bytes, fileName, cand.title);
                        final File outFile = staged.file;

                        if (!isSelectionStillActive(selection, stateProbe)) return;

                        final boolean runAiBilingual =
                                bilingualAiTranslate
                                        && AiBetaGate.isUnlocked(a)
                                        && AiAssistantService.isConfigured(a)
                                        && "srt".equalsIgnoreCase(staged.formatExt);
                        if (runAiBilingual) {
                            String utf8SubtitleText = readUtf8FileText(outFile);
                            if (!AiSubtitleTranslator.parseSrt(utf8SubtitleText).isEmpty()) {
                                String showTitle =
                                        a.playbackControls != null
                                                        && a.playbackControls.video != null
                                                        && a.playbackControls.video.title != null
                                                ? a.playbackControls.video.title
                                                : cand.title;
                                long posMs =
                                        a.player != null && a.prepared
                                                ? Math.max(0L, a.player.getCurrentPosition())
                                                : 0L;
                                boolean bilingualPref =
                                        a.mobilePrefs().getBoolean(Prefs.SUBTITLE_BILINGUAL, true);
                                String aiSourceName = ensureSrtExtension(fileName);
                                final File aiDerivedFile =
                                        resolveAiDerivedSubtitleCacheFile(
                                                a.getCacheDir(), cand, aiSourceName, bilingualPref);
                                AiSubtitleTranslator.translateAndMountFullEpisodeAsync(
                                        a,
                                        showTitle,
                                        utf8SubtitleText,
                                        aiDerivedFile,
                                        posMs,
                                        null,
                                        selection.sessionId,
                                        selection.playbackGeneration,
                                        selection.episodeIdentity);
                                a.ui.post(
                                        () -> {
                                            if (isSelectionStillActive(selection, stateProbe)) {
                                                a.toast("正在后台生成全片 AI 双语字幕，首段就绪后自动无打断呈现…");
                                            }
                                        });
                                return;
                            }
                        }

                        final String display = staged.displayName;
                        final String stagedMime = staged.mimeType;
                        a.ui.post(
                                () -> {
                                    if (!isSelectionStillActive(selection, stateProbe)) return;
                                    if (a.player instanceof SystemPlayer
                                            && !"application/x-subrip".equals(stagedMime)) {
                                        a.notice("系统播放器仅支持外挂 SRT 字幕；请切换 Media3 或 MPV 播放 ASS/VTT 字幕。");
                                        return;
                                    }
                                    if (a.playbackControls != null) {
                                        a.playbackControls.onBeforeExternalSubtitleImport(
                                                outFile, display);
                                    }
                                    if (a.player != null && a.prepared) {
                                        try {
                                            final Uri stagedUri = Uri.fromFile(outFile);
                                            final boolean isSystem =
                                                    a.player instanceof SystemPlayer;
                                            final MoviePlayer targetPlayer = a.player;
                                            Runnable onMounted =
                                                    isSystem
                                                            ? () -> {
                                                                if (isSelectionStillActive(
                                                                                selection,
                                                                                stateProbe)
                                                                        && a.player
                                                                                == targetPlayer) {
                                                                    SourceController
                                                                            .persistExternalSubtitleToActiveEpisode(
                                                                                    a,
                                                                                    stagedUri
                                                                                            .toString(),
                                                                                    display,
                                                                                    stagedMime);
                                                                    a.toast("已挂载在线字幕：" + display);
                                                                }
                                                            }
                                                            : null;
                                            targetPlayer.upsertExternalSubtitle(
                                                    stagedUri,
                                                    display,
                                                    stagedMime,
                                                    true,
                                                    onMounted);
                                            if (!isSystem) {
                                                SourceController
                                                        .persistExternalSubtitleToActiveEpisode(
                                                                a,
                                                                stagedUri.toString(),
                                                                display,
                                                                stagedMime);
                                                a.toast("已挂载在线字幕：" + display);
                                            }
                                        } catch (Exception ex) {
                                            a.toast("字幕挂载失败：" + a.message(ex));
                                        }
                                    } else {
                                        a.toast("字幕已缓存：" + outFile.getName());
                                    }
                                });
                    } catch (Exception e) {
                        if (isSelectionStillActive(selection, stateProbe)) {
                            a.ui.post(
                                    () -> {
                                        if (isSelectionStillActive(selection, stateProbe)) {
                                            a.toast("在线字幕下载失败：" + a.message(e));
                                        }
                                    });
                        }
                    }
                });
    }

    static final int MAX_LOCAL_SUBTITLE_BYTES = 6 * 1024 * 1024;
    private static final int MAX_ZIP_ENTRIES_SCANNED = 512;
    private static final int MAX_ZIP_CANDIDATES_TRIED = 6;

    private static final Pattern SRT_CUE_ARROW_PATTERN =
            Pattern.compile(
                    "(?m)^([ \\t]*)(\\d{1,2}:\\d{2}:\\d{2})([,.])(\\d{1,3})([ \\t]*-->[ \\t]*)(\\d{1,2}:\\d{2}:\\d{2})([,.])(\\d{1,3})");
    private static final Pattern VTT_SHORT_CUE_ARROW_PATTERN =
            Pattern.compile(
                    "(?m)^([ \\t]*)(\\d{2}:\\d{2})([,.])(\\d{1,3})([ \\t]*-->[ \\t]*)(\\d{2}:\\d{2})([,.])(\\d{1,3})");
    private static final Pattern ASS_DIALOGUE_PATTERN =
            Pattern.compile("(?im)^\\s*(?:Dialogue|Format)\\s*:");
    private static final Pattern TTML_ROOT_PATTERN =
            Pattern.compile("(?is)^\\s*(?:<\\?xml[^>]*>\\s*)?(?:<!--.*?-->\\s*)*<tt(?:\\s|>|:)");

    static final class StagedLocalSubtitle {
        final File file;
        final String displayName;
        final String mimeType;
        final String formatExt;

        StagedLocalSubtitle(File file, String displayName, String mimeType, String formatExt) {
            this.file = file;
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.formatExt = formatExt;
        }
    }

    private static final class ZipSubtitleCandidate {
        final ZipEntry entry;
        final String baseName;
        final int score;

        ZipSubtitleCandidate(ZipEntry entry, String baseName, int score) {
            this.entry = entry;
            this.baseName = baseName;
            this.score = score;
        }
    }

    /**
     * Stages downloaded online subtitle bytes through {@link #stageLocalSubtitleBytes} so online
     * subtitles receive identical GBK/Big5/UTF-16 -&gt; UTF-8 transcoding, format sniffing, ZIP
     * extraction, and SRT/VTT timestamp normalization before mounting onto Media3/MPV.
     */
    static StagedLocalSubtitle stageOnlineSubtitleBytes(
            File cacheDir, byte[] rawBytes, String fileName, String candidateTitle)
            throws IOException {
        String hintName =
                (fileName != null && !fileName.trim().isEmpty())
                        ? fileName.trim()
                        : (candidateTitle == null ? "" : candidateTitle.trim());
        StagedLocalSubtitle staged = stageLocalSubtitleBytes(cacheDir, rawBytes, hintName);
        String cleanTitle = candidateTitle == null ? "" : candidateTitle.trim();
        if (cleanTitle.isEmpty()) return staged;
        return new StagedLocalSubtitle(staged.file, cleanTitle, staged.mimeType, staged.formatExt);
    }

    private static String readUtf8FileText(File file) throws IOException {
        try (java.io.FileInputStream fis = new java.io.FileInputStream(file);
                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Pure-JVM local subtitle staging pipeline: inspects ZIP archives via central directory
     * ({@link ZipFile}) with zero zip-bomb inflation, rejects non-subtitle binaries, transcodes
     * UTF-16 / GB18030 / Big5 / Windows-1252 to clean UTF-8, sniffs actual format from content +
     * extension, normalizes cue timestamps for Media3/MPV/SystemPlayer compatibility, and writes
     * atomically into an ASCII-path file under {@code cacheDir/local_subtitles/}.
     */
    static StagedLocalSubtitle stageLocalSubtitleBytes(
            File cacheDir, byte[] rawBytes, String rawDisplayName) throws IOException {
        if (cacheDir == null) {
            throw new IOException("字幕缓存目录不可用");
        }
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IOException("字幕文件为空，请重新选择。");
        }
        if (rawBytes.length > MAX_LOCAL_SUBTITLE_BYTES) {
            throw new IOException("字幕文件超过 6MB 上限，请选择更小的字幕文件。");
        }
        String effectiveName = sanitizeDisplayFileName(rawDisplayName);
        if (isZipArchive(rawBytes, effectiveName)) {
            return stageBestSubtitleFromZip(cacheDir, rawBytes);
        }
        if (isUnsupportedArchiveMagic(rawBytes, effectiveName)) {
            throw new IOException("暂不支持 RAR / 7Z / GZ 压缩包，请解压后选择 SRT、ASS、VTT 或 ZIP 字幕文件。");
        }
        return stageSingleSubtitleBytes(cacheDir, rawBytes, effectiveName);
    }

    private static StagedLocalSubtitle stageSingleSubtitleBytes(
            File cacheDir, byte[] effectiveBytes, String effectiveName) throws IOException {
        if (effectiveBytes == null || effectiveBytes.length == 0) {
            throw new IOException("字幕文件为空，请重新选择。");
        }
        if (effectiveBytes.length > MAX_LOCAL_SUBTITLE_BYTES) {
            throw new IOException("字幕文件超过 6MB 上限，请选择更小的字幕文件。");
        }
        if (isObviousNonSubtitleBinary(effectiveBytes)) {
            throw new IOException("所选文件不是有效字幕格式，请选择 SRT、ASS、SSA、VTT 或包含字幕的 ZIP 文件。");
        }

        String decoded = decodeSubtitleText(effectiveBytes, effectiveName);
        if (decoded.trim().isEmpty() || containsExcessiveBinaryControlChars(decoded)) {
            throw new IOException("所选文件不是有效字幕格式，请选择 SRT、ASS、SSA、VTT 或包含字幕的 ZIP 文件。");
        }

        String[] format = detectSubtitleFormat(effectiveName, decoded);
        if (format == null) {
            throw new IOException("所选文件不是有效字幕格式，请选择 SRT、ASS、SSA、VTT 或包含字幕的 ZIP 文件。");
        }
        String ext = format[0];
        String mime = format[1];
        String normalizedText = normalizeSubtitleTextForFormat(decoded, ext);
        byte[] utf8Out = normalizedText.getBytes(StandardCharsets.UTF_8);

        File subDir = new File(cacheDir, "local_subtitles");
        if (!subDir.isDirectory() && !subDir.mkdirs() && !subDir.isDirectory()) {
            throw new IOException("无法创建本地字幕缓存目录");
        }
        String hash = shortSha256Hex(utf8Out);
        File stagedFile = new File(subDir, "sub_" + hash + "." + ext);
        if (stagedFile.isFile() && stagedFile.length() == utf8Out.length) {
            // Reuse identical staged file without truncating a path held open by Media3/MPV.
            // noinspection ResultOfMethodCallIgnored
            stagedFile.setLastModified(System.currentTimeMillis());
        } else {
            File tmp = File.createTempFile("sub_stage_", "." + ext, subDir);
            boolean moved = false;
            try {
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(utf8Out);
                }
                if (tmp.renameTo(stagedFile)) {
                    moved = true;
                } else {
                    // Fallback when target already appeared concurrently on Windows/FAT.
                    if (stagedFile.isFile() && stagedFile.length() == utf8Out.length) {
                        // noinspection ResultOfMethodCallIgnored
                        stagedFile.setLastModified(System.currentTimeMillis());
                    } else {
                        try (FileOutputStream fos = new FileOutputStream(stagedFile)) {
                            fos.write(utf8Out);
                        }
                    }
                }
            } finally {
                if (!moved && tmp.exists()) {
                    // noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
        }
        pruneLocalSubtitleCache(subDir, stagedFile);

        String display = effectiveName.isEmpty() ? ("外挂字幕." + ext) : effectiveName;
        return new StagedLocalSubtitle(stagedFile, display, mime, ext);
    }

    static String ensureSrtExtension(String fileName) {
        String clean = fileName == null ? "" : fileName.trim();
        if (clean.isEmpty()) return "subtitle.srt";
        if (clean.toLowerCase(Locale.ROOT).endsWith(".srt")) return clean;
        int dot = clean.lastIndexOf('.');
        String stem = dot > 0 ? clean.substring(0, dot) : clean;
        return stem + ".srt";
    }

    private static String padSrtTime(String hms, String ms) {
        String paddedHms = hms;
        int firstColon = hms.indexOf(':');
        if (firstColon == 1) {
            paddedHms = "0" + hms;
        }
        String paddedMs = ms;
        if (paddedMs.length() == 1) paddedMs = paddedMs + "00";
        else if (paddedMs.length() == 2) paddedMs = paddedMs + "0";
        return paddedHms + "," + paddedMs;
    }

    private static String normalizeSubtitleTextForFormat(String text, String ext) {
        String out = text;
        if ("srt".equals(ext)) {
            java.util.regex.Matcher m = SRT_CUE_ARROW_PATTERN.matcher(out);
            StringBuffer sb = new StringBuffer(out.length() + 32);
            while (m.find()) {
                String repl =
                        m.group(1)
                                + padSrtTime(m.group(2), m.group(4))
                                + m.group(5)
                                + padSrtTime(m.group(6), m.group(8));
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(repl));
            }
            m.appendTail(sb);
            out = sb.toString();
        } else if ("vtt".equals(ext)) {
            out = SRT_CUE_ARROW_PATTERN.matcher(out).replaceAll("$1$2.$4$5$6.$8");
            out = VTT_SHORT_CUE_ARROW_PATTERN.matcher(out).replaceAll("$1$2.$4$5$6.$8");
            if (!startsWithWebVttHeader(out)) {
                out = "WEBVTT\n\n" + out;
            }
        }
        if (!out.endsWith("\n")) {
            out = out + "\n";
        }
        return out;
    }

    private static String sanitizeDisplayFileName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < s.length()) {
            s = s.substring(slash + 1);
        }
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < s.length() && s.indexOf('.') < colon) {
            String tail = s.substring(colon + 1).trim();
            if (!tail.isEmpty()) s = tail;
        }
        return s.replaceAll("[\\r\\n\\t]+", " ").trim();
    }

    private static boolean isZipArchive(byte[] bytes, String name) {
        if (bytes.length >= 4
                && bytes[0] == 0x50
                && bytes[1] == 0x4B
                && ((bytes[2] == 0x03 && bytes[3] == 0x04)
                        || (bytes[2] == 0x05 && bytes[3] == 0x06))) {
            return true;
        }
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    private static boolean isUnsupportedArchiveMagic(byte[] bytes, String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".rar") || lower.endsWith(".7z") || lower.endsWith(".gz")) {
            return true;
        }
        if (bytes.length >= 4
                && bytes[0] == 0x52
                && bytes[1] == 0x61
                && bytes[2] == 0x72
                && bytes[3] == 0x21) {
            return true;
        }
        if (bytes.length >= 6
                && bytes[0] == 0x37
                && bytes[1] == 0x7A
                && (bytes[2] & 0xFF) == 0xBC
                && (bytes[3] & 0xFF) == 0xAF) {
            return true;
        }
        return bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B;
    }

    private static boolean isObviousNonSubtitleBinary(byte[] b) {
        if (b.length >= 4) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            int b2 = b[2] & 0xFF;
            int b3 = b[3] & 0xFF;
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true;
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true;
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return true;
            if (b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46) return true;
            if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return true;
            if (b0 == 0x7F && b1 == 0x45 && b2 == 0x4C && b3 == 0x46) return true;
        }
        if (b.length >= 8 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            return true;
        }
        return false;
    }

    private static StagedLocalSubtitle stageBestSubtitleFromZip(File cacheDir, byte[] zipBytes)
            throws IOException {
        if (!cacheDir.isDirectory() && !cacheDir.mkdirs() && !cacheDir.isDirectory()) {
            throw new IOException("字幕缓存目录不可用");
        }
        File tmpZip = File.createTempFile("sub_zip_", ".zip", cacheDir);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmpZip)) {
                fos.write(zipBytes);
            }
            try {
                // On Android API 24-35 (libcore/ojluni ZipFile), CEN entry names are decoded
                // lazily inside entries.nextElement() rather than in new ZipFile(), so wrap BOTH
                // construction and enumeration inside the charset-fallback retry boundary.
                return stageFromZipFile(cacheDir, tmpZip, null);
            } catch (IllegalArgumentException | java.util.zip.ZipException utf8Failed) {
                try {
                    return stageFromZipFile(cacheDir, tmpZip, Charset.forName("GB18030"));
                } catch (IOException ioe) {
                    throw ioe;
                } catch (Throwable fallbackErr) {
                    if (utf8Failed instanceof IOException) throw (IOException) utf8Failed;
                    throw new IOException("压缩包无法读取或文件名编码异常，请先解压后选择字幕文件。");
                }
            }
        } finally {
            if (tmpZip.exists()) {
                // noinspection ResultOfMethodCallIgnored
                tmpZip.delete();
            }
        }
    }

    private static StagedLocalSubtitle stageFromZipFile(
            File cacheDir, File tmpZip, Charset entryCharset) throws IOException {
        ZipFile zf = openZipFile(tmpZip, entryCharset);
        try {
            List<ZipSubtitleCandidate> candidates = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = zf.entries();
            int scanned = 0;
            while (entries.hasMoreElements() && scanned < MAX_ZIP_ENTRIES_SCANNED) {
                ZipEntry entry = entries.nextElement();
                scanned++;
                if (entry == null || entry.isDirectory()) continue;
                String rawEntryName = entry.getName();
                if (rawEntryName == null || rawEntryName.trim().isEmpty()) continue;
                String normalizedPath = rawEntryName.replace('\\', '/');
                if (normalizedPath.startsWith("__MACOSX/")
                        || normalizedPath.contains("/__MACOSX/")
                        || hasZipTraversalSegment(normalizedPath)) {
                    continue;
                }
                long declaredSize = entry.getSize();
                if (declaredSize > MAX_LOCAL_SUBTITLE_BYTES) continue;
                String base = sanitizeDisplayFileName(normalizedPath);
                if (base.isEmpty() || base.startsWith("._")) continue;
                int score = scoreSubtitleArchiveEntryName(base);
                if (score <= 0) continue;
                candidates.add(new ZipSubtitleCandidate(entry, base, score));
            }
            if (candidates.isEmpty()) {
                throw new IOException("压缩包内未找到 SRT、ASS、SSA、VTT 或 TTML 字幕文件。");
            }
            Collections.sort(
                    candidates,
                    new Comparator<ZipSubtitleCandidate>() {
                        @Override
                        public int compare(ZipSubtitleCandidate a, ZipSubtitleCandidate b) {
                            return Integer.compare(b.score, a.score);
                        }
                    });
            int limit = Math.min(candidates.size(), MAX_ZIP_CANDIDATES_TRIED);
            for (int i = 0; i < limit; i++) {
                ZipSubtitleCandidate cand = candidates.get(i);
                byte[] entryBytes = readZipEntryBounded(zf, cand.entry);
                if (entryBytes == null || entryBytes.length == 0) continue;
                try {
                    return stageSingleSubtitleBytes(cacheDir, entryBytes, cand.baseName);
                } catch (IOException ignored) {
                    // Try next highest-scored candidate if top entry is malformed.
                }
            }
            throw new IOException("压缩包内未找到有效的 SRT、ASS、SSA、VTT 或 TTML 字幕文件。");
        } finally {
            try {
                zf.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static ZipFile openZipFile(File zipFile, Charset charset) throws IOException {
        if (charset == null) {
            return new ZipFile(zipFile);
        }
        try {
            return ZipFile.class
                    .getConstructor(File.class, Charset.class)
                    .newInstance(zipFile, charset);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IOException("压缩包无法读取或文件名编码异常，请先解压后选择字幕文件。");
        } catch (Throwable err) {
            throw new IOException("压缩包无法读取或文件名编码异常，请先解压后选择字幕文件。");
        }
    }

    private static byte[] readZipEntryBounded(ZipFile zf, ZipEntry entry) throws IOException {
        try (InputStream in = zf.getInputStream(entry)) {
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) continue;
                if (bos.size() + n > MAX_LOCAL_SUBTITLE_BYTES) {
                    return null;
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static boolean hasZipTraversalSegment(String normalizedPath) {
        if (normalizedPath.startsWith("/")) return true;
        for (String seg : normalizedPath.split("/")) {
            if ("..".equals(seg)) return true;
        }
        return false;
    }

    private static int scoreSubtitleArchiveEntryName(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        int base;
        if (lower.endsWith(".ass") || lower.endsWith(".ssa")) {
            base = 40;
        } else if (lower.endsWith(".srt")) {
            base = 35;
        } else if (lower.endsWith(".vtt")) {
            base = 25;
        } else if (lower.endsWith(".ttml")) {
            base = 20;
        } else {
            return 0;
        }
        if (lower.contains("双语")
                || lower.contains("中英")
                || lower.contains("chs&eng")
                || lower.contains("chs+eng")
                || lower.contains("sc+en")) {
            base += 30;
        } else if (lower.contains("简")
                || lower.contains("chs")
                || lower.contains(".sc.")
                || lower.contains("zh-cn")
                || lower.contains("zh-hans")) {
            base += 25;
        } else if (lower.contains("繁")
                || lower.contains("cht")
                || lower.contains(".tc.")
                || lower.contains("zh-tw")
                || lower.contains("zh-hant")) {
            base += 18;
        } else if (lower.contains("中文") || lower.contains("中字") || lower.contains("zh")) {
            base += 15;
        }
        return base;
    }

    static String decodeSubtitleText(byte[] bytes, String fileNameHint) {
        if (bytes == null || bytes.length == 0) return "";
        String raw;
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            raw = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        } else if (bytes.length >= 2
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xFE) {
            raw = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        } else if (bytes.length >= 2
                && (bytes[0] & 0xFF) == 0xFE
                && (bytes[1] & 0xFF) == 0xFF) {
            raw = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        } else {
            Charset bomlessUtf16 = detectBomlessUtf16(bytes);
            if (bomlessUtf16 != null) {
                raw = new String(bytes, bomlessUtf16);
            } else {
                String strictUtf8 = tryDecodeStrict(bytes, StandardCharsets.UTF_8);
                if (strictUtf8 != null) {
                    raw = strictUtf8;
                } else {
                    String lowerHint =
                            fileNameHint == null ? "" : fileNameHint.toLowerCase(Locale.ROOT);
                    boolean preferBig5 =
                            lowerHint.contains("big5")
                                    || lowerHint.contains("cht")
                                    || lowerHint.contains("繁");
                    // Pass 1: evaluate strict GB18030 and Big5 first (scoring non-ASCII dialogue
                    // past any length of ASCII ASS header), and only prefer Windows-1252 when no
                    // strong CJK decode exists (prevents Big5/GBK ASS files whose trail bytes fall
                    // in 0x40..0x7E from being misclassified as Western single-byte text).
                    String gbDecoded = tryDecodeStrictByName(bytes, "GB18030");
                    String big5Decoded = tryDecodeStrictByName(bytes, "Big5");
                    String bestCjk = null;
                    int bestCjkScore = Integer.MIN_VALUE;
                    if (gbDecoded != null && big5Decoded != null) {
                        int gbScore = scoreDecodedChineseText(gbDecoded) + (preferBig5 ? 0 : 1);
                        int big5Score = scoreDecodedChineseText(big5Decoded) + (preferBig5 ? 1 : 0);
                        if (big5Score > gbScore) {
                            bestCjk = big5Decoded;
                            bestCjkScore = big5Score;
                        } else {
                            bestCjk = gbDecoded;
                            bestCjkScore = gbScore;
                        }
                    } else if (gbDecoded != null) {
                        bestCjk = gbDecoded;
                        bestCjkScore = scoreDecodedChineseText(gbDecoded);
                    } else if (big5Decoded != null) {
                        bestCjk = big5Decoded;
                        bestCjkScore = scoreDecodedChineseText(big5Decoded);
                    }

                    String decoded = null;
                    if (looksSingleByteWestern(bytes)
                            && (bestCjk == null || !hasConfidentChineseText(bestCjk))) {
                        decoded = tryDecodeStrictByName(bytes, "windows-1252");
                    }
                    if (decoded == null && bestCjk != null) {
                        decoded = bestCjk;
                    }
                    if (decoded == null) {
                        decoded = tryDecodeStrictByName(bytes, "windows-1252");
                    }
                    // Pass 2: lenient fallback if stream has stray invalid bytes.
                    if (decoded == null) {
                        decoded = tryDecodeLenientByName(bytes, preferBig5 ? "Big5" : "GB18030");
                    }
                    if (decoded == null) {
                        decoded = tryDecodeLenientByName(bytes, "GBK");
                    }
                    if (decoded == null) {
                        decoded = new String(bytes, StandardCharsets.ISO_8859_1);
                    }
                    raw = decoded;
                }
            }
        }
        if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
            raw = raw.substring(1);
        }
        return raw.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * Heuristic distinguishing single-byte Western subtitles (Windows-1252 / ISO-8859-1 with
     * isolated smart quotes {@code 0x91-0x94} or accented letters like {@code é}/{@code ñ}) from
     * double-byte CJK streams (GB18030/Big5 where non-ASCII bytes appear predominantly in adjacent
     * pairs).
     */
    private static final String COMMON_CHINESE_CHARS =
            "的一是不了人在有我他这个们中来上大为和国地到以说时要就出会可也你对生能而子那得于着下自之年过发后作里用道行所然家种事成方多经么去法学如都同现当没动面起看定天分还进好小部其些主样理心她本前开但因只从想实日军者意无力它与长把机十民第公此已工使情明性知全三又关点正业外将两高间由问很最重并物手应战向头文体政美相见被利什二等产或新己制身果加西斯月话合回特代内信表化老给世位次度门任常先海通教儿原东声提立及比员解水名真论处走义各入几口认条平系气题活尔更别打女变四神总何电数安少报才结反受目太量再感建务做接必场件计管期市直德资命山金指克许统区保至队形社便空决治展马科司五基眼书非则听白却界达光放强即像难且权思王象完设式色路记南品住告类求据程北边死张该交规万取拉格望觉术领共确传师观清今切院让识候带导争运笑飞风步改收根干造言联持组每济车亲极林服快办议往元英士证近失转夫令准布始怎呢存未远叫台单影具罗字爱击流备兵连调深商算质团红集百需价花党华城石级整乐字幕繁简双语"
                    + "這們來為國說時會對能於著過發後裡種經麼學現當沒動點業將兩間問並應戰頭體見產製話給門兒東聲員論義認條氣題別變總電數報結讓識候帶導爭運飛風車親極辦議證轉準始臺單羅愛擊備兵連調質團紅華級樂體繁簡雙語，。！？；：、（）《》“”「」『』";

    /**
     * Disambiguates strict GB18030 vs Big5 candidates (since GB18030 defines valid code points for
     * nearly every 2-byte Big5 sequence, decoding Big5 bytes into rare/PUA gibberish). Scores high
     * for common Simplified/Traditional Chinese characters and CJK punctuation and heavily
     * penalizes Private Use Area, CJK Extension A, halfwidth/fullwidth oddities, and control chars.
     */
    private static boolean hasConfidentChineseText(String text) {
        if (text == null || text.isEmpty()) return false;
        int len = text.length();
        int nonAsciiScored = 0;
        int score = 0;
        for (int i = 0; i < len && nonAsciiScored < 2048; i++) {
            char c = text.charAt(i);
            if (c < 0x80) continue;
            nonAsciiScored++;
            score += scoreChineseChar(c);
        }
        return nonAsciiScored > 0 && score >= Math.max(6, nonAsciiScored * 2);
    }

    private static int scoreDecodedChineseText(String text) {
        if (text == null || text.isEmpty()) return Integer.MIN_VALUE / 4;
        int len = text.length();
        int nonAsciiScored = 0;
        int score = 0;
        for (int i = 0; i < len && nonAsciiScored < 2048; i++) {
            char c = text.charAt(i);
            if (c < 0x80) continue;
            nonAsciiScored++;
            score += scoreChineseChar(c);
        }
        return score;
    }

    private static int scoreChineseChar(char c) {
        if (c == '\uFFFD' || (c >= '\uE000' && c <= '\uF8FF')) {
            return -20;
        }
        if (COMMON_CHINESE_CHARS.indexOf(c) >= 0) {
            return 6;
        }
        if (c >= '\u4E00' && c <= '\u9FFF') {
            return 1;
        }
        if (c >= '\u3400' && c <= '\u4DBF') {
            return -4;
        }
        if (c >= '\u3000' && c <= '\u303F') {
            return 3;
        }
        return -3;
    }

    private static boolean looksSingleByteWestern(byte[] bytes) {
        int probe = Math.min(bytes.length, 4096);
        int asciiLetters = 0;
        int isolatedWestern = 0;
        int cjkHighHighPairs = 0;
        for (int i = 0; i < probe; i++) {
            int b = bytes[i] & 0xFF;
            if ((b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z')) {
                asciiLetters++;
                continue;
            }
            if (b < 0x80) continue;
            int next = (i + 1 < probe) ? (bytes[i + 1] & 0xFF) : 0;
            if (b >= 0xA1 && b <= 0xFE && next >= 0xA1 && next <= 0xFE) {
                cjkHighHighPairs++;
                i++;
            } else {
                isolatedWestern++;
            }
        }
        return isolatedWestern > 0
                && cjkHighHighPairs == 0
                && asciiLetters >= isolatedWestern * 4;
    }

    private static Charset detectBomlessUtf16(byte[] bytes) {
        int probe = Math.min(bytes.length, 512);
        if (probe < 16) return null;
        int evenZeros = 0;
        int oddZeros = 0;
        int pairs = probe / 2;
        for (int i = 0; i + 1 < probe; i += 2) {
            if (bytes[i] == 0 && bytes[i + 1] != 0) evenZeros++;
            else if (bytes[i + 1] == 0 && bytes[i] != 0) oddZeros++;
        }
        if (oddZeros >= pairs * 3 / 10 && evenZeros <= pairs / 20) {
            return StandardCharsets.UTF_16LE;
        }
        if (evenZeros >= pairs * 3 / 10 && oddZeros <= pairs / 20) {
            return StandardCharsets.UTF_16BE;
        }
        return null;
    }

    private static String tryDecodeStrict(byte[] bytes, Charset charset) {
        try {
            CharsetDecoder decoder =
                    charset.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer out = decoder.decode(ByteBuffer.wrap(bytes));
            return out.toString();
        } catch (CharacterCodingException invalid) {
            return null;
        }
    }

    private static String tryDecodeStrictByName(byte[] bytes, String charsetName) {
        try {
            if (!Charset.isSupported(charsetName)) return null;
            return tryDecodeStrict(bytes, Charset.forName(charsetName));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String tryDecodeLenientByName(byte[] bytes, String charsetName) {
        try {
            if (!Charset.isSupported(charsetName)) return null;
            return new String(bytes, Charset.forName(charsetName));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean containsExcessiveBinaryControlChars(String text) {
        int probe = Math.min(text.length(), 2048);
        if (probe == 0) return true;
        int bad = 0;
        for (int i = 0; i < probe; i++) {
            char c = text.charAt(i);
            if (c == '\u0000') return true;
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                bad++;
            }
        }
        return bad > Math.max(8, probe / 20);
    }

    static String[] detectSubtitleFormat(String fileName, String text) {
        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        String head = text.length() > 8192 ? text.substring(0, 8192) : text;
        String headLower = head.toLowerCase(Locale.ROOT);

        if (headLower.contains("[script info]")
                || (headLower.contains("[events]") && ASS_DIALOGUE_PATTERN.matcher(head).find())) {
            return new String[] {"ass", "text/x-ssa"};
        }
        if (startsWithWebVttHeader(head)) {
            return new String[] {"vtt", "text/vtt"};
        }
        if (TTML_ROOT_PATTERN.matcher(head).find()
                && (headLower.contains("</tt>")
                        || headLower.contains("ttml")
                        || headLower.contains("ttaf1"))) {
            return new String[] {"ttml", "application/ttml+xml"};
        }
        boolean hasThreePartCue =
                SRT_CUE_ARROW_PATTERN.matcher(head).find()
                        || SRT_CUE_ARROW_PATTERN.matcher(text).find();
        if (hasThreePartCue) {
            if (lowerName.endsWith(".vtt")) {
                return new String[] {"vtt", "text/vtt"};
            }
            return new String[] {"srt", "application/x-subrip"};
        }
        boolean hasTwoPartVttCue =
                VTT_SHORT_CUE_ARROW_PATTERN.matcher(head).find()
                        || VTT_SHORT_CUE_ARROW_PATTERN.matcher(text).find();
        if (hasTwoPartVttCue) {
            return new String[] {"vtt", "text/vtt"};
        }
        if (lowerName.endsWith(".ass") || lowerName.endsWith(".ssa")) {
            return new String[] {"ass", "text/x-ssa"};
        }
        if (lowerName.endsWith(".vtt")) {
            return new String[] {"vtt", "text/vtt"};
        }
        if ((lowerName.endsWith(".ttml") || lowerName.endsWith(".xml"))
                && TTML_ROOT_PATTERN.matcher(head).find()) {
            return new String[] {"ttml", "application/ttml+xml"};
        }
        if (lowerName.endsWith(".srt")) {
            return new String[] {"srt", "application/x-subrip"};
        }
        return null;
    }

    private static boolean startsWithWebVttHeader(String text) {
        if (text == null) return false;
        int len = text.length();
        int i = 0;
        while (i < len
                && (text.charAt(i) == ' ' || text.charAt(i) == '\t' || text.charAt(i) == '\n')) {
            i++;
        }
        return text.regionMatches(true, i, "WEBVTT", 0, 6);
    }

    private static String shortSha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return Long.toHexString(System.currentTimeMillis());
        }
    }

    private static void pruneLocalSubtitleCache(File dir, File keep) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= 24) return;
            Arrays.sort(
                    files,
                    new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(), b.lastModified());
                        }
                    });
            int toDelete = files.length - 20;
            for (int i = 0; i < files.length && toDelete > 0; i++) {
                File f = files[i];
                if (f != null && !f.equals(keep) && f.isFile()) {
                    String fn = f.getName();
                    if (fn.startsWith("sub_zip_") || fn.startsWith("sub_stage_")) continue;
                    // noinspection ResultOfMethodCallIgnored
                    f.delete();
                    toDelete--;
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
