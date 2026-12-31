import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'artwork/canonical_artwork_matcher.dart';
import 'artwork/hero_artwork_coordinator.dart';
import 'models.dart';

typedef RatingRead = Future<Map> Function(Uri uri, Map<String, String> headers);

/// Created for one account and one administrator profile. No response or key
/// is shared with manual sites, the artwork cache or another login.
class WindowsRatings {
  WindowsRatings(this.tmdb, this.key, this.flags, {RatingRead? read})
      : _read = read ?? _network;
  final TmdbUserConfig tmdb;
  final String key;
  final Map<String, bool> flags;
  final RatingRead _read;
  final _cache = <String, Future<Map<String, String>>>{};

  // Artwork may come from Douban or a cached site poster. A managed player
  // must not depend on poster scraping to resolve a typed rating identity.
  Future<Map<String, String>> forVideo(CmsVideo video,
      {ResolvedMediaIdentity? artwork}) {
    if (artwork?.source == 'tmdb' &&
        RegExp(r'^(movie|tv):[1-9]\d*$').hasMatch(artwork!.externalId)) {
      return lookup(artwork);
    }
    final title = video.title.trim();
    if (!tmdb.isConfigured ||
        title.isEmpty ||
        title.length > 120 ||
        RegExp(r'[\x00-\x1f\\/?&]|(?:token|password|apikey)=',
                caseSensitive: false)
            .hasMatch(title) ||
        flags['tmdb'] == false &&
            (key.isEmpty ||
                flags['mdblist'] == false && flags['rotten'] == false)) {
      return Future.value(const {});
    }
    final q = CanonicalMediaQuery.parse(title: title, yearHint: video.year);
    if (q.coreTitle.isEmpty) return Future.value(const {});
    final tv = q.preferTv ||
        RegExp(r'综艺|电视剧|连续剧|番剧|更新至|全\d+集')
            .hasMatch('${video.tag} ${video.remarks}') ||
        video.lines.any((l) =>
            l.episodes.length > 1 &&
            l.episodes.any((e) =>
                !e.nameIsGenerated &&
                RegExp(r'第\s*\d+\s*[集期]').hasMatch(e.name)));
    final kind = tv ? 'tv' : 'movie';
    return _memo('search:$kind:${q.year}:${q.cleanedTitle}', () async {
      final url = Uri.parse('${tmdb.normalizedApiBaseUrl}/3/search/$kind')
          .replace(queryParameters: {
        'query': q.cleanedTitle,
        'language': tmdb.normalizedLanguage,
        if (q.year != null) (tv ? 'first_air_date_year' : 'year'): '${q.year}',
        if (!tmdb.isBearerToken) 'api_key': tmdb.bearerToken,
      });
      if (url.scheme != 'https') return const {};
      try {
        final page = await _read(url, {
          if (tmdb.isBearerToken) 'Authorization': 'Bearer ${tmdb.bearerToken}'
        });
        final rows = page['results'];
        if (rows is! List) return const {};
        final matches = <String>{};
        for (final item in rows.whereType<Map>()) {
          final date = item[tv ? 'first_air_date' : 'release_date'];
          if (q.year != null &&
              (date is! String || !date.startsWith('${q.year}-'))) {
            continue;
          }
          final names = [
            item[tv ? 'name' : 'title'],
            item[tv ? 'original_name' : 'original_title']
          ];
          if (!names.whereType<String>().any((s) =>
              CanonicalArtworkMatcher.normalizeCoreTitle(s) == q.coreTitle)) {
            continue;
          }
          final id = '${item['id']}';
          if (RegExp(r'^[1-9]\d*$').hasMatch(id)) matches.add(id);
        }
        if (matches.length != 1) return const {};
        return lookup(ResolvedMediaIdentity(
            source: 'tmdb',
            externalId: '$kind:${matches.single}',
            matchedTitle: q.cleanedTitle,
            matchedYear: q.year?.toString() ?? '',
            isTv: tv));
      } catch (_) {
        return const {};
      }
    });
  }

  final _failedAt = <String, DateTime>{};
  Future<Map<String, String>> _memo(
      String id, Future<Map<String, String>> Function() fetch) {
    final failed = _failedAt[id];
    if (failed != null &&
        DateTime.now().difference(failed) >= const Duration(minutes: 1)) {
      _cache.remove(id);
      _failedAt.remove(id);
    }
    if (_cache.length >= 100 && !_cache.containsKey(id)) {
      _failedAt.remove(_cache.keys.first);
      _cache.remove(_cache.keys.first);
    }
    return _cache.putIfAbsent(
        id,
        () => fetch().then((values) {
              if (values.isEmpty && _cache.containsKey(id)) {
                _failedAt[id] = DateTime.now();
              }
              return values;
            }));
  }

  Future<Map<String, String>> lookup(ResolvedMediaIdentity id) {
    final match = RegExp(r'^(tv|movie):([1-9]\d*)$').firstMatch(id.externalId);
    if (id.source != 'tmdb' || match == null || (match[1] == 'tv') != id.isTv) {
      return Future.value(const {});
    }
    return _memo(id.externalId, () => _load(id.isTv, match[2]!));
  }

  Future<Map<String, String>> _load(bool tv, String number) async {
    final results = <String, String>{};
    Future<void> tmdbScore() async {
      if (!tmdb.isConfigured || flags['tmdb'] == false) return;
      final base = tmdb.normalizedApiBaseUrl;
      final url = Uri.parse('$base/3/${tv ? "tv" : "movie"}/$number')
          .replace(queryParameters: {
        'language': tmdb.normalizedLanguage,
        if (!tmdb.isBearerToken) 'api_key': tmdb.bearerToken
      });
      if (url.scheme != 'https') return;
      try {
        final data = await _read(url, {
          if (tmdb.isBearerToken) 'Authorization': 'Bearer ${tmdb.bearerToken}'
        });
        if (data['id'].toString() != number) return;
        final vote = num.tryParse('${data['vote_average']}') ?? 0;
        if (vote > 0 && vote <= 10) results['TMDB'] = vote.toStringAsFixed(1);
      } catch (_) {}
    }

    Future<void> listScore() async {
      if (key.isEmpty ||
          (flags['mdblist'] == false && flags['rotten'] == false)) {
        return;
      }
      final uri = Uri.https('api.mdblist.com',
          '/tmdb/${tv ? "show" : "movie"}/$number', {'apikey': key});
      try {
        final data = await _read(uri, {});
        if (data['ids']?['tmdb'] != null &&
            data['ids']['tmdb'].toString() != number) {
          return;
        }
        void add(String label, Object? value) {
          final n = num.tryParse('$value') ?? 0;
          if (n >= 1 && n <= 100) results[label] = '${n.round()}%';
        }

        if (flags['mdblist'] != false) add('MDBList', data['score']);
        for (final item in (data['ratings'] ?? const []) as List) {
          if (item is! Map) continue;
          final value = item['value'] ?? item['score'];
          if (item['source'] == 'mdblist' && flags['mdblist'] != false) {
            add('MDBList', value);
          }
          if (const {'tomatoes', 'rottentomatoes'}.contains(item['source']) &&
              flags['rotten'] != false) {
            add('烂番茄', value);
          }
        }
      } catch (_) {}
    }

    await Future.wait([tmdbScore(), listScore()]);
    return results;
  }

  static Future<Map> _network(Uri uri, Map<String, String> headers) async {
    final client = HttpClient();
    const limit = Duration(seconds: 6);
    try {
      final request = await client.getUrl(uri).timeout(limit);
      request.followRedirects = false;
      headers.forEach(request.headers.set);
      final response = await request.close().timeout(limit);
      if (response.statusCode != 200) return const {};
      final buffer = BytesBuilder(copy: false);
      await for (final chunk in response.timeout(limit)) {
        if (buffer.length + chunk.length > 1024 * 1024) return const {};
        buffer.add(chunk);
      }
      return jsonDecode(utf8.decode(buffer.takeBytes())) as Map;
    } finally {
      client.close(force: true);
    }
  }
}
