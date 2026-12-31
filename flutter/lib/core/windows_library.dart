import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/foundation.dart';

import 'cloudtv_windows.dart' show CloudFailure, CloudReply;
import 'models.dart';
import 'windows_catalog.dart';
import 'windows_episode_map.dart';
import 'windows_routes.dart' show WindowsEpisodes;

part 'windows_bindings.dart';
part 'windows_source_rules.dart';

typedef WindowsApi = Future<CloudReply> Function(
    String method, String path, Map<String, dynamic>? data,
    {String? ifMatch, int? schema});
typedef Json = Map<String, dynamic>;

String _uuid() {
  final rng = Random.secure();
  final bytes = List.generate(16, (_) => rng.nextInt(256));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  final s = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
  return '${s.substring(0, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}-${s.substring(16, 20)}-${s.substring(20)}';
}

/// Keep the Android LibraryWire coordinate. Unknown labels are local to a VOD.
String windowsEpisode(WatchHistoryEntry h) {
  final name = h.episode.trim().toLowerCase();
  if (WindowsEpisodes.isOpaque(name)) return name;
  if (name == '正片' || name == 'feature') return 'feature';
  if (RegExp(r'^s\d{1,3}-?e\d{1,5}$').hasMatch(name)) return name;
  final n = RegExp(r'^(?:第|ep(?:isode)?\s*)?(\d{1,6}|1000000)[集话話期]?$')
      .firstMatch(name);
  if (n != null) return 'ep-${int.parse(n[1]!)}';
  final tagged = WindowsEpisodeMap.tag(name);
  if (tagged != null) return tagged;
  return WindowsEpisodes.localId(h.id, h.episode, h.index);
}

/// The start belongs to a single player opening, even on same-episode replays.
class WindowsPlaybackStart {
  WindowsPlaybackStart(this.library, this.position)
      : observed = library.cursor ?? 0;
  final WindowsLibrary library;
  final int position, observed;
  bool userSeek = false;
}

/// The server receives only explicitly constructed operations. Local samples,
/// interrupted batches and individual unresolved edits have separate lifetimes.
class WindowsLibrary extends ChangeNotifier {
  WindowsLibrary(this.catalog, this.write, this.scheduleSync);
  final WindowsCatalog catalog;
  final Future<void> Function(Json data) write;
  final VoidCallback scheduleSync;
  static const base = '/api/v2/me/library';
  static const schedulePath = '/api/v2/me/series-schedule';
  String status = '未同步', scheduleStatus = '未同步';
  int? cursor;
  int schema = 1;
  int deviceSeq = 0;
  String device = '';
  Map<String, Json> rows = {};
  final pending = <String, Json>{};
  final samples = <String, Json>{};
  String? _playing;
  WindowsPlaybackStart? _playback;
  final _observations = <String, int>{};
  final _sessions = <String, String>{};
  // Only canonical date captions are retained for opaque phone IDs. This
  // account-local display cache is never used to authorize an episode jump.
  final _dateCaptions = <String, String>{};
  String episodeCaption(String id) =>
      WindowsEpisodes.caption(_dateCaptions[id] ?? id);

  final _scheduleEdits = <String, dynamic>{};
  bool get scheduleDirty => _scheduleEdits.isNotEmpty;
  final shows = <String, Json>{};
  Json? flight;
  Future<void> _writes = Future.value();
  bool active = true;
  bool readable = true;
  List<Json> get conflicts =>
      pending.values.where((p) => p['conflict'] != null).toList();
  Future<T> _enqueue<T>(Future<T> Function() action) {
    final result = _writes.then((_) async {
      if (!readable) throw StateError('记录文件无法读取，已停止覆盖');
      return action();
    });
    _writes = result.then<void>((_) {}, onError: (Object _) {
      status = '本机保存失败';
    });
    return result;
  }

  // Snapshot at the head of the queue. Otherwise a save queued behind a
  // slow favourite write could restore the previous contents of that row.
  Future<void> persist() => _enqueue(() => write(_snapshot()));
  Json _snapshot() => <String, dynamic>{
        'owner': catalog.owner,
        'device': device,
        'schema': schema,
        'cursor': cursor,
        'deviceSeq': deviceSeq,
        // Rows, samples, batches and individual schedule entries are replaced,
        // never mutated. Freeze only their indexes and the mutable edit fields.
        'rows': Map.of(rows),
        'pending': {for (final e in pending.entries) e.key: Map.of(e.value)},
        'samples': Map.of(samples),
        'dateCaptions': Map.of(_dateCaptions),
        'flight': flight,
        'shows': Map.of(shows),
        'edits': Map.of(_scheduleEdits)
      };

  void restore(Json data) {
    if (data['owner'] != catalog.owner) throw const FormatException();
    device = data['device'];
    cursor = data['cursor'];
    schema = data['schema'];
    deviceSeq = data['deviceSeq'];
    rows = Map<String, Json>.from(data['rows']);
    pending.addAll(Map<String, Json>.from(data['pending']));
    samples.addAll(Map<String, Json>.from(data['samples']));
    if (data['dateCaptions'] case final Map captions) {
      for (final item in captions.entries.take(256)) {
        final id = item.key, value = item.value;
        if (id is String &&
            WindowsEpisodes.isOpaque(id) &&
            value is String &&
            value.startsWith('d') &&
            WindowsEpisodeMap.tag(value) == value) {
          _dateCaptions[id] = value;
        }
      }
    }
    flight = data['flight'];
    shows.addAll(Map<String, Json>.from(data['shows']));
    _scheduleEdits.addAll(data['edits']);
    project();
  }

  List<WatchHistoryEntry> history = [];
  List<FavoriteEntry> favorites = [];
  VoidCallback? onFavoritesChanged;
  String? playbackMedia(WatchHistoryEntry h) =>
      _candidates(h.key, 'play', h.toJson()).singleOrNull?['mediaId'];
  Iterable<Json> _values(String kind) sync* {
    for (final row in rows.values) {
      if (row['kind'] == kind && row['deleted'] != true) {
        yield row['value'] as Json;
      }
    }
  }

  String _site(Json src) {
    final key = 'ct_${src['lineId']}';
    return '${catalog.prefix}${catalog.aliases[key] ?? key}';
  }

  bool _valid(Json src) => WindowsEpisodeMap.supported(src);
  // One VOD can supply several films. Keep the upstream ID for playback,
  // while pinning each card action to its actual library record.
  final _cards = Expando<String>();
  String? cardMedia(Object card) => _cards[card];
  String _card(String key, String? media) =>
      media != null && (_sources[key]?.length ?? 0) > 1 ? '$key\n$media' : key;

  List<Json> _candidates(String key, String kind, Json row,
      [String? selected]) {
    final list = _sources[key] ?? [];
    if (kind != 'play' && selected != null) {
      return list
          .where((s) => _valid(s) && s['mediaId'] == selected)
          .take(1)
          .toList();
    }
    if (kind != 'play' || list.isEmpty) return list;
    final episode = windowsEpisode(WatchHistoryEntry.fromJson(row));
    return list
        .where((source) => WindowsEpisodeMap.canonical(source, episode) != null)
        .toList();
  }

  final _sources = <String, List<Json>>{};
  final _progress = <String, Json>{};
  String _coord(Json v) =>
      jsonEncode([v['mediaId'], v['editionId'], v['episodeId']]);
  void project() {
    _sources.clear();
    _progress.clear();
    final byMedia = <String, List<Json>>{};
    for (final s in _values('source')) {
      (_sources['${_site(s)}\n${s['vodId']}'] ??= []).add(s);
      (byMedia[s['mediaId']] ??= []).add(s);
    }
    for (final p in _values('progress')) {
      _progress[_coord(p)] = p;
    }
    _reconcileEqualProgress();
    final hist = <String, WatchHistoryEntry>{};
    final fav = <String, FavoriteEntry>{};
    final available = catalog.config.sites.map((s) => s.key).toSet();
    for (final kind in ['history', 'favorite']) {
      for (final v in _values(kind)) {
        final m = v['mediaId'];
        if (v['hidden'] == true) continue;
        final title = rows['media:$m']?['value']?['title'];
        if (title is! String) continue;
        final sources = (byMedia[m] ?? [])
            .where((s) =>
                _valid(s) &&
                (kind == 'favorite' ||
                    s['editionId'] == v['editionId'] &&
                        WindowsEpisodeMap.local(s, v['episodeId']) != null))
            .toList();
        final source = sources
                .where((s) =>
                    available.contains(_site(s)) &&
                    (v['sourceId'] != null
                        ? v['sourceId'] == s['sourceId']
                        : v['lineId'] == s['lineId']))
                .firstOrNull ??
            sources.where((s) => available.contains(_site(s))).firstOrNull ??
            sources.firstOrNull;
        final site =
            source == null ? '${catalog.prefix}missing' : _site(source);
        final String id = source?['vodId'] ?? m;
        final key = _card('$site\n$id', m);
        if (kind == 'favorite') {
          fav[key] = FavoriteEntry(
              site: site, id: id, title: title, updated: v['addedAt']);
          _cards[fav[key]!] = m;
        } else {
          final p = _progress[_coord(v)];
          final String ep = source == null
              ? v['episodeId']
              : WindowsEpisodeMap.local(source, v['episodeId'])!;
          hist[key] = WatchHistoryEntry(
              site: site,
              id: id,
              title: title,
              episode: ep == 'feature'
                  ? '正片'
                  : ep.replaceFirstMapped(
                      RegExp(r'^ep-(\d+)$'), (x) => '第${x[1]}集'),
              position: p?['completed'] == true ? 0 : p?['positionMs'] ?? 0,
              duration: p?['durationMs'] ?? 0,
              updated: v['watchedAt']);
          _cards[hist[key]!] = m;
        }
      }
    }
    for (final v in samples.values) {
      final h = WatchHistoryEntry.fromJson(v);
      final match = _candidates(h.key, 'play', v);
      if (match.length == 1) _cards[h] = match.single['mediaId'];
      hist[_card(h.key, _cards[h])] = h;
    }
    for (final edit in pending.values) {
      final key = _card(edit['key'], edit['media']);
      if (edit['kind'] == 'clearEpisode' || edit['kind'] == 'binding') continue;
      if (edit['kind'] == 'favorite') {
        if (edit['remove'] == true) {
          fav.remove(key);
        } else {
          fav[key] = FavoriteEntry.fromJson(edit['row']);
          _cards[fav[key]!] = edit['media'];
        }
      } else if (edit['kind'] == 'remove') {
        hist.remove(key);
      } else if (edit['conflict'] != null && !samples.containsKey(key)) {
        hist[key] = WatchHistoryEntry.fromJson(edit['row']);
        _cards[hist[key]!] = edit['media'];
      }
    }
    final sorted = hist.values.toList()
      ..sort((a, b) => b.updated.compareTo(a.updated));
    // A local sample can use another bound line of the same work. Never
    // collapse unrelated records by title or lose their underlying rows.
    final shown = <String>{};
    history = sorted.where((entry) {
      final media = _cards[entry];
      if (media == null) return true;
      final source =
          _candidates(entry.key, 'play', entry.toJson()).singleOrNull;
      if (source == null || source['mediaId'] != media) return true;
      return shown.add(jsonEncode([media, source['editionId']]));
    }).toList();
    final previous = favorites;
    favorites = fav.values.toList()
      ..sort((a, b) => b.updated.compareTo(a.updated));
    if (active) {
      if (previous.length != favorites.length ||
          Iterable<int>.generate(previous.length).any((i) =>
              previous[i].key != favorites[i].key ||
              cardMedia(previous[i]) != cardMedia(favorites[i]))) {
        onFavoritesChanged?.call();
      }
      notifyListeners();
    }
  }

  bool owns(String site) => active && site.startsWith(catalog.prefix);
  bool isFavorite(String key, {String? media}) {
    if (pending['favorite:${_card(key, media)}'] case final e?) {
      return e['remove'] != true;
    }
    if (media != null) return rows['favorite:$media']?['value'] != null;
    return favorites.any((f) => f.key == key) ||
        (_sources[key] ?? []).any((s) =>
            _valid(s) && rows['favorite:${s['mediaId']}']?['value'] != null);
  }

  Json _makeEdit(String target, String key, String kind, Json row,
      {bool remove = false, String? selected}) {
    final old = pending[target];
    final candidates = _candidates(key, kind, row, selected);
    final src = candidates.length == 1 ? candidates.single : null;
    final media = selected ?? src?['mediaId'];
    final stamp = _uuid();
    final edit = <String, dynamic>{
      'target': target,
      'key': key,
      'stamp': stamp,
      'kind': kind,
      'row': row,
      'remove': remove,
      'observed': old?['observed'] ?? _observations[target] ?? cursor ?? 0,
      if (selected != null) 'selection': selected,
      'source': src?['sourceId'],
      if (src != null && schema == 2)
        'sourceRevision':
            old?['sourceRevision'] ?? _rev('source', src['sourceId']),
      'media': media,
      if (old?['conflict'] != null) 'conflict': old!['conflict']
    };
    return edit;
  }

  Future<void> _edit(String target, String key, String kind, Json row,
      {String? selected}) async {
    if (!owns(row['site'])) return;
    if (pending[target]?['conflict'] != null) {
      // Keep the exact edit the user must review. Later playback only
      // advances the device sample, never the disputed operation.
      project();
      await persist();
      return;
    }
    pending[target] = _makeEdit(target, key, kind, row, selected: selected);
    project();
    await persist();
    if (active && pending.containsKey(target)) scheduleSync();
  }

  bool matchesVideo(WatchHistoryEntry h, CmsVideo video) {
    if (!owns(h.site) || h.id != video.id) return false;
    final candidates = _candidates(h.key, 'play', h.toJson());
    if (candidates.length > 1) return false;
    final source = candidates.singleOrNull;
    final selected = cardMedia(h);
    if (selected != null && source?['mediaId'] != selected) return false;
    if (source == null && _sources[h.key]?.isNotEmpty == true) return false;
    final media =
        source == null ? null : rows['media:${source['mediaId']}']?['value'];
    final mapped = source != null &&
        const {'linear', 'explicit'}.contains(source['mapping']?['mode']);
    final year = media?['year'];
    final original = CmsVideo(
        id: h.id,
        title: media?['title'] ?? h.title,
        year: year == null ? '' : year.toString());
    return WindowsEpisodes.sameVideo(original, video,
        season: media?['season'], mapped: mapped);
  }

  Future<bool> toggle(CmsSite site, CmsVideo video,
      {String? media, bool removeOnly = false}) async {
    final f = FavoriteEntry(
        site: site.key,
        id: video.id,
        title: video.title,
        poster: video.poster,
        remarks: video.remarks,
        updated: DateTime.now().millisecondsSinceEpoch);
    if (!owns(site.key)) return false;
    final target = 'favorite:${_card(f.key, media)}';
    final current = _candidates(f.key, 'favorite', f.toJson(), media);
    final source = current.singleOrNull?['sourceId'];
    final revision = source == null ? null : _rev('source', source);
    final wasListed = catalog.config.sites.any((s) => s.key == site.key);
    final siteSignature =
        catalog.seen[site.key.substring(catalog.prefix.length)];
    return _enqueue(() async {
      if (!owns(site.key)) return false;
      final matches = _candidates(f.key, 'favorite', f.toJson(), media);
      if (wasListed && !catalog.config.sites.any((s) => s.key == site.key) ||
          matches.length > 1 ||
          matches.any((s) => !_valid(s)) ||
          matches.singleOrNull?['sourceId'] != source ||
          (source != null && _rev('source', source) != revision) ||
          catalog.seen[site.key.substring(catalog.prefix.length)] !=
              siteSignature ||
          pending[target]?['conflict'] != null) {
        throw const FormatException('来源或收藏已变化，请刷新后核对');
      }
      final add = !isFavorite(f.key, media: media);
      if (removeOnly && add) return false;
      if (add && favorites.length >= 500) {
        throw const FormatException('收藏已满 500 部');
      }
      if (video.id.contains('://')) throw const FormatException('个人文件请在本机目录收藏');
      final edit = _makeEdit(target, f.key, 'favorite', f.toJson(),
          remove: !add, selected: media);
      final next = _snapshot();
      next['pending'][target] = edit;
      // The sync loop must never see an edit before the disk acknowledges it.
      await write(next);
      pending[target] = edit;
      project();
      if (active) scheduleSync();
      return active && isFavorite(f.key, media: media);
    });
  }

  Future<void> record(WatchHistoryEntry h,
      {required bool event,
      WindowsPlaybackStart? playback,
      CmsVideo? video}) async {
    if (playback != null && playback.library != this) return;
    if (!owns(h.site) || h.position <= 0) return;
    final key = h.key;
    final target = 'play:$key\n${windowsEpisode(h)}';
    final match = _candidates(key, 'play', h.toJson());
    if (video != null &&
        match.length == 1 &&
        (!matchesVideo(h, video) ||
            !WindowsEpisodes.sameLine(video.title, '', h.line))) {
      status = '影片或版本已变化，已保留原进度，请核对来源';
      notifyListeners();
      return;
    }
    final tag = WindowsEpisodeMap.tag(h.episode);
    if (tag != null && tag.startsWith('d')) {
      final id = WindowsEpisodes.localId(h.id, h.episode, h.index);
      final source = match.singleOrNull;
      if (schema == 1 ||
          source != null &&
              _progress.containsKey(
                  jsonEncode([source['mediaId'], source['editionId'], id]))) {
        if (_dateCaptions.length >= 256 && !_dateCaptions.containsKey(id)) {
          _dateCaptions.remove(_dateCaptions.keys.first);
        }
        _dateCaptions[id] = tag;
      }
    }
    final first = _playing != target || _playback != playback;
    _playing = target;
    _playback = playback;
    if (first && playback != null) _observations[target] = playback.observed;
    _observations.putIfAbsent(target, () => cursor ?? 0);
    if (match.length == 1) _cards[h] = match.single['mediaId'];
    final card = _card(key, _cards[h]);
    final prev = samples[card];
    if (!first &&
        prev != null &&
        prev['position'] == h.position &&
        prev['duration'] == h.duration &&
        prev['episode'] == h.episode &&
        !event) {
      return;
    }
    samples[card] = h.toJson();
    if (first || event) {
      final year = int.tryParse(video?.year.trim() ?? '');
      await _edit(target, key, 'play', {
        ...h.toJson(),
        if (year != null && year >= 1888 && year <= 2100) 'year': year,
        if (playback?.userSeek == true) 'userSeek': true,
        if (playback != null && playback.position > 0) ...{
          'startMs': playback.position,
          'startRevision': playback.observed,
        }
      });
    } else {
      history = [h, ...history.where((e) => _card(e.key, _cards[e]) != card)];
      notifyListeners();
      await persist();
    }
  }

  Future<void> remove(String key, {WatchHistoryEntry? entry}) async {
    final h = entry ?? history.where((e) => e.key == key).firstOrNull;
    if (h == null || h.key != key || !owns(h.site)) return;
    final selected = _cards[h];
    final card = _card(key, selected);
    samples.remove(card);
    await _edit('remove:$card', key, 'remove', h.toJson(), selected: selected);
  }

  List<Json> get episodes => [
        for (final p in _progress.values)
          if (!pending.containsKey('clear:${p['progressId']}'))
            {
              ...p,
              'revision': _rev('progress', p['progressId']),
              'title':
                  rows['media:${p['mediaId']}']?['value']?['title'] ?? '未知影片'
            }
      ];

  Future<bool> clearEpisode(Json selection) async {
    if (!active || !readable) return false;
    final key = _coord(selection);
    final p = _progress[key];
    final id = selection['progressId'];
    final target = 'clear:$id';
    if (p == null ||
        p['progressId'] != id ||
        pending.containsKey(target) ||
        selection['revision'] != _rev('progress', id)) {
      return false;
    }
    if (pending.values.any((e) =>
        e['kind'] == 'play' &&
        e['media'] == p['mediaId'] &&
        _candidates(e['key'], 'play', e['row']).any((s) {
          final h = WatchHistoryEntry.fromJson(e['row']);
          try {
            return _wireEpisode(
                    s, h, windowsEpisode(h), s['mediaId'], s['editionId']) ==
                p['episodeId'];
          } on CloudFailure {
            return true;
          }
        }))) {
      return false;
    }
    pending[target] = {
      'target': target,
      'stamp': _uuid(),
      'kind': 'clearEpisode',
      'key': key,
      'media': p['mediaId'],
      'observed': cursor ?? 0,
      'row': Map.of(selection)
    };
    project();
    await persist();
    if (active) scheduleSync();
    return true;
  }

  // The website records the sequence even for an identical tick but returns
  // no new progress row. Reusing sessionSeq+1 then looks like a stale writer.
  // Compare authoritative coordinates before claiming another device's session.
  void _reconcileEqualProgress() {
    for (final edit in pending.values.toList()) {
      if (edit['kind'] != 'play' ||
          flight?['target'] == edit['target'] ||
          !const {null, '网站记录已更新', 'conflict'}.contains(edit['conflict'])) {
        continue;
      }
      final row = edit['row'] as Json;
      final h = WatchHistoryEntry.fromJson(row);
      if (!owns(h.site) || h.key != edit['key']) continue;
      final source = _candidates(h.key, 'play', row).singleOrNull;
      if (source == null ||
          source['sourceId'] != edit['source'] ||
          source['mediaId'] != edit['media'] ||
          schema == 2 &&
              edit['sourceRevision'] != _rev('source', source['sourceId'])) {
        continue;
      }
      final media = source['mediaId'] as String;
      final old = rows['history:$media']?['value'] as Json?;
      if (old == null ||
          old['hidden'] == true ||
          old['lineId'] != source['lineId'] ||
          old['editionId'] != source['editionId'] ||
          old['sourceId'] != null && old['sourceId'] != source['sourceId']) {
        continue;
      }
      try {
        final id = _wireEpisode(
            source, h, windowsEpisode(h), media, source['editionId']);
        if (id != old['episodeId']) continue;
      } on CloudFailure {
        continue;
      }
      final remote = _progress[_coord(old)];
      if (remote == null || remote['positionMs'] is! int) continue;
      final serverMs = remote['positionMs'] as int;
      final start = row['startMs'];
      // Decoder samples immediately after a resume need not land on the same
      // millisecond. Do not reinterpret a seek, replay or unsourced draft.
      final resumeJitter = start is int &&
          start > 0 &&
          row['userSeek'] != true &&
          start ~/ 1000 == serverMs ~/ 1000 &&
          h.position ~/ 1000 == serverMs ~/ 1000 &&
          serverMs >= start;
      final duration = remote['durationMs'];
      final sameLength = h.duration <= 0 ||
          duration == h.duration ||
          duration is int &&
              duration > 0 &&
              (duration - h.duration).abs() < 1000;
      if ((!resumeJitter && serverMs != h.position) ||
          (remote['completed'] == true) != completePlayback(h) ||
          remote['sourceId'] != null &&
              remote['sourceId'] != source['sourceId'] ||
          !sameLength ||
          _promote(row, old, remote, source, _rev('history', media),
              _rev('progress', remote['progressId']))) {
        continue;
      }
      final card = _card(h.key, media);
      final sample = samples[card];
      if (sample != null &&
          sample['episode'] == h.episode &&
          sample['position'] == h.position &&
          sample['updated'] == h.updated) {
        samples.remove(card);
      }
      if (edit['conflict'] != null) _sessions.remove(_coord(old));
      pending.remove(edit['target']);
      _observations[edit['target']] = cursor ?? 0;
    }
  }

  bool lockedConflict(Json edit) =>
      edit['kind'] == 'clearEpisode' ||
      edit['kind'] == 'binding' ||
      const {'分集映射超出范围', '影片时长不符，请核对版本', '来源已变更或需确认版本', '本机记录不含可同步的公开标识'}
          .contains(edit['conflict']);

  String describeConflict(Json edit) {
    if (edit['kind'] == 'binding') return '来源或进度与网站不一致，请保留网站记录并重新选择。';
    if (edit['kind'] == 'clearEpisode') return '进度已变化。请保留网站记录，重新选择要清除的单集。';
    if (lockedConflict(edit)) return edit['conflict'] as String;
    if (edit['kind'] != 'play') return '网站与本机的改动不一致，离开此页会保留双方记录。';
    final h = WatchHistoryEntry.fromJson(edit['row']);
    final s = _candidates(h.key, 'play', edit['row']).firstOrNull;
    Json? remote;
    if (s != null) {
      try {
        final episode =
            _wireEpisode(s, h, windowsEpisode(h), s['mediaId'], s['editionId']);
        remote = _progress[jsonEncode([s['mediaId'], s['editionId'], episode])];
      } on CloudFailure {
        return '来源已变化，请先核对分集和影片版本。';
      }
    }
    final precise = remote != null &&
        remote['positionMs'] != h.position &&
        remote['positionMs'] ~/ 1000 == h.position ~/ 1000;
    String clock(int ms) =>
        '${ms ~/ 60000}:${((ms ~/ 1000) % 60).toString().padLeft(2, '0')}'
        '${precise ? '.${(ms % 1000).toString().padLeft(3, '0')}' : ''}';
    final other = remote == null ? '版本待核对' : clock(remote['positionMs']);
    final sample = samples[_card(h.key, edit['media'])];
    final later = sample == null ? null : WatchHistoryEntry.fromJson(sample);
    final draft = later != null &&
            windowsEpisode(later) == windowsEpisode(h) &&
            later.position != h.position
        ? ' · 后续暂存 ${clock(later.position)}'
        : '';
    return '待确认 ${clock(h.position)} · 网站 $other$draft';
  }

  void _discardSameSample(Json edit) {
    final card = _card(edit['key'], edit['media']);
    final sample = samples[card];
    if (sample != null &&
        windowsEpisode(WatchHistoryEntry.fromJson(sample)) ==
            windowsEpisode(WatchHistoryEntry.fromJson(edit['row']))) {
      samples.remove(card);
    }
  }

  bool disputed(WatchHistoryEntry h) {
    if (!owns(h.site)) return false;
    final target = 'play:${h.key}\n${windowsEpisode(h)}';
    if (pending[target]?['conflict'] != null) return true;
    final media = _cards[h];
    if (media == null) return false;
    final source = _candidates(h.key, 'play', h.toJson()).singleOrNull;
    if (source == null) return false;
    for (final e in conflicts) {
      if (e['kind'] != 'play' || e['media'] != media) continue;
      final other = _candidates(e['key'], 'play', e['row']).singleOrNull;
      if (other == null || other['editionId'] != source['editionId']) continue;
      final row = WatchHistoryEntry.fromJson(e['row']);
      try {
        if (_wireEpisode(
                source, h, windowsEpisode(h), media, source['editionId']) ==
            _wireEpisode(
                other, row, windowsEpisode(row), media, other['editionId'])) {
          return true;
        }
      } on CloudFailure {
        return true;
      }
    }
    return false;
  }

  Future<void> resolve(String stamp, bool local) async {
    final e = pending.values
        .where((v) => v['stamp'] == stamp && v['conflict'] != null)
        .firstOrNull;
    if (e == null || !active) return;
    if (local && lockedConflict(e)) return;
    if (local) {
      if (e['kind'] == 'play') _discardSameSample(e);
      e.remove('conflict');
      e['observed'] = cursor ?? 0;
      if (e['kind'] == 'play') _observations[e['target']] = e['observed'];
      e['stamp'] = _uuid();
    } else {
      pending.remove(e['target']);
      if (e['kind'] == 'play' || e['kind'] == 'remove') _discardSameSample(e);
      _observations.remove(e['target']);
      _playing = null;
    }
    project();
    await persist();
    if (local) scheduleSync();
  }

  Future<void> editSchedule(String name, int? days) async {
    final title = name.trim();
    if (title.isEmpty ||
        title.length > 100 ||
        title.contains('://') ||
        RegExp(r'[\x00-\x1f\x7f]').hasMatch(title) ||
        (days != null &&
            (days < 0 ||
                days > 127 ||
                (!shows.containsKey(title) && shows.length >= 200)))) {
      throw const FormatException('名称或排期无效');
    }
    final item = days == null
        ? null
        : <String, dynamic>{...?shows[title], 'title': title, 'days': days};
    _scheduleEdits[title] = item;
    if (item == null) {
      shows.remove(title);
    } else {
      shows[title] = item;
    }
    notifyListeners();
    await persist();
    if (active) scheduleSync();
  }

  Future<void> syncSchedule(WindowsApi call) async {
    for (var i = 0; i < 2; i++) {
      final r = await call('GET', schedulePath, null);
      if (r.status == 403 || r.status == 404) {
        scheduleStatus = '网站未对 Windows 开放排期，仅保存在本机';
        return;
      }
      final remote = r.checked();
      final changed = Map.of(_scheduleEdits);
      final merged = <String, Json>{
        for (final v in (remote['items'] as List).cast<Json>()) v['title']: v
      };
      for (final e in changed.entries) {
        if (e.value == null) {
          merged.remove(e.key);
        } else {
          merged[e.key] = e.value;
        }
      }
      if (changed.isNotEmpty) {
        final reply = await call(
            'PATCH', schedulePath, {'items': merged.values.toList()},
            ifMatch: '"${remote['revision']}"');
        if (reply.status == 412) continue;
        reply.checked();
        for (final e in changed.entries) {
          if (_scheduleEdits[e.key] == e.value) _scheduleEdits.remove(e.key);
        }
      }
      for (final e in _scheduleEdits.entries) {
        if (e.value == null) {
          merged.remove(e.key);
        } else {
          merged[e.key] = e.value;
        }
      }
      shows
        ..clear()
        ..addAll(merged);
      await persist();
      scheduleStatus = _scheduleEdits.isEmpty ? '排期已同步' : '本机有未同步排期';
      return;
    }
    scheduleStatus = '网站排期已变更，请重试';
  }

  Future<void> _pages(WindowsApi call,
      {bool snapshot = false, Json? first}) async {
    final staged = snapshot ? <String, Json>{} : Map.of(rows);
    final seen = <String>{};
    String? page;
    final start = cursor ?? 0;
    while (active) {
      final data = first ??
          (snapshot
              ? (await call(
                      'GET',
                      '$base/snapshot?${page == null ? 'limit=100' : 'page=${Uri.encodeQueryComponent(page)}'}',
                      null,
                      schema: schema))
                  .checked()
              : (await call(
                      'POST',
                      '$base/sync',
                      {
                        'schemaVersion': schema,
                        'cursor': start,
                        'operations': [],
                        'limit': 100,
                        if (page != null) 'page': page
                      },
                      schema: schema))
                  .checked());
      first = null;
      if (data['schemaVersion'] != schema) throw const FormatException();
      for (final change in (data['changes'] as List).cast<Json>()) {
        final key = '${change['kind']}:${change['key']}';
        if ((staged[key]?['revision'] ?? -1) <= change['revision']) {
          staged[key] = change;
        }
      }
      if (data['hasMore'] == false) {
        final end = data['nextCursor'] as int;
        if (end < start && !snapshot) throw const FormatException();
        rows = staged;
        cursor = end;
        project();
        return;
      }
      page = data['nextPage'] as String;
      if (page.isEmpty || !seen.add(page)) throw const FormatException('分页无效');
    }
  }

  bool completePlayback(WatchHistoryEntry h) =>
      h.duration > 0 && h.position >= h.duration - min(5000, h.duration ~/ 20);
  int _rev(String kind, String id) => rows['$kind:$id']?['revision'] ?? 0;
  String _wireEpisode(Json? source, WatchHistoryEntry h, String local,
      String media, String edition) {
    final mapped =
        source == null ? local : WindowsEpisodeMap.canonical(source, local)!;
    if (source != null &&
        mapped == local &&
        (source['scope']?['kind'] ?? 'whole') == 'whole' &&
        (source['mapping']?['mode'] ?? 'identity') == 'identity' &&
        !WindowsEpisodes.isOpaque(local)) {
      final legacy = WindowsEpisodes.localId(h.id, h.episode, h.index);
      final old = _progress[jsonEncode([media, edition, legacy])];
      if (old != null &&
          (old['sourceId'] == null || old['sourceId'] == source['sourceId'])) {
        if (_progress.containsKey(jsonEncode([media, edition, local]))) {
          throw const CloudFailure(409, '来源已变更或需确认版本');
        }
        return legacy;
      }
    }
    if (schema == 1 &&
        WindowsEpisodeMap.tag(h.episode) == local &&
        !local.startsWith('s') &&
        !_progress.containsKey(jsonEncode([media, edition, local]))) {
      return WindowsEpisodes.localId(h.id, h.episode, h.index);
    }
    if (schema != 2 ||
        (source?['scope']?['kind'] ?? 'whole') != 'whole' ||
        mapped != local ||
        (source?['mapping']?['mode'] ?? 'identity') != 'identity') {
      return mapped;
    }
    final normalized = WindowsEpisodeMap.tag(h.episode);
    if (normalized == null || normalized == local) return mapped;
    if (source != null &&
        WindowsEpisodeMap.canonical(source, normalized) != normalized) {
      throw const CloudFailure(409, '分集映射超出范围');
    }
    // Existing v1 identity histories must keep writing to the old coordinate.
    bool exists(String id) =>
        _progress.containsKey(jsonEncode([media, edition, id]));
    if (exists(local) && exists(normalized)) {
      throw const CloudFailure(409, '来源已变更或需确认版本');
    }
    return exists(local) ? local : normalized;
  }

  // Do not promote an unchanged pointer unless this player advanced from
  // the observed position and there is a newer visible title to move past.
  bool _promote(Json row, Json? old, Json? previous, Json? source,
      int historyRevision, int progressRevision) {
    final observed = row['startRevision'], start = row['startMs'];
    if (old == null ||
        previous == null ||
        source == null ||
        observed is! int ||
        start is! int ||
        start <= 0 ||
        row['position'] <= start ||
        previous['positionMs'] != start ||
        previous['completed'] == true ||
        old['hidden'] == true ||
        old['watchedAt'] is! int ||
        historyRevision > observed ||
        progressRevision > observed ||
        _rev('source', source['sourceId']) > observed ||
        old['sourceId'] != null && old['sourceId'] != source['sourceId']) {
      return false;
    }
    return _values('history').any((other) =>
        other['mediaId'] != old['mediaId'] &&
        other['hidden'] != true &&
        other['watchedAt'] is int &&
        other['watchedAt'] > old['watchedAt'] &&
        _rev('history', other['mediaId']) <= observed);
  }

  List<Json> _plan(Json edit) {
    if (edit['kind'] == 'binding') return _planBinding(edit);
    final row = edit['row'] as Json;
    final key = edit['key'];
    if (edit['kind'] == 'clearEpisode') {
      final p = _progress[key];
      if (p == null) return [];
      final revision = _rev('progress', p['progressId']);
      if (p['progressId'] != row['progressId'] ||
          revision != row['revision'] ||
          _coord(row) != key ||
          p['mediaId'] != edit['media']) {
        throw const CloudFailure(409, '单集进度已更新');
      }
      return [
        {
          'type': 'progress.clear',
          'scope': 'episode',
          'mediaId': p['mediaId'],
          'editionId': p['editionId'],
          'episodeId': p['episodeId'],
          'baseRevision': revision,
          'observedRevision': edit['observed']
        }
      ];
    }
    final String vod = row['id'],
        site = row['site'],
        title = row['title'].trim();
    if (site == '${catalog.prefix}missing' &&
        owns(site) &&
        edit['selection'] == vod &&
        rows['media:$vod']?['value'] != null &&
        (edit['kind'] == 'remove' ||
            edit['kind'] == 'favorite' && edit['remove'] == true)) {
      final kind = edit['kind'] == 'remove' ? 'history' : 'favorite';
      if (rows['$kind:$vod']?['value'] == null) return [];
      final revision = _rev(kind, vod);
      if (revision > edit['observed']) throw const CloudFailure(409, '网站记录已更新');
      return [
        {
          'type': '$kind.remove',
          'mediaId': vod,
          'baseRevision': revision,
          'observedRevision': edit['observed'],
          if (kind == 'history') 'clearProgress': false
        }
      ];
    }
    if (!owns(site) ||
        !WindowsCatalog.isLine(site.substring(catalog.prefix.length)) ||
        vod.trim() != vod ||
        vod.isEmpty ||
        utf8.encode(vod).length > 256 ||
        RegExp(r'[\x00-\x1f\x7f\\/?#&=:@|]').hasMatch(vod) ||
        title.isEmpty ||
        title.length > 160 ||
        title.contains('://') ||
        RegExp(r'[\x00-\x1f\x7f]').hasMatch(title)) {
      throw const CloudFailure(409, '本机记录不含可同步的公开标识');
    }
    final candidates = _candidates(key, edit['kind'], row, edit['selection']);
    if (candidates.isEmpty && edit['selection'] != null) {
      throw const CloudFailure(409, '来源已变更或需确认版本');
    }
    if (candidates.isEmpty && (_sources[key]?.isNotEmpty ?? false)) {
      throw const CloudFailure(409, '分集映射超出范围');
    }
    final source = candidates.firstOrNull;
    if (candidates.length > 1 ||
        source != null && !_valid(source) ||
        edit['source'] != null && edit['source'] != source?['sourceId'] ||
        source != null &&
            edit['sourceRevision'] != null &&
            edit['sourceRevision'] != _rev('source', source['sourceId'])) {
      throw const CloudFailure(409, '来源已变更或需确认版本');
    }
    final String media = source?['mediaId'] ?? _uuid();
    final line = source?['lineId'] ?? site.substring(catalog.prefix.length + 3);
    final edition = source?['editionId'] ?? 'main';
    final int observed = edit['observed'];
    final ops = <Json>[];
    Json op(String type, int revision) {
      if (revision > observed) throw const CloudFailure(409, '网站记录已更新');
      return {
        'type': type,
        'mediaId': media,
        'baseRevision': revision,
        'observedRevision': observed
      };
    }

    final kind = edit['kind'];
    if (source == null) {
      if (edit['remove'] == true || kind == 'remove') return [];
      ops.add({
        ...op('media.upsert', 0),
        'title': title,
        'year': row['year'],
        'season': null,
        'mediaType': 'other',
        'externalIds': {}
      });
      ops.add({
        ...op('source.bind', 0),
        'lineId': line,
        'vodId': vod,
        'editionId': edition,
        'matchType': 'confirmed',
        if (schema == 2) ...{
          'mediaRevision': 0,
          'scope': {'kind': 'whole'},
          'mapping': {
            'formatVersion': 1,
            'mode': 'identity',
            'segments': [],
            'exceptions': []
          },
          'evidence': ['observed_playback'],
          'ruleVersion': 1
        }
      });
    }
    if (kind == 'favorite') {
      if ((rows['favorite:$media']?['value'] == null) ==
          (edit['remove'] == true)) {
        return [];
      }
      ops.add(op(edit['remove'] == true ? 'favorite.remove' : 'favorite.add',
          _rev('favorite', media)));
      return ops;
    }
    final historyRev = _rev('history', media);
    if (kind == 'remove') {
      if (rows['history:$media']?['value'] == null) return [];
      return [
        {...op('history.remove', historyRev), 'clearProgress': false}
      ];
    }
    final h = WatchHistoryEntry.fromJson(row);
    final local = windowsEpisode(h);
    final episode = _wireEpisode(source, h, local, media, edition);
    final pointer = <String, dynamic>{
      'episodeId': episode,
      'editionId': edition,
      if (schema == 2)
        ...source == null
            ? {'sourceOpIndex': 1}
            : {
                'sourceId': source['sourceId'],
                'sourceRevision': _rev('source', source['sourceId'])
              }
    };
    final coord = jsonEncode([media, edition, episode]);
    final previous = _progress[coord];
    // Check before takeover. A different cut must not take ownership of
    // another device's playback session and only then fail its first update.
    final priorDuration = previous?['durationMs'];
    if (priorDuration is int &&
        priorDuration > 0 &&
        h.duration > 0 &&
        (priorDuration - h.duration).abs() >
            max(120000, min(priorDuration, h.duration) * 0.05)) {
      throw const CloudFailure(409, '影片时长不符，请核对版本');
    }
    final rev = previous == null ? 0 : _rev('progress', previous['progressId']);
    if (previous != null &&
        previous['completed'] == true &&
        !completePlayback(h)) {
      _sessions.remove(coord);
    }
    final session = _sessions.putIfAbsent(coord, _uuid);
    final takeover = previous != null && previous['playSessionId'] != session;
    final restart = takeover && previous['completed'] == true;
    final complete = completePlayback(h);
    if (!takeover && previous?['completed'] == true && complete) return [];
    final int? duration = takeover
        ? previous['durationMs']
        : h.duration > 0
            ? h.duration
            : null;
    final pos = takeover
        ? (restart ? 0 : previous['positionMs'])
        : min(h.position, duration ?? 604800000);
    final type = restart
        ? 'progress.restart'
        : !takeover && complete
            ? 'progress.complete'
            : 'progress.update';
    final old = rows['history:$media']?['value'];
    final changed = old == null ||
        old['episodeId'] != episode ||
        old['lineId'] != line ||
        old['hidden'] == true ||
        old['editionId'] != edition;
    if (changed
        ? !takeover
        : _promote(row, old, previous, source, historyRev, rev)) {
      ops.add(
          {...op('history.update', historyRev), ...pointer, 'lineId': line});
    }
    ops.add({
      ...op(type, rev),
      ...pointer,
      'positionMs': pos,
      'durationMs': duration,
      'playSessionId': session,
      'sessionSeq':
          takeover || previous == null ? 1 : previous['sessionSeq'] + 1,
      if (type == 'progress.update')
        'intent': takeover
            ? 'takeover'
            : previous != null && pos < previous['positionMs']
                ? 'seek'
                : 'tick'
    });
    return ops;
  }

  Future<void> _send(WindowsApi call) async {
    final f = flight!;
    final batch = f['batch'] as Json;
    final reply = await call('POST', '$base/sync', batch, schema: schema);
    final payload = reply.status == 409 && reply.body.contains('"receipt"')
        ? jsonDecode(reply.body) as Json
        : reply.checked();
    final receipt = payload['receipt'];
    if (receipt?['batchId'] != batch['batchId'] ||
        receipt?['deviceSeq'] != batch['deviceSeq']) {
      throw const FormatException('回执不匹配');
    }
    // A lost response may be replayed verbatim. Keep the original cursor until
    // its final page and matching receipt are durable together.
    if (payload['error'] == 'snapshot_required') {
      await _pages(call, snapshot: true);
    } else {
      await _pages(call, first: payload);
    }
    deviceSeq = batch['deviceSeq'];
    final edit = pending[f['target']];
    final last = batch['operations'].last;
    final transition =
        last['intent'] == 'takeover' || last['type'] == 'progress.restart';
    // A replayed pre-upgrade tick or history-only promotion can acknowledge
    // a sequence without publishing a progress row. Do not reuse that number.
    if (last['intent'] == 'tick') {
      final coord = _coord(last);
      final current = _progress[coord];
      if (current?['playSessionId'] == last['playSessionId'] &&
          (current?['sessionSeq'] ?? 0) < last['sessionSeq']) {
        _sessions.remove(coord);
      }
    }
    if (edit?['stamp'] == f['stamp'] && !transition) {
      pending.remove(f['target']);
      if (edit!['kind'] == 'clearEpisode') _sessions.remove(edit['key']);
      if (edit['kind'] == 'play' &&
          samples[_card(edit['key'], edit['media'])]?['updated'] ==
              edit['row']['updated']) {
        samples.remove(_card(edit['key'], edit['media']));
      }
    }
    if (_observations.containsKey(f['target'])) {
      _observations[f['target']] = receipt['appliedRevision'];
    }
    for (final e in pending.values) {
      if (e['key'] == f['key'] &&
          e['conflict'] == null &&
          e['observed'] <= batch['cursor']) {
        e['observed'] = receipt['appliedRevision'];
        if (_observations.containsKey(e['target'])) {
          _observations[e['target']] = receipt['appliedRevision'];
        }
      }
    }
    flight = null;
    project();
    await persist();
  }

  Future<void> sync(WindowsApi call, String currentDevice) async {
    if (!active || !readable) return;
    status = '正在同步';
    try {
      final caps =
          (await call('GET', '/api/v2/me/capabilities', null)).checked();
      final identity = caps['libraryIdentity'];
      final version = identity?['accountSchema'] == 2 ? 2 : 1;
      if ((version == 2 ? identity : caps['librarySync'])?['enabled'] != true) {
        status = '网站未开放观影同步，记录保留在本机';
        return;
      }
      if (device.isNotEmpty && device != currentDevice || schema != version) {
        if (flight != null) {
          pending[flight!['target']]?['conflict'] = '设备或协议已变更';
          flight = null;
        }
        cursor = null;
      }
      device = currentDevice;
      schema = version;
      final state =
          (await call('GET', '$base/state', null, schema: schema)).checked();
      deviceSeq = state['deviceSeq'];
      if (flight == null) {
        if (cursor == null ||
            cursor! < state['minRevision'] ||
            cursor! > state['revision']) {
          await _pages(call, snapshot: true);
        }
        await _pages(call);
        await persist();
      }
      while (active) {
        final edit = flight == null
            ? pending.values.where((e) => e['conflict'] == null).firstOrNull
            : pending[flight!['target']];
        if (edit == null) break;
        try {
          if (flight == null) {
            final ops = _plan(edit);
            if (ops.isEmpty) {
              pending.remove(edit['target']);
              await persist();
              continue;
            }
            flight = {
              'target': edit['target'],
              'key': edit['key'],
              'stamp': edit['stamp'],
              'batch': {
                'schemaVersion': schema,
                'cursor': cursor,
                'deviceSeq': deviceSeq + 1,
                'batchId': _uuid(),
                'operations': ops
              }
            };
            await persist();
          }
          await _send(call);
        } on CloudFailure catch (e) {
          if (e.status != 409 && e.status != 400) rethrow;
          // A newer local sample may have replaced the rejected operation.
          // Re-evaluate that edit against the pull instead of marking it stale.
          final rejectedStamp = flight?['stamp'] ?? edit['stamp'];
          if (pending[edit['target']]?['stamp'] == rejectedStamp) {
            edit['conflict'] = e.code;
          }
          flight = null;
          await persist();
          await _pages(call, snapshot: e.code == 'snapshot_required');
        }
      }
      status = conflicts.isEmpty
          ? '已同步 · 修订 $cursor'
          : '有 ${conflicts.length} 项冲突待处理';
    } on CloudFailure catch (e) {
      status = e.message;
    } catch (_) {
      status = '同步未完成，已保留本机记录';
    } finally {
      if (active) {
        project();
        await persist();
      }
    }
  }
}
