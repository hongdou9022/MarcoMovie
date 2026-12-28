// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:marco_movie/core/danmu/dandanplay_provider.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/windows_profile_dir.dart';
import 'package:marco_movie/ui/danmu/danmu_layer.dart';
import 'package:marco_movie/ui/danmu/danmu_settings_sheet.dart';

const origin = 'https://node.danmu.test';
const rawTitle = '心诉(2026)【国产剧】from iqiyi';

void main() {
  test('Windows plugin writes in order and preserves unrelated profile keys',
      () async {
    final dir = await Directory.systemTemp.createTemp('danmu-settings-');
    final file = File('${dir.path}/shared_preferences.json');
    await file.writeAsString('{"flutter.old":42,"outside":"untouched"}');
    final store = WindowsPreferencesWorker(Future.value(dir.path));
    addTearDown(() async {
      await store.close();
      await dir.delete(recursive: true);
    });
    expect(await store.getAll(), {'flutter.old': 42});
    final writes = await Future.wait([
      for (var i = 0; i < 8; i++)
        store.setValue('Bool', 'flutter.danmu_enabled', i.isOdd),
      store.setValue('StringList', 'flutter.words', <String>['甲', '乙']),
    ]);
    expect(writes, everyElement(isTrue));
    expect((await store.getAll())['flutter.danmu_enabled'], isTrue);
    expect(jsonDecode(await file.readAsString())['flutter.words'], ['甲', '乙']);
    await store.remove('flutter.words');
    await store.clear();
    expect(jsonDecode(await file.readAsString()), {'outside': 'untouched'});
  });

  test('single toggle writes only one key, rapid edits preserve final state',
      () async {
    SharedPreferences.setMockInitialValues({DanmuPrefs.keyServerUrls: origin});
    final sp = await SharedPreferences.getInstance();
    const initial = DanmuSettings(enabled: true);
    await DanmuPrefs.saveDisplayPreferences(initial);
    expect(sp.getKeys(), {DanmuPrefs.keyEnabled, DanmuPrefs.keyServerUrls});
    await Future.wait([
      DanmuPrefs.saveDisplayPreferences(
          initial.copyWith(showTop: false, speedMultiplier: 1.5)),
      DanmuPrefs.saveDisplayPreferences(
          initial.copyWith(enabled: false, speedMultiplier: 0.5)),
    ]);
    final restored = await DanmuPrefs.load();
    expect(restored.speedMultiplier, 0.5);
    expect(restored.enabled, isFalse);
    expect(restored.showTop, isTrue);
    expect(restored.serverUrls, origin);
  });

  test('danmu_api attribution matches exact work only, keeps label for chooser',
      () async {
    const q = DanmuMatchQuery(title: '心诉', year: '2026', episodeIndex: 3);
    final provider = DandanplayProvider(
        multilineServerUrls: origin,
        minRequestIntervalMs: 0,
        client: MockClient((r) async => http.Response.bytes(
            utf8.encode(jsonEncode({
              'animes': [
                for (final title in [
                  rawTitle,
                  '心诉外传(2026)【国产剧】from iqiyi',
                  '心诉 From London'
                ])
                  {
                    'animeId': title,
                    'animeTitle': title,
                    'episodes': [
                      for (final n in [3, 4])
                        {'episodeId': '$title-$n', 'episodeTitle': '第$n集'}
                    ]
                  },
              ],
            })),
            200)));
    addTearDown(provider.close);
    final matches = await provider.matchOrSearch(q);
    final best =
        DandanplayProvider.selectUniqueAutoBindCandidate(matches, query: q);
    expect(best?.animeTitle, rawTitle);
    expect(best?.episodeTitle, '第3集');
    expect(
        matches.where(
            (c) => c.confidence >= DandanplayProvider.autoBindMinConfidence),
        hasLength(1));
    expect(DandanplayProvider.workTitle('Letter from London'),
        'Letter from London');
    expect(DandanplayProvider.workTitle('心诉【国产剧】 FROM IQIYI '), '心诉【国产剧】');
  });

  test(
      'large JSON envelope is decoded once and still binds the correct session',
      () async {
    final body = jsonEncode({
      'comments': [
        for (int i = 0; i < 1200; i++)
          {'cid': '$i', 'p': '$i.0,1,16777215', 'm': 'comment-$i'}
      ]
    });
    final provider = DandanplayProvider(
        multilineServerUrls: origin,
        minRequestIntervalMs: 0,
        client: MockClient((r) async => http.Response(body, 200)));
    addTearDown(provider.close);
    final session = await provider
        .openSession(DandanplayProvider.encodeBoundEpisodeId(origin, '42'));
    expect(session.preloadComments, hasLength(1200));
    expect(session.preloadComments.last.text, 'comment-1199');
  });

  test(
      'in-flight half speed preserves x and lane without replaying earlier comments',
      () {
    final engine = DanmuLayoutEngine();
    var layouts = 0;
    final items = [
      for (int i = 0; i < 900; i++)
        DanmuItem(
            id: '$i', timeMs: 0, mode: 1, rgbColor: 0xffffff, text: 'test$i')
    ];
    void step(int t, double multiplier) => engine.step(
        effectiveMs: t,
        candidates: items,
        viewWidth: 1920,
        viewHeight: 1080,
        fontSize: 24,
        topInset: 0,
        bottomSafeInset: 44,
        area: 0.5,
        rowCap: 4,
        maxOnScreenItems: 120,
        incremental: true,
        scrollDurationMs: DanmuLayoutEngine.computeScrollDurationMs(multiplier),
        showScroll: true,
        showTop: true,
        showBottom: true,
        measureWidth: (_) {
          layouts++;
          return 80;
        });
    step(0, 1);
    final first = layouts;
    step(1000, 1);
    final entry = engine.activeEntries.first;
    final x = entry.x;
    step(1000, 0.5);
    expect(entry.x, closeTo(x, 0.001));
    step(2000, 0.5);
    expect(x - entry.x, closeTo(2000 / 15.2, 0.001));
    expect(layouts, first);
    expect(engine.activeEntries.first, same(entry));
  });

  testWidgets(
      'manual selection works with danmu off and shows pending candidates and speed',
      (tester) async {
    SharedPreferences.setMockInitialValues({});
    DanmuCandidate? selected;
    var settings = const DanmuSettings(serverUrls: origin);
    const cand = DanmuCandidate(
        sourceOrigin: origin,
        animeTitle: rawTitle,
        animeId: '42',
        episodeTitle: '第3集',
        boundEpisodeId: 'bound',
        confidence: 0.44);
    await tester.pumpWidget(MaterialApp(
        home: Scaffold(
            body: DanmuSettingsSheet(
      initialSettings: settings,
      initialCandidates: const [cand],
      initialSearchKeyword: '心诉',
      initialEpisodeNumber: 3,
      onChanged: (v) => settings = v,
      onSelectCandidate: (v) => selected = v,
      onSearchCandidates: (kw, ep) async => [cand],
    ))));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('danmu-speed-0.5')));
    await tester.pumpAndSettle();
    expect(settings.speedMultiplier, 0.5);
    await tester.tap(find.text('手动匹配弹幕'));
    await tester.pumpAndSettle();
    expect(find.textContaining('node.danmu.test'), findsWidgets);
    await tester.tap(find.text(rawTitle));
    await tester.pumpAndSettle();
    expect(selected, same(cand));
    expect(settings.enabled, isTrue);
    expect((await DanmuPrefs.load()).speedMultiplier, 0.5);
  });
}
