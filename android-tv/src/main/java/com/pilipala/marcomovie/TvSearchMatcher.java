package com.pilipala.marcomovie;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Source result order, displayable records and stable identity for the TV search pages. */
final class TvSearchMatcher {
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern QUERY_TOKEN_SPLIT =
            Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/\\\\+]+");
    private static final Pattern FOUR_DIGIT_YEAR = Pattern.compile("^(?:19|20)\\d{2}$");
    private static final Pattern LEADING_CATEGORY_TAG =
            Pattern.compile(
                    "^(?:韩剧|美剧|日剧|英剧|泰剧|港剧|台剧|国剧|国产剧|大陆剧|陆剧|电影|电视剧|动漫|动画|番剧|综艺|纪录片|短剧|剧集)[\\s:：·\\-—–/|]+");
    private static final Pattern EXPLICIT_ALIAS_SPLIT = Pattern.compile("\\s*[/|｜]\\s*");
    private static final Pattern PLACEHOLDER_JUNK_TITLE =
            Pattern.compile(
                    "(?:的搜索有\\s*\\d+\\s*条|共\\s*\\d+\\s*条结果|暂无.*(?:资源|片源|数据|内容)|没有找到|未找到相关|请更换关键词|点击查看更多|搜索不到)");
    private static final Pattern VALID_VARIANT_TAIL =
            Pattern.compile(
                    "^(?:"
                            + "\\d{1,4}(?:\\s*[-~至到]\\s*\\d{1,4})?(?:\\s*[季部集期话篇])?"
                            + "|(?:viii|vii|iii|ix|iv|vi|ii|v)(?![a-z])"
                            + "|第\\s*[一二三四五六七八九十百0-9]+\\s*[季部辑篇回集话期]"
                            + "|全\\s*[一二三四五六七八九十0-9]+\\s*[季部辑集]"
                            + "|(?:season|part|vol|ep|s|p)\\s*0*\\d+"
                            + "|(?:[上下中前后终][部篇卷]|完整版?|加长版?|重制版?|典藏版?|珍藏版?|精编版?|导演剪辑版?|导剪版?|院线版?|剧场版?|电影版?|大电影|真人版?|动画版?|动漫版?|番外篇?|特别篇?|特典|花絮|特辑|幕后|续集|前传|后传|外传|合集|全集|ova|sp|tv版?|剧版|影版|粤语版?|国语版?|台配版?|中配版?|日配版?|原声版?|韩剧|美剧|日剧|英剧|泰剧|港剧|国产剧)"
                            + ")(?:$|\\s|[\\p{Punct}：·—–（）【】《》]|版|篇|季|部|集|合集)");

    private TvSearchMatcher() {}

    /**
     * Strict title/query normalization:
     * <ul>
     *   <li>Unicode NFKC (folds full-width Latin/digits/ideographic spaces cleanly)</li>
     *   <li>trim leading/trailing whitespace and collapse repeated whitespace to a single space</li>
     *   <li>{@code Locale.ROOT} lowercase folding</li>
     *   <li>PRESERVES meaningful punctuation (e.g. {@code C++} vs {@code C}), digits, season tags
     *       ({@code 第一季}/{@code 第二季}), sequel numerals, editions, and subtitles</li>
     * </ul>
     */
    static String normalizeStrict(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        String trimmed = nfkc.trim();
        if (trimmed.isEmpty()) return "";
        return MULTI_SPACE.matcher(trimmed).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    /** Returns true when {@code raw} contains only ASCII or Unicode whitespace (e.g. U+3000, U+00A0). */
    static boolean isBlankQuery(String raw) {
        return normalizeStrict(raw).isEmpty();
    }

    /**
     * Escapes {@code %} and {@code :} so {@link #stableKey(String, String)} is bijective across
     * arbitrary {@code (siteKey, vodId)} pairs while leaving plain keys (without colons or percent
     * signs) unchanged.
     */
    static String encodeKeyPart(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int len = raw.length();
        boolean needsEscape = false;
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '%' || c == ':') {
                needsEscape = true;
                break;
            }
        }
        if (!needsEscape) return raw;
        StringBuilder sb = new StringBuilder(len + 8);
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '%') sb.append("%25");
            else if (c == ':') sb.append("%3A");
            else sb.append(c);
        }
        return sb.toString();
    }

    /** Exact inverse of {@link #encodeKeyPart(String)}. */
    static String decodeKeyPart(String encoded) {
        if (encoded == null || encoded.isEmpty()) return "";
        if (encoded.indexOf('%') < 0) return encoded;
        int len = encoded.length();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char c = encoded.charAt(i);
            if (c == '%' && i + 2 < len) {
                char h1 = encoded.charAt(i + 1);
                char h2 = encoded.charAt(i + 2);
                if (h1 == '3' && (h2 == 'A' || h2 == 'a')) {
                    sb.append(':');
                    i += 2;
                    continue;
                }
                if (h1 == '2' && h2 == '5') {
                    sb.append('%');
                    i += 2;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** Bijective canonical string key for a {@code (siteKey, vodId)} pair. */
    static String stableKey(String siteKey, String vodId) {
        return encodeKeyPart(siteKey) + ":" + encodeKeyPart(vodId);
    }

    /** Unambiguous two-field identity for a search hit ({@code siteKey}, {@code vodId}). */
    static final class HitId {
        final String siteKey;
        final String vodId;

        HitId(String siteKey, String vodId) {
            this.siteKey = siteKey == null ? "" : siteKey;
            this.vodId = vodId == null ? "" : vodId;
        }

        String stableKey() {
            return TvSearchMatcher.stableKey(siteKey, vodId);
        }

        /**
         * Decodes a canonical {@link #stableKey()} containing exactly one unescaped {@code ':'}.
         * Returns {@code null} for malformed or legacy unencoded multi-colon strings.
         */
        static HitId parseKey(String rawKey) {
            if (rawKey == null || rawKey.isEmpty()) return null;
            int sep = rawKey.indexOf(':');
            if (sep <= 0 || rawKey.indexOf(':', sep + 1) >= 0) return null;
            String site = decodeKeyPart(rawKey.substring(0, sep));
            String vod = decodeKeyPart(rawKey.substring(sep + 1));
            if (site.isEmpty() || vod.isEmpty()) return null;
            return new HitId(site, vod);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof HitId)) return false;
            HitId other = (HitId) obj;
            return siteKey.equals(other.siteKey) && vodId.equals(other.vodId);
        }

        @Override
        public int hashCode() {
            return 31 * siteKey.hashCode() + vodId.hashCode();
        }

        @Override
        public String toString() {
            return stableKey();
        }
    }

    static final class Hit {
        final Cms.Site site;
        final Cms.Video video;
        final HitId hitId;

        Hit(Cms.Site site, Cms.Video video) {
            this.site = site;
            this.video = video;
            this.hitId = new HitId(site.key, video.id);
        }

        HitId hitId() {
            return hitId;
        }

        String stableKey() {
            return hitId.stableKey();
        }
    }

    private static final class SourceVideoOrder
            implements SearchVariants.VideoMatch, SearchVariants.VideoRanker {
        public boolean test(Cms.Video video) {
            return isSourceVideo(video);
        }

        public void rank(List<Cms.Video> videos, String siteName) {
            // A plain predicate would trigger the shared pipeline's fallback genre ranking.
        }
    }

    static final SearchVariants.VideoMatch SOURCE_VIDEOS = new SourceVideoOrder();

    static boolean isSourceVideo(Cms.Video video) {
        return video != null
                && video.id != null
                && !video.id.isEmpty()
                && !video.id.startsWith("msearch:")
                && video.title != null
                && !video.title.trim().isEmpty();
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isShortAsciiOnly(String token) {
        if (token == null || token.isEmpty() || token.length() > 2) return false;
        for (int i = 0; i < token.length(); i++) {
            if (!isAsciiWordChar(token.charAt(i))) return false;
        }
        return true;
    }

    private static boolean containsAsciiWholeToken(String normalizedText, String token) {
        if (normalizedText == null || token == null || token.isEmpty()) return false;
        int tLen = token.length();
        int nLen = normalizedText.length();
        int idx = 0;
        while ((idx = normalizedText.indexOf(token, idx)) >= 0) {
            boolean leftOk = idx == 0 || !isAsciiWordChar(normalizedText.charAt(idx - 1));
            boolean rightOk =
                    idx + tLen >= nLen || !isAsciiWordChar(normalizedText.charAt(idx + tLen));
            if (leftOk && rightOk) return true;
            idx += tLen;
        }
        return false;
    }

    private static boolean isCjkChar(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0xF900 && c <= 0xFAFF);
    }

    private static boolean containsCjk(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (isCjkChar(text.charAt(i))) return true;
        }
        return false;
    }

    private static boolean isSubtitleDelimiter(char c) {
        return c == ':' || c == '：' || c == '-' || c == '—' || c == '–' || c == '/' || c == '|'
                || c == '｜' || c == '·';
    }

    private static String stripTitleEdgeNoise(String normalized) {
        if (normalized == null || normalized.isEmpty()) return "";
        String s = normalized.trim();
        for (int pass = 0; pass < 3 && !s.isEmpty(); pass++) {
            String prev = s;
            if (s.length() >= 2) {
                char first = s.charAt(0);
                char last = s.charAt(s.length() - 1);
                if ((first == '《' && last == '》')
                        || (first == '〈' && last == '〉')
                        || (first == '「' && last == '」')
                        || (first == '『' && last == '』')
                        || (first == '【' && last == '】')
                        || (first == '[' && last == ']')
                        || (first == '"' && last == '"')
                        || (first == '“' && last == '”')) {
                    s = s.substring(1, s.length() - 1).trim();
                }
            }
            s = LEADING_CATEGORY_TAG.matcher(s).replaceFirst("").trim();
            if (s.equals(prev)) break;
        }
        return s;
    }

    private static String unwrapOpeningBracket(String text) {
        if (text == null || text.isEmpty()) return "";
        char c = text.charAt(0);
        if (c == '(' || c == '（' || c == '[' || c == '【') {
            return text.substring(1).trim();
        }
        return text;
    }

    private static boolean isValidVariantTail(String rawTail, String keyStrict, String keyCanon) {
        if (rawTail == null || rawTail.isEmpty()) return true;
        char firstRaw = rawTail.charAt(0);
        String trimmed = rawTail.trim();
        if (trimmed.isEmpty()) return true;
        if (isSubtitleDelimiter(firstRaw) || isSubtitleDelimiter(trimmed.charAt(0))) {
            return true;
        }
        String checkTail = unwrapOpeningBracket(trimmed);
        if (!checkTail.isEmpty() && VALID_VARIANT_TAIL.matcher(checkTail).find()) {
            return true;
        }
        if (Character.isWhitespace(firstRaw)) {
            if (containsCjk(keyStrict)) {
                // Accept space + original/foreign alias such as "顶楼 펜트하우스" or "顶楼 Penthouse".
                char firstContent = trimmed.charAt(0);
                if (!isCjkChar(firstContent)) {
                    return true;
                }
            } else if (keyCanon.length() >= 3) {
                // Multi-word ASCII continuation on a clean word boundary (e.g. "Star Wars The Force
                // Awakens").
                return true;
            }
        }
        return false;
    }

    private static boolean segmentMatchesVariant(
            String segment, String segCanon, String keyStrict, String keyCanon) {
        if (segment == null || segment.isEmpty() || keyCanon == null || keyCanon.isEmpty()) {
            return false;
        }
        if (segCanon.equals(keyCanon)) return true;
        if (isShortAsciiOnly(keyCanon)) {
            return containsAsciiWholeToken(segment, keyCanon);
        }
        if (keyStrict != null && !keyStrict.isEmpty() && segment.startsWith(keyStrict)) {
            String rawTail = segment.substring(keyStrict.length());
            if (isValidVariantTail(rawTail, keyStrict, keyCanon)) {
                return true;
            }
        }
        if (segCanon.startsWith(keyCanon)) {
            String canonTail = segCanon.substring(keyCanon.length());
            if (canonTail.isEmpty() || VALID_VARIANT_TAIL.matcher(canonTail).find()) {
                return true;
            }
        }
        // Accept trailing CJK title after a foreign-language prefix (e.g. "펜트하우스 顶楼" / "The
        // Penthouse 顶楼").
        if (keyStrict != null
                && !keyStrict.isEmpty()
                && containsCjk(keyStrict)
                && segment.endsWith(keyStrict)
                && segment.length() > keyStrict.length()) {
            String prefix = segment.substring(0, segment.length() - keyStrict.length());
            char prevChar = prefix.charAt(prefix.length() - 1);
            if ((Character.isWhitespace(prevChar) || isSubtitleDelimiter(prevChar))
                    && !containsCjk(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean candidateMatchesVariant(
            String tStrict,
            String tBare,
            String tCanon,
            String tCleanCanon,
            String keyStrict,
            String keyCanon) {
        if (keyCanon == null || keyCanon.isEmpty()) return false;
        if (tCanon.equals(keyCanon) || tCleanCanon.equals(keyCanon)) return true;
        if (segmentMatchesVariant(tBare, tCleanCanon, keyStrict, keyCanon)) return true;
        if (!tStrict.equals(tBare) && segmentMatchesVariant(tStrict, tCanon, keyStrict, keyCanon)) {
            return true;
        }
        if (tBare.indexOf('/') >= 0 || tBare.indexOf('|') >= 0 || tBare.indexOf('｜') >= 0) {
            for (String part : EXPLICIT_ALIAS_SPLIT.split(tBare)) {
                String pBare = stripTitleEdgeNoise(part);
                if (pBare.isEmpty()) continue;
                String pCanon = SearchVariants.canonicalSearchKey(pBare);
                if (segmentMatchesVariant(pBare, pCanon, keyStrict, keyCanon)) return true;
            }
        }
        return false;
    }

    private static boolean candidateMatchesToken(
            String tStrict, String tBare, String tCanon, String tCleanCanon, String token) {
        if (token == null || token.isEmpty()) return false;
        if (isShortAsciiOnly(token)) {
            return tCanon.equals(token)
                    || tCleanCanon.equals(token)
                    || containsAsciiWholeToken(tStrict, token);
        }
        return tCanon.contains(token) || tCleanCanon.contains(token) || tBare.contains(token);
    }

    /**
     * Query-relevance matcher for global search and all-source search dialogs.
     *
     * <p>Accepts exact titles, modifier-qualified variants (such as {@code 疾风劲草（臻彩）}, {@code
     * 疾风劲草（4K）}, {@code 疾风劲草 2026}), sequel/season equivalents ({@code 2}/{@code II}/{@code
     * 第二季}), explicit subtitles/foreign aliases ({@code 顶楼 펜트하우스}, {@code 顶楼：战争的开始}), and
     * explicit aliases, while rejecting unrelated compound titles ({@code 顶楼的大象无删减版}, {@code
     * 顶楼俱乐部}) and noisy fallback homepage or actor-only items.
     */
    static boolean matchesQuery(String query, Cms.Video video) {
        if (!isSourceVideo(video) || isBlankQuery(query)) return false;
        return queryRelevantMatcher(query).test(video);
    }

    static SearchVariants.VideoMatch queryRelevantMatcher(String query) {
        return new QueryRelevantMatcher(query);
    }

    static boolean isPlaceholderJunkTitle(String title) {
        if (title == null) return true;
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return true;
        return PLACEHOLDER_JUNK_TITLE.matcher(trimmed).find();
    }

    /**
     * Traditional TVBox / 影视仓 / OK影视 search matcher with optional exact-contains mode:
     * <ul>
     *   <li>{@code exactMatch == false} (default): wide recall matching TVBox/OK影视 — retains all
     *       valid spider-returned videos (including partial titles like {@code 庆余 -> 庆余年},
     *       substrings like {@code 地球 -> 流浪地球}, and actor/director searches like {@code 周星驰}),
     *       while filtering out spider error placeholders and ranking exact/prefix/contains hits
     *       strictly ahead of secondary matches.</li>
     *   <li>{@code exactMatch == true} ("精准匹配"): requires normalized title/alias containment of
     *       the query, one of its sequel/season variants, or all multi-word query tokens (with
     *       whole-word guard for 1-2 char ASCII queries).</li>
     * </ul>
     */
    static SearchVariants.VideoMatch tvBoxSearchMatcher(String query, boolean exactMatch) {
        return new TvBoxSearchMatcher(query, exactMatch);
    }

    static boolean matchesTvBoxExact(String query, Cms.Video video) {
        if (!isSourceVideo(video) || isBlankQuery(query)) return false;
        return tvBoxSearchMatcher(query, true).test(video);
    }

    /**
     * Stably prioritizes stronger title relevance buckets in the aggregated "全部" tab so exact
     * and title-containing hits always surface ahead of spiders that ignore keywords and dump
     * homepage items, while preserving source arrival order within the same bucket.
     */
    static List<Hit> rankHitsForAllTab(String query, List<Hit> hits, boolean exactMatch) {
        if (hits == null || hits.size() <= 1 || isBlankQuery(query)) return hits;
        TvBoxSearchMatcher matcher = new TvBoxSearchMatcher(query, exactMatch);
        final int n = hits.size();
        final int[] buckets = new int[n];
        final Integer[] indices = new Integer[n];
        boolean anyDiff = false;
        int firstBucket = 0;
        for (int i = 0; i < n; i++) {
            Hit h = hits.get(i);
            String siteName = h != null && h.site != null ? h.site.name : "";
            int score = h == null ? Integer.MIN_VALUE / 2 : matcher.scoreVideo(h.video, siteName);
            int b;
            if (score >= 460) b = 4; // exact or sequel-variant exact
            else if (score >= 340) b = 3; // prefix match
            else if (score >= 220) b = 2; // contains or multi-token match
            else if (score >= 100) b = 1; // spider-returned (actor/director/foreign alias)
            else b = 0; // comic/short-drama demoted when not requested
            buckets[i] = b;
            indices[i] = Integer.valueOf(i);
            if (i == 0) firstBucket = b;
            else if (b != firstBucket) anyDiff = true;
        }
        if (!anyDiff) return hits;
        Arrays.sort(
                indices,
                (ia, ib) -> {
                    int cmp = Integer.compare(buckets[ib.intValue()], buckets[ia.intValue()]);
                    return cmp != 0 ? cmp : Integer.compare(ia.intValue(), ib.intValue());
                });
        List<Hit> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(hits.get(indices[i].intValue()));
        }
        return out;
    }

    private static final class TvBoxSearchMatcher
            implements SearchVariants.VideoMatch, SearchVariants.VideoRanker {
        private final String qStrict;
        private final String qCanon;
        private final String qCleanCanon;
        private final List<VariantPair> variants;
        private final List<String> tokens;
        private final int nonYearTokenCount;
        private final boolean allowComic;
        private final boolean exactMatch;

        TvBoxSearchMatcher(String query, boolean exactMatch) {
            this.exactMatch = exactMatch;
            this.qStrict = normalizeStrict(query);
            String qBare = stripTitleEdgeNoise(qStrict);
            this.qCanon = SearchVariants.canonicalSearchKey(qStrict);
            String cleanedQuery =
                    normalizeStrict(TvTitleNormalizer.normalizeTitleForBackdrop(qStrict));
            String cleanedBare = stripTitleEdgeNoise(cleanedQuery);
            String cleanKey = SearchVariants.canonicalSearchKey(cleanedBare);
            boolean safeCleanedKey =
                    !cleanKey.isEmpty() && (cleanKey.length() >= 2 || containsCjk(cleanKey));
            this.qCleanCanon = safeCleanedKey ? cleanKey : this.qCanon;
            this.allowComic = SearchVariants.wantsComicOrShortDrama(qStrict);

            Map<String, VariantPair> map = new LinkedHashMap<>();
            addVariant(map, qBare, qCanon);
            if (safeCleanedKey && !qCleanCanon.equals(qCanon)) {
                addVariant(map, cleanedBare, qCleanCanon);
            }
            for (String variant : SearchVariants.sequelVariants(qBare)) {
                String vStrict = stripTitleEdgeNoise(normalizeStrict(variant));
                String vk = SearchVariants.canonicalSearchKey(vStrict);
                addVariant(map, vStrict, vk);
            }
            if (safeCleanedKey && !cleanedBare.isEmpty() && !cleanedBare.equals(qBare)) {
                for (String variant : SearchVariants.sequelVariants(cleanedBare)) {
                    String vStrict = stripTitleEdgeNoise(normalizeStrict(variant));
                    String vk = SearchVariants.canonicalSearchKey(vStrict);
                    addVariant(map, vStrict, vk);
                }
            }
            this.variants = new ArrayList<>(map.values());

            List<String> tokList = new ArrayList<>();
            int nonYear = 0;
            if (!qBare.isEmpty()) {
                for (String rawTok : QUERY_TOKEN_SPLIT.split(qBare)) {
                    String tk = SearchVariants.canonicalSearchKey(rawTok);
                    if (!tk.isEmpty()) {
                        tokList.add(tk);
                        if (!FOUR_DIGIT_YEAR.matcher(tk).matches()) nonYear++;
                    }
                }
            }
            this.tokens = tokList;
            this.nonYearTokenCount = nonYear;
        }

        private static void addVariant(Map<String, VariantPair> map, String strict, String canon) {
            if (canon == null || canon.isEmpty()) return;
            if (!map.containsKey(canon)) {
                map.put(canon, new VariantPair(strict == null ? "" : strict, canon));
            }
        }

        @Override
        public boolean test(Cms.Video video) {
            if (!isSourceVideo(video) || qStrict.isEmpty()) return false;
            if (isPlaceholderJunkTitle(video.title)) return false;
            if (!exactMatch) return true;
            if (matchesExactContainsText(video.title, video.year)) return true;
            if (video.aliases != null && !video.aliases.isEmpty()) {
                for (int i = 0, n = video.aliases.size(); i < n; i++) {
                    if (matchesExactContainsText(video.aliases.get(i), video.year)) return true;
                }
            }
            return false;
        }

        private boolean matchesExactContainsText(String candidate, String explicitYear) {
            if (candidate == null || candidate.trim().isEmpty()) return false;
            String tStrict = normalizeStrict(candidate);
            if (tStrict.isEmpty()) return false;
            String tCanon = SearchVariants.canonicalSearchKey(tStrict);
            String tClean = normalizeStrict(TvTitleNormalizer.normalizeTitleForBackdrop(tStrict));
            String tBare = stripTitleEdgeNoise(tClean);
            if (tBare.isEmpty()) tBare = stripTitleEdgeNoise(tStrict);
            String tCleanCanon = SearchVariants.canonicalSearchKey(tBare);
            if (tCleanCanon.isEmpty()) tCleanCanon = tCanon;

            for (int i = 0, n = variants.size(); i < n; i++) {
                VariantPair vp = variants.get(i);
                if (isShortAsciiOnly(vp.canon)) {
                    if (tCanon.equals(vp.canon)
                            || tCleanCanon.equals(vp.canon)
                            || containsAsciiWholeToken(tStrict, vp.canon)
                            || containsAsciiWholeToken(tBare, vp.canon)) {
                        return true;
                    }
                } else if (tCanon.contains(vp.canon)
                        || tCleanCanon.contains(vp.canon)
                        || (!vp.strict.isEmpty() && tBare.contains(vp.strict))) {
                    return true;
                }
            }
            if (tokens.size() >= 2 && nonYearTokenCount >= 2) {
                String year = TvTitleNormalizer.extractYearFallback(explicitYear, candidate);
                boolean matchedNonYear = false;
                for (int i = 0, n = tokens.size(); i < n; i++) {
                    String tk = tokens.get(i);
                    boolean isYearTok = FOUR_DIGIT_YEAR.matcher(tk).matches();
                    if (candidateMatchesToken(tStrict, tBare, tCanon, tCleanCanon, tk)) {
                        if (!isYearTok) matchedNonYear = true;
                        continue;
                    }
                    if (isYearTok && tk.equals(year)) {
                        continue;
                    }
                    return false;
                }
                return matchedNonYear;
            }
            return false;
        }

        private int scoreCandidateText(String candidate, String explicitYear) {
            if (candidate == null || candidate.trim().isEmpty()) return 0;
            String tStrict = normalizeStrict(candidate);
            if (tStrict.isEmpty()) return 0;
            String tCanon = SearchVariants.canonicalSearchKey(tStrict);
            String tClean = normalizeStrict(TvTitleNormalizer.normalizeTitleForBackdrop(tStrict));
            String tBare = stripTitleEdgeNoise(tClean);
            if (tBare.isEmpty()) tBare = stripTitleEdgeNoise(tStrict);
            String tCleanCanon = SearchVariants.canonicalSearchKey(tBare);
            if (tCleanCanon.isEmpty()) tCleanCanon = tCanon;

            if ((!qCanon.isEmpty() && tCanon.equals(qCanon))
                    || (!qCleanCanon.isEmpty() && tCleanCanon.equals(qCleanCanon))) {
                return 500;
            }
            for (int i = 0, n = variants.size(); i < n; i++) {
                String vk = variants.get(i).canon;
                if (tCanon.equals(vk) || tCleanCanon.equals(vk)) return 460;
            }
            if (!qCanon.isEmpty()
                    && (tCleanCanon.startsWith(qCanon) || tCanon.startsWith(qCanon))) {
                return 360;
            }
            if (!qCleanCanon.isEmpty()
                    && (tCleanCanon.startsWith(qCleanCanon) || tCanon.startsWith(qCleanCanon))) {
                return 350;
            }
            for (int i = 0, n = variants.size(); i < n; i++) {
                VariantPair vp = variants.get(i);
                if (isShortAsciiOnly(vp.canon)) {
                    if (containsAsciiWholeToken(tStrict, vp.canon)
                            || containsAsciiWholeToken(tBare, vp.canon)) {
                        return 280;
                    }
                } else if (tCanon.contains(vp.canon)
                        || tCleanCanon.contains(vp.canon)
                        || (!vp.strict.isEmpty() && tBare.contains(vp.strict))) {
                    return 280;
                }
            }
            if (tokens.size() >= 2 && nonYearTokenCount >= 2) {
                String year = TvTitleNormalizer.extractYearFallback(explicitYear, candidate);
                boolean allOk = true;
                boolean matchedNonYear = false;
                for (int i = 0, n = tokens.size(); i < n; i++) {
                    String tk = tokens.get(i);
                    boolean isYearTok = FOUR_DIGIT_YEAR.matcher(tk).matches();
                    if (candidateMatchesToken(tStrict, tBare, tCanon, tCleanCanon, tk)) {
                        if (!isYearTok) matchedNonYear = true;
                    } else if (!(isYearTok && tk.equals(year))) {
                        allOk = false;
                        break;
                    }
                }
                if (allOk && matchedNonYear) return 220;
            }
            return 100;
        }

        int scoreVideo(Cms.Video v, String siteName) {
            if (v == null) return Integer.MIN_VALUE / 2;
            int score = scoreCandidateText(v.title, v.year);
            if (v.aliases != null && !v.aliases.isEmpty()) {
                for (int i = 0, n = v.aliases.size(); i < n; i++) {
                    score = Math.max(score, scoreCandidateText(v.aliases.get(i), v.year));
                }
            }
            if (!allowComic && SearchVariants.isComicOrShortDrama(v, siteName)) {
                score -= 600;
            }
            return score;
        }

        @Override
        public void rank(List<Cms.Video> videos, String siteName) {
            if (videos == null || videos.size() <= 1) return;
            final int n = videos.size();
            final List<Cms.Video> copy = new ArrayList<>(videos);
            final int[] scores = new int[n];
            final Integer[] indices = new Integer[n];
            for (int i = 0; i < n; i++) {
                scores[i] = scoreVideo(copy.get(i), siteName);
                indices[i] = Integer.valueOf(i);
            }
            Arrays.sort(
                    indices,
                    (ia, ib) -> {
                        int cmp = Integer.compare(scores[ib.intValue()], scores[ia.intValue()]);
                        return cmp != 0 ? cmp : Integer.compare(ia.intValue(), ib.intValue());
                    });
            for (int i = 0; i < n; i++) {
                videos.set(i, copy.get(indices[i].intValue()));
            }
        }
    }

    private static final class VariantPair {
        final String strict;
        final String canon;

        VariantPair(String strict, String canon) {
            this.strict = strict;
            this.canon = canon;
        }
    }

    private static final class QueryRelevantMatcher
            implements SearchVariants.VideoMatch, SearchVariants.VideoRanker {
        private final String qStrict;
        private final String qCanon;
        private final String qCleanCanon;
        private final List<VariantPair> variants;
        private final List<String> tokens;
        private final int nonYearTokenCount;
        private final boolean allowComic;

        QueryRelevantMatcher(String query) {
            this.qStrict = normalizeStrict(query);
            String qBare = stripTitleEdgeNoise(qStrict);
            this.qCanon = SearchVariants.canonicalSearchKey(qStrict);
            String cleanedQuery =
                    normalizeStrict(TvTitleNormalizer.normalizeTitleForBackdrop(qStrict));
            String cleanedBare = stripTitleEdgeNoise(cleanedQuery);
            String cleanKey = SearchVariants.canonicalSearchKey(cleanedBare);
            this.qCleanCanon = cleanKey.isEmpty() ? this.qCanon : cleanKey;
            this.allowComic = SearchVariants.wantsComicOrShortDrama(qStrict);

            Map<String, VariantPair> map = new java.util.LinkedHashMap<>();
            addVariant(map, qBare, qCanon);
            if (qCleanCanon.length() >= 2 && !qCleanCanon.equals(qCanon)) {
                addVariant(map, cleanedBare, qCleanCanon);
            }
            for (String variant : SearchVariants.sequelVariants(qBare)) {
                String vStrict = stripTitleEdgeNoise(normalizeStrict(variant));
                String vk = SearchVariants.canonicalSearchKey(vStrict);
                addVariant(map, vStrict, vk);
            }
            if (!cleanedBare.isEmpty() && !cleanedBare.equals(qBare)) {
                for (String variant : SearchVariants.sequelVariants(cleanedBare)) {
                    String vStrict = stripTitleEdgeNoise(normalizeStrict(variant));
                    String vk = SearchVariants.canonicalSearchKey(vStrict);
                    addVariant(map, vStrict, vk);
                }
            }
            this.variants = new ArrayList<>(map.values());

            List<String> tokList = new ArrayList<>();
            int nonYear = 0;
            if (!qBare.isEmpty()) {
                for (String rawTok : QUERY_TOKEN_SPLIT.split(qBare)) {
                    String tk = SearchVariants.canonicalSearchKey(rawTok);
                    if (!tk.isEmpty()) {
                        tokList.add(tk);
                        if (!FOUR_DIGIT_YEAR.matcher(tk).matches()) nonYear++;
                    }
                }
            }
            this.tokens = tokList;
            this.nonYearTokenCount = nonYear;
        }

        private static void addVariant(Map<String, VariantPair> map, String strict, String canon) {
            if (canon == null || canon.isEmpty()) return;
            if (!map.containsKey(canon)) {
                map.put(canon, new VariantPair(strict == null ? "" : strict, canon));
            }
        }

        @Override
        public boolean test(Cms.Video video) {
            if (!isSourceVideo(video) || qStrict.isEmpty()) return false;
            if (matchesCandidateText(video.title, video.year)) return true;
            if (video.aliases != null && !video.aliases.isEmpty()) {
                for (int i = 0, n = video.aliases.size(); i < n; i++) {
                    if (matchesCandidateText(video.aliases.get(i), video.year)) return true;
                }
            }
            return false;
        }

        private boolean matchesCandidateText(String candidate, String explicitYear) {
            if (candidate == null || candidate.trim().isEmpty()) return false;
            String tStrict = normalizeStrict(candidate);
            if (tStrict.isEmpty()) return false;
            String tCanon = SearchVariants.canonicalSearchKey(tStrict);
            String tClean = normalizeStrict(TvTitleNormalizer.normalizeTitleForBackdrop(tStrict));
            String tBare = stripTitleEdgeNoise(tClean);
            if (tBare.isEmpty()) tBare = stripTitleEdgeNoise(tStrict);
            String tCleanCanon = SearchVariants.canonicalSearchKey(tBare);
            if (tCleanCanon.isEmpty()) tCleanCanon = tCanon;

            for (int i = 0, n = variants.size(); i < n; i++) {
                VariantPair vp = variants.get(i);
                if (candidateMatchesVariant(
                        tStrict, tBare, tCanon, tCleanCanon, vp.strict, vp.canon)) {
                    return true;
                }
            }
            if (tokens.size() >= 2 && nonYearTokenCount >= 2) {
                String year = TvTitleNormalizer.extractYearFallback(explicitYear, candidate);
                boolean matchedNonYear = false;
                for (int i = 0, n = tokens.size(); i < n; i++) {
                    String tk = tokens.get(i);
                    boolean isYearTok = FOUR_DIGIT_YEAR.matcher(tk).matches();
                    if (candidateMatchesToken(tStrict, tBare, tCanon, tCleanCanon, tk)) {
                        if (!isYearTok) matchedNonYear = true;
                        continue;
                    }
                    if (isYearTok && tk.equals(year)) {
                        continue;
                    }
                    return false;
                }
                return matchedNonYear;
            }
            return false;
        }

        private int scoreCandidateText(String candidate) {
            if (candidate == null || candidate.trim().isEmpty()) return 0;
            String tStrict = normalizeStrict(candidate);
            if (tStrict.isEmpty()) return 0;
            String tCanon = SearchVariants.canonicalSearchKey(tStrict);
            String tClean = normalizeStrict(TvTitleNormalizer.normalizeTitleForBackdrop(tStrict));
            String tBare = stripTitleEdgeNoise(tClean);
            if (tBare.isEmpty()) tBare = stripTitleEdgeNoise(tStrict);
            String tCleanCanon = SearchVariants.canonicalSearchKey(tBare);
            if (tCleanCanon.isEmpty()) tCleanCanon = tCanon;

            if (tCanon.equals(qCanon) || tCleanCanon.equals(qCleanCanon)) return 400;
            for (int i = 0, n = variants.size(); i < n; i++) {
                String vk = variants.get(i).canon;
                if (tCanon.equals(vk) || tCleanCanon.equals(vk)) return 380;
            }
            if (!qCanon.isEmpty()
                    && (tCleanCanon.startsWith(qCanon) || tCanon.startsWith(qCanon))) {
                return 260;
            }
            if (!qCleanCanon.isEmpty()
                    && (tCleanCanon.startsWith(qCleanCanon) || tCanon.startsWith(qCleanCanon))) {
                return 250;
            }
            for (int i = 0, n = variants.size(); i < n; i++) {
                VariantPair vp = variants.get(i);
                if (candidateMatchesVariant(
                        tStrict, tBare, tCanon, tCleanCanon, vp.strict, vp.canon)) {
                    return 140;
                }
            }
            return 100;
        }

        private int scoreVideo(Cms.Video v, String siteName) {
            if (v == null) return Integer.MIN_VALUE / 2;
            int score = scoreCandidateText(v.title);
            if (v.aliases != null && !v.aliases.isEmpty()) {
                for (int i = 0, n = v.aliases.size(); i < n; i++) {
                    score = Math.max(score, scoreCandidateText(v.aliases.get(i)));
                }
            }
            if (!allowComic && SearchVariants.isComicOrShortDrama(v, siteName)) {
                score -= 600;
            }
            return score;
        }

        @Override
        public void rank(List<Cms.Video> videos, String siteName) {
            if (videos == null || videos.size() <= 1) return;
            final int n = videos.size();
            final List<Cms.Video> copy = new ArrayList<>(videos);
            final int[] scores = new int[n];
            final Integer[] indices = new Integer[n];
            for (int i = 0; i < n; i++) {
                scores[i] = scoreVideo(copy.get(i), siteName);
                indices[i] = Integer.valueOf(i);
            }
            Arrays.sort(
                    indices,
                    (ia, ib) -> Integer.compare(scores[ib.intValue()], scores[ia.intValue()]));
            for (int i = 0; i < n; i++) {
                videos.set(i, copy.get(indices[i].intValue()));
            }
        }
    }

    /** Keep source arrival order and the order supplied by each site, including same-title editions. */
    static List<Hit> sourceHits(
            Iterable<GlobalSearchScreen.SourceResult> sources, String activeFilter) {
        List<Hit> hits = new ArrayList<>();
        LinkedHashSet<HitId> seen = new LinkedHashSet<>();
        for (GlobalSearchScreen.SourceResult group : sources) {
            if (group == null || group.site == null || group.videos == null) continue;
            if (activeFilter != null
                    && !activeFilter.isEmpty()
                    && !activeFilter.equals(group.site.key)) continue;
            for (Cms.Video video : group.videos) {
                if (!isSourceVideo(video)) continue;
                Hit hit = new Hit(group.site, video);
                if (seen.add(hit.hitId)) hits.add(hit);
            }
        }
        return hits;
    }
}
