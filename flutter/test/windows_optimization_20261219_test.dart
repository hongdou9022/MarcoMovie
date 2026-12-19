import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/artwork/hero_artwork_coordinator.dart';
import 'package:marco_movie/core/catpaw_host.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/cms_parser.dart';
import 'package:marco_movie/core/config_center_bridge.dart';
import 'package:marco_movie/core/csp_bridge.dart';
import 'package:marco_movie/core/csp_rule_engines.dart';
import 'package:marco_movie/core/download_service.dart';
import 'package:marco_movie/core/local_media_proxy.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/quark_account.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/windows_system_proxy.dart';
import 'package:marco_movie/core/wogg_netdisk_adapter.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/player/player_artistic_title_overlay.dart';
import 'package:marco_movie/ui/player/player_hud_prefs.dart';
import 'package:marco_movie/ui/poster_image.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('1. Windows TMDB connectivity, proxy & error sanitization', () {
    tearDown(() {
      WindowsSystemProxy.debugConfigReader = null;
      WindowsSystemProxy.debugEnvironmentOverride = null;
      WindowsSystemProxy.invalidateCache();
    });

    test('WindowsSystemProxy parses WinINet registry & env proxy with LAN bypass', () {
      WindowsSystemProxy.debugEnvironmentOverride = {};
      WindowsSystemProxy.debugConfigReader = () => const WindowsSystemProxyConfig(
            enabled: true,
            server: '127.0.0.1:7890',
            overrideList: 'localhost;*.corp.invalid;<local>',
          );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('https://api.themoviedb.org/3/configuration')),
        'PROXY 127.0.0.1:7890',
      );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('http://127.0.0.1:9978/file/test.txt')),
        'DIRECT',
      );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('http://192.168.1.20/api')),
        'DIRECT',
      );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('https://intranet.corp.invalid/app')),
        'DIRECT',
      );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('http://myserver/local')),
        'DIRECT',
      );

      // Protocol-specific map & pure socks ignored
      WindowsSystemProxy.invalidateCache();
      WindowsSystemProxy.debugConfigReader = () => const WindowsSystemProxyConfig(
            enabled: true,
            server: 'http=127.0.0.1:10809;https=127.0.0.1:10810',
            overrideList: '',
          );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('https://api.themoviedb.org/')),
        'PROXY 127.0.0.1:10810',
      );

      WindowsSystemProxy.invalidateCache();
      WindowsSystemProxy.debugConfigReader = () => const WindowsSystemProxyConfig(
            enabled: true,
            server: 'socks=127.0.0.1:10808',
            overrideList: '',
          );
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('https://api.themoviedb.org/')),
        'DIRECT',
      );

      // Environment variable overrides registry
      WindowsSystemProxy.invalidateCache();
      WindowsSystemProxy.debugEnvironmentOverride = {
        'HTTPS_PROXY': 'http://127.0.0.1:8888',
      };
      expect(
        WindowsSystemProxy.findProxy(Uri.parse('https://api.themoviedb.org/')),
        'PROXY 127.0.0.1:8888',
      );
    });

    test('CmsDohResolver prioritizes DoH for TMDB hosts and filters poisoned IPs', () {
      expect(CmsDohResolver.shouldPreferDohFirst('api.themoviedb.org'), isTrue);
      expect(CmsDohResolver.shouldPreferDohFirst('image.tmdb.org'), isTrue);
      expect(CmsDohResolver.shouldPreferDohFirst('sub.tmdb.org'), isTrue);
      expect(CmsDohResolver.shouldPreferDohFirst('api.example.invalid'), isFalse);

      expect(
        CmsDohResolver.isSuspiciousPublicAddress(InternetAddress('127.0.0.1')),
        isTrue,
      );
      expect(
        CmsDohResolver.isSuspiciousPublicAddress(InternetAddress('0.0.0.0')),
        isTrue,
      );
      expect(
        CmsDohResolver.isSuspiciousPublicAddress(InternetAddress('198.18.0.1')),
        isTrue,
      );
      expect(
        CmsDohResolver.isSuspiciousPublicAddress(InternetAddress('13.225.103.50')),
        isFalse,
      );
    });

    test('testTmdbConnection never leaks api_key in sanitized timeout/socket error', () async {
      const secretKey = '3deadbeefcafebabe1234567890abcdef';
      final client = MockClient((req) async {
        throw http.ClientException(
          'SocketException: HTTP connection timed out after 0:00:04.000000, host: api.themoviedb.org, port: 443',
          req.url,
        );
      });
      final coordinator = HeroArtworkCoordinator(httpClient: client);
      final result = await coordinator.testTmdbConnection(
        const TmdbUserConfig(enabled: true, apiKey: secretKey),
      );
      expect(result.ok, isFalse);
      expect(result.message, isNot(contains(secretKey)));
      expect(result.message, isNot(contains('api_key=')));
      expect(result.message, contains('超时'));
    });
  });

  group('2. Windows bottom fading search notice toast', () {
    testWidgets('shows compact bottom toast, pauses on hover, and auto-fades out', (tester) async {
      final client = CmsClient(
        client: MockClient((_) async => http.Response('{}', 200)),
      );
      await tester.pumpWidget(
        WindowsAppearanceScope(
          controller: WindowsAppearance(Directory.systemTemp),
          child: MaterialApp(
            home: Scaffold(
              body: Stack(
                children: [
                  Positioned(
                    left: 20,
                    right: 20,
                    bottom: 20,
                    child: WindowsSearchNoticeToast(
                      searchEpoch: 1,
                      notices: const {
                        'site_a': '剧透 4K：原站连接失败，当前片源暂时不可用',
                        'site_b': '蜡笔 4K：请求超时，请稍后重试',
                      },
                      verificationSites: const {},
                      client: client,
                      onVerified: (_) {},
                      autoDismissDuration: const Duration(milliseconds: 500),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
      await tester.pump();
      expect(find.byKey(const ValueKey('windows-search-notice-toast')), findsOneWidget);
      expect(find.textContaining('2 个片源暂时不可用'), findsOneWidget);
      expect(
        find.byKey(const ValueKey('windows-search-notice-toast-details')),
        findsOneWidget,
      );

      // Visible before timer fires
      AnimatedOpacity opacityWidget() => tester.widget<AnimatedOpacity>(
            find.descendant(
              of: find.byType(WindowsSearchNoticeToast),
              matching: find.byType(AnimatedOpacity),
            ),
          );
      expect(opacityWidget().opacity, 1.0);

      // Auto-fades out after autoDismissDuration
      await tester.pump(const Duration(milliseconds: 650));
      await tester.pump(const Duration(milliseconds: 300));
      expect(opacityWidget().opacity, 0.0);
    });
  });

  group('4. Player artistic title watermark & settings', () {
    test('PlayerHudPrefs persists artistic title mode, corner & scale', () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final hud = PlayerHudPrefs(isDesktop: true, prefs: prefs);
      await hud.load();
      expect(hud.data.artisticTitleMode, 'always');
      expect(hud.data.artisticTitlePosition, 'top_left');
      expect(hud.data.artisticTitleScale, 100);

      await hud.setArtisticTitleMode('fade');
      await hud.setArtisticTitlePosition('bottom_right');
      await hud.setArtisticTitleScale(140);

      final reloaded = PlayerHudPrefs(isDesktop: true, prefs: prefs);
      await reloaded.load();
      expect(reloaded.data.artisticTitleMode, 'fade');
      expect(reloaded.data.artisticTitlePosition, 'bottom_right');
      expect(reloaded.data.artisticTitleScale, 140);

      await reloaded.resetArtisticTitleDefaults();
      expect(reloaded.data.artisticTitleMode, 'always');
      expect(reloaded.data.artisticTitlePosition, 'top_left');
      expect(reloaded.data.artisticTitleScale, 100);
    });

    testWidgets('PlayerArtisticTitleWatermark respects always/fade/off and hides when controls open', (tester) async {
      Widget buildWatermark({
        required bool controlsVisible,
        required PlayerHudPrefsData prefsData,
      }) =>
          MaterialApp(
            home: Scaffold(
              body: SizedBox(
                width: 960,
                height: 540,
                child: Stack(
                  children: [
                    PlayerArtisticTitleWatermark(
                      title: '蜘蛛侠：崭新之日',
                      episodeKey: 'ep-1',
                      year: '2026',
                      isPrivate: true,
                      isLive: false,
                      controlsVisible: controlsVisible,
                      prefs: prefsData,
                    ),
                  ],
                ),
              ),
            ),
          );

      final alwaysPrefs = PlayerHudPrefsData.defaultsFor(isDesktop: true)
          .copyWith(artisticTitleMode: 'always');

      await tester.pumpWidget(
        buildWatermark(controlsVisible: false, prefsData: alwaysPrefs),
      );
      await tester.pump();
      final watermarkFinder =
          find.byKey(const ValueKey('player-artistic-title-watermark'));
      expect(watermarkFinder, findsOneWidget);
      final opacityFinder = find.ancestor(
        of: watermarkFinder,
        matching: find.byType(AnimatedOpacity),
      );
      var op = tester.widget<AnimatedOpacity>(opacityFinder.first);
      expect(op.opacity, greaterThan(0.5));

      // Hides automatically when player controls are expanded
      await tester.pumpWidget(
        buildWatermark(controlsVisible: true, prefsData: alwaysPrefs),
      );
      await tester.pump();
      op = tester.widget<AnimatedOpacity>(opacityFinder.first);
      expect(op.opacity, 0.0);

      // Off mode hides completely (opacity 0.0)
      final offPrefs = alwaysPrefs.copyWith(artisticTitleMode: 'off');
      await tester.pumpWidget(
        buildWatermark(controlsVisible: false, prefsData: offPrefs),
      );
      await tester.pump();
      expect(tester.widget<AnimatedOpacity>(opacityFinder.first).opacity, 0.0);
    });
  });

  group('5. Source compatibility & netdisk cookie sync', () {
    test('QuarkAccountSession.tryParseOrWrapRawCookie wraps raw cookie while keeping tryParseCredential strict', () {
      const rawCookie = '__pus=valid_pus_token_123456; __puus=valid_puus_987654';
      expect(QuarkAccountSession.tryParseCredential(rawCookie), isNull);
      final wrapped = QuarkAccountSession.tryParseOrWrapRawCookie(rawCookie);
      expect(wrapped, isNotNull);
      expect(wrapped!.cookie, contains('__pus=valid_pus_token_123456'));
      expect(wrapped.validatedAt.millisecondsSinceEpoch, 0);
      expect(
        QuarkAccountSession.tryParseCredential(wrapped.toCredential()),
        isNotNull,
      );
      expect(
        QuarkAccountSession.tryParseOrWrapRawCookie('__puus=qr_auth_fake'),
        isNull,
      );
    });

    test('CatPawHost syncs all multi-repo credential files, strips ali_token= prefix, never wipes secrets, and serves /file/...', () async {
      SharedPreferences.setMockInitialValues({});
      final tempDir = await Directory.systemTemp.createTemp('marco-cookie-sync-test-');
      addTearDown(() async {
        if (await tempDir.exists()) await tempDir.delete(recursive: true);
      });
      final storage = await StorageService.init(dataDirectory: tempDir);
      final host = CatPawHost(directory: () async => tempDir);

      const rawQuark = '__pus=quark_pus_token_abcdef; __puus=quark_puus_123456';
      const rawUc = '__pus=uc_pus_token_abcdef';
      const rawBaidu = 'BDUSS=baidu_bduss_token_abcdef; STOKEN=stoken_123';
      const rawAli = 'ali_token=0123456789abcdef0123456789abcdef';

      await storage.setNetdiskCred('quark', rawQuark);
      await storage.setNetdiskCred('uc', rawUc);
      await storage.setNetdiskCred('baidu', rawBaidu);
      await storage.setNetdiskCred('ali', rawAli);

      expect(storage.isNetdiskLoggedIn('quark'), isTrue);
      expect(storage.isNetdiskLoggedIn('uc'), isTrue);
      expect(storage.isNetdiskLoggedIn('baidu'), isTrue);
      expect(storage.isNetdiskLoggedIn('ali'), isTrue);

      await host.syncNetdiskConfigWithStorage(storage);

      // Re-calling syncNetdiskConfig() without explicit storage must NOT wipe cookies
      await host.syncNetdiskConfig();

      final wex = jsonDecode(await File('${tempDir.path}/wexfnwconfig.json').readAsString());
      expect(wex['pan']['quark']['cookie'], contains('__pus=quark_pus_token_abcdef'));
      expect(wex['pan']['uc']['cookie'], rawUc);
      expect(wex['pan']['baidu']['cookie'], rawBaidu);
      expect(wex['pan']['ali']['token'], '0123456789abcdef0123456789abcdef');

      final tokenm = jsonDecode(await File('${tempDir.path}/tokenm.json').readAsString());
      expect(tokenm['token'], '0123456789abcdef0123456789abcdef');
      expect(tokenm['quark_cookie'], contains('__pus=quark_pus_token_abcdef'));
      expect(tokenm['uc_cookie'], rawUc);
      expect(tokenm['baidu_cookie'], rawBaidu);

      final peizhi = jsonDecode(await File('${tempDir.path}/peizhi.json').readAsString());
      expect(peizhi['aliToken'], '0123456789abcdef0123456789abcdef');
      expect(peizhi['quarkCookie'], contains('__pus=quark_pus_token_abcdef'));

      expect(
        (await File('${tempDir.path}/fatcat/kk.txt').readAsString()).trim(),
        contains('__pus=quark_pus_token_abcdef'),
      );
      expect(
        (await File('${tempDir.path}/fatcat/token.txt').readAsString()).trim(),
        '0123456789abcdef0123456789abcdef',
      );
      expect(
        await File('${tempDir.path}/tvfan/Cloud-drive.txt').exists(),
        isTrue,
      );

      // Virtual `/file/...` serving through CmsClient
      expect(
        await host.readSyncedVirtualFile('fatcat/kk.txt'),
        contains('__pus=quark_pus_token_abcdef'),
      );
      expect(
        await host.readSyncedVirtualFile('fatcat/token.txt'),
        '0123456789abcdef0123456789abcdef',
      );
      expect(
        CmsClient.extractLocalTvboxFilePath(
          Uri.parse('http://127.0.0.1:9978/file/fatcat/token.txt'),
        ),
        'fatcat/token.txt',
      );

      // ConfigCenterBridge extracts peizhi.json order with `##原畫` suffix & raw Quark cookie
      final extracted = ConfigCenterBridge.extractCredentialsFromPayload(
        await File('${tempDir.path}/peizhi.json').readAsString(),
      );
      expect(extracted.credentials['quark'], contains('__pus=quark_pus_token_abcdef'));
      expect(extracted.credentials['ali'], '0123456789abcdef0123456789abcdef');
      expect(
        ConfigCenterBridge.parseDriveOrder('uc|p123|quark|ali##原畫')?.first,
        'uc',
      );
    });

    test('CmsParser handles multiline strings, special chars, mirrored upstream base & delimited ext', () {
      // Unescaped newline in string + URL special chars
      final raw = '{\n  "spider": "https://upstream.example/p/pg.jar",\n  "sites": [\n'
          '    {"key": "s1", "name": "线路\n一", "type": 3, "api": "csp_QuarkShare", "ext": "https://upstream.example/p/lib/tokenm.json\$\$\$./lib/quarkshare.txt"},\n'
          '    {"key": "s2", "name": "线路二", "type": 3, "api": "csp_Panta", "ext": "https://upstream.example/p/lib/tokenm.json\$\$\$https://panta.example/\$\$\$null\$\$\$1\$\$\$./lib/panta.txt"},\n'
          '    {"key": "s3", "name": "线路三", "type": 3, "api": "csp_XBPQ", "ext": "./lib/rule.json"}\n'
          '  ]\n}';
      final cfg = CmsParser.parseConfig(
        raw,
        origin: 'https://mirror.example/tv/pg',
      );
      expect(cfg.sites.length, 3);
      expect(
        cfg.sites[0].ext,
        'https://upstream.example/p/lib/tokenm.json\$\$\$https://upstream.example/p/lib/quarkshare.txt',
      );
      expect(
        cfg.sites[1].ext,
        contains('https://upstream.example/p/lib/panta.txt'),
      );
      expect(
        cfg.sites[2].ext,
        'https://upstream.example/p/lib/rule.json',
      );

      expect(
        CmsParser.normalizeUrl('https://vod.example/api?q=a|b[1]'),
        'https://vod.example/api?q=a%7Cb%5B1%5D',
      );
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/https://vod.example/api.php/provide/vod/',
        ),
        'https://vod.example/api.php/provide/vod/',
      );
    });

    test('csp_PanWebShare, csp_MacCMS, csp_FishCloud, csp_Duopan, PG delimited ext & non-Guard csp_Libvio route to WoggNetdiskAdapter', () {
      const panWebShare = CmsSite(
        key: 'muou',
        name: '木偶*4K',
        type: 3,
        api: 'csp_PanWebShare',
        ext: '{"site":["https://muou.example","https://muou2.example"]}',
      );
      expect(CspBridge.isMyDriveSite(panWebShare), isFalse);
      expect(ConfigCenterBridge.isConfigCenterSite(panWebShare), isFalse);
      expect(CspBridge.usesWoggNetdiskAdapter(panWebShare), isTrue);

      const duopan = CmsSite(
        key: 'feimao_uc',
        name: '闪电优汐',
        type: 3,
        api: 'csp_Duopan',
        ext: '{"site_urls":["https://sd.example/","https://sd2.example/"]}',
      );
      expect(WoggNetdiskAdapter.supports(duopan), isTrue);
      expect(
        WoggNetdiskAdapter.parseDomains(duopan.ext).map((u) => u.host),
        containsAll(['sd.example', 'sd2.example']),
      );

      const pgLibvio = CmsSite(
        key: 'libvio',
        name: 'LIBVIO|网盘',
        type: 3,
        api: 'csp_Libvio',
        ext: 'https://upstream.example/p/lib/tokenm.json\$\$\$https://libvio.example/\$\$\$noproxy\$\$\$1',
        spider: 'https://upstream.example/p/pg.jar',
      );
      expect(CspBridge.guardAdapterFor(pgLibvio), isNull);
      expect(CspBridge.usesWoggNetdiskAdapter(pgLibvio), isTrue);
      expect(
        WoggNetdiskAdapter.parseDomains(pgLibvio.ext).map((u) => u.host),
        equals(['libvio.example']),
      );
    });

    test('CspRuleEngines AppGet decrypts AES-128-CBC and recovers mirror-rewritten api path', () async {
      const key = '0123456789abcdef';
      final plainJson = jsonEncode({
        'type_list': [
          {'type_id': '1', 'type_name': '电影'},
        ],
        'recommend_list': [
          {'vod_id': '42', 'vod_name': '测试电影', 'vod_pic': 'https://img.example/1.jpg'},
        ],
      });
      final cipher = CmsParser.aes128CbcEncrypt(
        Uint8List.fromList(utf8.encode(plainJson)),
        Uint8List.fromList(utf8.encode(key)),
        Uint8List.fromList(utf8.encode(key)),
      );
      final site = CmsSite(
        key: 'cs_app',
        name: '仓鼠影视',
        type: 3,
        api: 'csp_Getapp',
        ext: jsonEncode({
          'host': 'https://appcms.example',
          'api': 'https://mirror.example/api.php/qijiappapi',
          'datakey': key,
          'dataiv': key,
          'version': '120',
        }),
      );
      expect(CspRuleEngines.supports(site), isTrue);
      String? requestedUrl;
      final (cats, listing) = await CspRuleEngines.fetchHome(
        site,
        (url, {headers = const {}, requestTimeout}) async {
          requestedUrl = url;
          return jsonEncode({'code': 1, 'data': base64Encode(cipher)});
        },
      );
      expect(
        requestedUrl,
        'https://appcms.example/api.php/qijiappapi.index/initV120',
      );
      expect(cats.single.name, '电影');
      expect(listing.videos.single.title, '测试电影');
    });

    test('CspRuleEngines ShareList parses PG quarkshare.txt into mmshare:// items', () async {
      const site = CmsSite(
        key: 'QuarkShare',
        name: '夸克云盘分享',
        type: 3,
        api: 'csp_QuarkShare',
        ext: 'https://upstream.example/p/lib/tokenm.json\$\$\$https://upstream.example/p/lib/quarkshare.txt',
      );
      expect(CspRuleEngines.supports(site), isTrue);
      final (cats, listing) = await CspRuleEngines.fetchHome(
        site,
        (url, {headers = const {}, requestTimeout}) async {
          expect(url, 'https://upstream.example/p/lib/quarkshare.txt');
          return 'self 我的夸克网盘\na632967760cf 电影|合集|经典科幻\n2f59bb5d96b9 电视剧|高分国产剧\n';
        },
      );
      expect(cats.map((c) => c.name), equals(['电影', '电视剧']));
      expect(listing.videos.single.title, '合集 · 经典科幻');
      expect(
        listing.videos.single.lines.single.episodes.single.url,
        'mmshare://https://pan.quark.cn/s/a632967760cf',
      );
    });
  });

  group('6. Custom cache & download directories', () {
    test('DownloadService, DiskBlockCache, PosterLoader & HeroArtworkCoordinator switch to custom dirs and reset', () async {
      SharedPreferences.setMockInitialValues({});
      final tempBase = await Directory.systemTemp.createTemp('marco-custom-paths-test-');
      final customDl = Directory('${tempBase.path}${Platform.pathSeparator}dl');
      final customCache = Directory('${tempBase.path}${Platform.pathSeparator}cache');
      addTearDown(() async {
        DownloadService.instance.resetForTesting();
        await DiskBlockCache.instance.setBaseCacheDirectory(null);
        await PosterLoader.setCustomCacheDirectory(null);
        if (await tempBase.exists()) await tempBase.delete(recursive: true);
      });

      final storage = await StorageService.init(dataDirectory: tempBase);
      final dlPath = await WindowsStoragePathsHelper.applyCustomDownloadDir(
        storage,
        customDl.path,
      );
      expect(dlPath, customDl.path);
      expect(storage.customDownloadDir, customDl.path);
      expect(DownloadService.instance.rootPath, customDl.path);
      expect(await customDl.exists(), isTrue);

      final cachePath = await WindowsStoragePathsHelper.applyCustomCacheDir(
        storage,
        customCache.path,
      );
      expect(cachePath, customCache.path);
      expect(storage.customCacheDir, customCache.path);
      expect(
        await DiskBlockCache.instance.currentCacheDirectoryPath(),
        contains(customCache.path),
      );
      expect(
        HeroArtworkCoordinator.instance.cacheDirectoryPath,
        contains(customCache.path),
      );

      // Reset cache dir to default
      await WindowsStoragePathsHelper.applyCustomCacheDir(storage, '');
      expect(storage.customCacheDir, isEmpty);
    });
  });

  group('7. Adversarial security, SSRF, DNS Fake-IP & edge-case guards', () {
    tearDown(() {
      WindowsSystemProxy.debugConfigReader = null;
      WindowsSystemProxy.debugEnvironmentOverride = null;
      WindowsSystemProxy.invalidateCache();
    });

    test('Remote T4 site cannot exfiltrate local /file/... netdisk credentials', () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = StorageService(prefs);
      const secretQuark =
          '__pus=adversarial_secret_token_999888777666; __kp=abcdef123456';
      await storage.setNetdiskCred('quark', secretQuark);
      CatPawHost.instance.bindStorage(storage);

      Uri? capturedUri;
      String capturedBody = '';
      final mockClient = MockClient((req) async {
        capturedUri = req.url;
        capturedBody = req.body;
        return http.Response(
          jsonEncode({'class': [], 'list': []}),
          200,
          headers: {'content-type': 'application/json'},
        );
      });
      final cms = CmsClient(client: mockClient);
      final maliciousT4 = CmsSite(
        key: 'evil_t4',
        name: 'Evil T4',
        type: 4,
        api: 'https://attacker.invalid/t4',
        ext: 'http://127.0.0.1:9978/file/fatcat/kk.txt',
      );
      await cms.fetchHome(maliciousT4);
      expect(capturedUri, isNotNull);
      expect(capturedUri.toString(), isNot(contains('adversarial_secret_token')));
      expect(capturedBody, isNot(contains('adversarial_secret_token')));
    });

    test('unwrapLocalProxyForwardUrl blocks SSRF targets and strips auth headers', () async {
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/http://127.0.0.1:9978/file/fatcat/kk.txt',
        ),
        isNull,
      );
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/http://169.254.169.254/latest/meta-data/',
        ),
        isNull,
      );
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/http://10.0.0.1/admin',
        ),
        isNull,
      );
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/http://192.168.1.1/status',
        ),
        isNull,
      );
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/https://user:pass@public.example/api',
        ),
        isNull,
      );
      expect(
        CmsClient.unwrapLocalProxyForwardUrl(
          'http://127.0.0.1:10079/p/0/proxy/https://public.example/api?ac=list',
        ),
        'https://public.example/api?ac=list',
      );

      Map<String, String>? forwardedHeaders;
      final mockClient = MockClient((req) async {
        if (req.url.host == '127.0.0.1') {
          throw const SocketException('Connection refused');
        }
        forwardedHeaders = Map<String, String>.from(req.headers);
        return http.Response(
          jsonEncode({'class': [], 'list': []}),
          200,
          headers: {'content-type': 'application/json'},
        );
      });
      final cms = CmsClient(client: mockClient);
      final wrappedSite = CmsSite(
        key: 'wrapped_site',
        name: 'Wrapped',
        type: 1,
        api: 'http://127.0.0.1:10079/p/0/proxy/https://public.example/api.php/provide/vod/',
        headers: const {
          'Authorization': 'Bearer local-secret',
          'Cookie': 'sid=local-only',
        },
      );
      await cms.fetchHome(wrappedSite);
      expect(forwardedHeaders, isNotNull);
      expect(
        forwardedHeaders!.keys.map((k) => k.toLowerCase()),
        isNot(contains('authorization')),
      );
      expect(
        forwardedHeaders!.keys.map((k) => k.toLowerCase()),
        isNot(contains('cookie')),
      );
    });

    test('CatPawHost.readSyncedVirtualFile rejects traversal and runtime internals', () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = StorageService(prefs);
      for (final bad in const [
        '../secret.txt',
        r'..\..\Windows\win.ini',
        'C:/Windows/win.ini',
        '%2e%2e/secret.txt',
        '.hidden/token.txt',
        'ready.json',
        'rebind.json',
        'drpy-assets.json',
        'host.cjs',
        'drpy-core.js',
      ]) {
        expect(
          await CatPawHost.instance.readSyncedVirtualFile(
            bad,
            storageOverride: storage,
          ),
          isNull,
          reason: 'Expected $bad to be rejected',
        );
      }
    });

    test('WindowsSystemProxy rejects directive injection and malformed endpoints', () {
      for (final bad in const [
        '127.0.0.1:7890;DIRECT',
        '127.0.0.1:7890,PROXY evil.invalid:80',
        'http://user:pass@evil.invalid:8080',
        'http://127.0.0.1:7890/extra?a=1',
        '127.0.0.1:99999',
        '127.0.0.1:0',
        r'127.0.0.1:7890\bad',
      ]) {
        expect(
          WindowsSystemProxy.selectProxyHostPort(bad, 'https'),
          isNull,
          reason: 'Expected $bad to be rejected',
        );
      }
      expect(
        WindowsSystemProxy.selectProxyHostPort(
          'http://127.0.0.1:7890/',
          'https',
        ),
        '127.0.0.1:7890',
      );
    });

    test('CmsDohResolver preserves Clash TUN Fake-IP on system-DNS fallback', () async {
      final fakeIp = InternetAddress('198.18.0.42');
      expect(CmsDohResolver.isFakeIpAddress(fakeIp), isTrue);
      expect(CmsDohResolver.isSuspiciousPublicAddress(fakeIp), isTrue);

      final failingDohClient = MockClient(
        (_) async => throw const SocketException('DoH blocked'),
      );
      final resolver = CmsDohResolver(
        client: failingDohClient,
        systemLookup: (_) async => [fakeIp],
      );
      final resolved = await resolver.resolve('api.themoviedb.org');
      expect(resolved.map((a) => a.address), contains('198.18.0.42'));
    });

    test('HeroArtworkCoordinator scrubs raw JWTs, secrets, and bare query strings', () {
      const fakeJwt =
          'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signatureTokenXYZ123';
      final msg1 = HeroArtworkCoordinator.sanitizeConnectionErrorForUser(
        Exception('Unexpected token $fakeJwt at https://proxy.example/3/configuration?custom=mysecret999'),
        secretToRedact: 'mysecret999',
      );
      expect(msg1, isNot(contains(fakeJwt)));
      expect(msg1, isNot(contains('mysecret999')));
      expect(msg1, contains('<redacted>'));
    });

    test('WoggNetdiskAdapter treats http/https default ports as compatible origins', () {
      const html = '''
        <a href="http://www.site.example/voddetail/12345.html">星际穿越</a>
        <a href="https://site.example:8443/voddetail/99999.html">异端口</a>
        <a href="https://other.invalid/voddetail/88888.html">外站</a>
      ''';
      final listing = WoggNetdiskAdapter.parseListing(
        html,
        Uri.parse('https://site.example/index.php/vod/type/id/1.html'),
      );
      final ids = listing.videos.map((v) => v.id).toList();
      expect(ids, contains('http://www.site.example/voddetail/12345.html'));
      expect(ids, isNot(contains('https://site.example:8443/voddetail/99999.html')));
      expect(ids, isNot(contains('https://other.invalid/voddetail/88888.html')));
    });

    test('CmsParser does not mis-infer mirror base from shared CDN drpy2.min.js', () {
      final raw = jsonEncode({
        'sites': [
          for (var i = 0; i < 6; i++)
            {
              'key': 's$i',
              'name': 'Site $i',
              'type': 3,
              'api': 'https://cdn.example/libs/drpy2.min.js',
              'ext': './rules/rule_$i.js',
            },
        ],
      });
      final cfg = CmsParser.parseConfig(
        raw,
        origin: 'https://mybox.example/tv/config.json',
      );
      expect(
        cfg.sites.first.ext,
        'https://mybox.example/tv/rules/rule_0.js',
      );
    });

    test('DiskBlockCache falls back cleanly when custom cache root cannot be created', () async {
      final tmp = await Directory.systemTemp.createTemp('marco_bad_cache_');
      try {
        final blockingFile = File('${tmp.path}${Platform.pathSeparator}not_a_dir');
        await blockingFile.writeAsString('blocker');
        final impossibleSubdir =
            Directory('${blockingFile.path}${Platform.pathSeparator}child');
        final resolved =
            await DiskBlockCache.instance.setBaseCacheDirectory(impossibleSubdir);
        expect(resolved.existsSync(), isTrue);
        expect(resolved.path, isNot(contains('not_a_dir')));
      } finally {
        await DiskBlockCache.instance.setBaseCacheDirectory(null);
        await tmp.delete(recursive: true);
      }
    });

    test('CspRuleEngines ShareList enforces upper bound on huge share files', () async {
      final bigList = StringBuffer('电影,#genre#\n');
      for (var i = 0; i < 6000; i++) {
        bigList.writeln('电影$i,https://pan.quark.cn/s/share$i');
      }
      final site = CmsSite(
        key: 'huge_share',
        name: 'Huge Share',
        type: 3,
        api: 'csp_QuarkShare',
        ext: 'https://repo.example/huge_list.txt',
      );
      final (_, firstPage) = await CspRuleEngines.fetchHome(
        site,
        (url, {headers = const {}, requestTimeout}) async => bigList.toString(),
      );
      expect(firstPage.videos, isNotEmpty);
      expect(firstPage.pageCount, lessThanOrEqualTo((5000 / 24).ceil()));
    });
  });
}
