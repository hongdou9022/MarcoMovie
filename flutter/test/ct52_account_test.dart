import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_ratings.dart';
import 'package:marco_movie/core/artwork/hero_artwork_coordinator.dart';
import 'package:marco_movie/core/cloudtv_windows.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:shared_preferences/shared_preferences.dart';

const live = {
  'key': 'ct_live',
  'name': '测试电视',
  'url': 'https://live.invalid/list',
  'ua': 'Player',
  'epg': 'https://tv.invalid/program'
};
const vod = {
  'key': 'ct_movie',
  'name': '站点',
  'api': 'https://vod.invalid/api',
  'type': 1,
  'searchable': 0
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test(
      'Windows file favourites preserve unknown fields and reject changed drive accounts',
      () async {
    final dir = await Directory.systemTemp.createTemp('ct52-local-');
    addTearDown(() => dir.delete(recursive: true));
    final untouched = {
      'site': 'other',
      'id': 'id',
      'title': '旧卡片',
      'season': 2,
      'custom': true
    };
    SharedPreferences.setMockInitialValues({
      StorageService.keyFavorites: jsonEncode([untouched]),
      'cloudlib.account.drive': jsonEncode({
        'provider': 'uc',
        'accountId': 'one',
        'verifiedCookieAccountIds': ['old']
      })
    });
    final prefs = await SharedPreferences.getInstance();
    final store = StorageService(prefs,
        dataDirectory: dir, secureStore: InMemorySecureCredentialStore());
    await store.setNetdiskCred('uc', 'local-fixture');
    const site = CmsSite(
        key: 'cloudlib_drive',
        name: '个人目录',
        api: 'cloudlib://account/drive',
        type: 1);
    const video = CmsVideo(
        id: 'mmcloudlib://play?provider=uc&account=old&fid=test',
        title: '本机文件');
    expect(await store.toggleFavorite(site, video), true);
    expect(store.isFavorite(site.key, video.id), true);
    expect(jsonDecode(prefs.getString(StorageService.keyFavorites)!).last,
        untouched);
    await prefs.setString('cloudlib.account.drive',
        jsonEncode({'provider': 'uc', 'accountId': 'two'}));
    await expectLater(store.toggleFavorite(site, video), throwsFormatException);
    expect(await store.removeWindowsFavorite(site, video), false);
    expect(await store.removeWindowsFavorite(site, video), false);
    expect(
        jsonDecode(prefs.getString(StorageService.keyFavorites)!), [untouched]);
    await prefs.setString(StorageService.keyFavorites, 'corrupt');
    await expectLater(
        store.removeWindowsFavorite(site, video), throwsFormatException);
    expect(prefs.getString(StorageService.keyFavorites), 'corrupt');
  }, skip: !Platform.isWindows);
  test(
      'administrator ratings are cached by typed identity and respect provider switches',
      () async {
    int reads = 0;
    final ratings = WindowsRatings(
        const TmdbUserConfig(apiKey: 'fake'), 'synthetic', {'rotten': false},
        read: (uri, h) async {
      reads++;
      if (uri.host == 'api.mdblist.com') {
        expect(uri.path, '/tmdb/show/42');
        expect(uri.queryParameters['apikey'], 'synthetic');
        return {
          'score': 87,
          'ratings': [
            {'source': 'tomatoes', 'value': 99}
          ]
        };
      }
      expect(uri.path, '/3/tv/42');
      expect(uri.queryParameters['api_key'], 'fake');
      return {'id': 42, 'vote_average': 8.3};
    });
    ResolvedMediaIdentity identity(String id) => ResolvedMediaIdentity(
        source: 'tmdb',
        externalId: id,
        matchedTitle: 'test',
        matchedYear: '2023',
        isTv: true);
    expect(await ratings.lookup(identity('movie:42')), isEmpty);
    expect(await ratings.lookup(identity('tv:42')),
        {'TMDB': '8.3', 'MDBList': '87%'});
    await ratings.lookup(identity('tv:42'));
    expect(reads, 2);
    final disabled = WindowsRatings(
        const TmdbUserConfig(enabled: false), '', {}, read: (uri, h) async {
      reads++;
      return {};
    });
    expect(await disabled.lookup(identity('tv:42')), isEmpty);
    expect(reads, 2);
  });
  test(
      'managed registry validates whole response, scopes identities and retains live-only snapshots',
      () {
    final c = WindowsCatalog('owner');
    void apply(List sites, List lives) =>
        c.replace(jsonEncode({'sites': sites, 'lives': lives}), '"5"');
    apply([vod], [live]);
    expect(c.config.sites.single.key, 'ct@owner@ct_movie');
    expect(c.config.sites.single.sourceKey, 'ct_movie');
    expect(c.config.sites.single.searchable, isTrue);
    apply([
      {
        ...vod,
        'key': 'ct_b',
        'ctAlternates': ['ct_movie', 'ct_unseen']
      }
    ], [
      live
    ]);
    expect(c.aliases, {'ct_movie': 'ct_b'});
    expect(
        () => apply([
              vod
            ], [
              {...live, 'key': 'ct_movie'}
            ]),
        throwsFormatException);
    expect(c.config.sites.single.sourceKey, 'ct_b');
    apply([], [live]);
    expect(c.config.lives.single.headers['User-Agent'], 'Player');
    expect(c.config.sites, isEmpty);
    apply([], []);
    expect(c.config.lives, isEmpty);
  });
  test(
      'desktop signs in to a temporary Worker and consumes managed settings and withdrawals',
      () async {
    final dir = await Directory.systemTemp.createTemp('ct52-device-');
    addTearDown(() => dir.delete(recursive: true));
    SharedPreferences.setMockInitialValues({});
    final store = StorageService(await SharedPreferences.getInstance(),
        dataDirectory: dir, secureStore: InMemorySecureCredentialStore());
    await store.setNetdiskCred('uc', 'fixture-local');
    final node = await Process.start(
        'node', ['../flutter/test/ct52_device.mjs'],
        workingDirectory: '../web');
    final out = StreamIterator(
        node.stdout.transform(utf8.decoder).transform(const LineSplitter()));
    final errors = node.stderr.transform(utf8.decoder).join();
    addTearDown(() async {
      await node.stdin.close();
      await out.cancel();
      expect(await node.exitCode, 0, reason: await errors);
    });
    Future<Map> next() async {
      if (!await out.moveNext()) throw StateError(await errors);
      return jsonDecode(out.current);
    }

    final seed = await next();
    final requests = <String>[];
    Future<CloudReply> request(String base, String method, String path,
        Map<String, dynamic>? data, String? token,
        {String? etag, String? ifMatch, int? schema}) async {
      node.stdin.writeln(jsonEncode({
        'path': path,
        'method': method,
        'data': data,
        'token': token,
        'etag': etag,
        'ifMatch': ifMatch,
        'schema': schema
      }));
      final r = await next();
      requests.add("$method $path ${r['status']}");
      return CloudReply(r['status'], r['body'], r['etag']);
    }

    final service = CloudTvWindows(store, request: request);
    await service.login('https://fixture.invalid', 'desktop', seed['password']);
    expect(await service.sync(), 2, reason: requests.join('\n'));
    expect(service.catalog!.config.lives.single.name, '示例直播');
    expect(service.catalog!.config.sites.single.name, '示例点播');
    expect(store.tmdbConfig.isConfigured, true, reason: requests.join('\n'));
    expect(store.tmdbConfig.language, 'zh-TW');
    expect(store.getNetdiskCred('uc').startsWith('__pus='), true);
    expect((await service.devices()).map((e) => e['id']),
        containsAll([seed['phoneId'], service.deviceId]));
    final records = store.windowsLibrary!;
    expect(records.cursor, isNotNull, reason: records.status);
    final site = service.catalog!.config.sites.single;
    const video = CmsVideo(id: 'desktop-example', title: '临时节目');
    await records.toggle(site, video);
    await records.record(
        WatchHistoryEntry(
            site: site.key,
            id: video.id,
            title: video.title,
            episode: '第3集',
            position: 95000,
            duration: 150000,
            updated: DateTime.now().millisecondsSinceEpoch),
        event: true);
    await records.editSchedule('星期日', 64);
    await service.syncRecords(service.catalog!, schedule: true);
    expect(records.scheduleDirty, false, reason: records.scheduleStatus);
    expect(records.pending, isEmpty, reason: records.status);
    // Drain the debounced edit before asking the fixture's phone to read.
    await Future<void>.delayed(const Duration(milliseconds: 350));
    await service.devices();
    node.stdin.writeln('{"control":"reset"}');
    final phone = await next();
    expect(phone['items'].single['title'], '星期日');
    final rows = phone['library']['changes'] as List;
    expect(
        rows.singleWhere((e) => e['kind'] == 'progress')['value']['positionMs'],
        95000);
    expect(
        rows.singleWhere((e) => e['kind'] == 'history')['value']['episodeId'],
        'ep-3');
    expect(rows.any((e) => e['kind'] == 'favorite'), true);
    expect(await service.sync(), 2);
    expect(store.getNetdiskCred('uc'), 'fixture-local');
    expect(store.tmdbConfig.isConfigured, false);
    expect(service.catalog!.drives, isEmpty);
    await service.revoke(seed['phoneId'], service.catalog!.owner);
    final afterRevoke = await service.devices();
    expect(
        afterRevoke.singleWhere((d) => d['id'] == seed['phoneId'])['revoked'],
        1);
    expect(
        afterRevoke.singleWhere((d) => d['id'] == service.deviceId)['revoked'],
        0);
    await service.logout();
    expect(store.getNetdiskCred('uc'), 'fixture-local');
    expect(store.windowsLibrary, isNull);
    expect(store.windowsCatalog, isNull);
  },
      skip: !Platform.isWindows ||
          !File('../web/node_modules/miniflare/package.json').existsSync(),
      timeout: const Timeout(Duration(minutes: 2)));
  test('account, device, refresh, private settings, cache and logout',
      () async {
    final dir = await Directory.systemTemp.createTemp('ct52');
    addTearDown(() => dir.delete(recursive: true));
    SharedPreferences.setMockInitialValues({});
    final vault = InMemorySecureCredentialStore();
    final storage = StorageService(await SharedPreferences.getInstance(),
        dataDirectory: dir, secureStore: vault);
    var role = 'admin',
        calls = 0,
        loaded = false,
        rotations = 0,
        throttled = false,
        deviceRequests = 0,
        privateAllowed = false;
    Future<CloudReply> request(String base, String method, String path,
        Map<String, dynamic>? data, String? token,
        {String? etag, String? ifMatch, int? schema}) async {
      CloudReply ok(Object value) => CloudReply(200, jsonEncode(value), '"1"');
      if (path.endsWith('/login')) {
        expect(data!['clientKind'], 'windows');
        return ok({
          'user': {'id': 'fixture', 'username': 'demo', 'role': role},
          'accessToken': 'old',
          'refreshToken': 'next',
          'deviceId': 'desktop'
        });
      }
      if (path.endsWith('/refresh')) {
        rotations++;
        return ok({'accessToken': 'valid', 'refreshToken': 'rotated'});
      }
      if (token == 'old') return const CloudReply(401, '{}', null);
      expect(token, 'valid');
      if (path.endsWith('/config')) {
        if (loaded) {
          expect(etag, '"1"');
          return const CloudReply(304, '', null);
        }
        loaded = true;
        return ok({
          'sites': [],
          'lives': [live]
        });
      }
      if (path.endsWith('/device')) {
        if (!privateAllowed) {
          return const CloudReply(403, '{"error":"wrong_device"}', null);
        }
        return ok({
          'revision': 1,
          'schemaVersion': 1,
          'tmdb': {
            'mode': 'enabled',
            'apiKey': 'synthetic',
            'language': 'zh-TW'
          },
          'drives': {'uc': 'synthetic-uc'}
        });
      }
      if (path.endsWith('/devices')) {
        deviceRequests++;
        if (throttled) return const CloudReply(429, '{}', null, retryAfter: 30);
        return ok([
          {'id': 'desktop'},
          {'id': 'pad'}
        ]);
      }
      if (path.endsWith('/pad')) {
        expect(method, 'DELETE');
        calls++;
        return ok({});
      }
      if (path.endsWith('/bootstrap')) {
        return ok({'fields': data!['fields'], 'revision': 1});
      }
      if (path.endsWith('/logout')) return ok({});
      throw StateError(path);
    }

    final svc = CloudTvWindows(storage, request: request);
    Future<void> login() =>
        svc.login('https://test.invalid', 'demo', 'simulated');
    await expectLater(login(), throwsA(isA<CloudFailure>()));
    role = 'vip';
    await login();
    final owner = svc.catalog!.owner;
    await Future.wait([svc.devices(), svc.devices()]);
    expect(rotations, 1);
    expect(await svc.sync(), 1);
    expect(svc.catalog!.driveStatus, contains('Windows'));
    privateAllowed = true;
    expect(await svc.sync(), 1);
    expect(storage.getNetdiskCred('uc'), 'synthetic-uc');
    expect(storage.tmdbConfig.language, 'zh-TW');
    expect(storage.loadSavedConfig()!.lives.single.name, '测试电视');
    expect(storage.getSubscriptions(), isEmpty);
    await expectLater(svc.revoke('desktop', owner), throwsStateError);
    await svc.revoke('pad', owner);
    expect(calls, 1);
    await svc.logout();
    expect(storage.getNetdiskCred('uc'), isEmpty);
    expect(storage.windowsCatalog, isNull);
    await login();
    expect(svc.catalog!.config.lives, hasLength(1));
    expect(svc.catalog!.drives, isEmpty);
    throttled = true;
    final count = deviceRequests;
    for (int i = 0; i < 2; i++) {
      await expectLater(svc.devices(),
          throwsA(isA<CloudFailure>().having((e) => e.status, 'status', 429)));
    }
    expect(deviceRequests, count + 1);
    final revision = storage.windowsAccountChanged.value;
    await svc.logout();
    expect(storage.windowsAccountChanged.value, revision + 1);
  }, skip: !Platform.isWindows);
}
