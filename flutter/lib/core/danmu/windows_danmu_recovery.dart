// SPDX-License-Identifier: GPL-3.0-only
part of 'windows_danmu_provider.dart';

/// Snapshot the exact playback filter. A change of style does not create
/// another chance to query the same window.
class WindowsDanmuVisibility {
  final bool scroll, top, bottom;
  final DanmuBlockFilter filter;
  late final String key = jsonEncode([scroll, top, bottom, filter.ruleKey]);

  WindowsDanmuVisibility(this.scroll, this.top, this.bottom, this.filter);
  factory WindowsDanmuVisibility.settings(DanmuSettings settings) =>
      WindowsDanmuVisibility(settings.showScroll, settings.showTop,
          settings.showBottom, settings.buildBlockFilter());

  bool get visible => scroll || top || bottom;
  bool allows(DanmuItem item) =>
      (item.mode == 1
          ? scroll
          : item.mode == 4
              ? bottom
              : top) &&
      !filter.isBlocked(item.text);

  int count(List<DanmuItem> rows, int index) {
    var n = 0;
    for (final item in rows) {
      if (item.timeMs ~/ 30000 == index && allows(item)) n++;
    }
    return n;
  }
}

/// Only exact candidates from this automatic search are eligible. Manual
/// searches share the page cache but never populate this shortlist.
class _Automatic {
  final DanmuMatchQuery query;
  final WindowsDanmuVisibility initial;
  final tracks = <String, _Episode>{};
  final complete = <bool>{};
  final resumed = <bool>{};
  final interrupted = <bool>{};
  final decisions = <(int, String), _Episode>{};
  String? selectedId;
  _Automatic(this.query, this.initial);

  void remember(List<_Episode> group) {
    for (final row in group) {
      if (tracks.length >= 24) break;
      tracks[row.url] = row;
    }
  }

  // The protocol's auto index proves the work/season and episode. For a
  // mid-play change require corroborating labels too. Never infer equivalent
  // cuts from directory position, sample size, or similar durations.
  static final _uncertain = RegExp(
    r'剪辑|删减|未删|加长|加更|特辑|特别|花絮|沉浸|会员|纯享|精编|精简|预告|先导|抢鲜|抢先|超前|彩蛋|短版|长版|番外|合集|合辑|上半场|下半场|预览|试看|未标集号|片头|片尾|偏移|时间轴|导演|剧场版|解说|重制|重映|cut\b|extended|trailer|preview|uncensored',
    caseSensitive: false,
  );
  static final _tag = RegExp(r'^【[^】]+】\s*');
  static final _digits = RegExp(r'\d+');
  static final _punctuation = RegExp(r'[\s_.·:：\-（）()]+');
  static String _fold(String value) => value
      .toLowerCase()
      .replaceFirst(_tag, '')
      .replaceAll(_punctuation, '')
      .replaceAllMapped(RegExp(r'(?<!\d)0+(?=\d)'), (_) => '');

  static final _number = RegExp(r'^(?:第(\d{1,5})集|(?:ep?|#)?(\d{1,5}))$');
  static String _episodeLabel(DanmuCandidate item) {
    final name = _fold(item.animeTitle);
    var label = _fold(item.episodeTitle);
    if (name.isNotEmpty && label.startsWith(name)) {
      label = label.substring(name.length);
    }
    final match = _number.firstMatch(label);
    return match == null ? label : '#${match[1] ?? match[2]}';
  }

  bool trusted(_Episode episode) {
    final item = episode.candidate;
    final label = _episodeLabel(item);
    return item.confidence == 1 &&
        label.isNotEmpty &&
        (_digits.hasMatch(label) || label.contains('第')) &&
        !_uncertain.hasMatch(
            '${query.title} ${query.episodeTitle} ${item.animeTitle} ${item.episodeTitle}');
  }

  bool comparable(_Episode a, _Episode b) {
    final x = a.candidate, y = b.candidate;
    if (a.url == b.url ||
        x.confidence != 1 ||
        y.confidence != 1 ||
        a.year != b.year ||
        _fold(x.animeTitle) != _fold(y.animeTitle)) {
      return false;
    }
    return trusted(b) && _episodeLabel(x) == _episodeLabel(y);
  }

  void record((int, String) key, _Episode track) {
    // A bounded history for seeks. Keep the winning source, never two tracks
    // in a single rendered window.
    if (decisions.length >= 256 && !decisions.containsKey(key)) {
      decisions.remove(decisions.keys.first);
    }
    decisions[key] = track;
  }
}

class WindowsDanmuReplacement {
  final _Episode _track;
  final List<DanmuItem> items;
  DanmuCandidate get candidate => _track.candidate;
  WindowsDanmuReplacement._(this._track, this.items);
}

extension WindowsDanmuRecovery on WindowsDanmuProvider {
  /// Returns null synchronously for an already evaluated or dense window.
  /// Only a settled, current window may start an asynchronous comparison.
  Future<WindowsDanmuReplacement?>? reviewWindow(
    DanmuEpisodeSession session,
    int index,
    List<DanmuItem>? rows,
    WindowsDanmuVisibility visibility,
    DanmuCancelToken token,
  ) {
    final state = _automatic;
    final active = _playing;
    if (_closed ||
        state == null ||
        active == null ||
        !visibility.visible ||
        !identical(session, _session) ||
        token.isCancelled) {
      return null;
    }
    final key = (index, visibility.key);
    final prior = state.decisions[key];
    if (prior != null) {
      if (prior.url == active.url) return null;
      return _restore(prior, index, token);
    }
    if (rows == null) return null;
    final visible = visibility.count(rows, index);
    if (visible >= WindowsDanmuProvider.dense || !state.trusted(active)) {
      state.record(key, active);
      return null;
    }
    return _compare(state, active, key, visible, visibility, token);
  }

  Future<WindowsDanmuReplacement?> _restore(
      _Episode target, int index, DanmuCancelToken token) async {
    final data = await _load(target, index, token);
    token.throwIfCancelled();
    return data == null
        ? null
        : WindowsDanmuReplacement._(target, data.slice(index));
  }

  Future<WindowsDanmuReplacement?> _compare(
      _Automatic state,
      _Episode active,
      (int, String) key,
      int current,
      WindowsDanmuVisibility visibility,
      DanmuCancelToken parent) async {
    final token = DanmuCancelToken();
    parent.onCancel(token.cancel);
    final deadline = Timer(const Duration(seconds: 9), token.cancel);
    final tried = <String>{active.url};
    final index = key.$1;
    var remaining = 3;
    bool? loading;
    WindowsDanmuReplacement? winner;

    Future<bool> consider(Iterable<_Episode> candidates) async {
      for (final other in candidates) {
        token.throwIfCancelled();
        if (!tried.add(other.url) || !state.comparable(active, other)) continue;
        remaining--;
        final data = await _load(other, index, token);
        token.throwIfCancelled();
        if (data != null) {
          final rows = data.slice(index);
          final count = visibility.count(rows, index);
          if (count > current &&
              (current == 0 ||
                  count >= WindowsDanmuProvider.dense &&
                      count >= 2 * current)) {
            winner = WindowsDanmuReplacement._(other, rows);
            return true;
          }
        }
        if (remaining == 0) return true;
      }
      return false;
    }

    try {
      if (!await consider(state.tracks.values.toList())) {
        for (final extra in [false, true]) {
          token.throwIfCancelled();
          // The initial dense hit may have cancelled a streaming catalogue
          // before another exact track arrived. Allow one resume per phase
          // and a single retry if playback interrupted a partial catalogue.
          if (state.complete.contains(extra) || !state.resumed.add(extra)) {
            continue;
          }
          loading = extra;
          var stop = false;
          await for (final group in _catalog(state.query, extra, token,
              manual: false, automatic: state)) {
            stop = await consider(group);
            if (stop) break;
          }
          loading = null;
          if (stop) break;
        }
      }
    } on DanmuCancelledException {
      parent.throwIfCancelled();
    } finally {
      if (parent.isCancelled &&
          loading != null &&
          state.interrupted.add(loading)) {
        state.resumed.remove(loading);
      }
      deadline.cancel();
      parent.removeCancelHook(token.cancel);
      token.cancel();
    }
    parent.throwIfCancelled();
    if (_closed || _automatic != state || _playing != active) return null;
    state.record(key, winner?._track ?? active);
    return winner;
  }

  /// Called synchronously by the owner only after it checks that the clock,
  /// filter, binding and cancellation token still describe the same request.
  DanmuEpisodeSession adopt(WindowsDanmuReplacement result) {
    _playing = result._track;
    _automatic?.selectedId = result.candidate.boundEpisodeId;
    return _session = DanmuEpisodeSession(
        boundEpisodeId: result.candidate.boundEpisodeId, segmented: true);
  }
}
