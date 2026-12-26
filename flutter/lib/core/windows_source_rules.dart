part of 'windows_library.dart';

/// Validate the entire edit before enqueueing a Web schema 2 operation.
class WindowsSourceRules {
  static const evidence = ['manual', 'confirmed_mapping'];
  static const whole = {'kind': 'whole'};
  static const names = ['tmdb', 'imdb', 'douban'];
  static String? edition(Json film, String id) {
    if (id == 'main') return 'main';
    for (final e in film['profile']?['editions'] ?? const []) {
      if (e['editionId'] == id) return e['kind'];
    }
    return null;
  }

  static void _compatible(Json film, Json other, String id) {
    if (edition(film, id) == null || edition(film, id) != edition(other, id)) {
      throw const FormatException('请选择相同版本的影片');
    }
    final a = film['mediaType'] ?? 'other', b = other['mediaType'] ?? 'other';
    if (a != b && a != 'other' && b != 'other') {
      throw const FormatException('所选影片的内容类型不同');
    }
    for (final name in names) {
      String? series(Json m) =>
          m['profile']?['idProvenance']?[name]?['type'] == 'series'
              ? (m['externalIds']?[name])
              : null;
      final id = series(film), target = series(other);
      if (id != null &&
          id.isNotEmpty &&
          target != null &&
          target.isNotEmpty &&
          id != target) {
        throw const FormatException('已核实的剧集编号不一致');
      }
    }
  }

  static void _checkSeason(Json media, int n) {
    if (n < 1 || n > 999 || media['season'] != null && media['season'] != n) {
      throw const FormatException('请输入与影片相符的季号（1 至 999）');
    }
  }

  static Json _segment(String raw, Json media) {
    final m = RegExp(r'^(\d{1,7})\s*[-至]\s*(\d{1,7})\s+(\d{1,3})\s+(\d{1,7})$')
        .firstMatch(raw.trim());
    if (m == null) throw const FormatException('每行填写总集范围、目标季和起始集，例如 13-24 2 1');
    int n(int i) => int.parse(m[i]!);
    if (n(1) < 1 ||
        n(2) < n(1) ||
        n(2) > 1000000 ||
        n(4) < 1 ||
        n(4) + n(2) - n(1) > 1000000) {
      throw const FormatException('总集范围或目标集号无效');
    }
    _checkSeason(media, n(3));
    return {'from': n(1), 'to': n(2), 'season': n(3), 'first': n(4)};
  }

  static bool _overlap(Json a, Json b) =>
      a['from'].compareTo(b['to']) <= 0 && b['from'].compareTo(a['to']) <= 0;

  static Json mapping(Json source, Json media, String lines, String pairs) {
    final Json scope = source['scope'] ?? whole;
    final kind = scope['kind'];
    final segments = <Json>[], exceptions = <Json>[];
    Iterable<String> clean(String input) => const LineSplitter()
        .convert(input)
        .map((s) => s.trim())
        .where((s) => s.isNotEmpty);
    Json dest(Json x) =>
        {'from': x['first'], 'to': x['first'] + x['to'] - x['from']};
    for (final line in clean(lines)) {
      final s = _segment(line, media);
      if (segments.length >= 8 ||
          kind == 'date' ||
          kind == 'season' && scope['season'] != s['season'] ||
          kind == 'absolute' &&
              (s['from'] < scope['from'] || s['to'] > scope['to'])) {
        throw const FormatException('最多 8 段，需在来源范围内。日期来源请使用例外');
      }
      if (segments.any((x) =>
          _overlap(s, x) ||
          s['season'] == x['season'] && _overlap(dest(x), dest(s)))) {
        throw const FormatException('原站或目标集数范围重叠');
      }
      segments.add(s);
    }
    final seen = <String>{};
    final result = <String, dynamic>{
      'formatVersion': 1,
      'mode': segments.isEmpty ? 'identity' : 'linear',
      'segments': segments,
      'exceptions': exceptions
    };
    final changed = <String, dynamic>{...source, 'mapping': result};
    for (final pair in clean(pairs)) {
      final p = pair.split(RegExp(r'\s+'));
      final local = WindowsEpisodeMap.manual(p.first);
      final target = p.length == 2 ? WindowsEpisodeMap.manual(p.last) : null;
      if (local == null || target == null || exceptions.length >= 16) {
        throw const FormatException('最多 16 条例外，每行填写原站与目标集号');
      }
      final from = WindowsEpisodeMap.origin(source, local);
      final season = RegExp(r'^s(\d+)-e(\d+)$').firstMatch(target);
      if (season != null) {
        final n = int.parse(season[1]!);
        _checkSeason(media, n);
        if (kind == 'season' && scope['season'] != n) {
          throw const FormatException('单集例外不可跨季');
        }
      }
      if (!seen.add(from) || !seen.add(target)) {
        throw const FormatException('例外不能重复或相互引用');
      }
      exceptions.add({'from': from, 'to': target});
      if (segments.isEmpty) result['mode'] = 'explicit';
      if (WindowsEpisodeMap.canonical(changed, local) != target ||
          WindowsEpisodeMap.local(changed, target) != local) {
        throw const FormatException('例外越界或与连续区间重叠');
      }
    }
    final bytes = utf8.encode(jsonEncode({
      'scope': scope,
      'mapping': result,
      'status': 'active',
      'ruleVersion': 1,
      'evidence': evidence,
      if (source['reasonCode'] != null) 'reasonCode': source['reasonCode']
    }));
    if (bytes.length > 2048) throw const FormatException('映射内容超过 2 KiB');
    return result;
  }

  static List<Json> split(
      Json source, String kind, List<(Json, String)> choices) {
    final prev = source['scope'] ?? whole;
    if (choices.length < 2 ||
        choices.length > 5 ||
        choices.first.$1['mediaId'] != source['mediaId'] ||
        choices.skip(1).any((v) => v.$1['mediaId'] == source['mediaId']) ||
        prev['kind'] != 'whole' && (prev['kind'] != kind || kind == 'season')) {
      throw const FormatException('需要 2 至 5 段，原片只能保留一段，且不可变更已有范围类型');
    }
    final parts = <Json>[];
    for (final (media, raw) in choices) {
      _compatible(choices.first.$1, media, source['editionId']);
      final range = raw.trim();
      final sc = <String, dynamic>{'kind': kind};
      if (kind == 'absolute') {
        final s = _segment(range, media);
        sc.addAll({'from': s['from'], 'to': s['to']});
      } else if (kind == 'season') {
        final n = int.tryParse(range) ?? 0;
        _checkSeason(media, n);
        sc['season'] = n;
      } else {
        final m = RegExp(r'^(\d{8})-(\d{8})$').firstMatch(range);
        if (kind != 'date' ||
            m == null ||
            WindowsEpisodeMap.tag(m[1]!) == null ||
            WindowsEpisodeMap.tag(m[2]!) == null ||
            m[1]!.compareTo(m[2]!) > 0) {
          throw const FormatException('请核对日期，例如 20260101-20261231');
        }
        sc.addAll({'from': m[1], 'to': m[2]});
      }
      if (prev['kind'] == kind &&
          (sc['from'].compareTo(prev['from']) < 0 ||
              sc['to'].compareTo(prev['to']) > 0)) {
        throw const FormatException('拆分超出原有范围');
      }
      for (final part in parts) {
        final other = part['scope'];
        if (kind == 'season'
            ? sc['season'] == other['season']
            : _overlap(sc, other)) {
          throw const FormatException('拆分范围不能重叠');
        }
      }
      parts.add({
        'mediaId': media['mediaId'],
        'mediaRevision': media['revision'],
        'scope': sc,
        'mapping':
            mapping({'scope': sc}, media, kind == 'absolute' ? range : '', ''),
        'matchType': 'confirmed',
        'evidence': evidence
      });
    }
    return parts;
  }
}
