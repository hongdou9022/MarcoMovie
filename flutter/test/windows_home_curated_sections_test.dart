import 'dart:convert';
import 'dart:io';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/curated_discovery.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/desktop_horizontal_scroller.dart';
import 'package:marco_movie/ui/detail_screen.dart';
import 'package:marco_movie/ui/windows_appearance.dart';

import 'test_storage_helper.dart';

const _testSite = CmsSite(
  key: 'win_curated_src',
  name: '测试高清源',
  type: 1,
  api: 'https://owned.invalid/api',
);

const _homeVideo = CmsVideo(
  id: 'v1',
  title: '七龙珠超：比鲁斯',
  year: '2026',
  remarks: '更新至11集',
  lines: [
    CmsLine(
      name: '主线路',
      episodes: [
        CmsEpisode(name: '第 1 集', url: 'https://owned.invalid/ep1.mp4'),
      ],
    ),
  ],
);

class _WindowsCuratedTestClient extends CmsClient {
  final bool emptyHome;
  final Map<String, CmsVideo> searchMatches;

  _WindowsCuratedTestClient({
    this.emptyHome = false,
    this.searchMatches = const {},
  });

  @override
  Future<(List<CmsCategory>, CmsListing)> fetchHome(CmsSite site) async {
    return (
      const [CmsCategory(id: '1', name: '电影')],
      CmsListing(videos: emptyHome ? const [] : const [_homeVideo]),
    );
  }

  @override
  Future<CmsListing> fetchSearch(
    CmsSite site,
    String keyword, {
    int page = 1,
  }) async {
    final hit = searchMatches[keyword];
    return CmsListing(videos: hit != null ? [hit] : const []);
  }

  @override
  Future<(CmsSite, CmsVideo)> playableDetail(
    CmsSite source,
    CmsVideo item,
    Iterable<CmsSite> candidates, {
    bool forceRefresh = false,
  }) async {
    return (source, item);
  }
}

Future<StorageService> _prepareWindowsStorage({bool addHistory = true}) async {
  final storage = await initTestStorage();
  await storage.saveConfig(
    jsonEncode({
      'sites': [
        {
          'key': _testSite.key,
          'name': _testSite.name,
          'type': _testSite.type,
          'api': _testSite.api,
          'searchable': 1,
        },
      ],
    }),
  );
  if (addHistory) {
    await storage.upsertWatchHistory(
      const WatchHistoryEntry(
        site: 'win_curated_src',
        id: 'hist_1',
        title: '顶楼第三季',
        poster: '',
        line: '主线路',
        episode: '第 9 集',
        index: 8,
        position: 45000,
        duration: 120000,
        updated: 100,
      ),
      triggerSync: false,
    );
  }
  return storage;
}

Future<void> _mountWindowsShell(
  WidgetTester tester, {
  required StorageService storage,
  required CmsClient client,
  Size size = const Size(1280, 800),
  String presetId = 'obsidian',
}) async {
  await tester.binding.setSurfaceSize(size);
  tester.view.physicalSize = size;
  tester.view.devicePixelRatio = 1.0;
  addTearDown(() async {
    await tester.binding.setSurfaceSize(null);
    tester.view.resetPhysicalSize();
    tester.view.resetDevicePixelRatio();
  });

  final appearance = WindowsAppearance(Directory.systemTemp)
    ..presetId = presetId;
  addTearDown(appearance.dispose);

  await tester.pumpWidget(
    MaterialApp(
      builder: (_, child) =>
          WindowsAppearanceScope(controller: appearance, child: child!),
      home: AdaptiveShell(
        storage: storage,
        client: client,
        onSetPreventCloseForTest: (_) async {},
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  setUp(() {
    CuratedDiscoveryService.resetCacheForTest();
  });

  testWidgets(
    'Windows Home displays all 6 curated topic sections alongside history and source updates in dark and light themes',
    variant: TargetPlatformVariant.only(TargetPlatform.windows),
    (tester) async {
      for (final preset in const ['obsidian', 'paper']) {
        final storage = await _prepareWindowsStorage();
        final client = _WindowsCuratedTestClient();
        await _mountWindowsShell(
          tester,
          storage: storage,
          client: client,
          presetId: preset,
        );

        expect(find.text('最近在看'), findsOneWidget);
        expect(find.text('光影风向标'), findsOneWidget);
        expect(find.text('月度策划'), findsOneWidget);
        expect(find.text('热播剧影榜'), findsOneWidget);
        expect(find.text('灵感片单'), findsOneWidget);
        expect(find.text('影业档案室'), findsOneWidget);
        expect(find.text('口碑典藏馆'), findsOneWidget);
        expect(find.text('为你呈现'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('home-section-disc_widescreen_radar')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('home-section-disc_editorial_picks')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('home-section-disc_hot_stream')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('home-section-disc_mood_capsules')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('home-section-disc_studio_galleries')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('home-section-disc_poster_mosaics')),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);

        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pump();
      }
    },
  );

  testWidgets(
    'Windows Home respects section toggles and custom ordering from 首页与排版 settings',
    variant: TargetPlatformVariant.only(TargetPlatform.windows),
    (tester) async {
      final storage = await _prepareWindowsStorage();
      final client = _WindowsCuratedTestClient();
      await _mountWindowsShell(
        tester,
        storage: storage,
        client: client,
      );

      // Default order: 光影风向标 appears above 热播剧影榜 and 为你呈现
      final radarYBefore = tester
          .getTopLeft(
            find.byKey(const ValueKey('home-section-disc_widescreen_radar')),
          )
          .dy;
      final hotYBefore = tester
          .getTopLeft(
            find.byKey(const ValueKey('home-section-disc_hot_stream')),
          )
          .dy;
      final updatesYBefore = tester
          .getTopLeft(
            find.byKey(const ValueKey('home-section-source_updates')),
          )
          .dy;
      expect(radarYBefore, lessThan(hotYBefore));
      expect(hotYBefore, lessThan(updatesYBefore));

      // Open Settings -> 首页与排版
      await tester.tap(find.byTooltip('设置'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(WinButton, '首页与排版').first);
      await tester.pumpAndSettle();
      expect(find.text('首页板块与排序'), findsOneWidget);

      // Disable 光影风向标 and 片源最新更新 via switches
      final radarSwitch = find.byKey(
        const ValueKey('layout-switch-disc_widescreen_radar'),
      );
      await tester.ensureVisible(radarSwitch);
      await tester.pumpAndSettle();
      await tester.tap(radarSwitch);
      await tester.pumpAndSettle();

      final updatesSwitch = find.byKey(
        const ValueKey('layout-switch-source_updates'),
      );
      await tester.ensureVisible(updatesSwitch);
      await tester.pumpAndSettle();
      await tester.tap(updatesSwitch);
      await tester.pumpAndSettle();

      // Move 热播剧影榜 up one position (above 月度策划)
      final moveHotUp = find.byKey(
        const ValueKey('layout-move-up-disc_hot_stream'),
      );
      await tester.ensureVisible(moveHotUp);
      await tester.pumpAndSettle();
      await tester.tap(moveHotUp);
      await tester.pumpAndSettle();

      // Return to Home and verify visibility & new order
      await tester.tap(find.byKey(const ValueKey('win-nav-home')));
      await tester.pumpAndSettle();

      expect(find.text('光影风向标'), findsNothing);
      expect(find.text('为你呈现'), findsNothing);
      expect(find.text('热播剧影榜'), findsOneWidget);
      expect(find.text('月度策划'), findsOneWidget);

      final hotYAfter = tester
          .getTopLeft(
            find.byKey(const ValueKey('home-section-disc_hot_stream')),
          )
          .dy;
      final editorialYAfter = tester
          .getTopLeft(
            find.byKey(const ValueKey('home-section-disc_editorial_picks')),
          )
          .dy;
      expect(hotYAfter, lessThan(editorialYAfter));
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Windows Home opens curated poster wall and curated video detail cleanly (both matched and unavailable states)',
    variant: TargetPlatformVariant.only(TargetPlatform.windows),
    (tester) async {
      const matchedDune = CmsVideo(
        id: 'matched_dune2',
        title: '沙丘2',
        year: '2024',
        remarks: '4K',
        lines: [
          CmsLine(
            name: '4K主线',
            episodes: [
              CmsEpisode(name: '正片', url: 'https://owned.invalid/dune2.mp4'),
            ],
          ),
        ],
      );
      final storage = await _prepareWindowsStorage(addHistory: false);
      final client = _WindowsCuratedTestClient(
        searchMatches: {'沙丘2': matchedDune},
      );
      await _mountWindowsShell(
        tester,
        storage: storage,
        client: client,
      );

      // 1. Open curated collection wall (影业档案室 -> Disney+)
      final disneyCard = find.byKey(const Key('curated-module-disney'));
      await tester.ensureVisible(disneyCard);
      await tester.pumpAndSettle();
      await tester.tap(disneyCard);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 1600));
      expect(find.byKey(const Key('curated-gravity-wall-page')), findsOneWidget);
      expect(find.text('迪士尼 · 皮克斯'), findsOneWidget);

      // Pop back via Windows 返回 button
      await tester.tap(find.text('返回'));
      await tester.pumpAndSettle();
      expect(find.byKey(const Key('curated-gravity-wall-page')), findsNothing);

      // 2. Tap a curated video that matches user's CMS source ("沙丘2")
      final duneCard = find.byKey(const Key('curated-landscape-curated:tr:1'));
      await tester.ensureVisible(duneCard);
      await tester.pumpAndSettle();
      await tester.tap(duneCard);
      await tester.pumpAndSettle();
      expect(find.byType(DetailScreen), findsOneWidget);
      expect(find.text('立即播放'), findsOneWidget);
      await tester.tap(find.text('返回'));
      await tester.pumpAndSettle();

      // 3. Tap a curated video with NO match in user sources ("奥本海默") -> clear notice
      final oppieCard = find.byKey(const Key('curated-landscape-curated:tr:2'));
      await tester.ensureVisible(oppieCard);
      await tester.pumpAndSettle();
      await tester.tap(oppieCard);
      await tester.pumpAndSettle();
      expect(find.byType(DetailScreen), findsOneWidget);
      expect(find.textContaining('暂未找到《奥本海默》的播放资源'), findsOneWidget);
      expect(find.text('重新匹配'), findsOneWidget);
      expect(find.text('全源换源搜索'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Windows Home still shows curated topic sections when active source returns empty home recommendations',
    variant: TargetPlatformVariant.only(TargetPlatform.windows),
    (tester) async {
      final storage = await _prepareWindowsStorage(addHistory: false);
      final client = _WindowsCuratedTestClient(emptyHome: true);
      await _mountWindowsShell(
        tester,
        storage: storage,
        client: client,
      );

      expect(find.text('光影风向标'), findsOneWidget);
      expect(find.text('月度策划'), findsOneWidget);
      expect(find.text('口碑典藏馆'), findsOneWidget);
      expect(find.text('为你呈现'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'DesktopHorizontalScroller(mapVerticalWheel: false) lets vertical wheel scroll the outer page',
    variant: TargetPlatformVariant.only(TargetPlatform.windows),
    (tester) async {
      final verticalCtrl = ScrollController();
      final horizontalCtrl = ScrollController();
      addTearDown(verticalCtrl.dispose);
      addTearDown(horizontalCtrl.dispose);

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: ListView(
              controller: verticalCtrl,
              children: [
                const SizedBox(height: 180),
                SizedBox(
                  height: 160,
                  child: DesktopHorizontalScroller(
                    controller: horizontalCtrl,
                    mapVerticalWheel: false,
                    child: ListView.builder(
                      controller: horizontalCtrl,
                      scrollDirection: Axis.horizontal,
                      itemCount: 20,
                      itemBuilder: (_, i) => SizedBox(
                        width: 140,
                        child: Center(child: Text('Item $i')),
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 1600),
              ],
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      final shelfCenter = tester.getCenter(find.text('Item 0'));
      final mouse = await tester.createGesture(kind: PointerDeviceKind.mouse);
      addTearDown(mouse.removePointer);
      await mouse.addPointer(location: Offset.zero);
      await mouse.moveTo(shelfCenter);
      await tester.pumpAndSettle();

      // Plain vertical mouse wheel scrolls outer ListView, NOT horizontal shelf.
      await tester.sendEventToBinding(
        PointerScrollEvent(
          position: shelfCenter,
          scrollDelta: const Offset(0, 120),
        ),
      );
      await tester.pumpAndSettle();
      expect(horizontalCtrl.offset, 0.0);
      expect(verticalCtrl.offset, greaterThan(0.0));

      // Re-hover the shelf at its new position and click the right arrow to scroll horizontally.
      await mouse.moveTo(tester.getCenter(find.text('Item 0')));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const ValueKey('desktop_scroll_right_arrow')));
      await tester.pumpAndSettle();
      expect(horizontalCtrl.offset, greaterThan(0.0));
    },
  );
}
