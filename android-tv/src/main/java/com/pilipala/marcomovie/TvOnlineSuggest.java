package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Real-time online search suggestion engine for Android TV modeled on OK影视 / FongMi TV's
 * zero-auth iQIYI suggest backend ({@code suggest.video.iqiyi.com}) with automatic Youku Soku
 * fallback, upgraded with SEO-noise & creator-account filtering, catalog-aware phonetic-initials
 * relevance ranking, bounded LRU caching, a dedicated low-latency worker pool, and strict
 * privacy-mode isolation.
 */
final class TvOnlineSuggest {
    private static final String IQIYI_SUGGEST_URL =
            "https://suggest.video.iqiyi.com/?if=mobile&key=";
    private static final String YOUKU_SUGGEST_URL =
            "https://tip.soku.com/search_tip_1?site=2&query=";
    private static final String SO360_SUGGEST_URL = "https://api.so.360kan.com/index?kw=";
    private static final int MIN_SUPPLEMENT_TITLES = 4;
    private static final int CONNECT_TIMEOUT_MS = 1800;
    private static final int READ_TIMEOUT_MS = 2000;
    static final long MAX_FALLBACK_BUDGET_MS = 2200L;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final int MAX_CACHE_ENTRIES = 128;
    private static final long CACHE_TTL_MS = 10L * 60L * 1000L;

    private static final ExecutorService SUGGEST_POOL = createSuggestPool();

    private static ExecutorService createSuggestPool() {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        2,
                        2,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(16),
                        r -> {
                            Thread t = new Thread(r, "tv-online-suggest");
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.DiscardOldestPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    static Future<?> submit(Runnable task) {
        return SUGGEST_POOL.submit(task);
    }

    private static final Pattern SEO_NOISE_PATTERN =
            Pattern.compile(
                    "(免费观看|在线观看|全集免费|免费播放|电视剧全集|电影全集|动漫全集|综艺全集|"
                            + "系列电影|全部电视剧|全部电影|完整版|未删减|高清版|抢先版|超清版|蓝光版|"
                            + "百度云|夸克网盘|网盘资源|资源下载|免费下载|破解版|在哪里看|哪里能看|"
                            + "哪里看|怎么看|能看吗|什么时候播|什么时候上映|更新时间|大结局|分集剧情|"
                            + "剧情介绍|演员表|主题曲|插曲|片尾曲|片头曲|影评|解说|合集|剪辑|混剪|"
                            + "抖音|快手|第\\s*\\d+\\s*[集期话]|\\b(?:mp4|mkv|1080p|4k)\\b|"
                            + "(?:电视剧|免费全集|免费|全集|普通话)$)",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILER_NOISE_PATTERN =
            Pattern.compile("(预告片?|先导片|花絮|片花|幕后|发布会|首映礼|定档|杀青特辑|特辑)$");
    private static final Pattern RECOVERABLE_SUFFIX_PATTERN =
            Pattern.compile("(?:电视剧|完整版|未删减版?|高清版?|超清版?|蓝光版?|普通话版?|国语版?|粤语版?)$");
    private static final Pattern GENERIC_CATEGORY_STEM_PATTERN =
            Pattern.compile(
                    "(?:犯罪|动作|喜剧|恐怖|惊悚|悬疑|爱情|科幻|战争|动画|动漫|电影|视频|韩国|美国|日本|国产|香港|台湾|欧美|经典|最新|热门)$");

    static final class Result {
        static final Result EMPTY =
                new Result(Collections.<String>emptyList(), Collections.<String>emptySet());

        final List<String> titles;
        final Set<String> catalogDedupeKeys;

        Result(List<String> titles, Set<String> catalogDedupeKeys) {
            this.titles =
                    titles == null || titles.isEmpty()
                            ? Collections.<String>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(titles));
            this.catalogDedupeKeys =
                    catalogDedupeKeys == null || catalogDedupeKeys.isEmpty()
                            ? Collections.<String>emptySet()
                            : Collections.unmodifiableSet(new LinkedHashSet<>(catalogDedupeKeys));
        }

        boolean isEmpty() {
            return titles.isEmpty();
        }

        boolean isCatalog(String title) {
            if (catalogDedupeKeys.isEmpty() || title == null) return false;
            return catalogDedupeKeys.contains(PhoneticSearchIndex.suggestionDedupeKey(title));
        }

        Result limit(int max) {
            if (max <= 0 || titles.isEmpty()) return EMPTY;
            if (titles.size() <= max) return this;
            return new Result(titles.subList(0, max), catalogDedupeKeys);
        }
    }

    private static final class CacheEntry {
        final Result result;
        final long expiresAtMs;

        CacheEntry(Result result, long expiresAtMs) {
            this.result = result;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final class Candidate {
        final String title;
        final int tier;
        final boolean catalog;
        final int order;

        Candidate(String title, int tier, boolean catalog, int order) {
            this.title = title;
            this.tier = tier;
            this.catalog = catalog;
            this.order = order;
        }
    }

    private static final LinkedHashMap<String, CacheEntry> CACHE =
            new LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            };

    private TvOnlineSuggest() {}

    static synchronized void clearCache() {
        CACHE.clear();
    }

    static Result peekCachedDetailed(String query, boolean privateMode) {
        if (privateMode) return Result.EMPTY;
        String key = normalizeCacheKey(query);
        if (key.isEmpty()) return Result.EMPTY;
        long now = System.currentTimeMillis();
        synchronized (TvOnlineSuggest.class) {
            CacheEntry entry = CACHE.get(key);
            if (entry == null) return Result.EMPTY;
            if (entry.expiresAtMs <= now) {
                CACHE.remove(key);
                return Result.EMPTY;
            }
            return entry.result;
        }
    }

    static List<String> peekCached(String query, boolean privateMode) {
        return peekCachedDetailed(query, privateMode).titles;
    }

    /**
     * Fetches live movie/TV suggestions with catalog metadata for {@code query} (supporting Chinese
     * prefix, full pinyin, and pinyin initials such as {@code "scj"} -> {@code "三叉戟"} or {@code
     * "hgf"} -> {@code "黑寡妇"}). Uses iQIYI as primary backend and falls back automatically to
     * Youku Soku if iQIYI is unreachable or returns empty. Strictly returns empty and performs zero
     * network or cache activity when {@code privateMode} is true.
     */
    static boolean shouldQueryNextSuggestBackend(
            int currentCount, long elapsedMs, boolean interrupted) {
        return !interrupted
                && currentCount < MIN_SUPPLEMENT_TITLES
                && elapsedMs >= 0L
                && elapsedMs < MAX_FALLBACK_BUDGET_MS;
    }

    static Result fetchDetailed(
            String query, boolean privateMode, PhoneticSearchIndex phonetic, int limit) {
        if (privateMode || limit <= 0) return Result.EMPTY;
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.isEmpty() || trimmed.length() > 36) return Result.EMPTY;
        String cacheKey = normalizeCacheKey(trimmed);
        if (cacheKey.isEmpty()) return Result.EMPTY;

        Result cached = peekCachedDetailed(trimmed, false);
        if (!cached.isEmpty()) {
            return cached.limit(limit);
        }
        if (Thread.currentThread().isInterrupted()) return Result.EMPTY;

        final long startNs = System.nanoTime();
        int parseLimit = Math.max(12, limit);
        Result parsed = Result.EMPTY;
        String iqiyiBody = httpGetSuggest(IQIYI_SUGGEST_URL, trimmed);
        if (iqiyiBody != null && !iqiyiBody.isEmpty() && !Thread.currentThread().isInterrupted()) {
            parsed = parseIqiyiSuggestDetailed(iqiyiBody, trimmed, phonetic, parseLimit);
        }
        long elapsedAfterPrimaryMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (shouldQueryNextSuggestBackend(
                parsed.titles.size(),
                elapsedAfterPrimaryMs,
                Thread.currentThread().isInterrupted())) {
            String youkuBody = httpGetSuggest(YOUKU_SUGGEST_URL, trimmed);
            if (youkuBody != null
                    && !youkuBody.isEmpty()
                    && !Thread.currentThread().isInterrupted()) {
                Result youku = parseYoukuSuggestDetailed(youkuBody, trimmed, phonetic, parseLimit);
                parsed = combineOnlineResults(parsed, youku, parseLimit);
            }
        }
        long elapsedAfterSecondMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (shouldQueryNextSuggestBackend(
                parsed.titles.size(),
                elapsedAfterSecondMs,
                Thread.currentThread().isInterrupted())) {
            String so360Body = httpGetSuggest(SO360_SUGGEST_URL, trimmed);
            if (so360Body != null
                    && !so360Body.isEmpty()
                    && !Thread.currentThread().isInterrupted()) {
                Result so360 = parse360KanSuggestDetailed(so360Body, trimmed, phonetic, parseLimit);
                parsed = combineOnlineResults(parsed, so360, parseLimit);
            }
        }
        if (!parsed.isEmpty()) {
            long expiresAt = System.currentTimeMillis() + CACHE_TTL_MS;
            synchronized (TvOnlineSuggest.class) {
                CACHE.put(cacheKey, new CacheEntry(parsed, expiresAt));
            }
        }
        return parsed.limit(limit);
    }

    /**
     * Fetches live movie/TV suggestions for {@code query} (supporting Chinese prefix, full pinyin,
     * and pinyin initials such as {@code "scj"} -> {@code "三叉戟"}). Strictly returns empty and
     * performs zero network or cache activity when {@code privateMode} is true.
     */
    static List<String> fetch(
            String query, boolean privateMode, PhoneticSearchIndex phonetic, int limit) {
        Result res = fetchDetailed(query, privateMode, phonetic, limit);
        return res.isEmpty() ? Collections.<String>emptyList() : new ArrayList<>(res.titles);
    }

    /**
     * Pure-JVM parser and ranker for iQIYI's suggest JSON response. Filters SEO spam queries and
     * uploader/creator accounts, deduplicates variants, recognizes both {@code aid}/{@code doc_id}
     * and media tags (e.g. {@code 电影}/{@code 电视剧}/{@code 系列}) as catalog entries, and promotes
     * exact initials / catalog hits while preserving live popularity order within each relevance
     * tier.
     */
    static Result parseIqiyiSuggestDetailed(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        if (json == null || limit <= 0) return Result.EMPTY;
        String trimmedJson = json.trim();
        if (!trimmedJson.startsWith("{")) return Result.EMPTY;
        String q = query == null ? "" : query.trim();
        String qNorm = normalizeCacheKey(q);
        boolean asciiQuery = isAsciiAlphaNumeric(qNorm);
        boolean queryMentionsTrailer = q.contains("预告") || q.contains("花絮") || q.contains("片花");

        try {
            JSONObject root = new JSONObject(trimmedJson);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) return Result.EMPTY;

            List<Candidate> ranked = new ArrayList<>();
            List<Candidate> fallback = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();

            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null || item.isNull("name")) continue;
                String rawName = item.optString("name", "");
                String name = cleanSuggestTitle(rawName);
                if (name.isEmpty()) continue;

                String docId = item.isNull("doc_id") ? "" : item.optString("doc_id", "").trim();
                boolean hasAidOrDoc = item.optLong("aid", 0L) > 0L || !docId.isEmpty();
                int tagClass =
                        classifyIqiyiPresentationTags(item.optJSONObject("presentation_element"));
                if (!hasAidOrDoc && tagClass < 0) {
                    // Skip uploader/creator/account suggestions (e.g. "GHJOK", "GHS动画")
                    continue;
                }
                boolean isCatalog = hasAidOrDoc || tagClass > 0;
                boolean noise = isSeoNoise(name, queryMentionsTrailer);
                if (noise) {
                    String recovered = recoverCleanTitleFromNoise(name, queryMentionsTrailer);
                    if (!recovered.isEmpty()) {
                        name = recovered;
                        noise = false;
                    }
                }
                String dedupe = PhoneticSearchIndex.suggestionDedupeKey(name);
                if (dedupe.isEmpty() || !seen.add(dedupe)) continue;

                int tier = computeCandidateTier(name, q, qNorm, asciiQuery, isCatalog, phonetic);
                Candidate cand = new Candidate(name, tier, isCatalog, i);
                if (noise) {
                    if (isCatalog && name.length() <= 24) {
                        fallback.add(new Candidate(name, Math.max(0, tier - 2), true, i));
                    }
                } else {
                    ranked.add(cand);
                }
            }

            return finalizeCandidates(ranked, fallback, limit);
        } catch (Exception ignored) {
            return Result.EMPTY;
        }
    }

    static List<String> parseIqiyiSuggestJson(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        Result res = parseIqiyiSuggestDetailed(json, query, phonetic, limit);
        return res.isEmpty() ? Collections.<String>emptyList() : new ArrayList<>(res.titles);
    }

    /**
     * Pure-JVM parser and ranker for Youku Soku's fallback suggest JSON response ({@code
     * tip.soku.com/search_tip_1}).
     */
    static Result parseYoukuSuggestDetailed(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        if (json == null || limit <= 0) return Result.EMPTY;
        String trimmedJson = json.trim();
        if (!trimmedJson.startsWith("{")) return Result.EMPTY;
        String q = query == null ? "" : query.trim();
        String qNorm = normalizeCacheKey(q);
        boolean asciiQuery = isAsciiAlphaNumeric(qNorm);
        boolean queryMentionsTrailer = q.contains("预告") || q.contains("花絮") || q.contains("片花");

        try {
            JSONObject root = new JSONObject(trimmedJson);
            JSONArray data = root.optJSONArray("r");
            if (data == null || data.length() == 0) return Result.EMPTY;

            List<Candidate> ranked = new ArrayList<>();
            List<Candidate> fallback = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();

            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null || item.isNull("w")) continue;
                String name = cleanSuggestTitle(item.optString("w", ""));
                if (name.isEmpty()) continue;

                int kind = item.optInt("k", 0);
                boolean isCatalog = (kind == 1 || kind == 5);
                boolean noise = isSeoNoise(name, queryMentionsTrailer);
                if (noise) {
                    String recovered = recoverCleanTitleFromNoise(name, queryMentionsTrailer);
                    if (!recovered.isEmpty()) {
                        name = recovered;
                        noise = false;
                    }
                }
                String dedupe = PhoneticSearchIndex.suggestionDedupeKey(name);
                if (dedupe.isEmpty() || !seen.add(dedupe)) continue;

                int tier = computeCandidateTier(name, q, qNorm, asciiQuery, isCatalog, phonetic);
                Candidate cand = new Candidate(name, tier, isCatalog, i);
                if (noise) {
                    if (isCatalog && name.length() <= 24) {
                        fallback.add(new Candidate(name, Math.max(0, tier - 2), true, i));
                    }
                } else {
                    ranked.add(cand);
                }
            }

            return finalizeCandidates(ranked, fallback, limit);
        } catch (Exception ignored) {
            return Result.EMPTY;
        }
    }

    static List<String> parseYoukuSuggestJson(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        Result res = parseYoukuSuggestDetailed(json, query, phonetic, limit);
        return res.isEmpty() ? Collections.<String>emptyList() : new ArrayList<>(res.titles);
    }

    /**
     * Pure-JVM parser and ranker for 360影视's zero-auth suggest API ({@code api.so.360kan.com}),
     * used as a third-tier fallback/supplement alongside iQIYI and Youku Soku.
     */
    static Result parse360KanSuggestDetailed(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        if (json == null || limit <= 0) return Result.EMPTY;
        String trimmedJson = json.trim();
        if (!trimmedJson.startsWith("{")) return Result.EMPTY;
        String q = query == null ? "" : query.trim();
        String qNorm = normalizeCacheKey(q);
        boolean asciiQuery = isAsciiAlphaNumeric(qNorm);
        boolean queryMentionsTrailer = q.contains("预告") || q.contains("花絮") || q.contains("片花");

        try {
            JSONObject root = new JSONObject(trimmedJson);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return Result.EMPTY;

            List<Candidate> ranked = new ArrayList<>();
            List<Candidate> fallback = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            int order = 0;

            JSONObject longData = data.optJSONObject("longData");
            JSONArray rows = longData == null ? null : longData.optJSONArray("rows");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject item = rows.optJSONObject(i);
                    if (item == null) continue;
                    String raw =
                            !item.isNull("titleTxt")
                                    ? item.optString("titleTxt", "")
                                    : (!item.isNull("title") ? item.optString("title", "") : "");
                    order =
                            addParsedCandidate(
                                    raw,
                                    true,
                                    order,
                                    q,
                                    qNorm,
                                    asciiQuery,
                                    queryMentionsTrailer,
                                    phonetic,
                                    seen,
                                    ranked,
                                    fallback);
                }
            }

            JSONArray suglist = data.optJSONArray("suglist");
            if (suglist == null) suglist = data.optJSONArray("list");
            if (suglist != null) {
                for (int i = 0; i < suglist.length(); i++) {
                    Object entry = suglist.opt(i);
                    String raw = "";
                    boolean isCatalog = false;
                    if (entry instanceof JSONObject) {
                        JSONObject obj = (JSONObject) entry;
                        if (!obj.isNull("word")) raw = obj.optString("word", "");
                        else if (!obj.isNull("titleTxt")) raw = obj.optString("titleTxt", "");
                        else if (!obj.isNull("title")) raw = obj.optString("title", "");
                        else if (!obj.isNull("name")) raw = obj.optString("name", "");
                        isCatalog = !obj.isNull("en_id") && !obj.optString("en_id", "").isEmpty();
                    } else if (entry instanceof String) {
                        raw = (String) entry;
                    }
                    order =
                            addParsedCandidate(
                                    raw,
                                    isCatalog,
                                    order,
                                    q,
                                    qNorm,
                                    asciiQuery,
                                    queryMentionsTrailer,
                                    phonetic,
                                    seen,
                                    ranked,
                                    fallback);
                }
            }
            return finalizeCandidates(ranked, fallback, limit);
        } catch (Exception ignored) {
            return Result.EMPTY;
        }
    }

    static List<String> parse360KanSuggestJson(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        Result res = parse360KanSuggestDetailed(json, query, phonetic, limit);
        return res.isEmpty() ? Collections.<String>emptyList() : new ArrayList<>(res.titles);
    }

    private static int addParsedCandidate(
            String raw,
            boolean isCatalog,
            int order,
            String q,
            String qNorm,
            boolean asciiQuery,
            boolean queryMentionsTrailer,
            PhoneticSearchIndex phonetic,
            Set<String> seen,
            List<Candidate> ranked,
            List<Candidate> fallback) {
        String name = cleanSuggestTitle(raw);
        if (name.isEmpty()) return order;
        boolean noise = isSeoNoise(name, queryMentionsTrailer);
        if (noise) {
            String recovered = recoverCleanTitleFromNoise(name, queryMentionsTrailer);
            if (!recovered.isEmpty()) {
                name = recovered;
                noise = false;
            }
        }
        String dedupe = PhoneticSearchIndex.suggestionDedupeKey(name);
        if (dedupe.isEmpty() || !seen.add(dedupe)) return order;
        int tier = computeCandidateTier(name, q, qNorm, asciiQuery, isCatalog, phonetic);
        Candidate cand = new Candidate(name, tier, isCatalog, order);
        if (noise) {
            if (isCatalog && name.length() <= 24) {
                fallback.add(new Candidate(name, Math.max(0, tier - 2), true, order));
            }
        } else {
            ranked.add(cand);
        }
        return order + 1;
    }

    static Result combineOnlineResults(Result primary, Result secondary, int limit) {
        if (limit <= 0) return Result.EMPTY;
        boolean hasPrimary = primary != null && !primary.isEmpty();
        boolean hasSecondary = secondary != null && !secondary.isEmpty();
        if (!hasPrimary && !hasSecondary) return Result.EMPTY;
        if (!hasPrimary) return secondary.limit(limit);
        if (!hasSecondary) return primary.limit(limit);
        List<String> titles = new ArrayList<>(limit);
        Set<String> seen = new LinkedHashSet<>();
        Set<String> catalogKeys = new LinkedHashSet<>();
        for (String t : primary.titles) {
            String dk = PhoneticSearchIndex.suggestionDedupeKey(t);
            if (dk.isEmpty() || !seen.add(dk)) continue;
            titles.add(t);
            if (primary.isCatalog(t) || secondary.isCatalog(t)) catalogKeys.add(dk);
            if (titles.size() >= limit) break;
        }
        for (String t : secondary.titles) {
            if (titles.size() >= limit) break;
            String dk = PhoneticSearchIndex.suggestionDedupeKey(t);
            if (dk.isEmpty() || !seen.add(dk)) continue;
            titles.add(t);
            if (secondary.isCatalog(t)) catalogKeys.add(dk);
        }
        return new Result(titles, catalogKeys);
    }

    /**
     * Classifies iQIYI {@code presentation_element.tags}: returns {@code 1} when a media catalog
     * tag is present (e.g. 电影/电视剧/动漫/综艺/纪录片/短剧/系列), {@code -1} when tagged solely
     * as a non-media creator/account (e.g. 创作者/明星/用户), and {@code 0} when untagged.
     */
    private static int classifyIqiyiPresentationTags(JSONObject presentation) {
        if (presentation == null) return 0;
        JSONArray tags = presentation.optJSONArray("tags");
        if (tags == null || tags.length() == 0) return 0;
        boolean hasNonMediaTag = false;
        for (int i = 0; i < tags.length(); i++) {
            JSONObject tag = tags.optJSONObject(i);
            if (tag == null || tag.isNull("name")) continue;
            String label = tag.optString("name", "").trim();
            if (label.isEmpty()) continue;
            if (label.equals("电影")
                    || label.equals("电视剧")
                    || label.equals("动漫")
                    || label.equals("动画")
                    || label.equals("番剧")
                    || label.equals("综艺")
                    || label.equals("纪录片")
                    || label.equals("短剧")
                    || label.equals("儿童")
                    || label.equals("少儿")
                    || label.equals("系列")) {
                return 1;
            }
            if (label.equals("创作者")
                    || label.equals("明星")
                    || label.equals("人物")
                    || label.equals("用户")
                    || label.equals("主播")) {
                hasNonMediaTag = true;
            }
        }
        return hasNonMediaTag ? -1 : 0;
    }

    private static Result finalizeCandidates(
            List<Candidate> ranked, List<Candidate> fallback, int limit) {
        List<Candidate> source = ranked.isEmpty() ? fallback : ranked;
        if (source.isEmpty()) return Result.EMPTY;
        Collections.sort(
                source,
                new Comparator<Candidate>() {
                    @Override
                    public int compare(Candidate a, Candidate b) {
                        int t = Integer.compare(b.tier, a.tier);
                        if (t != 0) return t;
                        if (a.catalog != b.catalog) return a.catalog ? -1 : 1;
                        return Integer.compare(a.order, b.order);
                    }
                });

        List<String> out = new ArrayList<>(Math.min(limit, source.size()));
        Set<String> catalogKeys = new LinkedHashSet<>();
        for (Candidate c : source) {
            out.add(c.title);
            if (c.catalog) {
                String dk = PhoneticSearchIndex.suggestionDedupeKey(c.title);
                if (!dk.isEmpty()) catalogKeys.add(dk);
            }
            if (out.size() >= limit) break;
        }
        return new Result(out, catalogKeys);
    }

    /**
     * Merges live online catalog-aware suggestions with instant offline {@link PhoneticSearchIndex}
     * hits.
     *
     * <p>Order of precedence:
     * <ol>
     *   <li>Online <em>catalog</em> exact initials / exact CJK prefix hits (e.g. {@code "scj"} ->
     *       {@code "三叉戟"}, {@code "hgf"} -> {@code "黑寡妇"}).</li>
     *   <li>Offline curated exact hits & aliases (e.g. {@code "gh"} -> {@code "光环"}, {@code
     *       "cj1995"} -> {@code "肖申克的救赎"}).</li>
     *   <li>Online unverified non-catalog exact hits (e.g. {@code "过火"}).</li>
     *   <li>Online catalog prefix/other suggestions (e.g. {@code "古惑仔"}).</li>
     *   <li>Strong offline prefix hits.</li>
     *   <li>Remaining clean online non-catalog suggestions.</li>
     * </ol>
     */
    static List<String> mergeDetailedSuggestions(
            Result online,
            List<String> local,
            String query,
            PhoneticSearchIndex phonetic,
            int limit) {
        if (limit <= 0) return Collections.emptyList();
        boolean hasOnline = online != null && !online.isEmpty();
        boolean hasLocal = local != null && !local.isEmpty();
        if (!hasOnline && !hasLocal) return Collections.emptyList();
        if (!hasOnline) {
            return local.size() <= limit
                    ? new ArrayList<>(local)
                    : new ArrayList<>(local.subList(0, limit));
        }

        String q = query == null ? "" : query.trim();
        String qNorm = normalizeCacheKey(q);
        boolean asciiQuery = isAsciiAlphaNumeric(qNorm);

        List<String> onlineCatalogExact = new ArrayList<>();
        List<String> onlineCatalogSequel = new ArrayList<>();
        List<String> onlineOtherExact = new ArrayList<>();
        List<String> onlineCatalogRest = new ArrayList<>();
        List<String> onlineOtherRest = new ArrayList<>();
        for (String item : online.titles) {
            if (item == null || item.trim().isEmpty()) continue;
            boolean exact = isExactTier(item, q, qNorm, asciiQuery, phonetic);
            boolean catalog = online.isCatalog(item);
            if (exact) {
                if (catalog) onlineCatalogExact.add(item);
                else onlineOtherExact.add(item);
            } else {
                if (catalog) onlineCatalogRest.add(item);
                else onlineOtherRest.add(item);
            }
        }
        // Promote online catalog sequels/extensions of top online catalog exact hits (e.g.
        // "庆余年第二季" right behind "庆余年" for "qyn") so static offline dictionary entries
        // never bury active multi-season dramas.
        if (!onlineCatalogExact.isEmpty() && !onlineCatalogRest.isEmpty()) {
            List<String> remainingRest = new ArrayList<>(onlineCatalogRest.size());
            for (String item : onlineCatalogRest) {
                boolean extendsTopCatalog = false;
                for (String base : onlineCatalogExact) {
                    if (base.length() >= 2 && item.startsWith(base)) {
                        extendsTopCatalog = true;
                        break;
                    }
                }
                if (extendsTopCatalog) onlineCatalogSequel.add(item);
                else remainingRest.add(item);
            }
            onlineCatalogRest = remainingRest;
        }

        List<String> localTopExact = new ArrayList<>();
        List<String> localOtherExact = new ArrayList<>();
        List<String> localStrong = new ArrayList<>();
        if (hasLocal) {
            for (String item : local) {
                if (item == null || item.trim().isEmpty()) continue;
                int conf = phonetic == null ? 0 : phonetic.scoreTitleConfidence(item, q);
                boolean cjkExact = !asciiQuery && !q.isEmpty() && item.equalsIgnoreCase(q);
                boolean cjkPrefix = !asciiQuery && !q.isEmpty() && item.startsWith(q);
                if (conf >= 18000 || cjkExact) {
                    if (localTopExact.size() < 2) localTopExact.add(item);
                    else localOtherExact.add(item);
                } else if (cjkPrefix) {
                    localOtherExact.add(item);
                } else if (conf >= 3600) {
                    localStrong.add(item);
                }
            }
        }

        List<String> merged = new ArrayList<>(limit);
        Set<String> seen = new LinkedHashSet<>();
        appendUnique(merged, seen, onlineCatalogExact, limit);
        appendUnique(merged, seen, onlineCatalogSequel, limit);
        appendUnique(merged, seen, localTopExact, limit);
        appendUnique(merged, seen, onlineOtherExact, limit);
        appendUnique(merged, seen, onlineCatalogRest, limit);
        appendUnique(merged, seen, localOtherExact, limit);
        appendUnique(merged, seen, localStrong, limit);
        appendUnique(merged, seen, onlineOtherRest, limit);
        return merged;
    }

    /**
     * Merges live online suggestions with instant offline {@link PhoneticSearchIndex} hits.
     *
     * <p>Order of precedence:
     * <ol>
     *   <li>Online exact initials / exact CJK prefix hits (preserves live popularity such as
     *       {@code "scj"} -> {@code "三叉戟"} ahead of rarer titles).</li>
     *   <li>Offline exact hits & curated aliases (e.g. {@code "cj1995"} -> {@code "肖申克的救赎"}).</li>
     *   <li>Remaining clean online catalog / prefix suggestions.</li>
     *   <li>Strong offline prefix hits.</li>
     * </ol>
     */
    static List<String> mergeSuggestions(
            List<String> online,
            List<String> local,
            String query,
            PhoneticSearchIndex phonetic,
            int limit) {
        if (limit <= 0) return Collections.emptyList();
        boolean hasOnline = online != null && !online.isEmpty();
        boolean hasLocal = local != null && !local.isEmpty();
        if (!hasOnline && !hasLocal) return Collections.emptyList();
        if (!hasOnline) {
            return local.size() <= limit
                    ? new ArrayList<>(local)
                    : new ArrayList<>(local.subList(0, limit));
        }

        String q = query == null ? "" : query.trim();
        String qNorm = normalizeCacheKey(q);
        boolean asciiQuery = isAsciiAlphaNumeric(qNorm);

        List<String> onlineExact = new ArrayList<>();
        List<String> onlineRest = new ArrayList<>();
        for (String item : online) {
            if (item == null || item.trim().isEmpty()) continue;
            if (isExactTier(item, q, qNorm, asciiQuery, phonetic)) {
                onlineExact.add(item);
            } else {
                onlineRest.add(item);
            }
        }

        List<String> localExact = new ArrayList<>();
        List<String> localStrong = new ArrayList<>();
        if (hasLocal) {
            for (String item : local) {
                if (item == null || item.trim().isEmpty()) continue;
                int conf = phonetic == null ? 0 : phonetic.scoreTitleConfidence(item, q);
                if (conf >= 18000 || (!asciiQuery && !q.isEmpty() && item.startsWith(q))) {
                    localExact.add(item);
                } else if (conf >= 3600) {
                    localStrong.add(item);
                }
            }
        }

        List<String> merged = new ArrayList<>(limit);
        Set<String> seen = new LinkedHashSet<>();
        appendUnique(merged, seen, onlineExact, limit);
        appendUnique(merged, seen, localExact, limit);
        appendUnique(merged, seen, onlineRest, limit);
        appendUnique(merged, seen, localStrong, limit);
        return merged;
    }

    /**
     * Picks a high-confidence auto-search prediction from merged suggestions so bogus weak
     * interior matches can never hijack auto-search.
     */
    static String selectAutoPrediction(
            List<String> values,
            String query,
            PhoneticSearchIndex phonetic,
            boolean numericInitialsAuto,
            boolean fromOnline) {
        if (values == null || values.isEmpty() || query == null || query.trim().isEmpty()) {
            return "";
        }
        if (numericInitialsAuto) {
            if (phonetic != null) {
                for (String cand : values) {
                    if (phonetic.isStrongNumericInitialsMatch(cand, query)) return cand;
                }
                if (fromOnline) {
                    String top = values.get(0);
                    if (isOnlineNumericAliasMatch(top, query, phonetic)) {
                        return top;
                    }
                }
            }
            return "";
        }
        String top = values.get(0);
        if (top == null || top.trim().isEmpty()) return "";
        String qLower = query.trim().toLowerCase(Locale.ROOT);
        if (isAsciiAlphaNumeric(qLower) && top.toLowerCase(Locale.ROOT).startsWith(qLower)) {
            return "";
        }
        if (phonetic != null && phonetic.isStrongTitlePrediction(top, query)) {
            return top;
        }
        if (fromOnline
                && phonetic != null
                && containsCjk(top)
                && phonetic.scoreTitleConfidence(top, query) >= 18000) {
            return top;
        }
        return "";
    }

    private static boolean isOnlineNumericAliasMatch(
            String title, String query, PhoneticSearchIndex phonetic) {
        if (title == null || query == null || phonetic == null || !containsCjk(title)) return false;
        String q = query.trim().toLowerCase(Locale.ROOT);
        int digitStart = -1;
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (c >= '0' && c <= '9') {
                digitStart = i;
                break;
            }
            if (c < 'a' || c > 'z') return false;
        }
        if (digitStart < 2) return false;
        String letters = q.substring(0, digitStart);
        String digits = q.substring(digitStart);
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        if (!title.contains(digits)) return false;
        // Require the first CJK character's initial to match letters[0], and all subsequent
        // letters to appear in order among the title's CJK character initials (e.g. "fl4" ->
        // "复仇者联盟4").
        int li = 0;
        boolean matchedFirstCjk = false;
        for (int i = 0; i < title.length() && li < letters.length(); i++) {
            char ch = title.charAt(i);
            if (ch < '\u3400' || ch > '\u9fff') continue;
            String chStr = String.valueOf(ch);
            String target = String.valueOf(letters.charAt(li));
            boolean matchesHere = phonetic.scoreTitleConfidence(chStr, target) > 0;
            if (!matchedFirstCjk) {
                if (!matchesHere) return false;
                matchedFirstCjk = true;
                li++;
            } else if (matchesHere) {
                li++;
            }
        }
        return li == letters.length();
    }

    private static void appendUnique(
            List<String> dst, Set<String> seen, List<String> src, int limit) {
        if (src == null || dst.size() >= limit) return;
        for (String item : src) {
            if (item == null) continue;
            String t = item.trim();
            if (t.isEmpty()) continue;
            String dk = PhoneticSearchIndex.suggestionDedupeKey(t);
            if (dk.isEmpty() || !seen.add(dk)) continue;
            dst.add(t);
            if (dst.size() >= limit) return;
        }
    }

    private static int computeCandidateTier(
            String name,
            String q,
            String qNorm,
            boolean asciiQuery,
            boolean isCatalog,
            PhoneticSearchIndex phonetic) {
        if (asciiQuery) {
            if (phonetic != null) {
                int score = phonetic.scoreTitleConfidence(name, q);
                if (score >= 18000) return 4;
                if (score >= 3600) return 3;
            }
            if (isCatalog) return 2;
            return 1;
        }
        String lowerName = name.toLowerCase(Locale.ROOT);
        String lowerQ = q.toLowerCase(Locale.ROOT);
        if (lowerName.equals(lowerQ)) return 4;
        if (lowerName.startsWith(lowerQ)) return 3;
        if (lowerName.contains(lowerQ)) return 2;
        return isCatalog ? 2 : 1;
    }

    private static boolean isExactTier(
            String name, String q, String qNorm, boolean asciiQuery, PhoneticSearchIndex phonetic) {
        if (asciiQuery) {
            return phonetic != null && phonetic.scoreTitleConfidence(name, q) >= 18000;
        }
        String lowerName = name.toLowerCase(Locale.ROOT);
        String lowerQ = q.toLowerCase(Locale.ROOT);
        return !lowerQ.isEmpty() && (lowerName.equals(lowerQ) || lowerName.startsWith(lowerQ));
    }

    static String cleanSuggestTitle(String raw) {
        if (raw == null) return "";
        String t = raw.trim().replaceAll("\\s+", " ");
        while (t.length() >= 2
                && ((t.startsWith("《") && t.endsWith("》"))
                        || (t.startsWith("【") && t.endsWith("】")))) {
            t = t.substring(1, t.length() - 1).trim();
        }
        if (t.isEmpty() || t.length() > 36) return "";
        if (t.length() == 1 && !containsCjk(t)) return "";
        if (!PhoneticSearchIndex.isValidLearnedTitle(t)) return "";
        return t;
    }

    static String recoverCleanTitleFromNoise(String title, boolean queryMentionsTrailer) {
        if (title == null || title.isEmpty()) return "";
        if (!queryMentionsTrailer && TRAILER_NOISE_PATTERN.matcher(title).find()) return "";
        String stripped = RECOVERABLE_SUFFIX_PATTERN.matcher(title).replaceFirst("").trim();
        if (stripped.equals(title) || stripped.length() < 2) return "";
        if (isSeoNoise(stripped, queryMentionsTrailer)) return "";
        if (GENERIC_CATEGORY_STEM_PATTERN.matcher(stripped).find()) return "";
        return cleanSuggestTitle(stripped);
    }

    static boolean isSeoNoise(String title, boolean queryMentionsTrailer) {
        if (title == null || title.isEmpty()) return true;
        if (SEO_NOISE_PATTERN.matcher(title).find()) return true;
        if (!queryMentionsTrailer && TRAILER_NOISE_PATTERN.matcher(title).find()) return true;
        return false;
    }

    private static String normalizeCacheKey(String raw) {
        if (raw == null) return "";
        return raw.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static boolean isAsciiAlphaNumeric(String text) {
        if (text == null || text.isEmpty()) return false;
        boolean hasLetter = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 'a' && c <= 'z') {
                hasLetter = true;
            } else if ((c >= '0' && c <= '9') || c == ' ') {
                continue;
            } else {
                return false;
            }
        }
        return hasLetter;
    }

    private static boolean containsCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u3400' && c <= '\u9fff') return true;
        }
        return false;
    }

    private static String httpGetSuggest(String baseUrl, String query) {
        if (Thread.currentThread().isInterrupted()) return null;
        HttpURLConnection conn = null;
        try {
            String encoded = URLEncoder.encode(query, "UTF-8");
            conn = (HttpURLConnection) new URL(baseUrl + encoded).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
            conn.setRequestProperty("Accept", "application/json, */*");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            String enc = conn.getContentEncoding();
            InputStream raw = conn.getInputStream();
            InputStream in =
                    enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip")
                            ? new GZIPInputStream(raw)
                            : raw;
            try (InputStream stream = in;
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = stream.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted()) return null;
                    if (out.size() + n > MAX_BODY_BYTES) break;
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
