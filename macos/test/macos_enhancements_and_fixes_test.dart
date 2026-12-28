import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/danmu/dandanplay_provider.dart';
import 'package:marco_movie/core/danmu/provider.dart';
import 'package:marco_movie/core/favorite_update_service.dart';
import 'package:marco_movie/core/macos_headless_core.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/series_scraper.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/stylized_clearlogo_service.dart';
import 'package:marco_movie/core/tmdb_service.dart';
import 'package:marco_movie/ui/poster_image.dart';

class _StubHttpClient extends http.BaseClient {
  final Future<http.Response> Function(http.BaseRequest req) handler;
  _StubHttpClient(this.handler);

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    final resp = await handler(request);
    return http.StreamedResponse(
      Stream<List<int>>.value(resp.bodyBytes),
      resp.statusCode,
      headers: resp.headers,
      request: request,
    );
  }
}

Future<Map<String, dynamic>> _callRpc(
  MacosHeadlessCoreBridge bridge,
  String method,
  Map<String, dynamic> args,
) async {
  final raw = await bridge.dispatchJson(method, args);
  final decoded = jsonDecode(raw) as Map<String, dynamic>;
  expect(decoded['ok'], isTrue, reason: 'RPC $method failed: $raw');
  return Map<String, dynamic>.from((decoded['data'] as Map?) ?? const {});
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Next-episode progress isolation & settings persistence', () {
    test(
      'resolvePlayback with ignoreResume=true returns 0 even when history exists, '
      'and stale session progress reports are dropped',
      () async {
        SharedPreferences.setMockInitialValues(<String, Object>{});
        final storage = await StorageService.init();
        final bridge = MacosHeadlessCoreBridge(
          storage: storage,
          client: CmsClient(),
        );
        addTearDown(() async => bridge.dispose());

        // Seed watch history for episode 0 (watched near credits, not yet complete)
        await storage.upsertWatchHistory(
          WatchHistoryEntry(
            site: 'test_site',
            id: 'vid_100',
            title: '测试剧集',
            line: '默认线路',
            episode: 'HD',
            index: 0,
            position: 2400000, // 40:00
            duration: 2700000, // 45:00
            updated: DateTime.now().millisecondsSinceEpoch,
          ),
          immediate: true,
          triggerSync: false,
        );

        // Start session S1 on episode 0
        final res0 = await _callRpc(bridge, 'resolvePlayback', <String, dynamic>{
          'sessionId': 'sess_ep0',
          'siteKey': 'test_site',
          'videoId': 'vid_100',
          'title': '测试剧集',
          'lineName': '默认线路',
          'episodeIndex': 0,
          'isLive': false,
          'ignoreResume': false,
          'episode': <String, dynamic>{
            'name': 'HD',
            'url': 'https://example.test/ep0.mp4',
          },
        });
        expect(res0['resumePositionMs'], 2400000);

        // Switch to episode 1 with session S2 and ignoreResume=true
        final res1 = await _callRpc(bridge, 'resolvePlayback', <String, dynamic>{
          'sessionId': 'sess_ep1',
          'siteKey': 'test_site',
          'videoId': 'vid_100',
          'title': '测试剧集',
          'lineName': '默认线路',
          'episodeIndex': 1,
          'isLive': false,
          'ignoreResume': true,
          'episode': <String, dynamic>{
            'name': 'HD',
            'url': 'https://example.test/ep1.mp4',
          },
        });
        expect(res1['resumePositionMs'], 0);

        // A late periodic progress report from stale sess_ep0 must be ignored
        final staleReport =
            await _callRpc(bridge, 'reportPlaybackProgress', <String, dynamic>{
          'sessionId': 'sess_ep0',
          'siteKey': 'test_site',
          'videoId': 'vid_100',
          'title': '测试剧集',
          'lineName': '默认线路',
          'episodeName': 'HD',
          'episodeIndex': 1,
          'positionMs': 2400000,
          'durationMs': 2700000,
          'paused': false,
          'finalReport': false,
        });
        expect(staleReport['ignored'], isTrue);

        // Even with ignoreResume=false on ep1, generic name 'HD' from ep0 history
        // must NOT bleed into ep1!
        final res1Again =
            await _callRpc(bridge, 'resolvePlayback', <String, dynamic>{
          'sessionId': 'sess_ep1_recheck',
          'siteKey': 'test_site',
          'videoId': 'vid_100',
          'title': '测试剧集',
          'lineName': '默认线路',
          'episodeIndex': 1,
          'isLive': false,
          'ignoreResume': false,
          'episode': <String, dynamic>{
            'name': 'HD',
            'url': 'https://example.test/ep1.mp4',
          },
        });
        expect(res1Again['resumePositionMs'], 0);
      },
    );

    test('new macOS settings default to true and round-trip via updateSettings',
        () async {
      SharedPreferences.setMockInitialValues(<String, Object>{});
      final storage = await StorageService.init();
      final bridge = MacosHeadlessCoreBridge(
        storage: storage,
        client: CmsClient(),
      );
      addTearDown(() async => bridge.dispose());

      expect(storage.singleClickPlayPause, isTrue);
      expect(storage.autoMountEmbeddedSubtitles, isTrue);
      expect(storage.favoriteUpdateCheckEnabled, isTrue);

      await _callRpc(bridge, 'settingsUpdate', <String, dynamic>{
        'patch': <String, dynamic>{
          'singleClickPlayPause': false,
          'autoMountEmbeddedSubtitles': false,
          'favoriteUpdateCheckEnabled': false,
        },
      });
      expect(storage.singleClickPlayPause, isFalse);
      expect(storage.autoMountEmbeddedSubtitles, isFalse);
      expect(storage.favoriteUpdateCheckEnabled, isFalse);
    });
  });

  group('Filename scraping with missing episodes & single-episode calibration',
      () {
    test('detects missing episode numbers accurately from filenames', () {
      final episodes = <CmsEpisode>[
        const CmsEpisode(
          name: 'Show.S01E03.2160p.mkv',
          url: 'https://example.test/3.mkv',
          originalFileName: 'Show.S01E03.2160p.mkv',
        ),
        const CmsEpisode(
          name: 'Show.S01E05.2160p.mkv',
          url: 'https://example.test/5.mkv',
          originalFileName: 'Show.S01E05.2160p.mkv',
        ),
        const CmsEpisode(
          name: 'Show.S01E08.2160p.mkv',
          url: 'https://example.test/8.mkv',
          originalFileName: 'Show.S01E08.2160p.mkv',
        ),
      ];

      final res = SeriesScraper.scrapeLineEpisodes(
        episodes,
        seriesTitle: 'Show',
      );
      expect(res.byOriginalIndex[0].resolvedEpisodeNumber, 3);
      expect(res.byOriginalIndex[1].resolvedEpisodeNumber, 5);
      expect(res.byOriginalIndex[2].resolvedEpisodeNumber, 8);
      expect(res.hasMissingNumbers, isTrue);
      expect(res.missingEpisodeNumbers, <int>[1, 2, 4, 6, 7]);
    });

    test('saveEpisodeCalibration persists single + cascaded metadata & clears cleanly',
        () async {
      SharedPreferences.setMockInitialValues(<String, Object>{});
      final storage = await StorageService.init();
      final bridge = MacosHeadlessCoreBridge(
        storage: storage,
        client: CmsClient(),
      );
      addTearDown(() async => bridge.dispose());

      await _callRpc(bridge, 'saveEpisodeCalibration', <String, dynamic>{
        'siteKey': 'netdisk_site',
        'videoId': 'v42',
        'stableKey': 'file_a',
        'rawName': 'unknown_clip_a.mkv',
        'calibration': <String, dynamic>{
          'seasonNumber': 2,
          'episodeNumber': 5,
          'isSpecial': false,
          'workTitle': '庆余年',
          'workSource': 'tmdb',
          'workSubjectId': '9527',
          'episodeTitle': '暗流涌动',
          'episodeSummary': '第五集剧情简介',
          'episodeCoverUrl': 'https://image.tmdb.org/t/p/w500/still5.jpg',
        },
        'cascadeItems': <Map<String, dynamic>>[
          <String, dynamic>{
            'stableKey': 'file_b',
            'rawName': 'unknown_clip_b.mkv',
            'seasonNumber': 2,
            'episodeNumber': 6,
            'workTitle': '庆余年',
            'episodeTitle': '京都风云',
          },
        ],
      });

      final saved = storage.getSeriesScrapeOverride('netdisk_site', 'v42');
      expect(saved, isNotNull);
      final calA = saved!.episodeCalibrations['file_a'];
      final calB = saved.episodeCalibrations['file_b'];
      expect(calA, isNotNull);
      expect(calA!.seasonNumber, 2);
      expect(calA.episodeNumber, 5);
      expect(calA.workTitle, '庆余年');
      expect(calA.episodeTitle, '暗流涌动');
      expect(calA.episodeCoverUrl, 'https://image.tmdb.org/t/p/w500/still5.jpg');
      expect(calB, isNotNull);
      expect(calB!.episodeNumber, 6);
      expect(calB.episodeTitle, '京都风云');

      // Clear single episode calibration
      await _callRpc(bridge, 'saveEpisodeCalibration', <String, dynamic>{
        'siteKey': 'netdisk_site',
        'videoId': 'v42',
        'stableKey': 'file_a',
        'rawName': 'unknown_clip_a.mkv',
        'clear': true,
      });
      final afterClear = storage.getSeriesScrapeOverride('netdisk_site', 'v42');
      expect(afterClear?.episodeCalibrations.containsKey('file_a'), isFalse);
      expect(afterClear?.episodeCalibrations.containsKey('file_b'), isTrue);
    });
  });

  group('FavoriteUpdateService (Douban / TMDB series update alerts)', () {
    test('triggers unread update when new episode airs, skips movies, respects cooldown & markRead',
        () async {
      SharedPreferences.setMockInitialValues(<String, Object>{});
      final storage = await StorageService.init();

      final favs = <FavoriteEntry>[
        const FavoriteEntry(
          site: 's1',
          id: 'tv1',
          title: '唐朝诡事录',
          remarks: '更新至12集',
          updated: 1000,
        ),
        const FavoriteEntry(
          site: 's1',
          id: 'mv1',
          title: '沙丘2',
          remarks: 'HD',
          updated: 1000,
        ),
      ];

      var fetchCalls = 0;
      var currentTime = DateTime(2026, 12, 25, 10, 0);

      final firstRun = await FavoriteUpdateService.checkFavorites(
        favorites: favs,
        existingRecords: const <FavoriteUpdateRecord>[],
        watchHistory: const <WatchHistoryEntry>[],
        clock: () => currentTime,
        remoteFetcher: (fav, {override}) async {
          fetchCalls++;
          return const RemoteSeriesAiringStatus(
            latestEpisodeCount: 14,
            totalEpisodeCount: 36,
            latestEpisodeLabel: '更新至第 14 集',
            latestEpisodeName: '新案初现',
            source: 'tmdb',
            isEnded: false,
          );
        },
      );

      // Movie '沙丘2' skipped, only '唐朝诡事录' checked
      expect(fetchCalls, 1);
      expect(firstRun.checkedCount, 1);
      expect(firstRun.records.length, 1);
      final rec = firstRun.records.first;
      expect(rec.knownEpisodeCount, 12);
      expect(rec.latestEpisodeCount, 14);
      expect(rec.hasUnreadUpdate, isTrue);
      expect(rec.newEpisodeDelta, 2);

      // Persist and verify cooldown skips re-check 30 minutes later
      await storage.saveFavoriteUpdateRecords(firstRun.records);
      currentTime = currentTime.add(const Duration(minutes: 30));
      final cooledRun = await FavoriteUpdateService.checkFavorites(
        favorites: favs,
        existingRecords: storage.getFavoriteUpdateRecords(),
        watchHistory: const <WatchHistoryEntry>[],
        clock: () => currentTime,
        remoteFetcher: (fav, {override}) async {
          fetchCalls++;
          return null;
        },
      );
      expect(cooledRun.checkedCount, 0);
      expect(fetchCalls, 1);

      // Mark read clears unread state cleanly
      final changed = await storage.markFavoriteUpdateRead('s1', 'tv1');
      expect(changed, isTrue);
      final afterRead = storage.getFavoriteUpdateRecords().first;
      expect(afterRead.hasUnreadUpdate, isFalse);
      expect(afterRead.newEpisodeDelta, 0);
    });
  });

  group('Netdisk path matching algorithm & authoritative episode scraping', () {
    test(
      'netdisk paths like X-仙-N/158-/158/158.mkv are not poisoned by shared folder numbers',
      () {
        final episodes = <CmsEpisode>[
          for (var n = 158; n <= 165; n++)
            CmsEpisode(
              name: 'X-仙-N/158-/$n/$n.mkv',
              url: 'quark://file/$n',
            ),
        ];
        final res = SeriesScraper.scrapeLineEpisodes(
          episodes,
          seriesTitle: '仙逆',
        );
        expect(res.unparsedIndices, isEmpty);
        expect(res.regularCount, 8);
        expect(
          res.byOriginalIndex.map((e) => e.effectiveEpisodeNumber).toList(),
          [158, 159, 160, 161, 162, 163, 164, 165],
        );
      },
    );

    test(
      'handles sequel digits, 1x05, Episode N, bare Chinese suffix, noise dates/sizes, and sibling range disambiguation',
      () {
        // Franchise sequel digit `2` must not kill episode 2
        final sequelEps = <CmsEpisode>[
          for (var n = 1; n <= 5; n++)
            CmsEpisode(
              name: '斗罗大陆2_0$n.mp4',
              url: 'https://example.test/dl2_$n.mp4',
            ),
        ];
        final sequelRes = SeriesScraper.scrapeLineEpisodes(
          sequelEps,
          seriesTitle: '斗罗大陆',
        );
        expect(
          sequelRes.byOriginalIndex.map((e) => e.effectiveEpisodeNumber).toList(),
          [1, 2, 3, 4, 5],
        );

        // Diverse real-world patterns & noise stripping
        final xEp = SeriesScraper.scrapeEpisodeName('Show.2x12.1080p60.2.4GB.2024-05-18.mkv');
        expect(xEp.seasonNumber, 2);
        expect(xEp.effectiveEpisodeNumber, 12);

        final bareCn = SeriesScraper.scrapeEpisodeName('仙逆158集_4K60_2024-05-18.mkv');
        expect(bareCn.effectiveEpisodeNumber, 158);

        final epWord = SeriesScraper.scrapeEpisodeName('Episode 42v2 1.8GB.mkv');
        expect(epWord.effectiveEpisodeNumber, 42);

        final parentFolderFallback = SeriesScraper.scrapeEpisodeName('X-仙-N/158-/158/video.mkv');
        expect(parentFolderFallback.effectiveEpisodeNumber, 158);

        // Sibling range disambiguation: `158 (2).mkv` among `155..160` picks 158, not 2
        final copyLine = <CmsEpisode>[
          CmsEpisode(name: '仙逆_155.mkv', url: 'https://example.test/155.mkv'),
          CmsEpisode(name: '仙逆_156.mkv', url: 'https://example.test/156.mkv'),
          CmsEpisode(name: '仙逆_157.mkv', url: 'https://example.test/157.mkv'),
          CmsEpisode(name: '仙逆 158 (2).mkv', url: 'https://example.test/158.mkv'),
          CmsEpisode(name: '仙逆_159.mkv', url: 'https://example.test/159.mkv'),
        ];
        final copyRes = SeriesScraper.scrapeLineEpisodes(
          copyLine,
          seriesTitle: '仙逆',
        );
        expect(
          copyRes.byOriginalIndex.map((e) => e.effectiveEpisodeNumber).toList(),
          [155, 156, 157, 158, 159],
        );
      },
    );

    test(
      'parseTmdbNumericId & direct Bangumi/Bilibili/Douban/TMDB episode metadata fetchers return real titles, summaries, and covers with zero Bing URLs',
      () async {
        expect(SeriesScraper.parseTmdbNumericId('tv:233856'), 233856);
        expect(SeriesScraper.parseTmdbNumericId('tmdb:tv:233856'), 233856);
        expect(SeriesScraper.parseTmdbNumericId('425998'), 425998);

        // Direct paginated Bangumi fetch
        final bgmClient = _StubHttpClient((req) async {
          final offset = int.tryParse(req.url.queryParameters['offset'] ?? '0') ?? 0;
          if (offset == 0) {
            return http.Response(
              jsonEncode({
                'total': 102,
                'data': [
                  for (var i = 1; i <= 100; i++)
                    {
                      'ep': i,
                      'name_cn': '仙逆第$i集标题',
                      'desc': '这是第$i集的详细剧情简介',
                      'airdate': '2024-01-01',
                    },
                ],
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          return http.Response(
            jsonEncode({
              'total': 102,
              'data': [
                {
                  'ep': 101,
                  'name_cn': '破境化神',
                  'desc': '王林正式踏入化神境界。',
                  'airdate': '2025-02-01',
                },
                {
                  'ep': 102,
                  'name_cn': '重返朱雀星',
                  'desc': '朱雀星风云再起。',
                  'airdate': '2025-02-08',
                },
              ],
            }),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          );
        });
        final bgmEps = await SeriesScraper.fetchBangumiSubjectEpisodes(
          '425998',
          maxEpisode: 200,
          client: bgmClient,
        );
        expect(bgmEps.length, 102);
        expect(bgmEps[101]?.title, '破境化神');
        expect(bgmEps[101]?.summary, '王林正式踏入化神境界。');

        // Direct Bilibili PGC season fetch
        final biliClient = _StubHttpClient((req) async {
          return http.Response(
            jsonEncode({
              'code': 0,
              'result': {
                'episodes': [
                  {
                    'title': '1',
                    'long_title': '初入恒岳派',
                    'share_copy': '少年王林离家求仙，初入恒岳派。',
                    'cover': 'https://i0.hdslb.com/bfs/archive/ep1.jpg@640w',
                    'pub_time': 1700000000,
                  },
                ],
              },
            }),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          );
        });
        final biliEps = await SeriesScraper.fetchBilibiliSeasonEpisodes(
          '999',
          client: biliClient,
        );
        expect(biliEps[1]?.title, '初入恒岳派');
        expect(biliEps[1]?.coverUrl, 'https://i0.hdslb.com/bfs/archive/ep1.jpg');

        // Direct TMDB RPC wiring for both fetchEpisodeMetadata and fetchCandidateEpisodes
        final prevHttpOverrides = HttpOverrides.current;
        HttpOverrides.global = null;
        addTearDown(() => HttpOverrides.global = prevHttpOverrides);
        final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
        addTearDown(() => server.close(force: true));
        server.listen((req) async {
          final path = req.uri.path;
          req.response.headers.contentType = ContentType.json;
          if (path.endsWith('/tv/233856')) {
            req.response.write(jsonEncode({
              'id': 233856,
              'name': '仙逆',
              'seasons': [
                {'season_number': 1, 'name': '第 1 季', 'episode_count': 160},
              ],
            }));
          } else if (path.endsWith('/tv/233856/season/1')) {
            req.response.write(jsonEncode({
              'season_number': 1,
              'episodes': [
                {
                  'episode_number': 158,
                  'name': '问道古神之地',
                  'overview': '王林在古神之地悟道突破。',
                  'still_path': '/ep158_still.jpg',
                  'air_date': '2026-11-10',
                },
              ],
            }));
          } else {
            req.response.statusCode = 404;
            req.response.write('{}');
          }
          await req.response.close();
        });

        final baseUrl = 'http://127.0.0.1:${server.port}';
        final prevCfg = TmdbArtworkService.currentConfig;
        TmdbArtworkService.currentConfig = TmdbConfig(
          enabled: true,
          apiKey: 'unit-test-tmdb-key',
          apiBaseUrl: baseUrl,
          imageBaseUrl: 'https://image.tmdb.org',
          language: 'zh-CN',
        );
        addTearDown(() => TmdbArtworkService.currentConfig = prevCfg);

        SharedPreferences.setMockInitialValues(<String, Object>{});
        final storage = await StorageService.init();
        final bridge = MacosHeadlessCoreBridge(
          storage: storage,
          client: CmsClient(),
        );
        addTearDown(() async => bridge.dispose());

        final detailMeta = await _callRpc(bridge, 'fetchEpisodeMetadata', {
          'source': 'tmdb',
          'subjectId': 'tv:233856',
          'title': '仙逆',
          'seasonNumber': 1,
          'maxEpisodeNumber': 158,
        });
        final detailEps = (detailMeta['episodes'] as List).cast<Map>();
        expect(detailEps.length, 1);
        expect(detailEps.first['episodeNumber'], 158);
        expect(detailEps.first['title'], '问道古神之地');
        expect(detailEps.first['summary'], '王林在古神之地悟道突破。');
        expect(detailEps.first['coverUrl'], 'https://image.tmdb.org/t/p/w500/ep158_still.jpg');
        expect((detailMeta['stills'] as List), isEmpty);

        final pickerData = await _callRpc(bridge, 'fetchCandidateEpisodes', {
          'source': 'tmdb',
          'subjectId': 'tv:233856',
          'title': '仙逆',
          'seasonNumber': 1,
          'maxEpisodeNumber': 158,
        });
        final pickerEps = (pickerData['episodes'] as List).cast<Map>();
        final ep158 = pickerEps.firstWhere((e) => e['episodeNumber'] == 158);
        expect(ep158['title'], '问道古神之地');
        expect(ep158['summary'], '王林在古神之地悟道突破。');
        expect(ep158['coverUrl'], 'https://image.tmdb.org/t/p/w500/ep158_still.jpg');
        for (final ep in pickerEps) {
          expect(
            (ep['coverUrl'] ?? '').toString().toLowerCase().contains('bing'),
            isFalse,
          );
        }
      },
    );

    test(
      'custom TMDB proxy host resists single transient timeout and Bangumi maps absolute sort numbers for multi-season entries',
      () async {
        TmdbArtworkService.resetHostCircuitBreakersForTesting();
        final tmdb = TmdbArtworkService();
        const proxyHost = 'tmdb.custom-proxy.example';

        // Single or double transient error must NOT blacklist user's custom proxy
        tmdb.tripHostCircuit(proxyHost);
        expect(tmdb.isHostCircuitOpen(proxyHost), isFalse);
        tmdb.tripHostCircuit(proxyHost);
        expect(tmdb.isHostCircuitOpen(proxyHost), isFalse);
        // 3rd consecutive error trips short cooldown; clearHostCircuit resets immediately
        tmdb.tripHostCircuit(proxyHost);
        expect(tmdb.isHostCircuitOpen(proxyHost), isTrue);
        TmdbArtworkService.clearHostCircuit(proxyHost);
        expect(tmdb.isHostCircuitOpen(proxyHost), isFalse);

        // Bangumi Season 2 entry (ep 1..26, sort 27..52) maps to episode 39 when maxEpisode=39
        final bgmSeason2Client = _StubHttpClient((req) async {
          return http.Response(
            jsonEncode({
              'total': 2,
              'data': [
                {
                  'ep': 13,
                  'sort': 39,
                  'name_cn': '战神宫试炼',
                  'desc': '罗峰进入战神宫接受试炼。',
                  'airdate': '2022-03-01',
                },
                {
                  'ep': 14,
                  'sort': 40,
                  'name_cn': '金角巨兽现身',
                  'desc': '危机降临地球。',
                  'airdate': '2022-03-08',
                },
              ],
            }),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          );
        });
        final s2Abs = await SeriesScraper.fetchBangumiSubjectEpisodes(
          '333',
          maxEpisode: 39,
          client: bgmSeason2Client,
        );
        expect(s2Abs[39]?.title, '战神宫试炼');
        expect(s2Abs[39]?.summary, '罗峰进入战神宫接受试炼。');
      },
    );

    test(
      'mixed unseasoned & single-season files sort strictly by episode number, and TMDB cumulative multi-season + credits work',
      () async {
        // Mixed S04 + unseasoned files must sort as [1, 2, 3, 4], NOT [3, 1, 2, 4]
        final mixedEps = <CmsEpisode>[
          CmsEpisode(name: 'Attack.on.Titan.S04E04.mkv', url: 'u4'),
          CmsEpisode(name: '03.mkv', url: 'u3'),
          CmsEpisode(name: 'Attack.on.Titan.S04E01.mkv', url: 'u1'),
          CmsEpisode(name: 'Attack.on.Titan.S04E02.mkv', url: 'u2'),
        ];
        final sortRes = SeriesScraper.scrapeLineEpisodes(
          mixedEps,
          seriesTitle: 'Attack on Titan',
        );
        final orderedEpNums = sortRes.sortedRegularIndices
            .map((idx) => sortRes.byOriginalIndex[idx].effectiveEpisodeNumber)
            .toList();
        expect(orderedEpNums, [1, 2, 3, 4]);

        // TMDB cumulative multi-season + credits over local mock server
        final prevHttpOverrides = HttpOverrides.current;
        HttpOverrides.global = null;
        addTearDown(() => HttpOverrides.global = prevHttpOverrides);
        final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
        addTearDown(() => server.close(force: true));
        server.listen((req) async {
          final path = req.uri.path;
          req.response.headers.contentType = ContentType.json;
          if (path.endsWith('/tv/1429')) {
            req.response.write(jsonEncode({
              'id': 1429,
              'name': '进击的巨人',
              'seasons': [
                {'season_number': 1, 'name': '第 1 季', 'episode_count': 2},
                {'season_number': 2, 'name': '第 2 季', 'episode_count': 2},
              ],
            }));
          } else if (path.endsWith('/tv/1429/season/1')) {
            req.response.write(jsonEncode({
              'season_number': 1,
              'episodes': [
                {'episode_number': 1, 'name': '致二千年后的你', 'overview': 'S1E1', 'still_path': '/s1e1.jpg'},
                {'episode_number': 2, 'name': '那一天', 'overview': 'S1E2', 'still_path': '/s1e2.jpg'},
              ],
            }));
          } else if (path.endsWith('/tv/1429/season/2')) {
            req.response.write(jsonEncode({
              'season_number': 2,
              'episodes': [
                {'episode_number': 1, 'name': '兽之巨人', 'overview': 'S2E1', 'still_path': '/s2e1.jpg'},
                {'episode_number': 2, 'name': '我回来了', 'overview': 'S2E2', 'still_path': '/s2e2.jpg'},
              ],
            }));
          } else if (path.endsWith('/tv/1429/credits')) {
            req.response.write(jsonEncode({
              'cast': [
                {'name': '梶裕贵', 'character': '艾伦·耶格尔', 'profile_path': '/kaji.jpg'},
                {'name': '井上麻里奈', 'character': '阿明·阿诺德', 'profile_path': '/inoue.jpg'},
              ],
              'crew': [
                {'name': '荒木哲郎', 'job': 'Director', 'profile_path': '/araki.jpg'},
              ],
            }));
          } else {
            req.response.statusCode = 404;
            req.response.write('{}');
          }
          await req.response.close();
        });

        final baseUrl = 'http://127.0.0.1:${server.port}';
        final prevCfg = TmdbArtworkService.currentConfig;
        TmdbArtworkService.currentConfig = TmdbConfig(
          enabled: true,
          apiKey: 'unit-test-tmdb-key',
          apiBaseUrl: baseUrl,
          imageBaseUrl: 'https://tmdb.proxy.test',
          language: 'zh-CN',
        );
        addTearDown(() => TmdbArtworkService.currentConfig = prevCfg);

        final credits = await TmdbArtworkService.instance.fetchCredits(
          mediaType: 'tv',
          tmdbId: 1429,
        );
        expect(credits.length, 3);
        expect(credits.first.name, '梶裕贵');
        expect(credits.first.avatarUrl, 'https://tmdb.proxy.test/t/p/w185/kaji.jpg');
        expect(credits.last.name, '荒木哲郎');
        expect(credits.last.role, '导演');

        SharedPreferences.setMockInitialValues(<String, Object>{});
        final storage = await StorageService.init();
        final bridge = MacosHeadlessCoreBridge(
          storage: storage,
          client: CmsClient(),
        );
        addTearDown(() async => bridge.dispose());

        final cumMeta = await _callRpc(bridge, 'fetchEpisodeMetadata', {
          'source': 'tmdb',
          'subjectId': 'tv:1429',
          'title': '进击的巨人',
          'maxEpisodeNumber': 4,
        });
        final cumEps = (cumMeta['episodes'] as List).cast<Map>();
        expect(cumEps.map((e) => e['episodeNumber']).toList(), [1, 2, 3, 4]);
        expect(cumEps[2]['title'], '兽之巨人');
        expect(cumEps[2]['coverUrl'], 'https://tmdb.proxy.test/t/p/w500/s2e1.jpg');
        expect(cumEps[3]['title'], '我回来了');
      },
    );

    test(
      'StylizedClearLogoService cache keys and TMDB/Douban hero backdrops separate different seasons',
      () async {
        final s1Key = StylizedClearLogoService.buildCacheKey(
          title: '进击的巨人 第一季',
          year: '2013',
        );
        final s3Key = StylizedClearLogoService.buildCacheKey(
          title: '进击的巨人 第三季',
          year: '2013',
        );
        final s4Key = StylizedClearLogoService.buildCacheKey(
          title: '进击的巨人 第四季',
          year: '2013',
        );
        expect(s1Key, isNot(equals(s3Key)));
        expect(s3Key, isNot(equals(s4Key)));

        final stub = _StubHttpClient((req) async {
          final path = req.url.path;
          if (path.endsWith('/3/search/multi')) {
            return http.Response(
              jsonEncode({
                'results': [
                  {
                    'id': 1429,
                    'media_type': 'tv',
                    'name': '进击的巨人',
                    'original_name': '進撃の巨人',
                    'first_air_date': '2013-04-07',
                    'backdrop_path': '/series_default.jpg',
                    'poster_path': '/poster.jpg',
                    'popularity': 99.0,
                    'vote_count': 6000,
                  }
                ],
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (path.endsWith('/3/tv/1429/images')) {
            return http.Response(
              jsonEncode({
                'backdrops': [
                  {
                    'file_path': '/bd_s1.jpg',
                    'width': 1920,
                    'height': 1080,
                    'aspect_ratio': 1.778,
                    'iso_639_1': null,
                    'vote_average': 9.0,
                    'vote_count': 40,
                  },
                  {
                    'file_path': '/bd_alt2.jpg',
                    'width': 1920,
                    'height': 1080,
                    'aspect_ratio': 1.778,
                    'iso_639_1': null,
                    'vote_average': 8.5,
                    'vote_count': 30,
                  },
                  {
                    'file_path': '/bd_alt3.jpg',
                    'width': 1920,
                    'height': 1080,
                    'aspect_ratio': 1.778,
                    'iso_639_1': null,
                    'vote_average': 8.2,
                    'vote_count': 25,
                  },
                ],
                'logos': [
                  {
                    'file_path': '/aot_logo_zh.png',
                    'width': 900,
                    'height': 240,
                    'iso_639_1': 'zh',
                    'iso_3166_1': 'CN',
                    'vote_average': 9.0,
                    'vote_count': 20,
                  }
                ],
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (path.endsWith('/3/tv/1429/season/3')) {
            return http.Response(
              jsonEncode({
                'season_number': 3,
                'episodes': [
                  {
                    'episode_number': 1,
                    'name': '狼烟',
                    'still_path': '/s3_still.jpg',
                    'vote_average': 8.8,
                    'vote_count': 50,
                  }
                ],
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (path.endsWith('/3/tv/1429/season/4')) {
            return http.Response(
              jsonEncode({
                'season_number': 4,
                'episodes': [
                  {
                    'episode_number': 1,
                    'name': '海的另一边',
                    'still_path': '/s4_still.jpg',
                    'vote_average': 9.1,
                    'vote_count': 80,
                  }
                ],
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          return http.Response('{}', 404);
        });

        final tmdb = TmdbArtworkService(httpClient: stub);
        const cfg = TmdbConfig(
          enabled: true,
          apiKey: 'unit-test-tmdb-key',
          apiBaseUrl: 'https://tmdb.proxy.test',
          imageBaseUrl: 'https://tmdb.proxy.test',
          language: 'zh-CN',
        );

        final heroS1 = await tmdb.fetchCleanBackdropAndLogo(
          title: '进击的巨人 第一季',
          preferTv: true,
          config: cfg,
        );
        final heroS3 = await tmdb.fetchCleanBackdropAndLogo(
          title: '进击的巨人 第三季',
          preferTv: true,
          config: cfg,
        );
        final heroS4 = await tmdb.fetchCleanBackdropAndLogo(
          title: '进击的巨人 第四季',
          preferTv: true,
          config: cfg,
        );

        expect(heroS1?.cleanBackdropUrl, 'https://tmdb.proxy.test/t/p/w1280/bd_s1.jpg');
        expect(heroS3?.cleanBackdropUrl, 'https://tmdb.proxy.test/t/p/w1280/s3_still.jpg');
        expect(heroS4?.cleanBackdropUrl, 'https://tmdb.proxy.test/t/p/w1280/s4_still.jpg');
        expect(heroS3?.clearLogoUrl, 'https://tmdb.proxy.test/t/p/w500/aot_logo_zh.png');
        expect(heroS4?.clearLogoUrl, 'https://tmdb.proxy.test/t/p/w500/aot_logo_zh.png');

        // Verify Douban seasonal backdrop lookup avoids live-action movies and picks matching season.
        final doubanStub = _StubHttpClient((req) async {
          final p = req.url.path;
          if (p.contains('/search/weixin')) {
            return http.Response(
              jsonEncode({
                'subjects': {
                  'items': [
                    {
                      'target_type': 'movie',
                      'target': {
                        'id': '999001',
                        'title': '进击的巨人 真人版',
                        'year': '2020',
                        'card_subtitle': '2020 / 日本 / 动作 / 真人电影',
                      },
                    },
                    {
                      'target_type': 'tv',
                      'target': {
                        'id': '34452223',
                        'title': '进击的巨人 最终季',
                        'year': '2020',
                        'card_subtitle': '2020 / 日本 / 动画',
                      },
                    },
                  ],
                },
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (p.contains('/tv/34452223/photos')) {
            return http.Response(
              jsonEncode({
                'photos': [
                  {
                    'image': {
                      'large': {
                        'url': 'https://img3.doubanio.com/view/photo/l/public/p_s4_ok.jpg',
                        'width': 1920,
                        'height': 1080,
                      },
                    },
                  },
                ],
              }),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          return http.Response('{}', 404);
        });

        final doubanRes = await SeriesScraper.fetchDoubanCleanBackdrop(
          '进击的巨人 第四季',
          year: '2020',
          preferTv: true,
          client: doubanStub,
        );
        expect(doubanRes, isNotNull);
        expect(doubanRes!.doubanId, '34452223');
        expect(doubanRes.url, contains('p_s4_ok.jpg'));
      },
    );

    test(
      'rewriteTmdbImageUrlToActiveMirror rewrites stale hosts to current mirror and caps custom mirror sizes',
      () {
        final prevCfg = TmdbArtworkService.currentConfig;
        addTearDown(() => TmdbArtworkService.currentConfig = prevCfg);

        TmdbArtworkService.currentConfig = const TmdbConfig(
          enabled: true,
          apiKey: 'unit-test-key',
          apiBaseUrl: 'https://tmdb-vercel.example.test',
          imageBaseUrl: 'https://tmdb-cf.example.test',
          language: 'zh-CN',
        );

        expect(
          MacosHeadlessCoreBridge.rewriteTmdbImageUrlToActiveMirror(
            'https://tmdb-vercel.example.test/t/p/w780/xianni.jpg',
            preferLandscape: false,
          ),
          'https://tmdb-cf.example.test/t/p/w500/xianni.jpg',
        );
        expect(
          MacosHeadlessCoreBridge.rewriteTmdbImageUrlToActiveMirror(
            'https://image.tmdb.org/t/p/original/aot_s3.jpg',
            preferLandscape: true,
          ),
          'https://tmdb-cf.example.test/t/p/w1280/aot_s3.jpg',
        );
        expect(
          MacosHeadlessCoreBridge.rewriteTmdbImageUrlToActiveMirror(
            'https://img3.doubanio.com/view/photo/l/public/p123.jpg',
            preferLandscape: false,
          ),
          'https://img3.doubanio.com/view/photo/l/public/p123.jpg',
        );
      },
    );

    test(
      'DandanplayProvider strips danmu_api platform tags, prefers official platform mirrors, and blocks spinoffs',
      () async {
        expect(
          SeriesScraper.normalizeWorkCoreTitle('光阴之外(2025)【国漫】from youku'),
          '光阴之外',
        );
        expect(
          SeriesScraper.normalizeWorkCoreTitle('仙逆 第一季(2023)【国漫】from tencent'),
          '仙逆',
        );
        expect(
          SeriesScraper.areWorkTitlesEquivalent(
            '光阴之外',
            '光阴之外(2025)【国漫】from youku',
          ),
          isTrue,
        );
        expect(
          SeriesScraper.areWorkTitlesEquivalent(
            '进击的巨人',
            '进击的巨人(真人版前篇)(2015)【电影】from renren',
          ),
          isFalse,
        );

        const origin = 'https://danmu.example.test/token';
        final stub = _StubHttpClient((req) async {
          if (req.url.path.endsWith('/api/v2/match')) {
            return http.Response(
              jsonEncode({'errorCode': 0, 'success': true, 'isMatched': false, 'matches': []}),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (req.url.path.endsWith('/api/v2/search/episodes')) {
            final anime = req.url.queryParameters['anime'] ?? '';
            if (anime == '仙逆') {
              return http.Response(
                jsonEncode({
                  'errorCode': 0,
                  'success': true,
                  'animes': [
                    {
                      'animeId': 4874577,
                      'animeTitle': '仙逆 第一季(2023)【国漫】from tencent',
                      'episodes': [
                        {'episodeId': 1001, 'episodeTitle': '【qq】 仙逆 第1话 离乡'},
                      ],
                    },
                    {
                      'animeId': 245754,
                      'animeTitle': '仙逆(2023)【动漫】from 360',
                      'episodes': [
                        {'episodeId': 1002, 'episodeTitle': '【qq】 第1集'},
                      ],
                    },
                    {
                      'animeId': 290805,
                      'animeTitle': '仙逆剧场版 弑仙之战(2026)【动漫】from 360',
                      'episodes': [
                        {'episodeId': 1003, 'episodeTitle': '【qq】 第1集'},
                      ],
                    },
                  ],
                }),
                200,
                headers: {'content-type': 'application/json; charset=utf-8'},
              );
            }
          }
          return http.Response(
            jsonEncode({'errorCode': 0, 'success': true, 'animes': []}),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          );
        });

        final provider = DandanplayProvider(
          multilineServerUrls: origin,
          client: stub,
        );
        addTearDown(provider.close);

        const query = DanmuMatchQuery(title: '仙逆', episodeIndex: 1);
        final candidates = await provider.matchOrSearch(query);
        final picked = DandanplayProvider.selectUniqueAutoBindCandidate(
          candidates,
          query: query,
          preferredOrigins: const [origin],
        );
        expect(picked, isNotNull);
        expect(picked!.animeId, '4874577');
        expect(picked.animeTitle, contains('from tencent'));
      },
    );

    test(
      'netdisk dirty title cleaning, sequel separation, and strict Bing caption matching prevent wrong search posters',
      () {
        // 1. Nested brackets & anti-censorship spaces emitted by ypanso/netdisk sources
        expect(
          PosterLoader.cleanTitleForQuery('斗罗大陆 2 [[国漫] 斗 罗 大 陆 2 绝世唐门]'),
          '斗罗大陆 2',
        );
        expect(
          PosterLoader.cleanTitleForQuery('斗罗大陆 2 [国漫] 斗 罗 大 陆 2 绝世唐门'),
          '斗罗大陆 2 绝世唐门',
        );
        expect(
          PosterLoader.cleanTitleForQuery('斗罗大陆 2 [斗 罗 大陆 2]'),
          '斗罗大陆 2',
        );
        expect(
          PosterLoader.cleanTitleForQuery('【流浪地球2】'),
          '流浪地球2',
        );
        expect(
          TmdbArtworkService.cleanSearchTitle('斗罗大陆 2 [[国漫] 斗 罗 大 陆 2 绝世唐门]'),
          '斗罗大陆 2',
        );
        expect(
          TmdbArtworkService.cleanSearchTitle('斗罗大陆 2 [国漫] 斗 罗 大 陆 2 绝世唐门'),
          '斗罗大陆 2 绝世唐门',
        );

        // 2. Sequel number matching: reject bare franchise root (`斗罗大陆` live-action)
        //    and wrong sequels (`斗罗大陆3`), while matching sequel subtitle (`斗罗大陆Ⅱ绝世唐门`)
        expect(
          PosterLoader.isSameWorkTitle('斗罗大陆', '斗罗大陆 2'),
          isFalse,
        );
        expect(
          PosterLoader.isSameWorkTitle('斗罗大陆3 龙王传说', '斗罗大陆 2'),
          isFalse,
        );
        expect(
          PosterLoader.isSameWorkTitle('斗罗大陆Ⅱ绝世唐门 年番1', '斗罗大陆 2'),
          isTrue,
        );
        expect(
          PosterLoader.isSameWorkTitle('斗罗大陆Ⅱ绝世唐门 剧场版', '斗罗大陆 2'),
          isFalse,
        );
        expect(
          PosterLoader.isSameWorkTitle(
            '斗罗大陆Ⅱ绝世唐门 年番1',
            '斗罗大陆 2 [[国漫] 斗 罗 大 陆 2 ...]',
          ),
          isTrue,
        );

        // 3. Bing caption filter blocks unrelated movies (`八仙！`, `熊出没`) and year-collision (`斗罗大陆2021`)
        expect(
          PosterLoader.matchesBingPosterCaption('电影《八仙！》7月24日官方海报', '斗罗大陆 2'),
          isFalse,
        );
        expect(
          PosterLoader.matchesBingPosterCaption('《熊出没》春节档动画电影海报', '斗罗大陆 2'),
          isFalse,
        );
        expect(
          PosterLoader.matchesBingPosterCaption('《斗罗大陆》2021电视剧官方海报', '斗罗大陆 2'),
          isFalse,
        );
        expect(
          PosterLoader.matchesBingPosterCaption('《斗罗大陆2绝世唐门》动画官方海报', '斗罗大陆 2'),
          isTrue,
        );
      },
    );

    test(
      'cross-device WatchHistory sync aligns Android fields (driveKey/episodeMediaId/episodeKey) and matches equivalent netdisk lines & episode numbers',
      () async {
        // 1. Deterministic mid:v1 & epk1 generation + secret/loopback rejection
        const epUrl =
            'https://cdn.example.test/vod/ep54.m3u8?id=54&token=secret123&expires=999999#frag';
        const epUrlRotatedToken =
            'https://cdn.example.test/vod/ep54.m3u8?id=54&token=rotated999&expires=111111';
        final mid1 = WatchHistoryEntry.mediaIdentityForUrl(epUrl);
        final mid2 = WatchHistoryEntry.mediaIdentityForUrl(epUrlRotatedToken);
        expect(WatchHistoryEntry.isCanonicalMediaId(mid1), isTrue);
        expect(mid1, mid2);
        expect(
          WatchHistoryEntry.mediaIdentityForUrl('http://127.0.0.1:8888/proxy/1'),
          isEmpty,
        );
        expect(WatchHistoryEntry.stableEpisodeKey(epUrl), isEmpty);
        final cleanEpk = WatchHistoryEntry.stableEpisodeKey(
          'https://cdn.example.test/vod/ep54.m3u8?id=54',
        );
        expect(WatchHistoryEntry.isCanonicalEpisodeKey(cleanEpk), isTrue);

        // 2. Android -> macOS cross-line / cross-filename matching
        final androidEntry = WatchHistoryEntry.fromJson({
          'site': 'wogg',
          'id': '/voddetail/888.html',
          'title': '光阴之外',
          'line': '夸父智1',
          'lineId': 'line_quark_1',
          'driveKey': 'quark',
          'episode': '第54集',
          'episodeKey': cleanEpk,
          'episodeMediaId': mid1,
          'shareUrl': 'https://pan.quark.cn/s/abc12345',
          'tmdbKey': 'tv:250001',
          'doubanId': '36000001',
          'mediaYear': '2026',
          'index': 53,
          'position': 612000,
          'duration': 1400000,
          'updated': 1766700000000,
        });

        // Preserves every Android field in toJson()
        final roundTripped = androidEntry.toJson();
        expect(roundTripped['lineId'], 'line_quark_1');
        expect(roundTripped['driveKey'], 'quark');
        expect(roundTripped['episodeKey'], cleanEpk);
        expect(roundTripped['episodeMediaId'], mid1);
        expect(roundTripped['shareUrl'], 'https://pan.quark.cn/s/abc12345');
        expect(roundTripped['tmdbKey'], 'tv:250001');
        expect(roundTripped['doubanId'], '36000001');
        expect(roundTripped['mediaYear'], '2026');

        // Matches macOS line `夸克网盘` + filename `S01E54.4K.HQ-GM.mp4`
        expect(
          androidEntry.matchesEpisode(
            candidateLineName: '夸克网盘',
            candidateEpisodeName: 'S01E54.4K.HQ-GM.mp4',
            candidateEpisodeUrl: 'mmshare://https://pan.quark.cn/s/abc12345',
            candidateIndex: 0,
          ),
          isTrue,
        );
        // Rejects different drive (`百度网盘 5` vs `quark`)
        expect(
          androidEntry.matchesEpisode(
            candidateLineName: '百度网盘 5',
            candidateEpisodeName: 'S01E54.4K.HQ-GM.mp4',
            candidateEpisodeUrl: 'mmshare://https://pan.baidu.com/s/xyz999',
            candidateIndex: 0,
          ),
          isFalse,
        );
        // Rejects wrong episode number and trailer mismatch
        expect(
          androidEntry.matchesEpisode(
            candidateLineName: '夸克网盘',
            candidateEpisodeName: 'S01E55.4K.HQ-GM.mp4',
            candidateIndex: 1,
          ),
          isFalse,
        );
        expect(
          androidEntry.matchesEpisode(
            candidateLineName: '夸克网盘',
            candidateEpisodeName: '第54集预告',
            candidateIndex: 0,
          ),
          isFalse,
        );

        // 3. StorageService mergeSyncPayload & upsertWatchHistory preserve Android fields
        SharedPreferences.setMockInitialValues(<String, Object>{});
        final storage = await StorageService.init();
        final remotePayload = jsonEncode({
          'schema': 'marco-movie-sync',
          'version': 1,
          'updated': 1766700000000,
          'watch_history': [roundTripped],
          'favorites': [],
          'tombstones': {},
        });
        final merged = await storage.mergeSyncPayload(remotePayload);
        expect(merged.historyCount, 1);
        final saved = storage.getWatchHistory().first;
        expect(saved.driveKey, 'quark');
        expect(saved.lineId, 'line_quark_1');
        expect(saved.episodeKey, cleanEpk);
        expect(saved.episodeMediaId, mid1);
        expect(saved.tmdbKey, 'tv:250001');

        // Continuing same episode on macOS preserves compatible Android episodeKey/lineId/tmdbKey
        await storage.upsertWatchHistory(
          WatchHistoryEntry(
            site: 'wogg',
            id: '/voddetail/888.html',
            title: '光阴之外',
            line: '夸克网盘',
            driveKey: 'quark',
            episode: 'S01E54.4K.HQ-GM.mp4',
            episodeMediaId: mid1,
            index: 0,
            position: 700000,
            duration: 1400000,
            updated: 1766700050000,
          ),
          triggerSync: false,
        );
        final afterSameEp = storage.getWatchHistory().first;
        expect(afterSameEp.position, 700000);
        expect(afterSameEp.lineId, 'line_quark_1');
        expect(afterSameEp.episodeKey, cleanEpk);
        expect(afterSameEp.tmdbKey, 'tv:250001');

        // Switching to a DIFFERENT episode (E55) must NOT inherit E54's episodeKey/episodeMediaId
        await storage.upsertWatchHistory(
          WatchHistoryEntry(
            site: 'wogg',
            id: '/voddetail/888.html',
            title: '光阴之外',
            line: '夸克网盘',
            driveKey: 'quark',
            episode: 'S01E55.4K.HQ-GM.mp4',
            index: 1,
            position: 15000,
            duration: 1400000,
            updated: 1766700100000,
          ),
          triggerSync: false,
        );
        final afterNextEp = storage.getWatchHistory().first;
        expect(afterNextEp.episode, 'S01E55.4K.HQ-GM.mp4');
        expect(afterNextEp.episodeKey, isEmpty);
        expect(afterNextEp.episodeMediaId, isEmpty);
        expect(afterNextEp.tmdbKey, 'tv:250001');
      },
    );

    test(
      'extras sync (TMDB mirrors without API key, skip intro/outro, and favorited-only scrape calibrations) round-trips via WebDAV sidecar cleanly',
      () async {
        expect(
          StorageService.resolveWebdavExtrasFileUrl(
            'https://dav.example.test/dav/MarcoMovie/',
          ),
          'https://dav.example.test/dav/MarcoMovie/marco-movie-sync.extras.json',
        );
        expect(
          StorageService.resolveWebdavExtrasFileUrl(
            'https://dav.example.test/dav/family.json',
          ),
          'https://dav.example.test/dav/family.extras.json',
        );

        // Device A: configure TMDB (with secret key + mirrors), skip times,
        // one favorited series calibration and one NON-favorited series calibration.
        SharedPreferences.setMockInitialValues(<String, Object>{});
        final devA = await StorageService.init();
        await devA.setTmdbApiKey('super-secret-tmdb-token');
        await devA.setTmdbApiBaseUrl(
          'https://api-mirror.example.test',
          triggerSync: false,
        );
        await devA.setTmdbImageBaseUrl(
          'https://img-mirror.example.test',
          triggerSync: false,
        );
        await devA.setSkipIntroSec(85, triggerSync: false);
        await devA.setSkipOutroSec(115, triggerSync: false);
        await devA.setVideoSkipIntroSec('wogg', 'fav_1', 92);
        await devA.setVideoSkipOutroSec('wogg', 'fav_1', 130);

        const favSite = CmsSite(
          key: 'wogg',
          name: '玩偶哥哥',
          type: 1,
          api: 'https://wogg.example.test/api',
        );
        await devA.toggleFavorite(
          favSite,
          const CmsVideo(id: 'fav_1', title: '仙逆'),
        );
        await devA.saveSeriesScrapeOverride(
          'wogg',
          'fav_1',
          const SeriesScrapeOverride(
            source: 'tmdb',
            subjectId: 'tv:233856',
            matchedTitle: '仙逆',
            matchedYear: '2023',
            episodeCalibrations: {
              'raw:158.mkv': EpisodeManualCalibration(
                seasonNumber: 1,
                episodeNumber: 158,
                episodeTitle: '问道古神之地',
                episodeSummary: '王林在古神之地悟道突破。',
                episodeCoverUrl:
                    'https://img-mirror.example.test/t/p/w500/ep158.jpg',
              ),
            },
          ),
        );
        // Non-favorited series calibration must NEVER be exported.
        await devA.saveSeriesScrapeOverride(
          'wogg',
          'unfav_2',
          const SeriesScrapeOverride(
            source: 'tmdb',
            subjectId: 'tv:999999',
            matchedTitle: '未收藏剧集',
            matchedYear: '2025',
          ),
        );

        await devA.saveWebdavConfig(
          url: 'https://dav.example.test/dav/MarcoMovie/',
          user: 'alice',
          pass: 'pass',
          auto: false,
          syncSubs: false,
          syncHistory: true,
          syncDanmu: false,
          syncTmdbMirrors: true,
          syncSkipSettings: true,
          syncFavoriteCalibrations: true,
        );

        final exportedExtras = devA.exportExtrasPayload();
        expect(exportedExtras.contains('super-secret-tmdb-token'), isFalse);
        expect(exportedExtras.contains('api-mirror.example.test'), isTrue);
        expect(exportedExtras.contains('img-mirror.example.test'), isTrue);
        expect(exportedExtras.contains('fav_1'), isTrue);
        expect(exportedExtras.contains('问道古神之地'), isTrue);
        expect(exportedExtras.contains('unfav_2'), isFalse);

        // Simulated WebDAV server storing main + extras sidecar files
        final webdavFiles = <String, String>{};
        http.Client makeWebdavStub() => _StubHttpClient((req) async {
              final url = req.url.toString();
              if (req.method == 'GET') {
                final body = webdavFiles[url];
                if (body == null) return http.Response('Not Found', 404);
                return http.Response.bytes(
                  utf8.encode(body),
                  200,
                  headers: {
                    'etag': '"etag-${body.length}"',
                    'content-type': 'application/json; charset=utf-8',
                  },
                );
              }
              if (req.method == 'PUT') {
                final text = utf8.decode(await req.finalize().toBytes());
                webdavFiles[url] = text;
                return http.Response('', 201);
              }
              return http.Response('', 201);
            });

        await devA.saveWebdavConfig(
          url: 'https://dav.example.test/dav/MarcoMovie/',
          user: 'alice',
          pass: 'pass',
          auto: false,
          syncSubs: false,
          syncHistory: true,
          syncDanmu: false,
          syncTmdbMirrors: true,
          syncSkipSettings: true,
          syncFavoriteCalibrations: true,
        );
        final pushRes = await devA.syncWithWebdav(client: makeWebdavStub());
        expect(pushRes.favoriteCount, 1);
        expect(
          webdavFiles.containsKey(
            'https://dav.example.test/dav/MarcoMovie/marco-movie-sync.extras.json',
          ),
          isTrue,
        );

        // Device B (fresh Mac): syncs from WebDAV and receives favorites + TMDB mirrors
        // + skip times + favorited-series calibration in one sync pass!
        SharedPreferences.setMockInitialValues(<String, Object>{});
        final devB = await StorageService.init();
        await devB.saveWebdavConfig(
          url: 'https://dav.example.test/dav/MarcoMovie/',
          user: 'alice',
          pass: 'pass',
          auto: false,
          syncSubs: false,
          syncHistory: true,
          syncDanmu: false,
          syncTmdbMirrors: true,
          syncSkipSettings: true,
          syncFavoriteCalibrations: true,
        );
        final pullRes = await devB.syncWithWebdav(client: makeWebdavStub());
        expect(pullRes.changed, isTrue);
        expect(devB.tmdbApiKey, isEmpty);
        expect(devB.tmdbApiBaseUrl, 'https://api-mirror.example.test');
        expect(devB.tmdbImageBaseUrl, 'https://img-mirror.example.test');
        expect(devB.skipIntroSec, 85);
        expect(devB.skipOutroSec, 115);
        expect(devB.getVideoSkipIntroSec('wogg', 'fav_1'), 92);
        expect(devB.getVideoSkipOutroSec('wogg', 'fav_1'), 130);
        final pulledOv = devB.getSeriesScrapeOverride('wogg', 'fav_1');
        expect(pulledOv, isNotNull);
        expect(pulledOv!.subjectId, 'tv:233856');
        expect(
          pulledOv.episodeCalibrations['raw:158.mkv']?.episodeTitle,
          '问道古神之地',
        );
        expect(devB.getSeriesScrapeOverride('wogg', 'unfav_2'), isNull);
      },
    );

    test(
      'PosterLoader rejects 52-byte 1x1 GIF / tiny PNG placeholders and accepts real posters',
      () {
        // Exact 52-byte 1x1 transparent GIF returned by dead gimg0.baidu.com proxy URLs.
        final baidu1x1Gif = Uint8List.fromList(<int>[
          0x47, 0x49, 0x46, 0x38, 0x39, 0x61, // GIF89a
          0x01, 0x00, 0x01, 0x00, // 1x1 logical screen
          ...List<int>.filled(42, 0x00),
        ]);
        expect(PosterLoader.looksLikeValidPosterBytes(baidu1x1Gif), isFalse);

        // Even if a 1x1 GIF is padded beyond 256 bytes, header dimension guard rejects it.
        final padded1x1Gif = Uint8List.fromList(<int>[
          0x47, 0x49, 0x46, 0x38, 0x39, 0x61, // GIF89a
          0x01, 0x00, 0x01, 0x00, // 1x1
          ...List<int>.filled(300, 0x00),
        ]);
        expect(PosterLoader.looksLikeValidPosterBytes(padded1x1Gif), isFalse);

        // 1x1 PNG padded beyond 256 bytes is also rejected via IHDR dimensions.
        final padded1x1Png = Uint8List.fromList(<int>[
          0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
          0x00, 0x00, 0x00, 0x0D, // IHDR len
          0x49, 0x48, 0x44, 0x52, // IHDR
          0x00, 0x00, 0x00, 0x01, // width = 1
          0x00, 0x00, 0x00, 0x01, // height = 1
          ...List<int>.filled(300, 0x00),
        ]);
        expect(PosterLoader.looksLikeValidPosterBytes(padded1x1Png), isFalse);

        // Valid JPEG >= 256 bytes and valid 300x450 PNG pass.
        final validJpeg = Uint8List.fromList(<int>[
          0xFF, 0xD8, 0xFF, 0xE0,
          ...List<int>.filled(512, 0x42),
          0xFF, 0xD9,
        ]);
        expect(PosterLoader.looksLikeValidPosterBytes(validJpeg), isTrue);

        final validPng = Uint8List.fromList(<int>[
          0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
          0x00, 0x00, 0x00, 0x0D,
          0x49, 0x48, 0x44, 0x52,
          0x00, 0x00, 0x01, 0x2C, // width = 300
          0x00, 0x00, 0x01, 0xC2, // height = 450
          ...List<int>.filled(300, 0x00),
        ]);
        expect(PosterLoader.looksLikeValidPosterBytes(validPng), isTrue);
      },
    );

    test(
      'flushPendingSync(onlyIfPending: true) is a zero-network no-op when clean and pushes when progress is pending',
      () async {
        SharedPreferences.setMockInitialValues(<String, Object>{});
        final storage = await StorageService.init();
        await storage.saveWebdavConfig(
          url: 'https://dav.example.test/dav/MarcoMovie/',
          user: 'alice',
          pass: 'pass',
          auto: true,
          syncSubs: false,
          syncHistory: true,
          syncDanmu: false,
        );

        int networkCalls = 0;
        final webdavFiles = <String, String>{};
        final client = _StubHttpClient((req) async {
          networkCalls++;
          final url = req.url.toString();
          if (req.method == 'GET') {
            final body = webdavFiles[url];
            if (body == null) return http.Response('Not Found', 404);
            return http.Response.bytes(
              utf8.encode(body),
              200,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          if (req.method == 'PUT') {
            webdavFiles[url] =
                req is http.Request ? utf8.decode(req.bodyBytes) : '';
            return http.Response('', 201);
          }
          return http.Response('', 201);
        });

        // 1. Clean state (no pending timer): zero network calls on exit.
        expect(storage.hasPendingAutoSync, isFalse);
        await storage.flushPendingSync(onlyIfPending: true, client: client);
        expect(networkCalls, 0);

        // 2. Record playback progress (arms auto-sync debounce timer):
        //    flushPendingSync(onlyIfPending: true) pushes immediately and clears timer.
        await storage.upsertWatchHistory(
          WatchHistoryEntry.fromJson({
            'id': '76594',
            'site': 'wogg',
            'title': '进击的巨人 第四季',
            'poster': '',
            'index': 1,
            'episode': '第 2 集',
            'line': '夸克',
            'position': 120000,
            'duration': 1440000,
            'updated': DateTime.now().millisecondsSinceEpoch,
          }),
          immediate: true,
        );
        expect(storage.hasPendingAutoSync, isTrue);
        await storage.flushPendingSync(onlyIfPending: true, client: client);
        expect(networkCalls, greaterThan(0));
        expect(storage.hasPendingAutoSync, isFalse);
        expect(
          webdavFiles['https://dav.example.test/dav/MarcoMovie/marco-movie-sync.json'],
          contains('进击的巨人 第四季'),
        );
      },
    );
  });
}
