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
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_routes.dart';

const _url = 'http://fixture.invalid/shared.jar';
const _old = [80, 75, 3, 4, 1];
const _new = [80, 75, 3, 4, 2];

WindowsCatalog _catalog({List<int>? pin = _new, String url = _url}) {
  final jar = pin == null ? url : '$url;md5;${md5.convert(pin)}';
  return WindowsCatalog('fixture')
    ..replace(
        jsonEncode({
          'sites': [
            for (final (id, name, api) in [
              ('gz', '瓜子┃秒播', 'csp_WexAiGuaZiGuard'),
              ('v7', '线路二', 'csp_WexAppV7Guard'),
              ('other', '未移植', 'csp_WexAiYueYueGuard'),
            ])
              {
                'key': 'ct_$id',
                'name': name,
                'type': 3,
                'api': api,
                'searchable': 1,
                'quickSearch': 1,
                'jar': jar,
                if (id == 'v7') 'ext': {'config': 'fixture', 'proxyImg': true},
              },
          ],
        }),
        null);
}

// Only the extraction and DRPY calls are stubbed. The desktop catalog, request
// coalescing, checksum, persistent cache, search dispatch and stats are real.
class _Host extends CatPawHost {
  final calls = <String, String?>{};
  final configs = <String>{};
  @override
  Future<Map<String, dynamic>> bootstrapGuard(
    List<int> bytes, {
    String adapter = 'dm84-v1',
    String? extension,
    Completer<void>? cancellation,
  }) async {
    if (bytes.first != 80) {
      throw const GuardBootstrapException('guard_artifact_invalid', 'fixture');
    }
    calls[adapter] = extension;
    if (adapter == 'wexappv7-v1') {
      configs.add(jsonDecode(extension!)['config'] as String);
    }
    return {
      'version': 1,
      'origin': 'https://media.invalid/',
      'rule': 'var rule={title:"$adapter",host:"https://media.invalid"};'
    };
  }

  @override
  Future<String> installDrpy(Object manifest) async =>
      (manifest as Map)['sourceId'] as String;
  @override
  Future<String> callDrpy(String address, String method, List<Object?> args,
      {Completer<void>? cancellation}) async {
    expect(method, 'search');
    return jsonEncode({
      'list': [
        {'vod_id': '1', 'vod_name': args.first}
      ]
    });
  }
}

void main() {
  group('Windows managed Guard search', () {
    late Directory cache;
    late _Host host;
    late int requests;
    late http.Response response;
    CmsClient client() => CmsClient(
        scriptHost: host,
        client: MockClient((req) async {
          expect(req.url.toString(), _url);
          requests++;
          return response;
        }))
      ..debugPluginCacheDirectory = cache;
    setUp(() async {
      cache = await Directory.systemTemp.createTemp('ct121-');
      host = _Host();
      requests = 0;
      response = http.Response.bytes(_new, 200);
    });
    tearDown(() => cache.delete(recursive: true));

    Future<void> seed(List<int> bytes, {bool expired = false}) async {
      final key = sha256.convert(utf8.encode(jsonEncode([_url, []])));
      await File('${cache.path}/$key.jar').writeAsBytes(bytes);
      await File('${cache.path}/$key.json').writeAsString(jsonEncode({
        'sha256': sha256.convert(bytes).toString(),
        'ts': expired ? 0 : DateTime.now().millisecondsSinceEpoch,
      }));
    }

    test(
        'same URL, changed pin refreshes a shared JAR once across managed WEX sites',
        () async {
      await seed(_old);
      final catalog = _catalog();
      catalog.routes.network = 'wifi';
      final errors = <Object>[];
      final result = await WindowsSearchScope(() => true)
          .run(() => client().searchAcrossSites(catalog.config.sites, '测试片名',
              onSourceError: (_, e) => errors.add(e)))
          .toList();
      expect(errors, isEmpty);
      expect(result.map((e) => e.$2.single.title), ['测试片名', '测试片名']);
      expect(host.calls.keys, unorderedEquals(['wexguazi-v1', 'wexappv7-v1']));
      expect(host.calls['wexguazi-v1'], isNull);
      expect(jsonDecode(host.calls['wexappv7-v1']!),
          {'config': 'fixture', 'proxyImg': true});
      expect(requests, 1);
      expect(
          catalog.routes.searchBook.read(catalog.config.sites.first.key)?.hits,
          1);
      await client().fetchSearch(catalog.config.sites.first, '再次搜索');
      expect(requests, 1);
    });

    test('twenty declarations share bytes across batches, never adapter state',
        () async {
      const adapters = [
        'WexAiGuaZi',
        'WexAiBoBo',
        'WexAiDuBoKu',
        'WexAiReBo',
        'WexAiWenCai',
        'WexAiYiYs',
        'WexAiHanXiaoQuan',
        'WexAiJuXiaFan',
        'WexAiJianPian',
        'WexFengYe4K',
      ];
      const unsupported = [
        'WexAiGuLu',
        'WexAiJuZhi',
        'WexAiPingGuo',
        'WexAiYueYue'
      ];
      final catalog = WindowsCatalog('fixture')
        ..replace(
            jsonEncode({
              'sites': [
                for (final (index, adapter) in [
                  ...adapters,
                  ...List.filled(6, 'WexAppV7'),
                  ...unsupported,
                ].indexed)
                  {
                    'key': 'ct_$index',
                    'name': '线路$index',
                    'type': 3,
                    'api': 'csp_${adapter}Guard',
                    'jar': '$_url;md5;${md5.convert(_new)}',
                    if (adapter == 'WexAppV7')
                      'ext': {'config': 'site$index', 'proxyImg': false},
                  }
              ],
            }),
            null);
      final errors = <Object>[];
      final rows = await client()
          .searchAcrossSites(catalog.config.sites, '测试',
              onSourceError: (_, e) => errors.add(e))
          .toList();
      expect(errors, isEmpty);
      expect(rows.map((r) => r.$1.key).toSet(), hasLength(16));
      expect(host.configs, {for (var i = 10; i < 16; i++) 'site$i'});
      expect(requests, 1);
      expect(catalog.config.sites.skip(16).any((e) => e.supported), isFalse);
    });

    test('bad 200 responses never persist, with or without a pin', () async {
      for (final pin in [_new, null]) {
        final site = _catalog(pin: pin).config.sites.first;
        response = http.Response('<html>error</html>', 200);
        await expectLater(
            client().fetchSearch(site, '首次'), throwsFormatException);
        expect(await cache.list().toList(), isEmpty);
      }
      response = http.Response.bytes(_new, 200);
      expect(
          (await client().fetchSearch(_catalog().config.sites.first, '重试'))
              .videos
              .single
              .title,
          '重试');
      expect(requests, 3);
    });

    test('an unpinned legacy web page is replaced after successful bootstrap',
        () async {
      await seed(utf8.encode('<html>blocked</html>'));
      final site = _catalog(pin: null).config.sites.first;
      await client().fetchSearch(site, '首次');
      await client().fetchSearch(site, '重开');
      expect(requests, 1);
    });

    test('partial responses cannot replace an archive or reach an adapter',
        () async {
      final site = _catalog().config.sites.first;
      for (final partial in [
        http.Response.bytes(_new, 206),
        http.Response.bytes(_new, 200,
            headers: {'content-range': 'bytes 0-4/8'}),
      ]) {
        response = partial;
        await expectLater(
            client().fetchSearch(site, '截断'), throwsA(isA<HttpException>()));
      }
      expect(host.calls, isEmpty);
      expect(await cache.list().toList(), isEmpty);
    });

    test('concurrent declarations with different pins never join the same read',
        () async {
      final release = Completer<void>();
      final cms = CmsClient(
          scriptHost: host,
          client: MockClient((req) async {
            final bytes = ++requests == 1 ? _old : _new;
            await release.future;
            return http.Response.bytes(bytes, 200);
          }));
      final queries = [
        for (final pin in [_old, _new])
          cms.fetchSearch(_catalog(pin: pin).config.sites.first, '并发'),
      ];
      release.complete();
      expect(await Future.wait(queries), hasLength(2));
      expect(requests, 2);
    });

    test('offline reuse requires both disk integrity and the current pin',
        () async {
      await seed(_old, expired: true);
      response = http.Response('', 503);
      final site = _catalog(pin: _old).config.sites.first;
      expect(
          (await client().fetchSearch(site, '本地')).videos.single.title, '本地');
      await expectLater(
          client().fetchSearch(_catalog().config.sites.first, '换版本'),
          throwsA(isA<HttpException>()));
      await (await cache
              .list()
              .where((file) => file.path.endsWith('.jar'))
              .single as File)
          .writeAsBytes(_new);
      await expectLater(
          client().fetchSearch(_catalog().config.sites.first, '损坏'),
          throwsA(isA<HttpException>()));
      expect(requests, 3);
    });

    test(
        'cancelling a search must not abort a shared download still needed by another site',
        () async {
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => server.close(force: true));
      final start = Completer<void>(), release = Completer<void>();
      server.listen((r) async {
        requests++;
        if (!start.isCompleted) start.complete();
        await release.future;
        r.response.add(_new);
        await r.response.close();
      });
      final sites = _catalog(url: 'http://127.0.0.1:${server.port}/shared.jar')
          .config
          .sites;
      final cms = CmsClient(scriptHost: host);
      final subscription =
          cms.searchAcrossSites([sites.first], '旧搜索').listen((_) {});
      await start.future;
      final second = cms.fetchSearch(sites[1], '新搜索');
      await subscription.cancel();
      await Future<void>.delayed(Duration.zero);
      release.complete();
      expect((await second).videos.single.title, '新搜索');
      expect(host.calls.keys, ['wexappv7-v1']);
      expect(requests, 1);
    });

    test('a superseded bootstrap cannot consume the next search', () async {
      final started = Completer<void>(), release = Completer<void>();
      final cms = CmsClient(
          scriptHost: host,
          client: MockClient((req) async {
            if (++requests == 1) {
              started.complete();
              await release.future;
            }
            return response;
          }));
      final site = _catalog().config.sites.first;
      final subscription = cms.searchAcrossSites([site], '已取消').listen((_) {});
      await started.future;
      await subscription.cancel();
      await Future<void>.delayed(Duration.zero);
      final next = cms.fetchSearch(site, '新搜索');
      release.complete();
      expect((await next).videos.single.title, '新搜索');
      expect(requests, 2);
    });

    test('Windows distinguishes adapter failure stages without raw messages',
        () {
      const private = 'https://private.invalid/credential';
      for (final (error, text) in [
        (const DrpySourceException('drpy_crypto_invalid', private), '加密'),
        (const DrpySourceException('drpy_source_response', private), '响应'),
        (
          const GuardBootstrapException('guard_artifact_unsupported', private),
          '版本'
        ),
      ]) {
        expect(searchSourceNotice(error), contains(text));
        expect(searchSourceNotice(error), isNot(contains(private)));
      }
    });
  }, skip: !Platform.isWindows);
}
