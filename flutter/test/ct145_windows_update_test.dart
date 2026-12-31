import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:marco_movie/core/cloudtv_windows.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_station_updates.dart';
import 'package:marco_movie/core/remote_notice.dart';
import 'package:marco_movie/ui/remote_notice_gate.dart';
import 'package:marco_movie/ui/windows_appearance.dart';
import 'package:marco_movie/ui/windows_station_update.dart';
import 'package:marco_movie/ui/windows_update_sheet.dart';
import 'package:marco_movie/ui/windows_update_notice.dart';
import 'package:marco_movie/core/windows_update_cng.dart';
import 'package:marco_movie/core/windows_update_download.dart';
import 'package:marco_movie/core/windows_update_manifest.dart';
import 'package:package_info_plus/package_info_plus.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/onboarding/onboarding_prefs.dart';

import 'windows_v4_ui_test.dart' show WindowsFixtureClient;

Uint8List _archive(int machine) {
  final pe = ByteData(96)
    ..setUint16(0, 0x5a4d, Endian.little)
    ..setUint32(60, 64, Endian.little)
    ..setUint32(64, 0x4550, Endian.little)
    ..setUint16(68, machine, Endian.little);
  // Optional local release smoke: inspect the built PE without launching it.
  final binary = Platform.environment['CLOUDTV_TEST_WINDOWS_EXE'];
  final image = machine == 0x8664 && binary != null
      ? File(binary).readAsBytesSync()
      : pe.buffer.asUint8List();
  return ZipEncoder().encodeBytes(Archive()
    ..addFile(ArchiveFile.bytes('cloud_tv.exe', image))
    ..addFile(ArchiveFile.bytes('flutter_windows.dll', [42]))
    ..addFile(ArchiveFile.bytes('data/app.so', [43])));
}

const _publisher = r"""
import { signingFixture, payload, release, repository } from '../web/tests/update-fixture.mjs';
import { createPublicKey } from 'node:crypto';
const { privateKey, envelope } = signingFixture();
const modulus = Buffer.from(createPublicKey(privateKey).export({format:'jwk'}).n, 'base64url').toString('base64');
const [size, sha256, wrongSize, wrongHash] = process.argv.slice(1);
const envelopes = {};
for (const [name, edit] of Object.entries({
  good(){},
  wrongMachine(d, w, a){a.size=+wrongSize;a.sha256=wrongHash;},
  same(d, w){w.build=85;},
  lowOs(d, w){w.minOS=11;},
  schema(d){d.schema=2;},
  stale(d){d.expiresAt=Date.now()-1;},
  far(d){d.expiresAt=d.issuedAt+367*86400000;},
  future(d){d.issuedAt=Date.now()+600000;},
  serial(d){d.serial=0;},
  duplicate(d,w){d.releases.push(w);},
  previewSwap(d,w){d.releases.at(-1).build=w.build;},
  foreign(d,w){w.platform='android-tv';},
  preview(d,w){w.channel='preview';},
  missing(d){d.releases=[];},
  abi(d,w,a){w.artifacts={x86:a};},
  traversal(d,w,a){a.url=a.url.replace('download/','download/../download/');},
  query(d,w,a){a.url+='?other';},
  exe(d,w,a){a.url=a.url.replace('.zip','.exe');},
  version(d,w){w.versionName='1.2.0-preview';},
  build(d,w){w.build='86';},
  tooBig(d,w){w.build=2147483647;},
  notes(d,w){w.notes='a'.repeat(2001);},
  hash(d,w,a){a.sha256='B'.repeat(64);},
  size(d,w,a){a.size=2147483648;},
})) {
  const d = payload();
  const w = d.releases[2] = release('windows',86);
  d.releases.push(release('windows',88,'preview'));
  const a=w.artifacts.x64;
  a.size=+size;
  a.sha256=sha256;
  edit(d,w,a);
  envelopes[name]=envelope(d);
}
console.log(JSON.stringify({repository, modulus, envelopes}));
""";

late WindowsUpdateManifest verifier;
late Map envelopes;
late Map<String, dynamic> reply;
late Uint8List zip, wrongZip;
const target = WindowsUpdateTarget(85, 10);
const _proxyHost = 'one.example.org';
const _proxyOrigin = 'https://$_proxyHost';
const _firstProxy = '$_proxyOrigin/cache/';
final _secondProxy = Uri.https('two.example.org', '/').toString();
late WindowsRelease release;

Future<void> _setup() async {
  zip = _archive(0x8664);
  wrongZip = _archive(0xaa64);
  final result = await Process.run('node', [
    '--input-type=module',
    '-e',
    _publisher,
    '${zip.length}',
    sha256.convert(zip).toString(),
    '${wrongZip.length}',
    sha256.convert(wrongZip).toString()
  ]);
  expect(result.exitCode, 0, reason: result.stderr.toString());
  final json = jsonDecode(result.stdout);
  verifier = WindowsUpdateManifest.forTesting(json['modulus']);
  envelopes = json['envelopes'];
  reply = {
    'state': 'available',
    'repository': json['repository'].toString().toLowerCase(),
    'channel': 'stable',
    'proxies': [_firstProxy, _secondProxy],
    'manifest': envelopes['good']
  };
  release = verifier.verify(reply, target);
}

class _Headers extends Fake implements HttpHeaders {
  final values = <String, String>{};
  @override
  void set(String name, Object value, {bool preserveHeaderCase = false}) =>
      values[name] = value.toString();
  @override
  String? value(String name) => values[name];
  @override
  ContentType? contentType;
}

class _Response extends Stream<List<int>> implements HttpClientResponse {
  _Response(this.parts, {this.contentLength = -1, this.statusCode = 200});
  final Stream<List<int>> parts;
  @override
  final int contentLength;
  @override
  final int statusCode;
  @override
  bool get isRedirect => statusCode == 302;
  @override
  final _Headers headers = _Headers();
  @override
  StreamSubscription<List<int>> listen(void Function(List<int>)? onData,
          {Function? onError, void Function()? onDone, bool? cancelOnError}) =>
      parts.listen(onData,
          onError: onError, onDone: onDone, cancelOnError: cancelOnError);
  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

class _Request extends Fake implements HttpClientRequest {
  _Request(this.response);
  final _Response response;
  @override
  final _Headers headers = _Headers();
  @override
  bool followRedirects = true;
  @override
  Future<HttpClientResponse> close() async {
    expect(followRedirects, false);
    expect(headers.values, {'accept-encoding': 'identity'});
    return response;
  }
}

class _Client extends Fake implements HttpClient {
  _Client(this.handle);
  final _Response Function(Uri) handle;
  @override
  bool autoUncompress = true;
  @override
  Duration? connectionTimeout;
  String Function(Uri)? proxy;
  @override
  set findProxy(String Function(Uri)? f) => proxy = f;
  @override
  set connectionFactory(
      Future<ConnectionTask<Socket>> Function(Uri, String?, int?)? f) {
    expect(f, isNotNull);
  }

  @override
  Future<HttpClientRequest> getUrl(Uri url) async {
    expect(autoUncompress, false);
    expect(proxy!(url), 'DIRECT');
    return _Request(handle(url));
  }

  @override
  void close({bool force = false}) => expect(force, isTrue);
}

class _MockCloud extends CloudTvWindows {
  _MockCloud(super.storage);
  int calls = 0;
  CloudReply response = CloudReply(200, jsonEncode(reply), null);
  Completer<CloudReply>? waiting;

  @override
  Future<CloudReply> checkUpdates(
      WindowsCatalog account, WindowsUpdateTarget target) async {
    calls++;
    if (waiting != null) return waiting!.future;
    return response;
  }

  WindowsStationUpdates bind(String owner) {
    storage.useWindowsCatalog(WindowsCatalog(owner));
    return WindowsStationUpdates.bindForTesting(
        this, verifier, () async => target);
  }
}

Future<StorageService> _storage() async {
  SharedPreferences.setMockInitialValues({});
  final prefs = await SharedPreferences.getInstance();
  final dir = Directory.systemTemp.createTempSync('ct145-session-');
  addTearDown(() => dir.deleteSync(recursive: true));
  return StorageService(prefs,
      dataDirectory: dir, secureStore: InMemorySecureCredentialStore());
}

void main() {
  if (!Platform.isWindows) return;
  TestWidgetsFlutterBinding.ensureInitialized();
  setUpAll(_setup);
  test('uses actual Windows version and numeric ProductVersion build',
      () async {
    final edition =
        jsonDecode(File('edition-versions.json').readAsStringSync())['windows'];
    PackageInfo.setMockInitialValues(
        appName: '',
        packageName: '',
        version: edition['versionName'],
        buildNumber: '${edition['buildNumber']}',
        buildSignature: '');
    final installed = await WindowsUpdateTarget.installed();
    expect(installed.os, windowsUpdateOsMajor());
    expect(installed.os, greaterThanOrEqualTo(10));
    expect(installed.build, edition['buildNumber']);
    expect(installed.path,
        '/api/v2/me/updates?build=${installed.build}&abi=x64&os=${installed.os}&channel=stable');
  });

  test(
      'CNG verifies signed raw bytes only with local pin; validates all Windows constraints',
      () {
    expect(release.build, 86);
    expect(release.notes, contains('🎬'));
    expect(release.name, 'MarcoMovie-1.0.86-windows-x64.zip');
    for (final entry in envelopes.entries) {
      if (['good', 'wrongMachine'].contains(entry.key)) continue;
      expect(() => verifier.verify({...reply, 'manifest': entry.value}, target),
          throwsFormatException,
          reason: entry.key);
    }
    expect(
        () => const WindowsUpdateManifest()
            .verify({...reply, 'publicKey': verifier}, target),
        throwsFormatException);
    final good = envelopes['good'];
    for (final changes in [
      {
        'payload': base64Encode([...base64Decode(good['payload']), 32])
      },
      {'signature': good['signature'] + ' '},
      {'extra': 1},
      {'schema': 2},
    ]) {
      expect(
          () => verifier.verify({
                ...reply,
                'manifest': {...good, ...changes}
              }, target),
          throwsFormatException);
    }
    for (final fields in [
      {'channel': 'preview'},
      {'repository': 'other/repo'},
      {'state': 'disabled'}
    ]) {
      expect(() => verifier.verify({...reply, ...fields}, target),
          throwsFormatException);
    }
  });

  test(
      'validate original proxy spellings and reject LAN, mapped, special ranges',
      () {
    for (final value in [
      'https://127.0.0.1/',
      'http://$_proxyHost/',
      for (final suffix in [':443/', '/../', '/%2e/', '/?a', '/#fragment'])
        '$_proxyOrigin$suffix',
      Uri.https('user@$_proxyHost', '/').toString(),
      'https://github.com/',
      for (final tld in [
        'local',
        'home',
        'lan',
        'localhost',
        'test',
        'invalid',
        'example',
        'arpa',
        'internal',
        'localdomain',
        'onion',
        'intranet'
      ])
        Uri.https('one.$tld', '/').toString()
    ]) {
      expect(
          () => verifier.verify({
                ...reply,
                'proxies': [value]
              }, target),
          throwsFormatException);
    }
    for (final subnet in [
      [192, 168, 0, 1],
      [192, 168, 255, 254]
    ]) {
      expect(
          isPublicUpdateAddress(
              InternetAddress.fromRawAddress(Uint8List.fromList(subnet))),
          false);
    }
    for (final addr in [
      '0.0.0.0',
      '10.1.2.3',
      '127.0.0.1',
      '169.254.1.2',
      '172.31.2.3',
      '100.64.1.2',
      '198.19.1.1',
      '224.0.0.1',
      '::',
      '::1',
      '::ffff:127.0.0.1',
      'fe80::1',
      'fc00::1',
      '2001:db8::1',
      '2002:7f00:1::'
    ]) {
      expect(isPublicUpdateAddress(InternetAddress(addr)), false, reason: addr);
    }
    for (final addr in ['1.1.1.1', '2606:4700:4700::1111']) {
      expect(isPublicUpdateAddress(InternetAddress(addr)), true);
    }
  });

  test(
      'uses bound device, restored session and token rotation; delayed GET cannot delay logout or transfer across sites',
      () async {
    final store = await _storage();
    expect(store.windowsUsesStationUpdates, isFalse);
    final started = Completer<void>();
    final delayed = Completer<CloudReply>();
    final visits = <String>[];
    var slow = false;
    Future<CloudReply> request(String base, String method, String path,
        Map<String, dynamic>? body, String? token,
        {String? etag, String? ifMatch, int? schema}) async {
      if (path == '/api/v2/auth/login') {
        expect(body!['clientKind'], 'windows');
        return CloudReply(
            200,
            jsonEncode({
              'deviceId': 'fixture-device',
              'accessToken': 'first',
              'refreshToken': 'rotate',
              'user': {'id': 'example', 'username': 'test', 'role': 'vip'}
            }),
            null);
      }
      if (path == '/api/v2/auth/refresh') {
        expect(body!['refreshToken'], 'rotate');
        return const CloudReply(
            200, '{"accessToken":"second","refreshToken":"done"}', null);
      }
      if (path == '/api/v2/auth/logout') {
        return const CloudReply(200, '{}', null);
      }
      expect(path, target.path);
      expect(method, 'GET');
      expect(body, isNull);
      expect(Uri.parse(base).host, 'station.invalid');
      visits.add(token!);
      if (token == 'first') return const CloudReply(401, '{}', null);
      if (slow) {
        started.complete();
        return delayed.future;
      }
      return CloudReply(200, jsonEncode(reply), null);
    }

    final cloud = CloudTvWindows(store, request: request);
    await cloud.login('https://station.invalid', 'test', 'fixture');
    expect(store.windowsUsesStationUpdates, isTrue);
    final restored = CloudTvWindows(store, request: request);
    await restored.load();
    final updates = WindowsStationUpdates.bindForTesting(
        restored, verifier, () async => target);
    await Future.wait([updates.automatic(), updates.automatic()]);
    expect(visits, ['first', 'second']);
    expect(updates.reminder.value?.build, 86);
    slow = true;
    final stale = updates.manual();
    await started.future.timeout(const Duration(seconds: 3));
    await cloud.logout().timeout(const Duration(seconds: 3));
    expect(store.windowsUsesStationUpdates, isTrue);
    expect(store.windowsCatalog, isNull);
    await cloud.login('https://another.invalid', 'test', 'fixture');
    delayed.complete(CloudReply(200, jsonEncode(reply), null));
    expect((await stale).release, isNull);
    expect(updates.active, isFalse);
    expect(updates.reminder.value, isNull);
    expect(WindowsStationUpdates.of(store), isNot(same(updates)));
    await cloud.logout();
  });

  test(
      'station results stay distinct; one request per check, manual overrides version skip',
      () async {
    final cloud = _MockCloud(await _storage());
    final first = cloud.bind('a');
    await first.automatic();
    expect(first.reminder.value?.build, 86);
    expect(await first.skip(first.reminder.value!), true);
    expect(first.reminder.value, isNull);
    final again = cloud.bind('a');
    await again.automatic();
    expect(again.reminder.value, isNull);
    expect((await again.manual()).release?.build, 86);
    final other = cloud.bind('b');
    await other.automatic();
    expect(other.reminder.value?.build, 86);
    other.later();
    expect(other.reminder.value, isNull);
    await other.automatic();
    expect(cloud.calls, 4);
    for (final item in {
      'disabled': '已关闭',
      'unavailable': '暂时没有',
      'incompatible': '不兼容',
      'empty': '尚未发布',
      'current': '最新版本'
    }.entries) {
      cloud.response = CloudReply(200, jsonEncode({'state': item.key}), null);
      expect((await other.manual()).message, contains(item.value));
    }
    cloud.response = const CloudReply(404, '', null);
    expect((await other.manual()).message, contains('不支持'));
    cloud.response = const CloudReply(403, '{}', null);
    expect((await other.manual()).message, contains('授权'));
    cloud.response = const CloudReply(429, '{}', null);
    expect((await other.manual()).message, contains('频繁'));
  });

  testWidgets(
      'non-modal reminder waits behind playback, later and logout invalidate old pending checks',
      (tester) async {
    final cloud = _MockCloud(await _storage());
    cloud.waiting = Completer();
    final service = cloud.bind('account');
    final nav = GlobalKey<NavigatorState>();
    final appearance = WindowsAppearance(cloud.storage.dataDirectory);
    addTearDown(appearance.dispose);
    await tester.pumpWidget(MaterialApp(
        navigatorKey: nav,
        builder: (_, child) =>
            WindowsAppearanceScope(controller: appearance, child: child!),
        home: Scaffold(
            body: WindowsUpdateReminder(service: service, onView: () {}))));
    unawaited(nav.currentState!.push<void>(
        MaterialPageRoute(builder: (_) => const Scaffold(body: Text('播放中')))));
    await tester.pumpAndSettle();
    cloud.waiting!.complete(cloud.response);
    await tester.pumpAndSettle();
    expect(find.text('播放中'), findsOneWidget);
    expect(find.text('查看更新'), findsNothing);
    nav.currentState!.pop();
    await tester.pumpAndSettle();
    expect(find.text('查看更新'), findsOneWidget);
    await tester.tap(find.text('稍后'));
    await tester.pumpAndSettle();
    expect(find.text('查看更新'), findsNothing);
    cloud.waiting = Completer();
    final next = cloud.bind('other');
    final pending = next.automatic();
    await tester.pump();
    cloud.storage.useWindowsCatalog(null);
    cloud.waiting!.complete(cloud.response);
    await pending;
    expect(next.reminder.value, isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
      'no upstream override or silent download; recheck before saving, handle withdrawal and logout',
      (tester) async {
    final cloud = _MockCloud(await _storage());
    cloud.bind('me');
    final appearance = WindowsAppearance(cloud.storage.dataDirectory);
    addTearDown(appearance.dispose);
    final notices = RemoteNoticeService(
        manifestUrls: const ['https://example.invalid/notice.json'],
        fetcher: (_) async =>
            '{"schema":1,"enabled":true,"notices":[{"id":"old","kind":"force_upgrade","blocking":true,"platforms":["windows"],"title":"旧版强制更新","message":"拦截","primaryActionType":"update"}]}');
    await tester.pumpWidget(MaterialApp(
        builder: (_, child) => RemoteNoticeGate(
            storage: cloud.storage,
            service: notices,
            child:
                WindowsAppearanceScope(controller: appearance, child: child!)),
        home: Scaffold(body: WindowsUpdateEntry(storage: cloud.storage))));
    await tester.pumpAndSettle();
    expect(find.text('旧版强制更新'), findsNothing);
    expect(find.byType(WindowsUpdateSheet), findsNothing);
    expect(find.text('下载已签名的便携包'), findsOneWidget);
    expect(find.text('打开所在目录'), findsNothing);
    expect(cloud.calls, 1);
    cloud.response = const CloudReply(200, '{"state":"disabled"}', null);
    await tester.tap(find.text('下载已签名的便携包'));
    await tester.pumpAndSettle();
    expect(cloud.calls, 2);
    expect(find.text('网站已关闭客户端更新'), findsOneWidget);
    expect(find.text('下载已签名的便携包'), findsNothing);
    cloud.waiting = Completer();
    await tester.tap(find.text('重新检查'));
    await tester.pump();
    cloud.storage.useWindowsCatalog(null);
    await tester.pump();
    cloud.waiting!.complete(CloudReply(200, jsonEncode(reply), null));
    await tester.pumpAndSettle();
    expect(find.textContaining('请登录 CloudTV'), findsOneWidget);
    expect(find.byType(WindowsUpdateSheet), findsNothing);
    expect(find.text('下载已签名的便携包'), findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
      'desktop settings uses bound station automatically and on manual retry',
      (tester) async {
    tester.view.physicalSize = const Size(1160, 780);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final cloud = _MockCloud(await _storage());
    PackageInfo.setMockInitialValues(
        appName: '',
        packageName: '',
        version: '0.1.0',
        buildNumber: '85',
        buildSignature: '');
    await (await OnboardingPrefs.load()).markOnboardingCompleted();
    await (await WindowsPostUpdateNoticePrefs.load())
        .markVersionSeen('0.1.0+85');
    final appearance = WindowsAppearance(cloud.storage.dataDirectory);
    addTearDown(appearance.dispose);
    await tester.pumpWidget(MaterialApp(
        builder: (_, child) =>
            WindowsAppearanceScope(controller: appearance, child: child!),
        home: AdaptiveShell(
            storage: cloud.storage,
            client: WindowsFixtureClient(),
            onSetPreventCloseForTest: (_) async {},
            onFlushHistoryForTest: () async {},
            onFlushSyncForTest: (_) async {},
            onCloseHostForTest: () async {},
            onCloseScriptsForTest: () async {},
            onDestroyWindowForTest: () async {})));
    await tester.pumpAndSettle();
    cloud.bind('station');
    await tester.pumpAndSettle();
    expect(cloud.calls, 1);
    expect(find.text('查看更新'), findsOneWidget);
    await tester.tap(find.text('稍后'));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('设置'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('检查更新'));
    await tester.pumpAndSettle();
    expect(cloud.calls, 2);
    expect(find.text('下载已签名的便携包'), findsOneWidget);
    expect(find.byType(WindowsUpdateSheet), findsNothing);
    await tester.pumpWidget(const SizedBox.shrink());
    cloud.storage.cancelPendingHistoryFlush();
    cloud.storage.cancelPendingAutoSync();
  }, variant: TargetPlatformVariant.only(TargetPlatform.windows));

  group('portable download', () {
    late Directory folder;
    late List<Uri> urls;
    setUp(() async {
      urls = [];
      folder = await Directory.systemTemp.createTemp('ct145-');
      addTearDown(() => folder.delete(recursive: true));
    });

    WindowsUpdateDownload client(List<_Response> responses) =>
        WindowsUpdateDownload.forTesting(() => _Client((url) {
              urls.add(url);
              return responses.removeAt(0);
            }));
    _Response data(List<int> bytes) => _Response(
        Stream.fromIterable([bytes.take(1).toList(), bytes.skip(1).toList()]));
    _Response redirect(String location) =>
        _Response(const Stream.empty(), statusCode: 302)
          ..headers.set('location', location);

    test(
        'HTML and bad hash discarded before direct GitHub CDN retry; no cross-line bytes',
        () async {
      const cdn =
          'https://release-assets.githubusercontent.com/fixture?download=1';
      final download = client([
        data(utf8.encode('<html>bad</html>')),
        data([...zip]..[10] ^= 1),
        redirect(cdn),
        data(zip)
      ]);
      final saved = await download.save(release, folder, progress: (i, n) {});
      expect(urls.map((url) => url.toString()), [
        '$_firstProxy${release.url}',
        '$_secondProxy${release.url}',
        release.url,
        cdn
      ]);
      expect(saved.path, endsWith(release.name));
      expect(saved.readAsBytesSync(), zip);
      expect(folder.listSync(recursive: true).whereType<File>().length, 1);
    });
    test(
        'failed length, redirect, signed wrong machine and content type leave no file',
        () async {
      final wrong = verifier
          .verify({...reply, 'manifest': envelopes['wrongMachine']}, target);
      for (final items in [
        [
          data(zip.sublist(0, 13)),
          data([...zip, 0]),
          redirect('$_proxyOrigin/other')
        ],
        [
          redirect('http://$_proxyHost/'),
          redirect('https://127.0.0.1/'),
          redirect('https://objects.githubusercontent.com.invalid/x')
        ],
        [
          _Response(Stream.value(zip), contentLength: 2),
          data(zip)..headers.contentType = ContentType.html,
          data(zip)..headers.set('content-encoding', 'gzip')
        ],
      ]) {
        urls.clear();
        await expectLater(
            client(items).save(release, folder, progress: (i, n) {}),
            throwsFormatException);
        expect(urls.length, 3);
        expect(folder.listSync(), isEmpty);
      }
      final arm = client([data(wrongZip), data(wrongZip), data(wrongZip)]);
      await expectLater(
          arm.save(wrong, folder, progress: (i, n) {}), throwsFormatException);
      expect(folder.listSync(), isEmpty);
    });
    test('cancel stops retries and removes partial file', () async {
      final download = client([data(zip)]);
      await expectLater(
          download.save(release, folder, progress: (i, n) {
            if (n > 0) download.cancel();
          }),
          throwsFormatException);
      expect(urls.length, 1);
      expect(folder.listSync(), isEmpty);
    });
  });
}
