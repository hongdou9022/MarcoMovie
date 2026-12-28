/// Bidirectional translation of the Web library's source coordinate.
/// Only a unique, reversible mapping may drive automatic playback.
class WindowsEpisodeMap {
  static final _number = RegExp(r'^(?:ep-|e)?(\d{1,6}|1000000)$');
  static final _season = RegExp(r'^s(\d{1,3})-?e(\d{1,6}|1000000)$');
  static bool supported(Map source) {
    final m = source['mapping'];
    return source['status'] != 'disputed' &&
        (m == null ||
            (m['formatVersion'] == 1 &&
                const {
                  'linear',
                  'identity',
                  'explicit',
                  'date',
                  'range',
                  'special'
                }.contains(m['mode'])));
  }

  static bool _scope(Map source, String id) {
    final scope = source['scope'];
    switch (scope?['kind']) {
      case null:
      case 'whole':
        return true;
      case 'season':
        final m = _season.firstMatch(id);
        return m != null && int.parse(m[1]!) == scope['season'];
      case 'absolute':
        final m = _number.firstMatch(id);
        if (m == null) return false;
        final n = int.parse(m[1]!);
        return n >= scope['from'] && n <= scope['to'];
      case 'date':
        final m =
            RegExp(r'^d?(\d{8})(?:-(?:a|b|full|extra|pure))?$').firstMatch(id);
        return m != null &&
            m[1]!.compareTo(scope['from']) >= 0 &&
            m[1]!.compareTo(scope['to']) <= 0;
    }
    return false;
  }

  static String _pad(int n, int size) => n.toString().padLeft(size, '0');
  static String season(int number, int episode) =>
      's${_pad(number, 2)}-e${_pad(episode, 3)}';

  // Keep date parts, trailers, ranges and fractional episodes distinct.
  static String? tag(String label) {
    final s = String.fromCharCodes(
            label.runes.map((r) => r >= 0xff01 && r <= 0xff5e ? r - 0xfee0 : r))
        .trim()
        .toLowerCase();
    final d = RegExp(
            r'^(?:第\s*|d)?(20\d\d)[-./年]?(\d\d)[-./月]?(\d\d)(?:日|期)?\s*-?(上集|下集|上|下|加更|纯享|完整版|整期|full|a|b|extra|pure)?$')
        .firstMatch(s);
    if (d != null) {
      final raw = '${d[1]}${d[2]}${d[3]}';
      final date = DateTime.tryParse(raw);
      if (date == null ||
          date.toIso8601String().substring(0, 10).replaceAll('-', '') != raw) {
        return null;
      }
      final suffix = switch (d[4]) {
        null => '',
        '上集' || '上' || 'a' => '-a',
        '下集' || '下' || 'b' => '-b',
        '加更' || 'extra' => '-extra',
        '纯享' || 'pure' => '-pure',
        _ => '-full'
      };
      return 'd$raw$suffix';
    }
    final special = RegExp(
            r'^(sp|ova|oad|特别篇|预告|访谈|总集篇|trailer|interview|recap)\s*[-_#]?\s*(\d{1,3})$')
        .firstMatch(s);
    if (special != null) {
      final type = const {
            '特别篇': 'sp',
            '预告': 'trailer',
            '访谈': 'interview',
            '总集篇': 'recap'
          }[special[1]] ??
          special[1];
      return '$type-${_pad(int.parse(special[2]!), 3)}';
    }
    final range =
        RegExp(r'^(?:第|r)?(\d{1,5})\s*[-~至]\s*(\d{1,5})[集话]?$').firstMatch(s);
    if (range != null) {
      final x = int.parse(range[1]!), y = int.parse(range[2]!);
      return x > 0 && x < y ? 'r${_pad(x, 3)}-${_pad(y, 3)}' : null;
    }
    final frac =
        RegExp(r'^(?:第?(\d{1,4})\.(\d{1,2})[集话]?|e(\d{3,4})-(\d{1,2}))$')
            .firstMatch(s);
    if (frac != null) {
      return 'e${_pad(int.parse(frac[1] ?? frac[3]!), 3)}-${frac[2] ?? frac[4]}';
    }
    final se = RegExp(
            r'^(?:第\s*(\d{1,3})季\s*第?(\d{1,6}|1000000)[集话]?|s(\d{1,3})[ ._-]*e(\d{1,6}|1000000))$')
        .firstMatch(s);
    if (se != null) {
      final x = int.parse(se[1] ?? se[3]!), y = int.parse(se[2] ?? se[4]!);
      if (x > 0 && y > 0) return season(x, y);
    }
    return null;
  }

  static String? manual(String label) {
    final s = label.trim().toLowerCase();
    if (s == '正片' || s == 'feature') return 'feature';
    final num = RegExp(r'^(?:第|ep-?|e)?(\d{1,6}|1000000)[集话期]?$').firstMatch(s);
    if (num != null && int.parse(num[1]!) > 0) {
      return 'ep-${int.parse(num[1]!)}';
    }
    return tag(s);
  }

  static String origin(Map source, String value) {
    final id = manual(value) ?? value;
    if (source['scope']?['kind'] == 'date' && id.startsWith('d')) {
      return id.substring(1);
    }
    final n = _number.firstMatch(id);
    return n == null ? id : int.parse(n[1]!).toString();
  }

  static String? canonical(Map source, String local) {
    if (!supported(source) || !_scope(source, local)) return null;
    final m = source['mapping'];
    final kind = source['scope']?['kind'];
    final input = origin(source, local);
    final fallback = kind == 'season' ? tag(local) ?? local : local;
    final matches = <String>[];
    for (final e in m?['exceptions'] ?? const []) {
      if (origin(source, e['from']) == input) matches.add(e['to']);
    }
    if (m?['mode'] == 'linear') {
      final n = kind == 'season'
          ? _season.firstMatch(input)?.group(2)
          : _number.firstMatch(input)?.group(1);
      if (n != null) {
        final index = int.parse(n);
        for (final row in m['segments']) {
          if (index >= row['from'] && index <= row['to']) {
            matches.add(season(row['season'],
                index - (row['from'] as int) + (row['first'] as int)));
          }
        }
      }
    }
    if (matches.isNotEmpty) return matches.length == 1 ? matches.single : null;
    if (m?['mode'] == 'linear' || m?['mode'] == 'explicit') return null;
    if ((m?['exceptions'] ?? const []).any((e) => e['to'] == fallback)) {
      return null;
    }
    return fallback;
  }

  static String? local(Map source, String canonicalId) {
    if (!supported(source)) return null;
    final m = source['mapping'];
    final matches = <String>[];
    for (final e in m?['exceptions'] ?? const []) {
      if (e['to'] == canonicalId) matches.add(manual(e['from']) ?? e['from']);
    }
    final n = _season.firstMatch(canonicalId);
    if (m?['mode'] == 'linear' && n != null) {
      final series = int.parse(n[1]!), episode = int.parse(n[2]!);
      for (final row in m['segments']) {
        if (series != row['season']) continue;
        final int index =
            episode - (row['first'] as int) + (row['from'] as int);
        if (index >= row['from'] && index <= row['to']) {
          matches.add(source['scope']?['kind'] == 'season'
              ? season(series, index)
              : 'ep-$index');
        }
      }
    }
    if (matches.length > 1) return null;
    final id = matches.firstOrNull ?? canonicalId;
    final local = _number.hasMatch(id)
        ? 'ep-${int.parse(_number.firstMatch(id)![1]!)}'
        : id;
    return canonical(source, local) == canonicalId ? local : null;
  }
}
