import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_routes.dart';

CmsLine line(String name, List<String> items) => CmsLine(name: name, episodes: [
      for (final s in items)
        CmsEpisode(name: s, url: 'https://video.invalid/$s')
    ]);
void main() {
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
