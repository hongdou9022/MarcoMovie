package com.pilipala.marcomovie;

import java.io.*;
import java.util.*;

/** Local phonetic matching over real learned titles plus a licensed phrase dictionary. */
public final class PhoneticSearchIndex {
    private static volatile PhoneticSearchIndex activeShared;

    static void setActiveShared(PhoneticSearchIndex index) {
        if (index != null) activeShared = index;
    }

    static PhoneticSearchIndex activeShared() {
        return activeShared;
    }

    static final class Entry {
        String text, full, initials;
        int weight;

        Entry(String t, String p, int w) {
            text = t;
            full = p.replace(" ", "");
            StringBuilder initials = new StringBuilder();
            for (int i = 0; i < p.length(); i++) {
                if (p.charAt(i) != ' ' && (i == 0 || p.charAt(i - 1) == ' '))
                    initials.append(p.charAt(i));
            }
            this.initials = initials.toString();
            weight = w;
        }
    }

    static final class Path {
        String text;
        double score;

        Path(String t, double s) {
            text = t;
            score = s;
        }
    }

    static final class Token {
        final List<String> readings;
        final boolean clauseStart;

        Token(List<String> readings, boolean clauseStart) {
            this.readings = readings;
            this.clauseStart = clauseStart;
        }
    }

    private static final int BIT_FULL = 1;
    private static final int BIT_INIT = 2;
    private static final int BIT_MIXED = 4;

    private static final String[][] POLYPHONIC_OVERRIDES = {
        {"长", "chang", "zhang"},
        {"传", "zhuan", "chuan"},
        {"重", "chong", "zhong"},
        {"行", "xing", "hang"},
        {"乐", "le", "yue"},
        {"藏", "cang", "zang"},
        {"调", "tiao", "diao"},
        {"朝", "chao", "zhao"},
        {"宿", "su", "xiu"},
        {"弹", "dan", "tan"},
        {"强", "qiang", "jiang"},
        {"降", "jiang", "xiang"},
        {"觉", "jue", "jiao"},
        {"角", "jiao", "jue"},
        {"恶", "e", "wu"},
        {"还", "huan", "hai"},
        {"都", "dou", "du"},
        {"系", "xi", "ji"},
        {"单", "dan", "shan"},
        {"解", "jie", "xie"},
        {"曾", "ceng", "zeng"},
        {"叶", "ye", "xie"},
        {"率", "lv", "shuai"},
        {"省", "sheng", "xing"},
        {"盛", "sheng", "cheng"},
        {"秘", "mi", "bi"},
        {"阿", "a", "e"},
        {"卡", "ka", "qia"},
        {"壳", "ke", "qiao"},
        {"血", "xue", "xie"},
        {"薄", "bo", "bao"},
        {"露", "lu", "lou"},
        {"模", "mo", "mu"},
        {"折", "zhe", "she"},
        {"番", "fan", "pan"},
        {"巷", "xiang", "hang"},
        {"给", "gei", "ji"},
        {"劲", "jin", "jing"},
        {"蔓", "man", "wan"},
        {"弄", "nong", "long"},
        {"曝", "pu", "bao"},
        {"圈", "quan", "juan"},
        {"刹", "sha", "cha"},
        {"什", "shen", "shi"},
        {"似", "si", "shi"},
        {"吓", "xia", "he"},
        {"削", "xiao", "xue"},
        {"钥", "yao", "yue"},
        {"扎", "zha", "za"},
        {"粘", "zhan", "nian"},
        {"属", "shu", "zhu"},
        {"哪", "ne", "na"},
    };

    private static final int MAX_INITIALS_VARIANTS = 16;

    /**
     * Compact prebuilt inverted index over titles and aliases so {@link #suggestTitles} and {@link
     * #expand} never linearly scan the full title dictionary on keystrokes.
     */
    private static final class TitleBucketIndex {
        final Map<String, List<String>> exactInitials = new HashMap<>();
        final Map<String, List<String>> prefixInitials = new HashMap<>();
        final Map<String, List<String>> clauseInitials = new HashMap<>();
        final Map<Character, List<String>> firstChar = new HashMap<>();
        final Map<String, List<String>> interiorInitials = new HashMap<>();
        final Map<Character, List<String>> cjkChar = new HashMap<>();

        void clear() {
            exactInitials.clear();
            prefixInitials.clear();
            clauseInitials.clear();
            firstChar.clear();
            interiorInitials.clear();
            cjkChar.clear();
        }

        boolean isEmpty() {
            return firstChar.isEmpty() && exactInitials.isEmpty() && cjkChar.isEmpty();
        }

        private static <K> void addTo(Map<K, List<String>> map, K key, String value) {
            List<String> list = map.get(key);
            if (list == null) {
                list = new ArrayList<>(4);
                map.put(key, list);
                list.add(value);
                return;
            }
            if (!list.isEmpty() && list.get(list.size() - 1).equals(value)) return;
            if (!list.contains(value)) list.add(value);
        }

        void index(String key, Token[] tokens) {
            if (key == null || key.isEmpty()) return;
            String literal = normalize(key);
            if (!literal.isEmpty()) {
                addTo(firstChar, literal.charAt(0), key);
            }
            for (int i = 0; i < key.length(); i++) {
                char c = key.charAt(i);
                if (c >= '\u3400' && c <= '\u9fff') {
                    addTo(cjkChar, c, key);
                }
            }
            if (tokens == null || tokens.length == 0) return;

            for (String py : tokens[0].readings) {
                if (!py.isEmpty()) addTo(firstChar, py.charAt(0), key);
            }

            List<String> fullInitials = collectInitialsVariants(tokens, 0, tokens.length);
            for (String init : fullInitials) {
                if (init.isEmpty()) continue;
                addTo(exactInitials, init, key);
                int maxPrefix = Math.min(4, init.length());
                for (int len = 1; len <= maxPrefix; len++) {
                    addTo(prefixInitials, init.substring(0, len), key);
                }
                if (init.length() >= 4) {
                    for (int off = 1; off + 3 <= init.length(); off++) {
                        addTo(interiorInitials, init.substring(off, off + 3), key);
                    }
                }
            }

            for (int s = 1; s < tokens.length; s++) {
                if (!tokens[s].clauseStart) continue;
                int end = s + 1;
                while (end < tokens.length && !tokens[end].clauseStart) end++;
                List<String> clauseInits = collectInitialsVariants(tokens, s, end);
                for (String cInit : clauseInits) {
                    if (cInit.isEmpty()) continue;
                    addTo(clauseInitials, cInit, key);
                    int maxP = Math.min(3, cInit.length());
                    for (int len = 1; len <= maxP; len++) {
                        addTo(clauseInitials, cInit.substring(0, len), key);
                    }
                }
            }
        }

        void collectCandidates(String q, boolean allowInterior, LinkedHashSet<String> out) {
            if (q == null || q.isEmpty() || isEmpty()) return;
            int len = q.length();
            List<String> exact = exactInitials.get(q);
            if (exact != null) out.addAll(exact);

            String pKey = len <= 4 ? q : q.substring(0, 4);
            List<String> prefix = prefixInitials.get(pKey);
            if (prefix != null) out.addAll(prefix);
            if (len >= 3) {
                // Also pull the 2-char initials bucket (avg ~3 titles) so mixed queries like
                // "lldiqiu" (2 leading initials + full pinyin tail) never miss their candidate.
                List<String> p2 = prefixInitials.get(q.substring(0, 2));
                if (p2 != null) out.addAll(p2);
            }

            List<String> cExact = clauseInitials.get(q);
            if (cExact != null) out.addAll(cExact);
            String cKey = len <= 3 ? q : q.substring(0, 3);
            List<String> cPrefix = clauseInitials.get(cKey);
            if (cPrefix != null) out.addAll(cPrefix);

            if (allowInterior && len >= 3) {
                List<String> interior = interiorInitials.get(q.substring(0, 3));
                if (interior != null) out.addAll(interior);
            }

            char first = q.charAt(0);
            if (first >= '\u3400' && first <= '\u9fff') {
                List<String> cjk = cjkChar.get(first);
                if (cjk != null) out.addAll(cjk);
            } else {
                // Full-pinyin / mixed pinyin+initials (e.g. "qingyn") or literal ASCII prefix
                // may have more query chars than title initials; narrow by first letter only when
                // the query can be a full/mixed pinyin sequence or literal prefix.
                List<String> byFirst = firstChar.get(first);
                if (byFirst != null) {
                    if (len <= 2 || !isPureInitialsBucketSufficient(q, out)) {
                        out.addAll(byFirst);
                    }
                }
            }
        }

        /**
         * Avoid pulling the entire first-letter bucket on 3+ char pure-initials queries that cannot
         * be full-pinyin syllables (e.g. {@code ttnkh}, {@code xskdjs}, {@code lldq}) unless they
         * start with a plausible multi-letter pinyin syllable (vowel in index 1..2 or zh/ch/sh).
         */
        private static boolean isPureInitialsBucketSufficient(String q, Set<String> out) {
            if (q.length() < 3) return false;
            char c0 = q.charAt(0);
            char c1 = q.charAt(1);
            // If the second char is a vowel or h after z/c/s, query could be full/mixed pinyin
            // (e.g. "qingyn", "zhuan", "aile") so we must inspect firstChar candidates.
            if (isVowel(c1)) return false;
            if (c1 == 'h' && (c0 == 'z' || c0 == 'c' || c0 == 's')) {
                if (q.length() >= 3 && isVowel(q.charAt(2))) return false;
            }
            // If query starts with a vowel (e.g. "an", "er", "ou"), it could be a full syllable.
            if (isVowel(c0)) return false;
            return !out.isEmpty();
        }

        private static boolean isVowel(char c) {
            return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'v';
        }
    }

    private static List<String> collectInitialsVariants(Token[] tokens, int start, int end) {
        if (tokens == null || start >= end) return Collections.emptyList();
        List<StringBuilder> builders = new ArrayList<>(2);
        builders.add(new StringBuilder(end - start));
        for (int i = start; i < end; i++) {
            List<String> reads = tokens[i].readings;
            if (reads == null || reads.isEmpty()) continue;
            char first = 0;
            char[] distinct = null;
            int distinctCount = 0;
            for (int r = 0, rn = reads.size(); r < rn; r++) {
                String py = reads.get(r);
                if (py == null || py.isEmpty()) continue;
                char ch = py.charAt(0);
                if (distinctCount == 0) {
                    first = ch;
                    distinctCount = 1;
                } else if (distinctCount == 1) {
                    if (ch != first) {
                        distinct = new char[Math.min(4, rn)];
                        distinct[0] = first;
                        distinct[1] = ch;
                        distinctCount = 2;
                    }
                } else {
                    boolean seen = false;
                    for (int k = 0; k < distinctCount; k++) {
                        if (distinct[k] == ch) {
                            seen = true;
                            break;
                        }
                    }
                    if (!seen && distinctCount < distinct.length) {
                        distinct[distinctCount++] = ch;
                    }
                }
            }
            if (distinctCount == 0) continue;
            if (distinctCount == 1) {
                for (int b = 0, bn = builders.size(); b < bn; b++) {
                    builders.get(b).append(first);
                }
            } else {
                List<StringBuilder> expanded =
                        new ArrayList<>(
                                Math.min(MAX_INITIALS_VARIANTS, builders.size() * distinctCount));
                for (int b = 0, bn = builders.size(); b < bn; b++) {
                    String prefix = builders.get(b).toString();
                    for (int d = 0; d < distinctCount; d++) {
                        if (expanded.size() >= MAX_INITIALS_VARIANTS) break;
                        StringBuilder sb = new StringBuilder(end - start);
                        sb.append(prefix).append(distinct[d]);
                        expanded.add(sb);
                    }
                    if (expanded.size() >= MAX_INITIALS_VARIANTS) break;
                }
                builders = expanded;
            }
        }
        List<String> out = new ArrayList<>(builders.size());
        for (StringBuilder sb : builders) {
            if (sb.length() > 0) out.add(sb.toString());
        }
        return out;
    }

    final Map<Integer, List<String>> readings = new HashMap<>();
    final Map<Character, List<Entry>> words = new HashMap<>();
    final List<Entry> entries = new ArrayList<>();
    final LinkedHashMap<String, Token[]> titles = new LinkedHashMap<>();
    final LinkedHashMap<String, Token[]> hotTitles = new LinkedHashMap<>();
    private final LinkedHashMap<String, Token[]> dictionaryTitles = new LinkedHashMap<>();
    private final LinkedHashMap<String, Integer> dictionaryOrder = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> dictionaryAliases = new LinkedHashMap<>();
    private final LinkedHashMap<String, Token[]> dictionaryAliasTokens = new LinkedHashMap<>();
    private TitleBucketIndex dictIndex = new TitleBucketIndex();
    private final TitleBucketIndex dynamicIndex = new TitleBucketIndex();
    private final TitleBucketIndex hotIndex = new TitleBucketIndex();
    private final LinkedHashMap<String, Integer> hotOrder = new LinkedHashMap<>();
    private int lastScoredCandidates = 0;
    final List<String> preferred = new ArrayList<>();
    private boolean learningAllowed = true;

    /** Copy an assets-only dictionary; learned titles never cross Activity/space sessions. */
    public synchronized PhoneticSearchIndex newSession(boolean publicSpace) {
        PhoneticSearchIndex session = new PhoneticSearchIndex();
        session.readings.putAll(readings);
        session.words.putAll(words);
        session.entries.addAll(entries);
        session.dictionaryTitles.putAll(dictionaryTitles);
        session.dictionaryOrder.putAll(dictionaryOrder);
        session.dictionaryAliases.putAll(dictionaryAliases);
        session.dictionaryAliasTokens.putAll(dictionaryAliasTokens);
        session.dictIndex = this.dictIndex;
        session.titles.putAll(dictionaryTitles);
        session.learningAllowed = publicSpace;
        return session;
    }

    public synchronized int dictionaryTitleCount() {
        return dictionaryTitles.size();
    }

    public synchronized int dictionaryAliasCount() {
        return dictionaryAliases.size();
    }

    public synchronized int lastScoredCandidateCount() {
        return lastScoredCandidates;
    }

    private PhoneticSearchIndex() {}

    static final class PreparedTitles {
        private final Map<String, Token[]> values = new LinkedHashMap<>();
    }

    private static final java.util.regex.Pattern JUNK_LEARNED_TITLE =
            java.util.regex.Pattern.compile(
                    "(?:的搜索有\\d+条|共\\d+条|搜索结果|暂无.*资源|没有找到|未找到相关|剧集更新|请更换关键词|点击查看更多)");

    static boolean isValidLearnedTitle(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        if (t.isEmpty() || t.length() > 100) return false;
        if (JUNK_LEARNED_TITLE.matcher(t).find()) return false;
        return true;
    }

    static String suggestionDedupeKey(String title) {
        if (title == null) return "";
        String t = title.trim();
        while (t.length() >= 2
                && ((t.startsWith("《") && t.endsWith("》"))
                        || (t.startsWith("【") && t.endsWith("】"))
                        || (t.startsWith("[") && t.endsWith("]")))) {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** Compute pronunciations on the worker without changing any visible/session state. */
    PreparedTitles prepareTitles(Collection<String> pending) {
        PreparedTitles result = new PreparedTitles();
        if (!learningAllowed) return result;
        for (String raw : pending) {
            if (!isValidLearnedTitle(raw)) continue;
            String title = raw.trim();
            result.values.put(title, tokenizeTitle(title));
            if (result.values.size() >= 400) break;
        }
        return result;
    }

    /** Caller validates its space on the UI thread; only bounded map updates happen here. */
    synchronized void learnPrepared(PreparedTitles prepared) {
        if (!learningAllowed) return;
        for (Map.Entry<String, Token[]> entry : prepared.values.entrySet()) {
            String key = entry.getKey();
            Token[] tokens = entry.getValue();
            if (!titles.containsKey(key)) {
                titles.put(key, tokens);
                if (!dictionaryTitles.containsKey(key)) {
                    dynamicIndex.index(key, tokens);
                }
            }
        }
        trimLearnedTitles();
    }

    private void trimLearnedTitles() {
        int maxSize = Math.max(2000, dictionaryTitles.size() + 400);
        if (titles.size() <= maxSize) return;
        boolean evicted = false;
        Iterator<String> keys = titles.keySet().iterator();
        while (titles.size() > maxSize && keys.hasNext()) {
            if (!dictionaryTitles.containsKey(keys.next())) {
                keys.remove();
                evicted = true;
            }
        }
        if (evicted) {
            rebuildDynamicIndex();
        }
    }

    private void rebuildDynamicIndex() {
        dynamicIndex.clear();
        for (Map.Entry<String, Token[]> entry : titles.entrySet()) {
            if (!dictionaryTitles.containsKey(entry.getKey())) {
                dynamicIndex.index(entry.getKey(), entry.getValue());
            }
        }
    }

    public PhoneticSearchIndex(InputStream characters, InputStream phrases) throws IOException {
        this(characters, phrases, null);
    }

    public PhoneticSearchIndex(
            InputStream characters, InputStream phrases, InputStream titlePhrases)
            throws IOException {
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(characters, "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int split = line.indexOf('\t');
                if (split < 0 || line.startsWith("#")) continue;
                String py = line.substring(0, split), chars = line.substring(split + 1);
                for (int i = 0; i < chars.length(); ) {
                    int cp = chars.codePointAt(i);
                    List<String> p = readings.get(cp);
                    if (p == null) {
                        p = new ArrayList<>();
                        readings.put(cp, p);
                    }
                    if (!p.contains(py)) p.add(py);
                    i += Character.charCount(cp);
                }
            }
        }
        Map<Integer, Integer> singleCharMaxWeight = new HashMap<>();
        List<Entry> singleCharEntries = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(phrases, "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#")) continue;
                int first = line.indexOf('\t');
                if (first <= 0) continue;
                int second = line.indexOf('\t', first + 1);
                if (second < 0) continue;
                int end = line.indexOf('\t', second + 1);
                try {
                    int weight =
                            Integer.parseInt(
                                    line.substring(second + 1, end < 0 ? line.length() : end));
                    String pronunciation = line.substring(first + 1, second);
                    Entry e = new Entry(line.substring(0, first), pronunciation, weight);
                    if (e.full.isEmpty() || e.text.length() > 12) continue;
                    int cpCount = e.text.codePointCount(0, e.text.length());
                    if (cpCount == 1) {
                        int cp = e.text.codePointAt(0);
                        Integer prevMax = singleCharMaxWeight.get(cp);
                        if (prevMax == null || e.weight > prevMax.intValue()) {
                            singleCharMaxWeight.put(cp, e.weight);
                        }
                        singleCharEntries.add(e);
                    } else if (e.weight >= 50) {
                        // This loop runs for tens of thousands of phrases on older TVs.
                        // Avoid regex compilation, split arrays and normalization per syllable.
                        if (e.initials.length() == cpCount) {
                            int offset = 0;
                            for (int start = 0; start < pronunciation.length(); ) {
                                if (pronunciation.charAt(start) == ' ') {
                                    start++;
                                    continue;
                                }
                                int stop = pronunciation.indexOf(' ', start);
                                if (stop < 0) stop = pronunciation.length();
                                int cp = e.text.codePointAt(offset);
                                offset += Character.charCount(cp);
                                String sy = pronunciation.substring(start, stop);
                                if (!isSyllable(sy)) sy = normalize(sy);
                                if (isSyllable(sy)) addReading(cp, sy);
                                start = stop + 1;
                            }
                        }
                    }
                    entries.add(e);
                    char firstChar = e.full.charAt(0);
                    List<Entry> wList = words.get(firstChar);
                    if (wList == null) {
                        wList = new ArrayList<>();
                        words.put(firstChar, wList);
                    }
                    wList.add(e);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        // Only merge single-character phrase readings that are either the character's first known
        // reading or a genuinely common modern pronunciation (>= 100 and >= 2% of its primary
        // frequency). This blocks archaic/dialect single-char readings (e.g. 戏=hu, 红=gong,
        // 轧=ga, 见=xian, 说=yue) from hijacking initials queries like "gh" -> 轧戏/红海行动.
        for (Entry e : singleCharEntries) {
            int cp = e.text.codePointAt(0);
            if (!readings.containsKey(cp)) {
                addReading(cp, e.full);
            } else {
                Integer maxObj = singleCharMaxWeight.get(cp);
                int maxW = maxObj == null ? 0 : maxObj.intValue();
                if (e.weight >= 100 && (long) e.weight * 50L >= (long) maxW) {
                    addReading(cp, e.full);
                }
            }
        }
        applyPolyphonicOverrides();
        Collections.sort(entries, (a, b) -> Integer.compare(b.weight, a.weight));
        if (titlePhrases != null)
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(titlePhrases, "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    String[] parts = line.split("\t");
                    String canonical = parts[0].trim();
                    if (!isValidLearnedTitle(canonical)) continue;
                    if (!dictionaryTitles.containsKey(canonical)) {
                        Token[] tokens = tokenizeTitle(canonical);
                        int orderIdx = dictionaryTitles.size();
                        dictionaryTitles.put(canonical, tokens);
                        dictionaryOrder.put(canonical, orderIdx);
                        titles.put(canonical, tokens);
                        dictIndex.index(canonical, tokens);
                    }
                    for (int i = 1; i < parts.length; i++) {
                        String alias = parts[i].trim();
                        if (!isValidLearnedTitle(alias)
                                || alias.equals(canonical)
                                || dictionaryTitles.containsKey(alias)
                                || dictionaryAliases.containsKey(alias)) {
                            continue;
                        }
                        Token[] aliasTokens = tokenizeTitle(alias);
                        dictionaryAliases.put(alias, canonical);
                        dictionaryAliasTokens.put(alias, aliasTokens);
                        dictIndex.index(alias, aliasTokens);
                    }
                }
            }
    }

    private static boolean isSyllable(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 'a' || c > 'z') return false;
        }
        return !text.isEmpty();
    }

    private void addReading(int cp, String py) {
        if (py == null || py.isEmpty()) return;
        List<String> p = readings.get(cp);
        if (p == null) {
            p = new ArrayList<>();
            readings.put(cp, p);
        }
        if (!p.contains(py)) p.add(py);
    }

    private void applyPolyphonicOverrides() {
        for (String[] row : POLYPHONIC_OVERRIDES) {
            if (row.length < 2) continue;
            int cp = row[0].codePointAt(0);
            for (int i = 1; i < row.length; i++) {
                addReading(cp, row[i]);
            }
        }
    }

    public synchronized void learn(String title) {
        if (!learningAllowed || !isValidLearnedTitle(title)) return;
        String clean = title.trim();
        if (titles.containsKey(clean)) return;
        Token[] tokens = tokenizeTitle(clean);
        titles.put(clean, tokens);
        if (!dictionaryTitles.containsKey(clean)) {
            dynamicIndex.index(clean, tokens);
        }
        trimLearnedTitles();
    }

    /** A ranked snapshot, not an append-only list. Reuse tokens on cache refresh. */
    public synchronized void learnHotTitles(Collection<String> incoming) {
        if (!learningAllowed || incoming == null || incoming.isEmpty()) return;
        LinkedHashMap<String, Token[]> next = new LinkedHashMap<>();
        for (String raw : incoming) {
            if (!isValidLearnedTitle(raw)) continue;
            String title = raw.trim();
            if (title.length() > 60 || next.containsKey(title)) continue;
            Token[] existing = hotTitles.get(title);
            if (existing == null) existing = titles.get(title);
            next.put(title, existing == null ? tokenizeTitle(title) : existing);
            if (next.size() >= 400) break;
        }
        hotTitles.clear();
        hotTitles.putAll(next);
        hotOrder.clear();
        hotIndex.clear();
        int idx = 0;
        for (Map.Entry<String, Token[]> entry : hotTitles.entrySet()) {
            hotOrder.put(entry.getKey(), idx++);
            hotIndex.index(entry.getKey(), entry.getValue());
        }
    }

    private static boolean isClauseDelimiter(int cp) {
        if (Character.isWhitespace(cp)) return true;
        return cp == '：' || cp == ':' || cp == '·' || cp == '-' || cp == '—' || cp == '–'
                || cp == '《' || cp == '》' || cp == '【' || cp == '】' || cp == '(' || cp == ')'
                || cp == '（' || cp == '）' || cp == '[' || cp == ']' || cp == '「' || cp == '」'
                || cp == '『' || cp == '』' || cp == '、' || cp == '，' || cp == ',' || cp == '。'
                || cp == '.' || cp == '！' || cp == '!' || cp == '？' || cp == '?' || cp == '/'
                || cp == '|' || cp == '_' || cp == '~';
    }

    private Token[] tokenizeTitle(String title) {
        if (title == null || title.isEmpty()) return new Token[0];
        List<Token> tokens = new ArrayList<>();
        boolean nextClauseStart = true;
        for (int at = 0; at < title.length(); ) {
            int cp = title.codePointAt(at);
            at += Character.charCount(cp);
            if (isClauseDelimiter(cp)) {
                nextClauseStart = true;
                continue;
            }
            List<String> sy = readings.get(cp);
            if (sy == null || sy.isEmpty()) {
                String ch =
                        new String(Character.toChars(cp))
                                .toLowerCase(Locale.ROOT)
                                .replace("ü", "v");
                if (ch.matches("[a-z0-9]")) {
                    sy = Collections.singletonList(ch);
                } else {
                    continue;
                }
            }
            tokens.add(new Token(sy, tokens.isEmpty() || nextClauseStart));
            nextClauseStart = false;
        }
        return tokens.toArray(new Token[0]);
    }

    private int scoreTitleMatch(String title, Token[] tokens, String q, boolean allowInterior) {
        if (title == null || q == null || q.isEmpty()) return 0;
        String literal = normalize(title);
        int best =
                literal.equals(q)
                        ? 25000
                        : literal.startsWith(q) ? 7500 : literal.contains(q) ? 1200 : 0;
        if (tokens == null || tokens.length == 0) return best;
        int m = q.length();
        int n = tokens.length;
        int[] cur = new int[m + 1];
        int[] next = new int[m + 1];
        for (int s = 0; s < n; s++) {
            boolean atStart = (s == 0);
            boolean atClause = tokens[s].clauseStart;
            if (!atStart && !atClause && (!allowInterior || m < 3)) {
                continue;
            }
            if (n - s > m * 6 && !atStart && !atClause) {
                continue;
            }
            Arrays.fill(cur, 0);
            cur[0] = BIT_FULL | BIT_INIT;
            for (int t = s; t < n; t++) {
                Arrays.fill(next, 0);
                List<String> reads = tokens[t].readings;
                boolean anyNext = false;
                for (int j = 0; j < m; j++) {
                    int state = cur[j];
                    if (state == 0) continue;
                    char qch = q.charAt(j);
                    int remLen = m - j;
                    for (int ri = 0, rn = reads.size(); ri < rn; ri++) {
                        String py = reads.get(ri);
                        if (py.isEmpty()) continue;
                        int pyLen = py.length();
                        if (py.charAt(0) == qch) {
                            int stepMask =
                                    (state & BIT_INIT) != 0
                                            ? BIT_INIT
                                            : (j == 0 ? BIT_INIT : BIT_MIXED);
                            next[j + 1] |= stepMask;
                            anyNext = true;
                        }
                        if (pyLen > 1 && remLen >= pyLen && q.startsWith(py, j)) {
                            int stepMask =
                                    (state & BIT_FULL) != 0
                                            ? BIT_FULL
                                            : (j == 0 ? BIT_FULL : BIT_MIXED);
                            next[j + pyLen] |= stepMask;
                            anyNext = true;
                        } else if (remLen >= 2 && remLen < pyLen && py.startsWith(q.substring(j))) {
                            int stepMask = (state & BIT_FULL) != 0 ? BIT_FULL : BIT_MIXED;
                            next[m] |= stepMask;
                            anyNext = true;
                        }
                    }
                }
                if (next[m] != 0) {
                    int endMask = next[m];
                    int tierScore;
                    if (atStart) {
                        if (t == n - 1) {
                            // Strictly separated exact full-initials / full-pinyin tier so hot or
                            // recent bonuses can never let a prefix or sequel outrank an exact hit.
                            tierScore = (endMask & (BIT_FULL | BIT_INIT)) != 0 ? 20000 : 19000;
                        } else if (m >= 2
                                && t == n - 2
                                && (endMask & BIT_INIT) != 0
                                && isSeasonNumber(tokens[n - 1])) {
                            // A single-digit numbered sequel sits in the complete base-initials
                            // tier so chart rank breaks ties between base titles and hot sequels,
                            // while staying far above all prefix and interior matches.
                            tierScore = 20000;
                        } else if (m >= 2 && (endMask & BIT_INIT) != 0) {
                            // For ZH, two matched characters should beat a truncated "zh..."
                            // syllable.
                            tierScore = 6000;
                        } else if ((endMask & BIT_FULL) != 0) {
                            tierScore = 5200;
                        } else if ((endMask & BIT_MIXED) != 0) {
                            tierScore = 4500;
                        } else {
                            tierScore = 3600;
                        }
                    } else if (atClause) {
                        boolean wholeClause = (t == n - 1) || tokens[t + 1].clauseStart;
                        tierScore = wholeClause ? 10500 : 2400;
                    } else {
                        tierScore = 650;
                    }
                    if (tierScore > best) best = tierScore;
                }
                if (!anyNext) break;
                int[] tmp = cur;
                cur = next;
                next = tmp;
            }
        }
        return best;
    }

    private static boolean isSeasonNumber(Token token) {
        if (token.readings.size() != 1) return false;
        String s = token.readings.get(0);
        return s.length() == 1 && s.charAt(0) >= '0' && s.charAt(0) <= '9';
    }

    private static boolean containsCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u3400' && c <= '\u9fff') return true;
        }
        return false;
    }

    /**
     * Returns true ONLY when {@code title} is a Chinese title whose full leading initials + sequel
     * number strongly match an ASCII numeric-initials query (e.g. {@code "战狼2"} for {@code "zl2"}
     * or {@code "流浪地球2"} for {@code "lldq2"}), while rejecting literal English/numeric titles
     * such as {@code "F1"}, {@code "A24"}, or {@code "Batman 2022"}.
     */
    public synchronized boolean isStrongNumericInitialsMatch(String title, String query) {
        if (title == null || query == null || !containsCjk(title)) return false;
        String q = normalize(query);
        if (q.length() < 3) return false;
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (lowerTitle.contains(q) || normalize(title).contains(q)) return false;
        Token[] tokens = titles.get(title);
        if (tokens == null) tokens = hotTitles.get(title);
        if (tokens == null) tokens = tokenizeTitle(title);
        return scoreTitleMatch(title, tokens, q, false) >= 18000;
    }

    /**
     * Returns the strict leading/clause phonetic confidence score for {@code title} against
     * {@code query} without allowing weak interior substring matches, also accounting for curated
     * dictionary aliases pointing to {@code title} (e.g. {@code "cj1995"} -> {@code "肖申克的救赎"}).
     */
    public synchronized int scoreTitleConfidence(String title, String query) {
        if (title == null || query == null) return 0;
        String q = normalize(query);
        if (q.isEmpty()) return 0;
        Token[] tokens = titles.get(title);
        if (tokens == null) tokens = hotTitles.get(title);
        if (tokens == null) tokens = tokenizeTitle(title);
        int best = scoreTitleMatch(title, tokens, q, false);
        if (best < 18000 && !dictionaryAliases.isEmpty()) {
            for (Map.Entry<String, String> entry : dictionaryAliases.entrySet()) {
                if (!title.equals(entry.getValue())) continue;
                String alias = entry.getKey();
                Token[] aliasTokens = dictionaryAliasTokens.get(alias);
                if (aliasTokens == null) aliasTokens = tokenizeTitle(alias);
                int aliasScore = scoreTitleMatch(alias, aliasTokens, q, false);
                if (aliasScore > best) best = aliasScore;
            }
        }
        return best;
    }

    /**
     * Returns true when {@code title} is a strong leading/exact/clause phonetic or literal match
     * for {@code query} (safe for auto-search prediction), rejecting weak interior hits.
     */
    public synchronized boolean isStrongTitlePrediction(String title, String query) {
        return scoreTitleConfidence(title, query) >= 3600;
    }

    public synchronized boolean matches(String title, String query) {
        if (title == null || query == null) return false;
        String q = normalize(query);
        if (q.isEmpty()) return false;
        if (title.toLowerCase(Locale.ROOT).contains(q) || normalize(title).contains(q)) return true;
        if (title.length() > 100) return false;
        // Matching private results must not populate suggestions or future request expansion.
        Token[] tokens = titles.get(title);
        if (tokens == null) tokens = hotTitles.get(title);
        if (tokens == null) tokens = tokenizeTitle(title);
        return scoreTitleMatch(title, tokens, q, q.length() >= 3) > 0;
    }

    public synchronized void prefer(String title) {
        if (!learningAllowed || title == null || !title.matches(".*[\\u3400-\\u9fff].*")) return;
        learn(title);
        preferred.remove(title);
        preferred.add(0, title);
        while (preferred.size() > 20) preferred.remove(preferred.size() - 1);
    }

    /** Actual indexed & trending titles only: never present arbitrary pinyin decoding as a movie. */
    public synchronized List<String> suggestTitles(String query, int limit) {
        return suggestTitles(query, limit, false);
    }

    public synchronized List<String> suggestTitles(String query, int limit, boolean pinyinInput) {
        return suggestTitles(query, limit, pinyinInput, Collections.emptyList());
    }

    /** History only reorders already indexed matches for this view. Never import it into the index. */
    synchronized List<String> suggestTitles(
            String query, int limit, boolean pinyinInput, List<String> recentTitles) {
        String q = normalize(query);
        if (q.isEmpty() || limit <= 0) return Collections.emptyList();
        Map<String, Integer> ranks = new HashMap<>();
        scoreIndexedCandidates(q, true, ranks);
        if (learningAllowed) {
            for (int i = 0; i < Math.min(8, recentTitles.size()); i++) {
                String title = recentTitles.get(i);
                Integer rank = ranks.get(title);
                if (rank != null && rank >= 2400 * 64) {
                    ranks.put(title, rank + (320 - i * 20) * 64);
                }
            }
        }
        List<String> out = new ArrayList<>(ranks.keySet());
        Collections.sort(
                out,
                (x, y) -> {
                    if (pinyinInput) {
                        boolean literalX = isLiteralAsciiStart(x, q);
                        boolean literalY = isLiteralAsciiStart(y, q);
                        if (!literalX && !literalY) {
                            boolean chineseX =
                                    !x.isEmpty()
                                            && Character.UnicodeBlock.of(x.charAt(0))
                                                    == Character.UnicodeBlock
                                                            .CJK_UNIFIED_IDEOGRAPHS;
                            boolean chineseY =
                                    !y.isEmpty()
                                            && Character.UnicodeBlock.of(y.charAt(0))
                                                    == Character.UnicodeBlock
                                                            .CJK_UNIFIED_IDEOGRAPHS;
                            if (chineseX != chineseY) return chineseX ? -1 : 1;
                        }
                    }
                    int rank = Integer.compare(ranks.get(y), ranks.get(x));
                    return rank != 0 ? rank : x.compareTo(y);
                });
        List<String> deduped = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        int maxOut = Math.min(12, limit);
        for (String item : out) {
            if (!isValidLearnedTitle(item)) continue;
            String dk = suggestionDedupeKey(item);
            if (dk.isEmpty() || !seenKeys.add(dk)) continue;
            deduped.add(item.trim());
            if (deduped.size() >= maxOut) break;
        }
        return deduped;
    }

    private static boolean isLiteralAsciiStart(String title, String normalizedQuery) {
        if (title == null
                || title.isEmpty()
                || normalizedQuery == null
                || normalizedQuery.length() < 2) {
            return false;
        }
        char first = title.charAt(0);
        if (!((first >= 'a' && first <= 'z')
                || (first >= 'A' && first <= 'Z')
                || (first >= '0' && first <= '9'))) {
            return false;
        }
        return normalize(title).startsWith(normalizedQuery);
    }

    private void scoreIndexedCandidates(String q, boolean suggestions, Map<String, Integer> ranks) {
        // Require >= 4 chars before matching interior initials so 3-letter leading-initials
        // queries (e.g. "scj" -> 三叉戟) never get hijacked by unrelated interior substrings.
        boolean allowInterior = suggestions && q.length() >= 4;
        int minRank = suggestions ? 1 : 2400;
        LinkedHashSet<String> candidates = new LinkedHashSet<>(64);
        dictIndex.collectCandidates(q, allowInterior, candidates);
        if (!dynamicIndex.isEmpty()) {
            dynamicIndex.collectCandidates(q, allowInterior, candidates);
        }
        if (learningAllowed && !hotIndex.isEmpty()) {
            hotIndex.collectCandidates(q, allowInterior, candidates);
        }
        lastScoredCandidates = candidates.size();
        int dictTotal = Math.max(1, dictionaryTitles.size());
        for (String candidateKey : candidates) {
            if (Thread.currentThread().isInterrupted()) return;
            String canonical = dictionaryAliases.get(candidateKey);
            boolean isAlias = (canonical != null);
            String targetTitle = isAlias ? canonical : candidateKey;
            Token[] tokens;
            if (isAlias) {
                tokens = dictionaryAliasTokens.get(candidateKey);
            } else {
                tokens = hotTitles.get(targetTitle);
                if (tokens == null) tokens = titles.get(targetTitle);
            }
            if (tokens == null) continue;
            int rank = scoreTitleMatch(candidateKey, tokens, q, allowInterior);
            if (rank < minRank) continue;
            if (isAlias) {
                // Keep exact/prefix alias hits strictly inside their tier while breaking same-tier
                // ties in favor of direct canonical titles.
                rank = Math.max(minRank, rank - 120);
            }
            boolean isHot = learningAllowed && hotTitles.containsKey(targetTitle);
            int bonus = 0;
            if (isHot) {
                Integer hOrd = hotOrder.get(targetTitle);
                int ord = hOrd == null ? 300 : hOrd;
                bonus = 420 + Math.max(0, 300 - ord);
            } else {
                Integer dOrd = dictionaryOrder.get(targetTitle);
                if (dOrd != null) {
                    bonus = Math.max(1, 420 - (dOrd * 419) / dictTotal);
                }
            }
            int recent = preferred.indexOf(targetTitle);
            if (recent >= 0) bonus = Math.max(bonus, 900 - recent * 10);
            if (rank < 2400) bonus = Math.min(300, bonus);
            int combined = (rank + bonus) * 64 - Math.min(40, targetTitle.length());
            Integer prev = ranks.get(targetTitle);
            if (prev == null || combined > prev) {
                ranks.put(targetTitle, combined);
            }
        }
    }

    public synchronized List<String> expand(String query) {
        String q = normalize(query);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (!q.matches("[a-zv0-9]+") || q.length() < 2) {
            out.add(query.trim());
            return new ArrayList<>(out);
        }
        Map<String, Integer> ranks = new HashMap<>();
        scoreIndexedCandidates(q, false, ranks);
        List<String> ranked = new ArrayList<>(ranks.keySet());
        Collections.sort(
                ranked,
                (a, b) -> {
                    int rank = Integer.compare(ranks.get(b), ranks.get(a));
                    return rank != 0 ? rank : a.compareTo(b);
                });
        for (String title : ranked) {
            out.add(title);
            if (out.size() >= 4) break;
        }
        if (out.isEmpty()) {
            List<Path> decoded = decode(q);
            for (Path path : decoded) {
                out.add(path.text);
                if (out.size() >= 2) break;
            }
            if (out.isEmpty() && q.length() >= 2)
                for (Entry e : entries)
                    if (e.text.length() > 1 && e.initials.equals(q)) {
                        out.add(e.text);
                        if (out.size() >= 2) break;
                    }
        }
        out.add(query.trim());
        return new ArrayList<>(out);
    }

    /** Bound expanded requests while always preserving literal English/number/acronym searches. */
    public synchronized List<String> searchTerms(String query) {
        String literal = query.trim();
        List<String> variants = expand(literal);
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        for (String candidate : variants)
            if (!candidate.equalsIgnoreCase(literal)) {
                terms.add(candidate);
                if (terms.size() == 2) break;
            }
        terms.add(literal);
        return new ArrayList<>(terms);
    }

    List<Path> decode(String query) {
        List<List<Path>> best = new ArrayList<>();
        for (int i = 0; i <= query.length(); i++) best.add(new ArrayList<>());
        best.get(0).add(new Path("", 0));
        for (int start = 0; start < query.length(); start++) {
            if (best.get(start).isEmpty()) continue;
            List<Entry> bucket = words.get(query.charAt(start));
            if (bucket == null) continue;
            for (Entry e : bucket) {
                if (!query.startsWith(e.full, start)) continue;
                int end = start + e.full.length();
                List<Path> target = best.get(end);
                for (Path previous : new ArrayList<>(best.get(start)))
                    target.add(
                            new Path(
                                    previous.text + e.text,
                                    previous.score
                                            + Math.log(Math.max(1, e.weight))
                                            - (e.text.length() == 1 ? 12 : 0)));
                Collections.sort(target, (a, b) -> Double.compare(b.score, a.score));
                while (target.size() > 3) target.remove(target.size() - 1);
            }
        }
        return best.get(query.length());
    }

    private static final java.util.regex.Pattern SEPARATORS =
            java.util.regex.Pattern.compile("[\\s'’-]");

    static String normalize(String query) {
        return SEPARATORS.matcher(query.toLowerCase(Locale.ROOT).replace('ü', 'v')).replaceAll("");
    }

    static String fuzzyMandarinSyllable(String syllable) {
        if (syllable == null || syllable.isEmpty()) return "";
        String s = syllable.toLowerCase(Locale.ROOT).replace('ü', 'v');
        if (s.startsWith("zh")) s = "z" + s.substring(2);
        else if (s.startsWith("ch")) s = "c" + s.substring(2);
        else if (s.startsWith("sh")) s = "s" + s.substring(2);
        else if (s.startsWith("l") && s.length() > 1) s = "n" + s.substring(1);
        if (s.endsWith("eng") && s.length() > 3) s = s.substring(0, s.length() - 1);
        else if (s.endsWith("ing") && s.length() > 3) s = s.substring(0, s.length() - 1);
        else if (s.endsWith("ang") && s.length() > 3) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static boolean tokensSharePhoneticReading(Token a, Token b) {
        if (a == null || b == null || a.readings == null || b.readings == null) return false;
        for (int i = 0; i < a.readings.size(); i++) {
            String ra = a.readings.get(i);
            if (ra == null || ra.isEmpty()) continue;
            String fa = fuzzyMandarinSyllable(ra);
            for (int j = 0; j < b.readings.size(); j++) {
                String rb = b.readings.get(j);
                if (rb == null || rb.isEmpty()) continue;
                if (ra.equals(rb) || fa.equals(fuzzyMandarinSyllable(rb))) return true;
                // Mixed CJK + single ASCII initial (e.g. "庆Y年" / "Q余年" vs "庆余年")
                if (ra.length() == 1 && rb.charAt(0) == ra.charAt(0)) return true;
                if (rb.length() == 1 && ra.charAt(0) == rb.charAt(0)) return true;
            }
        }
        return false;
    }

    private static boolean containsAnyCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') return true;
        }
        return false;
    }

    private static String stripSeasonAndTrailingDigitsForPhonetic(String title) {
        if (title == null) return "";
        String t = title.trim();
        t =
                t.replaceAll(
                                "(?i)\\s*(?:第\\s*[一二三四五六七八九十0-9]+\\s*[季部期]|season\\s*\\d+|s\\d{1,2})\\s*$",
                                "")
                        .trim();
        if (t.length() >= 3 && t.matches(".*[\\u4e00-\\u9fa5A-Za-z][0-9]{1,2}$")) {
            String withoutNum = t.replaceFirst("[0-9]{1,2}$", "").trim();
            if (withoutNum.length() >= 2) return withoutNum;
        }
        return t;
    }

    private static String compactInitialsStandalone(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.matches(
                "^(?:[A-Za-z](?:[\\s._\\-·•/|+~*]+[A-Za-z])+)(?:[\\s._\\-·•]*[0-9]{1,2})?$")) {
            return t.replaceAll("[^A-Za-z0-9]", "");
        }
        return t;
    }

    private static boolean looksLikeObfuscatedInitialsStandalone(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        String t = raw.trim();
        boolean punctuated =
                t.matches(
                        "^(?:[A-Za-z](?:[\\s._\\-·•/|+~*]+[A-Za-z])+)(?:[\\s._\\-·•]*[0-9]{1,2})?$");
        String compact = punctuated ? t.replaceAll("[^A-Za-z0-9]", "") : t;
        if (compact.length() < 2 || compact.length() > 12) return false;
        if (!compact.matches("[A-Za-z]+[0-9]{0,2}")) return false;
        if (punctuated) return true;
        String letters = compact.toLowerCase(Locale.ROOT).replaceAll("[0-9]+$", "");
        if (letters.length() < 2) return false;
        int vowels = 0;
        for (int i = 0; i < letters.length(); i++) {
            char c = letters.charAt(i);
            if (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u') vowels++;
        }
        if (vowels == 0) return true;
        return letters.length() >= 3 && vowels * 4 < letters.length();
    }

    /**
     * Checks whether a normalized possibly obfuscated PanSearch resource title (homophones like
     * "青鱼年", punctuated initials like "Q.Y.N", full pinyin like "qingyunian", or mixed "庆Y年")
     * phonetically corresponds to a clean search query like "庆余年".
     */
    public synchronized boolean isPhoneticallyCompatible(String resNorm, String queryNorm) {
        if (resNorm == null || queryNorm == null) return false;
        String resTrim = resNorm.trim();
        String queryTrim = queryNorm.trim();
        if (resTrim.isEmpty() || queryTrim.isEmpty()) return false;

        String resCompact = normalize(compactInitialsStandalone(resTrim));
        String queryCompact = normalize(compactInitialsStandalone(queryTrim));
        if (resCompact.isEmpty() || queryCompact.isEmpty()) return false;
        if (resCompact.equals(queryCompact)) return true;
        if (queryCompact.length() >= 2
                && (resCompact.contains(queryCompact) || queryCompact.contains(resCompact))) {
            return true;
        }

        String resCore = stripSeasonAndTrailingDigitsForPhonetic(resTrim);
        String queryCore = stripSeasonAndTrailingDigitsForPhonetic(queryTrim);
        if (resCore.isEmpty() || queryCore.isEmpty()) return false;
        String resCoreCompact = normalize(compactInitialsStandalone(resCore));
        String queryCoreCompact = normalize(compactInitialsStandalone(queryCore));
        if (resCoreCompact.equals(queryCoreCompact)) return true;

        Token[] queryTokens = tokenizeTitle(queryCore);
        if (queryTokens.length == 0) return false;

        // Case 1: Resource title is pure ASCII initials or full pinyin (e.g. QYN, Q.Y.N, qyn2,
        // qingyunian, qing yu nian, or anti-ban prefixed/doubled initials like XXZJCF -> 现在就出发)
        if (!containsAnyCjk(resCore) && resCoreCompact.matches("[a-zv0-9]+")) {
            int score = scoreTitleMatch(queryCore, queryTokens, resCoreCompact, false);
            if (score >= 4500) return true;
            String noDigits = resCoreCompact.replaceFirst("[0-9]+$", "");
            if (noDigits.length() >= 2 && !noDigits.equals(resCoreCompact)) {
                if (scoreTitleMatch(queryCore, queryTokens, noDigits, false) >= 4500) return true;
            }
            if (noDigits.length() >= 4
                    && queryTokens.length >= 4
                    && noDigits.length() >= queryTokens.length
                    && noDigits.length() <= queryTokens.length + 2) {
                int targetLen = queryTokens.length;
                for (int off = 0; off + targetLen <= noDigits.length(); off++) {
                    String slice = noDigits.substring(off, off + targetLen);
                    if (scoreTitleMatch(queryCore, queryTokens, slice, false) >= 19000) {
                        return true;
                    }
                }
                StringBuilder deduped = new StringBuilder(noDigits.length());
                for (int i = 0; i < noDigits.length(); i++) {
                    char ch = noDigits.charAt(i);
                    if (i == 0 || ch != noDigits.charAt(i - 1)) deduped.append(ch);
                }
                String dedupStr = deduped.toString();
                if (dedupStr.length() >= 4
                        && !dedupStr.equals(noDigits)
                        && scoreTitleMatch(queryCore, queryTokens, dedupStr, false) >= 19000) {
                    return true;
                }
            }
            return false;
        }

        // Case 2: Resource title has CJK (possibly homophones like "青鱼年" / "糖朝鬼事录", or mixed
        // CJK + initials like "庆Y年" / "Q余年")
        Token[] resTokens = tokenizeTitle(resCore);
        if (resTokens.length == 0) return false;
        if (resTokens.length == queryTokens.length) {
            int matched = 0;
            for (int i = 0; i < resTokens.length; i++) {
                if (tokensSharePhoneticReading(resTokens[i], queryTokens[i])) matched++;
            }
            if (matched == resTokens.length) return true;
            if (resTokens.length >= 4 && matched * 4 >= resTokens.length * 3) return true;
        }
        // Prefix homophone match when resource title carries trailing subtitle/noise (e.g. "青鱼年
        // 完结")
        if (resTokens.length > queryTokens.length && queryTokens.length >= 2) {
            int matched = 0;
            for (int i = 0; i < queryTokens.length; i++) {
                if (tokensSharePhoneticReading(resTokens[i], queryTokens[i])) matched++;
            }
            if (matched == queryTokens.length) return true;
        }
        int sp = resCore.indexOf(' ');
        if (sp > 0) {
            String firstTok = normalize(compactInitialsStandalone(resCore.substring(0, sp)));
            if (!firstTok.isEmpty()
                    && firstTok.matches("[a-zv]+")
                    && firstTok.length() >= 2
                    && scoreTitleMatch(queryCore, queryTokens, firstTok, false) >= 4500) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves an obfuscated CJK homophone ("青鱼年" -> "庆余年") or punctuated/compact initials /
     * full pinyin ("Q.Y.N" / "qingyunian" -> "庆余年") against the curated local title dictionary
     * and hot titles when no explicit search query hint is present.
     */
    public synchronized String resolveObfuscatedTitleFromDictionary(String normTitle) {
        if (normTitle == null || normTitle.trim().isEmpty()) return "";
        String norm = normTitle.trim();
        String core = stripSeasonAndTrailingDigitsForPhonetic(norm);
        if (core.isEmpty()) return "";
        if (dictionaryTitles.containsKey(norm)
                || dictionaryTitles.containsKey(core)
                || hotTitles.containsKey(norm)
                || hotTitles.containsKey(core)) {
            return "";
        }

        // Case A: Initials / full pinyin lookup (e.g. QYN, Q.Y.N, TCGSL, qingyunian)
        if (!containsAnyCjk(core)) {
            String compact = normalize(compactInitialsStandalone(core));
            String lettersOnly = compact.replaceFirst("[0-9]+$", "");
            if (lettersOnly.length() < 3) return "";
            if (!looksLikeObfuscatedInitialsStandalone(core) && lettersOnly.length() < 6) {
                return "";
            }
            Map<String, Integer> ranks = new HashMap<>();
            scoreIndexedCandidates(lettersOnly, false, ranks);
            String bestTitle = "";
            int bestScore = 0;
            int secondScore = 0;
            for (Map.Entry<String, Integer> e : ranks.entrySet()) {
                String cand = e.getKey();
                if (!dictionaryTitles.containsKey(cand) && !hotTitles.containsKey(cand)) continue;
                int sc = e.getValue();
                if (sc > bestScore) {
                    secondScore = bestScore;
                    bestScore = sc;
                    bestTitle = cand;
                } else if (sc > secondScore) {
                    secondScore = sc;
                }
            }
            if (!bestTitle.isEmpty()
                    && (bestScore >= 12000
                            || (bestScore >= 6000 && bestScore >= secondScore + 1500))) {
                return bestTitle;
            }
            return "";
        }

        // Case B: CJK homophone lookup (e.g. "青鱼年" -> "庆余年", "糖朝鬼事录" -> "唐朝诡事录")
        Token[] resTokens = tokenizeTitle(core);
        if (resTokens.length < 2 || resTokens.length > 10) return "";
        String bestHomophone = "";
        int bestExactMatches = -1;
        int bestOrder = Integer.MAX_VALUE;
        int candidateCount = 0;
        for (Map.Entry<String, Token[]> entry : dictionaryTitles.entrySet()) {
            String dictTitle = entry.getKey();
            Token[] dictTokens = entry.getValue();
            if (dictTokens == null || dictTokens.length != resTokens.length) continue;
            int fuzzyMatch = 0;
            int exactMatch = 0;
            for (int i = 0; i < resTokens.length; i++) {
                if (!tokensSharePhoneticReading(resTokens[i], dictTokens[i])) break;
                fuzzyMatch++;
                if (tokensShareExactReading(resTokens[i], dictTokens[i])) exactMatch++;
            }
            if (fuzzyMatch != resTokens.length) continue;
            if (resTokens.length == 2 && exactMatch < 1) continue;
            candidateCount++;
            Integer ord = dictionaryOrder.get(dictTitle);
            int orderVal = ord != null ? ord.intValue() : Integer.MAX_VALUE;
            if (exactMatch > bestExactMatches
                    || (exactMatch == bestExactMatches && orderVal < bestOrder)) {
                bestExactMatches = exactMatch;
                bestOrder = orderVal;
                bestHomophone = dictTitle;
            }
        }
        if (candidateCount == 1) return bestHomophone;
        if (candidateCount > 1 && bestExactMatches == resTokens.length) return bestHomophone;
        return "";
    }

    private static boolean tokensShareExactReading(Token a, Token b) {
        if (a == null || b == null || a.readings == null || b.readings == null) return false;
        for (int i = 0; i < a.readings.size(); i++) {
            String ra = a.readings.get(i);
            if (ra == null || ra.isEmpty()) continue;
            for (int j = 0; j < b.readings.size(); j++) {
                if (ra.equals(b.readings.get(j))) return true;
            }
        }
        return false;
    }
}
