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
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Real-time online search suggestion engine for Android TV modeled on OK影视 / FongMi TV's
 * zero-auth iQIYI suggest backend ({@code suggest.video.iqiyi.com}), upgraded with SEO-noise
 * filtering, phonetic-initials relevance ranking, bounded LRU caching, and strict privacy-mode
 * isolation.
 */
final class TvOnlineSuggest {
    private static final String IQIYI_SUGGEST_URL =
            "https://suggest.video.iqiyi.com/?if=mobile&key=";
    private static final int CONNECT_TIMEOUT_MS = 2200;
    private static final int READ_TIMEOUT_MS = 2500;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final int MAX_CACHE_ENTRIES = 128;
    private static final long CACHE_TTL_MS = 10L * 60L * 1000L;

    private static final Pattern SEO_NOISE_PATTERN =
            Pattern.compile(
                    "(免费观看|在线观看|全集免费|免费播放|电视剧全集|电影全集|动漫全集|综艺全集|"
                            + "完整版|未删减|高清版|抢先版|超清版|蓝光版|百度云|夸克网盘|网盘资源|"
                            + "资源下载|免费下载|破解版|在哪里看|哪里能看|哪里看|怎么看|能看吗|"
                            + "什么时候播|什么时候上映|更新时间|大结局|分集剧情|剧情介绍|演员表|"
                            + "主题曲|插曲|片尾曲|片头曲|影评|解说|合集|剪辑|混剪|抖音|快手|"
                            + "第\\s*\\d+\\s*[集期话]|\\b(?:mp4|mkv|1080p|4k)\\b)",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILER_NOISE_PATTERN =
            Pattern.compile("(预告片?|先导片|花絮|片花|幕后|发布会|首映礼|定档|杀青特辑|特辑)$");

    private static final class CacheEntry {
        final List<String> titles;
        final long expiresAtMs;

        CacheEntry(List<String> titles, long expiresAtMs) {
            this.titles = titles;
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

    static List<String> peekCached(String query, boolean privateMode) {
        if (privateMode) return Collections.emptyList();
        String key = normalizeCacheKey(query);
        if (key.isEmpty()) return Collections.emptyList();
        long now = System.currentTimeMillis();
        synchronized (TvOnlineSuggest.class) {
            CacheEntry entry = CACHE.get(key);
            if (entry == null) return Collections.emptyList();
            if (entry.expiresAtMs <= now) {
                CACHE.remove(key);
                return Collections.emptyList();
            }
            return entry.titles;
        }
    }

    /**
     * Fetches live movie/TV suggestions for {@code query} (supporting Chinese prefix, full pinyin,
     * and pinyin initials such as {@code "scj"} -> {@code "三叉戟"}). Strictly returns empty and
     * performs zero network or cache activity when {@code privateMode} is true.
     */
    static List<String> fetch(
            String query, boolean privateMode, PhoneticSearchIndex phonetic, int limit) {
        if (privateMode || limit <= 0) return Collections.emptyList();
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.isEmpty() || trimmed.length() > 36) return Collections.emptyList();
        String cacheKey = normalizeCacheKey(trimmed);
        if (cacheKey.isEmpty()) return Collections.emptyList();

        List<String> cached = peekCached(trimmed, false);
        if (!cached.isEmpty()) {
            return cached.size() <= limit ? cached : new ArrayList<>(cached.subList(0, limit));
        }
        if (Thread.currentThread().isInterrupted()) return Collections.emptyList();

        String body = httpGetIqiyiSuggest(trimmed);
        if (body == null || body.isEmpty() || Thread.currentThread().isInterrupted()) {
            return Collections.emptyList();
        }
        List<String> parsed = parseIqiyiSuggestJson(body, trimmed, phonetic, Math.max(8, limit));
        if (!parsed.isEmpty()) {
            List<String> unmodifiable = Collections.unmodifiableList(parsed);
            long expiresAt = System.currentTimeMillis() + CACHE_TTL_MS;
            synchronized (TvOnlineSuggest.class) {
                CACHE.put(cacheKey, new CacheEntry(unmodifiable, expiresAt));
            }
        }
        return parsed.size() <= limit ? parsed : new ArrayList<>(parsed.subList(0, limit));
    }

    /**
     * Pure-JVM parser and ranker for iQIYI's suggest JSON response. Filters SEO spam queries,
     * deduplicates variants, and promotes exact initials / catalog hits while preserving live
     * popularity order within each relevance tier.
     */
    static List<String> parseIqiyiSuggestJson(
            String json, String query, PhoneticSearchIndex phonetic, int limit) {
        if (json == null || limit <= 0) return Collections.emptyList();
        String trimmedJson = json.trim();
        if (!trimmedJson.startsWith("{")) return Collections.emptyList();
        String q = query == null ? "" : query.trim();
        String qNorm = normalizeCacheKey(q);
        boolean asciiQuery = isAsciiAlphaNumeric(qNorm);
        boolean queryMentionsTrailer = q.contains("预告") || q.contains("花絮") || q.contains("片花");

        try {
            JSONObject root = new JSONObject(trimmedJson);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) return Collections.emptyList();

            List<Candidate> ranked = new ArrayList<>();
            List<Candidate> fallback = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();

            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null || item.isNull("name")) continue;
                String name = cleanSuggestTitle(item.optString("name", ""));
                if (name.isEmpty()) continue;
                String dedupe = PhoneticSearchIndex.suggestionDedupeKey(name);
                if (dedupe.isEmpty() || !seen.add(dedupe)) continue;

                String docId = item.isNull("doc_id") ? "" : item.optString("doc_id", "").trim();
                boolean isCatalog = item.optLong("aid", 0L) > 0L || !docId.isEmpty();
                boolean noise = isSeoNoise(name, queryMentionsTrailer);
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

            List<Candidate> source = ranked.isEmpty() ? fallback : ranked;
            if (source.isEmpty()) return Collections.emptyList();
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
            for (Candidate c : source) {
                out.add(c.title);
                if (out.size() >= limit) break;
            }
            return out;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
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
        if (t.length() < 2 || t.length() > 36) return "";
        if (!PhoneticSearchIndex.isValidLearnedTitle(t)) return "";
        return t;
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

    private static String httpGetIqiyiSuggest(String query) {
        HttpURLConnection conn = null;
        try {
            String encoded = URLEncoder.encode(query, "UTF-8");
            conn = (HttpURLConnection) new URL(IQIYI_SUGGEST_URL + encoded).openConnection();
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
