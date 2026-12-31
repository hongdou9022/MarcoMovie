import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'windows_catalog.dart';
import 'windows_update_manifest.dart';
import 'desktop_webview_js_bridge.dart';
import 'windows_library.dart';

import 'models.dart';
import 'danmu/danmu_prefs.dart';
import 'storage_service.dart';
import 'secure_credential_store.dart';

/// Opt-in Windows data-station adapter. Not initialized by Harmony, macOS or mobile.
class CloudTvWindows {
  CloudTvWindows(this.storage, {CloudRequest? request})
      : _request = request ?? _network;
  final CloudRequest _request;
  String get deviceId => _active?['deviceId'] ?? '';
  String get origin => _active?['origin'] ?? '';
  WindowsCatalog? get catalog => storage.windowsCatalog;
  int get count =>
      (catalog?.config.sites.length ?? 0) + (catalog?.config.lives.length ?? 0);

  final StorageService storage;
  static final _boundDevice = Expando<String>();
  static final _cooldowns = <String, DateTime>{};
  String get _profileKey => sha256
      .convert(utf8.encode(storage.dataDirectory.absolute.path.toLowerCase()))
      .toString();
  String get keySession => 'cloudtv.windows.session.v1.$_profileKey';
  String get keyInstall => 'cloudtv.windows.install.v1.$_profileKey';
  static String? _currentProfile;
  static Future<void> _pending = Future<void>.value();
  static Map<String, dynamic>? _active;
  static bool _loaded = false;
  static bool _memoryOnly = false;
  static String? _installation;
  bool get loggedIn => _active != null;
  String get username => (_active?['username'] as String?) ?? '';
  static bool isManaged(SubscriptionEntry e) =>
      e.id.startsWith('cloudtv-managed:') && e.format == 'CloudTV';
  Future<T> _serial<T>(Future<T> Function() fn) {
    if (!Platform.isWindows) {
      return Future<T>.error(UnsupportedError('Windows only'));
    }
    final result = _pending.then((_) async {
      final folder = Directory(
        '${storage.dataDirectory.path}/cloudtv',
      );
      await folder.create(recursive: true);
      final file =
          await File('${folder.path}/session.lock').open(mode: FileMode.append);
      bool locked = false;
      try {
        await file.lock(FileLock.blockingExclusive);
        locked = true;
        if (_currentProfile != _profileKey) {
          _loaded = false;
          _memoryOnly = false;
          _active = null;
          _installation = null;
          _currentProfile = _profileKey;
        }
        if (!_memoryOnly) {
          _loaded = false;
          _active = null;
          await _load();
        }
        await _attach();
        return await fn();
      } finally {
        try {
          if (locked) await file.unlock();
        } finally {
          await file.close();
        }
      }
    });
    _pending = result.then<void>((_) {}, onError: (Object e, StackTrace st) {});
    return result;
  }

  Future<String?> _readFresh(String key) {
    final vault = storage.cloudTvVault;
    return vault is DefaultSecureCredentialStore
        ? vault.readFresh(key)
        : vault.read(key);
  }

  Future<void> load() => _serial(_load);

  String get _snapshot => 'windows-catalog-$_owner.json';
  Future<void> _attach() async {
    if (!loggedIn) {
      if (catalog != null) {
        storage.useWindowsCatalog(null);
        await DesktopWebViewJsBridge.instance.selectWindowsAccount('');
      }
      return;
    }
    if (catalog?.owner == _owner && _boundDevice[catalog!] == deviceId) return;
    await DesktopWebViewJsBridge.instance.selectWindowsAccount(_owner);
    final profile = WindowsCatalog(_owner);
    _boundDevice[profile] = deviceId;
    final journal = 'windows-routes-$_owner.json';
    profile.routes.save = (data) => storage.writeWindowsCache(journal, data);
    try {
      final f = File('${storage.dataDirectory.path}/$journal');
      if (await f.exists()) {
        final data = jsonDecode(await f.readAsString());
        profile.routes.searchBook.restore(data['searchStats']);
        final rows = data['samples'] as List;
        profile.routes.samples =
            rows.whereType<Map<String, dynamic>>().take(600).toList();
      }
    } catch (_) {}
    unawaited(profile.routes.refresh());
    try {
      final file = File('${storage.dataDirectory.path}/$_snapshot');
      if (await file.exists()) {
        final cache = jsonDecode(await file.readAsString()) as Map;
        if (cache['owner'] == _owner) {
          profile.seen.addAll(Map<String, String>.from(cache['seen']));
          profile.replace(cache['body'], cache['etag']);
        }
      } else {
        // The previous client stored the account snapshot in its public registry.
        // Never fall back to a different account or to a manual subscription.
        for (final sub in storage.getSubscriptions()) {
          if (sub.id == _managedId && isManaged(sub)) {
            profile.replace(sub.rawContent, null);
          }
        }
      }
    } catch (_) {/* A malformed cache must force an unconditional GET. */}
    final name = 'windows-library-$_owner.json';
    Timer? timer;
    final library = WindowsLibrary(
        profile, (data) => storage.writeWindowsCache(name, data), () {
      timer?.cancel();
      timer = Timer(const Duration(milliseconds: 300), () {
        if (catalog == profile) {
          unawaited(syncRecords(profile,
                  schedule: storage.windowsLibrary?.scheduleDirty == true)
              .catchError((Object _) {}));
        }
      });
    });
    final f = File('${storage.dataDirectory.path}/$name');
    try {
      if (await f.exists()) library.restore(jsonDecode(await f.readAsString()));
    } catch (_) {
      library.readable = false;
      library.status = '记录文件无法读取，已停止覆盖';
    }
    library.addListener(() => storage.watchHistoryRevision.value++);
    storage.useWindowsCatalog(profile, library: library);
  }

  Future<void> syncRecords(WindowsCatalog current, {bool schedule = false}) =>
      _serial(() async {
        if (catalog != current) return;
        await _records(schedule: schedule);
      });

  Future<void> _records({required bool schedule}) async {
    final library = storage.windowsLibrary;
    if (library == null || !library.readable) return;
    if (deviceId.isEmpty) {
      _active!['deviceId'] =
          (await _auth('GET', '/api/v2/me', null)).checked()['deviceId'];
      await _persist();
    }
    await library.sync(_auth, deviceId);
    if (schedule && library.active) {
      try {
        await library.syncSchedule(_auth);
      } catch (_) {
        library.scheduleStatus = '暂未同步，已保留本机排期';
      }
      library.project();
    }
  }

  Future<void> _forget() async {
    _active = null;
    storage.useWindowsCatalog(null);
    await _persist();
    await DesktopWebViewJsBridge.instance.selectWindowsAccount('');
  }

  Future<void> _load() async {
    if (_loaded) return;
    try {
      final raw = await _readFresh(keySession);
      if (raw != null && raw.isNotEmpty) {
        final data = jsonDecode(raw) as Map<String, dynamic>;
        _origin(data['origin'] as String);
        _active = data;
      }
    } catch (_) {
      _active = null;
    }
    _loaded = true;
  }

  static Uri _origin(String text) {
    final u = Uri.parse(text.trim());
    if (u.scheme != 'https' ||
        u.host.isEmpty ||
        u.userInfo.isNotEmpty ||
        u.hasQuery ||
        u.hasFragment ||
        (u.path != '' && u.path != '/')) {
      throw const FormatException('请输入 HTTPS 服务地址，不含路径或凭据');
    }
    return u.replace(path: '');
  }

  Future<void> _persist() async {
    try {
      if (_active == null) {
        await storage.cloudTvVault.delete(keySession);
      } else {
        await storage.cloudTvVault.write(keySession, jsonEncode(_active));
        _memoryOnly = false;
      }
    } catch (_) {
      _memoryOnly = _active != null;
      try {
        await storage.cloudTvVault.delete(keySession);
      } catch (_) {} /* use memory only */
    }
  }

  String get _owner => sha256
      .convert(utf8.encode("${_active!['origin']}\n${_active!['userId']}"))
      .toString();
  String get _managedId => 'cloudtv-managed:$_owner';
  Future<void> login(String origin, String name, String pass) =>
      _serial(() async {
        await _load();
        if (_active != null) throw StateError('请先退出当前账号');
        final base = _origin(origin).toString();
        try {
          _installation ??= await _readFresh(keyInstall);
        } catch (_) {}
        _installation ??= base64Url.encode(
          List<int>.generate(24, (_) => Random.secure().nextInt(256)),
        );
        try {
          await storage.cloudTvVault.write(keyInstall, _installation!);
        } catch (_) {}
        final r = await _request(
            base,
            'POST',
            '/api/v2/auth/login',
            {
              'username': name.trim(),
              'password': pass,
              'clientKind': 'windows',
              'installationId': _installation,
            },
            null);
        final j = r.checked();
        final u = j['user'] as Map;
        if (u['role'] != 'vip' ||
            u['id'] is! String ||
            j['deviceId'] is! String ||
            j['accessToken'] is! String ||
            j['refreshToken'] is! String) {
          throw const CloudFailure(403, 'vip_required');
        }
        _active = {
          'deviceId': j['deviceId'],
          'origin': base,
          'userId': u['id'],
          'username': u['username'],
          'access': j['accessToken'],
          'refresh': j['refreshToken'],
        };
        await _persist();
        await _attach();
      });
  Future<CloudReply> _auth(
    String method,
    String path,
    Map<String, dynamic>? data, {
    String? etag,
    String? ifMatch,
    int? schema,
    CloudReply? unauthorized,
  }) async {
    final a = _active;
    if (a == null) throw StateError('请先登录');
    final base = a['origin'] as String;
    final bucket = '$_owner/${Uri.parse(path).path}';
    final wait = _cooldowns[bucket];
    if (wait != null && wait.isAfter(DateTime.now())) {
      throw const CloudFailure(429, 'rate_limited');
    }
    _cooldowns.remove(bucket);
    var r = unauthorized ?? await _request(
      base,
      method,
      path,
      data,
      a['access'] as String,
      etag: etag,
      ifMatch: ifMatch,
      schema: schema,
    );
    if (r.status == 401) {
      final rotated = await _request(
          base,
          'POST',
          '/api/v2/auth/refresh',
          {
            'refreshToken': a['refresh'],
          },
          null);
      if (rotated.status == 401 || rotated.status == 403) {
        await _forget();
        throw StateError('登录已失效');
      }
      final v = rotated.checked();
      a['access'] = v['accessToken'];
      a['refresh'] = v['refreshToken'];
      await _persist();
      r = await _request(
        base,
        method,
        path,
        data,
        a['access'] as String,
        etag: etag,
        ifMatch: ifMatch,
        schema: schema,
      );
    }
    if (r.status == 401) {
      await _forget();
      throw const CloudFailure(401, 'unauthenticated');
    }
    if (r.status == 429) {
      _cooldowns[bucket] = DateTime.now()
          .add(Duration(seconds: (r.retryAfter ?? 60).clamp(1, 3600)));
    }
    return r;
  }

  /// Copy a consistent device session under the existing credential lock,
  /// but do not hold up library writes or logout for the network round trip.
  Future<CloudReply> checkUpdates(
      WindowsCatalog account, WindowsUpdateTarget target) async {
    if (catalog != account || _boundDevice[account] == null) {
      throw const CloudFailure(401, 'unauthenticated');
    }
    final path = target.path;
    final bucket = '${account.owner}/api/v2/me/updates';
    void requireAccount() {
      if (catalog != account || !loggedIn || deviceId.isEmpty || _owner != account.owner) {
        throw const CloudFailure(401, 'unauthenticated');
      }
    }
    final session = await _serial(() async {
      requireAccount();
      if (_cooldowns[bucket]?.isAfter(DateTime.now()) == true) {
        throw const CloudFailure(429, 'rate_limited');
      }
      return (base: origin, token: _active!['access'] as String, device: deviceId);
    });
    final reply = await _request(session.base, 'GET', path, null, session.token);
    if (catalog != account) throw const CloudFailure(401, 'unauthenticated');
    if (reply.status == 401) {
      // Re-read before refresh. Another operation may already have rotated
      // the token, or the user may have switched to a different device.
      return _serial(() async {
        requireAccount();
        if (deviceId != session.device) {
          throw const CloudFailure(401, 'unauthenticated');
        }
        return _auth('GET', path, null,
            unauthorized: _active!['access'] == session.token ? reply : null);
      });
    }
    if (reply.status == 429) {
      _cooldowns[bucket] = DateTime.now()
          .add(Duration(seconds: (reply.retryAfter ?? 60).clamp(1, 3600)));
    }
    return reply;
  }

  Future<List<Map>> devices() => _serial(() async {
        if (deviceId.isEmpty) {
          final me = (await _auth('GET', '/api/v2/me', null)).checked();
          _active!['deviceId'] = me['deviceId'];
          await _persist();
        }
        final r = await _auth('GET', '/api/v2/me/devices', null);
        r.checkStatus();
        return (jsonDecode(r.body) as List).cast<Map>();
      });

  Future<void> revoke(String id, String owner) => _serial(() async {
        if (!loggedIn || owner != _owner || id.isEmpty || id == deviceId) {
          throw StateError('请重新选择设备');
        }
        (await _auth('DELETE', '/api/v2/me/devices/${Uri.encodeComponent(id)}',
                null))
            .checkStatus();
      });

  Future<void> changePassword(String current, String next, String owner) =>
      _serial(() async {
        if (!loggedIn || owner != _owner) throw StateError('账号已切换');
        (await _auth('POST', '/api/v2/me/password',
                {'currentPassword': current, 'newPassword': next}))
            .checkStatus();
        await _forget();
      });

  Future<void> _privateSettings(WindowsCatalog profile) async {
    for (final media in [true, false]) {
      try {
        final r = await _auth(
            'GET',
            media
                ? '/api/v2/me/media-settings/device'
                : '/api/v2/me/drive-settings/device',
            null);
        if (r.status == 403 || r.status == 404) {
          if (media) {
            profile.applyMedia({
              'schemaVersion': 1,
              'revision': 0,
              'tmdb': {'mode': 'disabled'}
            });
            profile.mediaStatus = '网站未对 Windows 开放影视元数据';
          } else {
            profile.applyDrives({
              'schemaVersion': 1,
              'revision': 0,
              'drives': <String, String>{}
            });
            profile.driveStatus = '网站未对 Windows 开放网盘，使用本机授权';
          }
        } else if (media) {
          profile.applyMedia(r.checked());
        } else {
          profile.applyDrives(r.checked());
        }
      } catch (_) {
        if (!loggedIn) rethrow;
        if (media) {
          profile.mediaStatus = '影视元数据暂未更新';
        } else {
          profile.driveStatus = '网盘授权暂未更新';
        }
      }
    }
    storage.useWindowsCatalog(profile);
  }

  Future<int> sync() => _serial(() async {
        await _load();
        if (!loggedIn) throw StateError('请先登录');
        final profile = catalog!;
        final r = await _auth('GET', '/api/v2/me/subscription/config', null,
            etag: profile.body == null ? null : profile.etag);
        if (r.status != 304) {
          if (r.status == 403) {
            profile.replace('{"sites":[],"lives":[]}', null);
          } else {
            r.checkStatus();
            profile.replace(r.body, r.etag);
          }
          await storage.writeWindowsCache(_snapshot, {
            'owner': _owner,
            'seen': profile.seen,
            'etag': profile.etag,
            'body': profile.body
          });
          r.checkStatus();
        } else if (profile.body == null) {
          throw const FormatException('本机没有有效目录');
        }
        await _privateSettings(profile);
        await _records(schedule: true);
        await _preferences();
        return count;
      });

  Future<Map<String, dynamic>> _local() async {
    final d = await DanmuPrefs.load();
    return {
      'danmuEnabled': d.enabled,
      'danmuSize': (d.fontSize / 20).clamp(0.5, 3.0),
      'danmuOpacity': d.opacity,
      'danmuArea': d.displayArea.clamp(0.1, 1.0),
      'danmuBlockedWords':
          d.blockRules.where((w) => w.length <= 80).take(100).toList(),
      'playbackSpeed': storage.playSpeed,
      'videoEngine': storage.windowsPlaybackEngine,
      'skipIntroSeconds': storage.skipIntroSec,
      'skipOutroSeconds': storage.skipOutroSec,
      'theme': storage.appThemeMode,
    };
  }

  /// 1 preserves local changed fields; 2 adopts the server copy after user confirmation.
  Future<void> resolvePreferenceConflict(bool keepLocal) =>
      _serial(() => _preferences(resolution: keepLocal ? 1 : 2));
  Future<void> _preferences({int resolution = 0}) async {
    final s = _active!;
    final local = await _local();
    final baseline = s['baseline'];
    final delta = <String, dynamic>{};
    if (baseline is Map)
      for (final e in local.entries) {
        if (jsonEncode(baseline[e.key]) != jsonEncode(e.value)) {
          delta[e.key] = e.value;
        }
      }
    var profile = (await _auth('POST', '/api/v2/me/settings/bootstrap', {
      'fields': local,
    }))
        .checked();
    if (resolution == 2) delta.clear();
    final expected = s['remoteBaseline'] ?? baseline;
    if (delta.isNotEmpty) {
      for (var i = 0; i < 2; i++) {
        final current = profile['fields'] as Map;
        if (resolution == 0 &&
            expected is Map &&
            delta.entries.any(
              (e) =>
                  expected.containsKey(e.key) &&
                  jsonEncode(expected[e.key]) != jsonEncode(current[e.key]) &&
                  jsonEncode(e.value) != jsonEncode(current[e.key]),
            )) {
          throw const CloudTvPreferenceConflict();
        }
        final r = await _auth(
          'PATCH',
          '/api/v2/me/settings/windows',
          delta,
          ifMatch: '"${profile['revision']}"',
        );
        if (r.status == 412 && i == 0) {
          profile = (await _auth(
            'GET',
            '/api/v2/me/settings/windows',
            null,
          ))
              .checked();
          continue;
        }
        profile = r.checked();
        break;
      }
    }
    final f = profile['fields'] as Map;
    await storage.setPlaySpeed((f['playbackSpeed'] as num).toDouble());
    await storage.setSkipIntroSec(f['skipIntroSeconds'] as int);
    await storage.setSkipOutroSec(f['skipOutroSeconds'] as int);
    await storage.setAppThemeMode(f['theme'] as String);
    if (f['videoEngine'] == 'mpv' || f['videoEngine'] == 'mdk') {
      await storage.setWindowsPlaybackEngine(f['videoEngine'] as String);
    }
    final d = await DanmuPrefs.load();
    await DanmuPrefs.saveDisplayPreferences(
      d.copyWith(
        enabled: f['danmuEnabled'] as bool?,
        fontSize: (f['danmuSize'] as num?)?.toDouble() == null
            ? null
            : 20 * (f['danmuSize'] as num).toDouble(),
        opacity: (f['danmuOpacity'] as num?)?.toDouble(),
        displayArea: (f['danmuArea'] as num?)?.toDouble(),
        blockRules:
            (f['danmuBlockedWords'] as List?)?.whereType<String>().toList(),
      ),
    );
    s['remoteBaseline'] = Map<String, dynamic>.from(f);
    s['baseline'] = await _local();
    await _persist();
  }

  Future<void> logout() => _serial(() async {
        await _load();
        if (!loggedIn) return;
        final a = _active!;
        try {
          await _request(
            a['origin'],
            'POST',
            '/api/v2/auth/logout',
            {},
            a['access'],
          );
        } catch (_) {
        } finally {
          await _forget();
        }
      });
  static Future<CloudReply> _network(
    String base,
    String method,
    String path,
    Map<String, dynamic>? body,
    String? token, {
    String? etag,
    String? ifMatch,
    int? schema,
  }) async {
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 8);
    try {
      final req = await client
          .openUrl(method, _origin(base).resolve(path))
          .timeout(const Duration(seconds: 10));
      req.followRedirects = false;
      if (schema != null) {
        req.headers.set('X-Library-Schema', schema.toString());
      }
      if (token != null) {
        req.headers.set(HttpHeaders.authorizationHeader, 'Bearer $token');
      }
      if (etag != null) req.headers.set(HttpHeaders.ifNoneMatchHeader, etag);
      if (ifMatch != null) req.headers.set(HttpHeaders.ifMatchHeader, ifMatch);
      if (body != null) {
        req.headers.contentType = ContentType.json;
        req.add(utf8.encode(jsonEncode(body)));
      }
      final resp = await req.close().timeout(const Duration(seconds: 12));
      final limit = path.startsWith('/api/v2/me/updates?') ? 72 * 1024 : 4 * 1024 * 1024;
      final bytes = <int>[];
      await for (final part in resp.timeout(const Duration(seconds: 12))) {
        if (bytes.length + part.length > limit) {
          throw const FormatException('响应过大');
        }
        bytes.addAll(part);
      }
      return CloudReply(
        resp.statusCode,
        utf8.decode(bytes),
        resp.headers.value('etag'),
        retryAfter: int.tryParse(resp.headers.value('retry-after') ?? ''),
      );
    } finally {
      client.close(force: true);
    }
  }
}

class CloudTvPreferenceConflict implements Exception {
  const CloudTvPreferenceConflict();
}

class CloudReply {
  const CloudReply(this.status, this.body, this.etag, {this.retryAfter});
  final int? retryAfter;
  final int status;
  final String body;
  final String? etag;
  void checkStatus() {
    if (status >= 200 && status < 300) return;
    String code = '';
    try {
      code = jsonDecode(body)['error'] as String;
    } catch (_) {}
    throw CloudFailure(status, code);
  }

  Map<String, dynamic> checked() {
    checkStatus();
    return jsonDecode(body) as Map<String, dynamic>;
  }
}

typedef CloudRequest = Future<CloudReply> Function(String base, String method,
    String path, Map<String, dynamic>? body, String? token,
    {String? etag, String? ifMatch, int? schema});

class CloudFailure implements Exception {
  const CloudFailure(this.status, this.code);
  final int status;
  final String code;
  String get message => switch (code) {
        'vip_required' => '请使用大会员账号，管理员仅限网页登录',
        'password_policy' => '新密码须为 7 至 256 个字符',
        _ => switch (status) {
            401 => '用户名或密码错误，或登录已失效',
            403 => '当前账号或设备无此权限',
            429 => '请求频繁，请稍后重试',
            503 => '网站尚未就绪，保留已有数据',
            _ => '请求未完成（$status）',
          },
      };
}
