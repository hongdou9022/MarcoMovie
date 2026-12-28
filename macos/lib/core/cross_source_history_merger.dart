// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'models.dart';
import 'series_scraper.dart';

/// Pure-Dart cross-source watch-history identity resolver, display merger,
/// and episode resume matcher aligned with Android's `CrossSourceHistoryMerger`.
///
/// Unifies watch progress across different playback sources (e.g. a CMS source
/// and a 4K netdisk source) using a strict 3-tier identity hierarchy:
/// 1. Canonical TMDB media identity (`movie:<id>` / `tv:<id>`, with season guard)
/// 2. Canonical Douban subject ID (`doubanId`)
/// 3. Conservative normalized base-title + explicit-season fallback with strict
///    length, year, season, and hard-conflict guards.
class CrossSourceHistoryMerger {
  CrossSourceHistoryMerger._();

  static const int matchNone = 0;
  static const int matchTitle = 1;
  static const int matchDouban = 2;
  static const int matchTmdb = 3;

  static final RegExp _editionBracketRe = RegExp(
    r'(?:\s*[（(【\[]\s*(?:沪语版|粤语版|国语版|原声版|台配版|日配版|剧版|电视剧版|动画版|真人版|未删减版?|加长版|导演剪辑版|导剪版|修复版|精编版|纯享版|贺岁版|典藏版|蓝光原盘|原盘|高码率?|杜比视界|臻彩)\s*[）)】\]])',
  );

  static final RegExp _editionTailRe = RegExp(
    r'(?:\s+(?:沪语版|粤语版|国语版|原声版|台配版|日配版|未删减版?|加长版|导演剪辑版|导剪版|修复版|精编版|纯享版|蓝光原盘|原盘|高码率?|全\d+集|更新至\d+集?))+$',
  );

  static bool isExcludedSite(String? siteKey) {
    final k = (siteKey ?? '').trim().toLowerCase();
    return k.isEmpty || k == 'live' || k == 'offline' || k == 'local_download';
  }

  static bool _hasSufficientTitleLength(String normalizedTitle) {
    if (normalizedTitle.isEmpty) return false;
    var cjkCount = 0;
    var alnumCount = 0;
    for (final code in normalizedTitle.runes) {
      if (code >= 0x4E00 && code <= 0x9FFF) {
        cjkCount++;
      } else if ((code >= 0x61 && code <= 0x7A) ||
          (code >= 0x30 && code <= 0x39)) {
        alnumCount++;
      }
    }
    return cjkCount >= 2 || (cjkCount >= 1 && alnumCount >= 2) || alnumCount >= 4;
  }

  static int _parseChineseOrArabicSeason(String token) {
    final t = token.trim();
    final direct = int.tryParse(t);
    if (direct != null) return direct;
    const map = <String, int>{
      '一': 1,
      '二': 2,
      '两': 2,
      '三': 3,
      '四': 4,
      '五': 5,
      '六': 6,
      '七': 7,
      '八': 8,
      '九': 9,
      '十': 10,
      '十一': 11,
      '十二': 12,
      '十三': 13,
      '十四': 14,
      '十五': 15,
      '十六': 16,
      '十七': 17,
      '十八': 18,
      '十九': 19,
      '二十': 20,
    };
    return map[t] ?? 0;
  }

  static int _extractSeasonFromText(String raw) {
    final s = raw.trim();
    if (s.isEmpty) return 0;
    final en = RegExp(
      r'(?:^|[\s._\-\[\(【（])(?:Season[\s._\-]*0*(\d{1,2})|[Ss]0*(\d{1,2})(?=[Ee]\d|[\s._\-\]\)】）]|$))',
      caseSensitive: false,
    ).firstMatch(s);
    if (en != null) {
      final n = int.tryParse(en.group(1) ?? en.group(2) ?? '') ?? 0;
      if (n > 0 && n <= 50) return n;
    }
    final cn = RegExp(r'第\s*([0-9一二三四五六七八九十两]{1,3})\s*[季部]')
        .firstMatch(s);
    if (cn != null) {
      final n = _parseChineseOrArabicSeason(cn.group(1)!);
      if (n > 0 && n <= 50) return n;
    }
    return 0;
  }

  static int _parseYearInt(String year) {
    if (year.length != 4) return 0;
    return int.tryParse(year) ?? 0;
  }

  static WorkIdentity extractIdentityFromEntry(WatchHistoryEntry entry) {
    if (isExcludedSite(entry.site)) {
      return const WorkIdentity.ineligible();
    }
    return buildIdentity(
      rawTitle: entry.title,
      rawLine: entry.line,
      rawEpisode: entry.episode,
      rawTmdbKey: entry.tmdbKey,
      rawDoubanId: entry.doubanId,
      rawYear: entry.mediaYear,
    );
  }

  static WorkIdentity buildIdentity({
    required String rawTitle,
    String rawLine = '',
    String rawEpisode = '',
    String rawTmdbKey = '',
    String rawDoubanId = '',
    String rawYear = '',
  }) {
    final cleanTmdb = WatchHistoryEntry.sanitizeTmdbKey(rawTmdbKey);
    final cleanDouban = WatchHistoryEntry.sanitizeDoubanId(rawDoubanId);
    var cleanYear = WatchHistoryEntry.sanitizeMediaYear(rawYear);

    var cleanedTitle = SeriesScraper.cleanSearchTitle(rawTitle);
    var editionCleaned = cleanedTitle
        .replaceAll(_editionBracketRe, '')
        .replaceAll(_editionTailRe, '')
        .trim();
    if (editionCleaned.isEmpty) {
      editionCleaned = cleanedTitle;
    }

    var season = _extractSeasonFromText(editionCleaned);
    if (season <= 0) {
      season = _extractSeasonFromText(rawTitle);
    }
    if (cleanYear.isEmpty) {
      cleanYear = WatchHistoryEntry.sanitizeMediaYear(rawTitle);
    }
    if (season <= 0) {
      final epSeason = _extractSeasonFromText(rawEpisode);
      if (epSeason > 0) {
        season = epSeason;
      } else {
        final lineSeason = _extractSeasonFromText(rawLine);
        if (lineSeason > 0) {
          season = lineSeason;
        }
      }
    }

    final normBase = SeriesScraper.normalizeWorkCoreTitle(editionCleaned);
    final eligible = cleanTmdb.isNotEmpty ||
        cleanDouban.isNotEmpty ||
        _hasSufficientTitleLength(normBase);
    return WorkIdentity(
      tmdbKey: cleanTmdb,
      doubanId: cleanDouban,
      normalizedBaseTitle: normBase,
      explicitSeason: season,
      year: cleanYear,
      eligible: eligible,
    );
  }

  /// Evaluates whether two [WorkIdentity] values refer to the same canonical
  /// work across playback sources.
  static int matchKind(WorkIdentity a, WorkIdentity b) {
    if (!a.eligible || !b.eligible) return matchNone;
    if (a.tmdbKey.isNotEmpty &&
        b.tmdbKey.isNotEmpty &&
        a.tmdbKey != b.tmdbKey) {
      return matchNone;
    }
    if (a.doubanId.isNotEmpty &&
        b.doubanId.isNotEmpty &&
        a.doubanId != b.doubanId) {
      return matchNone;
    }
    // Tier 1: TMDB canonical ID match
    if (a.tmdbKey.isNotEmpty && a.tmdbKey == b.tmdbKey) {
      if (a.tmdbKey.startsWith('tv:') &&
          a.explicitSeason > 0 &&
          b.explicitSeason > 0 &&
          a.explicitSeason != b.explicitSeason) {
        return matchNone;
      }
      return matchTmdb;
    }
    // Tier 2: Douban canonical subject ID match
    if (a.doubanId.isNotEmpty && a.doubanId == b.doubanId) {
      return matchDouban;
    }
    // Tier 3: Conservative normalized title + season + year match
    if (!_hasSufficientTitleLength(a.normalizedBaseTitle) ||
        a.normalizedBaseTitle != b.normalizedBaseTitle) {
      return matchNone;
    }
    final ya = _parseYearInt(a.year);
    final yb = _parseYearInt(b.year);
    if (ya > 0 && yb > 0 && (ya - yb).abs() >= 2) {
      return matchNone;
    }
    if (a.explicitSeason > 0 &&
        b.explicitSeason > 0 &&
        a.explicitSeason != b.explicitSeason) {
      return matchNone;
    }
    if ((a.explicitSeason > 1 && b.explicitSeason == 0) ||
        (b.explicitSeason > 1 && a.explicitSeason == 0)) {
      return matchNone;
    }
    return matchTitle;
  }

  static bool _hasHardConflict(WorkIdentity a, WorkIdentity b) {
    if (a.tmdbKey.isNotEmpty &&
        b.tmdbKey.isNotEmpty &&
        a.tmdbKey != b.tmdbKey) {
      return true;
    }
    if (a.doubanId.isNotEmpty &&
        b.doubanId.isNotEmpty &&
        a.doubanId != b.doubanId) {
      return true;
    }
    if (a.explicitSeason > 0 &&
        b.explicitSeason > 0 &&
        a.explicitSeason != b.explicitSeason) {
      return true;
    }
    final ya = _parseYearInt(a.year);
    final yb = _parseYearInt(b.year);
    return ya > 0 && yb > 0 && (ya - yb).abs() >= 2;
  }

  static int _findRoot(List<int> parent, int x) {
    var cur = x;
    while (parent[cur] != cur) {
      parent[cur] = parent[parent[cur]];
      cur = parent[cur];
    }
    return cur;
  }

  static bool _isEntryNewer(WatchHistoryEntry cand, WatchHistoryEntry cur) {
    if (cand.updated != cur.updated) return cand.updated > cur.updated;
    return cand.position > cur.position;
  }

  static WatchHistoryEntry _backfillFromSibling(
    WatchHistoryEntry dst,
    WatchHistoryEntry sibling,
  ) {
    final nextPoster =
        dst.poster.trim().isEmpty && sibling.poster.trim().isNotEmpty
            ? sibling.poster
            : dst.poster;
    final nextTitle =
        dst.title.trim().isEmpty && sibling.title.trim().isNotEmpty
            ? sibling.title
            : dst.title;
    final nextTmdb = WatchHistoryEntry.sanitizeTmdbKey(dst.tmdbKey).isEmpty
        ? WatchHistoryEntry.sanitizeTmdbKey(sibling.tmdbKey)
        : dst.tmdbKey;
    final nextDouban =
        WatchHistoryEntry.sanitizeDoubanId(dst.doubanId).isEmpty
            ? WatchHistoryEntry.sanitizeDoubanId(sibling.doubanId)
            : dst.doubanId;
    final nextYear =
        WatchHistoryEntry.sanitizeMediaYear(dst.mediaYear).isEmpty
            ? WatchHistoryEntry.sanitizeMediaYear(sibling.mediaYear)
            : dst.mediaYear;
    if (nextPoster == dst.poster &&
        nextTitle == dst.title &&
        nextTmdb == dst.tmdbKey &&
        nextDouban == dst.doubanId &&
        nextYear == dst.mediaYear) {
      return dst;
    }
    return dst.copyWith(
      poster: nextPoster,
      title: nextTitle,
      tmdbKey: nextTmdb,
      doubanId: nextDouban,
      mediaYear: nextYear,
    );
  }

  /// Collapses entries for the same canonical work across different playback
  /// sources into one newest-first display entry per show/movie.
  static List<WatchHistoryEntry> collapseForDisplay(
    List<WatchHistoryEntry> rawEntries, {
    required bool mergeAcrossSources,
  }) {
    if (!mergeAcrossSources || rawEntries.length <= 1) {
      return List<WatchHistoryEntry>.from(rawEntries);
    }
    final n = rawEntries.length;
    final ids = List<WorkIdentity>.generate(
      n,
      (i) => extractIdentityFromEntry(rawEntries[i]),
      growable: false,
    );
    final parent = List<int>.generate(n, (i) => i, growable: false);

    for (var i = 0; i < n; i++) {
      if (!ids[i].eligible) continue;
      for (var j = i + 1; j < n; j++) {
        if (!ids[j].eligible) continue;
        if (matchKind(ids[i], ids[j]) == matchNone) continue;
        final ri = _findRoot(parent, i);
        final rj = _findRoot(parent, j);
        if (ri == rj) continue;
        var conflict = false;
        for (var a = 0; a < n && !conflict; a++) {
          if (_findRoot(parent, a) != ri) continue;
          for (var b = 0; b < n; b++) {
            if (_findRoot(parent, b) != rj) continue;
            if (_hasHardConflict(ids[a], ids[b])) {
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

    final groups = <int, List<WatchHistoryEntry>>{};
    for (var i = 0; i < n; i++) {
      final r = _findRoot(parent, i);
      groups.putIfAbsent(r, () => <WatchHistoryEntry>[]).add(rawEntries[i]);
    }

    final out = <WatchHistoryEntry>[];
    for (final bucket in groups.values) {
      WatchHistoryEntry? winner;
      for (final cand in bucket) {
        if (winner == null || _isEntryNewer(cand, winner)) {
          winner = cand;
        }
      }
      if (winner == null) continue;
      var merged = winner;
      for (final sibling in bucket) {
        if (sibling.key != merged.key) {
          merged = _backfillFromSibling(merged, sibling);
        }
      }
      out.add(merged);
    }
    out.sort((a, b) => b.updated.compareTo(a.updated));
    return out;
  }

  /// Returns all raw entries in the same merged group as `(siteKey, videoId)`
  /// so deleting a merged history card removes every underlying source row.
  static List<WatchHistoryEntry> matchingEntriesForRemoval(
    List<WatchHistoryEntry> rawEntries, {
    required String siteKey,
    required String videoId,
    required bool mergeAcrossSources,
  }) {
    if (rawEntries.isEmpty) return const <WatchHistoryEntry>[];
    final targetIdx = rawEntries.indexWhere(
      (e) => e.site == siteKey && e.id == videoId,
    );
    if (targetIdx < 0) return const <WatchHistoryEntry>[];
    final target = rawEntries[targetIdx];
    if (!mergeAcrossSources || rawEntries.length <= 1) {
      return <WatchHistoryEntry>[target];
    }

    final n = rawEntries.length;
    final ids = List<WorkIdentity>.generate(
      n,
      (i) => extractIdentityFromEntry(rawEntries[i]),
      growable: false,
    );
    if (!ids[targetIdx].eligible) {
      return <WatchHistoryEntry>[target];
    }
    final parent = List<int>.generate(n, (i) => i, growable: false);
    for (var i = 0; i < n; i++) {
      if (!ids[i].eligible) continue;
      for (var j = i + 1; j < n; j++) {
        if (!ids[j].eligible) continue;
        if (matchKind(ids[i], ids[j]) == matchNone) continue;
        final ri = _findRoot(parent, i);
        final rj = _findRoot(parent, j);
        if (ri == rj) continue;
        var conflict = false;
        for (var a = 0; a < n && !conflict; a++) {
          if (_findRoot(parent, a) != ri) continue;
          for (var b = 0; b < n; b++) {
            if (_findRoot(parent, b) != rj) continue;
            if (_hasHardConflict(ids[a], ids[b])) {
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
    final targetRoot = _findRoot(parent, targetIdx);
    return <WatchHistoryEntry>[
      for (var i = 0; i < n; i++)
        if (_findRoot(parent, i) == targetRoot) rawEntries[i],
    ];
  }

  /// Finds the freshest bookmark for `(siteKey, videoId)`, checking exact
  /// same-source history first and comparing against canonical cross-source
  /// matches when [mergeAcrossSources] is enabled.
  static BookmarkMatchResult? findBestBookmarkForVideo(
    List<WatchHistoryEntry> allHistory, {
    required String siteKey,
    required String videoId,
    required String title,
    String tmdbKey = '',
    String doubanId = '',
    String year = '',
    required bool mergeAcrossSources,
  }) {
    if (allHistory.isEmpty || siteKey.isEmpty || videoId.isEmpty) return null;
    WatchHistoryEntry? sameSource;
    for (final e in allHistory) {
      if (e.site == siteKey && e.id == videoId) {
        sameSource = e;
        break;
      }
    }
    if (!mergeAcrossSources || isExcludedSite(siteKey)) {
      return sameSource == null
          ? null
          : BookmarkMatchResult(
              bookmark: sameSource,
              fromCrossSource: false,
              matchKind: matchNone,
            );
    }

    final targetId = buildIdentity(
      rawTitle: title,
      rawTmdbKey: tmdbKey,
      rawDoubanId: doubanId,
      rawYear: year,
    );
    if (!targetId.eligible) {
      return sameSource == null
          ? null
          : BookmarkMatchResult(
              bookmark: sameSource,
              fromCrossSource: false,
              matchKind: matchNone,
            );
    }

    WatchHistoryEntry? bestCross;
    var bestCrossKind = matchNone;
    for (final cand in allHistory) {
      if (isExcludedSite(cand.site)) continue;
      if (cand.site == siteKey && cand.id == videoId) continue;
      final kind = matchKind(targetId, extractIdentityFromEntry(cand));
      if (kind == matchNone) continue;
      if (bestCross == null ||
          cand.updated > bestCross.updated ||
          (cand.updated == bestCross.updated && kind > bestCrossKind) ||
          (cand.updated == bestCross.updated &&
              kind == bestCrossKind &&
              cand.position > bestCross.position)) {
        bestCross = cand;
        bestCrossKind = kind;
      }
    }

    if (bestCross != null &&
        (sameSource == null || bestCross.updated > sameSource.updated)) {
      final merged = sameSource != null
          ? _backfillFromSibling(bestCross, sameSource)
          : bestCross;
      return BookmarkMatchResult(
        bookmark: merged,
        fromCrossSource: true,
        matchKind: bestCrossKind,
      );
    }
    if (sameSource != null) {
      final merged = bestCross != null
          ? _backfillFromSibling(sameSource, bestCross)
          : sameSource;
      return BookmarkMatchResult(
        bookmark: merged,
        fromCrossSource: false,
        matchKind: matchNone,
      );
    }
    return null;
  }

  static bool _isTrailerOrPreview(String text) {
    final lower = text.toLowerCase();
    return lower.contains('预告') ||
        lower.contains('花絮') ||
        lower.contains('彩蛋') ||
        lower.contains('先导') ||
        lower.contains('pv') ||
        lower.contains('trailer') ||
        lower.contains('teaser');
  }

  /// Checks whether [cand] (from another source or another line) refers to the
  /// exact same episode being opened so its playback timestamp can safely be
  /// carried over across sources.
  static int resolveCrossSourceEpisodeResumeMs({
    required WatchHistoryEntry cand,
    required String candidateEpisodeName,
    String candidateEpisodeUrl = '',
    required int candidateIndex,
    int? candidateEpisodeNumber,
    int? candidateSeasonNumber,
    int totalEpisodesInLine = 0,
  }) {
    final resumeMs = cand.resumePosition;
    if (resumeMs <= 0) return 0;

    // Never bleed main-episode progress into trailers/previews or vice-versa.
    if (_isTrailerOrPreview(candidateEpisodeName) !=
        _isTrailerOrPreview(cand.episode)) {
      return 0;
    }

    // 1. Canonical media / episode fingerprint match (e.g. same netdisk file on another site)
    if (candidateEpisodeUrl.trim().isNotEmpty) {
      final candMid = WatchHistoryEntry.mediaIdentityForUrl(candidateEpisodeUrl);
      if (candMid.isNotEmpty && candMid == cand.episodeMediaId) {
        return resumeMs;
      }
      final candEpk = WatchHistoryEntry.stableEpisodeKey(candidateEpisodeUrl);
      if (candEpk.isNotEmpty && candEpk == cand.episodeKey) {
        return resumeMs;
      }
    }

    // 2. Explicit episode number match (with season guard)
    final savedEp = WatchHistoryEntry.extractEpisodeNumber(cand.episode);
    final targetEp = (candidateEpisodeNumber != null && candidateEpisodeNumber > 0)
        ? candidateEpisodeNumber
        : WatchHistoryEntry.extractEpisodeNumber(candidateEpisodeName);
    if (savedEp != null && targetEp != null) {
      if (savedEp != targetEp) return 0;
      final savedSeason = _extractSeasonFromText(cand.episode) > 0
          ? _extractSeasonFromText(cand.episode)
          : _extractSeasonFromText(cand.title);
      final targetSeason =
          (candidateSeasonNumber != null && candidateSeasonNumber > 0)
              ? candidateSeasonNumber
              : _extractSeasonFromText(candidateEpisodeName);
      if (savedSeason > 0 && targetSeason > 0 && savedSeason != targetSeason) {
        return 0;
      }
      return resumeMs;
    }

    // 3. Single-episode movie match (both sides are feature films without episode numbers)
    if (savedEp == null &&
        targetEp == null &&
        totalEpisodesInLine <= 1 &&
        candidateIndex == 0 &&
        cand.index == 0) {
      return resumeMs;
    }

    // 4. Exact non-generic episode label match (e.g. "特别篇" / "OVA1")
    final normSaved = cand.episode.trim().toLowerCase();
    final normTarget = candidateEpisodeName.trim().toLowerCase();
    if (normSaved.isNotEmpty &&
        normSaved == normTarget &&
        !WatchHistoryEntry.isGenericEpisodeLabel(normSaved)) {
      return resumeMs;
    }
    return 0;
  }

  /// Resolves the freshest resume position for a specific episode being played,
  /// unifying same-source exact matches with cross-source / cross-line merged
  /// bookmarks.
  static EpisodeResumeMatch? findBestBookmarkForEpisode(
    List<WatchHistoryEntry> allHistory, {
    required String siteKey,
    required String videoId,
    required String title,
    required String lineName,
    required String episodeName,
    String episodeUrl = '',
    required int episodeIndex,
    int? episodeNumber,
    int? seasonNumber,
    int totalEpisodesInLine = 0,
    String tmdbKey = '',
    String doubanId = '',
    String year = '',
    required bool mergeAcrossSources,
  }) {
    if (allHistory.isEmpty ||
        siteKey.isEmpty ||
        videoId.isEmpty ||
        isExcludedSite(siteKey)) {
      return null;
    }
    WatchHistoryEntry? sameExact;
    WatchHistoryEntry? sameSiteEntry;
    for (final entry in allHistory) {
      if (entry.site == siteKey && entry.id == videoId) {
        sameSiteEntry = entry;
        if (entry.matchesEpisode(
          candidateLineName: lineName,
          candidateEpisodeName: episodeName,
          candidateEpisodeUrl: episodeUrl,
          candidateIndex: episodeIndex,
          candidateEpisodeNumber: episodeNumber,
          candidateSeasonNumber: seasonNumber,
        )) {
          sameExact = entry;
        }
        break;
      }
    }
    if (!mergeAcrossSources) {
      if (sameExact == null || sameExact.resumePosition <= 0) return null;
      return EpisodeResumeMatch(
        bookmark: sameExact,
        resumePositionMs: sameExact.resumePosition,
        fromCrossSource: false,
        matchKind: matchNone,
      );
    }

    final targetId = buildIdentity(
      rawTitle: title,
      rawTmdbKey: tmdbKey,
      rawDoubanId: doubanId,
      rawYear: year,
    );
    WatchHistoryEntry? bestCross;
    var bestCrossResume = 0;
    var bestCrossKind = matchNone;

    if (targetId.eligible) {
      for (final cand in allHistory) {
        if (isExcludedSite(cand.site)) continue;
        if (sameExact != null && cand.key == sameExact.key) continue;
        final sameSiteDiffLine = cand.site == siteKey && cand.id == videoId;
        final int kind;
        if (sameSiteDiffLine) {
          kind = matchTmdb;
        } else {
          kind = matchKind(targetId, extractIdentityFromEntry(cand));
          if (kind == matchNone) continue;
        }
        final resumeMs = resolveCrossSourceEpisodeResumeMs(
          cand: cand,
          candidateEpisodeName: episodeName,
          candidateEpisodeUrl: episodeUrl,
          candidateIndex: episodeIndex,
          candidateEpisodeNumber: episodeNumber,
          candidateSeasonNumber: seasonNumber,
          totalEpisodesInLine: totalEpisodesInLine,
        );
        if (resumeMs <= 0) continue;
        if (bestCross == null ||
            cand.updated > bestCross.updated ||
            (cand.updated == bestCross.updated && kind > bestCrossKind)) {
          bestCross = cand;
          bestCrossResume = resumeMs;
          bestCrossKind = kind;
        }
      }
    }

    if (bestCross != null &&
        (sameExact == null || bestCross.updated > sameExact.updated)) {
      final merged = sameSiteEntry != null
          ? _backfillFromSibling(bestCross, sameSiteEntry)
          : bestCross;
      return EpisodeResumeMatch(
        bookmark: merged,
        resumePositionMs: bestCrossResume,
        fromCrossSource: true,
        matchKind: bestCrossKind,
      );
    }
    if (sameExact != null && sameExact.resumePosition > 0) {
      return EpisodeResumeMatch(
        bookmark: sameExact,
        resumePositionMs: sameExact.resumePosition,
        fromCrossSource: false,
        matchKind: matchNone,
      );
    }
    return null;
  }

  static String matchBadgeLabel(int kind) {
    switch (kind) {
      case matchTmdb:
        return 'TMDB';
      case matchDouban:
        return '豆瓣';
      case matchTitle:
        return '同名';
      default:
        return '';
    }
  }
}

class WorkIdentity {
  final String tmdbKey;
  final String doubanId;
  final String normalizedBaseTitle;
  final int explicitSeason;
  final String year;
  final bool eligible;

  const WorkIdentity({
    required this.tmdbKey,
    required this.doubanId,
    required this.normalizedBaseTitle,
    required this.explicitSeason,
    required this.year,
    required this.eligible,
  });

  const WorkIdentity.ineligible()
      : tmdbKey = '',
        doubanId = '',
        normalizedBaseTitle = '',
        explicitSeason = 0,
        year = '',
        eligible = false;
}

class BookmarkMatchResult {
  final WatchHistoryEntry bookmark;
  final bool fromCrossSource;
  final int matchKind;

  const BookmarkMatchResult({
    required this.bookmark,
    required this.fromCrossSource,
    required this.matchKind,
  });
}

class EpisodeResumeMatch {
  final WatchHistoryEntry bookmark;
  final int resumePositionMs;
  final bool fromCrossSource;
  final int matchKind;

  const EpisodeResumeMatch({
    required this.bookmark,
    required this.resumePositionMs,
    required this.fromCrossSource,
    required this.matchKind,
  });
}
