import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/ui/detail_screen.dart';
import 'package:marco_movie/ui/windows_appearance.dart';

import 'ct140_windows_test.dart' show fixture;
import 'test_storage_helper.dart';

const _video = CmsVideo(id: 'sample', title: '合成剧', lines: [
  CmsLine(name: '主线', episodes: [
    CmsEpisode(name: '20261225', url: 'https://fixture.invalid/episode')
  ]),
]);

class _Client extends CmsClient {
  bool cached = false;
  int queries = 0;
  @override
  CmsVideo? peekFreshCachedDetail(CmsSite site, CmsVideo video) =>
      cached ? _video : null;
  @override
  Future<(CmsSite, CmsVideo)> playableDetail(
      CmsSite source, CmsVideo item, Iterable<CmsSite> candidates,
      {bool forceRefresh = false}) async {
    queries++;
    return (source, _video);
  }

  @override
  Future<CmsListing> fetchSearch(CmsSite site, String keyword,
          {int page = 1}) async =>
      const CmsListing();
}

void main() {
  testWidgets(
      'CT140 cold and cached direct entry resume the actual dated episode once, without a web sync gate',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 720);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final store = await initTestStorage();
    final library = fixture();
    final site = library.catalog.config.sites.single;
    store.useWindowsCatalog(library.catalog, library: library);
    final client = _Client();
    final appearance = WindowsAppearance(Directory.systemTemp);
    addTearDown(appearance.dispose);
    for (final cached in [false, true, true]) {
      client.cached = cached;
      await tester.pumpWidget(MaterialApp(
          builder: (_, child) =>
              WindowsAppearanceScope(controller: appearance, child: child!),
          home: DetailScreen(
            site: site,
            initialVideo:
                cached ? _video : const CmsVideo(id: 'sample', title: '合成剧'),
            storage: store,
            client: client,
            playOnOpen: true,
            windowsMedia: 'm',
            debugPlayerBuilder: (_, s, v, line, index, ms) => Scaffold(
                body:
                    Text('${s.key}:${v.lines[line].episodes[index].name}@$ms')),
          )));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
      await tester.pump(const Duration(milliseconds: 300));
      expect(tester.takeException(), isNull);
      expect(find.text('${site.key}:20261225@33001'), findsOneWidget);
      expect(client.queries, 1);
      expect(library.pending, isEmpty);
      await tester.pumpWidget(const SizedBox.shrink());
      await tester.pump(const Duration(seconds: 1));
    }
  },
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      skip: !Platform.isWindows);
}
