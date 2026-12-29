// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:isolate';
import 'dart:math' as math;

import 'package:crypto/crypto.dart';

import 'block_filter.dart';
import 'danmu_prefs.dart';
import 'provider.dart';
import 'windows_danmu_worker.dart';

part 'windows_danmu_recovery.dart';

String _key(String value) => sha256.convert(utf8.encode(value)).toString();

class _Episode {
  final String url;
  final String? tvId;
  final DanmuCandidate candidate;
  final _TrackIdentity? identity;
  final bool supplement;
  _Episode(this.url, this.tvId, this.candidate, this.identity, this.supplement);
}

class _Coverage {
  final String page;
  final int start;
  final int end;
  final bool full;
  final List<DanmuItem> items;

  _Coverage(this.page, this.start, this.end, this.full, this.items);

  bool covers(int index) => full || index >= start && index <= end;
  int lowerBound(int time) {
    var lo = 0, hi = items.length;
    while (lo < hi) {
      final mid = (lo + hi) >>> 1;
      if (items[mid].timeMs < time) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  }

  List<DanmuItem> slice(int index) =>
      items.sublist(lowerBound(index * 30000), lowerBound((index + 1) * 30000));

  static Future<_Coverage?> parse(
      String page, int index, BuiltinReply response) async {
    try {
      final rows = response['rows'];
      if (rows is List && rows.length > 1200) {
        return await Isolate.run(() => decode(page, index, response));
      }
      return decode(page, index, response);
    } on Object {
      return null;
    }
  }

  static _Coverage? decode(String page, int index, BuiltinReply response) {
    final rows = response['rows'];
    if (rows is! List) return null;
    final full = response['full'] == true;
    final begin = response['first'] as int;
    final end = response['last'] as int;
    if (begin < 0 ||
        begin > index ||
        end < index ||
        end - begin >= 12 ||
        rows.length > (full ? 12000 : 1500 * (end - begin + 1))) {
      return null;
    }
    final items = <DanmuItem>[];
    var previous = -1;
    var sequence = 0;
    for (final row in rows) {
      final time = row[0] as int;
      if (time < previous || time < 0 || time >= 86400000) return null;
      sequence = time == previous ? sequence + 1 : 0;
      previous = time;
      // Do not collapse repeated text from different viewers on the same feed.
      items.add(DanmuItem(
        id: '$time-${sequence.toString().padLeft(4, '0')}',
        timeMs: time,
        mode: row[1] as int,
        rgbColor: row[2] as int,
        text: row[3] as String,
      ));
    }
    return _Coverage(page, begin, end, full, items);
  }
}

/// The catalog and playback URLs live only inside this player. A saved manual
/// choice is resolved again by opaque ID, never executed as a URL.
class WindowsDanmuProvider implements DanmuProvider, SerialDanmuProvider {
  static const dense = 30;
  static const prefix = 'builtin:';
  static const _labels = {
    'imgo': '芒果 TV',
    'youku': '优酷',
    'tencent': '腾讯视频',
    'iqiyi': '爱奇艺',
    'bilibili': '哔哩哔哩',
    'sohu': '搜狐',
    'leshi': '乐视',
    'migu': '咪咕',
    'renren': '人人视频',
    'hanjutv': '韩剧 TV',
    'aiyifan': '爱壹帆',
    '360': '360',
    '360kan': '360',
    'douban': '豆瓣',
  };
  static String label(String origin) =>
      _labels[origin.replaceFirst(prefix, '')] ?? '内置';
  static bool isBinding(String id) => id.startsWith('ctdm:');
  static final _suffix = RegExp(
    r'(?:\((?:19\d\d|20\d\d|n/a|0)?\))?【[^】]*】\s*from\s+[\w.&+ -]+$',
    caseSensitive: false,
  );

  final BuiltinJob _job;
  final _tokens = <DanmuCancelToken>{};
  // Keep server cool-downs across switches and player reopens. No account
  // identifiers, titles, credentials or episode URLs are retained here.
  static final _runtimePauses = <String, DateTime>{};
  final Map<String, DateTime> _pauses;
  final _pages = <String, _Episode>{};
  final _segments = <_Coverage>[];
  _Coverage? _whole;
  _Episode? _playing;
  DanmuEpisodeSession? _session;
  _Automatic? _automatic;
  int _selection = 0;

  void pinTrack() {
    _selection++;
    _automatic = null;
  }

  bool _closed = false;

  WindowsDanmuProvider({BuiltinJob? job})
      : _pauses = job == null ? _runtimePauses : {},
        _job = job ?? WindowsDanmuWorker().run;

  void close() {
    pinTrack();
    _session = null;
    _closed = true;
    for (final token in _tokens.toList()) {
      token.cancel();
    }
    _tokens.clear();
    _pages.clear();
    _segments.clear();
    _whole = null;
    _playing = null;
  }

  Stream<BuiltinReply> _run(BuiltinReply query, DanmuCancelToken? parent,
      {void Function()? onGroupsComplete}) async* {
    if (_closed) return;
    parent?.throwIfCancelled();
    final token = DanmuCancelToken();
    _tokens.add(token);
    parent?.onCancel(token.cancel);
    _pauses.removeWhere((_, until) => !until.isAfter(DateTime.now()));
    try {
      await for (final reply
          in _job({...query, 'paused': _pauses.keys.toList()}, token)) {
        token.throwIfCancelled();
        final done = reply['done'];
        final delays = reply['pauses'] ?? (done is Map ? done['pauses'] : null);
        if (delays is Map) {
          for (final pair in delays.entries) {
            final seconds = (pair.value as num).toInt().clamp(60, 86400);
            final until = DateTime.now().add(Duration(seconds: seconds));
            if (_pauses[pair.key]?.isAfter(until) != true) {
              _pauses[pair.key as String] = until;
            }
          }
        }
        if (done is Map) {
          onGroupsComplete = null;
          if (done['failed'] != true) yield done as BuiltinReply;
        } else if (reply['group'] is List) {
          yield {'shows': reply['group'], 'partial': true};
        }
      }
      if (!token.isCancelled) onGroupsComplete?.call();
    } catch (_) {
      parent?.throwIfCancelled();
      // Unavailable feeds are independent from the other sources and video.
    } finally {
      parent?.removeCancelHook(token.cancel);
      _tokens.remove(token);
      token.cancel();
    }
  }

  void _remember(_Episode episode) {
    final id = episode.candidate.boundEpisodeId;
    _pages.remove(id);
    _pages[id] = episode;
    while (_pages.length > 16000) {
      _pages.remove(_pages.keys.first);
    }
  }

  static Future<List<String>> _ids(List episodes) => Isolate.run(
      () => [for (final row in episodes) 'ctdm:${_key(row['url'] as String)}']);

  Stream<List<_Episode>> _catalog(
    DanmuMatchQuery q,
    bool supplement,
    DanmuCancelToken? token, {
    required bool manual,
    _Automatic? automatic,
    String savedId = '',
  }) async* {
    final title = q.title.replaceFirst(_suffix, '').trim();
    if (title.isEmpty || title.length > 120) return;
    final year =
        int.tryParse(RegExp(r'^(?:19|20)\d\d').stringMatch(q.year) ?? '');
    final request = <String, dynamic>{
      'method': 'search',
      'title': title,
      'episode': q.episodeTitle,
      'supplement': supplement,
      'movie': q.isMovie,
      'generated': q.generated,
      if (year != null) 'year': year,
      if (q.hints.isNotEmpty) 'hints': q.hints.take(32).toList(),
      if (q.seasonNumber != null) 'season': q.seasonNumber,
    };
    final seen = <String>{};
    final streamed = <_Episode>[];
    await for (final reply in _run(request, token, onGroupsComplete: () {
      // A group-only stream can finish normally. The packaged worker
      // distinguishes a truncated subprocess response from normal EOF.
      if (streamed.isNotEmpty) automatic?.finish(supplement, streamed);
    })) {
      if (reply['shows'] is! List) continue;
      final rows = <_Episode>[];
      final exactRows = <_Episode>[];
      for (final show in reply['shows'] as List) {
        final source = prefix + (show['source'] as String);
        final name = show['title'] as String;
        final animeId = _key('$source\n$name');
        if (!manual &&
            q.originOverride.startsWith(prefix) &&
            savedId.isEmpty &&
            (q.originOverride != source ||
                q.animeIdOverride.isNotEmpty && q.animeIdOverride != animeId)) {
          continue;
        }
        final episodes = show['episodes'] as List;
        final exactIndex = show['auto'];
        final ids = (manual || savedId.isNotEmpty) && episodes.length > 150
            ? await _ids(episodes)
            : null;
        token?.throwIfCancelled();
        for (var index = 0; index < episodes.length; index++) {
          final exact = index == exactIndex;
          if (!exact && !manual && savedId.isEmpty) continue;
          final row = episodes[index];
          final url = row['url'] as String;
          final id = ids?[index] ?? 'ctdm:${_key(url)}';
          if (savedId.isNotEmpty && id != savedId) continue;
          final first = seen.add(id);
          if (!first && automatic == null) continue;
          final candidate = DanmuCandidate(
            sourceOrigin: source,
            animeId: animeId,
            animeTitle: name.replaceFirst(_suffix, '').trim(),
            boundEpisodeId: id,
            episodeTitle: row['title'] as String,
            confidence: exact ? 1 : .5,
          );
          final episode = _Episode(url, row['tvId'] as String?, candidate,
              automatic?.identify(candidate, show, row), supplement);
          if (automatic != null) exactRows.add(episode);
          if (!first) continue;
          _remember(episode);
          rows.add(episode);
        }
      }
      if (automatic != null) {
        if (reply['partial'] == true) {
          automatic.observe(exactRows);
          streamed.addAll(rows.take(_Automatic.maxTracks - streamed.length));
        } else {
          automatic.finish(supplement, exactRows);
        }
      }
      if (rows.isNotEmpty) yield rows;
    }
  }

  // While loading the first window, keep reading the bounded automatic
  // catalogue. An already available final snapshot must not be lost just
  // because its URLs also appeared in a preview. A dense hit still returns
  // immediately and cancels outstanding work through the selection token.
  Stream<List<_Episode>> _readAhead(Stream<List<_Episode>> source) {
    final groups = StreamController<List<_Episode>>(sync: true);
    late final StreamSubscription<List<_Episode>> reader;
    reader = source.listen((rows) {
      // A lone preview cannot offer a replacement yet. Keep the existing
      // early stop and resume its search only if a later window is sparse.
      if (rows.length == 1) reader.pause();
      groups.add(rows);
    }, onError: groups.addError, onDone: groups.close);
    groups.onResume = reader.resume;
    groups.onCancel = () async {
      // Complete in the caller's zone without waiting for an outstanding
      // network read. The selection token also stops the worker process.
      unawaited(reader.cancel().onError<DanmuCancelledException>((_, __) {}));
    };
    return groups.stream;
  }

  Stream<List<DanmuCandidate>> searchGroups(DanmuMatchQuery query,
      {DanmuCancelToken? cancelToken}) async* {
    final seen = <String>{};
    for (final extra in [false, true]) {
      await for (final group
          in _catalog(query, extra, cancelToken, manual: true)) {
        final list = [
          for (final row in group)
            if (seen.add(row.candidate.boundEpisodeId)) row.candidate,
        ];
        if (list.isNotEmpty) {
          yield [
            ...list.where((c) => c.confidence == 1),
            ...list.where((c) => c.confidence < 1)
          ];
        }
        if (seen.length >= 12000) return;
      }
    }
  }

  @override
  Future<List<DanmuCandidate>> matchOrSearch(DanmuMatchQuery query,
      {DanmuCancelToken? cancelToken}) async {
    final rows = <DanmuCandidate>[];
    await for (final list in searchGroups(query, cancelToken: cancelToken)) {
      rows.addAll(list);
    }
    return rows;
  }

  @override
  Future<List<DanmuCandidate>> listEpisodes(String sourceOrigin, String animeId,
      {DanmuCancelToken? cancelToken}) async {
    cancelToken?.throwIfCancelled();
    return [
      for (final row in _pages.values)
        if (row.candidate.animeId == animeId &&
            row.candidate.sourceOrigin == sourceOrigin)
          row.candidate,
    ];
  }

  /// The user-selected ID takes precedence even when another track is denser.
  /// Count only the actual playback window, excluding hidden modes and words.
  Future<DanmuCandidate?> select(
    DanmuMatchQuery query,
    DanmuSettings settings,
    int Function() position, {
    String savedId = '',
    DanmuCancelToken? cancelToken,
    void Function(DanmuCandidate)? preview,
    bool Function()? mayExpand,
  }) async {
    if (!settings.effectiveEnabled ||
        !settings.hasVisibleMode ||
        _closed ||
        settings.serverUrls.trim().isNotEmpty) {
      return null;
    }
    cancelToken?.throwIfCancelled();
    pinTrack();
    final generation = _selection;
    final pinned = savedId.isNotEmpty ||
        query.originOverride.isNotEmpty ||
        query.animeIdOverride.isNotEmpty ||
        query.generated ||
        query.isMovie;
    if (!isBinding(savedId)) savedId = '';
    if (savedId.isNotEmpty && _pages.containsKey(savedId)) {
      return _pages[savedId]!.candidate;
    }
    if (query.generated && savedId.isEmpty) return null;
    final visibility = WindowsDanmuVisibility.settings(settings);
    final automatic = pinned ? null : _Automatic(query, visibility);
    final tried = <String>{};
    var bestCount = -1;
    _Episode? best;
    _Coverage? winning;
    final operation = DanmuCancelToken();
    cancelToken?.onCancel(operation.cancel);
    final deadline = Timer(const Duration(seconds: 14), operation.cancel);
    int window() => math.max(0, position() + settings.timeOffsetMs) ~/ 30000;
    int count(_Coverage data, int index) =>
        visibility.count(data.slice(index), index);
    int? comparedWindow;
    bool deferred = false;
    try {
      for (final extra in [false, true]) {
        var attempts = 0;
        final source = _catalog(query, extra, operation,
            manual: false, savedId: savedId, automatic: automatic);
        await for (final group
            in automatic == null ? source : _readAhead(source)) {
          for (final episode in group) {
            operation.throwIfCancelled();
            if (_closed) return null;
            if (savedId.isNotEmpty) return episode.candidate;
            if (!tried.add(episode.url)) continue;
            attempts++;
            var index = window();
            var segment = await _load(episode, index, operation);
            // A seek or window transition during a slow read must not let a
            // previously dense intro win the comparison at the new position.
            if (index != window()) {
              index = window();
              segment = await _load(episode, index, operation);
            }
            if (segment != null && !_closed && index == window()) {
              if (comparedWindow != index) {
                comparedWindow = index;
                bestCount = winning != null && winning.covers(index)
                    ? count(winning, index)
                    : -1;
              }
              final visible = count(segment, index);
              if (visible > bestCount) {
                bestCount = visible;
                best = episode;
                winning = segment;
                deferred = automatic != null &&
                    visible < dense &&
                    mayExpand?.call() == false;
                if (deferred ||
                    visible >= dense ||
                    query.originOverride.startsWith(prefix)) {
                  return episode.candidate;
                }
                if (visible > 0) preview?.call(episode.candidate);
              }
            }
            if (extra && attempts >= 3) break;
          }
          if (extra && attempts >= 3) break;
        }
      }
    } on DanmuCancelledException {
      cancelToken?.throwIfCancelled();
      if (_closed) return null;
      // Preserve a usable preview when the operation's own budget is exhausted.
    } finally {
      deadline.cancel();
      cancelToken?.removeCancelHook(operation.cancel);
      operation.cancel();
      if (automatic != null &&
          best != null &&
          !_closed &&
          generation == _selection &&
          comparedWindow == window() &&
          cancelToken?.isCancelled != true) {
        automatic.selectedId = best.candidate.boundEpisodeId;
        if (!deferred) {
          automatic.record((comparedWindow!, visibility.key), best);
        }
        _automatic = automatic;
      }
    }
    cancelToken?.throwIfCancelled();
    if (generation != _selection || comparedWindow != window()) return null;
    if (winning != null) _cache(winning);
    return best?.candidate;
  }

  @override
  Future<DanmuEpisodeSession> openSession(String boundEpisodeId,
      {DanmuCancelToken? cancelToken}) async {
    cancelToken?.throwIfCancelled();
    final episode = _pages[boundEpisodeId];
    if (_closed || episode == null) throw const DanmuCancelledException();
    final state = _automatic;
    if (state != null && state.selectedId != boundEpisodeId) pinTrack();
    _playing = episode;
    return _session =
        DanmuEpisodeSession(boundEpisodeId: boundEpisodeId, segmented: true);
  }

  @override
  Future<List<DanmuItem>> fetchWindow(
      DanmuEpisodeSession session, int windowIndex,
      {DanmuCancelToken? cancelToken}) async {
    final token = cancelToken ?? DanmuCancelToken();
    final rows = await readTrack(session, windowIndex, cancelToken: token);
    final state = _automatic;
    if (state == null) return rows;
    final changed =
        await reviewWindow(session, windowIndex, rows, state.initial, token);
    token.throwIfCancelled();
    if (changed == null ||
        _automatic != state ||
        !identical(session, _session)) {
      return rows;
    }
    _playing = changed._track;
    return changed.items;
  }

  /// Raw read used for prefetch and immediate display before any later review.
  Future<List<DanmuItem>> readTrack(
      DanmuEpisodeSession session, int windowIndex,
      {DanmuCancelToken? cancelToken}) async {
    final ep = _playing;
    if (ep == null || !identical(session, _session)) {
      throw const DanmuCancelledException();
    }
    final segment = await _load(ep, windowIndex, cancelToken);
    if (segment == null) throw const FormatException('暂时无法读取弹幕片段');
    return segment.slice(windowIndex);
  }

  void _cache(_Coverage data) {
    if (_closed) return;
    if (data.full) {
      _whole = data;
    } else {
      _segments
          .removeWhere((v) => v.page == data.page && v.start == data.start);
      _segments.add(data);
      var size = _segments.fold<int>(0, (n, part) => n + part.items.length);
      while (_segments.length > 12 || size > 18000) {
        size -= _segments.removeAt(0).items.length;
      }
    }
  }

  Future<_Coverage?> _load(
      _Episode episode, int index, DanmuCancelToken? token) async {
    token?.throwIfCancelled();
    if (_closed || index < 0 || index >= 2880) return null;
    final key = episode.candidate.boundEpisodeId;
    if (_whole?.page == key) return _whole;
    for (final data in _segments.reversed) {
      if (data.page == key && data.covers(index)) return data;
    }
    final request = <String, dynamic>{
      'method': 'window',
      'index': index,
      'url': episode.url,
      if (episode.tvId != null) 'tvId': episode.tvId,
    };
    await for (final response in _run(request, token)) {
      token?.throwIfCancelled();
      if (_closed) return null;
      final coverage = await _Coverage.parse(key, index, response);
      token?.throwIfCancelled();
      if (_closed) return null;
      if (coverage != null) {
        _cache(coverage);
        return coverage;
      }
    }
    return null;
  }
}
