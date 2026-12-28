// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'windows_titles.g.dart';

typedef WindowsTitleQuery = ({String text, List<String> recent});

String windowsTitleKey(String raw) {
  final key =
      raw.toLowerCase().replaceAll('ü', 'v').replaceAll(RegExp(r'\s+'), '');
  return RegExp(r'^[a-z0-9]{2,48}$').hasMatch(key) &&
          key.contains(RegExp('[a-z]'))
      ? key
      : '';
}

// Runs in a worker. No service, storage or account handles enter the isolate.
List<String> suggestWindowsTitles(WindowsTitleQuery request) {
  final query = windowsTitleKey(request.text);
  if (query.isEmpty) return const [];
  final candidates = <String, String>{};
  for (final row in windowsTitleRows.split('\n')) {
    if (row.isEmpty) continue;
    final names = row.split('\t');
    for (final name in names) {
      candidates.putIfAbsent(name, () => names.first);
    }
  }
  final preferred = <String>{};
  for (final line in request.recent.take(100)) {
    final title = line.trim();
    if (title.isEmpty || title.length > 72 || title.contains('://')) continue;
    preferred.add(candidates.putIfAbsent(title, () => title));
  }
  final syllables = <int, List<String>>{};
  // Only retain readings relevant to this query. An empty list denotes a
  // real syllable that cannot match, so it must not be skipped like punctuation.
  for (final row in windowsReadingRows.split('\n')) {
    if (row.isEmpty) continue;
    final tab = row.indexOf('\t');
    final sound = row.substring(0, tab);
    final relevant = query.contains(sound[0]);
    for (final c in row.substring(tab + 1).runes) {
      if (relevant) {
        (syllables[c] ??= []).add(sound);
      } else {
        syllables[c] ??= [];
      }
    }
  }
  for (final c in 'abcdefghijklmnopqrstuvwxyz0123456789'.codeUnits) {
    syllables[c] = [String.fromCharCode(c)];
  }

  final scores = <String, (int, int)>{};
  var rank = 0;
  for (final entry in candidates.entries) {
    final current = rank++;
    final canonical = entry.value;
    final tokens = entry.key
        .toLowerCase()
        .runes
        .map((c) => syllables[c])
        .whereType<List<String>>()
        .toList();
    if (tokens.isEmpty || !tokens.first.any((s) => s[0] == query[0])) continue;
    final score = _match(query, tokens);
    if (score == 0) continue;
    final weight = score * 4 +
        (preferred.contains(canonical) ? 2 : 0) +
        (entry.key == canonical ? 1 : 0);
    if (weight > (scores[canonical]?.$1 ?? 0)) {
      scores[canonical] = (weight, current);
    }
  }
  final names = scores.keys.toList()
    ..sort((a, b) {
      final x = scores[a]!, y = scores[b]!;
      final byScore = y.$1.compareTo(x.$1);
      return byScore == 0 ? x.$2.compareTo(y.$2) : byScore;
    });
  return names.take(6).toList();
}

// Keep all viable offsets to handle initials interleaved with full syllables.
// A complete title always outranks a prefix, even one from the user's history.
int _match(String q, List<List<String>> tokens) {
  var positions = <int>{0};
  var best = 0;
  for (var i = 0; i < tokens.length && positions.isNotEmpty; i++) {
    final next = <int>{};
    for (final j in positions) {
      for (final s in tokens[i]) {
        if (q[j] != s[0]) continue;
        if (j + 1 == q.length ||
            (j + s.length == q.length && q.startsWith(s, j))) {
          if (i == tokens.length - 1) return 3;
          best = 2;
          continue;
        }
        next.add(j + 1);
        if (q.startsWith(s, j)) {
          next.add(j + s.length);
        } else if (best == 0 && s.startsWith(q.substring(j))) {
          best = 1;
        }
      }
    }
    positions = next;
  }
  return best;
}
