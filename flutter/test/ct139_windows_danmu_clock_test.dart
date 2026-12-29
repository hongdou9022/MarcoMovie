// SPDX-License-Identifier: GPL-3.0-only
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/danmu/segment_cache.dart';
import 'package:marco_movie/core/danmu/windows_danmu_provider.dart';
import 'package:marco_movie/ui/danmu/danmu_layer.dart';

const _enabled = DanmuSettings(enabled: true);
const _hidden = DanmuSettings(
    enabled: true, showTop: false, showBottom: false, showScroll: false);
const _cue =
    DanmuItem(id: '3a', timeMs: 434, mode: 1, rgbColor: 0xffffff, text: '第3期上');

DanmuLayerPainter _painter(WidgetTester tester) => tester
    .widgetList<CustomPaint>(find.byType(CustomPaint))
    .map((w) => w.painter)
    .whereType<DanmuLayerPainter>()
    .single;

class _WindowTrace extends DanmuSegmentCache {
  _WindowTrace()
      : super(
            provider:
                WindowsDanmuProvider(job: (_, __) => const Stream.empty()));

  int? lastTick;
  @override
  void onPlaybackTick(int rawPositionMs, {required bool playing}) {
    lastTick = rawPositionMs;
    super.onPlaybackTick(rawPositionMs, playing: playing);
  }
}

// Only the half-minute row counts and one cue time come from CT-136.
// The distribution, text widths and modes are deterministic synthetic inputs.
const _minutes = [
  [174, 172], [176, 174], [176, 175], [168, 163], // 后会友期 1、2、3 上、3 下
  [232, 108], [240, 215], [244, 191], [207, 267], // 嫁金钗 1 集 0、10、20、30 分钟
];

({int early, int lead, List<int> visible}) _replay(
    List<int> counts, DanmuSettings settings, double speed) {
  final rows = [
    for (final (part, count) in counts.indexed)
      for (var i = 0; i < count; i++)
        DanmuItem(
            id: '$part-$i',
            text: '样本$i',
            rgbColor: 0xffffff,
            timeMs: part * 30000 + 434 + i * 29500 ~/ count,
            mode: i % 29 == 0
                ? 5
                : i % 17 == 0
                    ? 4
                    : 1),
  ];
  final clock = DanmuClockInterpolator(playSpeed: speed)..onTickerStarted(0);
  final engine = DanmuLayoutEngine(avoidMixedOverlap: true);
  final seen = <String>{};
  final visible = [0, 0];
  var early = 0, lead = 0;
  for (var frame = 0; frame < 3600 / speed; frame++) {
    final wallMs = (frame * 1000 / 60).round();
    final mediaMs = (wallMs * speed).round();
    clock.onTick(Duration(milliseconds: wallMs));
    clock.onExternalPosition(mediaMs, playing: true);
    engine.step(
      effectiveMs: clock.currentPositionMs(playing: true),
      candidates: rows,
      viewWidth: 1280,
      viewHeight: 720,
      fontSize: settings.fontSize,
      topInset: 8,
      bottomSafeInset: 48,
      area: settings.displayArea,
      rowCap: settings.maxRows,
      maxOnScreenItems: DanmuLayoutEngine.desktopMaxOnScreen,
      scrollDurationMs:
          DanmuLayoutEngine.computeScrollDurationMs(settings.speedMultiplier),
      showScroll: true,
      showTop: true,
      showBottom: true,
      measureWidth: (item) => settings.fontSize * (8 + item.timeMs % 14),
    );
    for (final entry in engine.activeIterable) {
      if (!seen.add(entry.item.id)) continue;
      visible[entry.item.timeMs ~/ 30000]++;
      if (entry.item.timeMs > mediaMs) {
        early++;
        lead = math.max(lead, entry.item.timeMs - mediaMs);
      }
    }
  }
  expect(visible, everyElement(isPositive));
  return (early: early, lead: lead, visible: visible);
}

void main() {
  testWidgets(
      'render interpolation cannot review the next window before playback',
      (tester) async {
    final cache = _WindowTrace();
    addTearDown(() {
      cache.dispose();
      (cache.provider as WindowsDanmuProvider).close();
    });
    await tester.pumpWidget(MaterialApp(
        home: DanmuLayer(
            settings: _enabled,
            playing: true,
            positionMs: 29900,
            playSpeed: 1.5,
            segmentCache: cache)));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    expect(_painter(tester).resolveRawPositionMs(), 30050);
    expect(cache.lastTick, 29900);
    await tester.pumpWidget(const SizedBox());
  }, variant: TargetPlatformVariant.only(TargetPlatform.windows));

  testWidgets(
      'paused visibility restore uses the position reached while hidden',
      (tester) async {
    final cache = _WindowTrace();
    final position = ValueNotifier(0);
    addTearDown(() {
      cache.dispose();
      (cache.provider as WindowsDanmuProvider).close();
      position.dispose();
    });
    Future<void> show(DanmuSettings settings) => tester.pumpWidget(MaterialApp(
        home: DanmuLayer(
            settings: settings,
            playing: false,
            positionMs: 0,
            positionListenable: position,
            segmentCache: cache)));
    await show(_enabled);
    await show(_hidden);
    cache.lastTick = null;
    position.value = 31000;
    await tester.pump(const Duration(seconds: 2));
    expect(cache.lastTick, isNull);
    await show(_enabled);
    expect(cache.lastTick, 31000);
    expect(_painter(tester).resolveRawPositionMs(), 31000);
    await tester.pumpWidget(const SizedBox());
  }, variant: TargetPlatformVariant.only(TargetPlatform.windows));

  group('Windows media position at 60 Hz', () {
    setUp(() {
      debugDefaultTargetPlatformOverride = TargetPlatform.windows;
      addTearDown(() => debugDefaultTargetPlatformOverride = null);
    });
    for (final speed in [1.0, 1.5]) {
      test('$speed× display never admits a future cue across the 30 s boundary',
          () {
        var early = 0, maxLead = 0;
        for (final settings in [_enabled, _enabled.classicDisplay()]) {
          final totals = [
            for (final counts in _minutes) _replay(counts, settings, speed)
          ];
          for (final row in totals) {
            early += row.early;
            maxLead = math.max(maxLead, row.lead);
          }
          debugPrint(
              '$speed× at ${settings.fontSize}px, first visible by window '
              '${totals.map((row) => row.visible).toList()}');
        }
        expect(early, 0, reason: 'maximum lead $maxLead ms');
      });
    }
    for (final speed in [.5, .75, 1.0, 1.25, 1.5, 1.75, 2.0]) {
      test('$speed× uses player positions without accumulated rounding', () {
        final clock = DanmuClockInterpolator(playSpeed: speed)
          ..onTickerStarted(0);
        var maxError = 0;
        for (var frame = 1; frame <= 60 * 60; frame++) {
          final wallMs = (frame * 1000 / 60).round();
          final mediaMs = (wallMs * speed).round();
          clock.onTick(Duration(milliseconds: wallMs));
          clock.onExternalPosition(mediaMs, playing: true);
          maxError = math.max(maxError,
              (clock.currentPositionMs(playing: true) - mediaMs).abs());
        }
        expect(maxError, 0);
      });
    }

    test('1.5× for 30 minutes with sparse updates, pause and seeks', () {
      final clock = DanmuClockInterpolator(playSpeed: 1.5)..onTickerStarted(0);
      var maxError = 0;
      for (var frame = 1; frame <= 30 * 60 * 60; frame++) {
        final wallMs = (frame * 1000 / 60).round();
        final mediaMs = (wallMs * 1.5).round();
        clock.onTick(Duration(milliseconds: wallMs));
        if (frame % 5 == 0) clock.onExternalPosition(mediaMs, playing: true);
        maxError = math.max(
            maxError, (clock.currentPositionMs(playing: true) - mediaMs).abs());
      }
      debugPrint('Maximum error in 30 min at 1.5× was $maxError ms');
      expect(maxError, lessThanOrEqualTo(1));
      expect(clock.currentPositionMs(playing: true), 2700000);
      clock.onExternalPosition(20000, playing: true);
      expect(clock.currentPositionMs(playing: true), 20000);
      clock.onExternalPosition(900000, playing: true);
      expect(clock.currentPositionMs(playing: true), 900000);
      clock.onTick(const Duration(minutes: 31));
      expect(clock.currentPositionMs(playing: false), 900000);
      clock.onTickerStarted(900000);
      clock.onTick(const Duration(milliseconds: 100));
      expect(clock.currentPositionMs(playing: true), 900150);
    });

    test('a stale report never renews extrapolation on speed changes', () {
      final clock = DanmuClockInterpolator(playSpeed: 1.5)
        ..onTickerStarted(1000);
      for (var i = 1; i <= 30; i++) {
        clock.onTick(Duration(milliseconds: i * 100));
        clock.onExternalPosition(1000, playing: true);
        clock.setPlaySpeed(i.isOdd ? 2 : 1.5, playing: true);
      }
      expect(clock.currentPositionMs(playing: true), 1850);
      clock.onExternalPosition(1010, playing: true);
      final floor = clock.currentPositionMs(playing: true);
      clock.onTick(const Duration(milliseconds: 3100));
      expect(clock.currentPositionMs(playing: true), floor);
      clock.onExternalPosition(2100, playing: true);
      expect(clock.currentPositionMs(playing: true), 2100);
    });
  });

  for (final action in ['hide', 'disable', 'new episode', 'seek']) {
    testWidgets('$action resets the clock before the 434 ms cue',
        (tester) async {
      final position = ValueNotifier(0);
      final provider =
          WindowsDanmuProvider(job: (_, __) => const Stream.empty());
      final cache = DanmuSegmentCache(provider: provider, seekDebounceMs: 0)
        ..bindPreloadedItems([_cue], sessionId: '3a');
      addTearDown(() {
        cache.dispose();
        provider.close();
        position.dispose();
      });
      Future<void> show(DanmuSettings settings) =>
          tester.pumpWidget(MaterialApp(
              home: DanmuLayer(
                  settings: settings,
                  playing: true,
                  positionMs: 0,
                  positionListenable: position,
                  playSpeed: 1.5,
                  segmentCache: cache)));
      await show(_enabled);
      await tester.pump();
      switch (action) {
        case 'hide':
          await show(_hidden);
        case 'disable':
          await show(const DanmuSettings());
        case 'new episode':
          await cache.bindSession('');
        case 'seek':
          position.value = 30000;
      }
      await tester.pump(const Duration(seconds: 2));
      switch (action) {
        case 'hide':
        case 'disable':
          await show(_enabled.copyWith(showBottom: false, showTop: false));
        case 'new episode':
          cache.bindPreloadedItems([_cue], sessionId: '3b');
        case 'seek':
          position.value = 0;
          cache.onSeekChanged(0);
      }
      await tester.pump();
      expect(_painter(tester).layoutEngine.activeEntries, isEmpty);
      expect(_painter(tester).resolveRawPositionMs(), 0);
      position.value = 450;
      await tester.pump();
      expect(_painter(tester).layoutEngine.activeEntries.single.item.id, '3a');
      await tester.pumpWidget(const SizedBox());
    }, variant: TargetPlatformVariant.only(TargetPlatform.windows));
  }
}
