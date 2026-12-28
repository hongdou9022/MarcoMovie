import 'dart:async';
import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:http/http.dart' as http;

import 'ali_device_session.dart';
import 'models.dart';
import 'resilient_http_client.dart';

/// Native Dart implementation of the imported Ali share protocol. No Android
/// bridge or third-party token service is used. Listing is read-only; playback
/// copies the selected file into a dedicated folder and never deletes files.
class AliShareClient {
  AliShareClient({
    http.Client? client,
    required Future<String> Function(String provider) credentialReader,
    Future<void> Function(String provider, String value)? credentialWriter,
    bool Function()? isCancelled,
  })  : _http = client ?? ResilientHttpClient(),
        _ownsClient = client == null,
        _readCredential = credentialReader,
        _writeCredential = credentialWriter,
        _isCancelled = isCancelled ?? (() => false);

  final http.Client _http;
  final bool _ownsClient;
  final Future<String> Function(String) _readCredential;
  final Future<void> Function(String, String)? _writeCredential;
  final bool Function() _isCancelled;
  _AliSession? _session;
  String _sessionCredential = '';
  final Map<String, Future<_AliSession>> _refreshes = {};
  final Map<String, Future<String>> _folders = {};
  final Map<String, Future<String>> _saved = {};

  static const _api = 'https://api.alipan.com';
  static const _apiFallback = 'https://api.aliyundrive.com';
  static const _auth = 'https://auth.alipan.com/v2/account/token';
  static const _authFallback = 'https://auth.aliyundrive.com/v2/account/token';
  static const _pdsDownloadUrl =
      'https://bj29.api.aliyunpds.com/v2/file/get_download_url';
  static const _folderName = 'MarcoMovie分享播放';
  static const _timeout = Duration(seconds: 25);
  static const _maxBytes = 4 * 1024 * 1024;
  static const _desktopUserAgent =
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
      '(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
  static const _webCanary = 'client=web,app=adrive,version=v4.9.0';
  static const _mediaHeaders = {
    'Referer': 'https://www.alipan.com/',
    'User-Agent': _desktopUserAgent,
  };
  static final _identifier = RegExp(r'^[A-Za-z0-9_-]{1,160}$');

  void close() {
    if (_ownsClient) _http.close();
  }

  String get activeAccountId => _session?.account ?? '';

  static bool supportsShare(String value) => _share(value) != null;
  static bool supportsEpisode(String value) {
    final uri = Uri.tryParse(value);
    return uri?.scheme == 'mmcloud' && uri?.host == 'ali';
  }

  Future<List<CmsEpisode>> listShare(String shareUrl) async {
    final share = _share(shareUrl);
    if (share == null) throw const AliShareException('阿里分享地址无效');
    final token = await _shareToken(share);
    final episodes = <CmsEpisode>[];
    final visited = <String>{};
    var requests = 0;
    Future<void> walk(String folder, String prefix, int depth) async {
      if (depth > 20 || visited.length >= 500) {
        throw const AliShareException('阿里分享目录过多，请打开较小的分享目录');
      }
      if (!visited.add(folder)) return;
      await for (final rows in _pages(
        {'share_id': share.id, 'parent_file_id': folder},
        headers: {'x-share-token': token},
      )) {
        if (++requests > 500) {
          throw const AliShareException('阿里分享目录过多，请打开较小的分享目录');
        }
        for (final row in rows) {
          final fid = _id(row['file_id']);
          final name = '${row['name'] ?? ''}'.trim();
          if (fid.isEmpty || name.isEmpty) continue;
          final fullName = prefix.isEmpty ? name : '$prefix/$name';
          if (row['type'] == 'folder') {
            await walk(fid, fullName, depth + 1);
          } else if (row['category'] == 'video' ||
              RegExp(r'\.(mp4|mkv|m4v|mov|ts|m2ts|avi|webm|flv)$',
                      caseSensitive: false)
                  .hasMatch(name) ||
              (RegExp(r'\.mp3$', caseSensitive: false).hasMatch(name) &&
                  _integer(row['size']) >= 15 * 1024 * 1024)) {
            episodes.add(CmsEpisode(
              name: fullName,
              url: Uri(scheme: 'mmcloud', host: 'ali', queryParameters: {
                'share': shareUrl,
                'fid': fid,
                'name': fullName,
              }).toString(),
            ));
            if (episodes.length > 10000) {
              throw const AliShareException('阿里分享视频过多，请打开较小的分享目录');
            }
          }
        }
      }
    }

    await walk(share.folder, '', 0);
    return episodes;
  }

  Future<CmsEpisode> resolve(CmsEpisode episode) async {
    _checkActive();
    final uri = Uri.tryParse(episode.url);
    if (!supportsEpisode(episode.url) ||
        uri == null ||
        uri.userInfo.isNotEmpty ||
        uri.hasPort) {
      throw const AliShareException('阿里播放引用无效');
    }
    final share = _share(uri.queryParameters['share'] ?? '');
    final fid = _id(uri.queryParameters['fid']);
    if (share == null || fid.isEmpty) {
      throw const AliShareException('阿里播放引用无效');
    }
    // Allow one automatic token refresh retry if a previously cached session
    // had its access_token revoked early on the server while refresh_token is
    // still valid.
    for (var authAttempt = 0; authAttempt < 2; authAttempt++) {
      final hadCachedSession = _session != null;
      final session = await _requireSession();
      try {
        return await _resolveWithSession(episode, share, fid, session);
      } on AliShareException catch (err) {
        if (err.isAuthExpired && hadCachedSession && authAttempt == 0) {
          _session = null;
          continue;
        }
        rethrow;
      }
    }
    throw const AliShareException('阿里登录已失效，请重新登录', isAuthExpired: true);
  }

  Future<CmsEpisode> _resolveWithSession(
    CmsEpisode episode,
    _AliShare share,
    String fid,
    _AliSession session,
  ) async {
    final shareToken = await _shareToken(share);
    final savedResult =
        await _saveWithDriveFallback(session, share, shareToken, fid);
    final activeDrive = savedResult.driveId;
    final ownId = savedResult.fileId;

    final variants = <CmsEpisode>[];
    AliShareException? mediaError;
    // Fetch original download URL: try canonical api.alipan.com first, then
    // legacy bj29.api.aliyunpds.com fallback. CDN requests receive only public
    // media headers (never Authorization / x-signature / x-share-token).
    for (final dlUrl in const <String>[
      '$_api/v2/file/get_download_url',
      _pdsDownloadUrl,
    ]) {
      try {
        final data = await _postAuth(
          session,
          dlUrl,
          {'drive_id': activeDrive, 'file_id': ownId, 'expire_sec': 14400},
        );
        final url = _mediaUrl(data['url']);
        if (url.isNotEmpty) {
          variants.add(CmsEpisode(name: '原画', url: url, headers: _mediaHeaders));
          break;
        }
      } on AliShareException catch (error) {
        if (error.isAuthExpired || error.isCancelled) rethrow;
        mediaError ??= error;
      }
    }

    try {
      final data = await _postAuth(
        session,
        '$_api/v2/file/get_video_preview_play_info',
        {
          'drive_id': activeDrive,
          'file_id': ownId,
          'category': 'live_transcoding',
          'get_subtitle_info': true,
          'url_expire_sec': 14400,
        },
        fallbackUrl: '$_apiFallback/v2/file/get_video_preview_play_info',
      );
      final info = data['video_preview_play_info'];
      final tasks = info is Map ? info['live_transcoding_task_list'] : null;
      if (tasks is List) {
        final available = tasks
            .whereType<Map>()
            .where((row) =>
                (row['status'] == null || row['status'] == 'finished') &&
                _mediaUrl(row['url']).isNotEmpty)
            .toList();
        available.sort((a, b) => _integer(b['template_height'])
            .compareTo(_integer(a['template_height'])));
        for (final task in available) {
          final url = _mediaUrl(task['url']);
          if (variants.any((item) => item.url == url)) continue;
          final height = _integer(task['template_height']);
          final template = '${task['template_id'] ?? ''}'
              .replaceAll(RegExp(r'[^A-Za-z0-9_-]'), '');
          variants.add(CmsEpisode(
              name: height > 0
                  ? '${height}P'
                  : (template.isEmpty ? '转码' : template),
              url: url,
              headers: _mediaHeaders));
        }
      }
    } on AliShareException catch (error) {
      if (error.isAuthExpired || error.isCancelled) rethrow;
      mediaError ??= error;
    }

    if (variants.isEmpty) {
      throw mediaError ?? const AliShareException('阿里未返回可播放地址，请检查分享及账号权限');
    }
    await _assertSession(session);
    return CmsEpisode(
        name: episode.name,
        url: variants.first.url,
        headers: variants.first.headers,
        variants: variants);
  }

  static final Object _sharedCancelTrackerKey = Object();

  final Map<Object, _SharedCancelTracker> _sharedTrackers =
      <Object, _SharedCancelTracker>{};

  bool Function() _captureCallerCancelProbe() {
    final callerZone = Zone.current;
    final parent = callerZone[_sharedCancelTrackerKey];
    if (parent is _SharedCancelTracker) {
      return () => parent.allWaitersCancelled;
    }
    return () => callerZone.run(_isCancelled);
  }

  /// Runs a shared deduplicated future with reference-counted waiter tracking:
  /// - If 1 caller cancels -> ALL waiters are cancelled -> cancels immediately
  ///   before performing unwanted drive writes.
  /// - If Caller A and Caller B await the same shared future and Caller A
  ///   cancels -> Caller B stays alive so the shared task completes cleanly.
  Future<T> _awaitShared<T>(
    Object key,
    Future<T>? existing,
    Future<T> Function() start,
    void Function(Future<T> future) store,
    void Function(Future<T> future) clearOnError,
  ) async {
    _checkActive();
    final callerProbe = _captureCallerCancelProbe();
    final tracker = _sharedTrackers.putIfAbsent(key, _SharedCancelTracker.new);
    tracker.waiters.add(callerProbe);
    late final Future<T> task;
    if (existing != null) {
      task = existing;
    } else {
      task = runZoned(
        start,
        zoneValues: <Object?, Object?>{_sharedCancelTrackerKey: tracker},
      );
      store(task);
    }
    final T value;
    try {
      value = await task;
    } catch (_) {
      clearOnError(task);
      rethrow;
    } finally {
      tracker.waiters.remove(callerProbe);
      if (tracker.waiters.isEmpty && identical(_sharedTrackers[key], tracker)) {
        _sharedTrackers.remove(key);
      }
    }
    _checkActive();
    return value;
  }

  Future<({String driveId, String fileId})> _saveWithDriveFallback(
    _AliSession session,
    _AliShare share,
    String shareToken,
    String fid,
  ) async {
    final drives = session.candidateDrives;
    // Fast-path: if any candidate drive already has a cached save for this file,
    // reuse it directly without re-probing a full primary drive.
    for (final driveId in drives) {
      final cachedKey = '${session.account}:$driveId:${share.id}:$fid';
      final existing = _saved[cachedKey];
      if (existing != null) {
        try {
          final ownId = await _awaitShared<String>(
            'save:$cachedKey',
            existing,
            () => existing,
            (_) {},
            (f) {
              if (identical(_saved[cachedKey], f)) _saved.remove(cachedKey);
            },
          );
          return (driveId: driveId, fileId: ownId);
        } catch (_) {
          if (identical(_saved[cachedKey], existing)) {
            _saved.remove(cachedKey);
          }
        }
      }
    }
    final orderedDrives = <String>[
      if (session.preferredDriveIndex >= 0 &&
          session.preferredDriveIndex < drives.length)
        drives[session.preferredDriveIndex],
      for (var i = 0; i < drives.length; i++)
        if (i != session.preferredDriveIndex) drives[i],
    ];
    AliShareException? lastError;
    for (var i = 0; i < orderedDrives.length; i++) {
      _checkActive();
      final driveId = orderedDrives[i];
      final savedKey = '${session.account}:$driveId:${share.id}:$fid';
      try {
        final ownId = await _awaitShared<String>(
          'save:$savedKey',
          _saved[savedKey],
          () => _save(session, driveId, share, shareToken, fid),
          (f) => _saved[savedKey] = f,
          (f) {
            if (identical(_saved[savedKey], f)) _saved.remove(savedKey);
          },
        );
        final idx = drives.indexOf(driveId);
        if (idx >= 0) session.preferredDriveIndex = idx;
        return (driveId: driveId, fileId: ownId);
      } on AliShareException catch (err) {
        lastError = err;
        final canTryNextDrive = i + 1 < orderedDrives.length &&
            !err.isAuthExpired &&
            !err.isCancelled &&
            !err.isShareInvalid &&
            err.isDriveFallbackEligible;
        if (!canTryNextDrive) rethrow;
      }
    }
    throw lastError ?? const AliShareException('阿里分享转存失败，请检查剩余空间及分享权限');
  }

  Future<String> _save(
    _AliSession session,
    String driveId,
    _AliShare share,
    String token,
    String fid,
  ) async {
    await _assertSession(session);
    // Read current source metadata instead of trusting a cached title or a URL
    // supplied by history. A matching name alone must never select another file.
    final source = await _postWithFallback(
      '$_api/v2/file/get',
      fallbackUrl: '$_apiFallback/v2/file/get',
      body: {'share_id': share.id, 'file_id': fid},
      headers: {'x-share-token': token},
    );
    if (source['type'] == 'folder' || _id(source['file_id']) != fid) {
      throw const AliShareException('阿里分享文件不存在或不是可播放文件');
    }
    final folderKey = '${session.account}:$driveId';
    final playbackFolder = await _awaitShared<String>(
      'folder:$folderKey',
      _folders[folderKey],
      () => _ensureFolder(session, driveId, 'root', _folderName),
      (f) => _folders[folderKey] = f,
      (f) {
        if (identical(_folders[folderKey], f)) _folders.remove(folderKey);
      },
    );
    final sourceKey =
        sha256.convert(utf8.encode('${share.id}\n$fid')).toString();
    final folder =
        await _ensureFolder(session, driveId, playbackFolder, 'ali_$sourceKey');
    final sourceHash = _contentHash(source['content_hash']);
    final sourceSize = _integer(source['size']);
    if (sourceHash.isNotEmpty && sourceSize > 0) {
      await for (final rows in _pages(
        {'drive_id': driveId, 'parent_file_id': folder},
        session: session,
      )) {
        for (final row in rows) {
          if (row['type'] != 'folder' &&
              _contentHash(row['content_hash']) == sourceHash &&
              _integer(row['size']) == sourceSize &&
              _id(row['file_id']).isNotEmpty) {
            return _id(row['file_id']);
          }
        }
      }
    }
    await _assertSession(session);
    final data = await _postAuth(
      session,
      '$_api/adrive/v2/batch',
      {
        'requests': [
          {
            'body': {
              'file_id': fid,
              'share_id': share.id,
              'auto_rename': true,
              'to_parent_file_id': folder,
              'to_drive_id': driveId
            },
            'headers': {'Content-Type': 'application/json'},
            'id': '0',
            'method': 'POST',
            'url': '/file/copy',
          }
        ],
        'resource': 'file',
      },
      extraHeaders: {'x-share-token': token},
      fallbackUrl: '$_apiFallback/adrive/v2/batch',
    );
    final responses = data['responses'];
    if (responses is List && responses.length == 1 && responses.first is Map) {
      final result = responses.first as Map;
      final body = result['body'];
      final status = _integer(result['status']);
      if (body is Map &&
          body['code'] == null &&
          (status == 0 || (status >= 200 && status < 300))) {
        final ownId = _id(body['file_id']);
        if (ownId.isNotEmpty) return ownId;
      }
      if (body is Map) {
        final code = '${body['code'] ?? ''}'.toLowerCase();
        final msg = '${body['message'] ?? ''}'.toLowerCase();
        if (code.contains('quota') ||
            code.contains('exceeded') ||
            code.contains('capacity') ||
            code.contains('spacenotenough') ||
            code.contains('insufficientspace') ||
            msg.contains('quota') ||
            msg.contains('not enough space') ||
            msg.contains('空间不足') ||
            msg.contains('容量不足')) {
          throw const AliShareException(
            '阿里云盘剩余空间不足，请清理「MarcoMovie分享播放」目录后重试',
            isDriveFallbackEligible: true,
          );
        }
        if (code.contains('notfound.drive') || code.contains('forbiddendrive')) {
          throw const AliShareException(
            '阿里目标网盘分区不可用，正在尝试备用空间',
            isDriveFallbackEligible: true,
          );
        }
        if (code.contains('sharelink')) {
          throw const AliShareException(
            '原阿里分享链接已取消或已失效',
            isShareInvalid: true,
          );
        }
      }
    }
    throw const AliShareException('阿里分享转存失败，请检查剩余空间及分享权限');
  }

  Future<String> _ensureFolder(
    _AliSession session,
    String driveId,
    String parent,
    String name,
  ) async {
    Future<String?> find() async {
      await for (final rows in _pages(
        {'drive_id': driveId, 'parent_file_id': parent},
        session: session,
      )) {
        for (final row in rows) {
          if (row['type'] == 'folder' &&
              row['name'] == name &&
              _id(row['file_id']).isNotEmpty) {
            return _id(row['file_id']);
          }
        }
      }
      return null;
    }

    final existing = await find();
    if (existing != null) return existing;
    try {
      await _assertSession(session);
      final created = await _postAuth(
        session,
        '$_api/v2/file/create',
        {
          'drive_id': driveId,
          'parent_file_id': parent,
          'name': name,
          'type': 'folder',
          'check_name_mode': 'refuse',
        },
        fallbackUrl: '$_apiFallback/v2/file/create',
      );
      final id = _id(created['file_id']);
      if (id.isNotEmpty) return id;
    } on AliShareException catch (err) {
      if (err.isAuthExpired || err.isCancelled || err.isDriveFallbackEligible) {
        rethrow;
      }
      // Another playback may have created the folder. Reuse it without ever
      // deleting or replacing an existing user file with the same name.
      final raced = await find();
      if (raced != null) return raced;
      rethrow;
    }
    throw const AliShareException('阿里播放目录创建失败');
  }

  Stream<List<Map>> _pages(
    Map<String, dynamic> body, {
    Map<String, String> headers = const {},
    _AliSession? session,
  }) async* {
    var marker = '';
    final seen = <String>{};
    for (var page = 0; page < 100; page++) {
      final payload = {
        ...body,
        'limit': 200,
        'order_by': 'name',
        'order_direction': 'ASC',
        if (marker.isNotEmpty) 'marker': marker,
      };
      final data = session != null
          ? await _postAuth(
              session,
              '$_api/adrive/v3/file/list',
              payload,
              extraHeaders: headers,
              fallbackUrl: '$_apiFallback/adrive/v3/file/list',
            )
          : await _postWithFallback(
              '$_api/adrive/v3/file/list',
              fallbackUrl: '$_apiFallback/adrive/v3/file/list',
              body: payload,
              headers: headers,
            );
      final items = data['items'];
      if (items is! List) throw const AliShareException('阿里未返回有效文件列表');
      yield items.whereType<Map>().toList();
      marker = '${data['next_marker'] ?? ''}';
      if (marker.isEmpty) return;
      if (!seen.add(marker)) throw const AliShareException('阿里目录分页响应重复');
    }
    throw const AliShareException('阿里目录过大，请打开较小的目录');
  }

  Future<String> _shareToken(_AliShare share) async {
    final data = await _postWithFallback(
      '$_api/v2/share_link/get_share_token',
      fallbackUrl: '$_apiFallback/v2/share_link/get_share_token',
      body: {'share_id': share.id, 'share_pwd': share.password},
    );
    final token = data['share_token'];
    if (token is! String ||
        token.isEmpty ||
        token.contains(RegExp(r'[\r\n]'))) {
      throw const AliShareException(
        '阿里分享已失效或提取码不正确',
        isShareInvalid: true,
      );
    }
    return token;
  }

  Future<_AliSession> _requireSession() async {
    final credential = (await _readCredential('ali')).trim();
    var refresh = credential;
    if (refresh.startsWith('ali_token=')) {
      refresh = refresh.substring(10).trim();
    }
    if (refresh.startsWith('{')) {
      try {
        refresh = '${(jsonDecode(refresh) as Map)['refresh_token'] ?? ''}';
      } catch (_) {
        refresh = '';
      }
    }
    if (refresh.isEmpty ||
        refresh.length > 8192 ||
        refresh.contains(RegExp(r'[\s;]')) ||
        refresh.contains('://')) {
      throw const AliShareException('请先在网盘配置中登录阿里云盘');
    }
    final current = _session;
    if (_sessionCredential == credential &&
        current != null &&
        current.expires
            .isAfter(DateTime.now().add(const Duration(minutes: 1)))) {
      return current;
    }
    Future<_AliSession>? created;
    try {
      return await _awaitShared<_AliSession>(
        'refresh:$credential',
        _refreshes[credential],
        () => _refreshSession(credential, refresh),
        (f) {
          created = f;
          _refreshes[credential] = f;
        },
        (f) {
          if (identical(_refreshes[credential], f)) {
            _refreshes.remove(credential);
          }
        },
      );
    } finally {
      if (created != null && identical(_refreshes[credential], created)) {
        _refreshes.remove(credential);
      }
    }
  }

  Future<_AliSession> _refreshSession(String credential, String refresh) async {
    final data = await _postWithFallback(
      _auth,
      fallbackUrl: _authFallback,
      body: {'refresh_token': refresh, 'grant_type': 'refresh_token'},
      isTokenEndpoint: true,
    );
    final access = data['access_token'];
    final account = _id(data['user_id']);
    final resourceDrive = _id(data['resource_drive_id']);
    final defaultDrive = _id(data['default_drive_id']);
    final backupDrive = _id(data['backup_drive_id']);
    final candidateDrives = <String>[
      if (resourceDrive.isNotEmpty && resourceDrive != 'NO_ID') resourceDrive,
      if (defaultDrive.isNotEmpty && defaultDrive != 'NO_ID') defaultDrive,
      if (backupDrive.isNotEmpty && backupDrive != 'NO_ID') backupDrive,
    ];
    final uniqueDrives = <String>[];
    for (final d in candidateDrives) {
      if (!uniqueDrives.contains(d)) uniqueDrives.add(d);
    }
    final primaryDrive = uniqueDrives.isNotEmpty ? uniqueDrives.first : '';
    if (access is! String ||
        access.isEmpty ||
        access.contains(RegExp(r'[\r\n]')) ||
        account.isEmpty ||
        primaryDrive.isEmpty) {
      throw const AliShareException(
        '阿里登录已失效，请重新登录',
        isAuthExpired: true,
      );
    }
    final signer = AliDeviceSigner.forDevice(
      deviceId: _id(data['device_id']),
      userId: account,
    );
    final session = _AliSession(
      access: access,
      account: account,
      drive: primaryDrive,
      candidateDrives: uniqueDrives,
      signer: signer,
      expires: DateTime.now().add(Duration(
          seconds: _integer(data['expires_in']) > 0
              ? _integer(data['expires_in'])
              : 3600)),
      credential: credential,
    );
    final current = _session;
    if (current != null && current.account != session.account) {
      _saved.clear();
      _folders.clear();
    }
    var stored = credential;
    if ((await _readCredential('ali')).trim() != credential) {
      throw const AliShareException('阿里账号已切换，请重新播放');
    }
    AliAccountTracker.record(accountId: session.account, credential: credential);
    final rotated = data['refresh_token'];
    if (_writeCredential != null &&
        rotated is String &&
        rotated.isNotEmpty &&
        rotated != refresh &&
        !rotated.contains(RegExp(r'[\s;]'))) {
      stored = 'ali_token=$rotated';
      AliAccountTracker.record(accountId: session.account, credential: stored);
      // Publish session & rotated credential atomically BEFORE persisting so
      // concurrent callers reading the new credential hit `_session` directly.
      session.credential = stored;
      _sessionCredential = stored;
      _session = session;
      await _writeCredential('ali', stored);
    } else {
      session.credential = stored;
      _sessionCredential = stored;
      _session = session;
    }
    return session;
  }

  /// Registers the client's secp256k1 device public key with Alipan
  /// (`/users/v1/users/device/create_session`) so signed `x-signature`
  /// headers are accepted for authenticated drive & download calls.
  Future<void> _ensureDeviceSession(
    _AliSession session, {
    bool forceRenew = false,
    int? failedNonce,
  }) async {
    _checkActive();
    if (!forceRenew && session.deviceSessionEstablished) return;
    if (!forceRenew && session.deviceSessionUnsupported) return;
    // If another concurrent caller already renewed past `failedNonce`, reuse
    // that completed handshake instead of double-bumping `nonce`!
    if (forceRenew &&
        failedNonce != null &&
        session.deviceSessionEstablished &&
        session.nonce != failedNonce) {
      return;
    }
    final handshakeKey = 'handshake:${session.account}';
    final pending = session.pendingHandshake;
    if (pending != null) {
      // Join the in-flight handshake's shared cancel tracker so Caller A
      // cancelling cannot abort active Caller B awaiting the same handshake.
      await _awaitShared<void>(
        handshakeKey,
        pending,
        () async {},
        (_) {},
        (f) {
          if (identical(session.pendingHandshake, f)) {
            session.pendingHandshake = null;
          }
        },
      );
      if (!forceRenew ||
          session.deviceSessionUnsupported ||
          (failedNonce != null &&
              session.deviceSessionEstablished &&
              session.nonce != failedNonce)) {
        return;
      }
    }
    if (forceRenew) {
      // Bump nonce if a session was previously established OR if the caller
      // is explicitly renewing after a rejected `failedNonce`.
      if (session.deviceSessionEstablished ||
          (failedNonce != null && session.nonce == failedNonce)) {
        session.bumpNonce();
      }
    }
    // Run the shared handshake with reference-counted waiter tracking so
    // Caller A cancelling never kills Caller B awaiting the same handshake.
    Future<void>? created;
    try {
      await _awaitShared<void>(
        handshakeKey,
        session.pendingHandshake,
        () async {
          await _assertSession(session);
          Future<void> sendCreateSession() async {
            final resp = await _postWithFallback(
              '$_api/users/v1/users/device/create_session',
              fallbackUrl: '$_apiFallback/users/v1/users/device/create_session',
              body: {
                'deviceName': 'Chrome浏览器',
                'modelName': 'Windows网页版',
                'pubKey': session.signer.publicKeyHex,
              },
              headers: session.headers,
              allowMissingEndpointFallback: true,
            );
            if (resp['result'] == false || resp['success'] == false) {
              throw const AliShareException(
                '阿里云盘设备会话受限（可能登录设备数已达上限），请清理在线设备或重新扫码登录',
                isDeviceSessionError: true,
              );
            }
            session.deviceSessionEstablished = true;
          }

          try {
            await sendCreateSession();
          } on _MissingEndpointSignal {
            // Test stubs / legacy servers that do not expose create_session.
            session.deviceSessionUnsupported = true;
          } on AliShareException catch (err) {
            if (err.isAuthExpired || err.isCancelled) rethrow;
            if (err.isDeviceSessionError && session.nonce < 2) {
              session.bumpNonce();
              try {
                await sendCreateSession();
                return;
              } on _MissingEndpointSignal {
                session.deviceSessionUnsupported = true;
                return;
              }
            }
            if (forceRenew) rethrow;
          }
        },
        (f) {
          created = f;
          session.pendingHandshake = f;
        },
        (f) {
          if (identical(session.pendingHandshake, f)) {
            session.pendingHandshake = null;
          }
        },
      );
    } finally {
      if (created != null && identical(session.pendingHandshake, created)) {
        session.pendingHandshake = null;
      }
    }
  }

  /// Sends an authenticated Alipan API POST with `x-device-id` + `x-signature`.
  /// Automatically establishes/renews the secp256k1 device session when needed.
  Future<Map<String, dynamic>> _postAuth(
    _AliSession session,
    String url,
    Map<String, dynamic> body, {
    Map<String, String> extraHeaders = const {},
    String? fallbackUrl,
  }) async {
    await _ensureDeviceSession(session);
    final usedNonce = session.nonce;
    try {
      return await _postWithFallback(
        url,
        fallbackUrl: fallbackUrl,
        body: body,
        headers: {...session.headers, ...extraHeaders},
      );
    } on AliShareException catch (err) {
      if (err.isDeviceSessionError) {
        await _ensureDeviceSession(
          session,
          forceRenew: true,
          failedNonce: usedNonce,
        );
        return _postWithFallback(
          url,
          fallbackUrl: fallbackUrl,
          body: body,
          headers: {...session.headers, ...extraHeaders},
        );
      }
      rethrow;
    }
  }

  Future<Map<String, dynamic>> _postWithFallback(
    String url, {
    String? fallbackUrl,
    required Map<String, dynamic> body,
    Map<String, String> headers = const {},
    bool isTokenEndpoint = false,
    bool allowMissingEndpointFallback = false,
  }) async {
    try {
      return await _post(
        url,
        body,
        headers: headers,
        isTokenEndpoint: isTokenEndpoint,
        allowMissingEndpointFallback: allowMissingEndpointFallback,
      );
    } on _MissingEndpointSignal {
      if (fallbackUrl != null && fallbackUrl != url) {
        return _post(
          fallbackUrl,
          body,
          headers: headers,
          isTokenEndpoint: isTokenEndpoint,
          allowMissingEndpointFallback: allowMissingEndpointFallback,
        );
      }
      rethrow;
    } on AliShareException catch (err) {
      if (fallbackUrl != null &&
          fallbackUrl != url &&
          err.isRetryableTransportError) {
        return _post(
          fallbackUrl,
          body,
          headers: headers,
          isTokenEndpoint: isTokenEndpoint,
          allowMissingEndpointFallback: allowMissingEndpointFallback,
        );
      }
      rethrow;
    }
  }

  Future<void> _assertSession(_AliSession session) async {
    _checkActive();
    if ((await _readCredential('ali')).trim() != session.credential) {
      throw const AliShareException('阿里账号已切换，请重新播放');
    }
    _checkActive();
  }

  void _checkActive() {
    final tracker = Zone.current[_sharedCancelTrackerKey];
    if (tracker is _SharedCancelTracker) {
      if (tracker.allWaitersCancelled) {
        throw const AliShareException('阿里播放已取消', isCancelled: true);
      }
      return;
    }
    if (_isCancelled()) {
      throw const AliShareException('阿里播放已取消', isCancelled: true);
    }
  }

  Future<Map<String, dynamic>> _post(
    String url,
    Map<String, dynamic> body, {
    Map<String, String> headers = const {},
    bool isTokenEndpoint = false,
    bool allowMissingEndpointFallback = false,
  }) async {
    try {
      _checkActive();
      final request = http.Request('POST', Uri.parse(url))
        ..followRedirects = false
        ..headers.addAll({
          ..._mediaHeaders,
          'Origin': 'https://www.alipan.com',
          'Content-Type': 'application/json',
          'x-canary': _webCanary,
          ...headers,
        })
        ..body = jsonEncode(body);
      final response = await _http.send(request).timeout(_timeout);
      final bytes = <int>[];
      await for (final chunk in response.stream.timeout(_timeout)) {
        if (bytes.length + chunk.length > _maxBytes) {
          throw const AliShareException('阿里响应过大');
        }
        bytes.addAll(chunk);
      }
      final hasAuthHeader = headers.keys.any(
        (k) => k.toLowerCase() == 'authorization',
      );
      // Decode JSON BEFORE checking HTTP 401! Real Alipan APIs often return
      // HTTP 401 with `DeviceSessionSignatureInvalid`, `UserDeviceOffline`, or
      // `ShareLinkTokenInvalid` — those must trigger device-session renewal or
      // share error handling rather than wiping the logged-in account session.
      Object? data;
      try {
        data = jsonDecode(utf8.decode(bytes));
      } catch (_) {
        data = null;
      }
      if (data is Map) {
        final errCode = '${data['code'] ?? ''}'.trim();
        final errCodeLower = errCode.toLowerCase();
        final errMsg = '${data['message'] ?? ''}'.toLowerCase();
        if (errCodeLower.contains('devicesessionsignatureinvalid') ||
            errCodeLower.contains('userdeviceoffline') ||
            errCodeLower.contains('invalidparameter.signature') ||
            errCodeLower.contains('forbiddendevice') ||
            errCodeLower.contains('device_session') ||
            errCodeLower.contains('signindevicelimit') ||
            errMsg.contains('x-signature') ||
            errMsg.contains('device session')) {
          throw const AliShareException(
            '阿里云盘设备会话受限（可能登录设备数已达上限），请清理在线设备或重新扫码登录',
            isDeviceSessionError: true,
          );
        }
        if (errCodeLower.contains('sharelink.forbidden') ||
            errCodeLower.contains('sharelink.cancelled') ||
            errCodeLower.contains('sharelink.expired') ||
            errCodeLower.contains('sharelink.notfound') ||
            errCodeLower.contains('sharelinktokeninvalid')) {
          throw const AliShareException(
            '原阿里分享链接已取消或已失效',
            isShareInvalid: true,
          );
        }
        if (errCodeLower.contains('refreshtoken') ||
            errCodeLower.contains('accesstoken') ||
            errCodeLower.contains('tokenexpired') ||
            errCodeLower.contains('tokeninvalid') ||
            errCodeLower.contains('unauthorized') ||
            errCodeLower == 'usernotfound' ||
            (isTokenEndpoint &&
                (response.statusCode == 400 || response.statusCode == 403))) {
          if (hasAuthHeader || isTokenEndpoint) _session = null;
          throw const AliShareException(
            '阿里登录已失效，请重新扫码登录阿里云盘',
            isAuthExpired: true,
          );
        }
        if (errCodeLower.contains('quota') ||
            errCodeLower.contains('exceeded') ||
            errCodeLower.contains('capacity') ||
            errCodeLower.contains('spacenotenough') ||
            errCodeLower.contains('insufficientspace') ||
            errMsg.contains('quota') ||
            errMsg.contains('not enough space') ||
            errMsg.contains('空间不足') ||
            errMsg.contains('容量不足')) {
          throw const AliShareException(
            '阿里云盘剩余空间不足，请清理「MarcoMovie分享播放」目录后重试',
            isDriveFallbackEligible: true,
          );
        }
        if (errCodeLower.contains('notfound.drive') ||
            errCodeLower.contains('forbiddendrive')) {
          throw const AliShareException(
            '阿里云盘分区不可用，请重试',
            isDriveFallbackEligible: true,
          );
        }
        if (errCodeLower.contains('passcode') ||
            errMsg.contains('share_pwd') ||
            errMsg.contains('提取码')) {
          throw const AliShareException(
            '阿里分享提取码不正确',
            isShareInvalid: true,
          );
        }
        if (errCodeLower == 'notfound.file' ||
            errCodeLower.contains('recyclebin')) {
          throw const AliShareException(
            '阿里分享中的目标视频已不存在',
            isShareInvalid: true,
          );
        }
      }
      if (response.statusCode == 401) {
        if (hasAuthHeader || isTokenEndpoint) {
          _session = null;
          throw const AliShareException(
            '阿里登录已失效，请重新登录',
            isAuthExpired: true,
          );
        }
        throw const AliShareException(
          '原阿里分享链接已取消或已失效',
          isShareInvalid: true,
        );
      }
      if (response.statusCode == 404) {
        if (allowMissingEndpointFallback) {
          throw const _MissingEndpointSignal();
        }
        throw const AliShareException(
          '原阿里分享链接已取消或已失效',
          isShareInvalid: true,
        );
      }
      if (response.statusCode >= 500) {
        throw const AliShareException(
          '阿里云盘服务暂时繁忙，请稍后重试',
          isRetryableTransportError: true,
        );
      }
      if (response.statusCode < 200 || response.statusCode >= 300) {
        throw const AliShareException('阿里请求失败，请检查账号或分享权限');
      }
      if (data is! Map) throw const AliShareException('阿里返回了无效响应');
      if (data['code'] != null &&
          data['code'] != '' &&
          data['code'] != 0 &&
          data['code'] != '0') {
        throw const AliShareException('阿里请求未通过，请检查账号、分享或会员权限');
      }
      return Map<String, dynamic>.from(data);
    } on _MissingEndpointSignal {
      rethrow;
    } on AliShareException {
      rethrow;
    } on TimeoutException {
      throw const AliShareException(
        '阿里请求超时，请稍后重试',
        isRetryableTransportError: true,
      );
    } on StateError catch (err) {
      if (allowMissingEndpointFallback &&
          err.message.startsWith('Unexpected endpoint')) {
        throw const _MissingEndpointSignal();
      }
      throw const AliShareException('阿里请求失败，请检查网络后重试');
    } catch (_) {
      throw const AliShareException(
        '阿里请求失败，请检查网络后重试',
        isRetryableTransportError: true,
      );
    }
  }

  static _AliShare? _share(String value) {
    final cleaned =
        ResilientHttpClient.normalizeCloudShareUrl(value) ?? value.trim();
    final uri = Uri.tryParse(cleaned);
    if (uri == null ||
        !['https', 'http'].contains(uri.scheme) ||
        uri.userInfo.isNotEmpty ||
        uri.hasPort ||
        ![
          'www.alipan.com',
          'alipan.com',
          'www.aliyundrive.com',
          'aliyundrive.com'
        ].contains(uri.host.toLowerCase())) {
      return null;
    }
    final parts = uri.pathSegments;
    if (parts.length < 2 || parts[0] != 's' || _id(parts[1]).isEmpty) {
      return null;
    }
    var folder = 'root';
    if (parts.length > 2) {
      if (parts.length != 4 || parts[2] != 'folder' || _id(parts[3]).isEmpty) {
        return null;
      }
      folder = parts[3];
    }
    final password = uri.queryParameters['pwd'] ??
        uri.queryParameters['passcode'] ??
        uri.queryParameters['password'] ??
        '';
    if (password.length > 64) return null;
    return _AliShare(parts[1], folder, password);
  }

  static String _id(Object? value) {
    final text = '${value ?? ''}';
    return _identifier.hasMatch(text) ? text : '';
  }

  static int _integer(Object? value) => int.tryParse('$value') ?? 0;
  static String _contentHash(Object? value) {
    final text = '${value ?? ''}'.toLowerCase();
    return RegExp(r'^(?:[0-9a-f]{40}|[0-9a-f]{64})$').hasMatch(text)
        ? text
        : '';
  }

  static String _mediaUrl(Object? value) {
    final text = value is String ? value.trim() : '';
    final uri = Uri.tryParse(text);
    return uri != null &&
            uri.scheme == 'https' &&
            uri.host.isNotEmpty &&
            uri.userInfo.isEmpty
        ? text
        : '';
  }
}

class _MissingEndpointSignal implements Exception {
  const _MissingEndpointSignal();
}

class AliShareException implements Exception {
  const AliShareException(
    this.message, {
    this.isAuthExpired = false,
    this.isCancelled = false,
    this.isShareInvalid = false,
    this.isDeviceSessionError = false,
    this.isDriveFallbackEligible = false,
    this.isRetryableTransportError = false,
  });

  final String message;
  final bool isAuthExpired;
  final bool isCancelled;
  final bool isShareInvalid;
  final bool isDeviceSessionError;
  final bool isDriveFallbackEligible;
  final bool isRetryableTransportError;

  @override
  String toString() => message;
}

class _AliShare {
  const _AliShare(this.id, this.folder, this.password);
  final String id;
  final String folder;
  final String password;
}

class _SharedCancelTracker {
  final Set<bool Function()> waiters = <bool Function()>{};
  bool get allWaitersCancelled =>
      waiters.isNotEmpty && waiters.every((probe) => probe());
}

class _AliSession {
  _AliSession({
    required this.access,
    required this.account,
    required this.drive,
    required this.candidateDrives,
    required this.signer,
    required this.expires,
    required this.credential,
  }) : _signature = signer.signSession(userId: account, nonce: 0);

  final String access;
  final String account;
  final String drive;
  final List<String> candidateDrives;
  final AliDeviceSigner signer;
  final DateTime expires;
  String credential;
  int nonce = 0;
  int preferredDriveIndex = 0;
  String _signature;
  bool deviceSessionEstablished = false;
  bool deviceSessionUnsupported = false;
  Future<void>? pendingHandshake;

  void bumpNonce() {
    nonce += 1;
    _signature = signer.signSession(userId: account, nonce: nonce);
    deviceSessionEstablished = false;
  }

  Map<String, String> get headers => {
        'Authorization': 'Bearer $access',
        'x-device-id': signer.deviceId,
        'x-signature': _signature,
      };
}
