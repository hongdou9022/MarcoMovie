import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'ct52_drives_test.dart' show storageForTest;

const site = CmsSite(
    key: 'fixture',
    name: 'fixture',
    type: 1,
    api: 'https://fixture.invalid/api');
const video = CmsVideo(id: '1', title: 'test');

class _Fixture {
  final start = Completer<void>(),
      release = Completer<void>(),
      abort = Completer<void>();
  int count = 0;
  Object? failure;
  late final client = CmsClient(client: MockClient((request) async {
    final attempt = ++count;
    if (attempt == 1) {
      start.complete();
      await release.future;
      if (failure != null) throw failure!;
    }
    return http.Response(
        jsonEncode({
          'list': [
            {
              'vod_id': '1',
              'vod_name': 'film$attempt',
              'vod_play_from': 'fixture',
              'vod_play_url': 'EP1\$https://fixture.invalid/$attempt.mp4',
            }
          ]
        }),
        200,
        headers: {'content-type': 'application/json; charset=utf-8'});
  }));
  Future<CmsVideo> fetch([Completer<void>? cancel, CmsSite source = site]) =>
      client.runSourceOperation(() => client.fetchDetail(source, video),
          cancellation: cancel ?? Completer<void>());
}

void main() {
  group('CT117 single-flight detail', () {
    test('only one replacement when owner leaves, even before IO completes',
        () async {
      final f = _Fixture();
      final owner = expectLater(f.fetch(f.abort), throwsStateError);
      await f.start.future;
      final closed = Completer<void>();
      final gone = expectLater(f.fetch(closed), throwsStateError);
      final waiting = List.generate(5, (_) => f.fetch());
      closed.complete();
      f.abort.complete();
      await owner;
      await gone;
      try {
        final items =
            await Future.wait(waiting).timeout(const Duration(seconds: 3));
        expect(items.map((v) => v.title).toSet(), {'film2'});
        expect(f.count, 2);
      } finally {
        f.release.complete();
      }
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect((await f.fetch()).title, 'film2');
      expect(f.count, 2);
    });
    test('cancelled waiters never revive a request', () async {
      final f = _Fixture();
      final owner = expectLater(f.fetch(f.abort), throwsStateError);
      await f.start.future;
      final closed = Completer<void>();
      final waiter = expectLater(f.fetch(closed), throwsStateError);
      f.abort.complete();
      closed.complete();
      await Future.wait([owner, waiter]);
      f.release.complete();
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(f.count, 1);
    });
    test('account switch invalidates existing waiters', () async {
      final s = await storageForTest();
      final c = WindowsCatalog('account')
        ..replace(
            jsonEncode({
              'sites': [
                {'key': 'ct_s', 'name': 'test', 'type': 1, 'api': site.api}
              ]
            }),
            null);
      s.useWindowsCatalog(c);
      final source = c.config.sites.single;
      final f = _Fixture();
      final owner = expectLater(f.fetch(f.abort, source), throwsStateError);
      await f.start.future;
      final waiter = expectLater(f.fetch(null, source), throwsStateError);
      s.useWindowsCatalog(null);
      f.abort.complete();
      await Future.wait([owner, waiter]);
      f.release.complete();
      expect(f.count, 1);
    });
    for (final error in [TimeoutException('timeout'), StateError('backend')]) {
      test('${error.runtimeType} does not trigger a new request', () async {
        final f = _Fixture()..failure = error;
        final owner = expectLater(f.fetch(), throwsA(anything));
        await f.start.future;
        final waiter = expectLater(f.fetch(), throwsA(anything));
        f.release.complete();
        await Future.wait([owner, waiter]);
        expect(f.count, 1);
      });
    }
  }, skip: !Platform.isWindows);
}
