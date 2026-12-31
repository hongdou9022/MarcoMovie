import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_library.dart';
import 'package:marco_movie/core/windows_playback_fallback.dart';

const original = CmsVideo(id: 'v1', title: '合成综艺', year: '2026');
const saved = WatchHistoryEntry(
    site: 'ct@fixture@ct_native',
    id: 'v1',
    title: '合成综艺',
    episode: '20261225',
    position: 33000,
    duration: 650000,
    updated: 1);

class Client extends CmsClient {
  final calls = <String>[];
  final delay = Completer<CmsListing>();
  String label = '20261225', year = '2026', title = '合成综艺';
  bool generated = false, ambiguous = false;
  @override
  Future<CmsListing> fetchSearch(CmsSite site, String keyword,
      {int page = 1}) async {
    calls.add(site.key);
    if (site.name == '慢') return delay.future;
    if (site.name == '失败') throw const FormatException();
    return CmsListing(videos: [CmsVideo(id: 'v2', title: title, year: year)]);
  }

  @override
  Future<CmsVideo> fetchDetail(CmsSite site, CmsVideo fallback,
      {bool forceRefresh = false}) async {
    final ep = CmsEpisode(
        name: label,
        url: 'https://fixture.invalid/1',
        nameIsGenerated: generated);
    return CmsVideo(id: fallback.id, title: title, year: year, lines: [
      CmsLine(name: '候选', episodes: [
        const CmsEpisode(name: '20261224', url: 'y'),
        ep,
        if (ambiguous) ep
      ])
    ]);
  }
}

void main() {
  late Client client;
  late WindowsPlaybackFallback task;
  late List<CmsSite> sites;
  setUp(() {
    final profile = WindowsCatalog('fixture')
      ..replace(
          jsonEncode({
            'sites': [
              {
                'name': '原生',
                'key': 'ct_native',
                'type': 3,
                'api': 'csp_Ct140Fixture'
              },
              for (final (id, name) in [
                ('slow', '慢'),
                ('fail', '失败'),
                ('fast', '快')
              ])
                {
                  'name': name,
                  'key': 'ct_$id',
                  'type': 1,
                  'api': 'https://$id.invalid/api'
                },
            ]
          }),
          null);
    sites = profile.config.sites;
    client = Client();
    task = WindowsPlaybackFallback(
        WindowsLibrary(profile, (data) async {}, () {}), client);
  });
  tearDown(() {
    if (!client.delay.isCompleted) client.delay.complete(const CmsListing());
    task.cancel();
  });
  test(
      'CT140 unsupported Android-only line switches immediately to verified match and preserves position',
      () async {
    expect(task.accepts(sites.first, original), isTrue);
    expect(task.accepts(sites.last, original), isFalse);
    final found = await task
        .find(sites.first, original, sites, history: saved)
        .timeout(const Duration(seconds: 2));
    expect(found?.site.name, '快');
    expect(found?.bookmark?.episode, saved.episode);
    expect(found?.bookmark?.index, 1);
    expect(found?.bookmark?.position, 33000);
    expect(found?.bookmark?.id, 'v2');
    expect(found?.bookmark?.episodeUrl, isEmpty);
    expect(task.library.pending, isEmpty);
    expect(client.calls, isNot(contains(sites.first.key)));
  });
  test(
      'CT140 wrong date, cut, year, generated, duplicate and incomplete labels do not autoplay',
      () async {
    for (final i in List.generate(7, (i) => i)) {
      final c = Client();
      if (i == 0) c.label = '20261226';
      if (i == 1) c.label = '20261225加更版';
      if (i == 2) c.year = '2025';
      if (i == 3) c.generated = true;
      if (i == 4) c.ambiguous = true;
      if (i == 5) c.title = '合成综艺 沉浸版';
      if (i == 6) c.label = '20261225上';
      final lookup = WindowsPlaybackFallback(task.library, c);
      expect(
          await lookup.find(sites.first, original, [sites.last],
              history: saved),
          isNull,
          reason: 'case $i');
    }
  });
  test('CT140 cancellation and account change invalidate late results',
      () async {
    final pending =
        task.find(sites.first, original, [sites[1]], history: saved);
    task.cancel();
    client.delay.complete(const CmsListing(videos: [original]));
    expect(await pending, isNull);
    task.library.active = false;
    expect(
        await WindowsPlaybackFallback(task.library, client)
            .find(sites.first, original, sites, history: saved),
        isNull);
  });
  test(
      'CT140 no episode evidence opens only the chooser, private locator is never queried',
      () async {
    expect(
        task.accepts(
            sites.first, const CmsVideo(id: 'file:///private', title: '合成综艺')),
        false);
    final found = await task.find(sites.first, original, [sites.last]);
    expect(found?.site, sites.last);
    expect(found?.bookmark, isNull);
  });
}
