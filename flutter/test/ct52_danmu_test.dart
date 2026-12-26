import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/danmu/dandanplay_provider.dart';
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
}
