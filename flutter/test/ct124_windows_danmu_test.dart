// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/segment_cache.dart';
import 'package:marco_movie/core/danmu/windows_danmu_context.dart';
import 'package:marco_movie/core/danmu/windows_danmu_worker.dart';
import 'package:marco_movie/core/danmu/windows_danmu_provider.dart';
import 'package:marco_movie/ui/danmu/danmu_layer.dart';

const settings = DanmuSettings(enabled: true);
const query = DanmuMatchQuery(
    title: '后会友期', episodeTitle: '20261022第1期', episodeIndex: 1, year: '2026');
BuiltinReply show(String source, {bool exact = true}) => {
      'source': source,
      'title': '后会友期(2026)【综艺】from $source',
      if (exact) 'auto': 0,
      'episodes': [
        {'title': '2026-10-22 第1期', 'url': 'https://fixture.invalid/$source'}
      ],
    };
BuiltinReply comments(List<List<Object>> rows,
        {int first = 0, int last = 0, bool full = false}) =>
    {
      'done': {'rows': rows, 'first': first, 'last': last, 'full': full}
    };
List<Object> row(int ms, [String text = '测试', int mode = 1]) =>
    [ms, mode, 0xffeecc, text];
WindowsDanmuProvider service(BuiltinJob run) {
  final provider = WindowsDanmuProvider(job: run);
  addTearDown(provider.close);
  return provider;
}

DanmuItem item(int t, String id, [int mode = 1, String? text]) => DanmuItem(
    id: id, timeMs: t, mode: mode, rgbColor: 0xffffff, text: text ?? id);

class _Serial extends Fake implements DanmuProvider, SerialDanmuProvider {
  final calls = <int>[];
  final delayed = Completer<void>();
  @override
  Future<DanmuEpisodeSession> openSession(String id,
          {DanmuCancelToken? cancelToken}) async =>
      DanmuEpisodeSession(boundEpisodeId: id, segmented: true);
  @override
  Future<List<DanmuItem>> fetchWindow(DanmuEpisodeSession s, int index,
      {DanmuCancelToken? cancelToken}) async {
    calls.add(index);
    await delayed.future;
    cancelToken?.throwIfCancelled();
    return index == 0
        ? [
            item(20, 'expired'),
            item(23000, 'blocked', 1, '屏蔽'),
            item(28000, 'repeated'),
            item(29000, 'Aa'),
            item(29001, 'mode', 5)
          ]
        : [
            item(30001, 'expired'),
            item(30002, 'blocked'),
            item(30003, 'repeated'),
            item(30004, 'BB'),
            item(30005, 'mode')
          ];
  }
}

void main() {
  group('CT124 Windows', () {
    test('source-owned labels, no position guessing or private data', () {
      const site = CmsSite(
          key: 'x', name: 'site', type: 1, api: 'https://fixture.invalid');
      const video = CmsVideo(id: 'x', title: '后会友期');
      for (final movie in [
        '电影.2023.2160p.mkv',
        '电影.2023.1080p.mp4',
        '幕后制作特辑花絮.mp4'
      ]) {
        expect(WindowsDanmuContext.programme(movie), isFalse);
      }
      for (final name in [
        '２０２６１０２２',
        '2026年1月2日',
        '20261022第1期',
        '20261029 第三期（下）',
        '第3期上',
        '20261105 第4期加更版',
        '2026-10-22 沉浸版'
      ]) {
        final ep = CmsEpisode(name: name, url: 'https://fixture.invalid/v');
        expect(WindowsDanmuContext.programme(name), isTrue);
        final q = WindowsDanmuContext.query(
            video: video,
            episode: ep,
            context: query,
            single: false,
            calibrated: 9);
        expect(q.episodeTitle, name);
        expect(q.generated, isFalse);
        expect(
            WindowsDanmuContext.allowed(site, ep, live: true, private: false),
            isFalse);
        expect(
            WindowsDanmuContext.allowed(site, ep, live: false, private: true),
            isFalse);
      }
      final q = WindowsDanmuContext.query(
          video: video,
          context: query,
          single: true,
          episode: const CmsEpisode(
              name: '第1集',
              url: 'https://fixture.invalid/f',
              nameIsGenerated: true));
      expect(q.generated, true);
      expect(q.episodeIndex, 0);
      expect(q.episodeTitle, isEmpty);
      expect(
          WindowsDanmuContext.allowed(
              const CmsSite(
                  key: 'mydrive', name: '网盘', type: 3, api: 'csp_MyDrive'),
              const CmsEpisode(name: '我的作品', url: 'https://fixture.invalid/f'),
              live: false,
              private: false),
          isFalse);
      for (final path in [
        r'\\share\file.mp4',
        'mmcloudlib://file',
        'content://file'
      ]) {
        expect(
            WindowsDanmuContext.allowed(site, CmsEpisode(name: '1', url: path),
                live: false, private: false),
            isFalse);
      }
      expect(
          WindowsDanmuContext.allowed(
              const CmsSite(
                  key: 'x',
                  name: 'library',
                  type: 1,
                  api: 'alist://account/test'),
              const CmsEpisode(name: '1', url: 'example'),
              live: false,
              private: false),
          false);
    });
    test('closed, generated, disabled or configured never search the builtins',
        () async {
      final p = service((q, t) async* {
        fail('unexpected search');
      });
      for (final pref in [
        const DanmuSettings(),
        settings.copyWith(serverUrls: 'https://fixture.invalid')
      ]) {
        expect(await p.select(query, pref, () => 0), isNull);
      }
      expect(
          await p.select(
              const DanmuMatchQuery(
                  title: '剧',
                  episodeTitle: '第1集',
                  episodeIndex: 1,
                  generated: true),
              settings,
              () => 0),
          isNull);
      p.close();
      expect(await p.select(query, settings, () => 0), isNull);
    });
    for (final count in [29, 30]) {
      test('$count visible comments after offset, mode and block filtering',
          () async {
        final calls = <BuiltinReply>[];
        final previews = <String>[];
        final p = service((q, t) async* {
          calls.add(q);
          if (q['method'] == 'search') {
            final extra = q['supplement'] == true;
            final shows = [show(extra ? 'sohu' : 'imgo')];
            yield {'group': shows};
            yield {
              'done': {'shows': shows}
            };
          } else {
            expect(q['index'], 1);
            final extra = q['url'].endsWith('/sohu');
            yield comments([
              for (var i = 0; i < 60; i++) row(i),
              for (var i = 0; i < 40; i++) row(30000, '屏蔽'),
              for (var i = 0; i < 40; i++) row(30000, '隐藏', 5),
              for (var i = 0; i < (extra ? 35 : count); i++) row(30000 + i),
            ], last: 1);
          }
        });
        final pref = settings.copyWith(
            timeOffsetMs: 500,
            blockRules: ['屏蔽'],
            showTop: false,
            appSecret: 'private',
            appId: 'private');
        final selected = await p.select(query, pref, () => 29500,
            preview: (c) => previews.add(c.sourceOrigin));
        expect(selected!.sourceOrigin,
            count == 29 ? 'builtin:sohu' : 'builtin:imgo');
        expect(previews, count == 29 ? ['builtin:imgo'] : isEmpty);
        expect(calls, hasLength(count == 29 ? 4 : 2));
        expect(calls.toString(), isNot(contains('private')));
        final session = await p.openSession(selected.boundEpisodeId);
        expect(await p.fetchWindow(session, 0), hasLength(60));
        expect((await p.fetchWindow(session, 1)).first.timeMs, 30000);
        expect(calls, hasLength(count == 29 ? 4 : 2));
      });
    }
    test(
        'failure backs off, filters ambiguous entries and caps sparse supplemental candidates',
        () async {
      var loads = 0;
      final p = service((q, t) async* {
        if (q['method'] == 'search') {
          if (q['supplement'] == false) {
            yield {
              'done': {
                'failed': true,
                'pauses': {'cool': 120}
              }
            };
          } else {
            expect(q['paused'], contains('cool'));
            yield {
              'done': {
                'shows': [
                  show('douban', exact: false),
                  for (final source in ['sohu', 'migu', 'leshi', 'aiyifan'])
                    show(source)
                ]
              }
            };
          }
        } else {
          loads++;
          yield comments([for (var i = 0; i < loads; i++) row(i)]);
        }
      });
      final selected = await p.select(query, settings, () => 0);
      expect(selected!.sourceOrigin, 'builtin:leshi');
      expect(loads, 3);
    });
    test(
        'manual opaque ID survives a new player, never substitutes a denser source',
        () async {
      var reads = 0;
      Stream<BuiltinReply> job(BuiltinReply q, DanmuCancelToken t) async* {
        if (q['method'] == 'search') {
          yield {
            'done': {
              'shows': [
                q['supplement'] ? show('sohu', exact: false) : show('imgo')
              ]
            }
          };
        } else {
          reads++;
          expect(q['url'], endsWith('/sohu'));
          yield comments([row(0), row(60000), row(61000)], full: true);
        }
      }

      final first = service(job);
      final manual = (await first.matchOrSearch(query)).last;
      expect(manual.boundEpisodeId, matches(RegExp(r'^ctdm:[a-f0-9]{64}$')));
      first.close();
      final p = service(job);
      final restored = await p.select(query, settings, () => 0,
          savedId: manual.boundEpisodeId);
      expect(restored!.sourceOrigin, 'builtin:sohu');
      expect(reads, 0);
      final session = await p.openSession(restored.boundEpisodeId);
      expect(await p.fetchWindow(session, 0), hasLength(1));
      expect(await p.fetchWindow(session, 1), isEmpty);
      expect(await p.fetchWindow(session, 2), hasLength(2));
      expect(reads, 1);
      expect(await p.select(query, settings, () => 0, savedId: 'ctdm:missing'),
          isNull);
    });
    test('cancellation crosses both catalog and active segment', () async {
      final ready = Completer<void>();
      final stopped = Completer<void>();
      final p = service((q, t) async* {
        if (q['method'] == 'search') {
          yield {
            'group': [show('imgo')]
          };
        } else {
          t.onCancel(stopped.complete);
          ready.complete();
          await stopped.future;
          yield comments([row(0)]);
        }
      });
      final cancel = DanmuCancelToken();
      final result = expectLater(
          p.select(query, settings, () => 0, cancelToken: cancel),
          throwsA(isA<DanmuCancelledException>()));
      await ready.future;
      cancel.cancel();
      await result;
      expect(stopped.isCompleted, isTrue);
    });
    test(
        'current before prefetch, no prefetch paused, visible unblocked IDs only',
        () async {
      final p = _Serial();
      final cache = DanmuSegmentCache(provider: p, seekDebounceMs: 0);
      addTearDown(cache.dispose);
      await cache.bindSession('a');
      cache.setBlockFilter(
          settings.copyWith(blockRules: ['屏蔽']).buildBlockFilter());
      cache.onPlaybackTick(23000, playing: true);
      expect(p.calls, [0]);
      p.delayed.complete();
      await cache.waitUntilIdle();
      cache.onPlaybackTick(23500, playing: false);
      expect(p.calls, [0]);
      cache.onPlaybackTick(24000, playing: true);
      await cache.waitUntilIdle();
      expect(p.calls, [0, 1]);
      expect(cache.snapshotForPosition(31200).map((e) => e.timeMs),
          [28000, 29000, 29001, 30001, 30002, 30004]);
      expect(cache.snapshotForPosition(43500).map((e) => e.timeMs),
          [29000, 29001, 30001, 30002, 30003, 30004]);
    });
    test(
        'date hints are evidence only: other public lines, never positions, URLs, private names or generated data',
        () {
      const target =
          CmsEpisode(name: '20261022', url: 'https://fixture.invalid/v');
      const current = CmsLine(name: '一', episodes: [target]);
      CmsEpisode ep(String name, {bool generated = false}) => CmsEpisode(
          name: name,
          nameIsGenerated: generated,
          url: 'https://fixture.invalid/detail');
      final hints = WindowsDanmuContext.hints([
        current,
        CmsLine(name: '二', episodes: [
          ep('20261022 第1期'),
          ep('20261029第3期上'),
          ep('20261022 第1期'),
          ep('20261022第2期', generated: true),
          ep('第1期'),
          ep('1'),
          ep('20261022第3期https://example.invalid/secret'),
          ep('20261022第2期密码1234'),
          ep('20261022第2期 token=user'),
        ]),
        CmsLine(name: '私人线路', episodes: [ep('20261022第4期')]),
      ], current, target);
      expect(hints, ['20261022 第1期', '20261029第3期上']);
      expect(
          WindowsDanmuContext.hints([
            current,
            CmsLine(
                name: '二',
                episodes: [for (int i = 0; i < 35; i++) ep('20261022 第$i期')])
          ], current, target),
          isEmpty);
    });
    test(
        'cooldown observed before early return is sent on the following window and search',
        () async {
      final paused = <List>[];
      final p = service((q, t) async* {
        paused.add(q['paused'] as List);
        if (q['method'] == 'search') {
          yield {
            'pauses': {'throttle': 120}
          };
          yield {
            'group': [show('imgo')]
          };
        } else {
          yield comments([for (var i = 0; i < 35; i++) row(i)]);
        }
      });
      await p.select(query, settings, () => 0);
      await p.select(query, settings, () => 0);
      expect(paused, [
        [],
        ['throttle'],
        ['throttle']
      ]);
    });
    test(
        'failed segment is not a confirmed empty and cannot restart on each tick',
        () async {
      int requests = 0;
      final p = service((q, t) async* {
        if (q['method'] == 'search') {
          yield {
            'group': [show('imgo')]
          };
        } else {
          requests++;
          yield {
            'done': {'failed': true}
          };
        }
      });
      final chosen = await p.searchGroups(query).first;
      final cache = DanmuSegmentCache(provider: p);
      addTearDown(cache.dispose);
      await cache.bindSession(chosen.single.boundEpisodeId);
      for (var i = 0; i < 20; i++) {
        cache.onPlaybackTick(19500 + i, playing: true);
        await cache.waitUntilIdle();
      }
      expect(cache.isWindowCached(0), false);
      expect(requests, 1);
    });
    test('a hidden mode does not mask the same ID in the next window',
        () async {
      final p = _Serial()..delayed.complete();
      final cache = DanmuSegmentCache(provider: p);
      addTearDown(cache.dispose);
      cache.setVisibleModes(scroll: true, top: false, bottom: true);
      await cache.bindSession('test');
      cache.onPlaybackTick(20000, playing: true);
      await cache.waitUntilIdle();
      cache.onPlaybackTick(20000, playing: true);
      await cache.waitUntilIdle();
      expect(
          cache
              .snapshotForPosition(31000)
              .where((e) => e.id == 'mode')
              .single
              .timeMs,
          30005);
    });
    void frame(DanmuLayoutEngine layout, int now, List<DanmuItem> items,
        {int cap = 1, bool scrolling = true}) {
      layout.step(
          effectiveMs: now,
          candidates: items,
          viewWidth: 1000,
          viewHeight: 300,
          fontSize: 20,
          topInset: 0,
          bottomSafeInset: 48,
          area: 1,
          rowCap: cap,
          maxOnScreenItems: 28,
          scrollDurationMs: 8000,
          showScroll: scrolling,
          showTop: true,
          showBottom: true,
          measureWidth: (_) => 20);
    }

    test(
        'whole-second backlog waits on playback time, never past 600ms, and starts a full run',
        () {
      final layout = DanmuLayoutEngine(avoidMixedOverlap: true);
      final burst = [item(1000, 'a'), item(1000, 'b'), item(1000, 'c')];
      frame(layout, 1000, burst);
      for (var i = 0; i < 40; i++) {
        frame(layout, 1000, burst);
      }
      expect(layout.activeCount, 1);
      frame(layout, 1600, burst);
      expect(layout.activeCount, 2);
      final queued = layout.activeIterable.last;
      expect(queued.item.id, 'b');
      expect(queued.visibleFromMs, 1600);
      expect(queued.x, 1000);
      for (int ms = 1700; ms < 9600; ms += 100) {
        frame(layout, ms, burst);
      }
      expect(layout.activeIterable.single.item.id, 'b');
      frame(layout, 9600, burst);
      expect(layout.activeCount, 0);
      layout.reset();
      frame(layout, 1000, burst);
      frame(layout, 1601, burst);
      expect(layout.activeCount, 1);
    });
    test('normal and fixed first, no delayed precision or filtered comments',
        () {
      final layout = DanmuLayoutEngine(avoidMixedOverlap: true);
      final pair = [item(0, 'a'), item(0, 'b')];
      frame(layout, 0, pair);
      frame(layout, 400, [...pair, item(400, 'normal')]);
      expect(layout.activeIterable.map((e) => e.item.id), ['a', 'normal']);
      layout.reset();
      final pins = [
        ...pair,
        item(0, 'c'),
        item(0, 'd'),
        item(0, 'e'),
        item(0, 'pin', 5)
      ];
      frame(layout, 0, pins, cap: 4);
      frame(layout, 400, pins, cap: 4);
      expect(layout.activeIterable.map((e) => e.item.id), contains('pin'));
      expect(layout.activeIterable.map((e) => e.item.id), isNot(contains('e')));
      for (final ms in [0, 1]) {
        layout.reset();
        final group = [item(ms, 'first'), item(ms, 'retry')];
        frame(layout, ms, group);
        if (ms == 0) frame(layout, 200, [group.first]);
        frame(layout, 450, group);
        expect(layout.activeCount, 1);
      }
      layout.reset();
      frame(layout, 0, pair);
      frame(layout, 250, pair, scrolling: false);
      frame(layout, 500, pair);
      expect(layout.activeIterable.map((e) => e.item.id), isNot(contains('b')));
    });
  }, skip: !Platform.isWindows);
}
