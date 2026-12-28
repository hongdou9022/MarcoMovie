// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;

import 'package:marco_movie/core/cross_source_history_merger.dart';
import 'package:marco_movie/core/favorite_update_service.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/online_subtitle_service.dart';
import 'package:marco_movie/core/tracking_rating_service.dart';

class _StubClient extends http.BaseClient {
  final Future<http.Response> Function(http.BaseRequest req) handler;
  _StubClient(this.handler);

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

void main() {
  group('1. CrossSourceHistoryMerger', () {
    test(
      'collapses cross-source duplicates by TMDB/Douban/Title, blocks season conflicts, and backfills sibling metadata',
      () {
        final s4SourceA = WatchHistoryEntry.fromJson({
          'site': 'wogg',
          'id': '76594',
          'title': '进击的巨人 第四季',
          'poster': 'https://img.example/aot_s4.jpg',
          'line': '夸克网盘',
          'episode': '第2集',
          'tmdbKey': 'tv:1429',
          'index': 1,
          'position': 180000,
          'duration': 1440000,
          'updated': 1000,
        });
        final s4SourceB = WatchHistoryEntry.fromJson({
          'site': 'rebo',
          'id': '99001',
          'title': '进击的巨人 第四季 [4K 臻彩]',
          'poster': '', // Missing poster on newer entry should backfill from A
          'line': '默认线路',
          'episode': 'S04E02',
          'tmdbKey': 'tv:1429',
          'index': 1,
          'position': 620000,
          'duration': 1440000,
          'updated': 2000,
        });
        final s3SourceA = WatchHistoryEntry.fromJson({
          'site': 'wogg',
          'id': '76595',
          'title': '进击的巨人 第三季',
          'poster': 'https://img.example/aot_s3.jpg',
          'line': '夸克网盘',
          'episode': '第22集',
          'tmdbKey': 'tv:1429', // Same TMDB show ID, different explicit season!
          'index': 21,
          'position': 900000,
          'duration': 1440000,
          'updated': 1500,
        });

        final collapsed = CrossSourceHistoryMerger.collapseForDisplay(
          [s4SourceA, s4SourceB, s3SourceA],
          mergeAcrossSources: true,
        );
        // Season 4 across wogg+rebo merged into 1; Season 3 kept separate!
        expect(collapsed, hasLength(2));
        expect(collapsed.first.site, 'rebo');
        expect(collapsed.first.position, 620000);
        expect(collapsed.first.poster, 'https://img.example/aot_s4.jpg');
        expect(collapsed.last.id, '76595');

        // Removal returns BOTH underlying Season 4 rows, leaving Season 3 intact.
        final removal = CrossSourceHistoryMerger.matchingEntriesForRemoval(
          [s4SourceA, s4SourceB, s3SourceA],
          siteKey: 'rebo',
          videoId: '99001',
          mergeAcrossSources: true,
        );
        expect(removal.map((e) => '${e.site}:${e.id}').toSet(), {
          'wogg:76594',
          'rebo:99001',
        });
      },
    );

    test(
      'findBestBookmarkForEpisode resumes freshest cross-source progress for matching episode and blocks trailers',
      () {
        final hist = [
          WatchHistoryEntry.fromJson({
            'site': 'rebo',
            'id': '99001',
            'title': '光阴之外',
            'line': '高速专线',
            'episode': '第54集',
            'index': 53,
            'position': 845000,
            'duration': 1360000,
            'updated': 5000,
          }),
        ];

        final hit = CrossSourceHistoryMerger.findBestBookmarkForEpisode(
          hist,
          siteKey: 'wogg',
          videoId: '115508',
          title: '光阴之外 (2026)',
          lineName: '百度网盘 5',
          episodeName: 'S01E54.4K.HQ-GM.mp4',
          episodeIndex: 0,
          episodeNumber: 54,
          mergeAcrossSources: true,
        );
        expect(hit, isNotNull);
        expect(hit!.fromCrossSource, isTrue);
        expect(hit.resumePositionMs, 845000);

        final wrongEp = CrossSourceHistoryMerger.findBestBookmarkForEpisode(
          hist,
          siteKey: 'wogg',
          videoId: '115508',
          title: '光阴之外',
          lineName: '百度网盘 5',
          episodeName: 'S01E55.4K.HQ-GM.mp4',
          episodeIndex: 1,
          episodeNumber: 55,
          mergeAcrossSources: true,
        );
        expect(wrongEp, isNull);

        final trailer = CrossSourceHistoryMerger.findBestBookmarkForEpisode(
          hist,
          siteKey: 'wogg',
          videoId: '115508',
          title: '光阴之外',
          lineName: '百度网盘 5',
          episodeName: '第54集预告',
          episodeIndex: 2,
          mergeAcrossSources: true,
        );
        expect(trailer, isNull);
      },
    );
  });

  group('2. OnlineSubtitleService', () {
    test(
      'normalizes default vs manual queries and searches Assrt + OpenSubtitles in parallel',
      () async {
        expect(
          OnlineSubtitleService.defaultOnlineSubtitleQuery(
            '进击的巨人 第四季 [4K 臻彩 国语] 更新至28集',
          ),
          '进击的巨人 第四季',
        );
        expect(
          OnlineSubtitleService.normalizeManualSubtitleQuery(
            '  Attack on Titan   S04E02  2020 ',
          ),
          'Attack on Titan S04E02 2020',
        );

        final stub = _StubClient((req) async {
          final url = req.url.toString();
          if (url.contains('api.assrt.net/v1/sub/search')) {
            return http.Response.bytes(
              utf8.encode(jsonEncode({
                'status': 0,
                'sub': {
                  'subs': [
                    {
                      'id': 88101,
                      'native_name': '进击的巨人.S04E02.简日双语.ass',
                      'subtype': 'ass',
                      'lang': {'desc': '简日双语'},
                    },
                  ],
                },
              })),
              200,
            );
          }
          if (url.contains('api.opensubtitles.com/api/v1/subtitles')) {
            return http.Response.bytes(
              utf8.encode(jsonEncode({
                'data': [
                  {
                    'attributes': {
                      'release': 'Attack.on.Titan.S04E02.1080p',
                      'language': 'zh-cn',
                      'files': [
                        {'file_id': 99202, 'file_name': 'aot_s04e02.srt'},
                      ],
                    },
                  },
                ],
              })),
              200,
            );
          }
          return http.Response('not found', 404);
        });

        final res = await OnlineSubtitleService.search(
          query: '进击的巨人 第四季 [4K]',
          assrtToken: 'test-assrt',
          openSubtitlesApiKey: 'test-os',
          client: stub,
        );
        expect(res.configuredProviders, ['assrt', 'opensubtitles']);
        expect(res.candidates, hasLength(2));
        expect(res.candidates[0].provider, 'assrt');
        expect(res.candidates[0].format, 'ASS');
        expect(res.candidates[1].provider, 'opensubtitles');
        expect(res.candidates[1].id, '99202');
      },
    );

    test(
      'stages ZIP subtitle archives by selecting Simplified Chinese bilingual ASS over English SRT and skips __MACOSX',
      () async {
        final archive = Archive();
        final macJunk = utf8.encode('garbage');
        archive.addFile(
          ArchiveFile('__MACOSX/._sub.ass', macJunk.length, macJunk),
        );
        final engSrt = utf8.encode(
          '1\n00:00:01,000 --> 00:00:03,000\nHello world\n',
        );
        archive.addFile(
          ArchiveFile('subs/episode.eng.srt', engSrt.length, engSrt),
        );
        final chsAss = utf8.encode(
          '[Script Info]\nTitle: Test\n[Events]\nFormat: Layer, Start, End, Text\nDialogue: 0,0:00:01.00,0:00:03.00,简体双语字幕\n',
        );
        archive.addFile(
          ArchiveFile('subs/episode.chs.bilingual.ass', chsAss.length, chsAss),
        );
        final zipBytes = Uint8List.fromList(ZipEncoder().encode(archive));

        final tempDir = await Directory.systemTemp.createTemp('marco_sub_test_');
        addTearDown(() async {
          if (await tempDir.exists()) await tempDir.delete(recursive: true);
        });

        final staged = await OnlineSubtitleService.stageSubtitleBytes(
          cacheDir: tempDir,
          rawBytes: zipBytes,
          fileName: 'pack.zip',
          candidate: const OnlineSubtitleCandidate(
            provider: 'assrt',
            id: '88101',
            title: '进击的巨人 简日双语',
            language: '简日双语',
            format: 'ASS',
          ),
        );
        expect(staged.formatExt, 'ass');
        expect(File(staged.filePath).existsSync(), isTrue);
        final content = await File(staged.filePath).readAsString();
        expect(content, contains('简体双语字幕'));
      },
    );

    test(
      'rejects loopback/non-http download URLs and aborts streaming downloads exceeding 6MB',
      () async {
        expect(
          () => OnlineSubtitleService.validateSubtitleDownloadUri(
            'http://127.0.0.1:8080/sub.srt',
          ),
          throwsFormatException,
        );
        expect(
          () => OnlineSubtitleService.validateSubtitleDownloadUri(
            'file:///etc/passwd',
          ),
          throwsFormatException,
        );

        final tempDir =
            await Directory.systemTemp.createTemp('marco_sub_bound_');
        addTearDown(() async {
          if (await tempDir.exists()) await tempDir.delete(recursive: true);
        });

        final oversizedStub = _StubClient((req) async {
          final url = req.url.toString();
          if (url.contains('api.opensubtitles.com/api/v1/download')) {
            return http.Response.bytes(
              utf8.encode(jsonEncode({
                'link': 'https://cdn.example/huge.srt',
                'file_name': 'huge.srt',
              })),
              200,
            );
          }
          return http.Response.bytes(
            Uint8List(OnlineSubtitleService.maxSubtitleBytes + 1024),
            200,
          );
        });

        await expectLater(
          OnlineSubtitleService.downloadAndStage(
            candidate: const OnlineSubtitleCandidate(
              provider: 'opensubtitles',
              id: '99202',
              title: 'Oversized Sub',
              language: 'zh-cn',
              format: 'SRT',
            ),
            cacheDir: tempDir,
            openSubtitlesApiKey: 'test-os',
            client: oversizedStub,
          ),
          throwsFormatException,
        );
      },
    );
  });

  group('3. TrackingRatingService (Multi-Platform Ratings & Unified Follow Calendar)', () {
    test(
      'parses MDBList multi-scores, verifies connectivity errors, and aggregates Bangumi + MDBList + Douban',
      () async {
        final mdbJson = jsonEncode({
          'score': 87,
          'tmdbid': 1429,
          'imdbid': 'tt2560140',
          'ratings': [
            {'source': 'imdb', 'value': 9.1},
            {'source': 'tomatoes', 'value': 95},
            {'source': 'tomatoesaudience', 'value': 93},
            {'source': 'metacritic', 'value': 84},
            {'source': 'trakt', 'value': 86},
            {'source': 'tmdb', 'value': 8.7},
          ],
        });
        final parsed = TrackingRatingService.parseMdblistResponse(mdbJson);
        expect(parsed.imdb, 9.1);
        expect(parsed.rottenTomatoes, 95);
        expect(parsed.rtAudience, 93);
        expect(parsed.metacritic, 84);
        expect(parsed.trakt, 8.6);
        expect(parsed.tmdb, 8.7);
        expect(parsed.mdblistScore, 87);

        final stub = _StubClient((req) async {
          final url = req.url.toString();
          if (url.contains('api.bgm.tv/search/subject/')) {
            return http.Response.bytes(
              utf8.encode(jsonEncode({
                'list': [
                  {
                    'id': 285666,
                    'name': '進撃の巨人 The Final Season',
                    'name_cn': '进击的巨人 最终季',
                    'rating': {'score': 8.6},
                  },
                ],
              })),
              200,
            );
          }
          if (url.contains('api.mdblist.com/tmdb/show/1429')) {
            return http.Response.bytes(utf8.encode(mdbJson), 200);
          }
          if (url.contains('api.mdblist.com/tmdb/movie/550')) {
            if (url.contains('bad-key')) {
              return http.Response('{"error":"Invalid API key"}', 401);
            }
            return http.Response.bytes(utf8.encode(mdbJson), 200);
          }
          return http.Response('{}', 404);
        });

        final badConn = await TrackingRatingService.testMdblistConnectivity(
          'bad-key',
          client: stub,
        );
        expect(badConn.ok, isFalse);
        expect(badConn.message, contains('无效'));

        final okConn = await TrackingRatingService.testMdblistConnectivity(
          'good-key',
          client: stub,
        );
        expect(okConn.ok, isTrue);

        final agg = await TrackingRatingService.lookupRatings(
          rawTitle: '进击的巨人 第四季',
          tmdbId: 1429,
          isTv: true,
          knownDouban: 9.3,
          mdblistApiKey: 'good-key',
          client: stub,
        );
        expect(agg.douban, 9.3);
        expect(agg.bangumi, 8.6);
        expect(agg.imdb, 9.1);
        expect(agg.rottenTomatoes, 95);
        expect(agg.tmdb, 8.7);
      },
    );

    test(
      'mergeWithFavorites fuses Bangumi calendar with local favorites and injects ongoing donghua onto air weekday',
      () {
        final base = [
          const FollowCalendarEntry(
            weekday: 6,
            title: '葬送的芙莉莲',
            subtitle: '每周放送',
            posterUrl: 'https://lain.bgm.tv/pic/frieren.jpg',
            rating: 8.9,
            sourceBadge: '每日放送',
          ),
          const FollowCalendarEntry(
            weekday: 6,
            title: '某热门新番',
            subtitle: '每周放送',
            posterUrl: 'https://lain.bgm.tv/pic/other.jpg',
            rating: 9.2,
            sourceBadge: '每日放送',
          ),
        ];
        final favs = [
          const FavoriteEntry(
            site: 'wogg',
            id: 'fav_frieren',
            title: '葬送的芙莉莲',
            poster: 'https://img.example/frieren.jpg',
          ),
          const FavoriteEntry(
            site: 'wogg',
            id: 'fav_xianni',
            title: '仙逆',
            poster: 'https://img.example/xianni.jpg',
          ),
        ];
        // 2026-12-26 is Saturday (weekday 6)!
        final updates = [
          const FavoriteUpdateRecord(
            site: 'wogg',
            videoId: 'fav_frieren',
            title: '葬送的芙莉莲',
            knownEpisodeCount: 27,
            latestEpisodeCount: 28,
            latestEpisodeLabel: '更新至第 28 集',
            latestAirDate: '2026-12-26',
            source: 'tmdb',
          ),
          const FavoriteUpdateRecord(
            site: 'wogg',
            videoId: 'fav_xianni',
            title: '仙逆',
            knownEpisodeCount: 170,
            latestEpisodeCount: 172,
            latestEpisodeLabel: '更新至第 172 集',
            latestEpisodeName: '古神之地',
            latestAirDate: '2026-12-26',
            source: 'tmdb',
          ),
        ];

        final merged = TrackingRatingService.mergeWithFavorites(
          baseEntries: base,
          favorites: favs,
          updateRecords: updates,
        );
        expect(merged, hasLength(3));
        // Both updated favorites sort ahead of higher-rated non-favorite!
        expect(merged[0].isFavoriteMatch, isTrue);
        expect(merged[0].hasNewUpdate, isTrue);
        expect(merged[1].isFavoriteMatch, isTrue);
        expect(merged[1].hasNewUpdate, isTrue);
        expect(
          merged.take(2).map((e) => e.title).toSet(),
          {'葬送的芙莉莲', '仙逆'},
        );
        final xianni = merged.firstWhere((e) => e.title == '仙逆');
        expect(xianni.weekday, 6);
        expect(xianni.favoriteSiteKey, 'wogg');
        expect(xianni.favoriteVideoId, 'fav_xianni');
        expect(xianni.newEpisodeDelta, 2);
        expect(merged[2].title, '某热门新番');
      },
    );
  });
}
