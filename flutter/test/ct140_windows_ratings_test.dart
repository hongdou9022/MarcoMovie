import 'dart:async';
import 'dart:io';
import 'dart:convert';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/cms_parser.dart';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/ui/player/desktop_player_hud.dart';
import 'package:marco_movie/ui/windows/windows_score_badges.dart';

import 'ct52_library_test.dart' show profile;
import 'test_storage_helper.dart';

const movie = CmsVideo(id: 'film', title: '盗梦空间', year: '2010', tag: '电影');
const settings = {
  'schemaVersion': 1,
  'revision': 1,
  'tmdb': {
    'mode': 'enabled',
    'apiKey': 'Bearer eyJsynthetic.header.fixture',
    'language': 'zh-CN'
  },
  'mdblist': {'mode': 'enabled', 'apiKey': 'mock-mdb'},
  'ratings': {
    'managed': true,
    'tmdb': true,
    'mdblist': true,
    'rotten': true,
    'douban': true
  },
};
const choice = {'id': 27205, 'title': '盗梦空间', 'release_date': '2010-07-15'};
const search = {
  'results': [
    choice,
    {'id': 1, 'title': '盗梦空间', 'release_date': '2011-01-01'},
    {'id': 2, 'title': '盗梦空间续集', 'release_date': '2010-01-01'}
  ]
};

Widget player(Widget scores, bool embedded) {
  void noop() {}
  return MaterialApp(
      home: Scaffold(
          body: DesktopPlayerHud(
    embedded: embedded,
    ratings: scores,
    title: movie.title,
    playing: true,
    isLive: false,
    normalSpeed: 1,
    moreControlsOpen: false,
    sleepTimerActive: false,
    sleepTimerLabel: '',
    topHeader: Text(movie.title),
    progressBar: const SizedBox(),
    transportButtons: const SizedBox(),
    moreToolsDock: const SizedBox(),
    onExit: noop,
    onPlayPause: noop,
    onVolumeTap: noop,
    onEpisodesTap: noop,
    onSpeedTap: noop,
    onSubtitlesTap: noop,
    onSleepTimerTap: noop,
    onToggleMore: noop,
    onToggleExpand: noop,
  )));
}

const filmRow = {
  'vod_id': 'site-film',
  'type_name': '电影',
  'vod_class': '动作,科幻',
  'vod_en': 'Inception',
  'vod_name': '盗梦空间',
  'vod_year': '2010'
};
const match = {
  'type': 'movie',
  'title': 'Inception',
  'year': 2010,
  'ids': {'tmdbid': 27205, 'imdbid': 'tt1375666'}
};
const score = {
  'type': 'movie',
  'year': 2010,
  'ids': {'tmdb': 27205},
  'score': 86,
  'ratings': [
    {'source': 'tomatoes', 'value': 86, 'score': 86},
    {'source': 'tmdb', 'value': 83},
  ]
};
final noTmdb = {
  ...settings,
  'tmdb': {'mode': 'disabled'}
};
CmsVideo parse(Map fields) => CmsParser.parseListing(jsonEncode({
      'list': [
        {...filmRow, ...fields}
      ]
    })).videos.single;

void main() {
  test('CT140 typed IMDb ID avoids search if only MDBList is configured',
      () async {
    final paths = <String>[];
    final p = profile()
      ..applyMedia(noTmdb, read: (uri, _) async {
        paths.add(uri.path);
        return {
          ...score,
          'ids': {'imdb': 'tt1375666'}
        };
      });
    final value = await p.scores!.forVideo(parse({'vod_imdb_id': 'tt1375666'}));
    expect(value, {'MDBList': '86%', '烂番茄': '86%'});
    expect(paths, ['/imdb/movie/tt1375666']);
  }, skip: !Platform.isWindows);

  testWidgets(
      'CT140 CMS detail through direct playback: TMDB unreachable, MDBList second exact title works once',
      (tester) async {
    final store = await initTestStorage();
    final p = profile();
    store.useWindowsCatalog(p);
    final site = p.config.sites.single;
    final cms = CmsClient(
        client: MockClient((r) async => http.Response.bytes(
            utf8.encode(jsonEncode({
              'list': [
                {
                  ...filmRow,
                  'vod_play_from': 'fixture',
                  'vod_play_url': r'正片$https://fixture.invalid/1.mp4'
                }
              ]
            })),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'})));
    final detail = await tester.runAsync(() =>
        cms.fetchDetail(site, const CmsVideo(id: 'site-film', title: '盗梦空间')));
    expect(detail!.windowsRatingHint?.alias, 'Inception');
    final calls = <(String, String?)>[];
    p.applyMedia(settings, read: (url, headers) async {
      calls.add((url.path, url.queryParameters['query']));
      if (url.host == 'api.themoviedb.org') {
        throw const SocketException('offline');
      }
      if (headers.isNotEmpty ||
          url.host != 'api.mdblist.com' ||
          url.queryParameters['apikey'] != 'mock-mdb') {
        return {};
      }
      if (url.path == '/tmdb/movie/27205') return score;
      if (url.queryParameters['year'] != '2010') return {};
      if (url.queryParameters['query'] == '盗梦空间') {
        return {'search': [], 'total': 0};
      }
      return {
        'total': 3,
        'search': [
          match,
          {...match, 'title': 'Inception II'},
          {...match, 'title': 'Inception Part 1'}
        ]
      };
    });
    await tester.pumpWidget(player(
        WindowsScoreBadges(storage: store, site: site, video: detail), false));
    await tester.pumpAndSettle();
    expect(find.text('MDBList 86%'), findsOneWidget);
    expect(find.text('烂番茄 86%'), findsOneWidget);
    expect(find.text('TMDB 8.3'), findsNothing);
    await p.scores!.forVideo(detail);
    expect(calls, [
      ('/3/search/movie', '盗梦空间'),
      ('/search/movie', '盗梦空间'),
      ('/search/movie', 'Inception'),
      ('/tmdb/movie/27205', null)
    ]);
    await tester.pumpWidget(const SizedBox.shrink());
    store.useWindowsCatalog(null);
  }, skip: !Platform.isWindows);

  test(
      'CT140 direct site number is preferred to a title and disabled services are not contacted',
      () async {
    final p = profile();
    final reads = <String>[];
    p.applyMedia({
      ...noTmdb,
      'ratings': {'tmdb': false, 'mdblist': false, 'rotten': true}
    }, read: (u, h) async {
      reads.add(u.path);
      return score;
    });
    expect(await p.scores!.forVideo(parse({'vod_tmdb_id': 27205})),
        {'烂番茄': '86%'});
    expect(reads, ['/tmdb/movie/27205']);
  }, skip: !Platform.isWindows);

  test(
      'CT140 no network aliases for pinyin, secret-like fields, URLs, slugs and split editions',
      () async {
    for (final pair in [
      for (final name in [
        'Daomengkongjian',
        'Dao Meng Kong Jian',
        'daomengkongjian',
        'https://private.invalid/',
        'Token Abc',
        'Inception?apikey=mock',
        'Bearer Secret',
        'a_b_c',
        'Inception.mp4'
      ])
        ('盗梦空间', name),
      ('盗梦空间（上）', 'Inception'),
      ('盗梦空间下篇', 'Inception'),
      ('盗梦空间2', 'Inception')
    ]) {
      final calls = <String?>[];
      final p = profile()
        ..applyMedia(noTmdb, read: (url, _) async {
          calls.add(url.queryParameters['query']);
          return {'search': [], 'total': 0};
        });
      expect(
          await p.scores!
              .forVideo(parse({'vod_name': pair.$1, 'vod_en': pair.$2})),
          isEmpty);
      expect(calls, [pair.$1], reason: pair.$2);
    }
  }, skip: !Platform.isWindows);

  test(
      'CT140 no guessing duplicate, truncated, wrong type or year, incomplete and mismatched IDs',
      () async {
    for (final response in [
      {
        'search': [
          match,
          {
            ...match,
            'ids': {'tmdbid': 1}
          }
        ]
      },
      {
        'search': [match],
        'total': 3
      },
      for (final override in [
        {'title': 'Inception Part One'},
        {'type': 'show'},
        {'year': 2011},
        {'ids': {}},
        {
          'ids': {'tmdbid': 1, 'tmdb': 2}
        }
      ])
        {
          'search': [
            {...match, ...override}
          ]
        },
      {
        'search': [match]
      },
    ]) {
      int n = 0;
      final p = profile()
        ..applyMedia(noTmdb, read: (uri, h) async {
          n++;
          if (uri.path.contains('/tmdb/')) {
            return {
              ...score,
              'ids': {'tmdb': 44}
            };
          }
          return uri.queryParameters['query'] == '盗梦空间'
              ? {'search': [], 'total': 0}
              : response;
        });
      expect(await p.scores!.forVideo(parse({})), isEmpty);
      expect(n, lessThanOrEqualTo(3));
    }
  }, skip: !Platform.isWindows);

  testWidgets(
      'CT140 direct Windows player loads three scores after late admin settings without poster identity',
      (tester) async {
    final store = await initTestStorage();
    final p = profile();
    store.useWindowsCatalog(p);
    final widget = WindowsScoreBadges(
        storage: store, site: p.config.sites.single, video: movie);
    await tester.pumpWidget(player(widget, false));
    final calls = <(Uri, Map<String, String>)>[];
    p.applyMedia(settings, read: (uri, headers) async {
      calls.add((uri, headers));
      return switch (uri.path) {
        '/3/search/movie' => search,
        '/3/movie/27205' => {'id': 27205, 'vote_average': 8.372},
        '/tmdb/movie/27205' => {
            'score': 86,
            'ids': {'tmdb': 27205},
            'ratings': [
              {'source': 'tomatoes', 'value': 86, 'score': 86},
              {'source': 'tmdb', 'value': 83}
            ]
          },
        _ => {},
      };
    });
    for (final embedded in [false, true]) {
      await tester.pumpWidget(player(widget, embedded));
      await tester.pumpAndSettle();
      expect(find.text('TMDB 8.4'), findsOneWidget);
      expect(find.text('MDBList 86%'), findsOneWidget);
      expect(find.text('烂番茄 86%'), findsOneWidget);
      expect(tester.takeException(), isNull);
    }
    expect(calls, hasLength(3));
    expect(calls.first.$1.queryParameters['query'], movie.title);
    expect(calls.first.$1.queryParameters['year'], '2010');
    for (final (uri, headers) in calls) {
      if (uri.host == 'api.themoviedb.org') {
        expect(headers['Authorization'], 'Bearer eyJsynthetic.header.fixture');
        expect(uri.queryParameters.containsKey('api_key'), false);
      } else {
        expect(uri.host, 'api.mdblist.com');
        expect(headers, isEmpty);
        expect(uri.queryParameters['apikey'], 'mock-mdb');
      }
    }
    store.useWindowsCatalog(null);
    await tester.pumpAndSettle();
    expect(find.text('TMDB 8.4'), findsNothing);
    await tester.pumpWidget(const SizedBox.shrink());
  }, skip: !Platform.isWindows);

  test('CT140 ambiguous title or disabled sources retain no guessed rating',
      () async {
    final p = profile();
    int reads = 0;
    p.applyMedia(settings, read: (uri, headers) async {
      reads++;
      return {
        'results': [
          choice,
          {...choice, 'id': 278}
        ]
      };
    });
    expect(await p.scores!.forVideo(movie), isEmpty);
    p.applyMedia({
      ...settings,
      'ratings': {'tmdb': false, 'rotten': false, 'mdblist': false}
    }, read: (uri, headers) async {
      reads++;
      return {};
    });
    expect(await p.scores!.forVideo(movie), isEmpty);
    expect(reads, 1);
  });

  testWidgets('CT140 account loss discards late admin results', (tester) async {
    final store = await initTestStorage();
    final p = profile();
    final late = Completer<Map>();
    p.applyMedia(settings,
        read: (uri, headers) async =>
            uri.path.startsWith('/3/search') ? search : await late.future);
    store.useWindowsCatalog(p);
    await tester.pumpWidget(player(
        WindowsScoreBadges(
            storage: store, site: p.config.sites.single, video: movie),
        false));
    await tester.pump();
    store.useWindowsCatalog(null);
    late.complete({'id': 27205, 'vote_average': 8.372, 'score': 86});
    await tester.pumpAndSettle();
    expect(find.text('TMDB 8.4'), findsNothing);
    expect(find.text('MDBList 86%'), findsNothing);
    await tester.pumpWidget(const SizedBox.shrink());
  }, skip: !Platform.isWindows);
}
