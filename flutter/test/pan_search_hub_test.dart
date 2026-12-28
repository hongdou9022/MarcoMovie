// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/pan_search_hub.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/windows_appearance.dart';

import 'test_storage_helper.dart';

void main() {
  group('PanSearchHub core classification, HTTP execution, and parsing', () {
    test('normalizes PanSou base URLs and strips trailing /api/search', () {
      expect(
        PanSearchHub.normalizePanSouBaseUrl('127.0.0.1:8888/api/search/'),
        'http://127.0.0.1:8888',
      );
      expect(
        PanSearchHub.normalizePanSouBaseUrl('https://pansou.example/sub/api'),
        'https://pansou.example/sub',
      );
      expect(PanSearchHub.normalizePanSouBaseUrl('ftp://bad.example'), '');
    });

    test('automatically extracts pan-search sites from subscriptions while keeping VOD clean', () async {
      final storage = await initTestStorage();
      await PanSearchHub.savePanSouInstances(storage, const [
        PanSouInstance(
          id: 'ps1',
          name: '自建PanSou',
          baseUrl: 'http://127.0.0.1:8888',
        ),
      ]);
      await PanSearchHub.saveCustomPanApis(storage, const [
        CustomPanApi(
          id: 'api1',
          name: '自定义聚合盘搜',
          url: 'https://panapi.example/search?wd={wd}',
        ),
      ]);

      const vodSite = CmsSite(
        key: 'vod_normal',
        name: '极速影视',
        type: 1,
        api: 'https://vod.example/api.php/provide/vod/',
        subscriptionId: 'sub1',
      );
      const panDedicatedSite = CmsSite(
        key: 'ypanso_site',
        name: '易搜盘搜',
        type: 3,
        api: 'csp_Ypanso',
        spider: 'https://spider.example/jar.jar',
        subscriptionId: 'sub1',
      );
      const woggSite = CmsSite(
        key: 'wogg_4k',
        name: '玩偶4K',
        type: 3,
        api: 'csp_WoGGGuard',
        spider: 'https://spider.example/jar.jar',
        subscriptionId: 'sub1',
      );
      const configUtility = CmsSite(
        key: 'config',
        name: '配置中心',
        type: 3,
        api: 'csp_Config',
        subscriptionId: 'sub1',
      );

      final allSubSites = [vodSite, panDedicatedSite, woggSite, configUtility];

      expect(PanSearchHub.isDedicatedPanSearchSite(panDedicatedSite), isTrue);
      expect(PanSearchHub.isDedicatedPanSearchSite(vodSite), isFalse);
      expect(PanSearchHub.isDedicatedPanSearchSite(woggSite), isFalse);
      expect(PanSearchHub.isDedicatedPanSearchSite(configUtility), isFalse);

      // Subscription VOD mode excludes dedicated pan-search sites so modes don't mix
      final vodModeSites = PanSearchHub.partitionSitesForMode(
        subscriptionSites: allSubSites,
        mode: PanSearchMode.subscription,
        storage: storage,
        isPrivateSession: false,
      );
      expect(vodModeSites.map((s) => s.key), containsAll(['vod_normal', 'wogg_4k']));
      expect(vodModeSites.map((s) => s.key), isNot(contains('ypanso_site')));

      // Pan-search mode includes configured PanSou + Custom API + auto-extracted pan-search site
      final panModeSites = PanSearchHub.partitionSitesForMode(
        subscriptionSites: allSubSites,
        mode: PanSearchMode.panSearch,
        storage: storage,
        isPrivateSession: false,
      );
      expect(
        panModeSites.map((s) => s.key).toList(),
        ['pansou_ps1', 'panapi_api1', 'ypanso_site'],
      );

      // Enabling includeNetdiskVod also pulls in 4K netdisk VOD sites like WoGG
      await storage.setPanSearchIncludeNetdiskVod(true);
      final panWithVodSites = PanSearchHub.partitionSitesForMode(
        subscriptionSites: allSubSites,
        mode: PanSearchMode.panSearch,
        storage: storage,
        isPrivateSession: false,
      );
      expect(
        panWithVodSites.map((s) => s.key),
        containsAll(['pansou_ps1', 'panapi_api1', 'ypanso_site', 'wogg_4k']),
      );

      // Privacy Space never leaks private queries to public user-configured PanSou/APIs
      final privatePanSites = PanSearchHub.partitionSitesForMode(
        subscriptionSites: const <CmsSite>[],
        mode: PanSearchMode.panSearch,
        storage: storage,
        isPrivateSession: true,
      );
      expect(privatePanSites, isEmpty);
    });

    test('parses PanSou merged_by_type JSON and executes through CmsClient with stateless mmps:// detail recovery', () async {
      final mockHttp = MockClient((request) async {
        expect(request.url.path, '/api/search');
        expect(request.url.queryParameters['kw'], '繁花');
        final payload = {
          'code': 0,
          'message': 'success',
          'data': {
            'total': 2,
            'merged_by_type': {
              'quark': [
                {
                  'url': 'https://pan.quark.cn/s/abcd1234efgh',
                  'password': 'qwer',
                  'note': '繁花 (2023) 4K HDR 60帧 全30集',
                  'datetime': '2026-05-01T12:00:00Z',
                },
              ],
              'aliyun': [
                {
                  'url': 'https://www.alipan.com/s/xyz98765432',
                  'password': '',
                  'note': '繁花 1080P 国沪双语',
                },
              ],
            },
          },
        };
        return http.Response.bytes(
          utf8.encode(jsonEncode(payload)),
          200,
          headers: {'content-type': 'application/json; charset=utf-8'},
        );
      });

      const inst = PanSouInstance(
        id: 'local_ps',
        name: '本地PanSou',
        baseUrl: 'http://127.0.0.1:8888',
      );
      final virtualSite = inst.toVirtualSite();
      expect(virtualSite.supported, isTrue);
      expect(virtualSite.canBrowse, isTrue);

      final client = CmsClient(client: mockHttp);
      final listing = await client.fetchSearch(virtualSite, '繁花');
      expect(listing.videos.length, 2);
      expect(listing.videos[0].title, '繁花 (2023) 4K HDR 60帧 全30集');
      expect(listing.videos[0].remarks, '夸克网盘');
      expect(
        listing.videos[0].lines.single.episodes.single.url,
        startsWith('mmshare://https://pan.quark.cn/s/abcd1234efgh'),
      );
      expect(listing.videos[1].remarks, '阿里云盘');

      // Stateless bookmark / cold-cache recovery from mmps:// video id
      final coldBookmark = CmsVideo(
        id: listing.videos[0].id,
        title: listing.videos[0].title,
      );
      final recovered = PanSearchHub.resolveDetailVideo(virtualSite, coldBookmark);
      expect(recovered.lines, isNotEmpty);
      expect(
        recovered.lines.single.episodes.single.url,
        contains('pan.quark.cn/s/abcd1234efgh'),
      );
    });

    test('executes Custom POST API with placeholders and extracts HTML cloud share links + passcodes', () async {
      final mockHttp = MockClient((request) async {
        expect(request.method, 'POST');
        expect(request.headers['X-Custom-Token'], 'demo_token');
        final reqJson = jsonDecode(request.body) as Map<String, dynamic>;
        expect(reqJson['query'], '流浪地球');
        const html = '''
          <div class="item">
            <h3>流浪地球2 4K IMAX REMUX</h3>
            <a href="https://pan.baidu.com/s/1AbCdEfGhIjKlMnOp">百度网盘下载</a>
            <span>提取码: 8899</span>
          </div>
          <div class="item">
            <h3>流浪地球2 UC臻彩视听</h3>
            <a href="https://drive.uc.cn/s/99887766aabb">UC分享</a>
          </div>
        ''';
        return http.Response.bytes(
          utf8.encode(html),
          200,
          headers: {'content-type': 'text/html; charset=utf-8'},
        );
      });

      const customApi = CustomPanApi(
        id: 'html_api',
        name: '自定义HTML盘搜',
        url: 'https://panapi.example/v1/query',
        method: 'POST',
        headers: {'X-Custom-Token': 'demo_token'},
        bodyTemplate: '{"query": "{wd}", "page": {page}}',
      );
      final videos = await PanSearchHub.executeCustomApiSearch(
        customApi,
        '流浪地球',
        httpClient: mockHttp,
      );
      expect(videos.length, 2);
      expect(videos[0].remarks, '百度网盘');
      expect(videos[0].lines.single.episodes.single.url, contains('8899'));
      expect(videos[1].remarks, 'UC网盘');
    });

    test('imports JSON batch configuration containing PanSou and custom APIs', () {
      const rawJson = '''
      {
        "pansou": [
          {"name": "客厅PanSou", "baseUrl": "http://127.0.0.1:8888", "cloudTypes": ["quark", "ali"]}
        ],
        "apis": [
          {"name": "备用盘搜", "url": "https://panapi.example/search?wd={wd}", "method": "GET"}
        ]
      }
      ''';
      final imported = PanSearchHub.parseImportedConfigJson(rawJson);
      expect(imported.panSou.length, 1);
      expect(imported.panSou.single.cloudTypes, ['quark', 'ali']);
      expect(imported.customApis.length, 1);
      expect(imported.customApis.single.name, '备用盘搜');
    });
  });

  testWidgets(
    'Windows Search page switches cleanly between 订阅源搜索 and 盘搜 and opens 盘搜配置 dialog',
    variant: TargetPlatformVariant.only(TargetPlatform.windows),
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1280, 800));
      addTearDown(() => tester.binding.setSurfaceSize(null));

      final storage = await initTestStorage();
      await PanSearchHub.savePanSouInstances(storage, const [
        PanSouInstance(
          id: 'win_ps',
          name: '桌面PanSou',
          baseUrl: 'http://127.0.0.1:8888',
        ),
      ]);

      final searchedSites = <String>[];
      final client = _RecordingSearchClient(onSearchSite: searchedSites.add);
      await tester.runAsync(
        () => storage.saveConfig(
          jsonEncode({
            'sites': [
              {
                'key': 'vod_main',
                'name': '主影视站',
                'type': 1,
                'api': 'https://vod.example/api.php/provide/vod/',
                'searchable': 1,
              },
            ],
          }),
          origin: 'https://vod.example/config.json',
        ),
      );
      final appearance = WindowsAppearance(Directory.systemTemp);
      addTearDown(appearance.dispose);

      await tester.pumpWidget(
        MaterialApp(
          builder: (_, child) => WindowsAppearanceScope(
            controller: appearance,
            child: child!,
          ),
          home: AdaptiveShell(storage: storage, client: client),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.byKey(const ValueKey('win-nav-search')));
      await tester.pumpAndSettle();

      expect(find.byKey(const ValueKey('win-search-mode-vod')), findsOneWidget);
      expect(find.byKey(const ValueKey('win-search-mode-pan')), findsOneWidget);
      expect(find.byKey(const ValueKey('win-search-pan-config')), findsOneWidget);

      // 1. Search in default 订阅源搜索 mode -> hits vod_main only
      await tester.enterText(
        find.byKey(const ValueKey('windows-search-input')),
        '海边',
      );
      await tester.testTextInput.receiveAction(TextInputAction.search);
      await tester.pumpAndSettle();
      expect(searchedSites, ['vod_main']);

      // 2. Switch to 盘搜 mode -> automatically re-runs query against 桌面PanSou
      searchedSites.clear();
      await tester.tap(find.byKey(const ValueKey('win-search-mode-pan')));
      await tester.pumpAndSettle();
      expect(storage.panSearchMode, 'pan');
      expect(searchedSites, ['pansou_win_ps']);
      expect(find.text('海边的光 夸克分享'), findsWidgets);

      // 3. Open 盘搜配置 dialog and verify tabs render with zero layout exceptions
      await tester.tap(find.byKey(const ValueKey('win-search-pan-config')));
      await tester.pumpAndSettle();
      expect(find.text('盘搜服务与接口配置'), findsOneWidget);
      expect(find.text('桌面PanSou'), findsWidgets);
      expect(tester.takeException(), isNull);
    },
  );
}

class _RecordingSearchClient extends CmsClient {
  final void Function(String siteKey) onSearchSite;
  _RecordingSearchClient({required this.onSearchSite});

  @override
  Future<(List<CmsCategory>, CmsListing)> fetchHome(CmsSite site) async =>
      (const <CmsCategory>[], const CmsListing());

  @override
  Future<CmsListing> fetchSearch(
    CmsSite site,
    String keyword, {
    int page = 1,
  }) async {
    onSearchSite(site.key);
    if (site.isPanSearchHub) {
      return const CmsListing(
        videos: [
          CmsVideo(
            id: 'pan_v1',
            title: '海边的光 夸克分享',
            remarks: '夸克网盘',
          ),
        ],
      );
    }
    return const CmsListing(
      videos: [
        CmsVideo(
          id: 'vod_v1',
          title: '海边的光',
          remarks: 'HD',
        ),
      ],
    );
  }
}
