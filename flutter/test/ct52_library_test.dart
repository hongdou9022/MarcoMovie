import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cloudtv_windows.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_library.dart';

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
    await a.resolve(a.conflicts.single['stamp'], false);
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
    expect(reloaded.history.single.episode, 's02e04');
    expect(await reloaded.clearEpisode(reloaded.episodes.single), true);
    await reloaded.sync(api(2), 'v2');
    expect(reloaded.conflicts, isEmpty, reason: reloaded.status);
    await v2.sync(api(2), 'v2');
    expect(v2.episodes, isEmpty);
    expect(v2.history.single.position, 0);
    final mapped = desktop();
    await mapped.sync(api(3), 'mapped');
    expect(mapped.history.single.episode, '第17集', reason: mapped.status);
    expect(mapped.history.single.position, 33000);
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
  },
      skip: !File('../web/node_modules/miniflare/package.json').existsSync(),
      timeout: const Timeout(Duration(minutes: 2)));
}
