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

typedef _EpisodeLabel = ({int? date, String part, String ordinal});
typedef _TrackIdentity = ({
  String title,
  int year,
  _EpisodeLabel label,
  String timing
});

/// Only exact candidates from this automatic search are eligible. Manual
/// searches share the page cache but never populate this shortlist.
class _Automatic {
  static const maxTracks = 24;
  final DanmuMatchQuery query;
  final WindowsDanmuVisibility initial;
  // A null entry is a conflict. A later repeat must not revive the URL.
  final _observed = <String, _Episode?>{};
  final complete = <bool>{};
  final resumed = <bool>{};
  final interrupted = <bool>{};
  final decisions = <(int, String), _Episode>{};
  String? selectedId;
  _Automatic(this.query, this.initial);

  static bool _sameRow(_Episode a, _Episode b) =>
      a.supplement == b.supplement &&
      a.candidate.sourceOrigin == b.candidate.sourceOrigin &&
      a.tvId == b.tvId &&
      a.identity != null &&
      a.identity == b.identity;

  void observe(List<_Episode> group) {
    for (final row in group) {
      final preview = _observed[row.url];
      if (preview != null) {
        if (!_sameRow(preview, row)) _observed[row.url] = null;
      } else if (_observed.length < maxTracks &&
          !_observed.containsKey(row.url)) {
        _observed[row.url] = row;
      }
    }
  }

  void finish(bool supplement, List<_Episode> exact) {
    if (!complete.add(supplement)) return;
    observe(exact);
    final urls = exact.map((e) => e.url).toSet();
    _observed.updateAll((url, row) =>
        row?.supplement == supplement && !urls.contains(url) ? null : row);
  }

  Iterable<_Episode> get tracks => _observed.values
      .whereType<_Episode>()
      .where((row) => complete.contains(row.supplement));

  bool confirmed(_Episode row) {
    final known = _observed[row.url];
    return known != null &&
        complete.contains(row.supplement) &&
        _sameRow(known, row);
  }

  // The protocol's auto index proves the work/season and episode. For a
  // mid-play change require corroborating labels too. Never infer equivalent
  // cuts from directory position, sample size, or similar durations.
  static final _uncertain = RegExp(
    r'剪辑|删减|未删|加长|加更|特辑|特别|花絮|沉浸|会员|纯享|精编|精简|预告|先导|抢鲜|抢先|超前|彩蛋|短版|长版|番外|合集|合辑|上半场|下半场|预览|试看|未标集号|片头|片尾|偏移|时间轴|导演|剧场版|解说|重制|重映|cut\b|extended|trailer|preview|uncensored',
    caseSensitive: false,
  );
  static final _punctuation = RegExp(r'[\s_.·:：\-（）()《》]+');
  static String _fold(String value) =>
      value.toLowerCase().replaceAll(_punctuation, '');

  static final _year = RegExp(r'^(?:19|20)\d{2}$');
  static final _suffixYear = RegExp(r'\(((?:19|20)\d{2})\)(?=【|$)');
  static final _date = RegExp(
      r'^((?:19|20)\d{2})(?:(\d\d)(\d\d)|[-./年](\d{1,2})[-./月](\d{1,2})日?)(?!\d)期?');
  static final _part = RegExp(r'(?:([上中下])|[（(]([上中下])[）)])$');
  static final _number = RegExp(
      r'^(?:第?(\d{1,5}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二三四五六七八九])([集话話期])|(?:episode|ep?|#)(\d{1,5})|(\d{1,3}))$');

  // Validate before removing punctuation: 1-2, 1080p and a bare year must
  // never become an episode number. Keep the date, issue and part separate.
  static _EpisodeLabel? _episodeLabel(String raw, String title) {
    if (RegExp(r'\d\s+\d').hasMatch(raw)) return null;
    var label = raw.toLowerCase().replaceAll(RegExp(r'\s+'), '');
    final name = title.toLowerCase().replaceAll(RegExp(r'\s+'), '');
    if (name.isNotEmpty && label.startsWith(name)) {
      label =
          label.substring(name.length).replaceFirst(RegExp(r'^[:：·_-]+'), '');
    }
    final part = _part.firstMatch(label);
    final section = part?[1] ?? part?[2] ?? '';
    if (part != null) label = label.substring(0, part.start);
    final date = _date.firstMatch(label);
    int? day;
    if (date != null) {
      final y = int.parse(date[1]!);
      final m = int.parse((date[2] ?? date[4])!);
      final d = int.parse((date[3] ?? date[5])!);
      final parsed = DateTime.utc(y, m, d);
      if (parsed.month != m || parsed.day != d) return null;
      day = y * 10000 + m * 100 + d;
      label = label.substring(date.end);
      if (label.isEmpty) return (date: day, part: section, ordinal: '');
    }
    final number = _number.firstMatch(label);
    if (number == null || (date != null && number[2] == null)) return null;
    final rawNumber = (number[1] ?? number[3] ?? number[4])!;
    final n = int.tryParse(rawNumber) ?? rawNumber;
    if (n == 0) return null;
    final unit = number[2] == '期' ? '期' : '集';
    return (date: day, part: section, ordinal: '$unit$n');
  }

  // These are local comparisons only. Preserve field names and units even
  // for zero offsets, and never treat an invalid value as an absent field.
  static const _fields = [
    'duration',
    'durationMs',
    'durationSec',
    'offset',
    'offsetMs',
    'introMs',
    'version',
    'edition',
    'timeline',
    'timelineId',
  ];
  static String? _timing(Map row) {
    final values = <String, Object>{};
    for (final key in _fields) {
      if (!row.containsKey(key)) continue;
      final value = row[key];
      if (value is num
          ? !value.isFinite
          : value is! String || value.trim().isEmpty) {
        return null;
      }
      if (key.startsWith('duration') ||
          key.startsWith('offset') ||
          key == 'introMs') {
        final n = num.tryParse(value.toString());
        if (n == null ||
            !n.isFinite ||
            key.startsWith('duration') && n <= 0 ||
            key == 'introMs' && n < 0) {
          return null;
        }
      }
      values[key] = value;
    }
    return jsonEncode(values);
  }

  _TrackIdentity? identify(DanmuCandidate item, Map show, Map row) {
    final raw = show['title'] as String;
    final suffix = _suffixYear.firstMatch(raw)?[1];
    final stamp = (show['year'] ?? suffix)?.toString();
    final wanted = RegExp(r'^(?:19|20)\d\d').stringMatch(query.year);
    if (item.confidence != 1 ||
        stamp == null ||
        !_year.hasMatch(stamp) ||
        suffix != null && suffix != stamp ||
        wanted != null && wanted != stamp ||
        _uncertain.hasMatch(
            '${query.title} ${query.episodeTitle} ${item.animeTitle} ${item.episodeTitle}')) {
      return null;
    }
    final name = item.animeTitle.replaceFirst(_suffixYear, '').trim();
    final title = _fold(name);
    final requested = query.title
        .replaceFirst(WindowsDanmuProvider._suffix, '')
        .replaceFirst(_suffixYear, '')
        .trim();
    if (title.isEmpty || title != _fold(requested)) return null;
    final label = _episodeLabel(item.episodeTitle, name);
    final target = _episodeLabel(query.episodeTitle, requested);
    // A date-only request may have been disambiguated with local issue hints.
    if (label == null ||
        target == null ||
        label.date != target.date ||
        label.part != target.part ||
        label.ordinal != target.ordinal &&
            !(target.ordinal.isEmpty && label.ordinal.startsWith('期'))) {
      return null;
    }
    final timing = _timing(row);
    if (timing == null) return null;
    return (title: title, year: int.parse(stamp), label: label, timing: timing);
  }

  bool trusted(_Episode episode) =>
      episode.identity != null &&
      (!complete.contains(episode.supplement) || confirmed(episode));

  bool comparable(_Episode a, _Episode b) =>
      a.url != b.url &&
      confirmed(a) &&
      confirmed(b) &&
      a.identity == b.identity;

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
      if (!state.comparable(active, prior)) return null;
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
        if (!state.comparable(active, other) || !tried.add(other.url)) continue;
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
      if (!await consider(state.tracks.toList())) {
        for (final extra in [false, true]) {
          token.throwIfCancelled();
          // The initial dense hit may have cancelled a streaming catalogue
          // before another exact track arrived. Allow one resume per phase
          // and a single retry if playback interrupted a partial catalogue.
          if (state.complete.contains(extra) || !state.resumed.add(extra)) {
            continue;
          }
          loading = extra;
          // Only the completed catalogue can approve a replacement. Its
          // exact indices can change after more shows have been identified.
          await _catalog(state.query, extra, token,
                  manual: false, automatic: state)
              .drain<void>();
          loading = null;
          if (extra == active.supplement && !state.confirmed(active)) break;
          if (await consider(state.tracks.toList())) break;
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
