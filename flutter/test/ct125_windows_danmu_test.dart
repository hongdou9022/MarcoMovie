// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/danmu/block_filter.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/danmu/segment_cache.dart';
import 'package:marco_movie/core/danmu/windows_danmu_playback.dart';
import 'package:marco_movie/core/danmu/windows_danmu_provider.dart';
import 'package:marco_movie/core/danmu/windows_danmu_worker.dart';

const _query = DanmuMatchQuery(
    title: '合成剧', episodeTitle: '第1集', episodeIndex: 1, year: '2025');
const _settings = DanmuSettings(enabled: true);
const _hidden = DanmuSettings(
    enabled: true, showScroll: false, showTop: false, showBottom: false);

class _Fixture {
  final int a, b;
  final bool lateB, extraOnly, exact, sameRange, failMain;
  final String label, currentLabel, programme, primary;
  final String? year;
  final BuiltinReply current, alternative;
  final List<BuiltinReply> Function(List<BuiltinReply>)? finalRows;
  final sent = <BuiltinReply>[];
  final requests = <String>[], changes = <String>[], cancelled = <String>[];
  final delays = <String, Completer<void>>{};
  final distractors = <List<Object>>[];
  late final provider = WindowsDanmuProvider(job: run);
  late final cache = DanmuSegmentCache(
      provider: provider,
      seekDebounceMs: 0,
      onTrackChanged: (c) => changes.add(c.sourceOrigin));

  _Fixture(
      {this.a = 2,
      this.b = 80,
      this.lateB = false,
      this.failMain = false,
      this.extraOnly = false,
      this.label = '第1集',
      this.currentLabel = '第1集',
      this.programme = '合成剧',
      this.primary = '合成剧',
      this.year = '2025',
      this.current = const {},
      this.alternative = const {},
      this.finalRows,
      this.exact = true,
      this.sameRange = false}) {
    addTearDown(() {
      cache.dispose();
      provider.close();
    });
  }

  BuiltinReply show(String source) => {
        'source': source,
        'title':
            '${source == 'A' ? primary : programme}${year == null ? '' : '($year)'}【电视剧】from $source',
        if (year == '0') 'year': 0,
        if (source == 'A' || exact) 'auto': 0,
        'episodes': [
          {
            'url': 'https://fixture.invalid/$source',
            'title': source == 'A' ? currentLabel : label,
            ...(source == 'A' ? current : alternative),
          }
        ]
      };
  Stream<BuiltinReply> run(BuiltinReply query, DanmuCancelToken token) async* {
    sent.add(query);
    final extra = query['supplement'] == true;
    final name = query['method'] == 'search'
        ? (extra ? 'extra' : 'main')
        : '${Uri.parse(query['url']).pathSegments.last}${query['index']}';
    requests.add(name);
    if (delays.containsKey(name)) {
      token.onCancel(() => cancelled.add(name));
      // Deliberately finish even after cancellation.
      await delays[name]!.future;
    }
    if (query['method'] == 'search') {
      final rows = [
        if (!extra) show('A'),
        if (extraOnly == extra && !lateB) show('B')
      ];
      if (rows.isNotEmpty) yield {'group': rows};
      if (!extra && lateB) {
        await delays['late']!.future;
        rows.add(show('B'));
        yield {
          'group': [show('B')]
        };
      }
      if (!extra && delays.containsKey('final')) await delays['final']!.future;
      if (!extra && failMain) {
        yield {
          'done': {'failed': true}
        };
        return;
      }
      yield {
        'done': {'shows': extra ? rows : finalRows?.call(rows) ?? rows}
      };
      return;
    }
    final i = query['index'] as int;
    final track = name.startsWith('A');
    final start = sameRange ? 0 : i, end = sameRange ? 2 : i;
    yield {
      'done': {
        'first': start,
        'last': end,
        'rows': [
          for (int w = start; w <= end; w++) ...[
            for (int n = 0; n < (w == 1 ? (track ? a : b) : 45); n++)
              [w * 30000 + n + 10, 1, 0xffffff, '${name[0]}-$w-$n'],
            if (w == 1 && track) ...distractors,
          ]
        ]
      }
    };
  }

  Future<DanmuCandidate> bind(
      {String savedId = '', DanmuMatchQuery query = _query}) async {
    final picked =
        await provider.select(query, _settings, () => 0, savedId: savedId);
    await cache.bindSession(picked!.boundEpisodeId);
    await tick(0);
    expect(cache.snapshotForPosition(1000), hasLength(45));
    return picked;
  }

  Future<void> tick(int position, {bool playing = true}) async {
    cache.onPlaybackTick(position, playing: playing);
    await cache.waitUntilIdle();
  }

  List<String> displayed(int ms) =>
      cache.snapshotForPosition(ms).map((c) => c.text).toList();
}

void main() {
  group('CT125 actual Windows provider and playback cache', () {
    final timelines = jsonDecode(
            File('../scripts/fixtures/ct125/timeline.json').readAsStringSync())
        as List;
    for (final (i, entry) in timelines.indexed) {
      test('timeline ${i + 1} uses only compatible episode rows', () async {
        final f = _Fixture(
            current: entry['current'], alternative: entry['alternative']);
        final original = await f.bind();
        expect(original.sourceOrigin, 'builtin:A');
        await f.tick(18500);
        expect(f.requests, ['main', 'A0', 'A1']);
        await f.tick(31000);
        final replace = entry['compatible'] as bool;
        expect(f.changes, replace ? ['builtin:B'] : isEmpty);
        expect(f.displayed(31000), hasLength(replace ? 80 : 2));
        expect(f.displayed(31000),
            everyElement(startsWith(replace ? 'B-' : 'A-')));
        expect(f.requests.contains('B1'), replace);
        for (final request in f.sent) {
          expect(
              request.keys,
              everyElement(isIn(request['method'] == 'search'
                  ? [
                      'method',
                      'title',
                      'episode',
                      'year',
                      'movie',
                      'generated',
                      'supplement',
                      'paused'
                    ]
                  : ['method', 'index', 'url', 'paused'])));
        }
      });
    }
    for (final year in [null, '0', '2024']) {
      test('unknown or conflicting year $year cannot establish identity',
          () async {
        final f = _Fixture(year: year);
        await f.bind();
        await f.tick(31000);
        expect(f.displayed(31000), hasLength(2));
        expect(f.requests, isNot(contains('B1')));
      });
    }
    for (final label in [
      '第',
      '第零集',
      '第0集',
      '1080P',
      '4K',
      '2025',
      '1-2',
      '1 2',
      '2025010102期',
      '20250229',
      '第1集至第2集',
      '片段1',
    ]) {
      test('two unreliable labels do not suffice: $label', () async {
        final f = _Fixture(currentLabel: label, label: label);
        await f.bind(
            query: DanmuMatchQuery(
                title: '合成剧',
                episodeTitle: label,
                episodeIndex: 1,
                year: '2025'));
        await f.tick(31000);
        expect(f.changes, isEmpty);
        expect(f.requests, isNot(contains('B1')));
      });
    }
    test('matching rows for the wrong requested episode do not switch',
        () async {
      final f = _Fixture(currentLabel: '第2集', label: '第2集');
      await f.bind();
      await f.tick(31000);
      expect(f.displayed(31000), hasLength(2));
      expect(f.requests, isNot(contains('B1')));
    });
    test('different programmes with an exact index do not switch', () async {
      final f = _Fixture(programme: '其他剧');
      await f.bind();
      await f.tick(31000);
      expect(f.requests, isNot(contains('B1')));
      expect(f.displayed(31000), hasLength(2));
    });
    test(
        'timeline checks apply after automatic binding, not to first match or manual choice',
        () async {
      final f =
          _Fixture(current: {'edition': '正片'}, alternative: {'edition': '特别版'});
      final selected = await f.provider.select(_query, _settings, () => 31000);
      expect(selected!.sourceOrigin, 'builtin:B');
      final manual = (await f.provider.searchGroups(_query).first).first;
      final pinned = await f.provider.select(_query, _settings, () => 31000,
          savedId: manual.boundEpisodeId);
      expect(pinned!.sourceOrigin, 'builtin:A');
      final session = await f.provider.openSession(pinned.boundEpisodeId);
      expect(await f.provider.fetchWindow(session, 1), hasLength(2));
    });
    for (final field in ['durationMs', 'introMs', 'edition', 'timelineId']) {
      test('invalid $field cannot establish a shared timeline', () async {
        final f = _Fixture(current: {field: null}, alternative: {field: null});
        await f.bind();
        await f.tick(31000);
        expect(f.displayed(31000), hasLength(2));
        expect(f.requests, isNot(contains('B1')));
      });
    }
    for (final (current, alternative, compatible) in [
      ('第01集', 'EP1', true),
      ('第1期上', '第1期下', false),
      ('第1期上', '第1期上', true),
      ('20251022第1期上', '2025-10-22 第1期上', true),
      ('20251022第1期上', '20251022第2期上', false),
      ('20251022第1期上', '20251029第1期上', false),
    ]) {
      test('episode identity $current vs $alternative', () async {
        final f = _Fixture(currentLabel: current, label: alternative);
        await f.bind(
            query: DanmuMatchQuery(
                title: '合成剧',
                year: '2025',
                episodeTitle: current,
                episodeIndex: 1));
        await f.tick(31000);
        expect(f.displayed(31000), hasLength(compatible ? 80 : 2));
        expect(f.requests.contains('B1'), compatible);
      });
    }
    for (final change in [
      'missing A',
      'missing B',
      'ambiguous A',
      'ambiguous B',
      'changed A',
      'changed B',
      'changed both'
    ]) {
      test('a preview cannot overrule the final catalogue: $change', () async {
        final f = _Fixture(finalRows: (rows) {
          final result = <BuiltinReply>[];
          for (final row in rows) {
            final source = row['source'];
            if (change == 'missing $source') continue;
            final updated = {...row};
            if (change == 'ambiguous $source') updated.remove('auto');
            if (change == 'changed $source' || change == 'changed both') {
              updated['episodes'] = [
                {...row['episodes'].first as BuiltinReply, 'offsetMs': 3500}
              ];
            }
            result.add(updated);
          }
          return result;
        });
        final a = await f.bind();
        await f.tick(31000);
        expect(f.requests, isNot(contains('B1')));
        expect(f.cache.currentSession!.boundEpisodeId, a.boundEpisodeId);
        expect(f.changes, isEmpty);
        expect(f.displayed(31000), hasLength(2));
      });
    }
    test('wait for the final catalogue on resume, keep A when it drops B',
        () async {
      final f = _Fixture(finalRows: (rows) => [rows.first]);
      final done = f.delays['final'] = Completer();
      await f.bind().timeout(const Duration(seconds: 2));
      f.cache.onPlaybackTick(31000, playing: true);
      await pumpEventQueue();
      expect(f.displayed(31000), hasLength(2));
      expect(f.requests, ['main', 'A0', 'A1', 'main']);
      done.complete();
      await f.cache.waitUntilIdle();
      expect(f.requests, isNot(contains('B1')));
      expect(f.displayed(31000), hasLength(2));
    });
    test('failed catalogue cannot promote a partial result', () async {
      final f = _Fixture(failMain: true);
      await f.bind();
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1', 'main']);
      expect(f.displayed(31000), hasLength(2));
      expect(f.changes, isEmpty);
    });
    test('a late alternative must also match the first timeline', () async {
      final f = _Fixture(lateB: true, current: {'offsetMs': 0});
      final late = f.delays['late'] = Completer();
      await f.bind();
      f.cache.onPlaybackTick(31000, playing: true);
      await pumpEventQueue();
      expect(f.displayed(31000), hasLength(2));
      late.complete();
      await f.cache.waitUntilIdle();
      expect(f.requests, isNot(contains('B1')));
      expect(f.displayed(31000), hasLength(2));
    });
    final cases = jsonDecode(File('../scripts/fixtures/ct125/reselection.json')
        .readAsStringSync()) as List;
    for (final c in cases) {
      test('bound ${c['current']} vs ${c['alternative']}', () async {
        final f = _Fixture(a: c['current'], b: c['alternative']);
        final original = await f.bind();
        expect(f.requests, ['main', 'A0']);
        await f.tick(18500);
        expect(f.requests, ['main', 'A0', 'A1']);
        expect(f.changes, isEmpty);
        await f.tick(31000);
        final replace = c['replace'] as bool;
        expect(f.changes, replace ? ['builtin:B'] : isEmpty);
        expect(
            f.cache.currentSession!.boundEpisodeId == original.boundEpisodeId,
            !replace);
        final comments = f.displayed(31000);
        expect(comments, hasLength(replace ? c['alternative'] : c['current']));
        expect(comments, everyElement(startsWith(replace ? 'B-' : 'A-')));
        if (c['current'] >= 30) expect(f.requests, ['main', 'A0', 'A1']);
        final before = [...f.requests];
        for (var i = 0; i < 30; i++) {
          await f.tick(31010 + i);
        }
        expect(f.requests, before);
      });
    }
    test(
        'late primary cannot delay the first window, sparse rows remain while it reloads',
        () async {
      final f = _Fixture(lateB: true);
      final delayed = f.delays['late'] = Completer();
      await f.bind().timeout(const Duration(seconds: 2));
      expect(f.requests, ['main', 'A0']);
      f.cache.onPlaybackTick(31000, playing: true);
      await pumpEventQueue();
      expect(f.requests, ['main', 'A0', 'A1', 'main']);
      expect(f.displayed(31000), hasLength(2));
      delayed.complete();
      await f.cache.waitUntilIdle();
      expect(f.requests, ['main', 'A0', 'A1', 'main', 'B1']);
      expect(f.displayed(31000), hasLength(80));
      expect(f.changes, ['builtin:B']);
    });
    test('direct callers use the same rules and reuse adjacent coverage',
        () async {
      final f = _Fixture(sameRange: true);
      final picked = await f.provider.select(_query, _settings, () => 0);
      final session = await f.provider.openSession(picked!.boundEpisodeId);
      expect(await f.provider.fetchWindow(session, 0), hasLength(45));
      expect(await f.provider.fetchWindow(session, 1), hasLength(80));
      expect(await f.provider.fetchWindow(session, 2), hasLength(45));
      expect(f.requests, ['main', 'A0', 'B1']);
    });
    test('incomplete primary can fall back to a bounded supplemental lookup',
        () async {
      final f = _Fixture(extraOnly: true);
      await f.bind();
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1', 'main', 'extra', 'B1']);
      expect(f.changes, ['builtin:B']);
      f.cache.onSeekChanged(500);
      await f.cache.waitUntilIdle();
      expect(f.changes.last, 'builtin:A');
      expect(f.displayed(500), everyElement(startsWith('A-')));
      await f.tick(31000);
      expect(f.displayed(31000), hasLength(80));
      expect(f.requests, hasLength(6));
    });
    test(
        'mode and word filters determine density, repeated settings do not restart',
        () async {
      final f = _Fixture();
      for (var i = 0; i < 50; i++) {
        f.distractors.add([30100 + i, 5, 0xffffff, 'top']);
        f.distractors.add([30100 + i, 1, 0xffffff, 'blocked']);
      }
      await f.bind();
      await f.tick(31000);
      expect(f.changes, isEmpty);
      f.cache.setVisibleModes(scroll: true, top: false, bottom: true);
      await f.tick(31000);
      expect(f.changes, isEmpty);
      f.cache.setBlockFilter(DanmuBlockFilter.compile(['blocked']));
      await f.tick(31000);
      expect(f.changes, ['builtin:B']);
      f.cache.setBlockFilter(DanmuBlockFilter.compile(['blocked']));
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1', 'B1']);
    });
    test(
        'pause and a completed prefetch never initiate review until playback enters',
        () async {
      final f = _Fixture();
      await f.bind();
      await f.tick(21000);
      await f.tick(31000, playing: false);
      expect(f.requests, ['main', 'A0', 'A1']);
      expect(f.displayed(31000), hasLength(2));
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1', 'B1']);
      expect(f.displayed(31000), hasLength(80));
    });
    test(
        'hidden before matching, hidden after binding, explicit search and resume',
        () async {
      final f = _Fixture();
      expect(await f.provider.select(_query, _hidden, () => 0), isNull);
      expect(f.requests, isEmpty);
      final picked = await f.bind();
      f.cache.setVisibleModes(scroll: false, top: false, bottom: false);
      await f.tick(21000);
      f.cache.onSeekChanged(31000);
      await f.tick(62000);
      expect(f.requests, ['main', 'A0']);
      expect(f.cache.currentSession!.boundEpisodeId, picked.boundEpisodeId);
      final rows = await f.provider.searchGroups(_query).first;
      expect(rows, hasLength(2));
      expect(f.requests.last, 'main');
      f.cache.setVisibleModes(scroll: true, top: false, bottom: false);
      await f.tick(62000);
      await f.tick(62050);
      expect(f.requests, ['main', 'A0', 'main', 'A2']);
    });
    for (final action in [
      'pause',
      'seek',
      'switch',
      'manual',
      'hide',
      'dispose'
    ]) {
      test('slow B cancelled by $action cannot replace a newer session',
          () async {
        final f = _Fixture();
        final slow = f.delays['B1'] = Completer();
        final original = await f.bind();
        f.cache.onPlaybackTick(31000, playing: true);
        await pumpEventQueue();
        expect(f.requests.last, 'B1');
        switch (action) {
          case 'seek':
            f.cache.onSeekChanged(61000);
          case 'switch':
            await f.cache.bindSession('');
          case 'manual':
            f.provider.pinTrack();
            await f.cache.bindSession(original.boundEpisodeId);
            f.cache.onPlaybackTick(31000, playing: true);
          case 'pause':
            f.cache.onPlaybackTick(31000, playing: false);
          case 'hide':
            f.cache.setVisibleModes(scroll: false, top: false, bottom: false);
          case 'dispose':
            f.provider.close();
        }
        expect(f.cancelled, contains('B1'));
        slow.complete();
        await f.cache.waitUntilIdle();
        expect(f.changes, isEmpty);
        if (action == 'switch') expect(f.cache.currentSession, isNull);
        if (action == 'manual') expect(f.displayed(31000), hasLength(2));
        if (action == 'seek') {
          expect(f.displayed(61000), everyElement(startsWith('A-')));
        }
      });
    }
    test('CT139 manual lower half survives a new provider, hiding and seek',
        () async {
      const query = DanmuMatchQuery(
          title: '后会友期', year: '2026', episodeTitle: '20261029第3期上');
      _Fixture catalogue() => _Fixture(
          primary: query.title,
          programme: query.title,
          year: query.year,
          currentLabel: '20261029第3期上',
          label: '20261029第3期下',
          exact: false,
          a: 80,
          b: 2);
      final previous = catalogue();
      final choices = await previous.provider.searchGroups(query).first;
      final manual = choices.singleWhere((c) => c.episodeTitle.endsWith('下'));
      expect(manual.confidence, lessThan(1));
      previous.provider.close();

      final f = catalogue();
      final selected =
          await f.bind(query: query, savedId: manual.boundEpisodeId);
      expect(selected.episodeTitle, '20261029第3期下');
      f.cache.setVisibleModes(scroll: false, top: false, bottom: false);
      await f.tick(19000);
      f.cache.onSeekChanged(31000);
      await f.tick(31000);
      expect(f.requests, ['main', 'B0']);
      f.cache.setVisibleModes(scroll: true, top: false, bottom: false);
      await f.tick(31000);
      await f.tick(31100);
      expect(f.displayed(31100), ['B-1-0', 'B-1-1']);
      expect(f.requests, ['main', 'B0', 'B1']);
      expect(f.cache.currentSession?.boundEpisodeId, manual.boundEpisodeId);
      expect(f.changes, isEmpty);
    });
    for (final (label, edition, replace) in [
      ('第1集', '正片', true),
      ('第2集', '正片', false),
      ('第1集', '剪辑', false),
      ('第1集（加长版）', '正片', false),
    ]) {
      test('CT139 嫁金钗 第1集 sparse window vs $label $edition', () async {
        const query = DanmuMatchQuery(
            title: '嫁金钗', year: '2026', episodeTitle: '第1集');
        final f = _Fixture(
            primary: query.title,
            programme: query.title,
            year: query.year,
            label: label,
            current: {'edition': '正片'},
            alternative: {'edition': edition});
        await f.bind(query: query);
        await f.tick(19000);
        expect(f.requests, ['main', 'A0', 'A1']);
        await f.tick(31000);
        expect(f.requests.contains('B1'), replace);
        expect(f.displayed(31000), hasLength(replace ? 80 : 2));
        expect(f.changes, replace ? ['builtin:B'] : isEmpty);
      });
    }
    test('manual pin and restored ID never probe B', () async {
      final f = _Fixture();
      final a = (await f.provider.searchGroups(_query).first).first;
      await f.bind(savedId: a.boundEpisodeId);
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1']);
      expect(f.displayed(31000), hasLength(2));
    });
    for (final label in ['第1集(加长版)', '第1集 下', '第2集', '未标集号', '第1集 偏移30秒']) {
      test('no switching across ambiguous cut $label', () async {
        final f = _Fixture(label: label);
        await f.bind();
        await f.tick(31000);
        expect(f.requests, isNot(contains('B1')));
        expect(f.displayed(31000), hasLength(2));
      });
    }
    test('paused initial read defers alternatives until playback resumes',
        () async {
      final f = _Fixture();
      final candidate = await f.provider
          .select(_query, _settings, () => 31000, mayExpand: () => false);
      await f.cache.bindSession(candidate!.boundEpisodeId);
      await f.tick(31000, playing: false);
      expect(f.requests, ['main', 'A1']);
      await f.tick(31000);
      expect(f.changes, ['builtin:B']);
      expect(f.requests, ['main', 'A1', 'B1']);
    });
    test(
        'a prefetch in progress when visibility stops is cancelled and never committed',
        () async {
      final f = _Fixture();
      await f.bind();
      final delayed = f.delays['A1'] = Completer();
      f.cache.onPlaybackTick(21000, playing: true);
      await pumpEventQueue();
      f.cache.setVisibleModes(scroll: false, top: false, bottom: false);
      expect(f.cancelled, contains('A1'));
      delayed.complete();
      await f.cache.waitUntilIdle();
      expect(f.cache.isWindowCached(1), isFalse);
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1']);
      f.cache.setVisibleModes(scroll: true, top: false, bottom: false);
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1', 'A1', 'B1']);
    });
    test(
        'designated origin stays fixed even when the alternate has more comments',
        () async {
      final f = _Fixture();
      await f.bind(
          query: const DanmuMatchQuery(
              title: '合成剧',
              episodeTitle: '第1集',
              episodeIndex: 1,
              originOverride: 'builtin:A'));
      await f.tick(31000);
      expect(f.requests, ['main', 'A0', 'A1']);
      expect(f.changes, isEmpty);
    });
    test(
        'after a cancelled catalogue a later settled seek can still find the missing track',
        () async {
      final f = _Fixture(lateB: true);
      final delayed = f.delays['late'] = Completer();
      await f.bind();
      f.cache.onPlaybackTick(31000, playing: true);
      await pumpEventQueue();
      expect(f.requests, ['main', 'A0', 'A1', 'main']);
      f.cache.onSeekChanged(61000);
      delayed.complete();
      await f.cache.waitUntilIdle();
      expect(f.changes, isEmpty);
      f.cache.onSeekChanged(31000);
      await f.cache.waitUntilIdle();
      expect(f.changes, ['builtin:B']);
      expect(f.requests.where((q) => q == 'main'), hasLength(3));
    });
    test('only three alternatives are fetched in a sparse window', () async {
      final f = _Fixture(b: 4);
      final calls = <String>[];
      final provider = WindowsDanmuProvider(job: (q, token) async* {
        if (q['method'] == 'search') {
          yield {
            'done': {
              'shows': [
                for (final source in ['A', 'B', 'C', 'D', 'E']) f.show(source)
              ]
            }
          };
        } else {
          calls.add(Uri.parse(q['url']).pathSegments.last);
          yield* f.run(q, token);
        }
      });
      addTearDown(provider.close);
      final selected = await provider.select(_query, _settings, () => 0);
      final session = await provider.openSession(selected!.boundEpisodeId);
      expect(await provider.fetchWindow(session, 1), hasLength(2));
      expect(await provider.fetchWindow(session, 1), hasLength(2));
      expect(calls, ['A', 'A', 'B', 'C', 'D']);
    });
    test(
        'session suppresses an outstanding catalogue on hide and resumes at current clock once',
        () async {
      final f = _Fixture();
      final slow = f.delays['main'] = Completer();
      var position = 1000;
      final labels = <String?>[];
      final session = WindowsDanmuPlayback(
          provider: f.provider,
          cache: f.cache,
          position: () => position,
          playing: () => true,
          available: () => true,
          onMatched: (candidate) => labels.add(candidate?.sourceOrigin));
      final request = session.bind(_query, _settings, savedId: '');
      await pumpEventQueue();
      var restarts = 0;
      void retry() => restarts++;
      session.settingsChanged(_settings, _settings.copyWith(fontSize: 16),
          bound: false, serverChanged: false, rebind: retry);
      session.settingsChanged(_settings, _hidden,
          bound: false, serverChanged: false, rebind: retry);
      expect(restarts, 0);
      expect(f.cancelled, contains('main'));
      slow.complete();
      await request;
      expect(labels, isEmpty);
      expect(f.requests, ['main']);
      position = 62000;
      session.settingsChanged(_hidden, _settings,
          bound: false, serverChanged: false, rebind: retry);
      expect(restarts, 1);
      await session.bind(_query, _settings, savedId: '');
      await f.cache.waitUntilIdle();
      expect(f.requests, ['main', 'main', 'A2']);
      expect(labels, ['builtin:A']);
      session.settingsChanged(_settings, _settings.copyWith(enabled: false),
          bound: true, serverChanged: false, rebind: retry);
      expect(labels, ['builtin:A', null]);
      expect(f.cache.currentSession, isNull);
    });
    test(
        'unavailable account cannot initiate searches or publish a late result',
        () async {
      final f = _Fixture();
      var active = false;
      final labels = <String?>[];
      final session = WindowsDanmuPlayback(
          provider: f.provider,
          cache: f.cache,
          position: () => 0,
          playing: () => true,
          available: () => active,
          onMatched: (candidate) => labels.add(candidate?.sourceOrigin));
      await session.bind(_query, _settings, savedId: '');
      expect(
          await session
              .search(_query, '合成剧', null, DanmuCancelToken())
              .toList(),
          isEmpty);
      expect(f.requests, isEmpty);
      active = true;
      final delayed = f.delays['A0'] = Completer();
      final old = session.bind(_query, _settings, savedId: '');
      await pumpEventQueue();
      active = false;
      session.cancel();
      delayed.complete();
      await old;
      expect(labels, isEmpty);
      expect(f.requests, ['main', 'A0']);
      expect(f.cancelled, contains('A0'));
    });
    test('no exact index means no candidate read', () async {
      final f = _Fixture(exact: false);
      await f.bind();
      await f.tick(31000);
      expect(f.requests, isNot(contains('B1')));
    });
  }, skip: !Platform.isWindows);
}
