import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/danmu/dandanplay_provider.dart';
import 'package:marco_movie/core/danmu/block_filter.dart';
import 'package:marco_movie/core/danmu/segment_cache.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/ui/danmu/danmu_layer.dart';

DanmuItem item(int t, [int mode = 1]) => DanmuItem(
    id: '$mode:$t', timeMs: t, mode: mode, rgbColor: 0xffffff, text: '测试');

void main() {
  test(
      'Windows keeps the end of a dense reversed native window and slow comments across a boundary',
      () {
    final list = [for (int i = 29990; i >= 0; i -= 10) item(i)];
    final cut = DandanplayProvider.sortDedupAndCap(list, 1500);
    expect(cut, hasLength(1500));
    expect(cut.last.timeMs, 29990);
    final provider = DandanplayProvider(multilineServerUrls: '');
    final cache = DanmuSegmentCache(provider: provider);
    addTearDown(() {
      cache.dispose();
      provider.close();
    });
    cache.bindPreloadedItems(list, sessionId: 'test', initialPositionMs: 29999);
    expect(cache.snapshotForPosition(29999).last.timeMs, 29990);
    cache.onPlaybackTick(30005, playing: true);
    expect(cache.snapshotForPosition(44000).last.timeMs, 29990);
    cache.setTimeOffsetMs(-15000);
    expect(cache.snapshotForPosition(44999).last.timeMs, 29990);
  }, skip: !Platform.isWindows);

  test(
      'Windows rejects conflicting explicit years without treating a numeric title as its year',
      () {
    expect(DandanplayProvider.yearMatches('2026', '合成剧 (2024)'), isFalse);
    expect(DandanplayProvider.yearMatches('2026', '合成剧【2026】'), isTrue);
    expect(DandanplayProvider.yearMatches('2026', '1921'), isTrue);
  });

  test(
      'mixed top, bottom and scrolling comments respect physical rows on resize',
      () {
    final layout = DanmuLayoutEngine(avoidMixedOverlap: true);
    for (final width in [1400.0, 800.0]) {
      layout.step(
          effectiveMs: 100,
          candidates: [item(0, 5), item(1), item(2, 4), item(3)],
          viewWidth: width,
          viewHeight: 140,
          fontSize: 20,
          topInset: 0,
          bottomSafeInset: 44,
          area: 1,
          rowCap: 8,
          maxOnScreenItems: 80,
          scrollDurationMs: 7600,
          showScroll: true,
          showTop: true,
          showBottom: true,
          measureWidth: (_) => 70);
      final entries = layout.activeEntries..sort((a, b) => a.y.compareTo(b.y));
      expect(entries, hasLength(3));
      for (int i = 1; i < entries.length; i++) {
        expect(entries[i].y - entries[i - 1].y, greaterThanOrEqualTo(28));
      }
    }
  });

  test('blocking a pin or scroll immediately releases its only row', () {
    for (final mode in [1, 4, 5]) {
      final engine = DanmuLayoutEngine(avoidMixedOverlap: true);
      void show(DanmuItem item) => engine.step(
          effectiveMs: item.timeMs,
          candidates: [item],
          viewWidth: 720,
          viewHeight: 80,
          fontSize: 21,
          topInset: 0,
          bottomSafeInset: 44,
          area: 1,
          rowCap: 8,
          maxOnScreenItems: 120,
          scrollDurationMs: 6000,
          showScroll: true,
          showTop: true,
          showBottom: true,
          measureWidth: (_) => 120);
      show(item(50, mode));
      expect(engine.activeCount, 1);
      engine.purgeBlocked(DanmuBlockFilter.compile(['测试']));
      expect(engine.activeCount, 0);
      show(const DanmuItem(
          id: 'free', timeMs: 51, mode: 5, rgbColor: 0xffffff, text: '正常'));
      expect(engine.activeEntries.single.item.id, 'free');
    }
  });

  for (final mode in [4, 5]) {
    test(
        'CT100 mode $mode waits on painted scrolls, respects lifetime and rebuilds after seek',
        () {
      final engine = DanmuLayoutEngine(avoidMixedOverlap: true);
      final scrolls = [for (int i = 0; i < 10; i++) item(28340 + i * 80)];
      final pin = item(29980, mode);
      void step(int time,
          {double height = 350,
          double area = 1,
          int cap = 120,
          bool enable = true}) {
        engine.step(
            effectiveMs: time,
            candidates: [...scrolls, pin],
            viewWidth: 720,
            viewHeight: height,
            fontSize: 21,
            topInset: 0,
            bottomSafeInset: 44,
            area: area,
            rowCap: 14,
            maxOnScreenItems: cap,
            scrollDurationMs: 6000,
            showScroll: true,
            showTop: enable,
            showBottom: enable,
            measureWidth: (_) => 120);
      }

      step(29500);
      final original =
          engine.activeEntries.map((e) => (e.item.id, e.lane)).toList();
      expect(original, hasLength(10));
      step(29980);
      expect(engine.activeCount, 10);
      step(32368);
      expect(engine.activeCount, 10);
      step(32369);
      expect(engine.activeCount, 11);
      expect(engine.activeEntries.take(10).map((e) => (e.item.id, e.lane)),
          original);
      expect(engine.activeEntries.last.item.id, pin.id);
      expect(engine.activeEntries.first.x + 120 + 24,
          lessThanOrEqualTo(engine.activeEntries.last.x));
      step(32360);
      expect(engine.activeCount, 10);
      step(33980);
      expect(engine.activeEntries.any((e) => e.item.id == pin.id), false);
      step(31000);
      expect(engine.activeCount, 10);
      expect(engine.activeEntries.last.item.id, pin.id);
      step(31000, height: 110, area: 0.25);
      expect(engine.activeCount, 0);
      step(31000, height: 80);
      expect(engine.activeCount, 1);
      step(31000, height: 350, cap: 10);
      expect(engine.activeEntries.any((e) => e.item.id == pin.id), false);
      engine.reset();
      step(29500);
      step(29980);
      step(31000, enable: false);
      step(32500, enable: false);
      expect(engine.activeCount, 10);
    });
  }
}
