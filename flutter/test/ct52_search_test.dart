import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_routes.dart';

void main() {
  test(
      'CT75,84,94 aggregate search excludes cache, errors retry and exact filters recheck misses',
      () async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    final catalog = WindowsCatalog('fixture')
      ..replace(
          jsonEncode({
            'sites': [
              {
                'key': 'ct_demo',
                'name': '模拟源',
                'type': 1,
                'api': 'http://127.0.0.1:${server.port}/search'
              }
            ]
          }),
          null);
    final journal = catalog.routes..network = 'wifi';
    final book = journal.searchBook, site = catalog.config.sites.single;
    final client = CmsClient();
    int calls = 0;
    final started = Completer<void>(), release = Completer<void>();
    server.listen((r) async {
      calls++;
      final q = r.uri.queryParameters['wd'];
      if (q == 'slow') {
        started.complete();
        await release.future;
      }
      r.response.headers.contentType = ContentType.json;
      r.response.write(jsonEncode({
        'code': q == 'invalid' ? 503 : 1,
        if (q == 'verify') 'msg': '请输入验证码',
        'list': q == 'none'
            ? []
            : [
                {'vod_id': '1', 'vod_name': '验证码'},
                {'vod_id': '2', 'vod_name': '验证码 续篇'},
              ]
      }));
      await r.response.close();
    });
    Stream<(CmsSite, List<CmsVideo>)> search(String q, {bool exact = false}) =>
        WindowsSearchScope(() => true, exact: exact)
            .run(() => client.searchAcrossSites([site, site], q));
    expect((await search('验证码').single).$2.length, 2);
    expect((await search('验证码', exact: true).single).$2.single.title, '验证码');
    expect(calls, 1);
    expect(book.read(site.key)!.hits, 1);
    for (int i = 0; i < 2; i++) {
      expect(await search('剧名', exact: true).toList(), isEmpty);
      expect(await search('none').toList(), isEmpty);
      expect((await search('invalid').single).$2.length, 2);
      expect((await search('verify').single).$2.length, 2);
    }
    expect(calls, 9);
    final totals = book.read(site.key)!;
    expect(
        (totals.hits, totals.empty, totals.failed, totals.total), (1, 4, 2, 7));
    expect(totals.meanMs, isNotNull);
    await client.searchAcrossSites([site], 'detail').toList();
    expect(book.read(site.key), same(totals));
    final listener = search('slow').listen((_) {});
    await started.future;
    await listener.cancel();
    release.complete();
    expect(book.read(site.key), same(totals));
    final snapshot = jsonEncode(book.dump());
    expect(snapshot, isNot(contains('验证码')));
    expect(snapshot, isNot(contains(site.key)));
    final restored = WindowsRoutes()..network = 'wifi';
    restored.searchBook.restore(jsonDecode(snapshot));
    expect(restored.searchBook.read(site.key)?.total, 7);
    journal.network = 'lan';
    expect(book.read(site.key), isNull);
    await search('验证码').toList();
    expect(calls, 12);
    expect(book.read(site.key)?.total, 1);
    journal.network = 'wifi';
    await search('验证码').toList();
    expect(await book.clear(site.key, totals), false);
    expect(await book.clear(site.key, book.read(site.key)!), true);
    expect(book.read(site.key), isNull);
    expect(journal.visible, isNotEmpty);
  }, skip: !Platform.isWindows);
  test(
      'late results, obsolete catalogs, unaccepted pages and unknown networks do not double count',
      () {
    final routes = WindowsRoutes();
    const site = 'ct@me@ct_demo';
    bool accepted = true;
    WindowsSearchAttempt start() =>
        routes.searchBook.begin(WindowsSearchScope(() => accepted), site, 'q');
    start().delivered([]);
    routes.network = 'wifi';
    expect(routes.searchBook.read(site), isNull);
    final slow = start()..error(TimeoutException('fixture'));
    slow.delivered([]);
    final switched = start();
    routes.network = 'other';
    routes.network = 'wifi';
    switched.delivered([]);
    final stale = start();
    routes.searchBook.invalidate();
    stale.error(StateError('no'));
    start().error(StateError('captcha'));
    start().error(StateError('busy'));
    accepted = false;
    start().delivered([]);
    final record = routes.searchBook.read(site)!;
    expect((record.total, record.timeouts, record.meanMs), (1, 1, null));
  });
}
