import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/curated_discovery.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/curated_discovery_section.dart';
import 'package:marco_movie/ui/desktop_horizontal_scroller.dart';
import 'package:marco_movie/ui/detail_screen.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:marco_movie/ui/windows_title_bar.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'test_storage_helper.dart';

const _pubVideo = CmsVideo(
  id: 'pub_1',
  title: '公开主推影片',
  year: '2026',
  remarks: '更新至8集',
  lines: [
    CmsLine(
      name: '主线路',
      episodes: [
        CmsEpisode(name: '第 1 集', url: 'https://owned.invalid/pub1.mp4'),
      ],
    ),
  ],
);

const _privVideo = CmsVideo(
  id: 'priv_1',
  title: '仅隐私空间影片',
  year: '2026',
  remarks: 'HD',
  lines: [
    CmsLine(
      name: '隐私线路',
      episodes: [
        CmsEpisode(name: '第 1 集', url: 'https://owned.invalid/priv1.mp4'),
      ],
    ),
  ],
);

class _AdversarialWindowsClient extends CmsClient {
  final bool failSearch;
  final Completer<CmsListing>? slowSearch;

  _AdversarialWindowsClient({
    this.failSearch = false,
    this.slowSearch,
  });

  @override
  Future<(List<CmsCategory>, CmsListing)> fetchHome(CmsSite site) async {
    if (site.isEffectivelyPrivate) {
      return (const <CmsCategory>[], const CmsListing(videos: [_privVideo]));
    }
    return (
      const [CmsCategory(id: '1', name: '电影')],
      const CmsListing(videos: [_pubVideo]),
    );
  }

  @override
  Future<CmsListing> fetchSearch(
    CmsSite site,
    String keyword, {
    int page = 1,
  }) async {
    if (slowSearch != null) {
      return slowSearch!.future;
    }
    if (failSearch) {
      throw const SocketException('simulated network failure');
    }
    return const CmsListing(videos: []);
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

Future<StorageService> _initStorageWithSites({
  Map<String, Object> rawPrefs = const {},
  bool searchable = true,
  bool includePrivateSite = false,
  bool addHistory = true,
}) async {
  SharedPreferences.setMockInitialValues(rawPrefs);
  final storage = await initTestStorage(initialPrefs: rawPrefs);
  if (includePrivateSite) {
    await storage.setPrivacyPassword('1234');
  }
  await storage.saveConfig(
    jsonEncode({
      'sites': [
        {
          'key': 'pub_site',
          'name': '公开测试源',
          'type': 1,
          'api': 'https://owned.invalid/public',
          'searchable': searchable ? 1 : 0,
        },
        if (includePrivateSite)
          {
            'key': 'priv_site',
            'name': '隐私测试源',
            'type': 1,
            'api': 'https://owned.invalid/private',
            'isPrivate': true,
            'searchable': 1,
          },
      ],
    }),
  );
  if (addHistory) {
    await storage.upsertWatchHistory(
      const WatchHistoryEntry(
        site: 'pub_site',
        id: 'hist_pub',
        title: '公开历史剧集',
        poster: '',
        line: '主线路',
        episode: '第 2 集',
        index: 1,
        position: 30000,
        duration: 120000,
        updated: 200,
      ),
      triggerSync: false,
    );
  }
  return storage;
}

Future<WindowsAppearance> _pumpShell(
  WidgetTester tester, {
  required StorageService storage,
  required CmsClient client,
  Size size = const Size(1280, 800),
  String presetId = 'obsidian',
  bool withImmersiveFrame = false,
  TextScaler textScaler = TextScaler.noScaling,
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
      builder: (ctx, child) {
        final content = MediaQuery(
          data: MediaQuery.of(ctx).copyWith(textScaler: textScaler),
          child: withImmersiveFrame
              ? WindowsImmersiveFrame(
                  attachWindowListener: false,
                  child: child!,
                )
              : child!,
        );
        return WindowsAppearanceScope(controller: appearance, child: content);
      },
      home: AdaptiveShell(
        storage: storage,
        client: client,
        onSetPreventCloseForTest: (_) async {},
      ),
    ),
  );
  await tester.pumpAndSettle();
  return appearance;
}

void main() {
  final windowsOnly = TargetPlatformVariant.only(TargetPlatform.windows);

  setUp(() {
    CuratedDiscoveryService.resetCacheForTest();
    WindowsImmersiveFrame.titleBarConfig.value = WindowsTitleBarConfig.standard;
    WindowsImmersiveFrame.scrollProgress.value = 0.0;
  });

  testWidgets(
    'Adversarial 1: poisoned/corrupted/duplicated homeSectionOrder & hiddenHomeSections recover cleanly',
    variant: windowsOnly,
    (tester) async {
      // Malformed JSON strings
      final corruptedStorage = await _initStorageWithSites(
        rawPrefs: {
          StorageService.keyHomeSectionOrder: '{not-valid-json[',
          StorageService.keyHomeSectionHidden: '<<<corrupt>>>',
        },
      );
      expect(
        corruptedStorage.homeSectionOrder,
        StorageService.defaultHomeSectionOrder,
      );
      expect(corruptedStorage.hiddenHomeSections, isEmpty);

      // Poisoned JSON with duplicates, unknown IDs, and missing canonical sections
      final poisonedStorage = await _initStorageWithSites(
        rawPrefs: {
          StorageService.keyHomeSectionOrder: jsonEncode([
            'evil_injected_section',
            StorageService.homeSectionHotStream,
            StorageService.homeSectionHotStream,
            '',
            12345,
          ]),
          StorageService.keyHomeSectionHidden: jsonEncode([
            'nonexistent_id',
          ]),
        },
      );
      final normalized = poisonedStorage.homeSectionOrder;
      expect(normalized.length, StorageService.defaultHomeSectionOrder.length);
      expect(normalized.toSet().length, normalized.length);
      expect(normalized.first, StorageService.homeSectionHotStream);

      await _pumpShell(
        tester,
        storage: poisonedStorage,
        client: _AdversarialWindowsClient(),
      );
      expect(find.text('光影风向标'), findsOneWidget);
      expect(find.text('月度策划'), findsOneWidget);
      expect(find.text('热播剧影榜'), findsOneWidget);
      expect(find.text('灵感片单'), findsOneWidget);
      expect(find.text('影业档案室'), findsOneWidget);
      expect(find.text('口碑典藏馆'), findsOneWidget);
      expect(find.text('为你呈现'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Adversarial 2: all-off recovery card navigates to 首页与排版 and reset restores every section including history on Windows',
    variant: windowsOnly,
    (tester) async {
      final storage = await _initStorageWithSites();
      await storage.setShowHeroBanner(false);
      await storage.setShowContinueWatching(false);
      await storage.setShowCuratedDiscovery(false);
      for (final id in StorageService.defaultHomeSectionOrder) {
        await storage.setHomeSectionEnabled(id, false);
      }

      await _pumpShell(
        tester,
        storage: storage,
        client: _AdversarialWindowsClient(),
      );

      expect(find.text('光影风向标'), findsNothing);
      expect(find.text('为你呈现'), findsNothing);
      expect(find.text('最近在看'), findsNothing);
      expect(find.text('前往设置'), findsOneWidget);

      // Jump directly to Settings -> 首页与排版
      await tester.tap(find.text('前往设置'));
      await tester.pumpAndSettle();
      expect(find.text('首页板块与排序'), findsOneWidget);

      // Re-enabling a single curated switch automatically flips showCuratedDiscovery back on
      final hotSwitch = find.byKey(
        const ValueKey('layout-switch-disc_hot_stream'),
      );
      await tester.ensureVisible(hotSwitch);
      await tester.pumpAndSettle();
      await tester.tap(hotSwitch);
      await tester.pumpAndSettle();
      expect(storage.showCuratedDiscovery, isTrue);
      expect(
        storage.isHomeSectionEnabled(StorageService.homeSectionHotStream),
        isTrue,
      );

      // Tap 恢复默认排序与显示 -> restores Hero, History (Windows default ON), all 6 curated sections & source updates
      final resetTile = find.byKey(
        const ValueKey('layout-home-sections-reset'),
      );
      await tester.ensureVisible(resetTile);
      await tester.pumpAndSettle();
      await tester.tap(resetTile);
      await tester.pumpAndSettle();

      await tester.tap(find.byKey(const ValueKey('win-nav-home')));
      await tester.pumpAndSettle();

      expect(storage.showHeroBanner, isTrue);
      expect(storage.showContinueWatching, isTrue);
      expect(find.text('最近在看'), findsOneWidget);
      expect(find.text('光影风向标'), findsOneWidget);
      expect(find.text('月度策划'), findsOneWidget);
      expect(find.text('热播剧影榜'), findsOneWidget);
      expect(find.text('灵感片单'), findsOneWidget);
      expect(find.text('影业档案室'), findsOneWidget);
      expect(find.text('口碑典藏馆'), findsOneWidget);
      expect(find.text('为你呈现'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Adversarial 3: privacy space completely hides all 6 curated discovery sections & public history, and restores on exit',
    variant: windowsOnly,
    (tester) async {
      final storage = await _initStorageWithSites(includePrivateSite: true);
      await _pumpShell(
        tester,
        storage: storage,
        client: _AdversarialWindowsClient(),
      );

      expect(find.text('光影风向标'), findsOneWidget);
      expect(find.text('最近在看'), findsOneWidget);

      // Unlock privacy space via 5 brand-logo taps + PIN 1234
      for (var i = 0; i < 5; i++) {
        await tester.tap(find.byKey(const ValueKey('home-brand-logo')));
        await tester.pump(const Duration(milliseconds: 80));
      }
      await tester.pumpAndSettle();
      for (final digit in const ['1', '2', '3', '4']) {
        await tester.tap(find.text(digit));
      }
      await tester.pumpAndSettle();

      // Strictly ZERO curated sections or public history may leak into privacy space
      expect(find.text('仅隐私空间影片'), findsWidgets);
      expect(find.text('光影风向标'), findsNothing);
      expect(find.text('月度策划'), findsNothing);
      expect(find.text('热播剧影榜'), findsNothing);
      expect(find.text('灵感片单'), findsNothing);
      expect(find.text('影业档案室'), findsNothing);
      expect(find.text('口碑典藏馆'), findsNothing);
      expect(find.text('最近在看'), findsNothing);

      // Exit privacy space -> all curated sections return cleanly
      await tester.tap(find.text('退出隐私空间'));
      await tester.pumpAndSettle();
      expect(find.text('仅隐私空间影片'), findsNothing);
      expect(find.text('光影风向标'), findsOneWidget);
      expect(find.text('口碑典藏馆'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Adversarial 4: extreme window sizes, 1.5x text scale, live dark/light theme flipping & zero BackdropFilter in curated shelves',
    variant: windowsOnly,
    (tester) async {
      final storage = await _initStorageWithSites();
      final appearance = await _pumpShell(
        tester,
        storage: storage,
        client: _AdversarialWindowsClient(),
        size: const Size(640, 480),
        textScaler: const TextScaler.linear(1.5),
      );

      // Zero BackdropFilter inside CuratedDiscoverySection on Windows Home
      final curatedFilters = find.descendant(
        of: find.byType(CuratedDiscoverySection),
        matching: find.byType(BackdropFilter),
      );
      expect(curatedFilters, findsNothing);

      for (final size in const [
        Size(640, 480),
        Size(720, 520),
        Size(640, 960),
        Size(1280, 800),
        Size(2560, 1440),
      ]) {
        await tester.binding.setSurfaceSize(size);
        tester.view.physicalSize = size;
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull, reason: 'Failed at $size');
      }

      // Live flip across dark & light Windows presets without rebuilding root
      for (final preset in const ['paper', 'obsidian', 'mist', 'midnight']) {
        appearance.presetId = preset;
        // ignore: invalid_use_of_protected_member, invalid_use_of_visible_for_testing_member
        appearance.notifyListeners();
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull, reason: 'Failed preset $preset');
      }
    },
  );

  testWidgets(
    'Adversarial 5: sparse (1-item) and pathological curated data render with zero overflow/range errors across all 6 shelves & wall',
    variant: windowsOnly,
    (tester) async {
      final longTitle =
          '超长剧名测试_${List.filled(18, '星际漫游与深空回响').join()}🎬🔥';
      CuratedDiscoveryService.debugLiveFetcherOverride = (spec) async => [
            CmsVideo(
              id: 'adv:${spec.id}:only',
              title: longTitle,
              poster: '',
              year: '',
              remarks: '',
              doubanScore: null,
            ),
          ];
      addTearDown(CuratedDiscoveryService.resetCacheForTest);
      for (final spec in CuratedDiscoveryService.modules) {
        await CuratedDiscoveryService.fetchModule(spec, forceRefresh: true);
      }

      final storage = await _initStorageWithSites(addHistory: false);
      await _pumpShell(
        tester,
        storage: storage,
        client: _AdversarialWindowsClient(),
        size: const Size(960, 720),
      );

      expect(find.text('光影风向标'), findsOneWidget);
      expect(find.text('月度策划'), findsOneWidget);
      expect(find.text('热播剧影榜'), findsOneWidget);
      expect(find.text('灵感片单'), findsOneWidget);
      expect(find.text('影业档案室'), findsOneWidget);
      expect(find.text('口碑典藏馆'), findsOneWidget);
      expect(tester.takeException(), isNull);

      // Open poster wall for sparse 1-item editorial collection
      final editorialCard = find.byKey(const Key('curated-module-cn_variety'));
      await tester.ensureVisible(editorialCard);
      await tester.pumpAndSettle();
      await tester.tap(editorialCard);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 1600));
      expect(find.byKey(const Key('curated-gravity-wall-page')), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Adversarial 6: curated wall inside WindowsImmersiveFrame fixes light-mode titlebar ink, responds to Escape, and settles mid-animation tap',
    variant: windowsOnly,
    (tester) async {
      final storage = await _initStorageWithSites(addHistory: false);
      await _pumpShell(
        tester,
        storage: storage,
        client: _AdversarialWindowsClient(),
        presetId: 'paper',
        withImmersiveFrame: true,
      );

      // Home over hero starts with lightInkOnTop == true
      expect(WindowsImmersiveFrame.titleBarConfig.value.lightInkOnTop, isTrue);

      // Open Disney studio wall
      final disneyCard = find.byKey(const Key('curated-module-disney'));
      await tester.ensureVisible(disneyCard);
      await tester.pumpAndSettle();
      await tester.tap(disneyCard);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));

      // While wall is open on Light theme, title bar must drop lightInkOnTop so dark caption icons remain readable
      expect(find.byKey(const Key('curated-gravity-wall-page')), findsOneWidget);
      expect(WindowsImmersiveFrame.titleBarConfig.value.lightInkOnTop, isFalse);

      // Tap mid-animation to settle physics entrance immediately without error
      await tester.tapAt(const Offset(400, 350));
      await tester.pump(const Duration(milliseconds: 120));
      expect(tester.takeException(), isNull);

      // Press Escape to pop back to Home and verify title bar config restores
      await tester.sendKeyEvent(LogicalKeyboardKey.escape);
      await tester.pumpAndSettle();
      expect(find.byKey(const Key('curated-gravity-wall-page')), findsNothing);
      expect(WindowsImmersiveFrame.titleBarConfig.value.lightInkOnTop, isTrue);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Adversarial 7: curated detail handles zero searchable sources, network error, and early-pop cancellation without post-dispose errors',
    variant: windowsOnly,
    (tester) async {
      // 7a. Zero searchable sources
      final noSearchStorage = await _initStorageWithSites(
        searchable: false,
        addHistory: false,
      );
      await _pumpShell(
        tester,
        storage: noSearchStorage,
        client: _AdversarialWindowsClient(),
      );
      final duneCard = find.byKey(const Key('curated-landscape-curated:tr:1'));
      await tester.ensureVisible(duneCard);
      await tester.pumpAndSettle();
      await tester.tap(duneCard);
      await tester.pumpAndSettle();
      expect(find.byType(DetailScreen), findsOneWidget);
      expect(find.textContaining('暂未添加可用片源'), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
      await tester.pump();

      // 7b. Source search throws network error -> graceful unavailable card
      final errStorage = await _initStorageWithSites(addHistory: false);
      await _pumpShell(
        tester,
        storage: errStorage,
        client: _AdversarialWindowsClient(failSearch: true),
      );
      await tester.ensureVisible(duneCard);
      await tester.pumpAndSettle();
      await tester.tap(duneCard);
      await tester.pumpAndSettle();
      expect(find.byType(DetailScreen), findsOneWidget);
      expect(find.textContaining('暂未找到《沙丘2》的播放资源'), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
      await tester.pump();

      // 7c. Early pop while slow search is still in-flight -> zero setState-after-dispose errors
      final slowCompleter = Completer<CmsListing>();
      final slowStorage = await _initStorageWithSites(addHistory: false);
      await _pumpShell(
        tester,
        storage: slowStorage,
        client: _AdversarialWindowsClient(slowSearch: slowCompleter),
      );
      await tester.ensureVisible(duneCard);
      await tester.pumpAndSettle();
      await tester.tap(duneCard);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 220));
      expect(find.byType(DetailScreen), findsOneWidget);
      expect(find.text('正在您添加的片源中匹配播放资源…'), findsOneWidget);

      await tester.tap(find.text('返回'));
      await tester.pumpAndSettle();
      expect(find.byType(DetailScreen), findsNothing);

      // Complete the late search AFTER DetailScreen is disposed
      slowCompleter.complete(const CmsListing(videos: [_pubVideo]));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Adversarial 8: Shift+wheel scrolls horizontal shelf while plain wheel scrolls outer page, and section boundary arrows stay safe',
    variant: windowsOnly,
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
                      itemCount: 25,
                      itemBuilder: (_, i) => SizedBox(
                        width: 140,
                        child: Center(child: Text('Card $i')),
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 1800),
              ],
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      final pos = tester.getCenter(find.text('Card 0'));
      // Hold Shift + vertical wheel -> scrolls horizontal shelf ONLY
      await tester.sendKeyDownEvent(LogicalKeyboardKey.shiftLeft);
      await tester.sendEventToBinding(
        PointerScrollEvent(position: pos, scrollDelta: const Offset(0, 140)),
      );
      await tester.sendKeyUpEvent(LogicalKeyboardKey.shiftLeft);
      await tester.pumpAndSettle();
      expect(horizontalCtrl.offset, greaterThan(0.0));
      expect(verticalCtrl.offset, 0.0);

      // Plain vertical wheel (no Shift) -> scrolls vertical outer list ONLY
      final hOffsetBefore = horizontalCtrl.offset;
      await tester.sendEventToBinding(
        PointerScrollEvent(position: pos, scrollDelta: const Offset(0, 120)),
      );
      await tester.pumpAndSettle();
      expect(horizontalCtrl.offset, hOffsetBefore);
      expect(verticalCtrl.offset, greaterThan(0.0));

      // Verify Settings reorder boundary buttons (first item has no up arrow, last has no down arrow)
      final storage = await _initStorageWithSites();
      await _pumpShell(
        tester,
        storage: storage,
        client: _AdversarialWindowsClient(),
      );
      await tester.tap(find.byTooltip('设置'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(WinButton, '首页与排版').first);
      await tester.pumpAndSettle();

      final order = storage.homeSectionOrder;
      expect(
        find.byKey(ValueKey('layout-move-up-${order.first}')),
        findsNothing,
      );
      expect(
        find.byKey(ValueKey('layout-move-down-${order.last}')),
        findsNothing,
      );
      expect(tester.takeException(), isNull);
    },
  );
}
