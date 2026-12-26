/// Bidirectional translation of the Web library's source coordinate.
/// Only a unique, reversible mapping may drive automatic playback.
class WindowsEpisodeMap {
  static final _number = RegExp(r'^(?:ep-|e)?(\d{1,6})$');
  static final _season = RegExp(r'^s(\d{1,3})-?e(\d{1,6})$');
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

  static String? canonical(Map source, String local) {
    if (!supported(source)) return null;
    final m = source['mapping'];
    final n = _number.firstMatch(local);
    final input = n == null ? local : '${int.parse(n[1]!)}';
    final matches = <String>[];
    for (final e in m?['exceptions'] ?? const []) {
      if (e['from'] == input || e['from'] == local) matches.add(e['to']);
    }
    if (m?['mode'] == 'linear' && n != null) {
      final index = int.parse(input);
      for (final row in m['segments']) {
        if (index >= row['from'] && index <= row['to']) {
          final season = row['season'].toString().padLeft(2, '0');
          final ep =
              (index - row['from'] + row['first']).toString().padLeft(3, '0');
          matches.add('s$season-e$ep');
        }
      }
    }
    if (matches.isNotEmpty) return matches.length == 1 ? matches.single : null;
    if (m?['mode'] == 'linear' || m?['mode'] == 'explicit') return null;
    if ((m?['exceptions'] ?? const []).any((e) => e['to'] == local)) {
      return null;
    }
    return _scope(source, local) ? local : null;
  }

  static String? local(Map source, String canonicalId) {
    if (!supported(source)) return null;
    final m = source['mapping'];
    final matches = <String>[];
    for (final e in m?['exceptions'] ?? const []) {
      if (e['to'] == canonicalId) matches.add(e['from']);
    }
    final n = _season.firstMatch(canonicalId);
    if (m?['mode'] == 'linear' && n != null) {
      final season = int.parse(n[1]!), episode = int.parse(n[2]!);
      for (final row in m['segments']) {
        if (season != row['season']) continue;
        final index = episode - row['first'] + row['from'];
        if (index >= row['from'] && index <= row['to']) {
          matches.add(index.toString());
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
