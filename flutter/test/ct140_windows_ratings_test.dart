import 'dart:async';
import 'dart:io';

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

void main() {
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
