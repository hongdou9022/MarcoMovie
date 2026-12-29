// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/catpaw_host.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_search_session.dart';

class _Search extends CmsClient {
  final calls = <(CmsSite, String)>[];
  final pending = <Completer<CmsListing>>[];

  @override
  Future<CmsListing> fetchSearch(CmsSite site, String keyword, {int page = 1}) {
    calls.add((site, keyword));
    pending.add(Completer<CmsListing>());
    // Deliberately ignore cancellation, as a slow provider might.
    return pending.last.future;
  }

  void hit(int index, String title) => pending[index]
      .complete(CmsListing(videos: [CmsVideo(id: 'v$index', title: title)]));
}

WindowsCatalog _catalog(int count) {
  final catalog = WindowsCatalog('fixture')
    ..replace(
        jsonEncode({
          'sites': [
            for (var i = 0; i < count; i++)
              {
                'key': 'ct_line$i',
                'name': '线路',
                'type': 1,
                'api': 'https://fixture.invalid/$i',
              }
          ],
        }),
        null);
  catalog.routes.network = 'wifi';
  return catalog;
}

void main() {
  group('CT131 Windows search', () {
    testWidgets(
        'arrivals stream independently, retry replaces one line and preserves exact filtering and statistics',
        (tester) async {
      final client = _Search(), catalog = _catalog(3);
      final sites = catalog.config.sites, book = catalog.routes.searchBook;
      WindowsSearchSession search() => WindowsSearchSession(client, '影片', sites,
          accepts: () => true, exact: true)
        ..start();
      final session = search();
      addTearDown(session.dispose);
      expect(client.calls, hasLength(3));
      expect(session.lines.map((line) => line.label).toSet(), hasLength(3));
      client.hit(2, '影片');
      await tester.pump();
      expect(session.results.single.$1, same(sites.last));
      expect(session.searching, isTrue);
      client.hit(1, '影片续集');
      client.pending.first
          .completeError(const SocketException('private account'));
      await tester.pump();
      final failed = session.lineFor(sites.first)!;
      expect(failed.canRetry, isTrue);
      expect(failed.detail, matches(r'^本机 · \d+(\.\d+)? (毫秒|秒) · 网络连接失败$'));
      expect(failed.notice, isNot(contains('private')));
      expect(session.lineFor(sites[1])!.detail, contains('没有匹配'));
      expect(session.lineFor(sites[1])!.canRetry, isFalse);
      expect(session.searching, isFalse);
      session
        ..retry(failed)
        ..retry(failed);
      expect(client.calls.skip(3), [(sites.first, '影片')]);
      expect(session.results.single.$1, same(sites.last));
      client.hit(3, '影片');
      await tester.pump();
      expect(session.results.map((r) => r.$1), [sites.last, sites.first]);
      expect(session.lines.any((line) => line.failed), isFalse);
      expect(book.read(sites.first.key)!.failed, 1);
      expect(book.read(sites.first.key)!.hits, 1);
      expect(book.read(sites[1].key)!.empty, 1);
      expect(book.read(sites.last.key)!.total, 1);
      final next = search();
      addTearDown(next.dispose);
      await tester.pump();
      expect(next.results, hasLength(2));
      expect(next.lineFor(sites.first)!.detail, startsWith('缓存'));
      expect(client.calls.skip(4), [(sites[1], '影片')]);
      client.pending.last.complete(const CmsListing());
      await tester.pump();
      expect(book.read(sites.last.key)!.total, 1);
      expect(book.read(sites[1].key)!.empty, 2);
    });

    testWidgets(
        'a slow line can be superseded before timeout, including another slow retry',
        (tester) async {
      final client = _Search(), catalog = _catalog(2);
      final sites = catalog.config.sites, book = catalog.routes.searchBook;
      final session = WindowsSearchSession(client, '片名', sites,
          accepts: () => true, exact: false)
        ..start();
      addTearDown(session.dispose);
      client.hit(0, '已显示');
      await tester.pump(const Duration(milliseconds: 2999));
      final slow = session.lineFor(sites.last)!;
      expect(slow.canRetry, isFalse);
      await tester.pump(const Duration(milliseconds: 1));
      expect(slow.canRetry, isTrue);
      session.retry(slow);
      await tester.pump(const Duration(seconds: 3));
      session.retry(session.lineFor(sites.last)!);
      expect(client.calls, hasLength(4));
      client.hit(3, '本轮结果');
      await tester.pump();
      expect(session.searching, isFalse);
      client.hit(1, '旧结果');
      client.pending[2].completeError(TimeoutException('late'));
      await tester.pump(const Duration(seconds: 40));
      expect(session.results.map((r) => r.$2.title), ['已显示', '本轮结果']);
      expect(book.read(sites.last.key)!.total, 1);
      expect(book.read(sites.last.key)!.hits, 1);
    });

    testWidgets(
        'deadline counts once, stale account, cancelled search and late failure do not sample',
        (tester) async {
      final client = _Search(), catalog = _catalog(1);
      final sites = catalog.config.sites, book = catalog.routes.searchBook;
      var account = 1;
      WindowsSearchSession search(int owner) =>
          WindowsSearchSession(client, '片名', sites,
              accepts: () => account == owner, exact: false)
            ..start();
      final a = search(1);
      addTearDown(a.dispose);
      await tester.pump(const Duration(seconds: 12));
      final line = a.lines.single;
      expect(line.detail, contains('请求超时'));
      expect(line.canRetry, isTrue);
      a.retry(line);
      account = 2;
      final b = search(2)..retire();
      final c = search(2);
      addTearDown(c.dispose);
      client.hit(0, '超时');
      client.hit(1, '前账号');
      client.pending[2].completeError(StateError('old'));
      await tester.pump();
      expect(b.results, isEmpty);
      expect(c.results, isEmpty);
      expect(book.read(sites.single.key)!.total, 1);
      expect(book.read(sites.single.key)!.timeouts, 1);
      client.hit(3, '新账号');
      await tester.pump();
      expect(c.results.single.$2.title, '新账号');
      expect(book.read(sites.single.key)!.total, 2);
    });

    testWidgets('retiring a search also stops undispatched work',
        (tester) async {
      final client = _Search(), catalog = _catalog(14);
      final sites = catalog.config.sites;
      final session = WindowsSearchSession(client, '片名', sites,
          accepts: () => true, exact: false)
        ..start();
      final count = client.pending.length;
      expect(count, lessThan(sites.length));
      session.retire();
      for (final pending in client.pending) {
        pending.complete(const CmsListing());
      }
      await tester.pump(const Duration(seconds: 40));
      expect(client.calls, hasLength(count));
      expect(catalog.routes.searchBook.dump(), isEmpty);
    });

    testWidgets(
        'verification uses the original query without sampling the verification reload',
        (tester) async {
      final client = _Search(),
          catalog = WindowsCatalog('fixture')
            ..replace(
                jsonEncode({
                  'sites': [
                    {
                      'key': 'ct_fy',
                      'name': '模拟',
                      'type': 3,
                      'api': 'csp_FyGuard',
                      'jar': 'https://fixture.invalid/plugin.jar'
                    }
                  ],
                }),
                null);
      catalog.routes.network = 'wifi';
      final sites = catalog.config.sites;
      final session = WindowsSearchSession(client, '影片', sites,
          accepts: () => true, exact: true)
        ..start();
      addTearDown(session.dispose);
      client.pending.single.completeError(
          const DrpySourceException('drpy_verification_required', 'private'));
      await tester.pump();
      final line = session.lines.single;
      expect(line.verification, isTrue);
      expect(line.canRetry, isFalse);
      session.retry(line);
      expect(client.calls, hasLength(1));
      session.retry(line, verified: true);
      expect(client.calls.last, (sites.single, '影片'));
      client.hit(1, '影片');
      await tester.pump();
      expect(session.results.single.$2.title, '影片');
      expect(catalog.routes.searchBook.dump(), isEmpty);
    });

    test('unexpected server response is retryable, valid empty is not',
        () async {
      final catalog = _catalog(1);
      var calls = 0;
      final client = CmsClient(
          client: MockClient((request) async => http.Response(
              jsonEncode({
                'code': ++calls == 1 ? 503 : 1,
                'list': calls == 1
                    ? [
                        {'vod_id': '1', 'vod_name': '可见结果'}
                      ]
                    : [],
                'msg': 'private',
              }),
              200,
              headers: {'content-type': 'application/json'})));
      final session = WindowsSearchSession(client, '影片', catalog.config.sites,
          accepts: () => true, exact: false);
      addTearDown(session.dispose);
      Future<void> run(void Function() callback) async {
        final done = Completer<void>();
        void listen() {
          if (!session.searching && !done.isCompleted) done.complete();
        }

        session.addListener(listen);
        callback();
        await done.future.timeout(const Duration(seconds: 3));
        session.removeListener(listen);
      }

      await run(session.start);
      expect(session.results.single.$2.title, '可见结果');
      expect(session.lines.single.detail, contains('片源响应异常'));
      expect(session.lines.single.canRetry, isTrue);
      await run(() => session.retry(session.lines.single));
      expect(calls, 2);
      expect(session.results, isEmpty);
      expect(session.lines.single.detail, contains('没有匹配'));
      expect(session.lines.single.canRetry, isFalse);
    });

    test(
        'untrusted names, server payloads and connection errors never become failure text',
        () {
      const site = CmsSite(
          key: 'private',
          name: '安全线路',
          type: 1,
          api: 'https://fixture.invalid');
      const private = 'https://fixture.invalid/search?token=private';
      for (final name in [
        private,
        'Bearer abc',
        '搜索词',
        '账号 123',
        '用户名 account',
        'name@fixture.invalid',
        'fixture.invalid',
        'cookie:value'
      ]) {
        expect(windowsSearchLineLabel(site.copyWith(name: name), 2, '搜索词'),
            '片源 2');
      }
      expect(windowsSearchFailure(const HttpException('HTTP 503'), site),
          '服务器响应异常（HTTP 503）');
      for (final error in [
        const HttpException('HTTP 503 $private'),
        StateError(private),
        const FormatException(private),
        http.ClientException(private),
        TimeoutException(private),
        const DrpySourceException('drpy_http_connection_failed', private),
        const DrpySourceException('drpy_http_timeout', private)
      ]) {
        expect(windowsSearchFailure(error, site),
            isNot(matches('private|fixture|不支持|配对|兼容|搜索词')));
      }
    });
  }, skip: !Platform.isWindows);
}
