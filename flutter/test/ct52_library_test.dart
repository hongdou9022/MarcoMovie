import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cloudtv_windows.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_library.dart';
import 'package:marco_movie/core/windows_episode_map.dart';

WindowsCatalog profile() => WindowsCatalog('owner')
  ..replace(
      jsonEncode({
        'sites': [
          {
            'key': 'ct_movie',
            'name': '测试站',
            'api': 'https://vod.invalid/api',
            'type': 1
          }
        ]
      }),
      null);
WatchHistoryEntry h(int position,
        {String episode = '第03集',
        String vod = 'sample',
        int duration = 300000}) =>
    WatchHistoryEntry(
        site: 'ct@owner@ct_movie',
        title: '合成剧',
        id: vod,
        episode: episode,
        position: position,
        duration: duration,
        updated: position);

void main() {
  test(
      'CT102 slow favourite writes serialize, isolate failed rows and stop after logout',
      () async {
    final gate = Completer<void>(), entered = Completer<void>();
    int scheduled = 0, writes = 0;
    final snapshots = <Json>[];
    final lib = WindowsLibrary(profile(), (data) async {
      if (++writes == 1) {
        entered.complete();
        await gate.future;
        throw const FileSystemException('fixture');
      }
      snapshots.add(data);
    }, () => scheduled++);
    final site = lib.catalog.config.sites.single;
    const a = CmsVideo(id: 'a', title: '甲'), b = CmsVideo(id: 'b', title: '乙');
    final first =
        expectLater(lib.toggle(site, a), throwsA(isA<FileSystemException>()));
    await entered.future;
    expect(lib.favorites, isEmpty);
    expect(lib.pending, isEmpty);
    final second = lib.toggle(site, b);
    final save = lib.persist();
    gate.complete();
    await first;
    expect(await second, true);
    await save;
    expect(scheduled, 1);
    expect(lib.favorites.single.id, 'b');
    expect((snapshots.last['pending'] as Map).length, 1);
    final restored = WindowsLibrary(profile(), (data) async {}, () {})
      ..restore(snapshots.last);
    expect(restored.favorites.single.id, 'b');
    expect(await Future.wait([lib.toggle(site, b), lib.toggle(site, b)]),
        [false, true]);
    expect(await lib.toggle(site, b, removeOnly: true), false);
    expect(await lib.toggle(site, b, removeOnly: true), false);
    expect(lib.favorites, isEmpty);
    final cancelled = lib.toggle(site, a);
    lib.active = false;
    expect(await cancelled, false);
    expect(lib.favorites, isEmpty);
    expect(scheduled, 4);
  });
  test(
      'scope editor accepts multi-season and date series, rejects overlap and different cuts',
      () {
    Json media(int i, {String id = '77', String cut = 'cut'}) => {
          'mediaId': 'film-$i',
          'revision': i,
          'season': i,
          'mediaType': 'series',
          'externalIds': {'tmdb': id},
          'profile': {
            'idProvenance': {
              'tmdb': {'type': 'series', 'method': 'manual'}
            },
            'editions': [
              {'editionId': 'extra', 'kind': cut, 'label': '特别版'}
            ]
          }
        };
    final source = <String, dynamic>{'mediaId': 'film-1', 'editionId': 'extra'};
    final parts = WindowsSourceRules.split(
        source, 'season', [for (int i = 1; i <= 5; i++) (media(i), '$i')]);
    expect(parts.length, 5);
    final season = parts[1];
    final next = WindowsSourceRules.mapping(
        season, media(2), '2-8 2 4', 's02-e001 s02-e002');
    expect(WindowsEpisodeMap.canonical({...season, 'mapping': next}, 's02e08'),
        's02-e010');
    for (final other in [
      media(2, id: '78'),
      media(2, cut: 'extended'),
      media(3)
    ]) {
      expect(
          () => WindowsSourceRules.split(
              source, 'season', [(media(1), '1'), (other, '2')]),
          throwsFormatException);
    }
    expect(
        () => WindowsSourceRules.split(source, 'absolute',
            [(media(1), '1-13 1 1'), (media(2), '13-21 2 1')]),
        throwsFormatException);
    expect(
        () => WindowsSourceRules.mapping(
            season, media(2), '1-12 2 1', 's02-e004 s02-e008'),
        throwsFormatException);
    expect(
        () => WindowsSourceRules.mapping(
            season, media(2), '1-12 2 1\n14-26 2 11', ''),
        throwsFormatException);
    final dates = WindowsSourceRules.split(source, 'date',
        [(media(1), '20250101-20251231'), (media(2), '20260101-20261231')]);
    final date = {
      ...dates.last,
      'mapping': WindowsSourceRules.mapping(
          dates.last, media(2), '', '20261218-a s02-e008\n20261218-b s02-e009')
    };
    expect(WindowsEpisodeMap.canonical(date, 'd20261218-a'), 's02-e008');
    expect(WindowsEpisodeMap.local(date, 's02-e009'), 'd20261218-b');
    expect(WindowsEpisodeMap.canonical(date, 'd20261219-a'), isNull);
    expect(
        () => WindowsSourceRules.mapping(
            dates.last, media(2), '', '20260229-a s02-e008'),
        throwsFormatException);
    expect(
        () => WindowsSourceRules.split(source, 'date',
            [(media(1), '20250101-20251231'), (media(2), '20251231-20261231')]),
        throwsFormatException);
  });

  test(
      'large paged snapshots publish only complete history and survive reopening',
      () async {
    const count = 5000;
    int pages = 0;
    late Json saved;
    final lib = WindowsLibrary(profile(), (data) async {
      saved = data;
    }, () {});
    await lib.sync((method, path, data, {schema, ifMatch}) async {
      CloudReply reply(Json body) => CloudReply(200, jsonEncode(body), null);
      if (path.endsWith('capabilities')) {
        return reply({
          'librarySync': {'enabled': true}
        });
      }
      if (path.endsWith('state')) {
        return reply({'deviceSeq': 0, 'revision': 9, 'minRevision': 0});
      }
      if (path.endsWith('/sync')) {
        return reply({
          'schemaVersion': 1,
          'changes': [],
          'hasMore': false,
          'nextCursor': 9
        });
      }
      expect(lib.history, isEmpty);
      final from = pages++ * 25, end = from + 25;
      final changes = <Json>[];
      void row(String kind, String key, Json value) => changes
          .add({'kind': kind, 'revision': 9, 'key': key, 'value': value});
      for (int i = from; i < end; i++) {
        final base = <String, dynamic>{
          'mediaId': 'm$i',
          'editionId': 'main',
          'episodeId': 'ep-3'
        };
        row('media', 'm$i', {'mediaId': 'm$i', 'title': '示例 $i'});
        row('source', 's$i', {
          'mediaId': 'm$i',
          'sourceId': 's$i',
          'lineId': 'movie',
          'vodId': 'v$i',
          'editionId': 'main'
        });
        row('history', 'm$i', {...base, 'lineId': 'movie', 'watchedAt': i});
        row('progress', 'p$i', {
          ...base,
          'progressId': 'p$i',
          'positionMs': i + 1000,
          'durationMs': 50000
        });
      }
      return reply({
        'schemaVersion': 1,
        'changes': changes,
        'hasMore': end < count,
        if (end < count) 'nextPage': 'p$end',
        if (end == count) 'nextCursor': 9
      });
    }, 'fixture');
    expect(pages, 200, reason: lib.status);
    expect(lib.history, hasLength(count));
    final restored = WindowsLibrary(profile(), (data) async {}, () {})
      ..restore(jsonDecode(jsonEncode(saved)));
    expect(restored.episodes, hasLength(count));
    expect(restored.history.first.position, 5999);
    expect(restored.history.last.id, 'v0');
  });

  test('date, extras, recaps, ranges and seasons have reversible source scopes',
      () {
    expect(windowsEpisode(h(1, episode: '2024年02月29日 加更')), 'd20240229-extra');
    expect(
        windowsEpisode(h(1, episode: '2023年02月29日 纯享')), startsWith('local-'));
    expect(windowsEpisode(h(1, episode: '第2季 第3集')), 's02-e003');
    expect(windowsEpisode(h(1, episode: '特别篇 １')), 'sp-001');
    expect(windowsEpisode(h(1, episode: '第3至5集')), 'r003-005');
    expect(windowsEpisode(h(1, episode: '第8.5集')), 'e008-5');
    expect(windowsEpisode(h(1, episode: '访谈')), startsWith('local-'));
    final season = {
      'scope': {'kind': 'season', 'season': 2},
      'mapping': {
        'formatVersion': 1,
        'mode': 'linear',
        'segments': [
          {'season': 2, 'from': 13, 'to': 24, 'first': 1}
        ],
        'exceptions': []
      }
    };
    expect(WindowsEpisodeMap.canonical(season, 's02e17'), 's02-e005');
    expect(WindowsEpisodeMap.local(season, 's02-e005'), 's02-e017');
    expect(WindowsEpisodeMap.canonical(season, 's01e17'), isNull);
    final day = {
      'scope': {'kind': 'date', 'from': '20260401', 'to': '20260430'},
      'mapping': {
        'formatVersion': 1,
        'mode': 'date',
        'segments': [],
        'exceptions': [
          {'from': '20260403-extra', 'to': 'sp-001'}
        ]
      }
    };
    expect(WindowsEpisodeMap.canonical(day, 'd20260403-extra'), 'sp-001');
    expect(WindowsEpisodeMap.local(day, 'sp-001'), 'd20260403-extra');
    expect(WindowsEpisodeMap.canonical(day, 'd20260503-extra'), isNull);
  });
  test(
      'schedule merges only edited titles after 412 and preserves local overrides on 403',
      () async {
    final l = WindowsLibrary(profile(), (data) async {}, () {});
    await l.editSchedule('示例', 5);
    int patches = 0;
    await l.syncSchedule((method, path, data, {ifMatch, schema}) async {
      if (method == 'GET') {
        return CloudReply(
            200,
            jsonEncode({
              'revision': patches + 1,
              'items': [
                {'title': '远端', 'days': 1 + patches}
              ]
            }),
            null);
      }
      if (++patches == 1) return const CloudReply(412, '{}', null);
      expect(ifMatch, '"2"');
      expect(data!['items'], [
        {'title': '远端', 'days': 2},
        {'title': '示例', 'days': 5}
      ]);
      return CloudReply(200, jsonEncode(data), null);
    });
    expect(l.scheduleDirty, isFalse);
    await l.editSchedule('示例', null);
    await l.syncSchedule((m, p, d, {ifMatch, schema}) async =>
        const CloudReply(403, '{}', null));
    expect(l.scheduleDirty, isTrue);
    expect(l.shows.keys, ['远端']);
    expect(l.scheduleStatus, contains('本机'));
  });

  test('partial pages and non-events never replace the last committed view',
      () async {
    var calls = 0;
    final l = WindowsLibrary(profile(), (d) async {}, () {
      calls++;
    });
    await l.record(h(0), event: true);
    await l.record(h(500), event: false);
    await l.record(h(6000), event: false);
    expect(calls, 1);
    expect(l.pending.values.single['row']['position'], 500);
    expect(l.history.single.position, 6000);
    expect(windowsEpisode(h(0)), 'ep-3');
    expect(windowsEpisode(h(1, episode: '第03集 下')), startsWith('local-'));
    await l.sync((m, p, d, {ifMatch, schema}) async {
      if (p.endsWith('capabilities')) {
        return const CloudReply(200, '{"librarySync":{"enabled":true}}', null);
      }
      if (p.endsWith('state')) {
        return const CloudReply(200, '{"deviceSeq":0,"revision":9}', null);
      }
      if (p.endsWith('limit=100')) {
        return const CloudReply(
            200,
            '{"schemaVersion":1,"changes":[{"kind":"media","key":"test","revision":3}],"hasMore":true,"nextPage":"b"}',
            null);
      }
      throw const SocketException('offline');
    }, 'desktop');
    expect(l.cursor, isNull);
    expect(l.rows, isEmpty);
    expect(l.pending, hasLength(1));
  });

  test(
      'Windows and phone use actual Worker D1, replay lost receipt and retain conflicting edits',
      () async {
    final node = await Process.start(
        'node', ['../flutter/test/ct52_worker.mjs'],
        workingDirectory: '../web');
    final lines = StreamIterator(
        node.stdout.transform(utf8.decoder).transform(const LineSplitter()));
    final errors = node.stderr.transform(utf8.decoder).join();
    addTearDown(() async {
      await node.stdin.close();
      await lines.cancel();
      expect(await node.exitCode, 0, reason: await errors);
    });
    int writes = 0;
    bool drop = true;
    final historyUpdates = <Json>[];
    WindowsApi api(int index) => (method, path, data, {schema, ifMatch}) async {
          node.stdin.writeln(jsonEncode({
            'index': index,
            'method': method,
            'path': path,
            'data': data,
            'schema': schema,
            'ifMatch': ifMatch
          }));
          if (!await lines.moveNext()) throw StateError(await errors);
          final r = jsonDecode(lines.current) as List;
          if ((data?['operations'] ?? []).isNotEmpty) {
            writes++;
            historyUpdates.addAll((data!['operations'] as List)
                .cast<Json>()
                .where((op) => op['type'] == 'history.update'));
            if (drop && r[0] == 200) {
              drop = false;
              throw const SocketException('reply lost');
            }
          }
          return CloudReply(r.first, jsonEncode(r.last), null);
        };
    Json saved = {};
    WindowsLibrary desktop() => WindowsLibrary(profile(), (d) async {
          saved = d;
        }, () {});
    var a = desktop();
    final b = WindowsLibrary(profile(), (d) async {}, () {});
    await a.sync(api(0), 'a');
    expect(a.cursor, 0, reason: a.status);
    await a.record(h(13000), event: true);
    await a.sync(api(0), 'a');
    expect(a.flight, isNotNull, reason: a.status);
    a = desktop()..restore(saved);
    await a.sync(api(0), 'a');
    expect(a.flight, isNull, reason: a.status);
    expect(writes, 2);
    await b.sync(api(1), 'b');
    expect(b.history.single.position, 13000);
    // CT140: reopen, pause and close at the server position on two devices.
    for (final owner in [a, b]) {
      await owner.record(h(13000), event: true);
      await owner.record(h(13000), event: true);
      expect(owner.pending, isEmpty);
    }
    a = desktop()..restore(saved);
    await a.sync(api(0), 'a');
    expect(writes, 2);
    expect(a.history.single.position, 13000);
    await a.toggle(a.catalog.config.sites.single,
        const CmsVideo(id: 'sample', title: '合成剧'));
    await a.sync(api(0), 'a');
    await b.sync(api(1), 'b');
    expect(b.favorites.single.id, 'sample');
    await a.record(h(17000), event: true);
    await b.record(h(25000), event: true);
    await b.sync(api(1), 'b');
    expect(b.conflicts, isEmpty, reason: b.status);
    await a.sync(api(0), 'a');
    expect(a.conflicts, hasLength(1));
    final disputedStamp = a.conflicts.single['stamp'];
    await a.record(h(34000), event: true);
    expect(a.history.single.position, 34000);
    expect(a.disputed(a.history.single), true);
    expect(a.conflicts.single['row']['position'], 17000);
    expect(a.describeConflict(a.conflicts.single), contains('0:34'));
    expect(a.conflicts.single['stamp'], disputedStamp);
    await a.resolve(disputedStamp, false);
    expect(a.history.single.position, 25000);
    await a.record(h(12000), event: true);
    await a.sync(api(0), 'a');
    await b.sync(api(1), 'b');
    expect(b.history.single.position, 12000, reason: a.status);
    final old = a.episodes.single;
    await a.record(h(21000), event: true);
    await a.sync(api(0), 'a');
    expect(await a.clearEpisode(old), false);
    await a.record(h(17000, episode: '第04集'), event: true);
    await a.sync(api(0), 'a');
    expect(a.episodes, hasLength(2));
    expect(
        await a.clearEpisode(
            a.episodes.singleWhere((e) => e['episodeId'] == 'ep-3')),
        true);
    await a.sync(api(0), 'a');
    await b.sync(api(1), 'b');
    expect(b.episodes.single['episodeId'], 'ep-4', reason: a.status);
    expect(b.history.single.position, 17000);
    await a.remove(h(0).key);
    await a.sync(api(0), 'a');
    await b.sync(api(1), 'b');
    expect(b.history, isEmpty);
    expect(b.favorites, hasLength(1));
    await a.record(h(7000, episode: '第08集', vod: 'other'), event: true);
    await a.sync(api(0), 'a');
    final other = a.sourceChoices.singleWhere((s) => s['vodId'] == 'other');
    final target =
        a.mediaChoices.singleWhere((m) => m['mediaId'] != other['mediaId']);
    await a.mergeMedia(other, target);
    await a.sync(api(0), 'a');
    expect(a.conflicts, isEmpty, reason: a.status);
    expect(a.mediaChoices, hasLength(1));
    expect(a.sourceChoices, hasLength(2));
    expect(a.episodes, hasLength(2));
    final v2 = desktop();
    await v2.sync(api(2), 'v2');
    expect(v2.schema, 2);
    await v2.record(h(10000, episode: 'S02E04'), event: true);
    await v2.sync(api(2), 'v2');
    expect(v2.conflicts, isEmpty, reason: v2.status);
    expect(v2.pending, isEmpty);
    final reloaded = desktop();
    await reloaded.sync(api(2), 'v2');
    expect(reloaded.history.single.position, 10000);
    expect(reloaded.history.single.episode, 's02-e004');
    expect(await reloaded.clearEpisode(reloaded.episodes.single), true);
    await reloaded.sync(api(2), 'v2');
    expect(reloaded.conflicts, isEmpty, reason: reloaded.status);
    await v2.sync(api(2), 'v2');
    expect(v2.episodes, isEmpty);
    expect(v2.history.single.position, 0);
    Json sample() =>
        v2.sourceChoices.singleWhere((e) => e['vodId'] == 'sample');
    Future<void> sendAction() async {
      await v2.sync(api(2), 'v2');
      expect(v2.conflicts, isEmpty, reason: v2.status);
      expect(v2.pending, isEmpty);
    }

    final original = sample();
    await v2.reviewSource(original, 'dispute');
    await sendAction();
    expect(sample()['status'], 'disputed');
    await expectLater(
        v2.reviewSource(original, 'confirm'), throwsA(isA<CloudFailure>()));
    await v2.reviewSource(sample(), 'confirm');
    await sendAction();
    expect(sample()['status'], 'active');
    await v2.editMapping(sample(), '', '特别篇1 S02E05');
    await sendAction();
    expect(WindowsEpisodeMap.canonical(sample(), 'sp-001'), 's02-e005');
    await v2.editMapping(sample(), '', '');
    await sendAction();
    await v2.editMapping(sample(), '', '2026-04-05上 S02E06');
    await sendAction();
    expect(WindowsEpisodeMap.local(sample(), 's02-e006'), 'd20260405-a');
    await v2.editMapping(sample(), '', '');
    await sendAction();
    final media =
        v2.mediaChoices.singleWhere((m) => m['mediaId'] == sample()['mediaId']);
    final second =
        v2.mediaChoices.singleWhere((m) => m['mediaId'] != sample()['mediaId']);
    await v2.bindSource(v2.catalog.config.sites.single,
        const CmsVideo(id: 'second', title: '独立站点'), media);
    await sendAction();
    expect(v2.boundResume('ct@owner@ct_movie', 'second')?.episode, 's02-e004');
    await v2.reviewSource(
        v2.sourceChoices.singleWhere((s) => s['vodId'] == 'second'), 'unbind');
    await sendAction();
    expect(v2.sourceChoices.length, 1);
    await v2
        .splitSource(sample(), 'absolute', '1-12 1 1', [(second, '13-24 2 1')]);
    await sendAction();
    expect(v2.sourceChoices, hasLength(2));
    await v2.record(h(12345, episode: '第17集'), event: true);
    await sendAction();
    expect(v2.episodes.single['mediaId'], second['mediaId']);
    expect(v2.episodes.single['episodeId'], 's02-e005');
    final splitSecond =
        v2.sourceChoices.singleWhere((s) => s['mediaId'] == second['mediaId']);
    expect(() => v2.editMapping(splitSecond, '13-24 2 2', ''),
        throwsFormatException);
    await v2.editMapping(splitSecond, '13-16 2 1\n18-24 2 6', '17 s02-e005');
    await sendAction();
    await v2.record(h(23000, episode: '第5集'), event: true);
    await sendAction();
    expect(v2.history, hasLength(2));
    final firstCard = v2.history.singleWhere((h) => h.episode == '第5集');
    expect(v2.cardMedia(firstCard), media['mediaId']);
    expect(v2.history.singleWhere((h) => h.episode == '第17集').position, 12345);
    expect(v2.resumeCard(firstCard.site, 'sample', second['mediaId'])?.episode,
        '第17集');
    expect(v2.resumeCard(firstCard.site, 'sample', media['mediaId'])?.position,
        23000);
    final site = v2.catalog.config.sites.single;
    const video = CmsVideo(id: 'sample', title: '分季合辑');
    expect(v2.playbackMedia(h(12345, episode: '第17集')), second['mediaId']);
    expect(v2.playbackMedia(firstCard), media['mediaId']);
    expect(v2.playbackMedia(h(12345, episode: '第32集')), isNull);
    var favoriteEvents = 0;
    v2.onFavoritesChanged = () => favoriteEvents++;
    expect(await v2.toggle(site, video, media: media['mediaId']), true);
    await sendAction();
    expect(v2.favorites, hasLength(2));
    expect(favoriteEvents, 1);
    await v2.toggle(site, video, media: second['mediaId'], removeOnly: true);
    await v2.remove(firstCard.key, entry: firstCard);
    await sendAction();
    expect(v2.history.single.episode, '第17集');
    expect(v2.resumeCard(firstCard.site, 'sample', media['mediaId'])?.episode,
        '第1集');
    expect(v2.cardMedia(v2.favorites.single), media['mediaId']);
    expect(v2.episodes, hasLength(2));
    final mapped = desktop();
    await mapped.sync(api(3), 'mapped');
    expect(mapped.history.single.episode, '第17集', reason: mapped.status);
    expect(mapped.history.single.position, 33000);
    final originalCard = mapped.history.single;
    CmsVideo current(String title, {String year = ''}) =>
        CmsVideo(id: originalCard.id, title: title, year: year);
    expect(
        mapped.matchesVideo(originalCard, current(originalCard.title)), isTrue);
    expect(mapped.matchesVideo(originalCard, current('另一部')), isFalse);
    final film =
        mapped.rows['media:${mapped.cardMedia(originalCard)}']!['value'];
    final oldYear = film['year'];
    film['year'] = 2024;
    expect(
        mapped.matchesVideo(
            originalCard, current(originalCard.title, year: '2012')),
        isFalse);
    film['year'] = oldYear;
    await mapped.record(
        h(44000, episode: '第17集', vod: 'example', duration: 2700000),
        event: true);
    await mapped.sync(api(3), 'mapped');
    expect(mapped.conflicts, isEmpty, reason: mapped.status);
    expect(mapped.episodes.single['episodeId'], 's02-e005');
    expect(mapped.episodes.single['positionMs'], 44000);
    final beforeMismatch = writes;
    await mapped.record(h(65000, episode: '第17集', vod: 'example'), event: true);
    await mapped.sync(api(3), 'mapped');
    expect(mapped.conflicts.single['conflict'], contains('时长'));
    expect(writes, beforeMismatch);
    await mapped.resolve(mapped.conflicts.single['stamp'], false);
    await mapped.record(h(10000, episode: '第25集', vod: 'example'), event: true);
    await mapped.sync(api(3), 'mapped');
    expect(mapped.conflicts.single['conflict'], '分集映射超出范围');
    expect(mapped.episodes, hasLength(1));
    for (final path in [
      'drive-settings/device',
      'media-settings/device',
      'series-schedule'
    ]) {
      expect((await api(0)('GET', '/api/v2/me/$path', null)).status, 200);
    }
    await a.editSchedule('桌面日程', 5);
    await a.syncSchedule(api(0));
    await b.syncSchedule(api(1));
    expect(b.shows['桌面日程']?['days'], 5);
    await b.editSchedule('桌面日程', 9);
    await b.syncSchedule(api(1));
    await a.syncSchedule(api(0));
    expect(a.shows['桌面日程']?['days'], 9);
    await mapped.syncSchedule(api(3));
    expect(mapped.shows, isEmpty);

    // A new opening of the same episode may promote it exactly once.
    await a.record(h(18000, vod: 'rewatch'), event: true);
    await a.sync(api(0), 'a');
    await a.record(h(21000, vod: 'later'), event: true);
    await a.sync(api(0), 'a');
    await b.sync(api(1), 'b');
    expect(b.history.first.id, 'later');
    historyUpdates.clear();
    const replayedVideo = CmsVideo(id: 'rewatch', title: '合成剧');
    await b.record(h(23000, vod: 'rewatch'),
        event: true, video: const CmsVideo(id: 'rewatch', title: '另一部'));
    expect(b.pending, isEmpty);
    final wrongStart = WindowsPlaybackStart(b, 12000);
    await b.record(h(22000, vod: 'rewatch'),
        event: true, playback: wrongStart, video: replayedVideo);
    await b.sync(api(1), 'b');
    expect(b.history.first.id, 'later', reason: b.status);
    expect(historyUpdates, isEmpty);
    final rewatch = WindowsPlaybackStart(a, 18000);
    await a.sync(api(0), 'a');
    expect(a.history.first.id, 'later');
    await a.record(h(25000, vod: 'rewatch'),
        event: true, playback: rewatch, video: replayedVideo);
    await a.sync(api(0), 'a');
    expect(a.conflicts, hasLength(1));
    expect(historyUpdates, isEmpty);
    await a.resolve(a.conflicts.single['stamp'], false);
    final fresh = WindowsPlaybackStart(a, 22000);
    await a.record(h(26000, vod: 'rewatch'),
        event: true, playback: fresh, video: replayedVideo);
    await a.sync(api(0), 'a');
    expect(a.conflicts, isEmpty, reason: a.status);
    expect(historyUpdates, hasLength(1), reason: a.status);
    await a.record(h(27000, vod: 'rewatch'),
        event: true, playback: fresh, video: replayedVideo);
    await a.sync(api(0), 'a');
    expect(historyUpdates, hasLength(1));
    await b.sync(api(1), 'b');
    expect(b.history.first.id, 'rewatch');
    expect(b.history.first.position, 27000);
  },
      skip: !File('../web/node_modules/miniflare/package.json').existsSync(),
      timeout: const Timeout(Duration(minutes: 2)));
}
