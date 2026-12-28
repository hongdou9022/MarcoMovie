// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;

import 'package:http/http.dart' as http;

import 'models.dart';
import 'series_scraper.dart';
import 'tmdb_service.dart';

/// Persisted per-favorite series airing/update tracking state.
///
/// Stored separately from `FavoriteEntry` so existing WebDAV/LAN favorites sync
/// payloads remain 100% backwards-compatible.
class FavoriteUpdateRecord {
  final String site;
  final String videoId;
  final String title;
  final String poster;
  final int knownEpisodeCount;
  final int latestEpisodeCount;
  final int totalEpisodeCount;
  final String latestEpisodeLabel;
  final String latestEpisodeName;
  final String latestAirDate;
  final String source; // 'tmdb' | 'douban'
  final bool isEnded;
  final int lastCheckedAtMs;
  final int dismissedEpisodeCount;

  const FavoriteUpdateRecord({
    required this.site,
    required this.videoId,
    required this.title,
    this.poster = '',
    this.knownEpisodeCount = 0,
    this.latestEpisodeCount = 0,
    this.totalEpisodeCount = 0,
    this.latestEpisodeLabel = '',
    this.latestEpisodeName = '',
    this.latestAirDate = '',
    this.source = '',
    this.isEnded = false,
    this.lastCheckedAtMs = 0,
    this.dismissedEpisodeCount = 0,
  });

  String get key => '$site\n$videoId';

  int get acknowledgedEpisodeCount =>
      math.max(knownEpisodeCount, dismissedEpisodeCount);

  bool get hasUnreadUpdate =>
      latestEpisodeCount > 0 && latestEpisodeCount > acknowledgedEpisodeCount;

  int get newEpisodeDelta =>
      hasUnreadUpdate ? (latestEpisodeCount - acknowledgedEpisodeCount) : 0;

  FavoriteUpdateRecord copyWith({
    String? title,
    String? poster,
    int? knownEpisodeCount,
    int? latestEpisodeCount,
    int? totalEpisodeCount,
    String? latestEpisodeLabel,
    String? latestEpisodeName,
    String? latestAirDate,
    String? source,
    bool? isEnded,
    int? lastCheckedAtMs,
    int? dismissedEpisodeCount,
  }) {
    return FavoriteUpdateRecord(
      site: site,
      videoId: videoId,
      title: title ?? this.title,
      poster: poster ?? this.poster,
      knownEpisodeCount: knownEpisodeCount ?? this.knownEpisodeCount,
      latestEpisodeCount: latestEpisodeCount ?? this.latestEpisodeCount,
      totalEpisodeCount: totalEpisodeCount ?? this.totalEpisodeCount,
      latestEpisodeLabel: latestEpisodeLabel ?? this.latestEpisodeLabel,
      latestEpisodeName: latestEpisodeName ?? this.latestEpisodeName,
      latestAirDate: latestAirDate ?? this.latestAirDate,
      source: source ?? this.source,
      isEnded: isEnded ?? this.isEnded,
      lastCheckedAtMs: lastCheckedAtMs ?? this.lastCheckedAtMs,
      dismissedEpisodeCount:
          dismissedEpisodeCount ?? this.dismissedEpisodeCount,
    );
  }

  Map<String, dynamic> toJson() => <String, dynamic>{
        'site': site,
        'videoId': videoId,
        'title': title,
        'poster': poster,
        'knownEpisodeCount': knownEpisodeCount,
        'latestEpisodeCount': latestEpisodeCount,
        'totalEpisodeCount': totalEpisodeCount,
        'latestEpisodeLabel': latestEpisodeLabel,
        'latestEpisodeName': latestEpisodeName,
        'latestAirDate': latestAirDate,
        'source': source,
        'isEnded': isEnded,
        'lastCheckedAtMs': lastCheckedAtMs,
        'dismissedEpisodeCount': dismissedEpisodeCount,
        'hasUnreadUpdate': hasUnreadUpdate,
        'newEpisodeDelta': newEpisodeDelta,
      };

  factory FavoriteUpdateRecord.fromJson(Map<String, dynamic> json) {
    return FavoriteUpdateRecord(
      site: (json['site'] ?? '').toString().trim(),
      videoId: (json['videoId'] ?? json['id'] ?? '').toString().trim(),
      title: (json['title'] ?? '').toString().trim(),
      poster: (json['poster'] ?? '').toString().trim(),
      knownEpisodeCount: (json['knownEpisodeCount'] as num?)?.toInt() ?? 0,
      latestEpisodeCount: (json['latestEpisodeCount'] as num?)?.toInt() ?? 0,
      totalEpisodeCount: (json['totalEpisodeCount'] as num?)?.toInt() ?? 0,
      latestEpisodeLabel: (json['latestEpisodeLabel'] ?? '').toString().trim(),
      latestEpisodeName: (json['latestEpisodeName'] ?? '').toString().trim(),
      latestAirDate: (json['latestAirDate'] ?? '').toString().trim(),
      source: (json['source'] ?? '').toString().trim(),
      isEnded: json['isEnded'] == true,
      lastCheckedAtMs: (json['lastCheckedAtMs'] as num?)?.toInt() ?? 0,
      dismissedEpisodeCount:
          (json['dismissedEpisodeCount'] as num?)?.toInt() ?? 0,
    );
  }
}

/// Remote airing status returned by TMDB or Douban for a favorited series.
class RemoteSeriesAiringStatus {
  final int latestEpisodeCount;
  final int totalEpisodeCount;
  final String latestEpisodeLabel;
  final String latestEpisodeName;
  final String latestAirDate;
  final String source; // 'tmdb' | 'douban'
  final bool isEnded;

  const RemoteSeriesAiringStatus({
    required this.latestEpisodeCount,
    this.totalEpisodeCount = 0,
    required this.latestEpisodeLabel,
    this.latestEpisodeName = '',
    this.latestAirDate = '',
    required this.source,
    this.isEnded = false,
  });
}

typedef FavoriteRemoteStatusFetcher = Future<RemoteSeriesAiringStatus?>
    Function(
  FavoriteEntry fav, {
  SeriesScrapeOverride? override,
});

/// Monitors favorited TV/anime/variety series against TMDB & Douban APIs so the
/// macOS home screen can surface new-episode alerts as soon as a new episode
/// airs.
class FavoriteUpdateService {
  FavoriteUpdateService._();

  static const Duration defaultAutoCheckCooldown = Duration(hours: 4);
  static const int maxConcurrentChecks = 2;

  static final RegExp _epProgressPattern = RegExp(
    r'(?:更新至|更至|更新到|连载至|连载到|全|共|第)\s*0*(\d{1,4})\s*[集话期]?',
    caseSensitive: false,
  );
  static final RegExp _epTagPattern = RegExp(
    r'\b(?:EP|E)\s*0*(\d{1,4})\b',
    caseSensitive: false,
  );
  static final RegExp _endedPattern = RegExp(
    r'(?:已完结|完结|全\s*\d+\s*[集话期]|共\s*\d+\s*[集话期]|全集)',
    caseSensitive: false,
  );
  static final RegExp _movieOnlyRemarksPattern = RegExp(
    r'^(?:hd|bd|tc|ts|4k|1080p|720p|正片|高清|超清|蓝光|国语|粤语|中字|未删减|抢先|原画|豆瓣\s*\d+(?:\.\d+)?)$',
    caseSensitive: false,
  );

  /// Extracts a numeric episode count from remarks or Douban `episodes_info`
  /// (e.g. `更新至18集` -> 18, `全24集` -> 24, `EP12` -> 12).
  static int extractEpisodeCountFromText(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return 0;
    final m1 = _epProgressPattern.firstMatch(trimmed);
    if (m1 != null) {
      final n = int.tryParse(m1.group(1) ?? '') ?? 0;
      if (n > 0 && n <= 2000) return n;
    }
    final m2 = _epTagPattern.firstMatch(trimmed);
    if (m2 != null) {
      final n = int.tryParse(m2.group(1) ?? '') ?? 0;
      if (n > 0 && n <= 2000) return n;
    }
    return 0;
  }

  static bool isEndedText(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return false;
    return _endedPattern.hasMatch(trimmed);
  }

  /// Heuristic filter to skip obvious single movies when checking series updates.
  static bool shouldSkipAsMovie(
    FavoriteEntry fav, {
    SeriesScrapeOverride? override,
    WatchHistoryEntry? history,
  }) {
    if (override != null && override.hasWorkBinding && !override.isTv) {
      return true;
    }
    // If watch history shows the user has watched past episode 1 or episode name
    // contains episode markers, it's definitely a series.
    if (history != null &&
        (history.index > 0 ||
            extractEpisodeCountFromText(history.episode) > 0)) {
      return false;
    }
    final remarks = fav.remarks.trim();
    if (extractEpisodeCountFromText(remarks) > 0) return false;
    if (remarks.contains('集') ||
        remarks.contains('期') ||
        remarks.contains('季') ||
        remarks.contains('连载') ||
        remarks.contains('更新')) {
      return false;
    }
    if (fav.title.contains('第') && fav.title.contains('季')) return false;
    if (TmdbArtworkService.inferPreferTv(fav.title, remarks, '')) return false;
    if (remarks.isNotEmpty && _movieOnlyRemarksPattern.hasMatch(remarks)) {
      return true;
    }
    return false;
  }

  /// Checks a batch of favorites against TMDB & Douban with concurrency and
  /// cooldown limits. Returns updated records for all tracked favorites.
  static Future<({List<FavoriteUpdateRecord> records, int checkedCount})>
      checkFavorites({
    required List<FavoriteEntry> favorites,
    required List<FavoriteUpdateRecord> existingRecords,
    required List<WatchHistoryEntry> watchHistory,
    SeriesScrapeOverride? Function(String siteKey, String videoId)?
        overrideLookup,
    FavoriteRemoteStatusFetcher? remoteFetcher,
    bool force = false,
    Duration cooldown = defaultAutoCheckCooldown,
    DateTime Function()? clock,
  }) async {
    final nowMs = (clock ?? DateTime.now)().millisecondsSinceEpoch;
    final byKey = <String, FavoriteUpdateRecord>{
      for (final r in existingRecords) r.key: r,
    };
    final historyByKey = <String, WatchHistoryEntry>{
      for (final h in watchHistory) h.key: h,
    };

    // Prune records for items no longer in favorites
    final favKeys = {for (final f in favorites) f.key};
    byKey.removeWhere((k, _) => !favKeys.contains(k));

    final toCheck = <FavoriteEntry>[];
    for (final fav in favorites) {
      final ov = overrideLookup?.call(fav.site, fav.id);
      final hist = historyByKey[fav.key];
      if (shouldSkipAsMovie(fav, override: ov, history: hist)) {
        continue;
      }
      final prev = byKey[fav.key];
      if (!force && prev != null) {
        if (prev.isEnded && !prev.hasUnreadUpdate) continue;
        if (nowMs - prev.lastCheckedAtMs < cooldown.inMilliseconds) continue;
      }
      toCheck.add(fav);
    }

    if (toCheck.isEmpty) {
      return (
        records: _sortedRecords(byKey.values),
        checkedCount: 0,
      );
    }

    final fetcher = remoteFetcher ?? fetchRemoteAiringStatus;
    var checkedCount = 0;
    var cursor = 0;

    Future<void> worker() async {
      while (true) {
        final idx = cursor++;
        if (idx >= toCheck.length) return;
        final fav = toCheck[idx];
        final ov = overrideLookup?.call(fav.site, fav.id);
        final hist = historyByKey[fav.key];
        try {
          final remote = await fetcher(fav, override: ov);
          checkedCount++;
          if (remote == null || remote.latestEpisodeCount <= 0) {
            final prev = byKey[fav.key];
            if (prev != null) {
              byKey[fav.key] = prev.copyWith(lastCheckedAtMs: nowMs);
            }
            continue;
          }

          final prev = byKey[fav.key];
          final watchedEp = _watchedEpisodeBaseline(hist);
          final remarksEp = extractEpisodeCountFromText(fav.remarks);
          final existingBaseline = math.max(remarksEp, watchedEp);

          int nextKnown;
          int nextDismissed;
          if (prev != null) {
            nextKnown = math.max(prev.knownEpisodeCount, watchedEp);
            nextDismissed = prev.dismissedEpisodeCount;
          } else {
            // First check for this favorite:
            // If remarks or watch history already recorded a lower episode count
            // than what has now aired on TMDB/Douban, surface the update immediately!
            // Otherwise establish the current count as baseline to avoid day-1 noise.
            if (existingBaseline > 0 &&
                remote.latestEpisodeCount > existingBaseline) {
              nextKnown = existingBaseline;
            } else {
              nextKnown = remote.latestEpisodeCount;
            }
            nextDismissed = 0;
          }

          byKey[fav.key] = FavoriteUpdateRecord(
            site: fav.site,
            videoId: fav.id,
            title: fav.title,
            poster: fav.poster,
            knownEpisodeCount: nextKnown,
            latestEpisodeCount: remote.latestEpisodeCount,
            totalEpisodeCount: remote.totalEpisodeCount,
            latestEpisodeLabel: remote.latestEpisodeLabel,
            latestEpisodeName: remote.latestEpisodeName,
            latestAirDate: remote.latestAirDate,
            source: remote.source,
            isEnded: remote.isEnded,
            lastCheckedAtMs: nowMs,
            dismissedEpisodeCount: nextDismissed,
          );
        } catch (_) {
          // Ignore transient per-item network errors; try again on next window.
        }
      }
    }

    final workerCount = math.min(maxConcurrentChecks, toCheck.length);
    await Future.wait(List.generate(workerCount, (_) => worker()));

    return (
      records: _sortedRecords(byKey.values),
      checkedCount: checkedCount,
    );
  }

  static int _watchedEpisodeBaseline(WatchHistoryEntry? hist) {
    if (hist == null) return 0;
    final fromName = extractEpisodeCountFromText(hist.episode);
    if (fromName > 0) return fromName;
    if (hist.index >= 0 && (hist.position > 0 || hist.duration > 0)) {
      return hist.index + 1;
    }
    return 0;
  }

  static List<FavoriteUpdateRecord> _sortedRecords(
    Iterable<FavoriteUpdateRecord> items,
  ) {
    final list = items.toList();
    list.sort((a, b) {
      if (a.hasUnreadUpdate != b.hasUnreadUpdate) {
        return a.hasUnreadUpdate ? -1 : 1;
      }
      if (a.newEpisodeDelta != b.newEpisodeDelta) {
        return b.newEpisodeDelta.compareTo(a.newEpisodeDelta);
      }
      return b.lastCheckedAtMs.compareTo(a.lastCheckedAtMs);
    });
    return list;
  }

  /// Queries TMDB first (when configured) and falls back to Douban TV API.
  static Future<RemoteSeriesAiringStatus?> fetchRemoteAiringStatus(
    FavoriteEntry fav, {
    SeriesScrapeOverride? override,
  }) async {
    final queryTitle = (override != null &&
            override.matchedTitle.trim().isNotEmpty)
        ? override.matchedTitle.trim()
        : SeriesScraper.cleanSearchTitle(fav.title);
    final effectiveTitle =
        queryTitle.isNotEmpty ? queryTitle : fav.title.trim();
    final effectiveYear = override?.matchedYear.trim() ?? '';
    if (effectiveTitle.isEmpty) return null;

    // 1. TMDB TV airing status (most accurate `last_episode_to_air`, no anti-bot issues)
    if (TmdbArtworkService.currentConfig.isConfigured) {
      try {
        final boundTmdbId = (override != null && override.source == 'tmdb')
            ? int.tryParse(override.subjectId.trim())
            : null;
        final tmdbStatus = await TmdbArtworkService.instance
            .fetchTvUpdateStatus(
              title: effectiveTitle,
              year: effectiveYear,
              tmdbId: boundTmdbId,
            )
            .timeout(const Duration(seconds: 7));
        if (tmdbStatus != null && tmdbStatus.latestEpisodeCount > 0) {
          final label = tmdbStatus.isEnded
              ? '已完结 · 共 ${tmdbStatus.latestEpisodeCount} 集'
              : (tmdbStatus.latestSeasonNumber > 1
                  ? '第${tmdbStatus.latestSeasonNumber}季 · 更新至第 ${tmdbStatus.latestEpisodeInSeason} 集'
                  : '更新至第 ${tmdbStatus.latestEpisodeCount} 集');
          return RemoteSeriesAiringStatus(
            latestEpisodeCount: tmdbStatus.latestEpisodeCount,
            totalEpisodeCount: tmdbStatus.totalEpisodeCount,
            latestEpisodeLabel: label,
            latestEpisodeName: tmdbStatus.latestEpisodeName,
            latestAirDate: tmdbStatus.latestAirDate,
            source: 'tmdb',
            isEnded: tmdbStatus.isEnded,
          );
        }
      } catch (_) {}
    }

    // 2. Douban TV API fallback (`m.douban.com/rexxar/api/v2/tv/{id}`)
    try {
      String doubanId = (override != null && override.source == 'douban')
          ? override.subjectId.trim()
          : '';
      if (doubanId.isEmpty) {
        final cands = await SeriesScraper.searchCandidates(
          effectiveTitle,
          filter: 'series',
        ).timeout(const Duration(seconds: 6));
        final doubanCand =
            cands.where((c) => c.source == 'douban' && c.isTv).firstOrNull;
        if (doubanCand != null) {
          doubanId = doubanCand.subjectId.trim();
        }
      }
      if (doubanId.isNotEmpty) {
        final resp = await http.get(
          Uri.parse('https://m.douban.com/rexxar/api/v2/tv/$doubanId'),
          headers: <String, String>{
            'User-Agent':
                'Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1',
            'Referer': 'https://m.douban.com/movie/subject/$doubanId/',
            'Accept': 'application/json',
          },
        ).timeout(const Duration(seconds: 6));
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
          final decoded = jsonDecode(resp.body);
          if (decoded is Map) {
            final episodesInfo = (decoded['episodes_info'] ?? '').toString().trim();
            final totalEps = (decoded['episodes_count'] as num?)?.toInt() ?? 0;
            final infoCount = extractEpisodeCountFromText(episodesInfo);
            final endedFromInfo = isEndedText(episodesInfo);
            final isReleased = decoded['is_released'] == true;
            // When `episodes_info` is empty on an already-released completed series,
            // fall back to `episodes_count`.
            final latestCount = infoCount > 0
                ? infoCount
                : (isReleased && totalEps > 0 ? totalEps : 0);
            if (latestCount > 0) {
              final ended = endedFromInfo ||
                  (totalEps > 0 && latestCount >= totalEps && episodesInfo.isEmpty);
              final label = episodesInfo.isNotEmpty
                  ? episodesInfo
                  : (ended ? '已完结 · 共 $latestCount 集' : '更新至第 $latestCount 集');
              return RemoteSeriesAiringStatus(
                latestEpisodeCount: latestCount,
                totalEpisodeCount: totalEps,
                latestEpisodeLabel: label,
                source: 'douban',
                isEnded: ended,
              );
            }
          }
        }
      }
    } catch (_) {}

    return null;
  }
}
