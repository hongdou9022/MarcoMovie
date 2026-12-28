import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/catpaw_host.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:shared_preferences/shared_preferences.dart';

// Replace only the external JAR with synthetic configuration. Generate the
// actual WEX rule from the staged factory and exercise both Windows hosts.
class _WexHost extends CatPawHost {
  _WexHost(this.origin, String node, Directory root, bool embedded)
      : super(
            directory: () async => root,
            executable: node,
            bootstrap: File('assets/catpaw/host.cjs').absolute.path,
            useEmbeddedRuntime: embedded);
  final String origin;

  @override
  Future<Map<String, dynamic>> bootstrapGuard(
    List<int> bytes, {
    String adapter = 'dm84-v1',
    String? extension,
    Completer<void>? cancellation,
  }) async {
    final config = <String, Object>{
      'adapter': adapter,
      'origin': origin,
      if (extension != null)
        'ext': {...jsonDecode(extension), 'crypto': '$origin/local'},
    };
    final result = await Process.run(
        executable!,
        [
          '-e',
          "const rule = require('./assets/catpaw/drpy-wex-vod-adapter.cjs');"
              "process.stdout.write(rule(JSON.parse(process.argv[1])));",
          jsonEncode(config),
        ],
        stdoutEncoding: utf8);
    expect(result.exitCode, 0, reason: result.stderr.toString());
    return {'version': 1, 'origin': origin, 'rule': result.stdout};
  }
}

void main() {
  for (final embedded in [false, true]) {
    test(
        'WEX on ${embedded ? "QuickJS" : "Node"} propagates invalid config and recovers a valid AppV7 response',
        () async {
      SharedPreferences.setMockInitialValues({});
      final dir = await Directory.systemTemp.createTemp('ct121-wex-');
      addTearDown(() => dir.delete(recursive: true));
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => server.close(force: true));
      final origin = 'http://127.0.0.1:${server.port}';
      final node = (await Process.run('node', ['-p', 'process.execPath']))
          .stdout
          .toString()
          .trim();
      final host = _WexHost(origin, node, dir, embedded);
      addTearDown(host.close);
      var broken = true;
      final calls = <String>[];
      server.listen((r) async {
        final action = r.uri.queryParameters['action'] ?? r.uri.path;
        calls.add(action);
        await r.drain<void>();
        r.response.headers.contentType = ContentType.json;
        r.response.write(jsonEncode(switch (action) {
          'config' => broken
              ? {}
              : {
                  'data': {'key': 'fixture', 'host': origin}
                },
          'encrypt' => {
              'data': {'body': 'fixture'}
            },
          '/v7/logs' => {
              'data': {
                'list': [
                  {'vod_id': '1', 'vod_name': '测试影片'}
                ]
              }
            },
          _ => {},
        }));
        await r.response.close();
      });
      const bytes = [1, 2, 3];
      final catalog = WindowsCatalog('wex')
        ..replace(
            jsonEncode({
              'sites': [
                for (final (id, name, api) in [
                  ('gz', '瓜子┃秒播', 'csp_WexAiGuaZiGuard'),
                  ('v7', '线路二', 'csp_WexAppV7Guard'),
                ])
                  {
                    'key': 'ct_$id',
                    'name': name,
                    'type': 3,
                    'api': api,
                    'searchable': 1,
                    'quickSearch': 1,
                    'jar':
                        'http://fixture.invalid/shared.jar;md5;${md5.convert(bytes)}',
                    if (id == 'v7')
                      'ext': {'config': 'fixture', 'proxyImg': true},
                  },
              ],
            }),
            null);
      final cms = CmsClient(
          scriptHost: host,
          client: MockClient((r) async => http.Response.bytes(bytes, 200)));
      final sites = catalog.config.sites;
      final errors = <String, String>{};
      final rows = await cms
          .searchAcrossSites(sites, '测试影片',
              onSourceError: (s, e) => errors[s.api] =
                  e is DrpySourceException ? e.code : e.toString())
          .toList();
      expect(rows, isEmpty);
      // No real keys are provided. GuaZi must stop locally, before any request.
      expect(errors, {
        'csp_WexAiGuaZiGuard': 'drpy_crypto_invalid',
        'csp_WexAppV7Guard': 'drpy_source_response'
      });
      expect(calls, ['config']);
      broken = false;
      final retried = await cms.fetchSearch(sites.last, '测试影片');
      expect(retried.videos.single.title, '测试影片');
      expect(calls, ['config', 'config', 'encrypt', '/v7/logs']);
    }, skip: !Platform.isWindows);
  }
}
