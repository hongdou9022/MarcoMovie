import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/catpaw_host.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/search_source_notice.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/spider_gateway.dart';
import 'package:marco_movie/core/spider_plugin_registry.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_search_session.dart';
import 'ct52_drives_test.dart' show storageForTest;
import 'guard_source_test.dart' show PortHost;

const _gateway = SpiderGatewayConfig(
  enabled: true,
  baseUrl: 'http://device.invalid:9981',
  token: '1234 5678 abcd ef00',
);
const _jar = 'https://library.invalid/plugin.jar';
final _bytes = utf8.encode('fixture');
final _source = CmsSite(
  key: 'ct@owner@ct_sample',
  originalKey: 'ct_sample',
  name: '瓜子',
  type: 3,
  api: 'csp_WexAiGuaziGuard',
  spider: '$_jar;md5;${md5.convert(_bytes)}',
  headers: const {
    'Authorization': 'import-only',
    'Cookie': 'private=import-only',
  },
);
const _video = CmsVideo(id: 'movie', title: 'Film');
const _listing = {
  'list': [
    {'vod_id': 'movie', 'vod_name': 'Film'},
  ],
};
const _detail = {
  'list': [
    {
      'vod_id': 'movie',
      'vod_name': 'Film',
      'vod_play_from': 'source',
      'vod_play_url': r'First$one#Second$two',
    },
  ],
};
const _media = 'https://cdn.invalid/video.mp4';

class _Fixture extends PortHost {
  final trace = <String>[];
  final requests = <Map>[];
  String failureCode = 'drpy_crypto_invalid';
  final local = <String, Object>{};
  void Function()? beforeFailure, beforeResponse;
  int status = 200;

  @override
  Future<String> callDrpy(
    String address,
    String method,
    List<Object?> args, {
    Completer<void>? cancellation,
  }) async {
    trace.add('local $method');
    if (local.containsKey(method)) return jsonEncode(local[method]);
    beforeFailure?.call();
    throw DrpySourceException(failureCode, 'fixture');
  }

  late final client = newClient();
  CmsClient newClient() => CmsClient(
    scriptHost: this,
    client: MockClient((req) async {
      if (req.method == 'GET') {
        expect(req.url.toString().split('?').first, _jar);
        expect(req.headers['Authorization'], isNot(startsWith('Bearer ')));
        return http.Response.bytes(_bytes, 200);
      }
      expect(req.url.toString(), '${_gateway.baseUrl}/marco-gateway/v1/invoke');
      expect(req.headers['Authorization'], 'Bearer 12345678abcdef00');
      expect(req.headers.containsKey('Cookie'), false);
      final body = utf8.decode(req.bodyBytes);
      expect(body, isNot(contains('import-only')));
      expect(body, isNot(contains('12345678abcdef00')));
      final request = jsonDecode(body) as Map;
      expect(request['protocol'], SpiderGatewayClient.protocolId);
      final action = request['action'];
      trace.add('gateway $action');
      requests.add(request);
      beforeResponse?.call();
      final data = switch (action) {
        'search' || 'category' || 'home' => _listing,
        'detail' => _detail,
        'play' => {
          'url': ['http://127.0.0.1:9999/foreign.mp4', _media],
        },
        _ => throw StateError('$action'),
      };
      return http.Response(
        jsonEncode(
          status == 200
              ? {'ok': true, 'data': data}
              : {'ok': false, 'error': 'unexpected private=import-only'},
        ),
        status,
      );
    }),
  );
}

void main() {
  final registry = SpiderPluginRegistry.instance;
  setUp(() => registry.setGatewayConfig(_gateway));
  tearDown(registry.resetForTesting);
  group('CT121 Windows WEX', () {
    test('CT131 reports only an invoked gateway, never its request or response', () async {
      final f = _Fixture()
        ..failureCode = 'drpy_http_connection_failed'
        ..status = 502;
      final session = WindowsSearchSession(f.client, '私有搜索词', [_source],
          accepts: () => true, exact: false);
      addTearDown(session.dispose);
      Future<WindowsSearchLine> dispatch(void Function() start) async {
        final done = Completer<void>();
        void changed() {
          if (!session.searching && !done.isCompleted) done.complete();
        }
        session.addListener(changed);
        start();
        await done.future.timeout(const Duration(seconds: 5));
        session.removeListener(changed);
        final result = session.lines.single;
        expect(result.notice, isNot(matches(
            'invalid|import-only|private|1234|abcdef00|私有搜索词|owner|http|Exception')));
        return result;
      }

      final local = await dispatch(session.start);
      expect(local.detail, startsWith('本机'));
      expect(local.detail, contains('片源连接失败'));
      expect(local.notice, isNot(matches('网关|配对|不支持|兼容')));
      expect(f.requests, isEmpty);
      f.failureCode = 'drpy_crypto_invalid';
      final failed = await dispatch(() => session.retry(local));
      expect(failed.detail, startsWith('已配对网关'));
      expect(failed.detail, contains('秒'));
      expect(failed.detail, contains('网关读取失败'));
      expect(failed.canRetry, isTrue);
      f.status = 200;
      final hit = await dispatch(() => session.retry(failed));
      expect(hit.failed, isFalse);
      expect(hit.detail, startsWith('已配对网关'));
      expect(session.results.single.$2.title, 'Film');
      expect(f.trace, [
        'local search',
        'local search', 'gateway search',
        'local search', 'gateway search',
      ]);
    });

    test('pairing guidance is shown only for compatible unpaired sites', () {
      const error = DrpySourceException('drpy_crypto_invalid', 'private');
      expect(searchSourceNotice(error, site: _source), isNot(contains('配对')));
      registry.setGatewayConfig(const SpiderGatewayConfig());
      expect(searchSourceNotice(error, site: _source), contains('蜘蛛扩展与网关'));
      expect(searchSourceNotice(error, site: _source.copyWith(isPrivate: true)),
          isNot(contains('配对')));
      expect(searchSourceNotice(const WindowsGatewayException()), contains('配对设备'));
    });

    test(
      'one paired fallback per failed operation, then play the returned native ID',
      () async {
        final f = _Fixture();
        expect(_source.usesSpiderGateway, false);
        final card = (await f.client.fetchSearch(
          _source,
          ' Film ',
          page: 2,
        )).videos.single;
        expect(f.requests.single['params'], {'wd': 'Film', 'pg': 2});
        expect(f.requests.single['site']['key'], _source.sourceKey);
        expect(f.requests.single['site']['jar'], _source.pluginReference);
        f.failureCode = 'drpy_source_response';
        final detail = await f.client.fetchDetail(_source, card);
        expect(f.requests.last['params'], {'id': 'movie'});
        final episode = detail.lines.single.episodes.last;
        expect(episode.isGatewayEpisode, true);
        final playable = await f.newClient().resolveEpisodeForPlayback(
          _source,
          episode,
        );
        expect(playable.url, _media);
        expect(playable.headers.containsKey('Authorization'), false);
        expect(playable.headers.containsKey('Cookie'), false);
        expect(f.requests.last['params'], {'flag': 'source', 'id': 'two'});
        expect(f.trace, [
          'local search',
          'gateway search',
          'local detail',
          'gateway detail',
          'gateway play',
        ]);
      },
    );

    test(
      'local hits and empty responses stay local, including playback',
      () async {
        final f = _Fixture();
        f.local['search'] = {'list': []};
        expect((await f.client.fetchSearch(_source, 'Film')).videos, isEmpty);
        f.local['home'] = {'list': []};
        f.local['homeVod'] = {'list': []};
        expect((await f.client.fetchHome(_source)).$2.videos, isEmpty);
        f.local['detail'] = {'list': []};
        expect((await f.client.fetchDetail(_source, _video)).lines, isEmpty);
        f.local['search'] = _listing;
        f.local['detail'] = _detail;
        f.local['play'] = {'url': _media};
        final card = (await f.client.fetchSearch(
          _source,
          'Film',
        )).videos.single;
        final detail = await f.client.fetchDetail(_source, card);
        final ep = detail.lines.single.episodes.last;
        expect(ep.isScriptEpisode, true);
        expect(
          (await f.client.resolveEpisodeForPlayback(_source, ep)).url,
          _media,
        );
        expect(f.requests, isEmpty);
        f.local.remove('play');
        expect(
          (await f.client.resolveEpisodeForPlayback(_source, ep)).url,
          _media,
        );
        expect(f.requests.single['params'], {'flag': 'source', 'id': 'two'});
      },
    );

    test(
      'allowlisted aliases retain original type, extension and filters',
      () async {
        final f = _Fixture();
        final xiafan = _source.copyWith(api: 'csp_WexAiJuXiaFan', name: '下饭');
        final app = _source.copyWith(
          api: 'csp_WexAppV7Guard',
          ext: '{"config":"https://library.invalid/app","proxyImg":true}',
        );
        expect((await f.client.fetchHome(xiafan)).$2.videos.single.id, 'movie');
        final result = await f.client.fetchCategory(
          app,
          'film',
          2,
          filter: const CmsFilter(year: '2025', genreLabel: '动画'),
        );
        expect(result.videos.single.id, 'movie');
        expect(f.requests.last['params'], {
          'tid': 'film',
          'pg': 2,
          'filter': {'year': '2025', 'class': '动画'},
        });
        expect(f.requests.last['site']['ext'], jsonDecode(app.ext));
        expect(f.adapters, ['wexjuxiafan-v1', 'wexappv7-v1']);
      },
    );

    test(
      'disabled, invalid or unpaired configuration never forwards',
      () async {
        final f = _Fixture();
        for (final config in [
          const SpiderGatewayConfig(),
          _gateway.copyWith(enabled: false),
          _gateway.copyWith(token: '   '),
          _gateway.copyWith(baseUrl: 'file:///invalid'),
        ]) {
          registry.setGatewayConfig(config);
          await expectLater(
            f.client.fetchSearch(_source, 'Film'),
            throwsA(isA<DrpySourceException>()),
          );
        }
        expect(f.requests, isEmpty);
      },
    );

    test(
      'private, netdisk, unrelated and credential-bearing sources stay local',
      () async {
        final f = _Fixture();
        for (final site in [
          _source.copyWith(isPrivate: true),
          _source.copyWith(group: '私密'),
          _source.copyWith(api: 'csp_AiNewWoggGuard'),
          _source.copyWith(api: 'csp_WexAiDuBoKuGuard'),
          _source.copyWith(api: 'csp_Dm84Guard'),
          _source.copyWith(jar: '$_jar?token=private'),
          _source.copyWith(ext: '{"cookie":"private"}'),
          _source.copyWith(ext: '{"config":"private&code=secret"}'),
          _source.copyWith(
            ext: '{"config":"https://private@library.invalid/test"}',
          ),
        ]) {
          await expectLater(
            f.client.fetchSearch(site, 'Film'),
            throwsA(isA<DrpySourceException>()),
            reason: site.api,
          );
        }
        expect(f.requests, isEmpty);
      },
    );

    test(
      'no fallback on verification, integrity, bootstrap or cancellation',
      () async {
        final f = _Fixture();
        for (final code in [
          'drpy_verification_required',
          'drpy_cancelled',
          'drpy_source_timeout',
        ]) {
          f.failureCode = code;
          await expectLater(
            f.client.fetchSearch(_source, 'Film'),
            throwsA(isA<DrpySourceException>()),
          );
        }
        await expectLater(
          f.client.fetchSearch(
            _source.copyWith(jar: '$_jar;md5;00000000000000000000000000000000'),
            'Film',
          ),
          throwsFormatException,
        );
        f.failure = 'guard_unsupported';
        await expectLater(
          f.client.fetchSearch(
            _source.copyWith(key: 'other', jar: _jar),
            'Film',
          ),
          throwsA(isA<GuardBootstrapException>()),
        );
        f.failureCode = 'drpy_crypto_invalid';
        final abort = Completer<void>();
        f.beforeFailure = () => abort.complete();
        await expectLater(
          f.client.runSourceOperation(
            () => f.client.fetchSearch(_source, 'Film'),
            cancellation: abort,
          ),
          throwsStateError,
        );
        await Future<void>.delayed(Duration.zero);
        expect(f.requests, isEmpty);
      },
    );

    test('rejected gateway replies are never retried or echoed', () async {
      final f = _Fixture()..status = 502;
      await expectLater(
        f.client.fetchSearch(_source, 'Film'),
        throwsA(
          isA<FormatException>().having(
            (e) => e.message,
            'message',
            isNot(contains('import-only')),
          ),
        ),
      );
      expect(f.trace, ['local search', 'gateway search']);
    });

    test(
      'stale or unbound gateway IDs cannot cross pairings, sites or caches',
      () async {
        final f = _Fixture();
        final card = (await f.client.fetchSearch(
          _source,
          'Film',
        )).videos.single;
        final first = await f.client.fetchDetail(_source, card);
        final ep = first.lines.single.episodes.first;
        await expectLater(
          f.client.resolveEpisodeForPlayback(
            _source,
            CmsEpisode(name: ep.name, url: ep.url),
          ),
          throwsFormatException,
        );
        await expectLater(
          f.client.resolveEpisodeForPlayback(
            _source.copyWith(key: 'other'),
            ep,
          ),
          throwsFormatException,
        );
        for (final config in [
          _gateway.copyWith(enabled: false),
          _gateway.copyWith(token: 'replacement'),
        ]) {
          registry.setGatewayConfig(config);
          await expectLater(
            f.client.fetchDetail(_source, card),
            throwsFormatException,
          );
          await expectLater(
            f.client.resolveEpisodeForPlayback(_source, ep),
            throwsFormatException,
          );
        }
        expect(f.requests.length, 2);
        f.local['detail'] = _detail;
        final fresh = await f.client.fetchDetail(_source, _video);
        expect(fresh.lines.single.episodes.first.isScriptEpisode, true);
      },
    );

    test('CT137 same query after disabling pairing must reach the local source', () async {
      final f = _Fixture();
      final catalog = WindowsCatalog('fixture')
        ..replace(jsonEncode({
          'spider': _source.spider,
          'sites': [
            {'key': 'ct_sample', 'name': '瓜子', 'type': 3, 'api': _source.api},
          ],
        }), null);
      catalog.routes.network = 'lan';
      final site = catalog.config.sites.single;
      Future<CmsVideo> search() async {
        final session = WindowsSearchSession(f.client, 'Film', [site],
            accepts: () => true, exact: true);
        final done = Completer<void>();
        session.addListener(() {
          if (!session.searching && !done.isCompleted) done.complete();
        });
        try {
          session.start();
          await done.future.timeout(const Duration(seconds: 5));
          return session.results.single.$2;
        } finally {
          session.dispose();
        }
      }

      final card = await search();
      expect(await search(), same(card));
      final first = await f.client.playableDetail(site, card, [site]);
      expect(first.$2.lines.single.episodes.first.isGatewayEpisode, isTrue);
      registry.setGatewayConfig(_gateway.copyWith(enabled: false));
      await expectLater(f.client.fetchDetail(site, card), throwsFormatException);
      f.local.addAll({'search': _listing, 'detail': _detail});
      final local = await search();
      final next = await f.client.playableDetail(site, local, [site]);
      expect(next.$2.lines.single.episodes.first.isScriptEpisode, isTrue);
      expect(await search(), same(local));
      expect(catalog.routes.searchBook.read(site.key)!.hits, 2);
      expect(f.trace, [
        'local search', 'gateway search', 'local detail', 'gateway detail',
        'local search', 'local detail',
      ]);
    });

    test(
      'a change while local or gateway work is running discards the response',
      () async {
        final f = _Fixture();
        void disable() =>
            registry.setGatewayConfig(_gateway.copyWith(enabled: false));
        f.beforeFailure = disable;
        await expectLater(
          f.client.fetchSearch(_source, 'Film'),
          throwsFormatException,
        );
        expect(f.requests, isEmpty);
        registry.setGatewayConfig(_gateway);
        f.beforeFailure = null;
        f.beforeResponse = disable;
        await expectLater(
          f.client.fetchSearch(_source, 'Film'),
          throwsFormatException,
        );
        expect(f.requests.length, 1);
      },
    );

    test(
      'switching Windows accounts invalidates cards, episodes and in-flight work',
      () async {
        final store = await storageForTest();
        addTearDown(() => store.useWindowsCatalog(null));
        WindowsCatalog catalog(String owner) => WindowsCatalog(owner)
          ..replace(
            jsonEncode({
              'spider': _source.spider,
              'sites': [
                {
                  'key': 'ct_sample',
                  'name': 'Film',
                  'type': 3,
                  'api': _source.api,
                },
              ],
            }),
            null,
          );
        final a = catalog('one'), b = catalog('two');
        store.useWindowsCatalog(a);
        final oldSite = a.config.sites.single, newSite = b.config.sites.single;
        final f = _Fixture();
        final card = (await f.client.fetchSearch(
          oldSite,
          'Film',
        )).videos.single;
        final detail = await f.client.fetchDetail(oldSite, card);
        final ep = detail.lines.single.episodes.first;
        f.beforeFailure = () => store.useWindowsCatalog(b);
        await expectLater(
          f.client.fetchSearch(oldSite, 'Film'),
          throwsStateError,
        );
        await expectLater(
          f.client.fetchDetail(newSite, card),
          throwsFormatException,
        );
        await expectLater(
          f.client.resolveEpisodeForPlayback(oldSite, ep),
          throwsStateError,
        );
        await expectLater(
          f.client.resolveEpisodeForPlayback(newSite, ep),
          throwsFormatException,
        );
        expect(f.requests.length, 2);
      },
    );
  }, skip: !Platform.isWindows);
}
