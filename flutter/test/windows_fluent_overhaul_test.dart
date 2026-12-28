// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/artwork/canonical_artwork_matcher.dart';
import 'package:marco_movie/core/artwork/hero_artwork_coordinator.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/csp_bridge.dart';
import 'package:marco_movie/core/csp_rule_engines.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/series_scraper.dart';
import 'package:marco_movie/core/source_health_service.dart';
import 'package:marco_movie/core/wogg_netdisk_adapter.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/detail_screen.dart';
import 'package:marco_movie/ui/poster_image.dart';
import 'package:marco_movie/ui/player/desktop_player_hud.dart';
import 'package:marco_movie/ui/player/player_hud_prefs.dart';
import 'package:marco_movie/ui/windows/windows_hero_stage.dart';
import 'package:marco_movie/ui/windows/windows_nav_rail.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'test_storage_helper.dart';

/// Generates a synthetic valid transparent wide PNG wordmark (260x80) with
/// visible ink letters centered inside an >=85% transparent border.
Uint8List _makeSyntheticClearLogoPng({
  int width = 260,
  int height = 80,
  int inkR = 245,
  int inkG = 245,
  int inkB = 245,
  bool opaqueBackground = false,
  bool fakeCheckerboard = false,
}) {
  final rgba = Uint8List(width * height * 4);
  for (int y = 0; y < height; y++) {
    for (int x = 0; x < width; x++) {
      final idx = (y * width + x) * 4;
      if (fakeCheckerboard) {
        final isWhite = ((x ~/ 8) + (y ~/ 8)).isEven;
        final c = isWhite ? 250 : 204;
        rgba[idx] = c;
        rgba[idx + 1] = c;
        rgba[idx + 2] = c;
        rgba[idx + 3] = 255;
      } else if (opaqueBackground) {
        rgba[idx] = 24;
        rgba[idx + 1] = 32;
        rgba[idx + 2] = 48;
        rgba[idx + 3] = 255;
      }
    }
  }
  if (!fakeCheckerboard) {
    // Draw crisp letter-like vertical/horizontal strokes inside inner box.
    for (int y = 18; y < height - 18; y++) {
      for (int x = 24; x < width - 24; x++) {
        final stripe = (x % 22 < 6) || (y >= 34 && y <= 44);
        if (stripe) {
          final idx = (y * width + x) * 4;
          rgba[idx] = inkR;
          rgba[idx + 1] = inkG;
          rgba[idx + 2] = inkB;
          rgba[idx + 3] = 255;
        }
      }
    }
  }
  return StrictClearLogoVerifier.encodeRgbaToPng(rgba, width, height);
}

class _OverhaulFixtureClient extends CmsClient {
  final List<CmsVideo> videos;

  _OverhaulFixtureClient(this.videos);

  @override
  Future<(List<CmsCategory>, CmsListing)> fetchHome(CmsSite site) async {
    return (
      const <CmsCategory>[
        CmsCategory(id: '1', name: '电影'),
        CmsCategory(id: '2', name: '剧集'),
      ],
      CmsListing(videos: videos),
    );
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final windowsOnly = TargetPlatformVariant.only(TargetPlatform.windows);

  group('Phase 2: CanonicalArtworkMatcher & StrictClearLogoVerifier', () {
    test('rejects reverse substrings, year drift >= 2, season & motion-comic mismatches', () {
      final qWandering2 = CanonicalMediaQuery.parse(
        title: '流浪地球2 [4K国语中字]',
        yearHint: '2023',
        preferTv: false,
      );
      expect(qWandering2.cleanedTitle, '流浪地球2');
      expect(qWandering2.year, 2023);

      // Reverse substring ("地球") must NEVER match "流浪地球2"
      final revSub = CanonicalArtworkMatcher.evaluate(
        query: qWandering2,
        candidateTitle: '地球',
        candidateYear: '2023',
        candidateIsTv: false,
      );
      expect(revSub.accepted, isFalse);

      // Sequel mismatch ("流浪地球" 2019 vs "流浪地球2" 2023)
      final sequel = CanonicalArtworkMatcher.evaluate(
        query: qWandering2,
        candidateTitle: '流浪地球',
        candidateYear: '2019',
        candidateIsTv: false,
      );
      expect(sequel.accepted, isFalse);

      // Exact match passes with high score
      final exact = CanonicalArtworkMatcher.evaluate(
        query: qWandering2,
        candidateTitle: '流浪地球2',
        candidateYear: '2023',
        candidateIsTv: false,
      );
      expect(exact.accepted, isTrue);
      expect(exact.score, greaterThanOrEqualTo(130.0));

      // Homonym remake year drift >= 2 rejected
      final qRemake = CanonicalMediaQuery.parse(
        title: '射雕英雄传',
        yearHint: '2025',
        preferTv: false,
      );
      expect(
        CanonicalArtworkMatcher.evaluate(
          query: qRemake,
          candidateTitle: '射雕英雄传',
          candidateYear: '1983',
          candidateIsTv: true,
        ).accepted,
        isFalse,
      );

      // Season isolation (Season 2 must NOT match Season 1)
      final qS2 = CanonicalMediaQuery.parse(
        title: '庆余年 第二季',
        yearHint: '2024',
        preferTv: true,
      );
      expect(qS2.seasonNumber, 2);
      expect(
        CanonicalArtworkMatcher.evaluate(
          query: qS2,
          candidateTitle: '庆余年 第一季',
          candidateYear: '2019',
          candidateIsTv: true,
        ).accepted,
        isFalse,
      );

      // Motion comic isolation
      final qMotion = CanonicalMediaQuery.parse(
        title: '斗破苍穹 动态漫画',
        preferTv: true,
      );
      expect(qMotion.isMotionComic, isTrue);
      expect(
        CanonicalArtworkMatcher.evaluate(
          query: qMotion,
          candidateTitle: '斗破苍穹',
          candidateIsTv: true,
        ).accepted,
        isFalse,
      );
    });

    test('StrictClearLogoVerifier rejects opaque banners, checkerboards, squares & detects dark ink', () {
      // Valid white transparent wordmark
      final validBytes = _makeSyntheticClearLogoPng();
      final valid = StrictClearLogoVerifier.verifyAndTrim(validBytes);
      expect(valid, isNotNull);
      expect(valid!.isDarkInk, isFalse);
      expect(valid.aspectRatio, greaterThanOrEqualTo(1.25));

      // Valid dark-ink transparent wordmark flags isDarkInk = true
      final darkBytes = _makeSyntheticClearLogoPng(inkR: 15, inkG: 18, inkB: 22);
      final darkRes = StrictClearLogoVerifier.verifyAndTrim(darkBytes);
      expect(darkRes, isNotNull);
      expect(darkRes!.isDarkInk, isTrue);

      // Opaque banner rejected
      final opaqueBytes = _makeSyntheticClearLogoPng(opaqueBackground: true);
      expect(StrictClearLogoVerifier.verifyAndTrim(opaqueBytes), isNull);

      // Fake checkerboard PNG rejected
      final checkerBytes = _makeSyntheticClearLogoPng(fakeCheckerboard: true);
      expect(StrictClearLogoVerifier.verifyAndTrim(checkerBytes), isNull);

      // Square avatar rejected (aspect < 1.25)
      final squareBytes = _makeSyntheticClearLogoPng(width: 140, height: 140);
      expect(StrictClearLogoVerifier.verifyAndTrim(squareBytes), isNull);
    });

    test('HeroArtworkCoordinator locks TMDB backdrop+logo to single entity, rejects EN logo for CJK, never calls Bing, purges clearlogo_v1', () async {
      final tmp = await Directory.systemTemp.createTemp('marco_art_v2_');
      addTearDown(() => tmp.delete(recursive: true));

      // Plant legacy poisoned 0.7.7 clearlogo_v1 directory
      final legacyDir = Directory('${tmp.path}${Platform.pathSeparator}clearlogo_v1');
      await legacyDir.create(recursive: true);
      await File('${legacyDir.path}${Platform.pathSeparator}poison.png')
          .writeAsBytes(const <int>[1, 2, 3]);

      final requestedHosts = <String>[];
      final validLogoPng = _makeSyntheticClearLogoPng();
      final mockClient = MockClient((req) async {
        requestedHosts.add(req.url.host);
        if (req.url.path.contains('/3/search/movie')) {
          return http.Response(
            jsonEncode({
              'results': [
                // Wrong year candidate (must be rejected)
                {
                  'id': 1001,
                  'title': '流浪地球2',
                  'release_date': '2019-02-05',
                  'backdrop_path': '/wrong_year.jpg',
                },
                // Exact match candidate
                {
                  'id': 842675,
                  'title': '流浪地球2',
                  'original_title': 'The Wandering Earth II',
                  'release_date': '2023-01-22',
                  'backdrop_path': '/fallback.jpg',
                },
              ],
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (req.url.path == '/3/movie/842675/images') {
          return http.Response(
            jsonEncode({
              'backdrops': [
                {
                  'file_path': '/textless_16x9.jpg',
                  'width': 1920,
                  'height': 1080,
                  'iso_639_1': null,
                  'vote_average': 8.5,
                  'vote_count': 40,
                },
              ],
              'logos': [
                {
                  'file_path': '/english_logo.png',
                  'width': 500,
                  'height': 150,
                  'iso_639_1': 'en',
                  'vote_average': 9.9,
                },
                {
                  'file_path': '/zh_cn_logo.png',
                  'width': 480,
                  'height': 140,
                  'iso_639_1': 'zh',
                  'iso_3166_1': 'CN',
                  'vote_average': 7.5,
                },
              ],
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (req.url.path.endsWith('/zh_cn_logo.png')) {
          return http.Response.bytes(validLogoPng, 200);
        }
        return http.Response('not found', 404);
      });

      final coordinator = HeroArtworkCoordinator(httpClient: mockClient);
      await coordinator.configureStorage(tmp);
      // Poisoned clearlogo_v1 directory must be purged on configureStorage!
      expect(await legacyDir.exists(), isFalse);

      coordinator.updateTmdbConfig(
        const TmdbUserConfig(
          enabled: true,
          apiKey: 'test-tmdb-v3-key-1234567890abcdef',
          apiBaseUrl: 'https://tmdb-proxy.example.invalid',
          imageBaseUrl: 'https://tmdb-img.example.invalid',
        ),
      );

      final bundle = await coordinator.resolve(
        title: '流浪地球2',
        year: '2023',
        preferTv: false,
      );
      expect(bundle, isNotNull);
      expect(bundle!.identity?.source, 'tmdb');
      expect(bundle.identity?.externalId, 'movie:842675');
      expect(
        bundle.backdropUrl,
        'https://tmdb-img.example.invalid/t/p/original/textless_16x9.jpg',
      );
      expect(bundle.hasVerifiedClearLogo, isTrue);
      expect(bundle.clearLogoSource, 'tmdb');
      // ZERO Bing requests!
      expect(requestedHosts.any((h) => h.contains('bing.com')), isFalse);

      // Private mode must perform zero network calls
      requestedHosts.clear();
      final priv = await coordinator.resolve(
        title: '私密影片',
        isPrivate: true,
      );
      expect(priv, isNull);
      expect(requestedHosts, isEmpty);
    });

    test('HeroArtworkCoordinator domestic Douban mobile search + img9->img3 rewrite + iQIYI 1080p fallback (rejecting commentaries)', () async {
      // Case A: Douban mobile HTML search -> Rexxar detail -> Rexxar stills -> img9 rewritten to img3
      final doubanMock = MockClient((req) async {
        final u = req.url.toString();
        if (u.contains('m.douban.com/search/')) {
          return http.Response(
            '<a href="/movie/subject/35712804/">庆余年 第二季</a>',
            200,
            headers: const {'content-type': 'text/html; charset=utf-8'},
          );
        }
        if (u.contains('/rexxar/api/v2/tv/35712804/photos')) {
          return http.Response(
            jsonEncode({
              'photos': [
                {
                  'image': {
                    'large': {
                      'url': 'https://img9.doubanio.com/view/photo/l/public/p2901234567.webp',
                      'width': 1600,
                      'height': 900,
                    },
                  },
                },
              ],
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (u.contains('/rexxar/api/v2/tv/35712804')) {
          return http.Response(
            jsonEncode({
              'id': '35712804',
              'title': '庆余年 第二季',
              'year': '2024',
              'type': 'tv',
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        return http.Response('not found', 404);
      });

      final c1 = HeroArtworkCoordinator(httpClient: doubanMock);
      final b1 = await c1.resolve(
        title: '庆余年 第二季',
        year: '2024',
        preferTv: true,
      );
      expect(b1, isNotNull);
      expect(b1!.backdropSource, 'douban');
      expect(b1.backdropUrl, contains('img3.doubanio.com'));
      expect(b1.backdropUrl, isNot(contains('img9.doubanio.com')));
      expect(b1.backdropUrl, endsWith('.jpg'));

      // Case B: When Douban returns 403, iQIYI fallback rejects commentary ("解说")
      // and upgrades official albumHImage to 1920x1080
      final iqiyiMock = MockClient((req) async {
        final u = req.url.toString();
        if (u.contains('search.video.iqiyi.com')) {
          return http.Response(
            jsonEncode({
              'data': {
                'docinfos': [
                  {
                    'albumDocInfo': {
                      'albumId': 111,
                      'albumTitle': '藏海传 深度解说',
                      'releaseDate': '20250518',
                      'channel': '电视剧,2',
                      'albumHImage': 'https://pic0.iqiyipic.com/image/fake_commentary_480_270.jpg',
                    },
                  },
                  {
                    'albumDocInfo': {
                      'albumId': 222,
                      'albumTitle': '藏海传',
                      'releaseDate': '20250518',
                      'channel': '电视剧,2',
                      'albumHImage': 'https://pic0.iqiyipic.com/image/real_show_480_270.jpg',
                    },
                  },
                ],
              },
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        return http.Response('forbidden', 403);
      });

      final c2 = HeroArtworkCoordinator(httpClient: iqiyiMock);
      final b2 = await c2.resolve(
        title: '藏海传',
        year: '2025',
        preferTv: true,
      );
      expect(b2, isNotNull);
      expect(b2!.backdropSource, 'iqiyi');
      expect(b2.backdropUrl, contains('real_show_1920_1080.jpg'));
      expect(b2.backdropUrl, isNot(contains('commentary')));
    });
  });

  group('Phase 1 & 3: Windows Fluent 2 Shell, Zero-Blur, TMDB Settings, #50 & #69', () {
    test('#69: CspBridge Douban categories include tv_animation and resolve cleanly', () async {
      const doubanSite = CmsSite(
        key: 'douban',
        name: '豆瓣热播',
        type: 3,
        api: 'csp_Douban',
      );
      final requestedUrls = <String>[];
      Future<String> fakeFetch(
        String url, {
        Map<String, String> headers = const {},
        Duration? requestTimeout,
      }) async {
        requestedUrls.add(url);
        return jsonEncode({
          'total': 1,
          'subject_collection_items': [
            {
              'id': '36185690',
              'title': '葬送的芙莉莲',
              'year': '2023',
              'card_subtitle': '2023 / 日本 / 动画',
              'rating': {'value': 9.5},
              'pic': {'large': 'https://img.example.invalid/frieren.jpg'},
            },
          ],
        });
      }

      final (cats, _) = await CspBridge.fetchHome(doubanSite, fakeFetch);
      expect(cats.any((c) => c.id == 'tv_animation' && c.name == '热播动漫'), isTrue);
      expect(cats.any((c) => c.id == 'tv_documentary'), isTrue);

      requestedUrls.clear();
      await CspBridge.fetchCategory(doubanSite, 'tv_animation', 1, fakeFetch);
      expect(
        requestedUrls.any((u) => u.contains('tv_animation')),
        isTrue,
      );
    });

    test('#50: DesktopHudPointerGuard rejects < 14px jitter and wakes on >= 14px travel; PlayerHudPrefs persists presets', () async {
      final guard = DesktopHudPointerGuard();
      guard.onHudHidden(lastPosition: const Offset(400, 300));
      // Repeated small micro-jitter back-and-forth around anchor must NOT wake HUD
      for (int i = 0; i < 12; i++) {
        final pos = i.isEven
            ? const Offset(404, 302)
            : const Offset(397, 298);
        expect(
          guard.shouldWakeOnHover(position: pos, delta: const Offset(4, 2)),
          isFalse,
        );
      }
      // Genuine cursor movement >= 14px wakes immediately
      expect(
        guard.shouldWakeOnHover(
          position: const Offset(418, 300),
          delta: const Offset(14, 0),
        ),
        isTrue,
      );

      SharedPreferences.setMockInitialValues(<String, Object>{});
      final prefs = PlayerHudPrefs(isDesktop: true);
      await prefs.load();
      expect(prefs.data.desktopHudAutoHideMs, 2200);
      await prefs.setDesktopHudAutoHideMs(4000);
      expect(prefs.data.desktopHudAutoHideMs, 4000);

      final reloaded = PlayerHudPrefs(isDesktop: true);
      await reloaded.load();
      expect(reloaded.data.desktopHudAutoHideMs, 4000);
      prefs.dispose();
      reloaded.dispose();
    });

    testWidgets(
      'Windows Fluent 2 shell renders collapsible NavigationView, zero enabled BackdropFilter, Split Cinema Hero, Source Health, and persistent TMDB Settings',
      variant: windowsOnly,
      (tester) async {
        tester.view.physicalSize = const Size(1360, 860);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);

        final storage = await initTestStorage();
        await tester.runAsync(
          () => storage.saveConfig(
            jsonEncode({
              'sites': [
                {
                  'key': 'site_demo',
                  'name': '演示片源',
                  'type': 1,
                  'api': 'https://owned.invalid/api',
                },
              ],
            }),
          ),
        );
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);
        final client = _OverhaulFixtureClient(const [
          CmsVideo(
            id: 'v1',
            title: '星海漫游',
            year: '2025',
            area: '中国大陆',
            remarks: '更新至12集',
            description: '一部用于验证 Windows Fluent 2 分屏影院首页的测试影片。',
          ),
          CmsVideo(id: 'v2', title: '寒冬列车', year: '2024', remarks: 'HD'),
        ]);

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

        // 1. Concept D: Detached Floating Twin Glass Islands (NO attached sidebar, NO macOS top pill)
        expect(find.byKey(const ValueKey('windows-fluent-nav-rail')), findsOneWidget);
        expect(find.byKey(const ValueKey('windows-top-nav-pill')), findsNothing);
        expect(
          tester.getSize(find.byKey(const ValueKey('windows-fluent-nav-rail'))).width,
          closeTo(WindowsFluentNavRail.compactWidth, 1.0),
        );

        // 2. Zero BackdropFilter on scrolling stage content (floating ceramic
        // nav rail capsules use restrained matte frost outside the stage).
        final stageFinder = find.byKey(const ValueKey('windows-fluent-stage'));
        for (final bf in tester.widgetList<BackdropFilter>(
          find.descendant(
            of: stageFinder,
            matching: find.byType(BackdropFilter),
          ),
        )) {
          expect(bf.enabled, isFalse);
        }

        // 3. Full-bleed Immersive Hero starts at x=0 behind the floating glass island
        final heroFinder = find.byKey(const ValueKey('windows-home-hero-row'));
        expect(heroFinder, findsOneWidget);
        expect(find.byKey(const ValueKey('win-hero-portrait-card')), findsNothing);
        final stageWidth =
            tester.getSize(find.byKey(const ValueKey('windows-fluent-stage'))).width;
        expect(tester.getSize(heroFinder).width, closeTo(stageWidth, 1.0));
        expect(tester.getTopLeft(heroFinder).dx, closeTo(0.0, 1.0));
        expect(find.text('星海漫游'), findsWidgets);

        // 4. Toggle floating island to expanded label card & persist cleanly
        await tester.tap(find.byKey(const ValueKey('win-nav-toggle')));
        await tester.pumpAndSettle();
        expect(
          tester.getSize(find.byKey(const ValueKey('windows-fluent-nav-rail'))).width,
          closeTo(WindowsFluentNavRail.expandedWidth, 1.0),
        );
        expect(storage.windowsNavExpanded, isTrue);

        // 5. Navigate to Library -> Source Health pivot tab
        await tester.tap(find.byKey(const ValueKey('win-nav-library')));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('win-pivot-4')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('win-source-health-panel')), findsOneWidget);

        // 6. Navigate to Settings -> TMDB 与海报, save key, verify live coordinator update
        await tester.tap(find.byKey(const ValueKey('win-nav-settings')));
        await tester.pumpAndSettle();
        await tester.tap(find.text('TMDB 与海报'));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('win-tmdb-settings-card')), findsOneWidget);
        await tester.enterText(
          find.byKey(const ValueKey('win-tmdb-api-key-input')),
          '1234567890abcdef1234567890abcdef',
        );
        await tester.tap(find.byKey(const ValueKey('win-tmdb-save-btn')));
        await tester.pumpAndSettle();
        expect(storage.tmdbConfig.isConfigured, isTrue);
        expect(HeroArtworkCoordinator.instance.tmdbConfig.isConfigured, isTrue);

        // Cleanup global coordinator state
        HeroArtworkCoordinator.instance.updateTmdbConfig(const TmdbUserConfig());
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
      },
    );

    testWidgets(
      'Windows Detail Page renders full-bleed HD backdrop + verified ClearLogo PNG with zero framed portrait box',
      variant: windowsOnly,
      (tester) async {
        tester.view.physicalSize = const Size(1360, 860);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);

        final storage = await initTestStorage();
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);
        addTearDown(() => HeroArtworkCoordinator.instance.clearCache(deleteDiskFiles: false));

        const site = CmsSite(
          key: 'site_detail_logo',
          name: '演示片源',
          type: 1,
          api: 'https://owned.invalid/api',
        );
        const video = CmsVideo(
          id: 'det_logo_1',
          title: '三体',
          year: '2023',
          remarks: '全30集',
          description: '纳米材料学家汪淼与刑警史强共同揭开神秘真相。',
          lines: [
            CmsLine(
              name: '主线',
              episodes: [
                CmsEpisode(name: '第01集', url: 'https://owned.invalid/ep1.m3u8'),
                CmsEpisode(name: '第02集', url: 'https://owned.invalid/ep2.m3u8'),
                CmsEpisode(name: '第03集', url: 'https://owned.invalid/ep3.m3u8'),
              ],
            ),
          ],
        );

        final validLogo = _makeSyntheticClearLogoPng();
        HeroArtworkCoordinator.instance.debugSeedBundleForTest(
          title: video.title,
          year: video.year,
          preferTv: true,
          bundle: HeroArtworkBundle(
            cacheKey: HeroArtworkCoordinator.buildCacheKey(
              title: video.title,
              year: video.year,
              preferTv: true,
            ),
            title: video.title,
            year: video.year,
            backdropMemoryBytes: validLogo,
            backdropSource: 'tmdb',
            portraitPosterMemoryBytes: validLogo,
            portraitPosterSource: 'tmdb',
            clearLogoPngBytes: validLogo,
            clearLogoWidth: 260,
            clearLogoHeight: 80,
            clearLogoSource: 'tmdb',
            resolvedAt: DateTime.now().toUtc(),
          ),
        );

        await tester.pumpWidget(
          MaterialApp(
            builder: (_, child) =>
                WindowsAppearanceScope(controller: appearance, child: child!),
            home: DetailScreen(
              site: site,
              initialVideo: video,
              storage: storage,
              client: _OverhaulFixtureClient(const [video]),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Full-bleed Detail backdrop present (landscape on 1360x860), ZERO small framed portrait box
        expect(find.byKey(const ValueKey('windows-detail-poster')), findsOneWidget);
        expect(
          find.byKey(const ValueKey('win-detail-orientation-landscape')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('windows-detail-framed-poster')),
          findsNothing,
        );
        // ClearLogo PNG rendered as artistic title
        expect(
          find.byKey(const ValueKey('win-hero-clearlogo-detail-det_logo_1')),
          findsOneWidget,
        );

        // Multi-view episode switcher: tapping 'cards' auto-expands & switches view + persists
        await tester.tap(find.byKey(const ValueKey('win-ep-view-bar-cards')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-episodes-view-cards')), findsOneWidget);
        expect(storage.windowsEpisodeViewMode, 'cards');

        // Switch to 'list' view mode
        await tester.tap(find.byKey(const ValueKey('win-ep-view-bar-list')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-episodes-view-list')), findsOneWidget);
        expect(storage.windowsEpisodeViewMode, 'list');

        // Switch back to 'grid' view mode
        await tester.tap(find.byKey(const ValueKey('win-ep-view-bar-grid')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-episodes-view-grid')), findsOneWidget);
        expect(storage.windowsEpisodeViewMode, 'grid');

        // Narrow/portrait snapped window adapts Detail hero automatically to portrait orientation
        tester.view.physicalSize = const Size(640, 960);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('win-detail-orientation-portrait')),
          findsOneWidget,
        );

        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
      },
    );

    test('CanonicalArtworkMatcher parses glued years (绝世唐门2023), Roman numerals (Ⅱ), Douban aka aliases, and splits editorial titles', () {
      final q = CanonicalMediaQuery.parse(
        title: '斗罗大陆2：绝世唐门2023',
        preferTv: true,
      );
      expect(q.cleanedTitle, '斗罗大陆2：绝世唐门');
      expect(q.year, 2023);

      // Numeric standalone film title like "2012" must NOT be stripped
      expect(CanonicalArtworkMatcher.cleanTitle('2012'), '2012');

      // Matches Douban's "斗罗大陆Ⅱ绝世唐门 年番1" + aka aliases
      final v = CanonicalArtworkMatcher.evaluate(
        query: q,
        candidateTitle: '斗罗大陆Ⅱ绝世唐门 年番1',
        candidateAliases: const ['斗罗大陆2绝世唐门', '斗罗大陆2：绝世唐门\u200e'],
        candidateYear: '2023',
        candidateIsTv: true,
      );
      expect(v.accepted, isTrue);
      expect(v.score, greaterThanOrEqualTo(130.0));

      // Editorial display title lockup splits cleanly
      final ed1 = CanonicalArtworkMatcher.splitEditorialTitle('斗罗大陆2：绝世唐门2023');
      expect(ed1.eyebrow, '斗罗大陆2');
      expect(ed1.mainTitle, '绝世唐门');

      final ed2 = CanonicalArtworkMatcher.splitEditorialTitle('艺术警探 第二季');
      expect(ed2.mainTitle, '艺术警探');
      expect(ed2.badge, '第二季');
    });

    test('HeroArtworkCoordinator free zero-TMDB pipeline resolves Douban Season-1 still fallback + Cinemeta/Metahub ClearLogo & dual-orientation posters', () async {
      final validLogo = _makeSyntheticClearLogoPng();
      final mock = MockClient((req) async {
        final u = req.url.toString();
        if (u.contains('m.douban.com/search/')) {
          return http.Response(
            '<a href="/movie/subject/38575961/">Art Detectives S2</a>'
            '<a href="/movie/subject/36955317/">Art Detectives S1</a>',
            200,
            headers: const {'content-type': 'text/html; charset=utf-8'},
          );
        }
        if (u.contains('/rexxar/api/v2/tv/38575961/photos')) {
          return http.Response(jsonEncode({'photos': []}), 200);
        }
        if (u.contains('/rexxar/api/v2/tv/38575961')) {
          return http.Response(
            jsonEncode({
              'id': '38575961',
              'title': '艺术警探 第二季',
              'original_title': 'Art Detectives Season 2',
              'year': '2027',
              'type': 'tv',
              'pic': {
                'large': 'https://img9.doubanio.com/view/photo/m_ratio_poster/public/p999.jpg',
              },
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (u.contains('/rexxar/api/v2/tv/36955317/photos')) {
          return http.Response(
            jsonEncode({
              'photos': [
                {
                  'image': {
                    'large': {
                      'url': 'https://img9.doubanio.com/view/photo/l/public/p111.jpg',
                      'width': 1600,
                      'height': 900,
                    },
                  },
                },
              ],
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (u.contains('/rexxar/api/v2/tv/36955317')) {
          return http.Response(
            jsonEncode({
              'id': '36955317',
              'title': '艺术警探 第一季',
              'original_title': 'Art Detectives Season 1',
              'year': '2025',
              'type': 'tv',
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (u.contains('v3-cinemeta.strem.io/catalog/series/top/search=')) {
          return http.Response(
            jsonEncode({
              'metas': [
                {
                  'imdb_id': 'tt33045989',
                  'name': 'Art Detectives',
                  'releaseInfo': '2025',
                },
              ],
            }),
            200,
          );
        }
        if (u.contains('images.metahub.space/logo/medium/tt33045989/img')) {
          return http.Response.bytes(validLogo, 200);
        }
        return http.Response('not found', 404);
      });

      final coord = HeroArtworkCoordinator(httpClient: mock);
      final bundle = await coord.resolve(
        title: '艺术警探 第二季',
        year: '2027',
        preferTv: true,
      );
      expect(bundle, isNotNull);
      expect(bundle!.hasVerifiedBackdrop, isTrue);
      expect(bundle.backdropUrl, contains('img3.doubanio.com/view/photo/l/public/p111.jpg'));
      expect(bundle.hasVerifiedPortraitPoster, isTrue);
      expect(bundle.portraitPosterUrl, contains('l_ratio_poster'));
      expect(bundle.hasVerifiedClearLogo, isTrue);
      expect(bundle.clearLogoSource, 'metahub');
      expect(bundle.clearLogoIsLocalized, isFalse);
    });

    testWidgets(
      'Windows Home adapts Hero orientation (landscape vs portrait) and switches catalog views (poster / landscape / list)',
      variant: windowsOnly,
      (tester) async {
        tester.view.physicalSize = const Size(1440, 900);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);

        final storage = await initTestStorage();
        await tester.runAsync(
          () => storage.saveConfig(
            jsonEncode({
              'sites': [
                {
                  'key': 'site_views',
                  'name': '视图测试源',
                  'type': 1,
                  'api': 'https://owned.invalid/api',
                },
              ],
            }),
          ),
        );
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);
        final client = _OverhaulFixtureClient(const [
          CmsVideo(id: 'v1', title: '斗罗大陆2：绝世唐门2023', year: '2023', remarks: '更新至184集'),
          CmsVideo(id: 'v2', title: '艺术警探 第二季', year: '2027', remarks: '更新至2集'),
        ]);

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

        // Wide desktop window uses landscape hero orientation
        expect(find.byKey(const ValueKey('win-hero-orientation-landscape')), findsOneWidget);
        expect(find.byKey(const ValueKey('windows-catalog-view-poster')), findsOneWidget);

        // Switch Home catalog view: poster -> landscape -> list -> poster
        await tester.ensureVisible(find.byKey(const ValueKey('win-cat-view-home-landscape')));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('win-cat-view-home-landscape')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-catalog-view-landscape')), findsOneWidget);
        expect(storage.windowsCatalogViewMode, 'landscape');

        await tester.tap(find.byKey(const ValueKey('win-cat-view-home-list')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-catalog-view-list')), findsOneWidget);
        expect(storage.windowsCatalogViewMode, 'list');

        await tester.tap(find.byKey(const ValueKey('win-cat-view-home-poster')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-catalog-view-poster')), findsOneWidget);

        // Resize to narrow/portrait half-screen snapped window -> Hero switches to portrait orientation!
        tester.view.physicalSize = const Size(640, 960);
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('win-hero-orientation-portrait')), findsOneWidget);

        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
      },
    );

    test('SourceHealthController probes, hides unreachable sites, and restores them', () async {
      final storage = await initTestStorage();
      const sGood = CmsSite(
        key: 'good_site',
        name: '正常源',
        type: 1,
        api: 'https://good.example.invalid/api',
      );
      const sDead = CmsSite(
        key: 'dead_site',
        name: '失联源',
        type: 1,
        api: 'https://dead.example.invalid/api',
      );
      await storage.saveConfig(
        jsonEncode({
          'sites': [
            {'key': sGood.key, 'name': sGood.name, 'type': 1, 'api': sGood.api},
            {'key': sDead.key, 'name': sDead.name, 'type': 1, 'api': sDead.api},
          ],
        }),
      );

      final loadedSites = storage.loadSavedConfig()!.sites;
      expect(loadedSites.length, 2);

      final ctrl = SourceHealthController(
        probeOverride: (site, _) async => site.key == 'good_site'
            ? SourceProbeEntry(
                site: site,
                status: SourceProbeStatus.reachable,
                latencyMs: 95,
              )
            : SourceProbeEntry(
                site: site,
                status: SourceProbeStatus.unreachable,
                errorMessage: '连接超时',
              ),
      );
      addTearDown(ctrl.dispose);

      await ctrl.probeAll(loadedSites);
      expect(ctrl.healthyCount, 1);
      expect(ctrl.unreachableCount, 1);

      final hidden = await ctrl.hideUnreachableSites(storage);
      expect(hidden, 1);
      expect(ctrl.hiddenSiteCount(storage, privateMode: false), 1);

      await ctrl.restoreAllHiddenSites(storage, privateMode: false);
      expect(ctrl.hiddenSiteCount(storage, privateMode: false), 0);
    });

    test('HeroArtworkCoordinator resolves Maoyan enm + IMDb Suggestion + Metahub when Douban returns HTTP 403', () async {
      final validLogo = _makeSyntheticClearLogoPng();
      // Valid 1280x720 PNG header + payload (>4096 bytes) so _looksLikeValidImage
      // and _inspectImageDimensions verify true 16:9 widescreen dimensions.
      final widePng = _makeSyntheticClearLogoPng(
        width: 1280,
        height: 720,
        opaqueBackground: true,
      );
      var doubanHits = 0;
      final mock = MockClient((req) async {
        final u = req.url.toString();
        if (u.contains('m.douban.com')) {
          doubanHits++;
          return http.Response('Forbidden', 403);
        }
        if (u.contains('m.maoyan.com/apollo/ajax/search')) {
          return http.Response(
            jsonEncode({
              'movies': {
                'list': [
                  {
                    'id': 1645159,
                    'nm': '宝珠',
                    'enm': 'Taming The Husband',
                    'rt': '2026-11-18 12:00',
                    'cat': '剧情,古装',
                    'showst': 0,
                  },
                ],
              },
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (u.contains('m.maoyan.com/ajax/detailmovie')) {
          return http.Response(
            jsonEncode({
              'detailMovie': {
                'id': 1645159,
                'nm': '宝珠',
                'enm': 'Taming The Husband',
                'src': '中国大陆',
                'oriLang': '国语',
                'rt': '2026-11-18',
                'img': 'https://p0.pipi.cn/w.h/poster_2500.jpg',
                'photos': [],
              },
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (u.contains('v3-cinemeta.strem.io/catalog/series/top/search=')) {
          return http.Response(
            jsonEncode({
              'metas': [
                {
                  'imdb_id': 'tt41400834',
                  'name': 'Taming the Husband',
                  'releaseInfo': '2026',
                },
              ],
            }),
            200,
          );
        }
        if (u.contains('images.metahub.space/logo/medium/tt41400834/img')) {
          return http.Response.bytes(validLogo, 200);
        }
        if (u.contains('images.metahub.space/background/medium/tt41400834/img')) {
          return http.Response.bytes(widePng, 200);
        }
        return http.Response('not found', 404);
      });

      final coord = HeroArtworkCoordinator(httpClient: mock);
      var progressiveUpdates = 0;
      coord.revision.addListener(() => progressiveUpdates++);
      final bundle = await coord.resolve(
        title: '宝珠',
        year: '2026',
        preferTv: true,
      );
      expect(bundle, isNotNull);
      // Domestic Chinese drama 《宝珠》 MUST NOT display Metahub's English
      // "Taming The Husband" ClearLogo — keep Simplified Chinese typography!
      expect(bundle!.hasVerifiedClearLogo, isFalse);
      expect(bundle.clearLogoSource, isEmpty);
      // Still enriches clean textless 16:9 Metahub backdrop + Maoyan poster
      expect(bundle.hasVerifiedBackdrop, isTrue);
      expect(bundle.backdropSource, 'metahub');
      expect(bundle.hasVerifiedPortraitPoster, isTrue);
      expect(bundle.portraitPosterSource, 'maoyan');
      expect(bundle.portraitPosterUrl, 'https://p0.pipi.cn/poster_2500.jpg');
      expect(progressiveUpdates, greaterThanOrEqualTo(2));
      expect(doubanHits, 1);

      // Second query must NOT hit m.douban.com again while circuit is open!
      await coord.resolve(title: '其他新剧', year: '2026', preferTv: true);
      expect(doubanHits, 1);
    });

    test('HeroArtworkCoordinator TMDB multi-season TV allows Season 1 premiere year + external_ids Metahub ClearLogo fallback for foreign series', () async {
      final validLogo = _makeSyntheticClearLogoPng();
      final mock = MockClient((req) async {
        final u = req.url.toString();
        if (req.url.path.contains('/3/search/tv')) {
          // Must NOT pass first_air_date_year=2027 for multi-season TV queries
          expect(req.url.queryParameters.containsKey('first_air_date_year'), isFalse);
          return http.Response(
            jsonEncode({
              'results': [
                {
                  'id': 250123,
                  'name': '艺术警探',
                  'original_name': 'Art Detectives',
                  'original_language': 'en',
                  'first_air_date': '2025-06-09',
                  'backdrop_path': '/art_det_bg.jpg',
                  'poster_path': '/art_det_vt.jpg',
                },
              ],
            }),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (req.url.path == '/3/tv/250123/images') {
          return http.Response(
            jsonEncode({
              'backdrops': [
                {
                  'file_path': '/art_det_textless.jpg',
                  'width': 1920,
                  'height': 1080,
                  'iso_639_1': null,
                  'vote_average': 8.2,
                  'vote_count': 12,
                },
              ],
              'logos': [],
            }),
            200,
          );
        }
        if (req.url.path == '/3/tv/250123/external_ids') {
          return http.Response(jsonEncode({'imdb_id': 'tt33045989'}), 200);
        }
        if (u.contains('images.metahub.space/logo/medium/tt33045989/img')) {
          return http.Response.bytes(validLogo, 200);
        }
        return http.Response('not found', 404);
      });

      final coord = HeroArtworkCoordinator(httpClient: mock);
      coord.updateTmdbConfig(
        const TmdbUserConfig(
          enabled: true,
          apiKey: 'test-tmdb-v3-key-1234567890abcdef',
          apiBaseUrl: 'https://tmdb-proxy.example.invalid',
          imageBaseUrl: 'https://tmdb-img.example.invalid',
        ),
      );
      final bundle = await coord.resolve(
        title: '艺术警探 第二季',
        year: '2027',
        preferTv: true,
      );
      expect(bundle, isNotNull);
      expect(bundle!.identity?.source, 'tmdb');
      expect(bundle.backdropSource, 'tmdb');
      expect(bundle.hasVerifiedClearLogo, isTrue);
      expect(bundle.clearLogoSource, 'metahub');
    });

    test('CspRuleEngines supports csp_XYQHiker and csp_AppYsV2 locally + WoggNetdiskAdapter supports csp_panku', () async {
      const xyqHikerSite = CmsSite(
        key: 'hiker1',
        name: 'XYQHiker测试',
        type: 3,
        api: 'csp_XYQHiker',
        ext: '{"分类名称":"电影\$1","分类值":"1"}',
      );
      expect(CspRuleEngines.supports(xyqHikerSite), isTrue);
      expect(xyqHikerSite.supported, isTrue);

      const appYsSite = CmsSite(
        key: 'appys1',
        name: 'AppYsV2测试',
        type: 3,
        api: 'csp_AppYsV2',
        ext: 'https://appys.example.invalid/api.php/app/',
      );
      expect(CspRuleEngines.supports(appYsSite), isTrue);
      expect(appYsSite.supported, isTrue);

      final (cats, listing) = await CspRuleEngines.fetchHome(
        appYsSite,
        (url, {headers = const {}, requestTimeout}) async {
          if (url.endsWith('/nav')) {
            return jsonEncode({
              'list': [
                {'type_id': '1', 'type_name': '电影'},
                {'type_id': '2', 'type_name': '连续剧'},
              ],
            });
          }
          return jsonEncode({
            'list': [
              {
                'vod_id': '9001',
                'vod_name': '斗罗大陆2：绝世唐门',
                'vod_pic': 'https://img.example.invalid/dl2.jpg',
                'vod_remarks': '更新至184集',
                'vod_year': '2023',
              },
            ],
          });
        },
      );
      expect(cats.length, 2);
      expect(listing.videos.length, 1);
      expect(listing.videos.first.title, '斗罗大陆2：绝世唐门');

      const pankuSite = CmsSite(
        key: 'panku',
        name: '盘库|4K',
        type: 3,
        api: 'csp_panku',
        ext: 'https://panku.example.invalid/',
      );
      expect(WoggNetdiskAdapter.supports(pankuSite), isTrue);
      expect(pankuSite.supported, isTrue);

      const soSite = CmsSite(
        key: 'manju_so',
        name: '某安卓.so源',
        type: 3,
        api: 'csp_manjuaiDemo',
      );
      expect(soSite.isAndroidNativeRuntimeLimited, isTrue);
      expect(soSite.unsupportedReason, contains('蜘蛛扩展与网关'));
    });

    testWidgets(
      'Windows Home Hero uses seamless dstIn alpha mask and Settings exposes 蜘蛛扩展与网关',
      variant: windowsOnly,
      (tester) async {
        tester.view.physicalSize = const Size(1440, 900);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);

        final storage = await initTestStorage();
        await tester.runAsync(
          () => storage.saveConfig(
            jsonEncode({
              'sites': [
                {
                  'key': 'site_seamless',
                  'name': '沉浸测试源',
                  'type': 1,
                  'api': 'https://owned.invalid/api',
                },
                {
                  'key': 'site_so',
                  'name': '原生.so线路',
                  'type': 3,
                  'api': 'csp_manjuaiTest',
                },
              ],
            }),
          ),
        );
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);
        final client = _OverhaulFixtureClient(const [
          CmsVideo(id: 'v1', title: '艺术警探 第二季', year: '2027', remarks: '更新至2集'),
        ]);

        await tester.pumpWidget(
          WindowsAppearanceScope(
            controller: appearance,
            child: MaterialApp(
              home: AdaptiveShell(
                storage: storage,
                client: client,
                onSetPreventCloseForTest: (_) async {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Seamless alpha mask replaces hard bottom seam (0 BackdropFilter on Hero stage!)
        expect(find.byKey(const ValueKey('windows-hero-seamless-mask')), findsOneWidget);
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('windows-home-hero-row')),
            matching: find.byType(BackdropFilter),
          ),
          findsNothing,
        );

        // Open Settings -> 蜘蛛扩展与网关
        await tester.tap(find.byKey(const ValueKey('win-nav-settings')));
        await tester.pumpAndSettle();
        await tester.tap(find.text('蜘蛛扩展与网关'));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('windows-spider-extensions-panel')), findsOneWidget);
        expect(find.byKey(const ValueKey('spider-gateway-discover-btn')), findsOneWidget);
        expect(find.byKey(const ValueKey('spider-import-pack-row')), findsOneWidget);

        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
      },
    );

    test(
      'HeroArtworkCoordinator matches 斗罗大陆2：绝世唐门2023 via Maoyan franchise-subtitle + HEAD-verified Metahub 16:9 backdrop while keeping Chinese title art',
      () async {
        final validLogo = _makeSyntheticClearLogoPng(width: 240, height: 64);
        var metahubBgHeadCount = 0;
        var metahubBgGetCount = 0;
        final mock = MockClient((req) async {
          final u = req.url.toString();
          if (u.contains('m.maoyan.com/apollo/ajax/search')) {
            return http.Response(
              jsonEncode({
                'movies': {
                  'list': [
                    {
                      'id': 1246411,
                      'nm': '斗罗大陆2 绝世唐门',
                      'enm': '',
                      'rt': '2018-01-17',
                      'cat': '动画',
                    },
                    {
                      'id': 1441536,
                      'nm': '斗罗大陆 绝世唐门',
                      'enm': '',
                      'rt': '2023-06-17',
                      'cat': '动画,剧集',
                    },
                  ],
                },
              }),
              200,
              headers: const {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (u.contains('m.maoyan.com/ajax/detailmovie?movieId=1441536')) {
            return http.Response(
              jsonEncode({
                'detailMovie': {
                  'nm': '斗罗大陆 绝世唐门',
                  'enm': '',
                  'src': '中国大陆',
                  'oriLang': '国语',
                  'img': 'https://p0.pipi.cn/douluo2_2023_poster.jpg',
                },
              }),
              200,
              headers: const {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (u.contains('v3.sg.media-imdb.com/suggestion/x/')) {
            return http.Response(
              jsonEncode({
                'd': [
                  {
                    'id': 'tt28022382',
                    'l': 'Soul Land 2: The Peerless Tang Clan',
                    'qid': 'tvSeries',
                    'y': 2023,
                  },
                ],
              }),
              200,
            );
          }
          if (u.contains('images.metahub.space/background/large/tt28022382/img')) {
            if (req.method == 'HEAD') {
              metahubBgHeadCount++;
              return http.Response(
                '',
                200,
                headers: const {
                  'content-type': 'image/jpeg',
                  'content-length': '1204188',
                },
              );
            }
            metahubBgGetCount++;
            return http.Response('unexpected full GET', 500);
          }
          if (u.contains('images.metahub.space/logo/medium/tt28022382/img')) {
            return http.Response.bytes(validLogo, 200);
          }
          return http.Response('not found', 404);
        });

        final coord = HeroArtworkCoordinator(httpClient: mock);
        final bundle = await coord.resolve(
          title: '斗罗大陆2：绝世唐门2023',
          year: '',
          preferTv: true,
        );
        expect(bundle, isNotNull);
        expect(bundle!.hasVerifiedBackdrop, isTrue);
        expect(bundle.backdropSource, 'metahub');
        expect(
          bundle.backdropUrl,
          'https://images.metahub.space/background/large/tt28022382/img',
        );
        expect(bundle.hasVerifiedPortraitPoster, isTrue);
        expect(bundle.portraitPosterSource, 'maoyan');
        expect(bundle.portraitPosterUrl, 'https://p0.pipi.cn/douluo2_2023_poster.jpg');
        // Verified via fast HEAD without stalling on full JPEG body download!
        expect(metahubBgHeadCount, 1);
        expect(metahubBgGetCount, 0);
        // Chinese-origin donghua must NOT replace Chinese title art with English Metahub logo!
        expect(bundle.hasVerifiedClearLogo, isFalse);
      },
    );

    test(
      'HeroArtworkCoordinator resolves 艺术警探 第二季 (2027) foreign origin via Maoyan Season-1 sibling and unlocks HEAD backdrop + ClearLogo',
      () async {
        final validLogo = _makeSyntheticClearLogoPng(width: 240, height: 64);
        final mock = MockClient((req) async {
          final u = req.url.toString();
          if (u.contains('m.maoyan.com/apollo/ajax/search')) {
            return http.Response(
              jsonEncode({
                'movies': {
                  'list': [
                    {
                      'id': 1570138,
                      'nm': '艺术警探 第一季',
                      'enm': 'Art Detectives Season 1',
                      'rt': '2025-06-09',
                      'cat': '悬疑,犯罪',
                    },
                  ],
                },
              }),
              200,
              headers: const {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (u.contains('m.maoyan.com/ajax/detailmovie?movieId=1570138')) {
            return http.Response(
              jsonEncode({
                'detailMovie': {
                  'nm': '艺术警探 第一季',
                  'enm': 'Art Detectives Season 1',
                  'src': '英国',
                  'oriLang': '英语',
                  'img': 'https://p0.pipi.cn/art_detectives_s1.jpg',
                },
              }),
              200,
              headers: const {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (u.contains('v3-cinemeta.strem.io/catalog/series/top/search=')) {
            return http.Response(
              jsonEncode({
                'metas': [
                  {
                    'imdb_id': 'tt33045989',
                    'name': 'Art Detectives',
                    'releaseInfo': '2025-',
                  },
                ],
              }),
              200,
            );
          }
          if (u.contains('images.metahub.space/background/medium/tt33045989/img') &&
              req.method == 'HEAD') {
            return http.Response(
              '',
              200,
              headers: const {
                'content-type': 'image/jpeg',
                'content-length': '1374080',
              },
            );
          }
          if (u.contains('images.metahub.space/logo/medium/tt33045989/img')) {
            return http.Response.bytes(validLogo, 200);
          }
          return http.Response('not found', 404);
        });

        final coord = HeroArtworkCoordinator(httpClient: mock);
        final bundle = await coord.resolve(
          title: '艺术警探 第二季',
          year: '2027',
          preferTv: true,
        );
        expect(bundle, isNotNull);
        expect(bundle!.hasVerifiedBackdrop, isTrue);
        expect(bundle.backdropSource, 'metahub');
        expect(bundle.hasVerifiedClearLogo, isTrue);
        expect(bundle.clearLogoSource, 'metahub');
        expect(bundle.hasVerifiedPortraitPoster, isTrue);
        expect(bundle.portraitPosterSource, 'maoyan');
      },
    );

    testWidgets(
      'WindowsCinemaTitleArt keeps drop shadows outside ShaderMask so non-ClearLogo titles never render a faint box',
      (tester) async {
        await tester.pumpWidget(
          const MaterialApp(
            home: Scaffold(
              backgroundColor: Color(0xFF0E0D0C),
              body: Center(
                child: WindowsCinemaTitleArt(
                  title: '宝珠',
                  semanticsKeySuffix: 'shadow-check',
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final sheenFinder = find.byKey(
          const ValueKey<String>('win-hero-title-sheen-shadow-check'),
        );
        expect(sheenFinder, findsOneWidget);
        final sheenMask = tester.widget<ShaderMask>(sheenFinder);
        final sheenText = sheenMask.child! as Text;
        // Shadows MUST NOT be inside ShaderMask (prevents BlendMode.srcIn ghost box)
        expect(sheenText.style?.shadows, isNull);

        // Separate dark drop-shadow text sits outside ShaderMask under ExcludeSemantics
        final shadowTexts = tester
            .widgetList<Text>(find.text('宝珠'))
            .where((t) => (t.style?.shadows?.isNotEmpty ?? false))
            .toList();
        expect(shadowTexts, hasLength(1));
      },
    );

    testWidgets(
      'Windows Settings left nav scales width, font size, and item spacing with window size',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        tester.view.devicePixelRatio = 1.0;

        final storage = await initTestStorage();
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);
        final client = _OverhaulFixtureClient(const [
          CmsVideo(id: 'v1', title: '宝珠', year: '2026'),
        ]);

        Future<({double navW, double fontSize, double rowDeltaY})> measureAt(
          Size size,
        ) async {
          tester.view.physicalSize = size;
          await tester.pumpWidget(
            WindowsAppearanceScope(
              controller: appearance,
              child: MaterialApp(
                home: AdaptiveShell(
                  storage: storage,
                  client: client,
                  onSetPreventCloseForTest: (_) async {},
                ),
              ),
            ),
          );
          await tester.pumpAndSettle();
          await tester.tap(find.byKey(const ValueKey('win-nav-settings')));
          await tester.pumpAndSettle();
          expect(tester.takeException(), isNull);

          final navRect = tester.getRect(
            find.byKey(const ValueKey('windows-settings-nav-pane')),
          );
          final firstBtn = find.byKey(const ValueKey('win-settings-nav-背景与外观'));
          final secondBtn = find.byKey(const ValueKey('win-settings-nav-TMDB 与海报'));
          final labelText = tester.widget<Text>(
            find.descendant(of: firstBtn, matching: find.text('背景与外观')),
          );
          final r1 = tester.getRect(firstBtn);
          final r2 = tester.getRect(secondBtn);
          return (
            navW: navRect.width,
            fontSize: labelText.style?.fontSize ?? 0.0,
            rowDeltaY: r2.top - r1.top,
          );
        }

        final compact = await measureAt(const Size(720, 520));
        final roomy = await measureAt(const Size(1600, 960));

        expect(roomy.navW, greaterThan(compact.navW + 40.0));
        expect(roomy.fontSize, greaterThanOrEqualTo(15.5));
        expect(roomy.fontSize, greaterThan(compact.fontSize + 1.5));
        expect(roomy.rowDeltaY, greaterThan(compact.rowDeltaY + 10.0));

        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
      },
    );

    test(
      'PosterLoader.parseTmdbSeasonEpisodes extracts zh-CN titles, synopses & w780 stills while ignoring generic counters and preserving Chinese over English',
      () {
        final parsed = PosterLoader.parseTmdbSeasonEpisodes(
          {
            'episodes': [
              {
                'episode_number': 1,
                'name': '初入林府',
                'overview': '沈嘉兰家族蒙冤流放，隐忍步入林府探寻真相。',
                'still_path': '/ep1_still.jpg',
              },
              {
                'episode_number': 2,
                'name': '第 2 集',
                'overview': '林锦岐暗中试探嘉兰身世。',
                'still_path': '/ep2_still.jpg',
              },
            ],
          },
          imageBaseUrl: 'https://img-proxy.example.com',
        );
        expect(parsed[1]?.cleanSubtitle, '初入林府');
        expect(parsed[1]?.summary, '沈嘉兰家族蒙冤流放，隐忍步入林府探寻真相。');
        expect(parsed[1]?.coverUrl, 'https://img-proxy.example.com/t/p/w780/ep1_still.jpg');
        // Generic counter title is stripped from cleanSubtitle
        expect(parsed[2]?.cleanSubtitle, isEmpty);
        expect(parsed[2]?.summary, '林锦岐暗中试探嘉兰身世。');

        // Merging an English Cinemeta fallback MUST NOT overwrite Chinese title/summary
        final merged = parsed[1]!.mergeWith(
          title: 'Episode 1',
          summary: 'English fallback overview',
          coverUrl: 'https://fallback.example/1/w780.jpg',
          overwriteExisting: false,
        );
        expect(merged.cleanSubtitle, '初入林府');
        expect(merged.summary, '沈嘉兰家族蒙冤流放，隐忍步入林府探寻真相。');
        expect(merged.coverUrl, 'https://img-proxy.example.com/t/p/w780/ep1_still.jpg');
      },
    );

    testWidgets(
      'Windows Detail still-cards mode renders scraped episode subtitle + synopsis, and wide Hero keeps portrait fallback alive when scraped Douban backdrop fails',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        tester.view.physicalSize = const Size(1280, 800);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);

        final storage = await initTestStorage();
        await tester.runAsync(() async {
          await storage.setWindowsEpisodeViewMode('cards');
          await storage.saveSeriesScrapeOverride(
            'site_s1',
            'vid_lxrg',
            const SeriesScrapeOverride(
              matchedTitle: '兰香如故',
              matchedYear: '2026',
              source: 'douban',
              subjectId: '36543210',
              isTv: true,
              posterUrl: 'https://p0.pipi.cn/lxrg_poster.jpg',
              backdropUrl: 'https://img9.doubanio.com/view/photo/l/public/p999.jpg',
              synopsis: '沈嘉兰与林锦岐的命运纠葛。',
              doubanScore: 7.6,
            ),
          );
        });

        PosterLoader.seedEpisodeMetaForTest(
          '兰香如故',
          const {
            1: EpisodeRealMeta(
              episodeNumber: 1,
              title: '初入林府',
              summary: '沈嘉兰家族蒙冤，忍辱步入林府查明旧案。这是一段超过三行的超长剧情简介用于验证剧照卡片底部高度是否完全一致，绝不会因为文字行数的多少而高低参差不齐。',
            ),
            2: EpisodeRealMeta(
              episodeNumber: 2,
              title: '暗潮初涌',
              summary: '短简介。',
            ),
          },
        );

        const site = CmsSite(
          key: 'site_s1',
          name: '测试源',
          type: 1,
          api: 'https://owned.invalid/api',
        );
        const video = CmsVideo(
          id: 'vid_lxrg',
          title: '兰香如故',
          year: '2026',
          poster: 'https://p0.pipi.cn/lxrg_poster.jpg',
          lines: [
            CmsLine(
              name: '夸克网盘',
              episodes: [
                CmsEpisode(name: '第1集', url: 'https://owned.invalid/1.mp4'),
                CmsEpisode(name: '第2集', url: 'https://owned.invalid/2.mp4'),
                CmsEpisode(name: '第3集', url: 'https://owned.invalid/3.mp4'),
              ],
            ),
          ],
        );
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);

        await tester.pumpWidget(
          WindowsAppearanceScope(
            controller: appearance,
            child: MaterialApp(
              home: DetailScreen(
                site: site,
                initialVideo: video,
                storage: storage,
                client: _OverhaulFixtureClient(const [video]),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Wide Detail Hero keeps WindowsLandscapePortraitFallback mounted underneath
        // network backdrop so even a failing Douban/CDN backdrop NEVER leaves a blank Hero!
        expect(
          find.byKey(const ValueKey('windows-detail-landscape-fallback')),
          findsOneWidget,
        );

        // Scraped episode subtitles & plot synopses render cleanly in 剧照 (cards) mode!
        expect(find.byKey(const ValueKey('win-ep-title-1')), findsOneWidget);
        expect(find.text('初入林府'), findsOneWidget);
        expect(find.byKey(const ValueKey('win-ep-synopsis-1')), findsOneWidget);
        expect(find.text('暗潮初涌'), findsOneWidget);
        expect(find.text('短简介。'), findsOneWidget);

        // All 3 still cards (3-line synopsis, 1-line synopsis, 0-synopsis) MUST share identical height!
        final r1 = tester.getRect(find.byKey(const ValueKey('ep_card_0_0')));
        final r2 = tester.getRect(find.byKey(const ValueKey('ep_card_0_1')));
        final r3 = tester.getRect(find.byKey(const ValueKey('ep_card_0_2')));
        expect(r2.height, closeTo(r1.height, 0.5));
        expect(r3.height, closeTo(r1.height, 0.5));

        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
      },
    );
  });
}
