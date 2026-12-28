package com.pilipala.marcomovie;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Pure-JVM parsing, sanitization, rate-limiting, and voice-result normalization helpers for
 * external TV search Intents ({@code com.pilipala.marcomovie.action.SEARCH} and standard {@code
 * android.intent.action.SEARCH}) and TV brand voice recognizers.
 */
final class TvExternalSearch {
    static final String ACTION_EXTERNAL_SEARCH = "com.pilipala.marcomovie.action.SEARCH";
    static final String ACTION_ANDROID_SEARCH = "android.intent.action.SEARCH";
    static final String EXTRA_KEYWORD = "keyword";
    static final String EXTRA_QUERY = "query";
    static final long MIN_DISPATCH_INTERVAL_MS = 800L;

    private static final Pattern TRAILING_VOICE_PUNCT = Pattern.compile("[\\s。！？，、；：.,!?;:~～]+$");
    // Only strip unambiguous spoken lead-ins; bare verbs (搜索/查找/播放/打开) require an explicit
    // whitespace/colon separator so real titles like 《打开生活的正确方式》《搜索风云》《想看你微笑》
    // are never truncated.
    private static final Pattern LEADING_VOICE_COMMAND =
            Pattern.compile(
                    "^(?:"
                            + "(?:请?帮我|给我)[：:\\s]*(?:搜一下|搜索一下|找一下|搜索|查找|播放|打开|搜|找|看|查)?[：:\\s]*"
                            + "|(?:我想看|我要看|搜一下|搜索一下|找一下|播放)[：:\\s]*"
                            + "|(?:搜索|查找|打开)[：:\\s]+"
                            + ")");

    private TvExternalSearch() {}

    static boolean isSupportedSearchAction(String action) {
        return ACTION_EXTERNAL_SEARCH.equals(action) || ACTION_ANDROID_SEARCH.equals(action);
    }

    /**
     * Resolves and sanitizes an incoming external search Intent payload. Supports both the
     * documented {@code keyword} extra and Android's standard {@code SearchManager.QUERY} ({@code
     * query}) extra, bounded to 80 code points and stripped of control characters via {@link
     * SearchInputServer#sanitizeKeyword(String)}.
     */
    static String resolveKeyword(String action, String keywordExtra, String queryExtra) {
        if (!isSupportedSearchAction(action)) return "";
        String raw = keywordExtra;
        if (raw == null || raw.trim().isEmpty()) {
            raw = queryExtra;
        }
        return SearchInputServer.sanitizeKeyword(raw);
    }

    /**
     * Gate for external search dispatch: respects user Settings toggle, strictly blocks Privacy
     * Space and remote blocking dialogs, rejects empty keywords, and enforces an 800ms cooldown to
     * prevent rapid external Intent flooding.
     */
    static boolean shouldDispatch(
            boolean enabled,
            boolean privateMode,
            boolean blockingDialogShowing,
            String sanitizedKeyword,
            long nowElapsedMs,
            long lastAcceptedElapsedMs) {
        if (!enabled || privateMode || blockingDialogShowing) return false;
        if (sanitizedKeyword == null || sanitizedKeyword.trim().isEmpty()) return false;
        if (lastAcceptedElapsedMs > 0L
                && nowElapsedMs >= lastAcceptedElapsedMs
                && (nowElapsedMs - lastAcceptedElapsedMs) < MIN_DISPATCH_INTERVAL_MS) {
            return false;
        }
        return true;
    }

    /**
     * Normalizes spoken recognition candidates returned by TV brand ASR engines (Xunfei TV, Xiaomi,
     * Huawei, Hisense, TCL, LeTV, Google TV): trims trailing Chinese/ASCII punctuation (e.g. {@code
     * "庆余年。"} -> {@code "庆余年"}) and strips optional spoken lead-in phrases (e.g. {@code
     * "我想看庆余年"} -> {@code "庆余年"}) while preserving short literal titles.
     */
    static String normalizeVoiceTranscript(String raw) {
        String clean = SearchInputServer.sanitizeKeyword(raw);
        if (clean.isEmpty()) return "";
        clean = TRAILING_VOICE_PUNCT.matcher(clean).replaceAll("").trim();
        if (clean.isEmpty()) return "";
        String stripped = LEADING_VOICE_COMMAND.matcher(clean).replaceFirst("").trim();
        stripped = TRAILING_VOICE_PUNCT.matcher(stripped).replaceAll("").trim();
        if (!stripped.isEmpty()) {
            int cpCount = stripped.codePointCount(0, stripped.length());
            int firstCp = stripped.codePointAt(0);
            boolean singleCjk =
                    cpCount == 1
                            && ((firstCp >= 0x4E00 && firstCp <= 0x9FFF)
                                    || (firstCp >= 0x3400 && firstCp <= 0x4DBF)
                                    || (firstCp >= 0xF900 && firstCp <= 0xFAFF));
            if (cpCount >= 2 || singleCjk) {
                clean = stripped;
            }
        }
        return SearchInputServer.sanitizeKeyword(clean);
    }

    static String pickVoiceResult(List<String> results) {
        if (results == null || results.isEmpty()) return "";
        for (int i = 0; i < results.size(); i++) {
            String normalized = normalizeVoiceTranscript(results.get(i));
            if (!normalized.isEmpty()) return normalized;
        }
        return "";
    }
}
