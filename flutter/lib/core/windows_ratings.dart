import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

import 'artwork/canonical_artwork_matcher.dart';
import 'artwork/hero_artwork_coordinator.dart';
import 'models.dart';
import 'windows_rating_hint.dart';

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
    final title = video.title.trim();
    if (!safeWindowsRatingTitle(title)) return Future.value(const {});
    final hint = video.windowsRatingHint;
    final typed = artwork?.source == 'tmdb' &&
        RegExp(r'^(movie|tv):[1-9]\d*$').hasMatch(artwork!.externalId);
    if (typed) {
      if (hint?.tv != null && hint!.tv != artwork.isTv ||
          hint != null &&
              hint.tmdb.isNotEmpty &&
              !artwork.externalId.endsWith(':${hint.tmdb}')) {
        return Future.value(const {});
      }
      return lookup(artwork);
    }
    final q = CanonicalMediaQuery.parse(title: title, yearHint: video.year);
    if (q.coreTitle.isEmpty) return Future.value(const {});
    final tv = hint?.tv ??
        (q.preferTv ||
            RegExp(r'综艺|电视剧|连续剧|番剧|更新至|全\d+集')
                .hasMatch('${video.tag} ${video.remarks}') ||
            video.lines.any((l) =>
                l.episodes.length > 1 &&
                l.episodes.any((e) =>
                    !e.nameIsGenerated &&
                    RegExp(r'第\s*\d+\s*[集期]').hasMatch(e.name))));
    final kind = tv ? 'tv' : 'movie';
    Future<Map<String, String>> direct(String id) =>
        lookup(ResolvedMediaIdentity(
            source: 'tmdb',
            externalId: '$kind:$id',
            matchedTitle: title,
            matchedYear: q.year?.toString() ?? '',
            isTv: tv));
    if (hint != null && hint.tmdb.isNotEmpty && hint.tv != null) {
      return direct(hint.tmdb);
    }
    final allowList = key.isNotEmpty &&
        (flags['mdblist'] != false || flags['rotten'] != false);
    final allowTmdb = tmdb.isConfigured && flags['tmdb'] != false;
    if (!allowList && !allowTmdb) return Future.value(const {});
    if (allowList &&
        hint != null &&
        hint.imdb.isNotEmpty &&
        hint.tv != null &&
        !allowTmdb) {
      return _memo('imdb:$kind:${hint.imdb}:${q.year}',
          () => _load(tv, hint.imdb, onlyList: true, year: q.year));
    }
    final alias = hint?.alias ?? '';
    return _memo(jsonEncode(['search', kind, q.year, title, alias, hint?.imdb]),
        () async {
      if (allowTmdb) {
        final url = Uri.parse('${tmdb.normalizedApiBaseUrl}/3/search/$kind')
            .replace(queryParameters: {
          'query': q.cleanedTitle,
          'language': tmdb.normalizedLanguage,
          if (q.year != null)
            (tv ? 'first_air_date_year' : 'year'): '${q.year}',
          if (!tmdb.isBearerToken) 'api_key': tmdb.bearerToken,
        });
        if (url.scheme == 'https') {
          try {
            final page = await _read(url, {
              if (tmdb.isBearerToken)
                'Authorization': 'Bearer ${tmdb.bearerToken}'
            }).timeout(const Duration(seconds: 4));
            final rows = page['results'];
            if (rows is List) {
              final ids = <String>{};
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
                if (!names
                    .whereType<String>()
                    .any((s) => _titleKey(s) == _titleKey(q.cleanedTitle))) {
                  continue;
                }
                final id = '${item['id']}';
                if (_number.hasMatch(id)) ids.add(id);
              }
              if (ids.length > 1) return const {};
              if (ids.length == 1) return direct(ids.single);
            }
          } catch (_) {/* MDBList has an independent title index. */}
        }
      }
      final year = q.year;
      if (!allowList) return const {};
      if (hint != null && hint.imdb.isNotEmpty && hint.tv != null) {
        return _memo('imdb:$kind:${hint.imdb}:$year',
            () => _load(tv, hint.imdb, onlyList: true, year: year));
      }
      if (year == null) return const {};
      final type = tv ? 'show' : 'movie';
      // Never broaden the category or year, or retry a failed/ambiguous page.
      // At most one safe foreign name after a definitive local-title miss.
      try {
        for (final name in [title, alias]) {
          if (name != title && !safeWindowsRatingAlias(title, name)) break;
          final uri = Uri.https('api.mdblist.com', '/search/$type',
              {'query': name, 'year': '$year', 'apikey': key});
          final page = await _read(uri, {}).timeout(const Duration(seconds: 5));
          final rows = page['search'];
          if (rows is! List || page['error'] != null) return const {};
          final total = int.tryParse('${page['total']}');
          if (total != null && total != rows.length) return const {};
          final exact = rows
              .whereType<Map>()
              .where((row) =>
                  row['type'] == type &&
                  '${row['year']}' == '$year' &&
                  row['title'] is String &&
                  _titleKey(row['title']) == _titleKey(name))
              .toList();
          if (exact.isEmpty) {
            if (name == alias) break;
            continue;
          }
          if (exact.length != 1) return const {};
          final ids = exact.single['ids'];
          if (ids is! Map) return const {};
          final id = '${ids['tmdbid'] ?? ids['tmdb']}';
          if (!_number.hasMatch(id) ||
              ids['tmdb'] != null && '${ids['tmdb']}' != id) {
            return const {};
          }
          return _memo('mdb:$type:$id:$year',
              () => _load(tv, id, onlyList: true, year: year));
        }
      } catch (_) {
        return const {};
      }
      return const {};
    });
  }

  static final _number = RegExp(r'^[1-9]\d{0,9}$');
  static String _titleKey(String value) =>
      value.trim().replaceAll(RegExp(r'\s+'), ' ').toLowerCase();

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

  Future<Map<String, String>> _load(bool tv, String number,
      {bool onlyList = false, int? year}) async {
    final results = <String, String>{};
    Future<void> tmdbScore() async {
      if (onlyList || !tmdb.isConfigured || flags['tmdb'] == false) return;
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
      final namespace = number.startsWith('tt') ? 'imdb' : 'tmdb';
      final uri = Uri.https('api.mdblist.com',
          '/$namespace/${tv ? "show" : "movie"}/$number', {'apikey': key});
      try {
        final data = await _read(uri, {});
        final ids = data['ids'];
        if (data['type'] != null && data['type'] != (tv ? 'show' : 'movie') ||
            year != null &&
                data['year'] != null &&
                '${data['year']}' != '$year' ||
            onlyList &&
                (ids is! Map ||
                    (ids[namespace] ?? ids['${namespace}id']) == null) ||
            ids is Map &&
                [ids[namespace], ids['${namespace}id']]
                    .any((id) => id != null && id.toString() != number)) {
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

  static Map _decode(Uint8List bytes) => jsonDecode(utf8.decode(bytes)) as Map;
  static Future<Map> _decodeLarge(Uint8List bytes) =>
      Isolate.run(() => _decode(bytes));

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
      final bytes = buffer.takeBytes();
      if (bytes.length > 65536) return _decodeLarge(bytes);
      return _decode(bytes);
    } finally {
      client.close(force: true);
    }
  }
}
