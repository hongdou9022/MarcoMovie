import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'artwork/hero_artwork_coordinator.dart';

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

  Future<Map<String, String>> lookup(ResolvedMediaIdentity id) {
    final match = RegExp(r'^(tv|movie):([1-9]\d*)$').firstMatch(id.externalId);
    if (id.source != 'tmdb' || match == null || (match[1] == 'tv') != id.isTv) {
      return Future.value(const {});
    }
    if (_cache.length >= 100 && !_cache.containsKey(id.externalId)) {
      _cache.remove(_cache.keys.first);
    }
    return _cache.putIfAbsent(id.externalId, () => _load(id.isTv, match[2]!));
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
