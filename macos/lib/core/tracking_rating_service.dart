// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:collection';
import 'dart:convert';
import 'dart:io';

import 'package:http/http.dart' as http;

import 'favorite_update_service.dart';
import 'models.dart';
import 'series_scraper.dart';
import '../ui/poster_image.dart';

/// Multi-platform ratings aggregator (TMDB, Douban, Bangumi, IMDb,
/// RottenTomatoes Critics/Audience, Metacritic, Trakt via MDBList) and Weekly
/// Airing / Follow Calendar client (Bangumi weekly schedule + optional user
/// Bangumi watching collection + optional Trakt personal calendar).
///
/// Zero built-in credentials: Bangumi public ratings & weekly broadcast
/// schedule work out-of-the-box; MDBList / Trakt / Bangumi personal collection
/// activate only when the user supplies their own keys/username.
class TrackingRatingService {
  TrackingRatingService._();

  static const Duration _mdblistCacheTtl = Duration(hours: 24);
  static const Duration _calendarCacheTtl = Duration(minutes: 30);
  static const int _mdblistMemCacheMax = 64;
  static const String _mdblistCacheDirName = 'mdblist_ratings_v2';
  static const String _bgmUserAgent =
      'Pilipala9919/MarcoMovie (https://github.com/Pilipala9919/MarcoMovie)';

  static final LinkedHashMap<String, ({String rawJson, int fetchedAtMs})>
      _mdblistMemCache =
      LinkedHashMap<String, ({String rawJson, int fetchedAtMs})>();

  static List<FollowCalendarEntry>? _calendarCache;
  static int _calendarFetchedAtMs = 0;
  static String _calendarCacheSignature = '';

  static String _normalizeMdblistBase(String baseUrl) {
    var base = baseUrl.trim().isEmpty ? 'https://api.mdblist.com' : baseUrl.trim();
    while (base.endsWith('/')) {
      base = base.substring(0, base.length - 1);
    }
    return base.isEmpty ? 'https://api.mdblist.com' : base;
  }

  static String buildMdblistUrl(
    String baseUrl,
    String apiKey,
    int tmdbId,
    bool isTv,
  ) {
    final base = _normalizeMdblistBase(baseUrl);
    return '$base/tmdb/${isTv ? 'show' : 'movie'}/$tmdbId'
        '?apikey=${Uri.encodeQueryComponent(apiKey.trim())}';
  }

  static String buildMdblistImdbUrl(
    String baseUrl,
    String apiKey,
    String imdbId, {
    String mediaType = 'any',
  }) {
    final base = _normalizeMdblistBase(baseUrl);
    var mt = mediaType.trim().toLowerCase();
    if (mt != 'movie' && mt != 'show') mt = 'any';
    return '$base/imdb/$mt/${Uri.encodeQueryComponent(imdbId.trim())}'
        '?apikey=${Uri.encodeQueryComponent(apiKey.trim())}';
  }

  static String buildMdblistSearchUrl(
    String baseUrl,
    String apiKey,
    String query, {
    String year = '',
    String mediaType = 'any',
  }) {
    final base = _normalizeMdblistBase(baseUrl);
    var mt = mediaType.trim().toLowerCase();
    if (mt != 'movie' && mt != 'show') mt = 'any';
    final buf = StringBuffer()
      ..write('$base/search/$mt?query=${Uri.encodeQueryComponent(query.trim())}');
    final cleanYear = year.trim();
    if (RegExp(r'^(19|20)\d{2}$').hasMatch(cleanYear)) {
      buf.write('&year=$cleanYear');
    }
    buf.write('&apikey=${Uri.encodeQueryComponent(apiKey.trim())}');
    return buf.toString();
  }

  static int _extractMdblistTmdbId(Map obj) {
    int parseInt(dynamic v) =>
        v is num ? v.toInt() : (int.tryParse((v ?? '').toString()) ?? 0);
    var tm = parseInt(obj['tmdbid']);
    if (tm <= 0) tm = parseInt(obj['tmdb_id']);
    if (tm <= 0 && obj['ids'] is Map) {
      final ids = obj['ids'] as Map;
      tm = parseInt(ids['tmdb']);
      if (tm <= 0) tm = parseInt(ids['tmdbid']);
    }
    return tm > 0 ? tm : 0;
  }

  static String _extractMdblistImdbId(Map obj) {
    String clean(dynamic v) => (v ?? '').toString().trim();
    var im = clean(obj['imdbid']);
    if (im.isEmpty) im = clean(obj['imdb_id']);
    if (im.isEmpty && obj['ids'] is Map) {
      final ids = obj['ids'] as Map;
      im = clean(ids['imdb']);
      if (im.isEmpty) im = clean(ids['imdbid']);
    }
    return im;
  }

  static int _extractMdblistScore(Map obj) {
    double parseDouble(dynamic v) =>
        v is num ? v.toDouble() : (double.tryParse((v ?? '').toString()) ?? 0.0);
    var s = parseDouble(obj['score']);
    if (s <= 0 || s.isNaN) s = parseDouble(obj['score_average']);
    if (s <= 0 || s.isNaN) return 0;
    final rounded = s.round();
    return (rounded >= 1 && rounded <= 100) ? rounded : 0;
  }

  static ({int tmdbId, String imdbId, int score, String mediaType})?
      parseMdblistSearchFirst(
    String raw, {
    String expectedYear = '',
    bool isTv = true,
  }) {
    if (!raw.trimLeft().startsWith('{')) return null;
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! Map) return null;
      final list = decoded['search'];
      if (list is! List || list.isEmpty) return null;
      final wantType = isTv ? 'show' : 'movie';
      final wantYear = int.tryParse(expectedYear.trim()) ?? 0;

      Map? best;
      var bestRank = -999999;
      for (var i = 0; i < list.length && i < 10; i++) {
        final item = list[i];
        if (item is! Map) continue;
        final tm = _extractMdblistTmdbId(item);
        final im = _extractMdblistImdbId(item);
        if (tm <= 0 && !im.startsWith('tt')) continue;
        var rank = 100 - i * 4;
        var mt = (item['mediatype'] ?? item['type'] ?? '').toString().trim().toLowerCase();
        if (mt == wantType) rank += 25;
        final yr = item['year'] is num
            ? (item['year'] as num).toInt()
            : (int.tryParse((item['year'] ?? '').toString()) ?? 0);
        if (wantYear > 0 && yr > 0) {
          final diff = (yr - wantYear).abs();
          if (diff == 0) {
            rank += 25;
          } else if (diff == 1) {
            rank += 12;
          } else if (diff > 3) {
            rank -= 15;
          }
        }
        if (_extractMdblistScore(item) > 0) rank += 6;
        if (rank > bestRank) {
          bestRank = rank;
          best = item;
        }
      }
      if (best == null) return null;
      final hitType =
          (best['mediatype'] ?? best['type'] ?? '').toString().trim().toLowerCase();
      return (
        tmdbId: _extractMdblistTmdbId(best),
        imdbId: _extractMdblistImdbId(best),
        score: _extractMdblistScore(best),
        mediaType: hitType,
      );
    } catch (_) {
      return null;
    }
  }

  /// Parses an MDBList JSON payload into [MultiPlatformRating], preserving
  /// any already-populated fields such as Douban / Bangumi / TMDB.
  static MultiPlatformRating parseMdblistResponse(
    String raw, {
    MultiPlatformRating base = const MultiPlatformRating(),
  }) {
    if (!raw.trimLeft().startsWith('{')) return base;
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! Map) return base;
      if (decoded.containsKey('documentation') &&
          !decoded.containsKey('ratings') &&
          !decoded.containsKey('score')) {
        return base;
      }

      var tmdb = base.tmdb;
      var imdb = base.imdb;
      var rt = base.rottenTomatoes;
      var rtAud = base.rtAudience;
      var mdbScore = base.mdblistScore;
      var mc = base.metacritic;
      var trakt = base.trakt;
      var resolvedTmdbId = base.resolvedTmdbId;
      var imdbId = base.imdbId;

      final topScore = _extractMdblistScore(decoded);
      if (topScore >= 1 && topScore <= 100) mdbScore = topScore;
      final tm = _extractMdblistTmdbId(decoded);
      if (tm > 0) resolvedTmdbId = tm;
      final im = _extractMdblistImdbId(decoded);
      if (im.isNotEmpty) imdbId = im;

      final ratings = decoded['ratings'];
      if (ratings is List) {
        for (final item in ratings.whereType<Map>()) {
          final src = (item['source'] ?? '').toString().trim().toLowerCase();
          double val = item['value'] is num
              ? (item['value'] as num).toDouble()
              : (double.tryParse((item['value'] ?? '').toString()) ?? 0.0);
          if (val <= 0 || val.isNaN) {
            val = item['score'] is num
                ? (item['score'] as num).toDouble()
                : (double.tryParse((item['score'] ?? '').toString()) ?? 0.0);
          }
          if (val <= 0 || val.isNaN) continue;
          if (src == 'imdb') {
            imdb = val > 10 ? val / 10.0 : val;
          } else if (src == 'tomatoes' || src == 'rottentomatoes') {
            rt = val.round().clamp(1, 100);
          } else if (src == 'tomatoesaudience' ||
              src == 'popcorn' ||
              src == 'audience' ||
              src == 'rtaudience') {
            rtAud = val.round().clamp(1, 100);
          } else if (src == 'metacritic') {
            mc = val.round().clamp(1, 100);
          } else if (src == 'mdblist') {
            mdbScore = val.round().clamp(1, 100);
          } else if (src == 'trakt') {
            trakt = val > 10 ? val / 10.0 : val;
          } else if (src == 'tmdb' && tmdb <= 0) {
            tmdb = val > 10 ? val / 10.0 : val;
          }
        }
      }

      return base.copyWith(
        tmdb: tmdb,
        imdb: imdb,
        rottenTomatoes: rt,
        rtAudience: rtAud,
        mdblistScore: mdbScore,
        metacritic: mc,
        trakt: trakt,
        resolvedTmdbId: resolvedTmdbId,
        imdbId: imdbId,
      );
    } catch (_) {
      return base;
    }
  }

  /// Tests a user-supplied MDBList API key against a stable known movie
  /// (TMDB #550). Never logs the URL or API key.
  static Future<({bool ok, String message, int latencyMs})>
      testMdblistConnectivity(
    String apiKey, {
    String baseUrl = 'https://api.mdblist.com',
    http.Client? client,
  }) async {
    final key = apiKey.trim();
    if (key.isEmpty) {
      return (ok: false, message: '请先填写 MDBList API Key', latencyMs: 0);
    }
    final sw = Stopwatch()..start();
    final ownedClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final uri = Uri.parse(buildMdblistUrl(baseUrl, key, 550, false));
      final resp = await httpClient.get(
        uri,
        headers: const <String, String>{
          'Accept': 'application/json',
          'User-Agent': _bgmUserAgent,
        },
      ).timeout(const Duration(seconds: 12));
      sw.stop();
      final code = resp.statusCode;
      final body = utf8.decode(resp.bodyBytes, allowMalformed: true).trim();
      if (code == 401 || code == 403) {
        return (
          ok: false,
          message: 'API Key 无效或未启用，请检查是否复制完整',
          latencyMs: sw.elapsedMilliseconds,
        );
      }
      if (code == 429) {
        final msg = body.toLowerCase().contains('daily')
            ? '已达今日免费额度上限，次日自动恢复'
            : '请求过于频繁，请稍后再试';
        return (ok: false, message: msg, latencyMs: sw.elapsedMilliseconds);
      }
      if (code >= 500) {
        return (
          ok: false,
          message: 'MDBList 服务暂时不可用 (HTTP $code)',
          latencyMs: sw.elapsedMilliseconds,
        );
      }
      if (!body.startsWith('{')) {
        return (
          ok: false,
          message: 'MDBList 返回内容异常，请稍后重试',
          latencyMs: sw.elapsedMilliseconds,
        );
      }
      final decoded = jsonDecode(body);
      if (decoded is Map) {
        final err = (decoded['error'] ?? '').toString().trim();
        if (err.isNotEmpty) {
          final lower = err.toLowerCase();
          final msg = (lower.contains('invalid') ||
                  lower.contains('key') ||
                  lower.contains('auth'))
              ? 'API Key 无效或未启用，请检查是否复制完整'
              : (lower.contains('limit') || lower.contains('rate')
                  ? '已达今日免费额度上限，次日自动恢复'
                  : 'MDBList 校验失败，请检查密钥');
          return (ok: false, message: msg, latencyMs: sw.elapsedMilliseconds);
        }
        if (decoded['response'] == false) {
          return (
            ok: false,
            message: 'API Key 校验未通过，请核对密钥',
            latencyMs: sw.elapsedMilliseconds,
          );
        }
      }
      final parsed = parseMdblistResponse(body);
      if (parsed.hasAnyScore) {
        return (
          ok: true,
          message: 'MDBList 连接正常',
          latencyMs: sw.elapsedMilliseconds,
        );
      }
      return (
        ok: false,
        message: '连接成功但未解析到评分数据，请确认密钥有效',
        latencyMs: sw.elapsedMilliseconds,
      );
    } catch (_) {
      sw.stop();
      return (
        ok: false,
        message: '网络无法访问 api.mdblist.com，请检查网络连接',
        latencyMs: sw.elapsedMilliseconds,
      );
    } finally {
      if (ownedClient) httpClient.close();
    }
  }

  static Future<void> clearMdblistCache({Directory? cacheDir}) async {
    _mdblistMemCache.clear();
    if (cacheDir == null) return;
    final dir =
        Directory('${cacheDir.path}${Platform.pathSeparator}$_mdblistCacheDirName');
    try {
      if (await dir.exists()) {
        await dir.delete(recursive: true);
      }
    } catch (_) {}
  }

  static Future<String?> _readMdblistCache(
    Directory? cacheDir,
    String cacheKey,
  ) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    final mem = _mdblistMemCache.remove(cacheKey);
    if (mem != null &&
        now - mem.fetchedAtMs < _mdblistCacheTtl.inMilliseconds) {
      _mdblistMemCache[cacheKey] = mem;
      return mem.rawJson;
    }
    if (cacheDir == null) return null;
    try {
      final f = File(
        '${cacheDir.path}${Platform.pathSeparator}$_mdblistCacheDirName'
        '${Platform.pathSeparator}$cacheKey.json',
      );
      if (!await f.exists()) return null;
      final stat = await f.stat();
      if (now - stat.modified.millisecondsSinceEpoch >=
              _mdblistCacheTtl.inMilliseconds ||
          stat.size > 256 * 1024) {
        return null;
      }
      final txt = await f.readAsString();
      if (txt.trimLeft().startsWith('{')) {
        _rememberMdblistMem(cacheKey, txt, stat.modified.millisecondsSinceEpoch);
        return txt;
      }
    } catch (_) {}
    return null;
  }

  static Future<void> _writeMdblistCache(
    Directory? cacheDir,
    String cacheKey,
    String rawJson,
  ) async {
    if (!rawJson.trimLeft().startsWith('{')) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    _rememberMdblistMem(cacheKey, rawJson, now);
    if (cacheDir == null) return;
    try {
      final dir = Directory(
        '${cacheDir.path}${Platform.pathSeparator}$_mdblistCacheDirName',
      );
      if (!await dir.exists()) await dir.create(recursive: true);
      final f = File('${dir.path}${Platform.pathSeparator}$cacheKey.json');
      await f.writeAsString(rawJson, flush: true);
    } catch (_) {}
  }

  static void _rememberMdblistMem(String key, String rawJson, int ts) {
    _mdblistMemCache.remove(key);
    _mdblistMemCache[key] = (rawJson: rawJson, fetchedAtMs: ts);
    while (_mdblistMemCache.length > _mdblistMemCacheMax) {
      _mdblistMemCache.remove(_mdblistMemCache.keys.first);
    }
  }

  static Future<String?> _fetchMdblistBodyOk(
    http.Client client,
    String url,
  ) async {
    try {
      final resp = await client.get(
        Uri.parse(url),
        headers: const <String, String>{
          'Accept': 'application/json',
          'User-Agent': _bgmUserAgent,
        },
      ).timeout(const Duration(seconds: 10));
      if (resp.statusCode >= 200 && resp.statusCode < 300) {
        final body = utf8.decode(resp.bodyBytes, allowMalformed: true);
        if (body.trimLeft().startsWith('{') &&
            !body.contains('"response":false') &&
            !body.contains('"error"')) {
          return body;
        }
      }
    } catch (_) {
      // Never log URL or exception that may include apikey.
    }
    return null;
  }

  /// Aggregates multi-platform ratings:
  /// - Preserves known TMDB & Douban scores
  /// - Fetches Bangumi rating (public API + optional user token) with strict title check
  /// - Fetches IMDb / RottenTomatoes / Metacritic / Trakt / MDBList when `mdblistApiKey` is set
  static Future<MultiPlatformRating> lookupRatings({
    required String rawTitle,
    String originalTitle = '',
    String year = '',
    int tmdbId = 0,
    bool isTv = true,
    double knownTmdb = 0,
    double knownDouban = 0,
    String mdblistApiKey = '',
    String bangumiToken = '',
    Directory? cacheDir,
    String mdblistBaseUrl = 'https://api.mdblist.com',
    http.Client? client,
  }) async {
    final cleanTitle = SeriesScraper.cleanSearchTitle(rawTitle);
    if (cleanTitle.isEmpty && tmdbId <= 0) {
      return MultiPlatformRating(tmdb: knownTmdb, douban: knownDouban);
    }
    final ownedClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final results = await Future.wait<dynamic>([
        _lookupBangumiRating(
          httpClient,
          rawTitle: rawTitle,
          cleanTitle: cleanTitle,
          bangumiToken: bangumiToken,
        ),
        _lookupMdblistRating(
          httpClient,
          cleanTitle: cleanTitle,
          originalTitle: originalTitle.trim(),
          year: year.trim(),
          tmdbId: tmdbId,
          isTv: isTv,
          mdblistApiKey: mdblistApiKey.trim(),
          cacheDir: cacheDir,
          baseUrl: mdblistBaseUrl,
        ),
      ]);
      final bgmScore = results[0] as double;
      final mdb = results[1] as MultiPlatformRating;
      return mdb.copyWith(
        tmdb: knownTmdb > 0 ? knownTmdb : mdb.tmdb,
        douban: knownDouban > 0 ? knownDouban : mdb.douban,
        bangumi: bgmScore > 0 ? bgmScore : mdb.bangumi,
      );
    } finally {
      if (ownedClient) httpClient.close();
    }
  }

  static Future<double> _lookupBangumiRating(
    http.Client client, {
    required String rawTitle,
    required String cleanTitle,
    required String bangumiToken,
  }) async {
    if (cleanTitle.isEmpty) return 0.0;
    try {
      final uri = Uri.parse(
        'https://api.bgm.tv/search/subject/${Uri.encodeComponent(cleanTitle)}'
        '?type=2&responseGroup=large&max_results=5',
      );
      final headers = <String, String>{
        'User-Agent': _bgmUserAgent,
        'Accept': 'application/json',
      };
      if (bangumiToken.trim().isNotEmpty) {
        headers['Authorization'] = 'Bearer ${bangumiToken.trim()}';
      }
      final resp = await client
          .get(uri, headers: headers)
          .timeout(const Duration(seconds: 6));
      if (resp.statusCode < 200 || resp.statusCode >= 300) return 0.0;
      final decoded =
          jsonDecode(utf8.decode(resp.bodyBytes, allowMalformed: true));
      if (decoded is! Map) return 0.0;
      final list = decoded['list'];
      if (list is! List) return 0.0;
      for (final item in list.whereType<Map>()) {
        final nameCn = (item['name_cn'] ?? '').toString().trim();
        final name = (item['name'] ?? '').toString().trim();
        if (!PosterLoader.isSameWorkTitle(nameCn, rawTitle) &&
            !PosterLoader.isSameWorkTitle(name, rawTitle)) {
          continue;
        }
        final rating = item['rating'];
        if (rating is Map) {
          final score = rating['score'] is num
              ? (rating['score'] as num).toDouble()
              : (double.tryParse((rating['score'] ?? '').toString()) ?? 0.0);
          if (score > 0 && score <= 10) return score;
        }
      }
    } catch (_) {}
    return 0.0;
  }

  static Future<MultiPlatformRating> _lookupMdblistRating(
    http.Client client, {
    required String cleanTitle,
    required String originalTitle,
    required String year,
    required int tmdbId,
    required bool isTv,
    required String mdblistApiKey,
    required Directory? cacheDir,
    required String baseUrl,
  }) async {
    if (mdblistApiKey.isEmpty) return const MultiPlatformRating();
    final cacheKey = tmdbId > 0
        ? '${isTv ? 'tv' : 'mv'}_$tmdbId'
        : 'q_${('${isTv ? 'tv' : 'mv'}|$originalTitle|$cleanTitle|$year').toLowerCase().hashCode.toRadixString(16)}';

    final cached = await _readMdblistCache(cacheDir, cacheKey);
    if (cached != null) {
      return parseMdblistResponse(cached);
    }

    String? raw;
    var rating = const MultiPlatformRating();
    if (tmdbId > 0) {
      raw = await _fetchMdblistBodyOk(
        client,
        buildMdblistUrl(baseUrl, mdblistApiKey, tmdbId, isTv),
      );
      raw ??= await _fetchMdblistBodyOk(
        client,
        buildMdblistUrl(baseUrl, mdblistApiKey, tmdbId, !isTv),
      );
    } else {
      final queries = <String>[
        if (originalTitle.isNotEmpty &&
            originalTitle.toLowerCase() != cleanTitle.toLowerCase())
          originalTitle,
        if (cleanTitle.isNotEmpty) cleanTitle,
      ];
      ({int tmdbId, String imdbId, int score, String mediaType})? hit;
      for (final q in queries) {
        final sRaw = await _fetchMdblistBodyOk(
          client,
          buildMdblistSearchUrl(
            baseUrl,
            mdblistApiKey,
            q,
            year: year,
            mediaType: isTv ? 'show' : 'movie',
          ),
        );
        if (sRaw != null) {
          hit = parseMdblistSearchFirst(sRaw, expectedYear: year, isTv: isTv);
        }
        if (hit == null && year.isNotEmpty) {
          final broadRaw = await _fetchMdblistBodyOk(
            client,
            buildMdblistSearchUrl(baseUrl, mdblistApiKey, q, mediaType: 'any'),
          );
          if (broadRaw != null) {
            hit = parseMdblistSearchFirst(
              broadRaw,
              expectedYear: year,
              isTv: isTv,
            );
          }
        }
        if (hit != null) break;
      }
      if (hit != null) {
        final hitIsTv =
            hit.mediaType == 'show' || (hit.mediaType != 'movie' && isTv);
        if (hit.tmdbId > 0) {
          raw = await _fetchMdblistBodyOk(
            client,
            buildMdblistUrl(baseUrl, mdblistApiKey, hit.tmdbId, hitIsTv),
          );
        }
        if (raw == null && hit.imdbId.startsWith('tt')) {
          raw = await _fetchMdblistBodyOk(
            client,
            buildMdblistImdbUrl(
              baseUrl,
              mdblistApiKey,
              hit.imdbId,
              mediaType: hit.mediaType.isEmpty ? 'any' : hit.mediaType,
            ),
          );
        }
        if (hit.score >= 1 && hit.score <= 100) {
          rating = rating.copyWith(mdblistScore: hit.score);
        }
      }
    }

    if (raw != null) {
      rating = parseMdblistResponse(raw, base: rating);
      if (rating.hasAnyScore) {
        await _writeMdblistCache(cacheDir, cacheKey, raw);
      }
    }
    return rating;
  }

  /// Fetches the weekly broadcast & personal follow calendar:
  /// 1. Optional Trakt personal calendar (`traktClientId` + `traktToken`)
  /// 2. Optional Bangumi personal watching collection (`bangumiUsername` + optional `bangumiToken`)
  /// 3. Bangumi weekly broadcast schedule (`https://api.bgm.tv/calendar`)
  static Future<List<FollowCalendarEntry>> fetchFollowCalendar({
    String bangumiUsername = '',
    String bangumiToken = '',
    String traktClientId = '',
    String traktToken = '',
    bool forceRefresh = false,
    DateTime? now,
    http.Client? client,
  }) async {
    final clock = now ?? DateTime.now();
    final sig =
        '${bangumiUsername.trim()}|${bangumiToken.trim().isNotEmpty}|${traktClientId.trim().isNotEmpty}|${traktToken.trim().isNotEmpty}';
    if (!forceRefresh &&
        _calendarCache != null &&
        _calendarCacheSignature == sig &&
        clock.millisecondsSinceEpoch - _calendarFetchedAtMs <
            _calendarCacheTtl.inMilliseconds) {
      return _calendarCache!;
    }

    final ownedClient = client == null;
    final httpClient = client ?? http.Client();
    final out = <FollowCalendarEntry>[];
    final watchingByBgmId = <int, String>{};
    try {
      // 1. Optional Trakt personal calendar
      if (traktClientId.trim().isNotEmpty && traktToken.trim().isNotEmpty) {
        try {
          final startStr = weekStartDateString(clock);
          final resp = await httpClient.get(
            Uri.parse(
              'https://api.trakt.tv/calendars/my/shows/$startStr/7?extended=full',
            ),
            headers: <String, String>{
              'Authorization': 'Bearer ${traktToken.trim()}',
              'trakt-api-version': '2',
              'trakt-api-key': traktClientId.trim(),
              'User-Agent': _bgmUserAgent,
            },
          ).timeout(const Duration(seconds: 10));
          if (resp.statusCode >= 200 && resp.statusCode < 300) {
            final arr =
                jsonDecode(utf8.decode(resp.bodyBytes, allowMalformed: true));
            if (arr is List) {
              for (final row in arr.whereType<Map>()) {
                final show = row['show'];
                final ep = row['episode'];
                final weekday = airWeekdayFromUtc(
                  (row['first_aired'] ?? '').toString(),
                );
                if (show is! Map || weekday <= 0) continue;
                final title = (show['title'] ?? '').toString().trim();
                if (title.isEmpty) continue;
                String sub = '';
                if (ep is Map) {
                  final s = (ep['season'] is num)
                      ? (ep['season'] as num).toInt()
                      : 1;
                  final n = (ep['number'] is num)
                      ? (ep['number'] as num).toInt()
                      : 1;
                  final epTitle = (ep['title'] ?? '').toString().trim();
                  sub =
                      'S${s.toString().padLeft(2, '0')}E${n.toString().padLeft(2, '0')} $epTitle'
                          .trim();
                }
                final rating = show['rating'] is num
                    ? (show['rating'] as num).toDouble()
                    : 0.0;
                out.add(FollowCalendarEntry(
                  weekday: weekday,
                  title: title,
                  subtitle: sub,
                  posterUrl: '',
                  rating: rating,
                  sourceBadge: 'Trakt 追剧',
                  isPersonalFollow: true,
                ));
              }
            }
          }
        } catch (_) {}
      }

      // 2. Optional Bangumi personal watching collection
      if (bangumiUsername.trim().isNotEmpty) {
        try {
          final headers = <String, String>{
            'User-Agent': _bgmUserAgent,
            'Accept': 'application/json',
          };
          if (bangumiToken.trim().isNotEmpty) {
            headers['Authorization'] = 'Bearer ${bangumiToken.trim()}';
          }
          final resp = await httpClient
              .get(
                Uri.parse(
                  'https://api.bgm.tv/v0/users/'
                  '${Uri.encodeComponent(bangumiUsername.trim())}'
                  '/collections?subject_type=2&type=3&limit=30',
                ),
                headers: headers,
              )
              .timeout(const Duration(seconds: 8));
          if (resp.statusCode >= 200 && resp.statusCode < 300) {
            final decoded =
                jsonDecode(utf8.decode(resp.bodyBytes, allowMalformed: true));
            final data = decoded is Map ? decoded['data'] : null;
            if (data is List) {
              for (final item in data.whereType<Map>()) {
                final subj = item['subject'];
                if (subj is! Map) continue;
                final id = (subj['id'] ?? item['subject_id']);
                final subjectId = id is num ? id.toInt() : 0;
                if (subjectId <= 0) continue;
                final epStatus = item['ep_status'] is num
                    ? (item['ep_status'] as num).toInt()
                    : 0;
                final epsTotal =
                    subj['eps'] is num ? (subj['eps'] as num).toInt() : 0;
                final sub =
                    '已看 $epStatus${epsTotal > 0 ? ' / $epsTotal' : ''} 话';
                watchingByBgmId[subjectId] = sub;
              }
            }
          }
        } catch (_) {}
      }

      // 3. Bangumi weekly broadcast schedule (always available, zero credentials)
      try {
        final resp = await httpClient.get(
          Uri.parse('https://api.bgm.tv/calendar'),
          headers: const <String, String>{
            'User-Agent': _bgmUserAgent,
            'Accept': 'application/json',
          },
        ).timeout(const Duration(seconds: 10));
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
          final days =
              jsonDecode(utf8.decode(resp.bodyBytes, allowMalformed: true));
          if (days is List) {
            for (var d = 0; d < days.length; d++) {
              final dayObj = days[d];
              if (dayObj is! Map) continue;
              final wk = dayObj['weekday'];
              final dayId = (wk is Map && wk['id'] is num)
                  ? (wk['id'] as num).toInt()
                  : (d + 1);
              final items = dayObj['items'];
              if (items is! List) continue;
              for (final it in items.whereType<Map>()) {
                final cn = (it['name_cn'] ?? '').toString().trim();
                final rawName = (it['name'] ?? '').toString().trim();
                final name = cn.isNotEmpty ? cn : rawName;
                if (name.isEmpty) continue;
                final images = it['images'];
                var pic = '';
                if (images is Map) {
                  pic = (images['large'] ??
                          images['common'] ??
                          images['medium'] ??
                          '')
                      .toString()
                      .trim();
                  if (pic.startsWith('http://')) {
                    pic = pic.replaceFirst('http://', 'https://');
                  }
                }
                final ratingObj = it['rating'];
                final score = (ratingObj is Map && ratingObj['score'] is num)
                    ? (ratingObj['score'] as num).toDouble()
                    : 0.0;
                final subjId = it['id'] is num ? (it['id'] as num).toInt() : 0;
                final progress = watchingByBgmId[subjId];
                final airDate = (it['air_date'] ?? '').toString().trim();
                out.add(FollowCalendarEntry(
                  weekday: dayId.clamp(1, 7),
                  title: name,
                  subtitle: progress ?? (airDate.isNotEmpty ? '首播 $airDate' : '每周放送'),
                  posterUrl: pic,
                  rating: score,
                  sourceBadge: progress != null ? 'Bangumi 在看' : '每日放送',
                  isPersonalFollow: progress != null,
                ));
              }
            }
          }
        }
      } catch (_) {}

      // Sort personal follows first within each day, then highest rating.
      out.sort((a, b) {
        if (a.weekday != b.weekday) return a.weekday.compareTo(b.weekday);
        if (a.isPersonalFollow != b.isPersonalFollow) {
          return a.isPersonalFollow ? -1 : 1;
        }
        return b.rating.compareTo(a.rating);
      });

      if (out.isNotEmpty) {
        _calendarCache = out;
        _calendarFetchedAtMs = clock.millisecondsSinceEpoch;
        _calendarCacheSignature = sig;
      }
      return out;
    } finally {
      if (ownedClient) httpClient.close();
    }
  }

  /// Fuses the weekly Bangumi/Trakt airing calendar with the user's local
  /// Favorites and `FavoriteUpdateRecord`s so:
  /// 1. Airing Bangumi/Trakt shows already in Favorites are promoted to the top,
  ///    linked directly to `(favoriteSiteKey, favoriteVideoId)`, and annotated
  ///    with unread update deltas.
  /// 2. Ongoing favorited shows not listed on Bangumi `/calendar` (e.g. 3D
  ///    Chinese donghua or live-action dramas) with a known `latestAirDate` are
  ///    injected onto their broadcast weekday with direct jump support.
  static List<FollowCalendarEntry> mergeWithFavorites({
    required List<FollowCalendarEntry> baseEntries,
    required List<FavoriteEntry> favorites,
    required List<FavoriteUpdateRecord> updateRecords,
  }) {
    final recordByKey = <String, FavoriteUpdateRecord>{
      for (final r in updateRecords) r.key: r,
    };
    final matchedFavoriteKeys = <String>{};
    final out = <FollowCalendarEntry>[];

    for (final entry in baseEntries) {
      FavoriteEntry? matchedFav;
      for (final fav in favorites) {
        if (PosterLoader.isSameWorkTitle(entry.title, fav.title) ||
            PosterLoader.isSameWorkTitle(fav.title, entry.title)) {
          matchedFav = fav;
          break;
        }
      }
      if (matchedFav != null) {
        final favKey = '${matchedFav.site}\n${matchedFav.id}';
        matchedFavoriteKeys.add(favKey);
        final rec = recordByKey[favKey];
        final hasNew = rec?.hasUnreadUpdate ?? false;
        final delta = rec?.newEpisodeDelta ?? 0;
        final epLabel = (rec?.latestEpisodeLabel.trim().isNotEmpty ?? false)
            ? rec!.latestEpisodeLabel.trim()
            : '';
        final nextSub = epLabel.isNotEmpty
            ? (entry.subtitle.isNotEmpty && entry.subtitle != '每周放送'
                ? '$epLabel · ${entry.subtitle}'
                : epLabel)
            : entry.subtitle;
        out.add(FollowCalendarEntry(
          weekday: entry.weekday,
          title: matchedFav.title.trim().isNotEmpty
              ? matchedFav.title.trim()
              : entry.title,
          subtitle: nextSub,
          posterUrl: entry.posterUrl.isNotEmpty
              ? entry.posterUrl
              : matchedFav.poster,
          rating: entry.rating,
          sourceBadge: hasNew ? '收藏有更新' : '已收藏',
          isPersonalFollow: true,
          isFavoriteMatch: true,
          favoriteSiteKey: matchedFav.site,
          favoriteVideoId: matchedFav.id,
          hasNewUpdate: hasNew,
          newEpisodeDelta: delta,
          latestEpisodeLabel: epLabel,
        ));
      } else {
        out.add(entry);
      }
    }

    // Inject ongoing favorited shows with a known air date (e.g. 国漫 / 电视剧)
    // onto their broadcast weekday so the calendar unifies ALL followed shows.
    for (final fav in favorites) {
      final favKey = '${fav.site}\n${fav.id}';
      if (matchedFavoriteKeys.contains(favKey)) continue;
      final rec = recordByKey[favKey];
      if (rec == null) continue;
      if (rec.isEnded && !rec.hasUnreadUpdate) continue;
      final weekday = weekdayFromAirDate(rec.latestAirDate);
      if (weekday <= 0) continue;
      final epLabel = rec.latestEpisodeLabel.trim().isNotEmpty
          ? rec.latestEpisodeLabel.trim()
          : (rec.latestEpisodeCount > 0
              ? '更新至第 ${rec.latestEpisodeCount} 集'
              : '');
      final subParts = <String>[
        if (epLabel.isNotEmpty) epLabel,
        if (rec.latestEpisodeName.trim().isNotEmpty)
          rec.latestEpisodeName.trim(),
      ];
      out.add(FollowCalendarEntry(
        weekday: weekday,
        title: fav.title.trim().isNotEmpty ? fav.title.trim() : rec.title,
        subtitle: subParts.isNotEmpty ? subParts.join(' · ') : '收藏追更',
        posterUrl: fav.poster.trim().isNotEmpty ? fav.poster : rec.poster,
        rating: 0,
        sourceBadge: rec.hasUnreadUpdate ? '收藏有更新' : '收藏追更',
        isPersonalFollow: true,
        isFavoriteMatch: true,
        favoriteSiteKey: fav.site,
        favoriteVideoId: fav.id,
        hasNewUpdate: rec.hasUnreadUpdate,
        newEpisodeDelta: rec.newEpisodeDelta,
        latestEpisodeLabel: epLabel,
      ));
    }

    out.sort((a, b) {
      if (a.weekday != b.weekday) return a.weekday.compareTo(b.weekday);
      if (a.hasNewUpdate != b.hasNewUpdate) return a.hasNewUpdate ? -1 : 1;
      if (a.isFavoriteMatch != b.isFavoriteMatch) {
        return a.isFavoriteMatch ? -1 : 1;
      }
      if (a.isPersonalFollow != b.isPersonalFollow) {
        return a.isPersonalFollow ? -1 : 1;
      }
      return b.rating.compareTo(a.rating);
    });
    return out;
  }

  /// Parses `YYYY-MM-DD` air date into ISO weekday `1` (Mon) .. `7` (Sun).
  static int weekdayFromAirDate(String rawDate) {
    final m = RegExp(r'^(\d{4})-(\d{2})-(\d{2})').firstMatch(rawDate.trim());
    if (m == null) return 0;
    final y = int.tryParse(m.group(1)!) ?? 0;
    final mo = int.tryParse(m.group(2)!) ?? 0;
    final d = int.tryParse(m.group(3)!) ?? 0;
    if (y < 1980 || mo < 1 || mo > 12 || d < 1 || d > 31) return 0;
    try {
      return DateTime(y, mo, d).weekday;
    } catch (_) {
      return 0;
    }
  }

  /// Parses an ISO-8601 UTC air timestamp (`2026-12-26T15:00:00Z`) and
  /// returns local weekday `1` (Mon) .. `7` (Sun), or `0` if invalid.
  static int airWeekdayFromUtc(String utc, {bool toLocal = true}) {
    final trimmed = utc.trim();
    if (!RegExp(r'^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z$')
        .hasMatch(trimmed)) {
      return 0;
    }
    final parsed = DateTime.tryParse(trimmed);
    if (parsed == null) return 0;
    final dt = toLocal ? parsed.toLocal() : parsed.toUtc();
    return dt.weekday; // DateTime.monday == 1 .. DateTime.sunday == 7
  }

  static String weekStartDateString(DateTime date) {
    final monday = date.subtract(Duration(days: date.weekday - 1));
    final y = monday.year.toString().padLeft(4, '0');
    final m = monday.month.toString().padLeft(2, '0');
    final d = monday.day.toString().padLeft(2, '0');
    return '$y-$m-$d';
  }
}

class MultiPlatformRating {
  final double tmdb;
  final double douban;
  final double bangumi;
  final double imdb;
  final int rottenTomatoes;
  final int rtAudience;
  final int mdblistScore;
  final int metacritic;
  final double trakt;
  final int resolvedTmdbId;
  final String imdbId;

  const MultiPlatformRating({
    this.tmdb = 0,
    this.douban = 0,
    this.bangumi = 0,
    this.imdb = 0,
    this.rottenTomatoes = 0,
    this.rtAudience = 0,
    this.mdblistScore = 0,
    this.metacritic = 0,
    this.trakt = 0,
    this.resolvedTmdbId = 0,
    this.imdbId = '',
  });

  bool get hasAnyScore =>
      tmdb > 0 ||
      douban > 0 ||
      bangumi > 0 ||
      imdb > 0 ||
      rottenTomatoes > 0 ||
      rtAudience > 0 ||
      mdblistScore > 0 ||
      metacritic > 0 ||
      trakt > 0;

  MultiPlatformRating copyWith({
    double? tmdb,
    double? douban,
    double? bangumi,
    double? imdb,
    int? rottenTomatoes,
    int? rtAudience,
    int? mdblistScore,
    int? metacritic,
    double? trakt,
    int? resolvedTmdbId,
    String? imdbId,
  }) =>
      MultiPlatformRating(
        tmdb: tmdb ?? this.tmdb,
        douban: douban ?? this.douban,
        bangumi: bangumi ?? this.bangumi,
        imdb: imdb ?? this.imdb,
        rottenTomatoes: rottenTomatoes ?? this.rottenTomatoes,
        rtAudience: rtAudience ?? this.rtAudience,
        mdblistScore: mdblistScore ?? this.mdblistScore,
        metacritic: metacritic ?? this.metacritic,
        trakt: trakt ?? this.trakt,
        resolvedTmdbId: resolvedTmdbId ?? this.resolvedTmdbId,
        imdbId: imdbId ?? this.imdbId,
      );

  Map<String, dynamic> toJson() => <String, dynamic>{
        'tmdb': tmdb,
        'douban': douban,
        'bangumi': bangumi,
        'imdb': imdb,
        'rottenTomatoes': rottenTomatoes,
        'rtAudience': rtAudience,
        'mdblistScore': mdblistScore,
        'metacritic': metacritic,
        'trakt': trakt,
        'resolvedTmdbId': resolvedTmdbId,
        'imdbId': imdbId,
      };
}

class FollowCalendarEntry {
  final int weekday; // 1=Mon .. 7=Sun
  final String title;
  final String subtitle;
  final String posterUrl;
  final double rating;
  final String sourceBadge;
  final bool isPersonalFollow;
  final bool isFavoriteMatch;
  final String favoriteSiteKey;
  final String favoriteVideoId;
  final bool hasNewUpdate;
  final int newEpisodeDelta;
  final String latestEpisodeLabel;

  const FollowCalendarEntry({
    required this.weekday,
    required this.title,
    required this.subtitle,
    required this.posterUrl,
    required this.rating,
    required this.sourceBadge,
    this.isPersonalFollow = false,
    this.isFavoriteMatch = false,
    this.favoriteSiteKey = '',
    this.favoriteVideoId = '',
    this.hasNewUpdate = false,
    this.newEpisodeDelta = 0,
    this.latestEpisodeLabel = '',
  });

  Map<String, dynamic> toJson() => <String, dynamic>{
        'weekday': weekday,
        'title': title,
        'subtitle': subtitle,
        'posterUrl': posterUrl,
        'rating': rating,
        'sourceBadge': sourceBadge,
        'isPersonalFollow': isPersonalFollow,
        'isFavoriteMatch': isFavoriteMatch,
        'favoriteSiteKey': favoriteSiteKey,
        'favoriteVideoId': favoriteVideoId,
        'hasNewUpdate': hasNewUpdate,
        'newEpisodeDelta': newEpisodeDelta,
        'latestEpisodeLabel': latestEpisodeLabel,
      };
}
