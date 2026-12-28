import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:marco_movie/core/ali_device_session.dart';
import 'package:marco_movie/core/ali_share.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/personal_netdisk_library.dart';
import 'package:marco_movie/core/storage_service.dart';

http.Response jsonResponse(Object value, [int status = 200]) =>
    http.Response(jsonEncode(value), status,
        headers: {'content-type': 'application/json'});

CmsEpisode reference(
        {String share = 'https://www.alipan.com/s/share1',
        String fid = 'video1'}) =>
    CmsEpisode(
      name: '第01集',
      url: Uri(
          scheme: 'mmcloud',
          host: 'ali',
          queryParameters: {'share': share, 'fid': fid}).toString(),
    );

void main() {
  test(
      'share parsing accepts exact provider origins and validates nested folders',
      () {
    expect(
        AliShareClient.supportsShare(
            'https://www.alipan.com/s/ABC/folder/FID?pwd=1234'),
        isTrue);
    expect(AliShareClient.supportsShare('https://www.aliyundrive.com/s/ABC'),
        isTrue);
    for (final value in [
      'https://www.alipan.com.attacker.test/s/ABC',
      'https://attacker.test/?next=https://www.alipan.com/s/ABC',
      'https://user@www.alipan.com/s/ABC',
      'https://www.alipan.com:8080/s/ABC',
      'https://www.alipan.com/s/ABC/folder/',
      'https://www.alipan.com/s/ABC/other/FID',
    ]) {
      expect(AliShareClient.supportsShare(value), isFalse, reason: value);
    }
  });

  test(
      'lists share pagination and nested videos without reading account credentials',
      () async {
    final requests = <http.Request>[];
    final client = AliShareClient(
        credentialReader: (_) async =>
            throw StateError('Listing must be anonymous'),
        client: MockClient((request) async {
          requests.add(request);
          final body = jsonDecode(request.body) as Map;
          if (request.url.path.endsWith('get_share_token')) {
            expect(body, {'share_id': 'share1', 'share_pwd': '1234'});
            return jsonResponse({'share_token': 'share-secret'});
          }
          expect(request.headers['x-share-token'], 'share-secret');
          expect(request.headers.containsKey('authorization'), isFalse);
          if (body['parent_file_id'] == 'root' && body['marker'] == null) {
            return jsonResponse({
              'items': [
                {'file_id': 'folder1', 'name': '第一季', 'type': 'folder'}
              ],
              'next_marker': 'next'
            });
          }
          if (body['parent_file_id'] == 'folder1') {
            return jsonResponse({
              'items': [
                {
                  'file_id': 'video1',
                  'name': '01.mkv',
                  'type': 'file',
                  'category': 'video'
                },
                {
                  'file_id': 'text1',
                  'name': 'readme.txt',
                  'type': 'file',
                  'category': 'doc'
                },
                {'file_id': 'root', 'name': 'cycle', 'type': 'folder'},
              ]
            });
          }
          expect(body['marker'], 'next');
          return jsonResponse({
            'items': [
              {'file_id': 'video2', 'name': '02.mp4', 'type': 'file'}
            ]
          });
        }));
    final episodes =
        await client.listShare('https://www.alipan.com/s/share1?pwd=1234');
    expect(episodes.map((e) => e.name), ['第一季/01.mkv', '02.mp4']);
    expect(
        episodes.every((e) => AliShareClient.supportsEpisode(e.url)), isTrue);
    expect(episodes.map((e) => e.url).join(), isNot(contains('share-secret')));
    expect(requests.length, 4);
    expect(
        requests.any((r) =>
            r.url.path.contains('copy') || r.url.path.contains('create')),
        isFalse);
  });

  test('repeated pagination fails instead of returning an incomplete share',
      () async {
    final client = AliShareClient(
        credentialReader: (_) async => '',
        client: MockClient((request) async => jsonResponse(
            request.url.path.endsWith('get_share_token')
                ? {'share_token': 'secret'}
                : {'items': [], 'next_marker': 'same'})));
    await expectLater(client.listShare('https://www.alipan.com/s/share1'),
        throwsA(isA<AliShareException>()));
  });

  test('missing login is rejected before any playback network request',
      () async {
    final client = AliShareClient(
        credentialReader: (_) async => '',
        client: MockClient((_) async => throw StateError('No network')));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>()
            .having((e) => e.message, 'message', contains('登录'))));
  });

  test(
      'copies selected file to dedicated folder and returns original plus measured qualities',
      () async {
    final server = _AliServer();
    var credential = 'ali_token=initial-refresh';
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => credential,
        credentialWriter: (provider, value) async {
          expect(provider, 'ali');
          credential = value;
        });
    final played = await client.resolve(reference());
    expect(
        played.url, 'https://media.invalid/original.mp4?signature=media');
    expect(played.variants.map((e) => e.name), ['原画', '2160P', '1080P']);
    expect(played.headers,
        isNot(containsPair('Authorization', 'Bearer account-secret')));
    expect(credential, 'ali_token=rotated-refresh');
    final copy =
        server.requests.singleWhere((r) => r.url.path.endsWith('/batch'));
    final body = (jsonDecode(copy.body)['requests'][0]['body']) as Map;
    expect(body['file_id'], 'video1');
    expect(body['to_parent_file_id'], 'source-folder');
    expect(body['to_drive_id'], 'resource-drive');
    expect(body['auto_rename'], isTrue);
    expect(copy.headers['x-share-token'], 'share-secret');
    expect(copy.headers['authorization'], 'Bearer account-secret');
    expect(
        server.requests.any((r) => r.body.contains('/file/delete')), isFalse);
    await client.resolve(reference());
    expect(
        server.requests.where((r) => r.url.path.endsWith('/batch')).length, 1);
    expect(
        server.requests
            .where((r) => r.url.path.endsWith('/account/token'))
            .length,
        1);
  });

  test('creates dedicated folder without replacing existing content', () async {
    final server = _AliServer(existingFolder: false);
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => 'refresh');
    await client.resolve(reference());
    final creation =
        server.requests.firstWhere((r) => r.url.path == '/v2/file/create');
    expect(jsonDecode(creation.body), {
      'drive_id': 'resource-drive',
      'parent_file_id': 'root',
      'name': 'MarcoMovie分享播放',
      'type': 'folder',
      'check_name_mode': 'refuse',
    });
    expect(
        server.requests.any((r) =>
            r.url.path.contains('delete') || r.body.contains('/file/delete')),
        isFalse);
  });

  test('unavailable original uses actual ready quality and never labels it 4K',
      () async {
    final server = _AliServer(originalStatus: 403, highResolution: false);
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => 'refresh');
    final played = await client.resolve(reference());
    expect(played.variants.map((e) => e.name), ['1080P']);
    expect(played.url, 'https://media.invalid/1080.m3u8');
  });

  test(
      'copy denial cannot continue with source file id or fabricated video URL',
      () async {
    final server = _AliServer(copyDenied: true);
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => 'refresh');
    await expectLater(
        client.resolve(reference()), throwsA(isA<AliShareException>()));
    expect(server.requests.any((r) => r.url.path.endsWith('get_download_url')),
        isFalse);
  });

  test('account changes do not reuse another account saved file', () async {
    final server = _AliServer();
    var credential = 'first';
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => credential);
    await client.resolve(reference());
    credential = 'second';
    await client.resolve(reference());
    expect(
        server.requests.where((r) => r.url.path.endsWith('/batch')).length, 2);
    expect(
        server.requests
            .where((r) => r.url.path.endsWith('/account/token'))
            .length,
        2);
  });

  test('new client reuses only matching source hash and size in stable folder',
      () async {
    final server = _AliServer();
    final first = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => 'refresh');
    await first.resolve(reference());
    final second = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => 'refresh');
    await second.resolve(reference());
    expect(
        server.requests.where((r) => r.url.path.endsWith('/batch')).length, 1);
    final sourceFolders = server.requests
        .where((r) => r.url.path == '/v2/file/create')
        .map((r) => jsonDecode(r.body) as Map)
        .where((r) => r['parent_file_id'] == 'playback-folder');
    expect(sourceFolders.length, 1);
    expect(sourceFolders.single['name'], matches(r'^ali_[a-f0-9]{64}$'));
  });

  test('same filename with different content is never reused or overwritten',
      () async {
    final server = _AliServer(wrongExistingContent: true);
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => 'refresh');
    await client.resolve(reference());
    expect(
        server.requests.where((r) => r.url.path.endsWith('/batch')).length, 1);
    expect(
        server.requests.any((r) => r.body.contains('/file/delete')), isFalse);
  });

  test('account switch during refresh stops all drive writes', () async {
    final server = _AliServer();
    var credential = 'first';
    final client = AliShareClient(
        credentialReader: (_) async => credential,
        credentialWriter: (_, value) async => credential = value,
        client: MockClient((request) async {
          final response = await server.handle(request);
          if (request.url.path.endsWith('/account/token')) {
            credential = 'second';
          }
          return response;
        }));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>()
            .having((e) => e.message, 'message', contains('切换'))));
    expect(credential, 'second');
    expect(
        server.requests.any((r) =>
            r.url.path.endsWith('/batch') || r.url.path.endsWith('/create')),
        isFalse);
  });

  test('account switch after listing stops the pending copy', () async {
    final server = _AliServer();
    var credential = 'first';
    final client = AliShareClient(
        credentialReader: (_) async => credential,
        client: MockClient((request) async {
          final response = await server.handle(request);
          if (request.url.path.endsWith('/file/list') &&
              jsonDecode(request.body)['parent_file_id'] == 'source-folder') {
            credential = 'second';
          }
          return response;
        }));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>()
            .having((e) => e.message, 'message', contains('切换'))));
    expect(server.requests.any((r) => r.url.path.endsWith('/batch')), isFalse);
  });

  test(
      'account switch during media resolution does not return old account media',
      () async {
    final server = _AliServer();
    var credential = 'first';
    final client = AliShareClient(
        credentialReader: (_) async => credential,
        client: MockClient((request) async {
          final response = await server.handle(request);
          if (request.url.path.endsWith('get_video_preview_play_info')) {
            credential = 'second';
          }
          return response;
        }));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>()
            .having((e) => e.message, 'message', contains('切换'))));
  });

  test('concurrent resolves share token refresh and one file copy', () async {
    final server = _AliServer();
    var credential = 'first';
    final client = AliShareClient(
        client: MockClient(server.handle),
        credentialReader: (_) async => credential,
        credentialWriter: (_, value) async => credential = value);
    final results = await Future.wait(
        [client.resolve(reference()), client.resolve(reference())]);
    expect(results.length, 2);
    expect(
        server.requests
            .where((r) => r.url.path.endsWith('/account/token'))
            .length,
        1);
    expect(
        server.requests.where((r) => r.url.path.endsWith('/batch')).length, 1);
  });

  test('cancel before copy prevents further requests and drive writes',
      () async {
    final server = _AliServer();
    var cancelled = false;
    final client = AliShareClient(
        credentialReader: (_) async => 'refresh',
        isCancelled: () => cancelled,
        client: MockClient((request) async {
          final response = await server.handle(request);
          if (request.url.path.endsWith('/file/list') &&
              jsonDecode(request.body)['parent_file_id'] == 'source-folder') {
            cancelled = true;
          }
          return response;
        }));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>()
            .having((e) => e.message, 'message', contains('取消'))));
    expect(server.requests.any((r) => r.url.path.endsWith('/batch')), isFalse);
    expect(server.requests.any((r) => r.url.path.endsWith('get_download_url')),
        isFalse);
  });

  test('cancelled resolver does not start any network request', () async {
    final client = AliShareClient(
        credentialReader: (_) async => 'refresh',
        isCancelled: () => true,
        client:
            MockClient((_) async => throw StateError('No request permitted')));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>()
            .having((e) => e.message, 'message', contains('取消'))));
  });

  test(
      'API errors never echo token or remote response and redirects stay disabled',
      () async {
    final client = AliShareClient(
        credentialReader: (_) async => 'refresh-private',
        client: MockClient((request) async {
          expect(request.followRedirects, isFalse);
          return http.Response('https://evil.test/?token=refresh-private', 302,
              headers: {'location': 'https://evil.test/'});
        }));
    await expectLater(
        client.resolve(reference()),
        throwsA(isA<AliShareException>().having((e) => e.toString(),
            'sanitized', isNot(contains('refresh-private')))));
  });

  test('secp256k1 AliDeviceSigner produces verifiable 130-char Alipan x-signature',
      () {
    final signer = AliDeviceSigner.forDevice(
      deviceId: 'device_win_01',
      userId: 'user_abc123',
    );
    expect(signer.publicKeyHex, matches(r'^04[0-9a-f]{128}$'));
    final sig0 = signer.signSession(userId: 'user_abc123', nonce: 0);
    expect(sig0, matches(r'^[0-9a-f]{128}01$'));
    expect(
      AliDeviceSigner.verifyMessage(
        message: '${AliDeviceSigner.appId}:device_win_01:user_abc123:0',
        signatureHex: sig0,
        publicKeyHex: signer.publicKeyHex,
      ),
      isTrue,
    );
    // Tampered nonce must fail verification
    expect(
      AliDeviceSigner.verifyMessage(
        message: '${AliDeviceSigner.appId}:device_win_01:user_abc123:1',
        signatureHex: sig0,
        publicKeyHex: signer.publicKeyHex,
      ),
      isFalse,
    );
  });

  test(
      'establishes secp256k1 create_session and auto-renews nonce on DeviceSessionSignatureInvalid',
      () async {
    final server = _AliServer(requireSignedDeviceSession: true);
    final client = AliShareClient(
      client: MockClient(server.handle),
      credentialReader: (_) async => 'refresh',
    );
    final played = await client.resolve(reference());
    expect(played.url, 'https://media.invalid/original.mp4?signature=media');
    final createSessions = server.requests
        .where((r) => r.url.path == '/users/v1/users/device/create_session')
        .toList();
    expect(createSessions.length, greaterThanOrEqualTo(2));
    // Verify signature on create_session actually verifies against pubKey!
    final firstCs = createSessions.first;
    final firstBody = jsonDecode(firstCs.body) as Map;
    expect(
      AliDeviceSigner.verifyMessage(
        message:
            '${AliDeviceSigner.appId}:${firstCs.headers['x-device-id']}:user1:0',
        signatureHex: firstCs.headers['x-signature']!,
        publicKeyHex: firstBody['pubKey'] as String,
      ),
      isTrue,
    );
    final secondCs = createSessions[1];
    final secondBody = jsonDecode(secondCs.body) as Map;
    expect(
      AliDeviceSigner.verifyMessage(
        message:
            '${AliDeviceSigner.appId}:${secondCs.headers['x-device-id']}:user1:1',
        signatureHex: secondCs.headers['x-signature']!,
        publicKeyHex: secondBody['pubKey'] as String,
      ),
      isTrue,
    );
  });

  test('HTTP 400 InvalidParameter.RefreshToken surfaces clear re-login error',
      () async {
    final client = AliShareClient(
      credentialReader: (_) async => 'expired-refresh',
      client: MockClient((req) async {
        if (req.url.path == '/v2/account/token') {
          return jsonResponse({
            'code': 'InvalidParameter.RefreshToken',
            'message': 'refresh_token is not valid',
          }, 400);
        }
        throw StateError('Unexpected ${req.url.path}');
      }),
    );
    await expectLater(
      client.resolve(reference()),
      throwsA(isA<AliShareException>()
          .having((e) => e.isAuthExpired, 'isAuthExpired', isTrue)
          .having((e) => e.message, 'message', contains('重新扫码登录'))),
    );
  });

  test('falls back to default_drive_id when resource_drive_id hits quota error',
      () async {
    final server = _AliServer(resourceDriveFull: true);
    final client = AliShareClient(
      client: MockClient(server.handle),
      credentialReader: (_) async => 'refresh',
    );
    final played = await client.resolve(reference());
    expect(played.url, 'https://media.invalid/original.mp4?signature=media');
    final downloadReqs = server.requests
        .where((r) => r.url.path == '/v2/file/get_download_url')
        .toList();
    expect(downloadReqs, isNotEmpty);
    expect(jsonDecode(downloadReqs.last.body)['drive_id'], 'backup-drive');
  });

  test(
      'CmsClient shared AliShareClient checks active Zone cancellation dynamically across operations',
      () async {
    TestWidgetsFlutterBinding.ensureInitialized();
    SharedPreferences.setMockInitialValues({});
    final storage = await StorageService.init();
    await storage.setNetdiskCredential('ali', 'refresh');

    final server = _AliServer();
    final cms = CmsClient(client: MockClient(server.handle));
    const site = CmsSite(
      key: 'ali-demo',
      name: '演示',
      type: 1,
      api: 'https://demo.invalid',
    );

    // Operation 1 (e.g. Detail screen) creates the shared AliShareClient inside
    // its own cancellation Zone, then completes/cancels when navigating away.
    final detailCancel = Completer<void>();
    final first = await cms.runSourceOperation(
      () => cms.resolveEpisodeForPlayback(site, reference()),
      cancellation: detailCancel,
    );
    expect(first.url, 'https://media.invalid/original.mp4?signature=media');
    detailCancel.complete();

    // Operation 2 (e.g. PlayerScreen) runs in a brand-new active Zone and MUST
    // NOT inherit Operation 1's completed cancellation token ("阿里播放已取消").
    final playerCancel = Completer<void>();
    final second = await cms.runSourceOperation(
      () => cms.resolveEpisodeForPlayback(site, reference()),
      cancellation: playerCancel,
    );
    expect(second.url, 'https://media.invalid/original.mp4?signature=media');
  });

  test(
      'concurrent overlapping Zone cancellation on shared AliShareClient does not abort active second caller',
      () async {
    TestWidgetsFlutterBinding.ensureInitialized();
    SharedPreferences.setMockInitialValues({});
    final storage = await StorageService.init();
    await storage.setNetdiskCredential('ali', 'refresh');

    final tokenGate = Completer<void>();
    final tokenStarted = Completer<void>();
    final server = _AliServer();
    final cms = CmsClient(
      client: MockClient((req) async {
        if (req.url.path == '/v2/account/token' && !tokenStarted.isCompleted) {
          tokenStarted.complete();
          await tokenGate.future;
        }
        return server.handle(req);
      }),
    );
    const site = CmsSite(
      key: 'ali-concurrent',
      name: '并发测试',
      type: 1,
      api: 'https://demo.invalid',
    );

    final cancelA = Completer<void>();
    final cancelB = Completer<void>();
    final futureA = cms.runSourceOperation(
      () => cms.resolveEpisodeForPlayback(site, reference()),
      cancellation: cancelA,
    );
    await tokenStarted.future;

    // Caller B starts awaiting the SAME in-flight token refresh while Caller A
    // cancels mid-flight (simulating rapid episode switch / Detail->Player).
    final futureB = cms.runSourceOperation(
      () => cms.resolveEpisodeForPlayback(site, reference()),
      cancellation: cancelB,
    );
    await Future<void>.delayed(const Duration(milliseconds: 10));
    cancelA.complete();
    tokenGate.complete();

    await expectLater(futureA, throwsA(isA<StateError>()));
    final resolvedB = await futureB;
    expect(resolvedB.url, 'https://media.invalid/original.mp4?signature=media');
  });

  test(
      'HTTP 401 DeviceSessionSignatureInvalid triggers create_session renewal instead of wiping auth, and 401 ShareLinkTokenInvalid preserves session',
      () async {
    var expiredOnce = false;
    var createSessionCount = 0;
    final server = _AliServer();
    final client = AliShareClient(
      credentialReader: (_) async => 'refresh',
      client: MockClient((req) async {
        if (req.url.path == '/users/v1/users/device/create_session') {
          createSessionCount++;
          return jsonResponse({'result': true, 'success': true});
        }
        if (req.url.path == '/adrive/v3/file/list' && !expiredOnce) {
          expiredOnce = true;
          return jsonResponse({'code': 'DeviceSessionSignatureInvalid'}, 401);
        }
        return server.handle(req);
      }),
    );
    final played = await client.resolve(reference());
    expect(played.url, 'https://media.invalid/original.mp4?signature=media');
    expect(createSessionCount, greaterThanOrEqualTo(2));

    // HTTP 401 ShareLinkTokenInvalid on anonymous share listing must throw
    // isShareInvalid (not isAuthExpired).
    final invalidShareClient = AliShareClient(
      credentialReader: (_) async => 'refresh',
      client: MockClient((req) async {
        if (req.url.path.endsWith('get_share_token')) {
          return jsonResponse({'code': 'ShareLinkTokenInvalid'}, 401);
        }
        return jsonResponse({});
      }),
    );
    await expectLater(
      invalidShareClient.listShare('https://www.alipan.com/s/share1'),
      throwsA(
        isA<AliShareException>()
            .having((e) => e.isShareInvalid, 'isShareInvalid', isTrue)
            .having((e) => e.isAuthExpired, 'isAuthExpired', isFalse),
      ),
    );
  });

  test('CmsClient.cloudPlaybackError suppresses cancelled Ali errors and surfaces PersonalCloudException / mmshare Ali errors', () {
    const shareEp = CmsEpisode(name: '第01集', url: 'mmshare://ali?url=https://www.alipan.com/s/abc');
    const libEp = CmsEpisode(name: '第01集', url: 'mmcloudlib://play?provider=ali&fid=1');
    expect(libEp.cloudProvider, 'ali');
    expect(
      CmsClient.cloudPlaybackError(
        shareEp,
        const AliShareException('阿里播放已取消', isCancelled: true),
      ),
      isEmpty,
    );
    expect(
      CmsClient.cloudPlaybackError(
        shareEp,
        const AliShareException('阿里登录已失效，请重新登录', isAuthExpired: true),
      ),
      '阿里登录已失效，请重新登录',
    );
    expect(
      CmsClient.cloudPlaybackError(
        libEp,
        const PersonalCloudException('auth_expired', '阿里云盘登录已失效，请重新授权', requiresReauth: true),
      ),
      '阿里云盘登录已失效，请重新授权',
    );
  });

  test('nested _awaitShared cancellation by Caller A does not abort active Caller B during handshake or folder creation', () async {
    final handshakeGate = Completer<void>();
    final folderGate = Completer<void>();
    var handshakeReached = false;
    var folderReached = false;
    final server = _AliServer(
      existingFolder: false,
      requireSignedDeviceSession: true,
    );
    final httpClient = MockClient((req) async {
      if (req.url.path == '/users/v1/users/device/create_session') {
        handshakeReached = true;
        await handshakeGate.future;
      } else if (req.url.path == '/v2/file/create' && !folderReached) {
        folderReached = true;
        await folderGate.future;
      }
      return server.handle(req);
    });
    final cancelFlagKey = Object();
    final client = AliShareClient(
      client: httpClient,
      credentialReader: (_) async => 'ali_token=refresh1',
      isCancelled: () => (Zone.current[cancelFlagKey] as List<bool>?)?[0] == true,
    );
    const ep = CmsEpisode(
      name: 'Episode 1',
      url: 'mmcloud://ali?share=https%3A%2F%2Fwww.alipan.com%2Fs%2Fabc123&fid=video1&name=ep1.mp4',
    );

    final cancelA = <bool>[false];
    final cancelB = <bool>[false];

    // Caller A enters _ensureDeviceSession handshake; Caller B joins concurrently.
    final futureA = runZoned(
      () => client.resolve(ep),
      zoneValues: {cancelFlagKey: cancelA},
    );
    final futureB = runZoned(
      () => client.resolve(ep),
      zoneValues: {cancelFlagKey: cancelB},
    );

    // Wait until handshake is in flight, then cancel Caller A!
    while (!handshakeReached) {
      await Future<void>.delayed(const Duration(milliseconds: 5));
    }
    cancelA[0] = true;
    handshakeGate.complete();

    // Wait until nested folder creation is in flight (initiated inside _save's shared zone), then release it.
    while (!folderReached) {
      await Future<void>.delayed(const Duration(milliseconds: 5));
    }
    folderGate.complete();

    await expectLater(
      futureA,
      throwsA(isA<AliShareException>().having((e) => e.isCancelled, 'cancelled', isTrue)),
    );
    final resolvedB = await futureB;
    expect(resolvedB.url, contains('original.mp4'));
  });

  test('AliAccountTracker allows same-account rotated token while rejecting logout and account switch', () {
    AliAccountTracker.record(accountId: 'acc-100', credential: 'ali_token=old_tok_1');
    AliAccountTracker.record(accountId: 'acc-100', credential: 'ali_token=rotated_tok_2');
    AliAccountTracker.record(accountId: 'acc-200', credential: 'ali_token=other_acc_tok');

    expect(AliAccountTracker.belongsToAccount('acc-100', 'ali_token=old_tok_1'), isTrue);
    expect(AliAccountTracker.belongsToAccount('acc-100', 'ali_token=rotated_tok_2'), isTrue);
    expect(AliAccountTracker.belongsToAccount('acc-100', 'ali_token=other_acc_tok'), isFalse);
    expect(AliAccountTracker.belongsToAccount('acc-100', ''), isFalse);
  });

  test('PersonalCloudDriveClient bumps Ali device-session nonce when nonce=0 fails and retries once on early 401', () async {
    var createAttempts = 0;
    var listCalls = 0;
    var tokenCalls = 0;
    final mock = MockClient((req) async {
      final path = req.url.path;
      if (path == '/v2/account/token') {
        tokenCalls++;
        return http.Response(
          jsonEncode({
            'access_token': 'acc-tok-$tokenCalls',
            'refresh_token': 'ref-tok-$tokenCalls',
            'user_id': 'u-personal-1',
            'resource_drive_id': 'drive-p1',
            'device_id': 'dev-p1',
            'expires_in': 7200,
          }),
          200,
          headers: {'content-type': 'application/json'},
        );
      }
      if (path == '/users/v1/users/device/create_session') {
        createAttempts++;
        final sig = req.headers['x-signature'] ?? '';
        final body = jsonDecode(req.body) as Map;
        final pub = '${body['pubKey'] ?? ''}';
        // Reject nonce=0, accept nonce=1!
        final isNonce1 = AliDeviceSigner.verifyMessage(
          message: '${AliDeviceSigner.appId}:dev-p1:u-personal-1:1',
          signatureHex: sig,
          publicKeyHex: pub,
        );
        if (!isNonce1) {
          return http.Response(
            jsonEncode({'code': 'DeviceSessionSignatureInvalid'}),
            400,
            headers: {'content-type': 'application/json'},
          );
        }
        return http.Response(
          jsonEncode({'result': true, 'success': true}),
          200,
          headers: {'content-type': 'application/json'},
        );
      }
      if (path == '/adrive/v3/file/list') {
        listCalls++;
        // First list call with cached token 1 succeeds; second call simulates
        // early server-side revocation (401) -> must auto-refresh token 2 & succeed!
        if (listCalls == 2 && req.headers['Authorization'] == 'Bearer acc-tok-1') {
          return http.Response(
            jsonEncode({'code': 'AccessTokenInvalid'}),
            401,
            headers: {'content-type': 'application/json'},
          );
        }
        return http.Response(
          jsonEncode({
            'items': [
              {'file_id': 'f1', 'name': 'Movie.mp4', 'type': 'file', 'category': 'video', 'size': 1024},
            ],
            'next_marker': '',
          }),
          200,
          headers: {'content-type': 'application/json'},
        );
      }
      return http.Response('{}', 404);
    });

    var storedCred = 'ali_token=ref-tok-0';
    final client = PersonalCloudDriveClient(
      credentialReader: (_) async => storedCred,
      credentialWriter: (_, v) async => storedCred = v,
      httpClient: mock,
    );
    addTearDown(client.close);

    final firstPage = await client.listFolder(PersonalCloudProvider.ali);
    expect(firstPage.items.single.name, 'Movie.mp4');
    expect(createAttempts, 2); // nonce=0 rejected -> bumped to nonce=1 & accepted!

    // Second call uses cached session; server revokes acc-tok-1 -> auto-refreshes to acc-tok-2
    final secondPage = await client.listFolder(PersonalCloudProvider.ali);
    expect(secondPage.items.single.name, 'Movie.mp4');
    expect(tokenCalls, 2);
  });
}

class _AliServer {
  _AliServer(
      {this.existingFolder = true,
      this.originalStatus = 200,
      this.highResolution = true,
      this.copyDenied = false,
      this.wrongExistingContent = false,
      this.requireSignedDeviceSession = false,
      this.resourceDriveFull = false});
  final bool existingFolder;
  final int originalStatus;
  final bool highResolution;
  final bool copyDenied;
  final bool wrongExistingContent;
  final bool requireSignedDeviceSession;
  final bool resourceDriveFull;
  final List<http.Request> requests = [];
  String account = 'user1';
  String sourceFolderName = '';
  final Set<String> copiedAccounts = {};
  int _sessionCreates = 0;
  bool _expiredFirstSessionOnce = false;
  static const sourceHash = '0123456789012345678901234567890123456789';

  Future<http.Response> handle(http.Request request) async {
    requests.add(request);
    final body = jsonDecode(request.body) as Map;
    switch (request.url.path) {
      case '/users/v1/users/device/create_session':
        if (!requireSignedDeviceSession) {
          throw StateError('Unexpected endpoint ${request.url.path}');
        }
        final sig = request.headers['x-signature'] ?? '';
        final dev = request.headers['x-device-id'] ?? '';
        final pub = '${body['pubKey'] ?? ''}';
        if (!AliDeviceSigner.verifyMessage(
          message: '${AliDeviceSigner.appId}:$dev:$account:$_sessionCreates',
          signatureHex: sig,
          publicKeyHex: pub,
        )) {
          return jsonResponse({'code': 'DeviceSessionSignatureInvalid'}, 400);
        }
        _sessionCreates++;
        return jsonResponse({'result': true, 'success': true});
      case '/v2/account/token':
        account = body['refresh_token'] == 'second' ? 'user2' : 'user1';
        return jsonResponse({
          'access_token': 'account-secret',
          'refresh_token': 'rotated-refresh',
          'user_id': account,
          'resource_drive_id': 'resource-drive',
          'default_drive_id': 'backup-drive',
          'device_id': 'device1',
          'expires_in': 7200
        });
      case '/v2/share_link/get_share_token':
        return jsonResponse({'share_token': 'share-secret'});
      case '/v2/file/get':
        expect(request.headers['x-share-token'], 'share-secret');
        return jsonResponse({
          'file_id': 'video1',
          'type': 'file',
          'name': '01.mkv',
          'size': 1000,
          'content_hash': sourceHash
        });
      case '/adrive/v3/file/list':
        expect(request.headers['authorization'], 'Bearer account-secret');
        if (requireSignedDeviceSession && !_expiredFirstSessionOnce) {
          _expiredFirstSessionOnce = true;
          return jsonResponse({'code': 'DeviceSessionSignatureInvalid'}, 400);
        }
        if (body['parent_file_id'] == 'playback-folder') {
          return jsonResponse({
            'items': sourceFolderName.isEmpty
                ? []
                : [
                    {
                      'name': sourceFolderName,
                      'type': 'folder',
                      'file_id': 'source-folder'
                    }
                  ]
          });
        }
        if (body['parent_file_id'] == 'source-folder') {
          return jsonResponse({
            'items': [
              if (wrongExistingContent)
                {
                  'file_id': 'other-file',
                  'name': '01.mkv',
                  'type': 'file',
                  'size': 1000,
                  'content_hash': 'abcdef0123456789012345678901234567890123'
                },
              if (copiedAccounts.contains(account))
                {
                  'file_id': 'saved-$account',
                  'name': '01.mkv',
                  'type': 'file',
                  'size': 1000,
                  'content_hash': sourceHash
                },
            ]
          });
        }
        return jsonResponse({
          'items': existingFolder
              ? [
                  {
                    'name': 'MarcoMovie分享播放',
                    'type': 'folder',
                    'file_id': 'playback-folder'
                  }
                ]
              : []
        });
      case '/v2/file/create':
        if (body['parent_file_id'] == 'playback-folder') {
          sourceFolderName = '${body['name']}';
          return jsonResponse({'file_id': 'source-folder'});
        }
        return jsonResponse({'file_id': 'playback-folder'});
      case '/adrive/v2/batch':
        final targetDrive =
            (((body['requests'] as List).first as Map)['body'] as Map)['to_drive_id'];
        if (resourceDriveFull && targetDrive == 'resource-drive') {
          return jsonResponse({
            'responses': [
              {
                'status': 403,
                'body': {'code': 'QuotaExhausted.Drive'}
              }
            ]
          });
        }
        if (!copyDenied) copiedAccounts.add(account);
        return jsonResponse({
          'responses': [
            {
              'status': copyDenied ? 403 : 201,
              'body': copyDenied
                  ? {'code': 'Forbidden'}
                  : {'file_id': 'saved-$account'}
            }
          ]
        });
      case '/v2/file/get_download_url':
        expect(body['file_id'], 'saved-$account');
        return jsonResponse(
            {'url': 'https://media.invalid/original.mp4?signature=media'},
            originalStatus);
      case '/v2/file/get_video_preview_play_info':
        return jsonResponse({
          'video_preview_play_info': {
            'live_transcoding_task_list': [
              {
                'status': 'finished',
                'template_id': 'FHD',
                'template_height': 1080,
                'url': 'https://media.invalid/1080.m3u8'
              },
              if (highResolution)
                {
                  'status': 'finished',
                  'template_id': 'UHD',
                  'template_height': 2160,
                  'url': 'https://media.invalid/2160.m3u8'
                },
              {
                'status': 'running',
                'template_height': 4320,
                'url': 'https://media.invalid/not-ready.m3u8'
              },
            ]
          }
        });
      default:
        throw StateError('Unexpected endpoint ${request.url.path}');
    }
  }
}
