// SPDX-License-Identifier: GPL-3.0-only
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/danmu/segment_cache.dart';
import 'package:marco_movie/ui/danmu/danmu_layer.dart';
import 'package:marco_movie/core/danmu/danmu_prefs.dart';
import 'package:marco_movie/core/danmu/windows_danmu_provider.dart';
import 'package:marco_movie/core/danmu/windows_danmu_worker.dart';

void main() {
  const live = bool.fromEnvironment('CT124_PUBLIC_PROBE');
  const runtime = 'build/windows/x64/runner/Release/data/node';
  final bundled = Directory(runtime).absolute.path;
  group('CT124 packaged Windows Node runtime', () {
    test('boots the pinned JS VM and rejects non-catalog addresses', () async {
      final result = await WindowsDanmuWorker(runtime: bundled).run({
        'method': 'window',
        'index': 0,
        'url': 'file:///example',
      }, DanmuCancelToken()).single;
      expect(result['done']['failed'], isTrue);
      expect(result['done']['pauses'], isEmpty);
    }, skip: !File('$runtime/node.exe').existsSync() && !live);
    if (live) {
      for (final sample in [
        ('后会友期', '20261022', '2026'),
        ('后会友期', '20261022第2期', '2026'),
        ('后会友期', '20261029 第3期上', '2026'),
        ('后会友期', '20261029 第3期下', '2026'),
        ('嫁金钗', '第1集', '2026'),
        ('三体', '第1集', '2023'),
        ('法医秦明', '第1集', '2016'),
      ]) {
        test('public sample ${sample.$1} ${sample.$2}', () async {
          final worker = WindowsDanmuWorker(runtime: bundled);
          final provider = WindowsDanmuProvider(job: worker.run);
          addTearDown(provider.close);
          final timer = Stopwatch()..start();
          final selected = await provider.select(
            DanmuMatchQuery(
                title: sample.$1,
                episodeTitle: sample.$2,
                year: sample.$3,
                episodeIndex: 1,
                hints: sample.$2 == '20261022'
                    ? const ['20261022第1期', '20261029第3期上']
                    : const []),
            const DanmuSettings(enabled: true),
            () => 0,
          );
          expect(selected, isNotNull);
          if (sample.$1 == '后会友期') {
            final expected =
                sample.$2 == '20261022' ? '第1期' : sample.$2.split('第').last;
            expect(selected!.episodeTitle, contains(expected));
          }
          final session = await provider.openSession(selected!.boundEpisodeId);
          final first = await provider.fetchWindow(session, 0);
          final elapsed = timer.elapsedMilliseconds;
          final second = await provider.fetchWindow(session, 1);
          expect(first.every((v) => v.timeMs >= 0 && v.timeMs < 30000), isTrue);
          expect(second.every((v) => v.timeMs >= 30000 && v.timeMs < 60000),
              isTrue);
          expect(first, isNotEmpty);
          expect(await provider.fetchWindow(session, 0), orderedEquals(first));
          final cache =
              DanmuSegmentCache(provider: provider, seekDebounceMs: 0);
          addTearDown(cache.dispose);
          await cache.bindSession(selected.boundEpisodeId);
          final layout = DanmuLayoutEngine(avoidMixedOverlap: true);
          final counts = <int>[];
          for (final start in [0, 18800, 29300, 37000, 59300, 61500, 18800]) {
            cache.onSeekChanged(start);
            await cache.waitUntilIdle(timeout: const Duration(seconds: 12));
            layout.reset();
            final visible = <String>{};
            for (var now = start; now < start + 1700; now += 40) {
              cache.onPlaybackTick(now, playing: true);
              layout.step(
                  effectiveMs: now,
                  candidates: cache.snapshotForPosition(now),
                  viewWidth: 1280,
                  viewHeight: 720,
                  fontSize: 14,
                  topInset: 8,
                  bottomSafeInset: 48,
                  area: 1,
                  rowCap: 14,
                  maxOnScreenItems: 100,
                  scrollDurationMs:
                      DanmuLayoutEngine.computeScrollDurationMs(1),
                  showScroll: true,
                  showTop: true,
                  showBottom: true,
                  measureWidth: (v) => v.text.runes.length * 14.0);
              visible.addAll(layout.activeIterable.map((e) => e.item.id));
            }
            counts.add(visible.length);
          }
          expect(counts.every((n) => n > 0), isTrue, reason: '$counts');
          // Only public labels and counts. Never print cookies or URLs.
          // ignore: avoid_print
          print(
              '${sample.$1} ${selected.sourceOrigin} ${selected.episodeTitle} '
              'first=${first.length} second=${second.length} elapsed=${elapsed}ms visible=$counts');
        }, timeout: const Timeout(Duration(seconds: 50)));
      }
    }
  }, skip: !Platform.isWindows);
}
