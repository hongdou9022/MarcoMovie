part of 'windows_library.dart';

/// All manual source actions are pinned to the row the user inspected.
/// Playback and management edits use the same durable queue and receipts.
extension WindowsBindings on WindowsLibrary {
  List<Json> get mediaChoices => [
        for (final m in _values('media'))
          {...m, 'revision': _rev('media', m['mediaId'])}
      ];

  List<Json> get sourceChoices => [
        for (final s in _values('source'))
          {
            ...s,
            'revision': _rev('source', s['sourceId']),
            'mediaRevision': _rev('media', s['mediaId']),
            'site': _site(s),
            'title': rows['media:${s['mediaId']}']?['value']?['title'] ?? '未知影片'
          }
      ];

  String siteName(Json source) =>
      catalog.config.sites
          .where((s) => s.key == source['site'])
          .firstOrNull
          ?.name ??
      '来源已下架';
  String? _id(Json? row) => row?['mediaId'] as String?;

  static const _identity = {
    'formatVersion': 1,
    'mode': 'identity',
    'segments': [],
    'exceptions': []
  };
  static const _kinds = {
    'source.review',
    'source.map',
    'source.unbind',
    'source.split',
    'source.bind',
    'media.merge'
  };

  Future<void> _queueBinding(Json row, Json command, {String? key}) async {
    final media = row['mediaId'];
    final id = row['sourceId'];
    final target = 'binding:${id ?? key ?? media}';
    if (!active ||
        !readable ||
        cursor == null ||
        pending.containsKey(target) ||
        pending.values.any(
            (p) => p['media'] == media || key != null && p['key'] == key)) {
      throw const FormatException('本机还有待同步的修改，请先完成同步');
    }
    final targets = <String>{
      if (command['targetMediaId'] != null) command['targetMediaId'],
      for (final part in command['parts'] ?? const []) part['mediaId']
    };
    if (pending.values.any((p) => targets.contains(p['media']))) {
      throw const FormatException('目标影片有待同步的修改，请先完成同步');
    }
    final saved = <String, dynamic>{
      'target': target,
      'stamp': _uuid(),
      'kind': 'binding',
      'key': key ?? target,
      'media': media,
      'observed': cursor,
      'schema': schema,
      'row': {'title': row['title'], 'action': command['type']},
      'command': {
        'mediaId': media,
        if (id != null) 'sourceId': id,
        'baseRevision': row['revision'],
        'observedRevision': cursor,
        ...command
      },
    };
    _planBinding(saved);
    pending[target] = saved;
    project();
    await persist();
    if (active) scheduleSync();
  }

  List<Json> _planBinding(Json edit) {
    final op = edit['command'] as Json;
    final type = op['type'];
    final id = op['mediaId'];
    const stale = CloudFailure(409, '来源、版本或进度已变更，请重新选择');
    if (cursor == null ||
        cursor! < edit['observed'] ||
        schema != edit['schema'] ||
        !_kinds.contains(type) ||
        id != edit['media'] ||
        rows['media:$id']?['value'] == null) {
      throw stale;
    }
    if (type == 'media.merge') {
      if (schema != 1 ||
          _rev('media', id) != op['baseRevision'] ||
          _rev('media', op['targetMediaId']) != op['targetRevision']) {
        throw stale;
      }
    } else if (type == 'source.bind') {
      if (schema != 2 ||
          _rev('media', id) != op['mediaRevision'] ||
          (_sources[edit['key']] ?? []).isNotEmpty) {
        throw stale;
      }
    } else {
      final current = rows['source:${op['sourceId']}'];
      if (current?['revision'] != op['baseRevision'] ||
          _id(current?['value']) != id) {
        throw stale;
      }
      if (type == 'source.map' && _rev('media', id) != op['mediaRevision']) {
        throw stale;
      }
      if (type == 'source.split') {
        for (final item in op['parts']) {
          if (_rev('media', item['mediaId']) != item['mediaRevision']) {
            throw stale;
          }
        }
      }
    }
    return [op];
  }

  Future<void> reviewSource(Json source, String action) {
    if (action == 'unbind') {
      return _queueBinding(source, {'type': 'source.unbind'});
    }
    if (schema != 2 || !const {'confirm', 'dispute'}.contains(action)) {
      throw const FormatException('当前协议不支持此操作');
    }
    return _queueBinding(source, {
      'type': 'source.review',
      'action': action,
      'reasonCode': action == 'confirm' ? 'manual_confirm' : 'wrong_binding'
    });
  }

  Future<void> mergeMedia(Json source, Json target) {
    if (schema != 1 || source['mediaId'] == target['mediaId']) {
      throw const FormatException('请选择不同的影片');
    }
    return _queueBinding({
      ...source,
      'sourceId': null,
      'revision': source['mediaRevision']
    }, {
      'type': 'media.merge',
      'targetMediaId': target['mediaId'],
      'targetRevision': target['revision'],
      'confirmed': true
    });
  }

  Future<void> bindSource(CmsSite site, CmsVideo video, Json target,
      {String edition = 'main'}) {
    final line = site.key.startsWith(catalog.prefix)
        ? site.key.substring(catalog.prefix.length)
        : '';
    final vod = video.id;
    if (schema != 2 ||
        !WindowsCatalog.isLine(line) ||
        !catalog.config.sites.any((s) => s.key == site.key) ||
        vod.trim() != vod ||
        vod.isEmpty ||
        utf8.encode(vod).length > 256 ||
        RegExp(r'[\x00-\x1f\x7f\\/?#&=:@|]').hasMatch(vod)) {
      throw const FormatException('请选择网站下发的公开影片');
    }
    return _queueBinding(
        target,
        {
          'type': 'source.bind',
          'lineId': line.substring(3),
          'vodId': vod,
          'editionId': edition,
          'matchType': 'confirmed',
          'baseRevision': 0,
          'mediaRevision': target['revision'],
          'mapping': _identity,
          'scope': {'kind': 'whole'},
          'ruleVersion': 1,
          'evidence': ['manual']
        },
        key: '${site.key}\n$vod');
  }

  Json originalFilm(Json s) {
    final id = s['mediaId'];
    final film = rows['media:$id']?['value'];
    if (schema != 2 ||
        !WindowsEpisodeMap.supported(s) ||
        film == null ||
        _rev('media', id) != s['mediaRevision'] ||
        WindowsSourceRules.edition(film, s['editionId']) == null) {
      throw const FormatException('请刷新后重新核对来源和影片版本');
    }
    return {...film, 'revision': s['mediaRevision']};
  }

  void _checkProgress(Json source, Json changed) {
    for (final p in _progress.values) {
      if (p['sourceId'] == source['sourceId'] &&
          WindowsEpisodeMap.local(source, p['episodeId']) !=
              WindowsEpisodeMap.local(changed, p['episodeId'])) {
        throw const FormatException('该集已有进度，不能改变它的归属');
      }
    }
  }

  Future<void> editMapping(Json s, String segments, String pairs) {
    final next =
        WindowsSourceRules.mapping(s, originalFilm(s), segments, pairs);
    _checkProgress(s, {...s, 'mapping': next});
    return _queueBinding(s, {
      'type': 'source.map',
      'mediaRevision': s['mediaRevision'],
      'ruleVersion': 1,
      'mapping': next,
      'evidence': WindowsSourceRules.evidence
    });
  }

  Future<void> splitSource(
      Json s, String kind, String first, List<(Json, String)> rest) {
    final parts =
        WindowsSourceRules.split(s, kind, [(originalFilm(s), first), ...rest]);
    _checkProgress(s, parts.first);
    return _queueBinding(s, {'type': 'source.split', 'parts': parts});
  }

  List<Json> filmsFor(String site, String vod) {
    final seen = <String>{};
    return [
      for (final s in _sources['$site\n$vod'] ?? const <Json>[])
        if (_valid(s) && seen.add(s['mediaId']))
          {
            'id': s['mediaId'],
            'title':
                rows['media:${s['mediaId']}']?['value']?['title'] ?? '未知影片',
            'scope': s['scope']
          }
    ];
  }

  bool hasWholeFilm(String site, String vod, String media) =>
      (_sources['$site\n$vod'] ?? const <Json>[]).any((s) =>
          _valid(s) &&
          s['mediaId'] == media &&
          (s['scope']?['kind'] ?? 'whole') == 'whole' &&
          (s['mapping']?['mode'] ?? 'identity') == 'identity');

  WatchHistoryEntry? resumeCard(String site, String vod, String media) {
    if (!owns(site)) return null;
    for (final h in history) {
      if (h.site == site && h.id == vod && _cards[h] == media) return h;
    }
    final resume = boundResume(site, vod, media: media);
    if (resume != null) return resume;
    final films = filmsFor(site, vod);
    final film = films.where((f) => f['id'] == media).firstOrNull;
    final scope = film?['scope'];
    if (scope?['kind'] != 'absolute') return null;
    return WatchHistoryEntry(
        site: site,
        id: vod,
        title: film!['title'],
        episode: '第${scope['from']}集',
        updated: 0);
  }

  WatchHistoryEntry? boundResume(String site, String vod, {String? media}) {
    if (!owns(site)) return null;
    final found = <WatchHistoryEntry>[];
    for (final s in _sources['$site\n$vod'] ?? const <Json>[]) {
      if (!_valid(s) || media != null && media != s['mediaId']) continue;
      final h = rows['history:${s['mediaId']}']?['value'];
      if (h == null ||
          h['hidden'] == true ||
          h['editionId'] != s['editionId']) {
        continue;
      }
      final local = WindowsEpisodeMap.local(s, h['episodeId']);
      if (local == null || local.startsWith('local-')) continue;
      final p = _progress[_coord(h)];
      found.add(WatchHistoryEntry(
          site: site,
          id: vod,
          title: rows['media:${s['mediaId']}']?['value']?['title'] ?? '',
          episode: local.replaceFirstMapped(
              RegExp(r'^ep-(\d+)$'), (m) => '第${m[1]}集'),
          position: p?['completed'] == true ? 0 : p?['positionMs'] ?? 0,
          duration: p?['durationMs'] ?? 0,
          updated: h['watchedAt']));
      _cards[found.last] = s['mediaId'];
    }
    return found.length == 1 ? found.single : null;
  }
}
