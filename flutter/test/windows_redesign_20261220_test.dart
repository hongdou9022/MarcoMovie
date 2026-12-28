// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:image/image.dart' as img;
import 'package:marco_movie/core/artwork/canonical_artwork_matcher.dart';
import 'package:marco_movie/core/artwork/hero_artwork_coordinator.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/ohos_runtime.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/apple_theme.dart';
import 'package:marco_movie/ui/player/desktop_player_hud.dart';
import 'package:marco_movie/ui/player/skip_countdown.dart';
import 'package:marco_movie/ui/player/sleep_timer.dart';
import 'package:marco_movie/ui/player/speed_capsule.dart';
import 'package:marco_movie/ui/windows/windows_fluent_tokens.dart';
import 'package:marco_movie/ui/windows/windows_hero_stage.dart';
import 'package:marco_movie/ui/windows/windows_live_workspace.dart';
import 'package:marco_movie/ui/windows/windows_nav_rail.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:marco_movie/ui/windows_title_bar.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'test_storage_helper.dart';

Uint8List _makeSyntheticClearLogoPng({
  required int width,
  required int height,
  int pad = 16,
}) {
  final image = img.Image(width: width, height: height, numChannels: 4);
  img.fill(image, color: img.ColorRgba8(0, 0, 0, 0));
  for (var y = pad; y < height - pad; y++) {
    for (var x = pad; x < width - pad; x++) {
      final isStroke = ((x - pad) % 14) < 6 || ((y - pad) % 18) < 5;
      if (isStroke) {
        image.setPixelRgba(x, y, 250, 244, 232, 255);
      }
    }
  }
  return Uint8List.fromList(img.encodePng(image));
}

class _RedesignFixtureClient extends CmsClient {
  static const _video = CmsVideo(
    id: 'one',
    title: '海边的光',
    year: '2026',
    remarks: '更新至 2 集',
    description: '海风与晨光，记录城市里平静的一天。',
    lines: [
      CmsLine(
        name: '主线路',
        episodes: [
          CmsEpisode(name: '第 1 集', url: 'https://owned.invalid/1.mp4'),
        ],
      ),
    ],
  );

  @override
  Future<(List<CmsCategory>, CmsListing)> fetchHome(CmsSite site) async => (
        const [CmsCategory(id: '1', name: '电影')],
        const CmsListing(videos: [_video]),
      );

  @override
  Future<CmsListing> fetchCategory(
    CmsSite site,
    String id,
    int page, {
    List<String> childIds = const [],
    CmsFilter? filter,
  }) async =>
      const CmsListing(videos: [_video], sourceFiltered: true);

  @override
  Future<CmsListing> fetchSearch(
    CmsSite site,
    String keyword, {
    int page = 1,
  }) async =>
      CmsListing(videos: keyword.contains('海边') ? const [_video] : const []);

  @override
  Future<(CmsSite, CmsVideo)> playableDetail(
    CmsSite source,
    CmsVideo item,
    Iterable<CmsSite> candidates, {
    bool forceRefresh = false,
  }) async =>
      (source, _video);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Item 3: Zero-config Home Hero ClearLogo (艺术字) & stacked CJK titles', () {
    test(
      'StrictClearLogoVerifier accepts stacked CJK calligraphy titles when allowCompactTitleLogo is enabled',
      () {
        final stackedCjkPng = _makeSyntheticClearLogoPng(
          width: 140,
          height: 150,
          pad: 14,
        );
        expect(StrictClearLogoVerifier.verifyAndTrim(stackedCjkPng), isNull);

        final verified = StrictClearLogoVerifier.verifyAndTrim(
          stackedCjkPng,
          allowCompactTitleLogo: true,
        );
        expect(verified, isNotNull);
        expect(verified!.width, greaterThanOrEqualTo(84));
      },
    );

    test(
      'HeroArtworkCoordinator fetches verified ClearLogo via public TMDB gallery with ZERO API key configured',
      () async {
        final tmp = await Directory.systemTemp.createTemp('marco_public_tmdb_');
        addTearDown(() async {
          if (await tmp.exists()) await tmp.delete(recursive: true);
        });

        final validLogoPng = _makeSyntheticClearLogoPng(
          width: 340,
          height: 120,
          pad: 16,
        );
        final requestedUrls = <String>[];

        final mockClient = MockClient((req) async {
          final u = req.url.toString();
          requestedUrls.add(u);

          if (u.contains('www.themoviedb.org/search/tv')) {
            return http.Response(
              '''
              <html><body>
                <div id="tv_results" class="search_results tv">
                  <div class="results">
                    <div class="card v4 tight">
                      <div class="title">
                        <a class="result" data-media-type="tv" href="/tv/258910-sui-sui-chen-xiang">
                          <h2>岁岁沉香</h2>
                        </a>
                        <span class="release_date">2026年05月01日</span>
                      </div>
                    </div>
                  </div>
                </div>
              </body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }

          if (u.contains('www.themoviedb.org/tv/258910/images/logos')) {
            return http.Response(
              '''
              <html><body>
                <ul class="images logos">
                  <li>
                    <input data-kind="title_logo" data-language="zh" data-region="CN" />
                    <div class="image_content">
                      <a class="image" href="https://media.themoviedb.org/t/p/original/suisui_zh_logo.svg">
                        <img src="https://media.themoviedb.org/t/p/w500/suisui_zh_logo.png" />
                      </a>
                    </div>
                  </li>
                </ul>
              </body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }

          if (u.contains('www.themoviedb.org/tv/258910/images/backdrops')) {
            return http.Response(
              '''
              <html><body>
                <ul class="images backdrops">
                  <li>
                    <div class="image_content">
                      <a class="image" href="https://media.themoviedb.org/t/p/original/suisui_backdrop.jpg">
                        <img src="https://media.themoviedb.org/t/p/w533_and_h300_bestv2/suisui_backdrop.jpg" />
                      </a>
                    </div>
                  </li>
                </ul>
              </body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }

          if (u.contains('www.themoviedb.org/tv/258910/images/posters')) {
            return http.Response(
              '''
              <html><body>
                <ul class="images posters">
                  <li>
                    <div class="image_content">
                      <a class="image" href="https://media.themoviedb.org/t/p/original/suisui_poster.jpg">
                        <img src="https://media.themoviedb.org/t/p/w220_and_h330_face/suisui_poster.jpg" />
                      </a>
                    </div>
                  </li>
                </ul>
              </body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }

          if (u.endsWith('/t/p/w500/suisui_zh_logo.png')) {
            return http.Response.bytes(validLogoPng, 200);
          }

          return http.Response('not found', 404);
        });

        final coordinator = HeroArtworkCoordinator(httpClient: mockClient);
        await coordinator.configureStorage(tmp);
        // Deliberately NO TMDB API key configured!
        coordinator.updateTmdbConfig(const TmdbUserConfig());

        final bundle = await coordinator.resolve(
          title: '岁岁沉香',
          year: '2026',
          preferTv: true,
        );

        expect(bundle, isNotNull);
        expect(bundle!.hasVerifiedClearLogo, isTrue);
        expect(bundle.clearLogoSource, 'tmdb_public');
        expect(
          bundle.backdropUrl,
          'https://image.tmdb.org/t/p/w1280/suisui_backdrop.jpg',
        );
        expect(
          bundle.portraitPosterUrl,
          'https://image.tmdb.org/t/p/w780/suisui_poster.jpg',
        );
        expect(
          requestedUrls.any((u) => u.contains('/tv/258910/images/logos')),
          isTrue,
        );
        expect(
          requestedUrls.any((u) => u.contains('/tv/258910/images/backdrops')),
          isTrue,
        );
        expect(
          requestedUrls.any((u) => u.contains('/tv/258910/images/posters')),
          isTrue,
        );
        expect(
          requestedUrls.any((u) => u.endsWith('/t/p/w500/suisui_zh_logo.png')),
          isTrue,
        );
      },
    );

    test(
      'CanonicalArtworkMatcher strips source/line/quality prefixes & suffixes without damaging real show names',
      () {
        expect(
          CanonicalArtworkMatcher.cleanTitle(
            '玩偶剧集 不为人知的故事 更新至',
            siteName: '❤玩偶|4K❤',
          ),
          '不为人知的故事',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle(
            '臻彩视界 欢迎来龙餐馆（臻彩） 4K HDR 60帧',
            siteName: '❤玩偶|4K❤',
          ),
          '欢迎来龙餐馆',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('疾风劲草 (臻彩)'),
          '疾风劲草',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('玩偶剧集｜唐朝诡事录 4K 杜比视界 60fps'),
          '唐朝诡事录',
        );
        // Real titles containing words like "闪电" or standalone numeric titles must stay intact
        expect(
          CanonicalArtworkMatcher.cleanTitle('闪电侠 4K HDR'),
          '闪电侠',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('2012'),
          '2012',
        );
        // Adversarial edge cases: bracketed real titles, embedded years, CJK words, underscores, dots, HDR10+, emoji selectors
        expect(
          CanonicalArtworkMatcher.cleanTitle('【我推的孩子】'),
          '我推的孩子',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('【我推的孩子】 第二季'),
          '我推的孩子 第二季',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('[REC]'),
          'REC',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('请回答1988'),
          '请回答1988',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('神奇女侠1984'),
          '神奇女侠1984',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('4K人生'),
          '4K人生',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('犬夜叉 完结篇'),
          '犬夜叉 完结篇',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('杜比'),
          '杜比',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('Mr. Robot 4K'),
          'Mr. Robot',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('玩偶剧集_不为人知的故事'),
          '不为人知的故事',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('流浪地球.4K.HDR.60fps'),
          '流浪地球',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('4K 玩偶剧集 不为人知的故事'),
          '不为人知的故事',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('欢迎来龙餐馆 HDR10+'),
          '欢迎来龙餐馆',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('欢迎来龙餐馆 4KHDR 国语版'),
          '欢迎来龙餐馆',
        );
        expect(
          CanonicalArtworkMatcher.cleanTitle('❤️玩偶剧集 不为人知的故事'),
          '不为人知的故事',
        );
        // Movie remarks like "更新至高清" and genre tags like "喜剧/剧情" must NOT misclassify as TV
        expect(
          HeroArtworkCoordinator.inferPreferTv(
            title: '末日复仇者',
            remarks: '更新至高清',
          ),
          isFalse,
        );
        expect(
          HeroArtworkCoordinator.inferPreferTv(
            title: '喜剧之王',
            tag: '喜剧/剧情',
          ),
          isFalse,
        );
        // Unspaced Chinese sequel digits must be rejected on non-sequel query
        final sequelVerdict = CanonicalArtworkMatcher.evaluate(
          query: CanonicalMediaQuery.parse(title: '流浪地球'),
          candidateTitle: '流浪地球2',
          candidateIsTv: false,
        );
        expect(sequelVerdict.accepted, isFalse);
      },
    );

    test(
      'Public TMDB search parses foreign titles with <span class="title">(Original)</span>, keeps tmdb_public backdrop over Maoyan, and prefetches bytes via ResilientHttpClient',
      () async {
        final tmp = await Directory.systemTemp.createTemp('marco_tmdb_foreign_');
        addTearDown(() async {
          if (await tmp.exists()) await tmp.delete(recursive: true);
        });
        final validLogoPng = _makeSyntheticClearLogoPng(width: 320, height: 110, pad: 14);
        final fakeJpeg = Uint8List.fromList([0xFF, 0xD8, 0xFF, ...List<int>.filled(5000, 0x22)]);

        final mockClient = MockClient((req) async {
          final u = req.url.toString();
          if (u.contains('www.themoviedb.org/search/tv')) {
            return http.Response(
              '''
              <html><body>
                <div id="tv_results" class="search_results tv">
                  <div class="results">
                    <div class="card v4 tight">
                      <div class="title">
                        <a class="result" data-media-type="tv" href="/tv/66732-stranger-things">
                          <h2>怪奇物语 <span class="title">(Stranger Things)</span></h2>
                        </a>
                        <span class="release_date">2016年07月15日</span>
                      </div>
                    </div>
                  </div>
                </div>
              </body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }
          if (u.contains('/tv/66732/images/logos')) {
            return http.Response(
              '''
              <html><body><ul class="images logos"><li>
                <input data-kind="title_logo" data-language="zh" data-region="CN" />
                <div class="image_content"><a class="image" href="https://media.themoviedb.org/t/p/original/st_zh.png"></a></div>
              </li></ul></body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }
          if (u.contains('/tv/66732/images/backdrops')) {
            return http.Response(
              '''
              <html><body>
                <div class="header"><div class="image_content"><a class="image" href="https://media.themoviedb.org/t/p/original/wrong_header_poster.jpg"></a></div></div>
                <ul class="images backdrops"><li>
                  <div class="image_content"><a class="image" href="https://media.themoviedb.org/t/p/original/st_wide_bg.jpg"></a></div>
                </li></ul>
              </body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }
          if (u.contains('/tv/66732/images/posters')) {
            return http.Response(
              '''
              <html><body><ul class="images posters"><li>
                <div class="image_content"><a class="image" href="https://media.themoviedb.org/t/p/original/st_vert_poster.jpg"></a></div>
              </li></ul></body></html>
              ''',
              200,
              headers: const {'content-type': 'text/html; charset=utf-8'},
            );
          }
          if (u.endsWith('/t/p/w500/st_zh.png')) {
            return http.Response.bytes(validLogoPng, 200);
          }
          if (u.endsWith('/t/p/w1280/st_wide_bg.jpg') ||
              u.endsWith('/t/p/w780/st_vert_poster.jpg')) {
            return http.Response.bytes(fakeJpeg, 200);
          }
          return http.Response('not found', 404);
        });

        final coordinator = HeroArtworkCoordinator(httpClient: mockClient);
        await coordinator.configureStorage(tmp);
        coordinator.updateTmdbConfig(const TmdbUserConfig());

        final bundle = await coordinator.resolve(
          title: '怪奇物语',
          year: '2016',
          preferTv: true,
        );
        expect(bundle, isNotNull);
        expect(bundle!.backdropSource, 'tmdb_public');
        expect(bundle.backdropUrl, 'https://image.tmdb.org/t/p/w1280/st_wide_bg.jpg');
        expect(bundle.backdropMemoryBytes, isNotNull);
        expect(bundle.portraitPosterUrl, 'https://image.tmdb.org/t/p/w780/st_vert_poster.jpg');
        expect(bundle.portraitPosterMemoryBytes, isNotNull);
        expect(bundle.hasVerifiedClearLogo, isTrue);
      },
    );

    test(
      'WindowsHeroOrientation switches cleanly between landscape backdrop and vertical portrait by container geometry',
      () {
        // Wide desktop cinema stage -> landscape backdrop
        expect(
          WindowsHeroOrientation.shouldUsePortrait(
            containerWidth: 1280,
            containerHeight: 580,
            viewportSize: const Size(1280, 800),
          ),
          isFalse,
        );
        // Narrow/vertical window -> portrait poster
        expect(
          WindowsHeroOrientation.shouldUsePortrait(
            containerWidth: 620,
            containerHeight: 560,
            viewportSize: const Size(620, 920),
          ),
          isTrue,
        );
        // Ultra-wide short banner (e.g. 660x302 = 2.19:1) must NEVER stretch portrait
        expect(
          WindowsHeroOrientation.shouldUsePortrait(
            containerWidth: 660,
            containerHeight: 302,
            viewportSize: const Size(660, 520),
          ),
          isFalse,
        );
      },
    );

    testWidgets(
      'WindowsSplitCinemaHero renders with zero RenderFlex overflow across 720x520, 620x520, 900x700, 1280x800, 1920x1080',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        final storage = await initTestStorage();
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);
        const site = CmsSite(key: 'demo', name: '❤玩偶|4K❤', type: 1, api: 'https://demo.invalid');
        const entries = [
          WindowsHeroEntry(
            id: 'h1',
            site: site,
            video: CmsVideo(
              id: 'v1',
              title: '臻彩视界 欢迎来龙餐馆（臻彩） 4K HDR 60帧',
              year: '2026',
              remarks: '更新至12集',
              description: '一段跨越山海的温暖餐馆故事。',
            ),
            badge: '今日焦点',
          ),
          WindowsHeroEntry(
            id: 'h2',
            site: site,
            video: CmsVideo(
              id: 'v2',
              title: '末日复仇者',
              year: '2026',
              remarks: '更新至高清',
            ),
            badge: '精选推荐',
          ),
        ];

        for (final size in const [
          Size(720, 520),
          Size(620, 520),
          Size(900, 700),
          Size(1280, 800),
          Size(1920, 1080),
        ]) {
          await tester.binding.setSurfaceSize(size);
          final heroH = size.height < 620 ? 318.0 : (size.height * 0.65).clamp(470.0, 650.0);
          await tester.pumpWidget(
            MaterialApp(
              builder: (_, child) => WindowsAppearanceScope(
                controller: appearance,
                child: child!,
              ),
              home: Scaffold(
                body: WindowsSplitCinemaHero(
                  entries: entries,
                  height: heroH,
                  edgeToEdge: true,
                  leftOverlayClearance: 88,
                  topOverlayClearance: 46,
                  isPrivate: false,
                  storage: storage,
                  onPlay: (_) {},
                  onOpenDetail: (_) {},
                  onToggleFavorite: (_) {},
                ),
              ),
            ),
          );
          await tester.pump();
          expect(tester.takeException(), isNull, reason: 'Overflow at $size');
        }
        await tester.binding.setSurfaceSize(null);
      },
    );
  });

  group('Items 5 & 6: Brand visual asset in title bar & global Ctrl+F floating search', () {
    testWidgets(
      'WindowsTitleBar renders brand visual asset image and removes permanent top search bar',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        await tester.binding.setSurfaceSize(const Size(1280, 760));
        addTearDown(() => tester.binding.setSurfaceSize(null));

        final appearance = WindowsAppearance(Directory.systemTemp)
          ..preview(theme: 'light');
        addTearDown(appearance.dispose);

        await tester.pumpWidget(
          MaterialApp(
            builder: (_, child) => WindowsAppearanceScope(
              controller: appearance,
              child: child!,
            ),
            home: Scaffold(
              body: WindowsTitleBar(
                isMaximized: false,
                isFocused: true,
                onMinimize: () {},
                onToggleMaximize: () {},
                onClose: () {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final brandFinder = find.byKey(const ValueKey('home-brand-logo'));
        expect(brandFinder, findsOneWidget);
        expect(
          find.descendant(of: brandFinder, matching: find.byType(Image)),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: brandFinder,
            matching: find.text('Marco Movie'),
          ),
          findsNothing,
        );

        final lightImage = tester.widget<Image>(
          find.descendant(of: brandFinder, matching: find.byType(Image)),
        );
        // On Windows, native full-res PNG + mipmap filtering keeps the wordmark
        // razor-sharp without software codec downscale blur.
        expect(lightImage.image, isA<AssetImage>());
        expect((lightImage.height ?? 0), greaterThanOrEqualTo(32));
        expect(
          (lightImage.image as AssetImage).assetName,
          'assets/brand-horizontal-light.png',
        );

        // Permanent top search pill is removed
        expect(
          find.byKey(const ValueKey('win-titlebar-search')),
          findsNothing,
        );

        // Dark theme switches to brand-horizontal-dark.png
        appearance.preview(theme: 'dark');
        await tester.pumpAndSettle();
        final darkImage = tester.widget<Image>(
          find.descendant(of: brandFinder, matching: find.byType(Image)),
        );
        final darkProvider = darkImage.image is ResizeImage
            ? (darkImage.image as ResizeImage).imageProvider
            : darkImage.image;
        expect(
          (darkProvider as AssetImage).assetName,
          'assets/brand-horizontal-dark.png',
        );
      },
    );

    testWidgets(
      'Ctrl+F opens standalone floating search bar and submitting expands smoothly into Search page',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        await tester.binding.setSurfaceSize(const Size(1280, 800));
        addTearDown(() => tester.binding.setSurfaceSize(null));

        SharedPreferences.setMockInitialValues({});
        final storage = await initTestStorage();
        await tester.runAsync(() => storage.saveConfig(jsonEncode({
              'sites': [
                {
                  'key': 'owned',
                  'name': '演示站',
                  'type': 1,
                  'api': 'https://owned.invalid/api',
                },
              ],
            })));

        final client = _RedesignFixtureClient();
        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);

        await tester.pumpWidget(
          MaterialApp(
            navigatorObservers: [WindowsModalRouteObserver()],
            builder: (_, child) => WindowsAppearanceScope(
              controller: appearance,
              child: WindowsImmersiveFrame(child: child!),
            ),
            home: AdaptiveShell(
              storage: storage,
              client: client,
              onSetPreventCloseForTest: (_) async {},
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('win-titlebar-search')),
          findsNothing,
        );
        expect(
          find.byKey(const ValueKey('windows-floating-search-overlay')),
          findsNothing,
        );

        // Adversarial H1: DetailScreen sets darkSurfaceDepth=1 (playerSurfaceDepth=0);
        // Ctrl+F MUST still open cleanly when hosted above Navigator (C1 local Overlay).
        WindowsImmersiveFrame.darkSurfaceDepth.value = 1;
        addTearDown(() => WindowsImmersiveFrame.darkSurfaceDepth.value = 0);

        // Press Ctrl+F globally
        await tester.sendKeyDownEvent(LogicalKeyboardKey.controlLeft);
        await tester.sendKeyDownEvent(LogicalKeyboardKey.keyF);
        await tester.sendKeyUpEvent(LogicalKeyboardKey.keyF);
        await tester.sendKeyUpEvent(LogicalKeyboardKey.controlLeft);
        await tester.pumpAndSettle();

        // Typing text + tapping clear icon inside local Overlay host must NEVER throw
        await tester.enterText(
          find.byKey(const ValueKey('windows-floating-search-input')),
          '临时词',
        );
        await tester.pump();
        expect(tester.takeException(), isNull);
        await tester.tap(find.byTooltip('清空'));
        await tester.pump();
        expect(tester.takeException(), isNull);

        expect(
          find.byKey(const ValueKey('windows-floating-search-overlay')),
          findsOneWidget,
        );
        final floatingInput =
            find.byKey(const ValueKey('windows-floating-search-input'));
        expect(floatingInput, findsOneWidget);

        // Enter keyword & submit -> animates into Search page and runs search
        await tester.enterText(floatingInput, '海边');
        await tester.tap(
          find.byKey(const ValueKey('windows-floating-search-submit')),
        );
        // Frame 1 completes endOfFrame and starts _expandCtrl.forward()
        await tester.pump();
        // Frame 2 initializes the Ticker start time
        await tester.pump(const Duration(milliseconds: 16));
        // Frame 3 advances mid-way through the 320ms bar->page morph animation
        await tester.pump(const Duration(milliseconds: 120));
        expect(
          find.byKey(const ValueKey('windows-floating-search-expand-veil')),
          findsOneWidget,
        );

        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('windows-floating-search-overlay')),
          findsNothing,
        );
        expect(
          find.byKey(const ValueKey('windows-search-input')),
          findsOneWidget,
        );
        expect(find.text('海边的光'), findsOneWidget);

        // Press Ctrl+F again and dismiss cleanly with Esc
        await tester.sendKeyDownEvent(LogicalKeyboardKey.controlLeft);
        await tester.sendKeyDownEvent(LogicalKeyboardKey.keyF);
        await tester.sendKeyUpEvent(LogicalKeyboardKey.keyF);
        await tester.sendKeyUpEvent(LogicalKeyboardKey.controlLeft);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('windows-floating-search-overlay')),
          findsOneWidget,
        );

        await tester.sendKeyEvent(LogicalKeyboardKey.escape);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('windows-floating-search-overlay')),
          findsNothing,
        );

        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pump(const Duration(seconds: 1));
      },
    );
  });

  group('Item 4: Reorganized Live TV PC desktop workspace', () {
    testWidgets(
      'WindowsLiveWorkspace disambiguates duplicate sources, groups controls, and switches categories/channels',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        await tester.binding.setSurfaceSize(const Size(1360, 820));
        addTearDown(() => tester.binding.setSurfaceSize(null));

        final sources = [
          const LiveSource(
            name: 'Kimentanm',
            url: 'https://alpha.example.invalid/live.m3u',
          ),
          const LiveSource(
            name: 'Kimentanm',
            url: 'https://beta.example.invalid/live.m3u',
          ),
          const LiveSource(
            name: '综合直播',
            url: 'https://gamma.example.invalid/live.m3u',
          ),
        ];

        final labels = WindowsLiveWorkspace.disambiguatedSourceLabels(sources);
        expect(labels[0], contains('Kimentanm #1'));
        expect(labels[1], contains('Kimentanm #2'));
        expect(labels[2], '综合直播');

        const cctv1 = LiveChannel(
          name: 'CCTV1',
          group: '央视',
          urls: [
            'https://stream1.invalid/cctv1.m3u8',
            'https://stream2.invalid/cctv1.m3u8',
          ],
        );
        const hunan = LiveChannel(
          name: '湖南卫视',
          group: '卫视',
          urls: ['https://stream1.invalid/hunan.m3u8'],
        );
        const groups = [
          LiveGroup(name: '全部', channels: [cctv1, hunan]),
          LiveGroup(name: '央视', channels: [cctv1]),
          LiveGroup(name: '卫视', channels: [hunan]),
        ];

        var selectedSource = 0;
        var selectedGroup = 0;
        LiveChannel? activeChannel;
        var activeLine = 0;
        var searchQuery = '';
        var importTapped = false;
        var probeTapped = false;
        var manageTapped = false;
        final ctrl = TextEditingController();
        addTearDown(ctrl.dispose);

        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);

        await tester.pumpWidget(
          MaterialApp(
            builder: (_, child) => WindowsAppearanceScope(
              controller: appearance,
              child: child!,
            ),
            home: StatefulBuilder(
              builder: (context, setState) => Scaffold(
                body: WindowsLiveWorkspace(
                  horizontalPadding: 24,
                  sources: sources,
                  selectedSourceIndex: selectedSource,
                  displayGroups: groups,
                  selectedGroupIndex: selectedGroup,
                  searchController: ctrl,
                  searchQuery: searchQuery,
                  loading: false,
                  probing: false,
                  errorMessage: null,
                  activeChannel: activeChannel,
                  activeLineIndex: activeLine,
                  playerWidget: const SizedBox.expand(),
                  onSelectSource: (i) => setState(() => selectedSource = i),
                  onSelectGroup: (i) => setState(() => selectedGroup = i),
                  onSearchChanged: (q) => setState(() => searchQuery = q),
                  onClearSearch: () {
                    ctrl.clear();
                    setState(() => searchQuery = '');
                  },
                  onReloadSource: () {},
                  onPlayChannel: (ch, [line = 0]) => setState(() {
                    activeChannel = ch;
                    activeLine = line;
                  }),
                  onImportSource: () => importTapped = true,
                  onToggleProbe: () => probeTapped = true,
                  onManageSources: () => manageTapped = true,
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('windows-live-source-picker')),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('windows-live-source-picker')),
            matching: find.textContaining('Kimentanm #1'),
          ),
          findsOneWidget,
        );
        expect(find.byType(BackdropFilter), findsNothing);

        await tester.tap(find.text('独立导入'));
        await tester.tap(find.text('测速归类'));
        await tester.tap(find.text('管理来源'));
        expect(importTapped, isTrue);
        expect(probeTapped, isTrue);
        expect(manageTapped, isTrue);

        await tester.tap(
          find.byKey(const ValueKey('windows-live-source-picker')),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.textContaining('Kimentanm #2').last);
        await tester.pumpAndSettle();
        expect(selectedSource, 1);

        expect(
          find.byKey(const ValueKey('windows-live-category-rail')),
          findsOneWidget,
        );
        await tester.tap(
          find.descendant(
            of: find.byKey(const ValueKey('windows-live-category-rail')),
            matching: find.text('卫视'),
          ),
        );
        await tester.pumpAndSettle();
        expect(selectedGroup, 2);
        expect(find.text('湖南卫视'), findsOneWidget);

        await tester.tap(
          find.descendant(
            of: find.byKey(const ValueKey('windows-live-category-rail')),
            matching: find.text('央视'),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(
          find.descendant(
            of: find.byKey(const PageStorageKey('windows-live-channels')),
            matching: find.text('CCTV1'),
          ),
        );
        await tester.pumpAndSettle();
        expect(activeChannel?.name, 'CCTV1');
        expect(find.text('线路 2'), findsOneWidget);
        await tester.tap(find.text('线路 2'));
        await tester.pumpAndSettle();
        expect(activeLine, 1);
      },
    );
  });

  group('Item 2: Zero Liquid Glass residue across Windows surfaces & player overlays', () {
    testWidgets(
      'Shared glass widgets, docked nav rail, and player overlays render solid Fluent 2 with zero BackdropFilter on Windows',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        await tester.binding.setSurfaceSize(const Size(1280, 800));
        addTearDown(() => tester.binding.setSurfaceSize(null));

        final appearance = WindowsAppearance(Directory.systemTemp);
        addTearDown(appearance.dispose);

        await tester.pumpWidget(
          MaterialApp(
            builder: (_, child) => WindowsAppearanceScope(
              controller: appearance,
              child: child!,
            ),
            home: Scaffold(
              body: Row(
                children: [
                  WindowsFluentNavRail(
                    activePage: 'home',
                    expanded: false,
                    activeSiteName: '演示站',
                    activeSiteHealthy: true,
                    hasDepots: false,
                    activeDownloadCount: 0,
                    onSelectPage: (_) {},
                    onToggleExpanded: () {},
                    onOpenSourcePicker: () {},
                    onOpenDepotPicker: null,
                    onOpenSourceHealth: () {},
                    onOpenAppearance: () {},
                  ),
                  Expanded(
                    child: SingleChildScrollView(
                      padding: const EdgeInsets.all(16),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const GlassworkBackdrop(
                            radius: 12,
                            child: Padding(
                              padding: EdgeInsets.all(8),
                              child: Text('Backdrop'),
                            ),
                          ),
                          const LiquidGlass(
                            padding: EdgeInsets.all(8),
                            child: Text('LiquidGlass'),
                          ),
                          const AppleGlassSurface(
                            padding: EdgeInsets.all(8),
                            child: Text('AppleGlassSurface'),
                          ),
                          AppleCapsuleButton(
                            label: '重试播放',
                            primary: true,
                            onPressed: () {},
                          ),
                          const DesktopScrubPreviewCapsule(
                            direction: 1,
                            targetTimeText: '00:12:30',
                            deltaText: '+30s',
                            speedSecPerSec: 15,
                            isHoldPreview: true,
                          ),
                          SkipCountdownOverlay(
                            kind: SkipCountdownKind.intro,
                            remainingSeconds: 3,
                            progress: 0.5,
                            onSkipNow: () {},
                            onCancel: () {},
                          ),
                          SleepTimerWarningBanner(
                            remainingSeconds: 18,
                            onExtend15m: () {},
                            onCancel: () {},
                          ),
                          const PlayerSpeedCapsule(
                            mode: SpeedCapsuleMode.boosting,
                            speed: 2.0,
                            detents: [1.25, 1.5, 2.0, 3.0],
                            activeDetentIndex: 2,
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Base scrolling ceramic surfaces (GlassworkBackdrop, LiquidGlass,
        // AppleGlassSurface, player badges) have ZERO BackdropFilter; floating
        // capsule nav rail uses restrained frosted ceramic (WinFrostedCeramic)
        // with zero iOS Liquid Glass specular rims.
        for (final baseFinder in [
          find.byType(GlassworkBackdrop),
          find.byType(LiquidGlass),
          find.byType(AppleGlassSurface),
        ]) {
          expect(
            find.descendant(of: baseFinder, matching: find.byType(BackdropFilter)),
            findsNothing,
          );
        }
        expect(find.byType(WinFrostedCeramic), findsWidgets);
        // Floating capsule nav rail stays crisp and removes Source Health / Theme clutter
        final railRect = tester.getRect(
          find.byKey(const ValueKey('windows-fluent-nav-rail')),
        );
        expect(railRect.width, WindowsFluentNavRail.compactWidth);
        expect(find.byKey(const ValueKey('win-nav-health-compact')), findsNothing);
        expect(find.byKey(const ValueKey('win-nav-appearance')), findsNothing);
        expect(find.byKey(const ValueKey('win-nav-source-compact')), findsOneWidget);
        expect(find.byKey(const ValueKey('win-nav-settings')), findsOneWidget);
      },
    );

    testWidgets(
      'Windows Light-theme modal sheet provides dark Theme so ApplePalette text stays high-contrast; HarmonyOS stacked MarcoBrandLogo preserves PNG asset',
      variant: TargetPlatformVariant.only(TargetPlatform.windows),
      (tester) async {
        final appearance = WindowsAppearance(Directory.systemTemp)
          ..preview(theme: 'light');
        addTearDown(appearance.dispose);
        Brightness? observedModalBrightness;

        await tester.pumpWidget(
          MaterialApp(
            theme: ThemeData(brightness: Brightness.light),
            builder: (_, child) => WindowsAppearanceScope(
              controller: appearance,
              child: child!,
            ),
            home: Scaffold(
              body: Builder(
                builder: (ctx) => TextButton(
                  onPressed: () {
                    showAppleModalSheet<void>(
                      context: ctx,
                      title: '检查更新',
                      builder: (modalCtx) {
                        observedModalBrightness =
                            Theme.of(modalCtx).brightness;
                        return const Padding(
                          padding: EdgeInsets.all(16),
                          child: Text('更新内容'),
                        );
                      },
                    );
                  },
                  child: const Text('打开弹窗'),
                ),
              ),
            ),
          ),
        );
        await tester.tap(find.text('打开弹窗'));
        await tester.pumpAndSettle();
        expect(observedModalBrightness, Brightness.dark);

        // Verify HarmonyOS stacked brand logo still uses PNG asset (H4 regression guard)
        OhosRuntime.debugIsOhosOverride = true;
        addTearDown(OhosRuntime.resetForTesting);
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpWidget(
          const MaterialApp(
            home: Center(
              child: MarcoBrandLogo(stacked: true, iconSize: 64),
            ),
          ),
        );
        final ohosBrand = find.byType(MarcoBrandLogo);
        expect(find.descendant(of: ohosBrand, matching: find.byType(Image)), findsOneWidget);
        expect(find.descendant(of: ohosBrand, matching: find.byType(RichText)), findsNothing);
      },
    );

    test(
      'cleanTitle preserves numeric/year-only bracketed titles (1917, (500) Days of Summer) and stays linear on repeated tokens',
      () {
        expect(CanonicalArtworkMatcher.cleanTitle('【1917】'), '1917');
        expect(CanonicalArtworkMatcher.cleanTitle('【1917】 4K'), '1917');
        expect(
          CanonicalArtworkMatcher.cleanTitle('(500) Days of Summer'),
          '(500) Days of Summer',
        );
        expect(CanonicalArtworkMatcher.cleanTitle('沙丘 (2021)'), '沙丘');
        final sw = Stopwatch()..start();
        final pathological = '(${'全集' * 19}!) 片名';
        expect(CanonicalArtworkMatcher.cleanTitle(pathological), contains('片名'));
        sw.stop();
        expect(sw.elapsedMilliseconds, lessThan(200));
      },
    );

    test(
      'HeroArtworkCoordinator skips public TMDB gallery completely when TmdbUserConfig.enabled is false',
      () async {
        var tmdbPublicHits = 0;
        final mockHttp = MockClient((req) async {
          if (req.url.host.contains('themoviedb.org') ||
              req.url.host.contains('tmdb.org')) {
            tmdbPublicHits++;
          }
          return http.Response('{}', 404);
        });
        final coord = HeroArtworkCoordinator(httpClient: mockHttp);
        coord.updateTmdbConfig(const TmdbUserConfig(enabled: false));
        await coord.resolve(
          title: '测试影片',
          year: '2025',
        );
        expect(tmdbPublicHits, 0);
      },
    );
  });
}
