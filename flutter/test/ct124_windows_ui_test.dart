// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:marco_movie/ui/danmu/danmu_settings_sheet.dart';
import 'package:marco_movie/ui/danmu/windows_danmu_search.dart';
import 'package:marco_movie/ui/player_screen.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/models.dart';

const sample = DanmuCandidate(
    sourceOrigin: 'builtin:imgo',
    animeId: 's',
    animeTitle: '后会友期',
    boundEpisodeId: 'ctdm:x',
    episodeTitle: '2026-10-29 第3期下',
    confidence: 1);
void main() {
  group('CT124 Windows controls', () {
    setUp(() {
      SharedPreferences.setMockInitialValues({});
    });
    testWidgets(
        'classic is opt-in, idempotent, preserves filters, credentials and offset',
        (tester) async {
      const original = DanmuSettings(
          enabled: true,
          showBottom: false,
          blockRules: ['测试'],
          timeOffsetMs: 500,
          serverUrls: 'https://fixture.invalid',
          appSecret: 'fixture_only');
      final changes = <DanmuSettings>[];
      await tester.pumpWidget(MaterialApp(
          home: Scaffold(
              body: DanmuSettingsSheet(
                  initialSettings: original,
                  onChanged: changes.add,
                  persistAutomatically: false))));
      await tester.pump();
      final button = find.byKey(const Key('ct124-classic'));
      expect(changes, isEmpty);
      expect(tester.widget<ChoiceChip>(button).selected, false);
      await tester.ensureVisible(button);
      await tester.tap(button);
      await tester.pumpAndSettle();
      await tester.tap(button);
      await tester.pumpAndSettle();
      final result = changes.single;
      expect(result.displayArea, 1);
      expect(result.fontSize, 14);
      expect(result.showBottom, false);
      expect(result.timeOffsetMs, 500);
      expect(result.blockRules, original.blockRules);
      expect(result.appSecret, original.appSecret);
      expect(result.serverUrls, original.serverUrls);
      await DanmuPrefs.saveDisplayPreferences(result);
      expect((await DanmuPrefs.load()).fontSize, 14);
    });

    testWidgets(
        'manual selection is immediate before slow groups, closes the outstanding job',
        (tester) async {
      DanmuCandidate? picked;
      DanmuCancelToken? pending;
      await tester.pumpWidget(MaterialApp(
          home: Scaffold(
        body: DanmuSettingsSheet(
          initialSettings: const DanmuSettings(enabled: true),
          onChanged: (_) {},
          persistAutomatically: false,
          initialSearchKeyword: '后会友期',
          onSelectCandidate: (c) => picked = c,
          onWindowsGroups: (title, number, token) async* {
            expect(title, '后会友期');
            pending = token;
            final closed = Completer<void>();
            token.onCancel(closed.complete);
            yield [sample];
            await closed.future;
          },
        ),
      )));
      await tester.pump();
      await tester.tap(find.text('手动匹配弹幕'));
      await tester.pumpAndSettle();
      expect(pending, isNull);
      await tester.tap(find.byTooltip('搜索弹幕'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 100));
      expect(find.byType(LinearProgressIndicator), findsOneWidget);
      expect(find.text('芒果 TV'), findsOneWidget);
      await tester.tap(find.text(sample.episodeTitle));
      await tester.pumpAndSettle();
      expect(picked, same(sample));
      expect(pending!.isCancelled, true);
      expect(find.byType(WindowsDanmuSearchDialog), findsNothing);
    });

    testWidgets(
        'CT140 date picker keeps the 24th out and leaves the immersive half to the viewer',
        (tester) async {
      DanmuCandidate? picked;
      int calls = 0;
      DanmuCandidate candidate(String id, String title, String label) =>
          DanmuCandidate(
              sourceOrigin: 'builtin:imgo',
              animeTitle: title,
              episodeTitle: label,
              animeId: id,
              boundEpisodeId: 'ctdm:$id',
              confidence: .5);
      final upper = candidate('upper', '后会友期 沉浸版', '2026-12-25 第11期上');
      final lower = candidate('lower', '后会友期 沉浸版', '2026-12-25 第11期下');
      await tester.pumpWidget(MaterialApp(
          home: Scaffold(
              body: DanmuSettingsSheet(
        initialSettings: const DanmuSettings(enabled: true),
        onChanged: (_) {},
        persistAutomatically: false,
        initialSearchKeyword: '后会友期',
        windowsAirDate: '20261225',
        currentMatchSummary: '只有日期，无法区分版本和上、下段',
        onSelectCandidate: (c) => picked = c,
        onWindowsGroups: (title, number, token) async* {
          calls++;
          yield [candidate('regular', '后会友期', '2026-12-24 第11期上')];
          await Future<void>.delayed(const Duration(milliseconds: 25));
          yield [upper, lower];
        },
      ))));
      await tester.pump();
      expect(calls, 0);
      await tester.ensureVisible(find.text('选同日弹幕'));
      await tester.tap(find.text('选同日弹幕'));
      await tester.pumpAndSettle();
      expect(calls, 1);
      expect(find.text('20261225 (2)'), findsOneWidget);
      expect(find.text('2026-12-24 第11期上'), findsNothing);
      expect(find.text(upper.episodeTitle), findsOneWidget);
      expect(find.text(lower.episodeTitle), findsOneWidget);
      expect(find.text('芒果 TV · 后会友期 沉浸版'), findsNWidgets(2));
      expect(picked, isNull);
      await tester.tap(find.text(lower.episodeTitle));
      await tester.pumpAndSettle();
      expect(picked, same(lower));
      expect(find.text('后会友期 沉浸版 · 2026-12-25 第11期下'), findsOneWidget);
    });

    testWidgets('closed and private windows disable the builtin search action',
        (tester) async {
      for (final enabled in [false, true]) {
        await tester.pumpWidget(MaterialApp(
            home: Scaffold(
                body: DanmuSettingsSheet(
          key: ValueKey(enabled),
          initialSettings: DanmuSettings(enabled: enabled),
          allowWindowsBuiltin: !enabled,
          onChanged: (_) {},
          persistAutomatically: false,
          onWindowsGroups: (_, __, ___) async* {
            fail('private search');
          },
        ))));
        await tester.pump();
        final button = tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, '手动匹配弹幕'));
        expect(button.onPressed, isNull);
      }
    });
    testWidgets(
        'episode selector keeps raw date, issue, part and edition at two desktop widths',
        (tester) async {
      const labels = [
        '20261022第1期',
        '20261022第2期',
        '20261029 第3期上',
        '20261029 第3期下',
        '20261023(抢鲜版)',
        '20261105 第4期加更版'
      ];
      final episodes = [
        for (final name in labels)
          CmsEpisode(name: name, url: 'https://fixture.invalid/$name')
      ];
      int? selected;
      addTearDown(() => tester.binding.setSurfaceSize(null));
      for (final width in [720.0, 1280.0]) {
        await tester.binding.setSurfaceSize(Size(width, 810));
        await tester.pumpWidget(MaterialApp(
            home: Scaffold(
                body: PlayerEpisodePickerSheet(
          lines: [CmsLine(name: '线路', episodes: episodes)],
          initialLineIndex: 0,
          activeLineIndex: 0,
          activeEpisodeIndex: 0,
          seriesTitle: '后会友期',
          onSelect: (line, i) => selected = i,
        ))));
        await tester.pumpAndSettle();
        for (final label in labels) {
          expect(find.text(label), findsOneWidget);
        }
        await tester.tap(find.text(labels[3]));
        expect(selected, 3);
        expect(tester.takeException(), isNull);
      }
    });
  }, skip: !Platform.isWindows);
}
