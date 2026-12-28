import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/source_playback.dart';
import 'package:marco_movie/core/web_media_resolver.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_routes.dart';
import 'package:marco_movie/core/work_aggregation.dart';

CmsLine line(String name, List<String> items) => CmsLine(name: name, episodes: [
      for (final s in items)
        CmsEpisode(name: s, url: 'https://video.invalid/$s')
    ]);
void main() {
  test('CT117 playback follows refresh order, refuses ambiguous or missing episodes', () {
    final active = line('A', ['第3集']).episodes.single;
    final other = line('B', ['第1集','第3集','第2集']).episodes;
    expect(WindowsEpisodes.playingIndex([active,...other], active), 0);
    expect(WindowsEpisodes.playingIndex(other, active), 1);
    expect(WindowsEpisodes.playingIndex([...other,...other], active), isNull);
    expect(WindowsEpisodes.playingIndex([active,active], active), isNull);
    expect(WindowsEpisodes.playingIndex([other.first,other.last], active), isNull);
    expect(WindowsEpisodes.playingIndex([
      CmsEpisode(name: active.name, url: 'https://other.invalid'),
      CmsEpisode(name: '重命名', url: active.url),
    ], active), isNull);
  });
  test('CT108 edition matching is evaluated once per participating video', () {
    const site = CmsSite(key:'fixture', name:'fixture', type:1, api:'https://fixture.invalid');
    final entries = List.generate(80, (i) => (site, CmsVideo(id:'v$i',title:'同名片')));
    var calls = 0;
    WorkAggregation.aggregateSearchResults(results: entries, editionOf: (v) {
      calls++;
      return 'cut';
    });
    expect(calls, entries.length);
  });
  test('CT77 invalid protocol and markup never become labels or parser inputs',
      () async {
    const original = CmsEpisode(name: '第5集', url: 'https://tv.invalid/id');
    const site = CmsSite(
        key: 'site',
        name: '测试',
        type: 1,
        api: 'https://tv.invalid',
        playUrl: 'https://parser.invalid/');
    const good = 'https://tv.invalid/movie?target=xgplay:fixture';
    Future<CmsEpisode> decode(Object value) => SourcePlayback.decode(
        {'url': value}, original,
        localUrl: (s) async => throw StateError('unexpected local resolution'));
    for (final pair in const {
      ' TVBOX-XG:fixture': '专用播放协议',
      'xgplay:fixture': '专用播放协议',
      'ftp://tv.invalid/fixture': 'FTP',
      '<!doctype HTML>fixture': '网页',
      '<xml>fixture</xml>': '标记数据',
    }.entries) {
      final ep = CmsEpisode(name: '正片', url: pair.key);
      final reason = WebMediaResolver.episodeUnavailableReason(ep, site: site);
      expect(reason, contains(pair.value));
      expect(reason, isNot(contains('fixture')));
      final exception = throwsA(isA<FormatException>()
          .having((e) => e.message, 'public message', reason));
      await expectLater(
          CmsClient().resolveEpisodeForPlayback(site, ep), exception);
      await expectLater(
          decode([
            {'url': pair.key}
          ]),
          exception);
      final playable = await decode([pair.key, good]);
      expect(playable.url, good);
      expect(playable.variants.single.name, isNot(contains('fixture')));
      final alternating = await decode(['坏', pair.key, '原画', good]);
      expect(alternating.variants.single.name, '原画');
    }
    expect(
        SourcePlayback.windowsMediaIssue(
            'https://tv.invalid/watch?next=tvbox-xg:abc'),
        isNull);
  }, skip: !Platform.isWindows);

  test('CT86 a reused ID or variant cannot inherit a main episode', () {
    const film = CmsVideo(id: 'vod', title: '寻星 第二季', year: '2024');
    const collection = CmsVideo(id: 'vod', title: '寻星');
    expect(WindowsEpisodes.sameVideo(film, collection), false);
    expect(WindowsEpisodes.sameVideo(film, collection, mapped: true), true);
    for (final other in const [
      CmsVideo(id: 'vod', title: '另一部 第二季'),
      CmsVideo(id: 'vod', title: '寻星 第一季'),
      CmsVideo(id: 'vod', title: '寻星 第二季', year: '2012'),
      CmsVideo(id: 'vod', title: '寻星 第二季', tag: '导演版'),
      CmsVideo(id: 'vod', title: '寻星 第二季', remarks: '番外篇'),
    ]) {
      expect(WindowsEpisodes.sameVideo(film, other, mapped: true), false);
    }
    const h = WatchHistoryEntry(
        site: 'ct@owner@ct_a', id: 'vod', title: '寻星 第二季', episode: '第5集');
    final lines = [
      for (final name in ['特别篇', '第一季', '导演版', "Director's Cut", '第二季 4K'])
        line(name, ['EP05'])
    ];
    expect(WindowsEpisodes.resume(lines, h, 0), (4, 0));
    expect(WindowsEpisodes.resume(lines, h, 1, manual: true), isNull);
    final grouped = WorkAggregation.aggregateSearchResults(results: [
      for (final variant in ['4K', '蓝光', '导演版', "Director's Cut", '特别篇', '番外篇'])
        (
          CmsSite(
              key: variant, name: variant, type: 1, api: 'https://a.invalid'),
          CmsVideo(id: 'vod', title: '寻星', tag: variant)
        )
    ], editionOf: WindowsEpisodes.videoEdition);
    expect(grouped, hasLength(4));
  });

  test(
      'resume never borrows the ordinal of a missing, partial or ambiguous episode',
      () {
    const h = WatchHistoryEntry(
        site: 'ct@owner@ct_a',
        id: 'vod',
        title: '片名',
        episode: '第03集',
        index: 2,
        line: 'A',
        position: 90000);
    final a = line('A', ['第01集', '第02集', '第04集']);
    final b = line('B', ['第03集 上', '第03集 下', 'S02E03']);
    final c = line('C', ['S01E03', '第04集']);
    expect(WindowsEpisodes.resume([a, b], h, 0), isNull);
    expect(WindowsEpisodes.resume([a, b, c], h, 0), (2, 0));
    expect(WindowsEpisodes.resume([a, b, c], h, 1, manual: true), isNull);
    expect(WindowsEpisodes.find(line('D', ['EP03', '第03集']), '第03集'), isNull);
    expect(
        WindowsEpisodes.find(
            const CmsLine(name: 'E', episodes: [
              CmsEpisode(name: '第03集', url: 'x', nameIsGenerated: true)
            ]),
            '第03集'),
        isNull);
  });
  test(
      'score respects network, failures, success recovery, sample caps and reset',
      () async {
    final routes = WindowsRoutes()..network = 'wifi';
    final lines = [
      line('A', ['EP01']),
      line('B', ['EP01'])
    ];
    const site = 'ct@owner@ct_movie';
    List<int> rank() => routes.rank(site, 'film', lines, [0, 1]);
    expect(rank(), [0, 1]);
    void sample(int i, int frame, int height, {bool fail = false}) =>
        routes.observe('wifi', site,
            line: lines[i],
            vod: 'film',
            episode: 'EP01',
            frame: frame,
            height: height,
            failure: fail);
    sample(0, 8000, 480);
    sample(1, 1300, 1080);
    expect(rank(), [1, 0]);
    sample(1, 0, 0, fail: true);
    sample(1, 0, 0, fail: true);
    expect(rank(), [0, 1]);
    sample(1, 200, 2160);
    sample(1, 300, 2160);
    expect(rank(), [1, 0]);
    for (var i = 0; i < 24; i++) {
      routes.observe('wifi', site, search: i);
    }
    expect(routes.visible.where((s) => s.containsKey('search')), hasLength(8));
    routes.network = 'ethernet';
    sample(1, 1000, 720);
    expect(routes.visible, isEmpty);
    expect(rank(), [0, 1]);
    routes.network = 'wifi';
    await routes.reset(site);
    expect(routes.visible, isEmpty);
  });
}
