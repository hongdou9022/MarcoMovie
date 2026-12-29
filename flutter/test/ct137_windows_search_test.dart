// SPDX-License-Identifier: GPL-3.0-only
// Offline replay. No device discovery, real endpoints, credentials or plugins.
import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart' show debugPrint;
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/catpaw_host.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/spider_plugin_registry.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_search_session.dart';

import 'guard_source_test.dart' show PortHost;
import 'ct137_frame_probe.dart';

const _paired = SpiderGatewayConfig(
    enabled: true, baseUrl: 'http://127.0.0.1:9901', token: 'fixture-a');
const _titles = ['后会友期', '嫁金钗'];
const _direct = {
  'key': 'ct_direct',
  'name': '原生插件样本',
  'type': 3,
  'api': 'csp_Ct137Fixture'
};
const _gz = {
  'key': 'ct_gz',
  'name': '瓜子',
  'type': 3,
  'api': 'csp_WexAiGuaZiGuard',
  'jar': 'https://fixture.invalid/sample.jar'
};
// Only the first shape uses a known adapter. Other labels reproduce classes of
// responses at the CMS boundary, not the sites' actual implementations.
final _matrix = [
  _gz,
  for (final (id, name) in [('yz', '柚子'), ('tq', '太奇'), ('wc', '文采')])
    {
      'key': 'ct_$id',
      'name': name,
      'type': 1,
      'api': 'https://fixture.invalid/$id'
    },
];

class _Replay extends PortHost {
  _Replay(this.title, List<Map> sites) {
    catalog.replace(jsonEncode({'sites': sites}), null);
    catalog.routes.network = 'fixture-lan';
  }
  final String title;
  final catalog = WindowsCatalog('fixture');
  List<CmsSite> get sites => catalog.config.sites;
  final trace = <String>[];
  final gates = <String, Completer<void>>{};
  Completer<void>? requested;
  String media = 'https://fixture.invalid/sample.mp4';
  bool localReady = false;
  bool recover = false;
  String document = '<!doctype html><html>untrusted</html>';
  int gatewaySearches = 0;
  late final client = CmsClient(scriptHost: this, client: MockClient(_respond));

  Map _data(String method, String id) => method == 'play'
      ? {'url': media}
      : {
          'list': [
            {
              'vod_id': id,
              'vod_name': title,
              if (method == 'detail') ...{
                'vod_play_from': 'sample',
                'vod_play_url':
                    (title == _titles.first ? '20261022 第1期' : '第1集') +
                        r'$' +
                        (id == 'cms' ? media : 'episode-$id'),
              }
            }
          ],
        };

  @override
  Future<String> callDrpy(String address, String method, List<Object?> args,
      {Completer<void>? cancellation}) async {
    trace.add('local $method');
    if (!localReady) {
      throw const DrpySourceException('drpy_crypto_invalid', 'fixture');
    }
    return jsonEncode(_data(method, 'local'));
  }

  Future<http.Response> _respond(http.Request request) async {
    if (request.method == 'GET') {
      if (request.url.host != 'fixture.invalid') {
        throw StateError('Unexpected host');
      }
      if (request.url.path == '/sample.jar') {
        return http.Response.bytes([80, 75, 3, 4, 1], 200);
      }
      final id = request.url.path.substring(1);
      final method =
          request.url.queryParameters.containsKey('wd') ? 'search' : 'detail';
      trace.add('$id $method');
      if (!recover) {
        if (id == 'wc') return http.Response(document, 200);
        if (id == 'yz') throw const SocketException('fixture disconnected');
        if (id == 'tq') throw http.ClientException('fixture ended early');
      }
      return http.Response.bytes(
          utf8.encode(jsonEncode(_data(method, 'cms'))), 200);
    }
    if (request.url.toString() !=
        '${_paired.baseUrl}/marco-gateway/v1/invoke') {
      throw StateError('Unexpected gateway');
    }
    final body = jsonDecode(utf8.decode(request.bodyBytes)) as Map;
    final action = body['action'] as String;
    final owner = switch (request.headers['authorization']) {
      'Bearer fixture-a' => 'a',
      'Bearer fixture-b' => 'b',
      _ => throw StateError('Unexpected test pairing'),
    };
    trace.add('$owner $action');
    if (action == 'search') {
      gatewaySearches++;
      if (body['params']['wd'] != title) throw StateError('Unexpected title');
    }
    final generation = gatewaySearches;
    final gate = gates.remove(action);
    if (gate != null) {
      requested?.complete();
      await gate.future;
    }
    return http.Response.bytes(
        utf8.encode(jsonEncode({
          'ok': true,
          'data': _data(action,
              action == 'search' ? 'card-$generation' : '$owner-detail'),
        })),
        200);
  }

  WindowsSearchSession session() => WindowsSearchSession(client, title, sites,
      accepts: () => true, exact: true);

  Future<WindowsSearchSession> run() async {
    final search = session();
    addTearDown(search.dispose);
    await _finish(search, search.start);
    return search;
  }
}

Future<void> _finish(WindowsSearchSession session, void Function() run) async {
  final done = Completer<void>();
  void listener() {
    if (!session.searching && !done.isCompleted) done.complete();
  }

  session.addListener(listener);
  try {
    run();
    await done.future.timeout(const Duration(seconds: 5));
  } finally {
    session.removeListener(listener);
  }
}

void main() {
  final registry = SpiderPluginRegistry.instance;
  setUp(() => registry.setGatewayConfig(_paired));
  tearDown(registry.resetForTesting);
  group('CT137 Windows offline', () {
    final library = Platform.environment['MARCOMOVIE_TEST_MPV'];
    test('decoded frame from loopback after local and paired search', () async {
      final probe = await Ct137FrameProbe.open(library!);
      for (final title in _titles) {
        for (final paired in [false, true]) {
          registry
              .setGatewayConfig(paired ? _paired : const SpiderGatewayConfig());
          final f = _Replay(title, _matrix)
            ..media = probe.url
            ..localReady = !paired
            ..recover = true;
          final session = await f.run();
          expect(session.results, hasLength(4));
          for (final (site, card) in session.results) {
            final timer = Stopwatch()..start();
            final (owner, detail) =
                await f.client.playableDetail(site, card, f.sites);
            final detailMs = timer.elapsedMilliseconds;
            expect(owner, same(site));
            final ep = detail.lines.single.episodes.single;
            final viaGateway = paired && site == f.sites.first;
            expect(ep.isGatewayEpisode, viaGateway);
            timer.reset();
            final play = await f.client.resolveEpisodeForPlayback(site, ep);
            final resolveMs = timer.elapsedMilliseconds;
            final frameMs = await probe.capture(play.url);
            debugPrint(
                'CT137 loopback $title paired=$paired ${session.lineFor(site)!.notice} detail=${viaGateway ? 'gateway' : 'local'}/${detailMs}ms resolve=${resolveMs}ms frame=${frameMs}ms');
          }
        }
      }
    },
        skip: library == null
            ? 'Set MARCOMOVIE_TEST_MPV to a bundled Windows library'
            : false,
        timeout: const Timeout(Duration(minutes: 2)));

    for (final title in _titles) {
      for (final paired in [false, true]) {
        test(
            'matrix $title paired=$paired: distinguish network, HTML and adapter failures',
            () async {
          if (!paired) registry.setGatewayConfig(const SpiderGatewayConfig());
          final f = _Replay(title, _matrix);
          final session = await f.run();
          final initial = session.lines.map((line) => line.notice).toList();
          debugPrint('CT137 fixture $title paired=$paired $initial');
          final [gz, yz, tq, wc] = f.sites;
          expect(
              session.lineFor(gz)!.detail, startsWith(paired ? '已配对网关' : '本机'));
          expect(f.gatewaySearches, paired ? 1 : 0);
          expect(session.results.length, paired ? 1 : 0);
          expect(session.lineFor(yz)!.detail, contains('网络'));
          expect(session.lineFor(tq)!.detail, contains('网络'));
          expect(session.lineFor(wc)!.detail, contains('网页'));
          expect(f.catalog.routes.searchBook.read(wc.key)!.failed, 1);
          expect(initial.join(),
              isNot(matches('untrusted|fixture.invalid|$title')));
          f.recover = true;
          if (!paired) f.localReady = true;
          final original = session.results.toList();
          for (final line in session.lines.where((l) => l.failed).toList()) {
            expect(line.canRetry, isTrue);
            await _finish(session, () => session.retry(line));
            expect(session.results, containsAll(original));
          }
          expect(session.results.length, 4);
          for (final (site, card) in session.results) {
            final timer = Stopwatch()..start();
            final (owner, detail) =
                await f.client.playableDetail(site, card, f.sites);
            expect(owner, same(site));
            final detailMs = timer.elapsedMilliseconds;
            final ep = detail.lines.single.episodes.single;
            expect(
                ep.name, contains(title == _titles.first ? '20261022' : '第1集'));
            final route = paired && site == gz ? 'gateway' : 'local';
            expect(ep.isGatewayEpisode, route == 'gateway');
            timer.reset();
            final play = await f.client.resolveEpisodeForPlayback(site, ep);
            expect(play.url, f.media);
            debugPrint(
                'CT137 fixture $title ${session.lineFor(site)!.notice} detail=$route/${detailMs}ms resolve=${timer.elapsedMilliseconds}ms');
          }
        });
      }
    }

    test('a genuine empty XML list stays empty without a retry', () async {
      final f = _Replay(_titles.last, [_matrix.last])
        ..document =
            '<?xml version="1.0"?><rss><list page="1" pagecount="1"></list></rss>';
      final session = await f.run();
      expect(session.results, isEmpty);
      expect(session.lines.single.canRetry, isFalse);
      expect(f.catalog.routes.searchBook.read(f.sites.single.key)!.empty, 1);
    });

    for (final source in [_gz, _direct]) {
      test(
          'same URL with a new pairing refreshes search and detail for ${source["name"]}',
          () async {
        final f = _Replay(_titles.last, [source]);
        final site = f.sites.single;
        final card = (await f.run()).results.single.$2;
        final first = await f.client.playableDetail(site, card, [site]);
        expect(first.$2.id, 'a-detail');
        expect((await f.run()).results.single.$2, same(card));
        registry.setGatewayConfig(_paired.copyWith(token: 'fixture-b'));
        final next = (await f.run()).results.single.$2;
        expect(next.id, 'card-2');
        final detail = await f.client.playableDetail(site, next, [site]);
        expect(detail.$2.id, 'b-detail');
        expect(f.gatewaySearches, 2);
        expect(f.catalog.routes.searchBook.read(site.key)!.hits, 2);
        await expectLater(f.client.fetchDetail(site, card),
            throwsA(isA<WindowsGatewayChanged>()));
        await expectLater(
            f.client.resolveEpisodeForPlayback(
                site, first.$2.lines.single.episodes.single),
            throwsA(isA<WindowsGatewayChanged>()));
        expect(f.trace.last, 'b detail');
      });

      test(
          'same video ID cannot revive details from the previous pairing for ${source["name"]}',
          () async {
        final f = _Replay(_titles.last, [source]);
        final site = f.sites.single;
        const card = CmsVideo(id: 'shared', title: '嫁金钗');
        final first = await f.client.fetchDetail(site, card);
        expect(first.id, 'a-detail');
        registry.setGatewayConfig(_paired.copyWith(token: 'fixture-b'));
        expect(f.client.peekFreshCachedDetail(site, card), isNull);
        final detail = await f.client.fetchDetail(site, card);
        expect(detail.id, 'b-detail');
        expect(f.trace.last, 'b detail');
      });

      test(
          'pairing changes while awaiting ${source["name"]} search must discard the old response',
          () async {
        final f = _Replay(_titles.last, [source]);
        final gate = f.gates['search'] = Completer<void>();
        final started = f.requested = Completer<void>();
        final session = f.session();
        addTearDown(session.dispose);
        final pending = _finish(session, session.start);
        await started.future.timeout(const Duration(seconds: 5));
        registry.setGatewayConfig(_paired.copyWith(token: 'fixture-b'));
        gate.complete();
        await pending;
        expect(session.results, isEmpty);
        expect(session.lines.single.canRetry, isTrue);
        expect(session.lines.single.detail, contains('配对已更改'));
        expect(f.catalog.routes.searchBook.read(f.sites.single.key), isNull);
        await _finish(session, () => session.retry(session.lines.single));
        expect(session.results.single.$2.id, 'card-2');
      });

      for (final action in ['detail', 'play']) {
        test(
            '$action reply for ${source["name"]} belongs only to the pairing that requested it',
            () async {
          final f = _Replay(_titles.first, [source]);
          final site = f.sites.single;
          final card = (await f.run()).results.single.$2;
          final detail =
              action == 'play' ? await f.client.fetchDetail(site, card) : null;
          final gate = f.gates[action] = Completer<void>();
          final started = f.requested = Completer<void>();
          final pending = detail == null
              ? f.client.fetchDetail(site, card)
              : f.client.resolveEpisodeForPlayback(
                  site, detail.lines.single.episodes.single);
          await started.future.timeout(const Duration(seconds: 5));
          registry.setGatewayConfig(_paired.copyWith(token: 'fixture-b'));
          gate.complete();
          await expectLater(pending, throwsA(isA<WindowsGatewayChanged>()));
          expect(f.trace.last, 'a $action');
          expect(f.client.peekFreshCachedDetail(site, card), isNull);
        });
      }

      test(
          'superseded ${source["name"]} search cannot change the fresh cache or totals',
          () async {
        final f = _Replay(_titles.first, [source]);
        final site = f.sites.single;
        final gate = f.gates['search'] = Completer<void>();
        final started = f.requested = Completer<void>();
        final session = f.session()..start();
        await started.future.timeout(const Duration(seconds: 5));
        session.retire();
        final fresh = await f.run();
        expect(fresh.results.single.$2.id, 'card-2');
        gate.complete();
        await Future<void>.delayed(Duration.zero);
        expect(session.results, isEmpty);
        expect(
            (await f.run()).results.single.$2, same(fresh.results.single.$2));
        expect(f.gatewaySearches, 2);
        expect(f.catalog.routes.searchBook.read(site.key)!.total, 1);
      });

      test(
          'cancelled ${source["name"]} detail cannot replace an immediate retry',
          () async {
        final f = _Replay(_titles.last, [source]);
        final site = f.sites.single;
        final card = (await f.run()).results.single.$2;
        final gate = f.gates['detail'] = Completer<void>();
        final started = f.requested = Completer<void>();
        final cancel = Completer<void>();
        final pending = f.client.runSourceOperation(
            () => f.client.playableDetail(site, card, [site]),
            cancellation: cancel);
        await started.future.timeout(const Duration(seconds: 5));
        cancel.complete();
        await expectLater(pending, throwsStateError);
        final fresh = await f.client.playableDetail(
            site, card, [site]).timeout(const Duration(seconds: 3));
        expect(f.trace.where((s) => s == 'a detail'), hasLength(2));
        final cached = f.client.peekFreshCachedDetail(site, card);
        expect(cached, isNotNull);
        gate.complete();
        await Future<void>.delayed(Duration.zero);
        expect(f.client.peekFreshCachedDetail(site, card), same(cached));
        expect(fresh.$2.lines.single.episodes.single.isGatewayEpisode, isTrue);
        expect(f.catalog.routes.searchBook.read(site.key)!.total, 1);
      });

      testWidgets(
          'retry after gateway deadline discards old reply for ${source["name"]}',
          (tester) async {
        final f = _Replay(_titles.first, [source]);
        if (source == _gz) {
          // Prepare the simulated plugin outside the virtual clock. Search
          // itself still takes the normal WEX path with the real deadline.
          f.localReady = true;
          await tester
              .runAsync(() => f.client.fetchSearch(f.sites.single, f.title));
          f.localReady = false;
          f.trace.clear();
        }
        final gate = f.gates['search'] = Completer<void>();
        final session = f.session()..start();
        addTearDown(session.dispose);
        await tester.pump(const Duration(milliseconds: 15));
        expect(f.gatewaySearches, 1,
            reason: '${f.trace} ${session.lines.map((s) => s.detail)}');
        await tester.pump(const Duration(seconds: 31));
        final failed = session.lines.single;
        expect(failed.detail, contains('已配对网关'));
        expect(failed.detail, contains('超时'));
        expect(failed.canRetry, isTrue);
        session.retry(failed);
        await tester.pump(const Duration(milliseconds: 10));
        expect(session.results.single.$2.id, 'card-2');
        gate.complete();
        await tester.pump(const Duration(seconds: 40));
        expect(session.results.single.$2.id, 'card-2');
        final counts = f.catalog.routes.searchBook.read(f.sites.single.key)!;
        expect((counts.hits, counts.timeouts, counts.total), (1, 1, 2));
      });
    }
  }, skip: !Platform.isWindows);
}
