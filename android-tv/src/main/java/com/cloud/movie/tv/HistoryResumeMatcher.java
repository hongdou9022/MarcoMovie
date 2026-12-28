package com.cloud.movie.tv;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure-JVM title, episode, and alternative-source matching logic for Watch History resume and
 * automatic cross-source failover.
 */
final class HistoryResumeMatcher {
    private static final Pattern SEASON_EP_PATTERN =
            Pattern.compile(
                    "(?i)(?:s|season\\s*)0*(\\d{1,2})\\s*[._\\-\\s]*e(?:p)?\\.?\\s*0*(\\d{1,4})");
    private static final Pattern EXPLICIT_EP_PATTERN =
            Pattern.compile(
                    "(?i)(?:第\\s*0*(\\d{1,4})\\s*[集话話回期]|(?:^|[^a-z0-9])ep?\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9]))");
    private static final Pattern CN_EP_PATTERN =
            Pattern.compile("第\\s*([一二三四五六七八九十百零两兩]{1,5})\\s*[集话話回期]");
    private static final Pattern SEASON_ONLY_PATTERN =
            Pattern.compile(
                    "(?i)(?:第\\s*0*(\\d{1,2})\\s*季|第\\s*([一二三四五六七八九十]{1,3})\\s*季|season\\s*0*(\\d{1,2})|(?:^|[^a-z0-9])s0*(\\d{1,2})(?:$|[^a-z0-9]))");
    private static final Pattern NOISE_NUMBERS_PATTERN =
            Pattern.compile(
                    "(?i)(?:\\b(?:2160|1080|720|480|360)p\\b|\\b(?:4k|8k|2k|10bit|8bit|hdr10|dv|h264|h265|x264|x265|hevc|avc|aac|ac3|eac3|dts|ddp5\\.?1|5\\.1|7\\.1)\\b|\\b(?:19|20)\\d{2}\\b)");
    private static final Pattern LOOSE_NUMBER_PATTERN =
            Pattern.compile("(?:^|[^0-9])0*(\\d{1,4})(?:$|[^0-9])");
    private static final Pattern TITLE_CLEAN_PATTERN =
            Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？!？【】\\[\\]()（）《》<>「」『』]+");
    private static final Pattern PART_NUMBER_PATTERN =
            Pattern.compile(
                    "(?i)(?:^|[^a-z0-9])(?:part|pt|cd|disc)\\s*[._\\-]?\\s*0*(\\d{1,2})(?:$|[^a-z0-9])");
    private static final Pattern PART_UPPER_PATTERN =
            Pattern.compile(
                    "(?:上部|上集|上篇|上卷|前篇|前集|前半|^[上前]$|[\\s_\\-\\(\\[（【正片影剧清蓝原画全集]+上[\\s_\\-\\)\\]）】]*$)");
    private static final Pattern PART_MIDDLE_PATTERN =
            Pattern.compile(
                    "(?:中部|中集|中篇|中卷|^[中]$|[\\s_\\-\\(\\[（【正片影剧清蓝原画全集]+中[\\s_\\-\\)\\]）】]*$)");
    private static final Pattern PART_LOWER_PATTERN =
            Pattern.compile(
                    "(?:下部|下集|下篇|下卷|后篇|后集|后半|^[下后]$|[\\s_\\-\\(\\[（【正片影剧清蓝原画全集]+下[\\s_\\-\\)\\]）】]*$)");
    private static final Pattern TRAILER_EXTRA_PATTERN =
            Pattern.compile(
                    "(?i)(?:预告|預告|花絮|先导|先導|彩蛋|特辑|特輯|番外|宣传片|宣傳片|片花|定档|定檔|(?:^|[^a-z0-9])(?:pv|cm|sp|ova|oad|ncop|nced|trailer|teaser)(?:$|[^a-z0-9]))");

    static final class EpisodeMatch {
        final Cms.Line line;
        final Cms.Episode episode;
        final int score;

        EpisodeMatch(Cms.Line line, Cms.Episode episode, int score) {
            this.line = line;
            this.episode = episode;
            this.score = score;
        }
    }

    private HistoryResumeMatcher() {}

    static int extractSeasonNumber(String text) {
        return TvSeriesScraper.extractSeasonNumber(text);
    }

    static int extractEpisodeNumber(String name) {
        return TvSeriesScraper.extractEpisodeNumber(name);
    }

    static int extractExplicitLineSeasonNumber(String lineName) {
        if (lineName == null || lineName.trim().isEmpty()) return 0;
        java.util.regex.Matcher m = SEASON_ONLY_PATTERN.matcher(lineName.trim());
        if (!m.find()) return 0;
        for (int g = 1; g <= m.groupCount(); g++) {
            String raw = m.group(g);
            if (raw == null || raw.isEmpty()) continue;
            int val = g == 2 ? parseChineseNumeral(raw) : parsePositiveInt(raw);
            if (val > 0 && val <= 50) return val;
        }
        return 0;
    }

    static int extractPartMarker(String name) {
        if (name == null || name.trim().isEmpty()) return 0;
        String trimmed = name.trim();
        java.util.regex.Matcher pm = PART_NUMBER_PATTERN.matcher(trimmed);
        if (pm.find()) {
            int n = parsePositiveInt(pm.group(1));
            if (n > 0) return 100 + n;
        }
        if (PART_UPPER_PATTERN.matcher(trimmed).find()) return 1;
        if (PART_MIDDLE_PATTERN.matcher(trimmed).find()) return 2;
        if (PART_LOWER_PATTERN.matcher(trimmed).find()) return 3;
        return 0;
    }

    static boolean isTrailerOrExtraName(String name) {
        if (name == null || name.trim().isEmpty()) return false;
        return TRAILER_EXTRA_PATTERN.matcher(name.trim()).find();
    }

    /**
     * Resolves resume position for an explicitly selected or matched episode on a DIFFERENT source
     * or line for the same canonical work (cross-source history sync). Strictly enforces season,
     * episode-number, trailer/extra, and split-part identity safeguards before transferring a
     * breakpoint.
     */
    static int resolveCrossSourceEpisodeResumeMs(
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            int epIdx,
            WatchHistory.Entry bookmark) {
        if (line == null || ep == null || bookmark == null) return 0;
        int resume = bookmark.resume();
        if (resume <= 0) return 0;
        // A selected line accepts legacy S01E05 vs EP05. Automatic source selection stays strict.
        Cms.Video scoped = new Cms.Video();
        if (video != null) {
            scoped.id = video.id;
            scoped.title = video.title;
            scoped.year = video.year;
            scoped.doubanId = video.doubanId;
            scoped.tmdbSeriesId = video.tmdbSeriesId;
            scoped.tmdbMovieId = video.tmdbMovieId;
        }
        scoped.lines.add(line);
        EpisodeMatch matched = matchEpisode(scoped, bookmark, true, true);
        return matched != null && matched.episode == ep ? resume : 0;
    }

    static boolean looksLikeMovieEpisode(String name) {
        if (name == null) return true;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) return true;
        if (extractEpisodeNumber(lower) > 1) return false;
        return lower.contains("正片")
                || lower.contains("高清")
                || lower.contains("超清")
                || lower.contains("蓝光")
                || lower.contains("原画")
                || lower.contains("完整")
                || lower.contains("抢先")
                || lower.contains("中字")
                || lower.contains("国语")
                || lower.contains("粤语")
                || lower.contains("1080")
                || lower.contains("2160")
                || lower.contains("4k")
                || lower.contains("hd")
                || lower.contains("bd")
                || lower.contains("tc")
                || lower.contains("ts")
                || lower.contains("全集");
    }

    static EpisodeMatch matchEpisode(Cms.Video video, WatchHistory.Entry bookmark) {
        return matchEpisode(video, bookmark, false, false);
    }

    static EpisodeMatch matchAlternativeEpisode(Cms.Video video, WatchHistory.Entry bookmark) {
        return matchEpisode(video, bookmark, true, false);
    }

    /** Same-work manual selection permits the legacy implicit first season only. */
    static Cms.Episode matchSelectedLine(
            String title, Cms.Line fromLine, Cms.Episode from, Cms.Line target) {
        if (from == null
                || from.name == null
                || from.name.trim().isEmpty()
                || target == null
                || !PlaybackLineSelection.regularLine(target)
                || fromLine != null && !PlaybackLineSelection.regularLine(fromLine)) return null;
        WatchHistory.Entry selection = new WatchHistory.Entry();
        selection.title = title;
        selection.episode = from.name;
        selection.line = fromLine == null ? "" : fromLine.name;
        selection.index = fromLine == null ? 0 : Math.max(0, fromLine.episodes.indexOf(from));
        Cms.Video scoped = new Cms.Video();
        scoped.title = title;
        if (fromLine != null && target != fromLine) {
            scoped.lines.add(fromLine);
            // Plugin playback may supply a resolved copy while its catalog still has blank URLs.
            // Check label uniqueness on the source only. Targets always need a playable address.
            boolean resolvedCopy =
                    !fromLine.episodes.contains(from) && Cms.hasEpisodeTarget(from.url);
            EpisodeMatch origin = matchEpisode(scoped, selection, true, true, resolvedCopy);
            if (origin == null || (!resolvedCopy && origin.episode != from)) return null;
            scoped.lines.clear();
        }
        scoped.lines.add(target);
        EpisodeMatch unique = matchEpisode(scoped, selection, true, true);
        return unique == null || Cms.pendingLinkNotice(unique.episode.name) ? null : unique.episode;
    }

    /** History startup must prove the saved episode, including on its original source. */
    static EpisodeMatch matchHistoryEpisode(Cms.Video video, WatchHistory.Entry bookmark) {
        return bookmark != null && !bookmark.cloudEpisode.isEmpty()
                ? matchEpisode(video, bookmark)
                : matchAlternativeEpisode(video, bookmark);
    }

    private static EpisodeMatch cloudEpisode(Cms.Video video, WatchHistory.Entry bookmark) {
        return ViewingLibrary.cloudMatch(video, bookmark);
    }

    private static boolean compatibleLabel(String original, String target) {
        // A loose ordinal can be embedded in a date, combined episode or special.
        String a = TvSourceEdition.canonical(original, "");
        String b = TvSourceEdition.canonical(target, "");
        if (a.startsWith("s") && a.contains("-e")) a = "";
        if (b.startsWith("s") && b.contains("-e")) b = "";
        return a.equals(b);
    }

    private static int identifiedSeason(String title, String line, String episode) {
        int season = 0;
        for (int value :
                new int[] {
                    extractSeasonNumber(title),
                    extractExplicitLineSeasonNumber(line),
                    extractSeasonNumber(episode)
                }) {
            if (value <= 0) continue;
            if (season > 0 && value != season) return -1;
            season = value;
        }
        return season;
    }

    private static EpisodeMatch matchEpisode(
            Cms.Video video,
            WatchHistory.Entry bookmark,
            boolean alternative,
            boolean allowImplicitFirstSeason) {
        return matchEpisode(video, bookmark, alternative, allowImplicitFirstSeason, false);
    }

    private static EpisodeMatch matchEpisode(
            Cms.Video video,
            WatchHistory.Entry bookmark,
            boolean alternative,
            boolean allowImplicitFirstSeason,
            boolean sourceLabelsOnly) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return null;
        if (alternative && bookmark != null && !PlaybackLineSelection.regularLabel(bookmark.line))
            return null;
        if (bookmark != null && !bookmark.cloudEpisode.isEmpty()) {
            if (alternative && bookmark.cloudEpisode.startsWith("local-")) return null;
            if (!bookmark.cloudMapping.isEmpty()) {
                if (alternative) return null;
                return ViewingLibrary.mappedCloudMatch(video, bookmark);
            }
            EpisodeMatch cloud = cloudEpisode(video, bookmark);
            if (cloud == null
                    || !Cms.hasEpisodeTarget(cloud.episode.url)
                    || alternative && !PlaybackLineSelection.regularLine(cloud.line)) return null;
            if (alternative
                    && bookmark.cloudEpisode.startsWith("ep-")
                    && extractEpisodeNumber(bookmark.episode) > 0
                    && extractEpisodeNumber(bookmark.episode)
                            != extractEpisodeNumber(cloud.episode.name)) return null;
            int oldSeason = identifiedSeason(bookmark.title, bookmark.line, bookmark.episode);
            int newSeason = identifiedSeason(video.title, cloud.line.name, cloud.episode.name);
            int canonicalSeason = extractSeasonNumber(bookmark.cloudEpisode);
            if (oldSeason < 0
                    || newSeason < 0
                    || (oldSeason > 0 && canonicalSeason > 0 && canonicalSeason != oldSeason))
                return null;
            int expected = canonicalSeason > 0 ? canonicalSeason : oldSeason;
            return expected == newSeason ? cloud : null;
        }
        if (bookmark != null
                && bookmark.site != null
                && bookmark.site.startsWith("ct@")
                && !ViewingLibrary.compatibleCloudMetadata(bookmark, video)) return null;
        String bmLine = bookmark == null || bookmark.line == null ? "" : bookmark.line.trim();
        String bmEp = bookmark == null || bookmark.episode == null ? "" : bookmark.episode.trim();
        int bmIndex = bookmark == null ? 0 : Math.max(0, bookmark.index);
        int bmEpNum = extractEpisodeNumber(bmEp);
        int bmSeason = extractSeasonNumber(bmEp);
        if (alternative && bookmark != null) {
            bmSeason = identifiedSeason(bookmark.title, bmLine, bmEp);
            if (bmSeason < 0) return null;
        }
        boolean bmMovieLike =
                looksLikeMovieEpisode(bmEp)
                        && bmIndex == 0
                        && (!alternative || !bmEp.isEmpty() && bmEpNum <= 0);

        EpisodeMatch best = null;
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes == null || line.episodes.isEmpty()) continue;
            if (alternative && !PlaybackLineSelection.regularLine(line)) continue;
            boolean sameLine = !bmLine.isEmpty() && bmLine.equalsIgnoreCase(line.name);
            int lineCount = line.episodes.size();
            int lineBonus = sameLine ? (alternative ? 35 : 25) : 0;
            if (!sameLine && lineCount > 1) {
                lineBonus += 4;
            }
            if (!sameLine && looksLikeNetdiskLineName(line.name)) {
                lineBonus -= 8;
            }

            boolean implicitFirst = allowImplicitFirstSeason && bmEpNum > 0 && bmSeason <= 1;
            if (implicitFirst) {
                for (Cms.Episode item : line.episodes) {
                    if (item != null && extractSeasonNumber(item.name) > 1) {
                        implicitFirst = false;
                        break;
                    }
                }
            }
            EpisodeMatch lineBest = null;
            int matchedInLine = 0;
            int playableCount = 0;
            if (alternative && bmMovieLike) {
                for (Cms.Episode item : line.episodes)
                    if (item != null && (sourceLabelsOnly || Cms.hasEpisodeTarget(item.url)))
                        playableCount++;
            }

            for (int i = 0; i < lineCount; i++) {
                Cms.Episode ep = line.episodes.get(i);
                if (ep == null) continue;
                String candName = ep.name == null ? "" : ep.name.trim();
                int candNum = extractEpisodeNumber(candName);
                int candSeason = extractSeasonNumber(candName);
                if (alternative) candSeason = identifiedSeason(video.title, line.name, candName);
                if (alternative
                        && ((!sourceLabelsOnly && !Cms.hasEpisodeTarget(ep.url))
                                || candSeason < 0
                                || (bmSeason != candSeason && !(implicitFirst && candSeason <= 1))
                                || !PlaybackLineSelection.compatibleLabels(bmEp, candName)
                                || !compatibleLabel(bmEp, candName)
                                || extractPartMarker(bmEp) != extractPartMarker(candName)
                                || isTrailerOrExtraName(bmEp) != isTrailerOrExtraName(candName)
                                || (bmEpNum > 0 && candNum != bmEpNum))) continue;
                int score = -1;

                // 1. Exact episode name match
                if (!bmEp.isEmpty() && bmEp.equalsIgnoreCase(candName)) {
                    score = 120 + lineBonus;
                } else {
                    // 2. Normalized episode number match (e.g. 第05集 <-> EP05 <-> S01E05 <-> 05)
                    if (bmEpNum > 0 && candNum == bmEpNum) {
                        score = 96 + lineBonus;
                        if (bmSeason > 0 && candSeason > 0) {
                            score += (bmSeason == candSeason) ? 10 : -45;
                        }
                    } else if ((alternative ? playableCount == 1 : lineCount == 1)
                            && (!alternative
                                    || !candName.isEmpty()
                                            && candNum <= 0
                                            && looksLikeMovieEpisode(candName))
                            && (bmMovieLike || !alternative && bmEp.isEmpty())) {
                        // 3. Single-stream movie match across sources
                        score = 82 + lineBonus;
                    } else if (!alternative
                            && bmIndex >= 0
                            && bmIndex == i
                            && (lineCount > 1 || bmIndex == 0)) {
                        // 4. Positional index fallback
                        score = (sameLine ? 72 : 50) + lineBonus;
                    }
                }

                if (score >= 40) {
                    matchedInLine++;
                    if (lineBest == null || score > lineBest.score)
                        lineBest = new EpisodeMatch(line, ep, score);
                }
            }
            if (lineBest != null
                    && (!alternative || matchedInLine == 1)
                    && (best == null || lineBest.score > best.score)) best = lineBest;
        }

        if (best != null) return best;

        // Final safe fallback for single-item movie entries when source renamed everything.
        if (!alternative && bmIndex == 0) {
            for (Cms.Line line : video.lines) {
                if (line != null && line.episodes != null && line.episodes.size() == 1) {
                    return new EpisodeMatch(line, line.episodes.get(0), 42);
                }
            }
        }
        return null;
    }

    static int scoreTitleMatch(WatchHistory.Entry entry, Cms.Video candidate) {
        if (entry == null || candidate == null) return 0;
        String rawTarget = entry.title == null ? "" : entry.title.trim();
        String rawCand = candidate.title == null ? "" : candidate.title.trim();
        if (rawTarget.isEmpty() || rawCand.isEmpty()) return 0;

        Cms.Video ref = new Cms.Video();
        ref.title = rawTarget;
        int base = TvCuratedHome.scoreSourceMatch(ref, candidate);

        String normTarget = normalizeTitle(rawTarget);
        String normCand = normalizeTitle(rawCand);
        if (!normTarget.isEmpty() && normTarget.equals(normCand)) {
            base = Math.max(base, 95);
        } else if (!normTarget.isEmpty()
                && !normCand.isEmpty()
                && (normCand.contains(normTarget) || normTarget.contains(normCand))) {
            int diff = Math.abs(normCand.length() - normTarget.length());
            if (diff <= 4) {
                base = Math.max(base, 78);
            }
        }

        int targetSeason = extractSeasonNumber(rawTarget);
        int candSeason = extractSeasonNumber(rawCand);
        if (targetSeason > 0 && candSeason > 0 && targetSeason != candSeason) {
            base -= 55;
        } else if ((targetSeason > 1 && candSeason <= 0) || (candSeason > 1 && targetSeason <= 0)) {
            base -= 35;
        }
        return Math.max(0, base);
    }

    static String normalizeTitle(String raw) {
        if (raw == null) return "";
        return TITLE_CLEAN_PATTERN.matcher(raw.trim().toLowerCase(Locale.ROOT)).replaceAll("");
    }

    static String cleanSearchTitle(String raw) {
        if (raw == null) return "";
        String cleaned =
                raw.trim()
                        .replaceAll(
                                "[【\\[（(][^】\\]）)]*(?:4[kK]|2160[pP]|1080[pP]|720[pP]|HDR|DV|杜比|臻彩|高码|国粤|双语|全集|合集|更新|完结|夸克|阿里|百度|迅雷|115|UC)[^】\\]）)]*[】\\]）)]",
                                " ")
                        .replaceAll(
                                "(?i)(?:\\b(?:2160|1080|720|480)p\\b|\\b(?:4k|8k|hdr10?|dv|h265|hevc)\\b|杜比视界|臻彩)",
                                " ")
                        .replaceAll("\\s+", " ")
                        .trim();
        return cleaned.isEmpty() ? raw.trim() : cleaned;
    }

    private static boolean looksLikeNetdiskLineName(String lineName) {
        if (lineName == null) return false;
        String lower = lineName.toLowerCase(Locale.ROOT);
        return lower.contains("夸克")
                || lower.contains("夸父")
                || lower.contains("阿里")
                || lower.contains("百度")
                || lower.contains("摆渡")
                || lower.contains("天翼")
                || lower.contains("115")
                || lower.contains("uc")
                || lower.contains("网盘");
    }

    private static int parsePositiveInt(String text) {
        if (text == null || text.isEmpty()) return -1;
        try {
            int val = Integer.parseInt(text.trim());
            return val > 0 ? val : -1;
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static int parseChineseNumeral(String cn) {
        if (cn == null || cn.isEmpty()) return -1;
        int total = 0;
        int current = 0;
        for (int i = 0; i < cn.length(); i++) {
            char c = cn.charAt(i);
            int d = chineseDigit(c);
            if (d >= 0) {
                current = d;
            } else if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (c == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
            } else {
                return -1;
            }
        }
        int result = total + current;
        return result > 0 ? result : -1;
    }

    private static int chineseDigit(char c) {
        switch (c) {
            case '零':
                return 0;
            case '一':
                return 1;
            case '二':
            case '两':
            case '兩':
                return 2;
            case '三':
                return 3;
            case '四':
                return 4;
            case '五':
                return 5;
            case '六':
                return 6;
            case '七':
                return 7;
            case '八':
                return 8;
            case '九':
                return 9;
            default:
                return -1;
        }
    }
}
