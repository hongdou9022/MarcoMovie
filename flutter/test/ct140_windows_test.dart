import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_library.dart';
import 'package:marco_movie/core/windows_routes.dart';

import 'ct52_library_test.dart' show profile, h;

// UUID.nameUUIDFromBytes("sample\n20261225\n0") on Android.
const legacy = 'local-e475560e-0b70-3d25-ab16-c18e2c8bc27c';

WindowsLibrary fixture(
    {String episode = legacy,
    int position = 33001,
    void Function(Json)? save}) {
  final lib = WindowsLibrary(profile(), (d) async {
    save?.call(jsonDecode(jsonEncode(d)));
  }, () {})
    ..cursor = 9;
  void row(String kind, String key, Json value) {
    lib.rows['$kind:$key'] = {
      'kind': kind,
      'key': key,
      'revision': 9,
      'value': value
    };
  }

  final base = {'mediaId': 'm', 'editionId': 'main', 'episodeId': episode};
  row('media', 'm', {'mediaId': 'm', 'title': '合成剧'});
  row('source', 's', {
    'sourceId': 's',
    'mediaId': 'm',
    'editionId': 'main',
    'lineId': 'movie',
    'vodId': 'sample'
  });
  row('history', 'm', {...base, 'lineId': 'movie', 'watchedAt': 1});
  row('progress', 'p', {
    ...base,
    'progressId': 'p',
    'positionMs': position,
    'durationMs': 300000
  });
  lib.project();
  return lib;
}

void main() {
  test(
      'CT140 offline date and old Android identity resolve by VOD, exact real label and index',
      () {
    final lib = fixture();
    final card = lib.history.single;
    expect(windowsEpisode(card), legacy);
    expect(WindowsEpisodes.caption(card.episode), isNot(contains('local-')));
    expect(WindowsEpisodes.caption('d20261225'), '20261225');
    const ep = CmsEpisode(name: '20261225', url: 'x');
    const line = CmsLine(name: '主线', episodes: [ep]);
    expect(WindowsEpisodes.resume([line], card, 0), (0, 0));
    expect(
        WindowsEpisodes.resume([line], h(1, vod: 'other', episode: legacy), 0),
        isNull);
    for (final episodes in const [
      [CmsEpisode(name: '20261225', url: 'x', nameIsGenerated: true)],
      [CmsEpisode(name: '20261224', url: 'y'), ep],
      [CmsEpisode(name: '20261225加更', url: 'x')],
    ]) {
      expect(
          WindowsEpisodes.resume(
              [CmsLine(name: '主线', episodes: episodes)], card, 0),
          isNull);
    }
  });
  test(
      'CT140 a normal resume in the same displayed second is not another write or takeover',
      () async {
    final drift = fixture();
    await drift.record(h(33235, episode: '20261225', duration: 300056),
        event: true, playback: WindowsPlaybackStart(drift, 33001));
    expect(drift.pending, isEmpty);
    for (final id in [legacy, 'd20261225', 'ep-3']) {
      final lib = fixture(episode: id);
      final label = id == 'ep-3' ? '第03集' : '20261225';
      for (final ms in [33001, 33000, 33999]) {
        await lib.record(h(ms, episode: label),
            event: true, playback: WindowsPlaybackStart(lib, 33001));
        expect(lib.pending, isEmpty, reason: '$id $ms');
        expect(lib.history.single.position, 33001);
      }
    }
  });
  test(
      'CT140 cold restore reconciles an already applied local pending conflict without contacting website',
      () async {
    Json saved = {};
    final lib = fixture(position: 12000, save: (s) => saved = s);
    await lib.record(h(33001, episode: '20261225'), event: true);
    lib.pending.values.single['conflict'] = '网站记录已更新';
    lib.rows['progress:p']!['value']['positionMs'] = 33001;
    await lib.persist();
    final next = WindowsLibrary(profile(), (d) async {}, () {})..restore(saved);
    expect(next.conflicts, isEmpty);
    expect(next.samples, isEmpty);
    expect(next.episodeCaption(legacy), '20261225');
    expect(next.history.single.position, 33001);
    expect(next.disputed(next.history.single), isFalse);
    await next.record(h(36000, episode: '20261225'), event: true);
    expect(next.pending, hasLength(1));
  });
  test(
      'CT140 seek, deliberate rewind, duration, version and other episode remain reviewable',
      () async {
    for (final i in List.generate(6, (i) => i)) {
      final lib = fixture();
      final sample = h(i == 0 || i == 1 ? 33000 : 33001,
          episode: i == 2 ? '20261224' : '20261225',
          duration: i == 3 ? 120000 : 300000);
      if (i == 4) lib.rows['history:m']!['value']['editionId'] = 'bonus';
      if (i == 5) lib.rows['progress:p']!['value']['positionMs'] = 33002;
      await lib.record(sample,
          event: true,
          playback: i == 1
              ? null
              : (WindowsPlaybackStart(lib, i == 5 ? 33999 : 33001)
                ..userSeek = i == 0));
      lib.pending.values.single['conflict'] = '网站记录已更新';
      lib.project();
      expect(lib.conflicts, hasLength(1), reason: 'case $i');
      expect(lib.disputed(lib.history.first), true);
    }
  });
}
