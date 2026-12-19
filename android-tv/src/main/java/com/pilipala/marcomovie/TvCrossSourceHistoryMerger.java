package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM cross-source watch-history identity resolver, display merger, linked deletion helper,
 * and resume matcher for Android TV.
 *
 * <p>Unifies watch progress across different playback sources (e.g., CMS source, cloud-drive
 * spider, Emby, and AList) using a strict 3-tier identity hierarchy:
 *
 * <ol>
 *   <li>Canonical TMDB media identity ({@code tmdbKey = movie:<id> | tv:<id>}, with season guard
 *       for split-season TV entries)
 *   <li>Canonical Douban subject ID ({@code doubanId}, naturally season- and remake-specific)
 *   <li>Conservative normalized base-title + explicit-season fallback with strict length, year,
 *       season, and conflicting-ID guards
 * </ol>
 *
 * <p>Stored preference key {@link #PREF_HISTORY_CROSS_SOURCE_MERGE} lives outside {@link
 * Prefs#KEYS} so the TV preference contract (46 keys) remains unchanged.
 */
final class TvCrossSourceHistoryMerger {
    static final String PREF_HISTORY_CROSS_SOURCE_MERGE = "tv_history_cross_source_merge";
    static final String SETTING_ROW_TAG = "setting-" + PREF_HISTORY_CROSS_SOURCE_MERGE;

    static final int MATCH_NONE = 0;
    static final int MATCH_TITLE = 1;
    static final int MATCH_DOUBAN = 2;
    static final int MATCH_TMDB = 3;

    private static final Pattern EDITION_BRACKET_PATTERN =
            Pattern.compile(
                    "(?:\\s*[（(【\\[]\\s*(?:沪语版|粤语版|国语版|原声版|台配版|日配版|剧版|电视剧版|动画版|真人版|未删减版?|加长版|导演剪辑版|导剪版|修复版|精编版|纯享版|贺岁版|典藏版|蓝光原盘|原盘|高码率?|杜比视界|臻彩)\\s*[）)】\\]])");
    private static final Pattern EDITION_TRAILING_PATTERN =
            Pattern.compile(
                    "(?:\\s+(?:沪语版|粤语版|国语版|原声版|台配版|日配版|未删减版?|加长版|导演剪辑版|导剪版|修复版|精编版|纯享版|蓝光原盘|原盘|高码率?|全\\d+集|更新至\\d+集?))+$");
    private static final Pattern EXPLICIT_SEASON_STRIP_PATTERN =
            Pattern.compile(
                    "(?i)(?:\\s*[（(【\\[]?\\s*(?:第\\s*[0-9一二三四五六七八九十两兩]{1,3}\\s*季|season\\s*0*\\d{1,2}|s0*\\d{1,2})\\s*[）)】\\]]?)(?=$|\\s|[（(【\\[])");
    private static final Pattern TRAILING_YEAR_PATTERN =
            Pattern.compile("(?:\\s*[（(【\\[]\\s*((?:19|20)[0-9]{2})\\s*[）)】\\]])+$");
    private static final Pattern BRACKETED_YEAR_PATTERN =
            Pattern.compile("[（(【\\[]\\s*((?:19|20)[0-9]{2})\\s*[）)】\\]]");
    private static final Pattern BASE_KEY_STRIP_PATTERN =
            Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？!？【】\\[\\]()（）《》<>「」『』]+");

    static final class WorkIdentity {
        final String tmdbKey;
        final String doubanId;
        final String normalizedBaseTitle;
        final int explicitSeason;
        final String year;
        final boolean eligible;

        WorkIdentity(
                String tmdbKey,
                String doubanId,
                String normalizedBaseTitle,
                int explicitSeason,
                String year,
                boolean eligible) {
            this.tmdbKey = tmdbKey == null ? "" : tmdbKey;
            this.doubanId = doubanId == null ? "" : doubanId;
            this.normalizedBaseTitle = normalizedBaseTitle == null ? "" : normalizedBaseTitle;
            this.explicitSeason = Math.max(0, explicitSeason);
            this.year = year == null ? "" : year;
            this.eligible = eligible;
        }
    }

    static final class BookmarkMatchResult {
        final WatchHistory.Entry bookmark;
        final boolean fromCrossSource;
        final int matchKind;

        BookmarkMatchResult(WatchHistory.Entry bookmark, boolean fromCrossSource, int matchKind) {
            this.bookmark = bookmark;
            this.fromCrossSource = fromCrossSource;
            this.matchKind = matchKind;
        }
    }

    static final class EpisodeResumeMatch {
        final WatchHistory.Entry bookmark;
        final int resumePositionMs;
        final boolean fromCrossSource;
        final int matchKind;

        EpisodeResumeMatch(
                WatchHistory.Entry bookmark,
                int resumePositionMs,
                boolean fromCrossSource,
                int matchKind) {
            this.bookmark = bookmark;
            this.resumePositionMs = Math.max(0, resumePositionMs);
            this.fromCrossSource = fromCrossSource;
            this.matchKind = matchKind;
        }
    }

    private TvCrossSourceHistoryMerger() {}

    static boolean isEnabled(MainActivity a) {
        if (a == null) return true;
        return isEnabled(a.prefs);
    }

    static boolean isEnabled(SharedPreferences prefs) {
        if (prefs == null) return true;
        try {
            return prefs.getBoolean(PREF_HISTORY_CROSS_SOURCE_MERGE, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    static void setEnabled(MainActivity a, boolean enabled) {
        if (a == null || a.prefs == null) return;
        a.prefs.edit().putBoolean(PREF_HISTORY_CROSS_SOURCE_MERGE, enabled).apply();
        a.invalidateWatchHistoryCache();
    }

    static boolean isExcludedSite(String siteKey) {
        if (siteKey == null) return false;
        String k = siteKey.trim();
        return "live".equals(k);
    }

    private static boolean hasSufficientTitleLength(String normalizedTitle) {
        if (normalizedTitle == null || normalizedTitle.isEmpty()) return false;
        int cjkCount = 0;
        int alnumCount = 0;
        for (int i = 0; i < normalizedTitle.length(); i++) {
            char ch = normalizedTitle.charAt(i);
            if (ch >= 0x4E00 && ch <= 0x9FFF) {
                cjkCount++;
            } else if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                alnumCount++;
            }
        }
        return cjkCount >= 2 || (cjkCount >= 1 && alnumCount >= 2) || alnumCount >= 4;
    }

    static WorkIdentity extractIdentity(WatchHistory.Entry entry) {
        if (entry == null || isExcludedSite(entry.site)) {
            return new WorkIdentity("", "", "", 0, "", false);
        }
        return buildIdentity(
                entry.title,
                entry.line,
                entry.episode,
                entry.tmdbKey,
                entry.doubanId,
                entry.mediaYear);
    }

    static WorkIdentity extractIdentity(
            Cms.Site site, Cms.Video video, String tmdbKey, String doubanId, String fallbackYear) {
        if (video == null || (site != null && isExcludedSite(site.key))) {
            return new WorkIdentity("", "", "", 0, "", false);
        }
        String effDouban = WatchHistory.sanitizeDoubanId(doubanId);
        if (effDouban.isEmpty()) {
            effDouban = WatchHistory.sanitizeDoubanId(video.doubanId);
        }
        String effYear = WatchHistory.sanitizeMediaYear(fallbackYear);
        if (effYear.isEmpty()) {
            effYear = WatchHistory.sanitizeMediaYear(video.year);
        }
        return buildIdentity(video.title, "", "", tmdbKey, effDouban, effYear);
    }

    private static WorkIdentity buildIdentity(
            String rawTitle,
            String rawLine,
            String rawEpisode,
            String rawTmdbKey,
            String rawDoubanId,
            String rawYear) {
        String cleanTmdb = WatchHistory.sanitizeTmdbKey(rawTmdbKey);
        String cleanDouban = WatchHistory.sanitizeDoubanId(rawDoubanId);
        String cleanYear = WatchHistory.sanitizeMediaYear(rawYear);

        String cleanedTitle = HistoryResumeMatcher.cleanSearchTitle(rawTitle);
        String editionCleaned =
                EDITION_TRAILING_PATTERN
                        .matcher(EDITION_BRACKET_PATTERN.matcher(cleanedTitle).replaceAll(""))
                        .replaceAll("")
                        .trim();
        if (editionCleaned.isEmpty()) editionCleaned = cleanedTitle;

        int season = HistoryResumeMatcher.extractSeasonNumber(editionCleaned);
        if (season < 0 || season > 50) season = 0;

        String baseTitle =
                EXPLICIT_SEASON_STRIP_PATTERN.matcher(editionCleaned).replaceAll(" ").trim();
        Matcher ym = TRAILING_YEAR_PATTERN.matcher(baseTitle);
        if (ym.find()) {
            if (cleanYear.isEmpty()) {
                cleanYear = WatchHistory.sanitizeMediaYear(ym.group(1));
            }
            String stripped = baseTitle.substring(0, ym.start()).trim();
            if (!stripped.isEmpty()) baseTitle = stripped;
        }
        if (cleanYear.isEmpty() && rawTitle != null) {
            Matcher bym = BRACKETED_YEAR_PATTERN.matcher(rawTitle);
            while (bym.find()) {
                String candidateYear = WatchHistory.sanitizeMediaYear(bym.group(1));
                if (!candidateYear.isEmpty()) cleanYear = candidateYear;
            }
        }
        if (season <= 0) {
            int epSeason = HistoryResumeMatcher.extractSeasonNumber(rawEpisode);
            if (epSeason > 0 && epSeason <= 50) {
                season = epSeason;
            } else {
                int lineSeason = HistoryResumeMatcher.extractExplicitLineSeasonNumber(rawLine);
                if (lineSeason > 0 && lineSeason <= 50) {
                    season = lineSeason;
                }
            }
        }
        if (baseTitle.isEmpty()) baseTitle = editionCleaned;
        String normBase = normalizeBaseTitle(baseTitle);
        boolean eligible =
                !cleanTmdb.isEmpty()
                        || !cleanDouban.isEmpty()
                        || hasSufficientTitleLength(normBase);
        return new WorkIdentity(cleanTmdb, cleanDouban, normBase, season, cleanYear, eligible);
    }

    private static String normalizeBaseTitle(String raw) {
        if (raw == null) return "";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) return "";
        return BASE_KEY_STRIP_PATTERN.matcher(lower).replaceAll("");
    }

    private static int parseYearInt(String year) {
        if (year == null || year.length() != 4) return 0;
        try {
            return Integer.parseInt(year);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /**
     * Evaluates whether two {@link WorkIdentity} values refer to the same canonical work across
     * playback sources. Returns {@link #MATCH_TMDB}, {@link #MATCH_DOUBAN}, {@link #MATCH_TITLE},
     * or {@link #MATCH_NONE}.
     */
    static int matchKind(WorkIdentity a, WorkIdentity b) {
        if (a == null || b == null || !a.eligible || !b.eligible) return MATCH_NONE;
        if (!a.tmdbKey.isEmpty() && !b.tmdbKey.isEmpty() && !a.tmdbKey.equals(b.tmdbKey)) {
            return MATCH_NONE;
        }
        if (!a.doubanId.isEmpty() && !b.doubanId.isEmpty() && !a.doubanId.equals(b.doubanId)) {
            return MATCH_NONE;
        }
        // Tier 1: TMDB canonical ID match
        if (!a.tmdbKey.isEmpty() && a.tmdbKey.equals(b.tmdbKey)) {
            if (a.tmdbKey.startsWith("tv:")) {
                if (a.explicitSeason > 0
                        && b.explicitSeason > 0
                        && a.explicitSeason != b.explicitSeason) {
                    return MATCH_NONE;
                }
                if ((a.explicitSeason > 1 && b.explicitSeason == 0)
                        || (b.explicitSeason > 1 && a.explicitSeason == 0)) {
                    return MATCH_NONE;
                }
            }
            return MATCH_TMDB;
        }
        // Tier 2: Douban canonical subject ID match
        if (!a.doubanId.isEmpty() && a.doubanId.equals(b.doubanId)) {
            return MATCH_DOUBAN;
        }
        // Tier 3: Conservative normalized title + season + year match
        if (!hasSufficientTitleLength(a.normalizedBaseTitle)
                || !a.normalizedBaseTitle.equals(b.normalizedBaseTitle)) {
            return MATCH_NONE;
        }
        int ya = parseYearInt(a.year);
        int yb = parseYearInt(b.year);
        if (ya > 0 && yb > 0 && Math.abs(ya - yb) >= 2) {
            return MATCH_NONE;
        }
        if (a.explicitSeason > 0 && b.explicitSeason > 0 && a.explicitSeason != b.explicitSeason) {
            return MATCH_NONE;
        }
        if ((a.explicitSeason > 1 && b.explicitSeason == 0)
                || (b.explicitSeason > 1 && a.explicitSeason == 0)) {
            return MATCH_NONE;
        }
        return MATCH_TITLE;
    }

    private static boolean hasHardConflict(WorkIdentity a, WorkIdentity b) {
        if (a == null || b == null) return false;
        if (!a.tmdbKey.isEmpty() && !b.tmdbKey.isEmpty() && !a.tmdbKey.equals(b.tmdbKey)) {
            return true;
        }
        if (!a.doubanId.isEmpty() && !b.doubanId.isEmpty() && !a.doubanId.equals(b.doubanId)) {
            return true;
        }
        if (a.explicitSeason > 0 && b.explicitSeason > 0 && a.explicitSeason != b.explicitSeason) {
            return true;
        }
        if ((a.explicitSeason > 1 && b.explicitSeason == 0)
                || (b.explicitSeason > 1 && a.explicitSeason == 0)) {
            return true;
        }
        boolean sameCanonicalId =
                (!a.tmdbKey.isEmpty() && a.tmdbKey.equals(b.tmdbKey))
                        || (!a.doubanId.isEmpty() && a.doubanId.equals(b.doubanId));
        if (sameCanonicalId) {
            return false;
        }
        int ya = parseYearInt(a.year);
        int yb = parseYearInt(b.year);
        return ya > 0 && yb > 0 && Math.abs(ya - yb) >= 2;
    }

    private static int findRoot(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private static boolean isEntryNewer(WatchHistory.Entry cand, WatchHistory.Entry cur) {
        if (cur == null) return true;
        if (cand == null) return false;
        if (cand.updated != cur.updated) return cand.updated > cur.updated;
        return cand.position > cur.position;
    }

    private static void backfillFromSibling(WatchHistory.Entry dst, WatchHistory.Entry sibling) {
        if (dst == null || sibling == null) return;
        if ((dst.poster == null || dst.poster.trim().isEmpty())
                && sibling.poster != null
                && !sibling.poster.trim().isEmpty()) {
            dst.poster = sibling.poster;
        }
        if ((dst.title == null || dst.title.trim().isEmpty())
                && sibling.title != null
                && !sibling.title.trim().isEmpty()) {
            dst.title = sibling.title;
        }
        if (WatchHistory.sanitizeTmdbKey(dst.tmdbKey).isEmpty()) {
            String st = WatchHistory.sanitizeTmdbKey(sibling.tmdbKey);
            if (!st.isEmpty()) dst.tmdbKey = st;
        }
        if (WatchHistory.sanitizeDoubanId(dst.doubanId).isEmpty()) {
            String sd = WatchHistory.sanitizeDoubanId(sibling.doubanId);
            if (!sd.isEmpty()) dst.doubanId = sd;
        }
        if (WatchHistory.sanitizeMediaYear(dst.mediaYear).isEmpty()) {
            String sy = WatchHistory.sanitizeMediaYear(sibling.mediaYear);
            if (!sy.isEmpty()) dst.mediaYear = sy;
        }
    }

    private static boolean isSameSiteAlias(Cms.Site curSite, String entrySiteKey) {
        if (curSite == null || curSite.key == null || entrySiteKey == null) return false;
        if (curSite.key.equals(entrySiteKey)) return true;
        String normCur = WatchHistory.normalizeBaseSiteKey(curSite.key);
        String normEntry = WatchHistory.normalizeBaseSiteKey(entrySiteKey);
        return !normCur.isEmpty() && normCur.equals(normEntry);
    }

    /**
     * Collapses cross-device duplicates and (when {@code mergeAcrossSources} is {@code true})
     * merges entries for the same canonical work across different playback sources into one
     * newest-first display entry per show/movie.
     */
    static List<WatchHistory.Entry> collapseForDisplay(
            List<WatchHistory.Entry> rawEntries,
            List<Cms.Site> availableSites,
            boolean mergeAcrossSources) {
        List<WatchHistory.Entry> base =
                WatchHistory.collapseCrossDeviceDuplicates(rawEntries, availableSites);
        if (!mergeAcrossSources || base.size() <= 1) {
            return base;
        }
        int n = base.size();
        WorkIdentity[] ids = new WorkIdentity[n];
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            ids[i] = extractIdentity(base.get(i));
            parent[i] = i;
        }
        for (int i = 0; i < n; i++) {
            if (!ids[i].eligible) continue;
            for (int j = i + 1; j < n; j++) {
                if (!ids[j].eligible) continue;
                if (matchKind(ids[i], ids[j]) == MATCH_NONE) continue;
                int ri = findRoot(parent, i);
                int rj = findRoot(parent, j);
                if (ri == rj) continue;
                // Group-level guard: prevent transitive bridges between conflicting IDs/seasons.
                boolean conflict = false;
                for (int a = 0; a < n && !conflict; a++) {
                    if (findRoot(parent, a) != ri) continue;
                    for (int b = 0; b < n; b++) {
                        if (findRoot(parent, b) != rj) continue;
                        if (hasHardConflict(ids[a], ids[b])) {
                            conflict = true;
                            break;
                        }
                    }
                }
                if (!conflict) {
                    parent[rj] = ri;
                }
            }
        }
        Map<Integer, List<WatchHistory.Entry>> groups = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int r = findRoot(parent, i);
            List<WatchHistory.Entry> bucket = groups.get(r);
            if (bucket == null) {
                bucket = new ArrayList<>();
                groups.put(r, bucket);
            }
            bucket.add(base.get(i));
        }
        List<WatchHistory.Entry> out = new ArrayList<>(groups.size());
        for (List<WatchHistory.Entry> bucket : groups.values()) {
            WatchHistory.Entry winner = null;
            for (WatchHistory.Entry cand : bucket) {
                if (winner == null || isEntryNewer(cand, winner)) {
                    winner = WatchHistory.cloneEntry(cand);
                }
            }
            if (winner == null) continue;
            for (WatchHistory.Entry sibling : bucket) {
                if (sibling != null && !winner.key().equals(sibling.key())) {
                    backfillFromSibling(winner, sibling);
                }
            }
            out.add(winner);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.updated, a.updated));
        return out;
    }

    /**
     * Returns all raw storage keys belonging to the same cross-device and (when enabled)
     * cross-source merged group as {@code target}, so removing a merged history item deletes every
     * underlying source row cleanly.
     */
    static List<String> matchingKeysForRemoval(
            List<WatchHistory.Entry> rawEntries,
            WatchHistory.Entry target,
            List<Cms.Site> availableSites,
            boolean mergeAcrossSources) {
        if (target == null) return Collections.emptyList();
        LinkedHashSet<String> keys =
                new LinkedHashSet<>(
                        WatchHistory.matchingDuplicateKeys(rawEntries, target, availableSites));
        if (!mergeAcrossSources || rawEntries == null || rawEntries.isEmpty()) {
            return new ArrayList<>(keys);
        }
        int n = rawEntries.size();
        WorkIdentity targetId = extractIdentity(target);
        if (!targetId.eligible) {
            return new ArrayList<>(keys);
        }
        WorkIdentity[] ids = new WorkIdentity[n];
        int[] parent = new int[n];
        int targetIdx = -1;
        for (int i = 0; i < n; i++) {
            WatchHistory.Entry e = rawEntries.get(i);
            ids[i] = extractIdentity(e);
            parent[i] = i;
            if (e != null && target.key().equals(e.key())) {
                targetIdx = i;
            }
        }
        for (int i = 0; i < n; i++) {
            if (!ids[i].eligible) continue;
            for (int j = i + 1; j < n; j++) {
                if (!ids[j].eligible) continue;
                if (matchKind(ids[i], ids[j]) == MATCH_NONE) continue;
                int ri = findRoot(parent, i);
                int rj = findRoot(parent, j);
                if (ri == rj) continue;
                boolean conflict = false;
                for (int a = 0; a < n && !conflict; a++) {
                    if (findRoot(parent, a) != ri) continue;
                    for (int b = 0; b < n; b++) {
                        if (findRoot(parent, b) != rj) continue;
                        if (hasHardConflict(ids[a], ids[b])) {
                            conflict = true;
                            break;
                        }
                    }
                }
                if (!conflict) {
                    parent[rj] = ri;
                }
            }
        }
        if (targetIdx >= 0) {
            int targetRoot = findRoot(parent, targetIdx);
            for (int i = 0; i < n; i++) {
                if (findRoot(parent, i) == targetRoot) {
                    WatchHistory.Entry e = rawEntries.get(i);
                    if (e != null && e.key() != null && !e.key().isEmpty()) {
                        keys.add(e.key());
                        keys.addAll(
                                WatchHistory.matchingDuplicateKeys(rawEntries, e, availableSites));
                    }
                }
            }
        } else {
            for (int i = 0; i < n; i++) {
                WatchHistory.Entry e = rawEntries.get(i);
                if (e != null && matchKind(targetId, ids[i]) > MATCH_NONE) {
                    String k = e.key();
                    if (k != null && !k.isEmpty()) {
                        keys.add(k);
                        keys.addAll(
                                WatchHistory.matchingDuplicateKeys(rawEntries, e, availableSites));
                    }
                }
            }
        }
        return new ArrayList<>(keys);
    }

    /**
     * Finds the freshest watch-history bookmark for {@code (curSite, video)}, checking same-source
     * (and cross-device site alias) storage first and (when {@code mergeAcrossSources} is {@code
     * true}) comparing against all canonical cross-source matches so the newest progress wins.
     */
    static BookmarkMatchResult findBestBookmarkForVideo(
            List<WatchHistory.Entry> allHistory,
            Cms.Site curSite,
            Cms.Video video,
            String tmdbKey,
            String doubanId,
            String fallbackYear,
            boolean mergeAcrossSources) {
        if (allHistory == null || allHistory.isEmpty() || curSite == null || video == null) {
            return null;
        }
        WatchHistory.Entry sameSource = null;
        for (WatchHistory.Entry e : allHistory) {
            if (e == null || !Objects.equals(e.id, video.id)) continue;
            if (!isSameSiteAlias(curSite, e.site)) continue;
            if (sameSource == null
                    || e.updated > sameSource.updated
                    || (e.updated == sameSource.updated && Objects.equals(curSite.key, e.site))) {
                sameSource = e;
            }
        }
        if (!mergeAcrossSources || isExcludedSite(curSite.key)) {
            return sameSource == null
                    ? null
                    : new BookmarkMatchResult(
                            WatchHistory.cloneEntry(sameSource), false, MATCH_NONE);
        }
        WorkIdentity targetId = extractIdentity(curSite, video, tmdbKey, doubanId, fallbackYear);
        if (!targetId.eligible) {
            return sameSource == null
                    ? null
                    : new BookmarkMatchResult(
                            WatchHistory.cloneEntry(sameSource), false, MATCH_NONE);
        }
        WatchHistory.Entry bestCross = null;
        int bestCrossKind = MATCH_NONE;
        for (WatchHistory.Entry cand : allHistory) {
            if (cand == null || isExcludedSite(cand.site)) continue;
            if (isSameSiteAlias(curSite, cand.site) && Objects.equals(cand.id, video.id)) {
                continue;
            }
            int kind = matchKind(targetId, extractIdentity(cand));
            if (kind == MATCH_NONE) continue;
            if (bestCross == null
                    || cand.updated > bestCross.updated
                    || (cand.updated == bestCross.updated && kind > bestCrossKind)
                    || (cand.updated == bestCross.updated
                            && kind == bestCrossKind
                            && cand.position > bestCross.position)) {
                bestCross = cand;
                bestCrossKind = kind;
            }
        }
        if (bestCross != null && (sameSource == null || bestCross.updated > sameSource.updated)) {
            WatchHistory.Entry cloned = WatchHistory.cloneEntry(bestCross);
            if (sameSource != null) {
                backfillFromSibling(cloned, sameSource);
            }
            return new BookmarkMatchResult(cloned, true, bestCrossKind);
        }
        if (sameSource != null) {
            WatchHistory.Entry cloned = WatchHistory.cloneEntry(sameSource);
            if (bestCross != null) {
                backfillFromSibling(cloned, bestCross);
            }
            return new BookmarkMatchResult(cloned, false, MATCH_NONE);
        }
        return null;
    }

    /**
     * Resolves the freshest resume bookmark for a specific {@code (line, ep)} being played,
     * unifying same-source exact matches with cross-source (and cross-line) merged bookmarks.
     */
    static EpisodeResumeMatch findBestBookmarkForEpisode(
            List<WatchHistory.Entry> allHistory,
            Cms.Site curSite,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            int epIdx,
            String tmdbKey,
            String doubanId,
            String fallbackYear,
            boolean mergeAcrossSources) {
        if (allHistory == null
                || allHistory.isEmpty()
                || curSite == null
                || curSite.key == null
                || isExcludedSite(curSite.key)
                || video == null
                || ep == null) {
            return null;
        }
        WatchHistory.Entry sameExact = null;
        WatchHistory.Entry sameSiteEntry = null;
        for (WatchHistory.Entry entry : allHistory) {
            if (entry == null || !Objects.equals(video.id, entry.id)) continue;
            if (!isSameSiteAlias(curSite, entry.site)) continue;
            if (sameSiteEntry == null
                    || entry.updated > sameSiteEntry.updated
                    || (entry.updated == sameSiteEntry.updated && curSite.key.equals(entry.site))) {
                sameSiteEntry = entry;
            }
            boolean sameName = ep.name != null && ep.name.equals(entry.episode);
            boolean sameIndex =
                    line != null
                            && line.name != null
                            && line.name.equals(entry.line)
                            && epIdx >= 0
                            && epIdx == entry.index;
            if (sameName || sameIndex) {
                if (sameExact == null
                        || entry.updated > sameExact.updated
                        || (entry.updated == sameExact.updated && curSite.key.equals(entry.site))) {
                    sameExact = entry;
                }
            }
        }
        if (!mergeAcrossSources) {
            return sameExact == null
                    ? null
                    : new EpisodeResumeMatch(sameExact, sameExact.resume(), false, MATCH_NONE);
        }
        WorkIdentity targetId = extractIdentity(curSite, video, tmdbKey, doubanId, fallbackYear);
        WatchHistory.Entry bestCross = null;
        int bestCrossResume = 0;
        int bestCrossKind = MATCH_NONE;
        if (targetId.eligible && line != null) {
            for (WatchHistory.Entry cand : allHistory) {
                if (cand == null || isExcludedSite(cand.site)) continue;
                if (sameExact != null && cand.key().equals(sameExact.key())) continue;
                boolean sameSiteDiffLine =
                        isSameSiteAlias(curSite, cand.site) && Objects.equals(video.id, cand.id);
                int kind;
                if (sameSiteDiffLine) {
                    kind = MATCH_TMDB;
                } else {
                    kind = matchKind(targetId, extractIdentity(cand));
                    if (kind == MATCH_NONE) continue;
                }
                int resumeMs =
                        HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, line, ep, epIdx, cand);
                if (resumeMs <= 0) continue;
                if (bestCross == null
                        || cand.updated > bestCross.updated
                        || (cand.updated == bestCross.updated && kind > bestCrossKind)) {
                    bestCross = cand;
                    bestCrossResume = resumeMs;
                    bestCrossKind = kind;
                }
            }
        }
        if (bestCross != null && (sameExact == null || bestCross.updated > sameExact.updated)) {
            WatchHistory.Entry merged = WatchHistory.cloneEntry(bestCross);
            if (sameSiteEntry != null) {
                backfillFromSibling(merged, sameSiteEntry);
            }
            boolean crossSourceFlag =
                    !(isSameSiteAlias(curSite, bestCross.site)
                            && Objects.equals(video.id, bestCross.id));
            return new EpisodeResumeMatch(merged, bestCrossResume, crossSourceFlag, bestCrossKind);
        }
        if (sameExact != null) {
            return new EpisodeResumeMatch(sameExact, sameExact.resume(), false, MATCH_NONE);
        }
        return null;
    }

    private static boolean looksLikeTvSeries(Cms.Video video) {
        if (video == null) return true;
        if (video.lines != null) {
            boolean hasSingleMovieEp = false;
            for (Cms.Line line : video.lines) {
                if (line == null || line.episodes == null || line.episodes.isEmpty()) continue;
                if (line.episodes.size() > 1) return true;
                Cms.Episode only = line.episodes.get(0);
                if (only != null
                        && HistoryResumeMatcher.looksLikeMovieEpisode(only.name)
                        && HistoryResumeMatcher.extractEpisodeNumber(only.name) <= 0) {
                    hasSingleMovieEp = true;
                }
            }
            if (hasSingleMovieEp) return false;
        }
        if (HistoryResumeMatcher.extractSeasonNumber(video.title) > 0) return true;
        String meta =
                ((video.genre == null ? "" : video.genre)
                        + " "
                        + (video.remarks == null ? "" : video.remarks));
        return !meta.contains("电影") && !meta.contains("電影");
    }

    /** Resolves canonical TMDB key from {@code Cms.Video} metadata or {@link SeriesScrapeStore}. */
    static String resolveTmdbKey(Context ctx, Cms.Site site, Cms.Video video) {
        if (video == null) return "";
        if (video.tmdbSeriesId != null && !video.tmdbSeriesId.trim().isEmpty()) {
            String raw = video.tmdbSeriesId.trim();
            String direct = WatchHistory.sanitizeTmdbKey(raw);
            if (!direct.isEmpty()) return direct;
            if (raw.matches("[1-9][0-9]{0,9}")) {
                return WatchHistory.sanitizeTmdbKey("tv:" + raw);
            }
        }
        if (ctx != null && site != null) {
            try {
                SeriesScrapeStore.OverrideRecord ov =
                        SeriesScrapeStore.load(ctx, site.key, video.id, video.title, video.year);
                if (ov != null
                        && ov.metadataSource != null
                        && ov.metadataSource.toLowerCase(Locale.ROOT).contains("tmdb")
                        && ov.subjectId != null
                        && !ov.subjectId.trim().isEmpty()) {
                    String sid = ov.subjectId.trim();
                    String direct = WatchHistory.sanitizeTmdbKey(sid);
                    if (!direct.isEmpty()) return direct;
                    if (sid.matches("[1-9][0-9]{0,9}")) {
                        String metaLower = ov.metadataSource.toLowerCase(Locale.ROOT);
                        String prefix;
                        if (metaLower.contains("movie")) {
                            prefix = "movie:";
                        } else if (metaLower.contains("tv") || metaLower.contains("series")) {
                            prefix = "tv:";
                        } else if (video.lines != null && !video.lines.isEmpty()) {
                            prefix = looksLikeTvSeries(video) ? "tv:" : "movie:";
                        } else {
                            return "";
                        }
                        return WatchHistory.sanitizeTmdbKey(prefix + sid);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /** Resolves canonical Douban ID from {@code Cms.Video} or {@link SeriesScrapeStore}. */
    static String resolveDoubanId(Context ctx, Cms.Site site, Cms.Video video) {
        if (video == null) return "";
        String direct = WatchHistory.sanitizeDoubanId(ImmersivePoster.extractDirectDoubanId(video));
        if (!direct.isEmpty()) return direct;
        if (ctx != null && site != null) {
            try {
                SeriesScrapeStore.OverrideRecord ov =
                        SeriesScrapeStore.load(ctx, site.key, video.id, video.title, video.year);
                if (ov != null
                        && ov.metadataSource != null
                        && ov.metadataSource.toLowerCase(Locale.ROOT).contains("douban")) {
                    String sid = WatchHistory.sanitizeDoubanId(ov.subjectId);
                    if (!sid.isEmpty()) return sid;
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /** Resolves human-friendly site display name for cross-source resume hints. */
    static String resolveSiteDisplayName(List<Cms.Site> sites, String rawSiteKey) {
        if (rawSiteKey == null || rawSiteKey.trim().isEmpty()) return "";
        if (sites != null) {
            for (Cms.Site s : sites) {
                if (s != null && isSameSiteAlias(s, rawSiteKey)) {
                    if (s.name != null && !s.name.trim().isEmpty()) {
                        return s.name.trim();
                    }
                }
            }
        }
        String norm = WatchHistory.normalizeBaseSiteKey(rawSiteKey);
        return norm.isEmpty() ? rawSiteKey.trim() : norm;
    }

    static String matchBadgeLabel(int matchKind) {
        if (matchKind == MATCH_TMDB) return "TMDB";
        if (matchKind == MATCH_DOUBAN) return "豆瓣";
        return "同名";
    }
}
