import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'package:path_provider/path_provider.dart';

import 'models.dart';
import 'danmu/danmu_prefs.dart';
import 'storage_service.dart';
import 'secure_credential_store.dart';

/// Opt-in Windows data-station adapter. Not initialized by Harmony, macOS or mobile.
class CloudTvWindows {
  CloudTvWindows(this.storage);
  final StorageService storage;
  static final Map<String, String> _danmuOrigins = {};
  static String? danmuOriginFor(String subscriptionId) =>
      Platform.isWindows ? _danmuOrigins[subscriptionId] : null;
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
    if (!Platform.isWindows)
      return Future<T>.error(UnsupportedError('Windows only'));
    final result = _pending.then((_) async {
      final folder = Directory(
        '${(await getApplicationSupportDirectory()).path}/cloudtv',
      );
      await folder.create(recursive: true);
      final file = await File('${folder.path}/session.lock')
          .open(mode: FileMode.append);
      bool locked = false;
      try {
        await file.lock(FileLock.blockingExclusive);
        locked = true;
        if (_currentProfile != _profileKey) {
          _loaded = false;
          _memoryOnly = false;
          _active = null;
          _installation = null;
          _danmuOrigins.clear();
          _currentProfile = _profileKey;
        }
        if (!_memoryOnly) {
          final priorOwner = _active == null ? null : _owner;
          _loaded = false;
          _active = null;
          await _load();
          if (priorOwner != (_active == null ? null : _owner))
            _danmuOrigins.clear();
        }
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
      _danmuOrigins.clear();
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
        (u.path != '' && u.path != '/'))
      throw const FormatException('请输入 HTTPS 服务地址，不含路径或凭据');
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
  String get _managedId => 'cloudtv-managed:' + _owner;
  Future<void> login(String origin, String name, String pass) =>
      _serial(() async {
        await _load();
        if (_active != null) throw StateError('请先退出当前账号');
        final base = _origin(origin).toString();
        try {
          _installation ??= await _readFresh(keyInstall);
        } catch (_) {}
        ;
        _installation ??= base64Url.encode(
          List<int>.generate(24, (_) => Random.secure().nextInt(256)),
        );
        try {
          await storage.cloudTvVault.write(keyInstall, _installation!);
        } catch (_) {}
        final r = await _request(base, 'POST', '/api/v2/auth/login', {
          'username': name.trim(),
          'password': pass,
          'clientKind': 'windows',
          'installationId': _installation,
        }, null);
        final j = r.checked();
        final u = j['user'] as Map;
        _active = {
          'origin': base,
          'userId': u['id'],
          'username': u['username'],
          'access': j['accessToken'],
          'refresh': j['refreshToken'],
        };
        await _persist();
      });
  Future<_Reply> _auth(
    String method,
    String path,
    Map<String, dynamic>? data, {
    String? etag,
    String? ifMatch,
  }) async {
    final a = _active;
    if (a == null) throw StateError('请先登录');
    final base = a['origin'] as String;
    var r = await _request(
      base,
      method,
      path,
      data,
      a['access'] as String,
      etag: etag,
      ifMatch: ifMatch,
    );
    if (r.status == 401) {
      final rotated = await _request(base, 'POST', '/api/v2/auth/refresh', {
        'refreshToken': a['refresh'],
      }, null);
      if (rotated.status == 401 || rotated.status == 403) {
        await storage.removeSubscription(_managedId);
        _danmuOrigins.clear();
        _active = null;
        await _persist();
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
      );
    }
    return r;
  }

  Future<int> sync() => _serial(() async {
    await _load();
    if (!loggedIn) throw StateError('请先登录');
    final a = _active!;
    try {
      final p = (await _auth(
        'GET',
        '/api/v2/me/danmu-provider',
        null,
      )).checked();
      final raw = p['origin'];
      if (p['credentials'] == 'none' && raw is String) {
        _danmuOrigins[_managedId] = _origin(raw).toString();
      } else {
        _danmuOrigins.remove(_managedId);
      }
    } catch (_) {
      _danmuOrigins.clear();
    }
    final retained = storage.getSubscriptions().any((s) => s.id == _managedId);
    final r = await _auth(
      'GET',
      '/api/v2/me/subscription/config',
      null,
      etag: retained || (a['count'] == 0) ? a['etag'] as String? : null,
    );
    if (r.status == 304) {
      await _preferences();
      return (a['count'] as int?) ?? 0;
    }
    final j = r.checked();
    final sites = j['sites'];
    if (sites is! List) throw const FormatException('订阅格式无效');
    final keys = <String>{};
    for (final x in sites) {
      if (x is! Map ||
          x['key'] is! String ||
          !(x['key'] as String).startsWith('ct_') ||
          !keys.add(x['key'] as String))
        throw const FormatException('线路身份无效');
    }
    if (sites.isEmpty) {
      await storage.removeSubscription(_managedId);
    } else {
      await storage.upsertSubscriptions([
        SubscriptionEntry(
          id: _managedId,
          name: 'CloudTV · ' + username,
          format: 'CloudTV',
          group: 'CloudTV',
          rawContent: r.body,
          siteCount: sites.length,
          updatedAt: DateTime.now().millisecondsSinceEpoch,
        ),
      ]);
    }
    a['etag'] = r.etag;
    a['count'] = sites.length;
    await _persist();
    await _preferences();
    return sites.length;
  });
  Future<Map<String, dynamic>> _local() async {
    final d = await DanmuPrefs.load();
    return {
      'danmuEnabled': d.enabled,
      'danmuSize': (d.fontSize / 20).clamp(0.5, 3.0),
      'danmuOpacity': d.opacity,
      'danmuArea': d.displayArea.clamp(0.1, 1.0),
      'danmuBlockedWords': d.blockRules
          .where((w) => w.length <= 80)
          .take(100)
          .toList(),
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
        if (jsonEncode(baseline[e.key]) != jsonEncode(e.value))
          delta[e.key] = e.value;
      }
    var profile = (await _auth('POST', '/api/v2/me/settings/bootstrap', {
      'fields': local,
    })).checked();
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
          )).checked();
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
    if (f['videoEngine'] == 'mpv' || f['videoEngine'] == 'mdk')
      await storage.setWindowsPlaybackEngine(f['videoEngine'] as String);
    final d = await DanmuPrefs.load();
    await DanmuPrefs.saveDisplayPreferences(
      d.copyWith(
        enabled: f['danmuEnabled'] as bool?,
        fontSize: (f['danmuSize'] as num?)?.toDouble() == null
            ? null
            : 20 * (f['danmuSize'] as num).toDouble(),
        opacity: (f['danmuOpacity'] as num?)?.toDouble(),
        displayArea: (f['danmuArea'] as num?)?.toDouble(),
        blockRules: (f['danmuBlockedWords'] as List?)
            ?.whereType<String>()
            .toList(),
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
      try {
        await storage.removeSubscription(_managedId);
      } finally {
        _danmuOrigins.clear();
        _active = null;
        await _persist();
      }
    }
  });
  static Future<_Reply> _request(
    String base,
    String method,
    String path,
    Map<String, dynamic>? body,
    String? token, {
    String? etag,
    String? ifMatch,
  }) async {
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 8);
    try {
      final req = await client
          .openUrl(method, _origin(base).resolve(path))
          .timeout(const Duration(seconds: 10));
      req.followRedirects = false;
      if (token != null)
        req.headers.set(HttpHeaders.authorizationHeader, 'Bearer ' + token);
      if (etag != null) req.headers.set(HttpHeaders.ifNoneMatchHeader, etag);
      if (ifMatch != null) req.headers.set(HttpHeaders.ifMatchHeader, ifMatch);
      if (body != null) {
        req.headers.contentType = ContentType.json;
        req.add(utf8.encode(jsonEncode(body)));
      }
      final resp = await req.close().timeout(const Duration(seconds: 12));
      final bytes = <int>[];
      await for (final part in resp.timeout(const Duration(seconds: 12))) {
        if (bytes.length + part.length > 4 * 1024 * 1024)
          throw const FormatException('响应过大');
        bytes.addAll(part);
      }
      return _Reply(
        resp.statusCode,
        utf8.decode(bytes),
        resp.headers.value('etag'),
      );
    } finally {
      client.close(force: true);
    }
  }
}

class CloudTvPreferenceConflict implements Exception {
  const CloudTvPreferenceConflict();
}

class _Reply {
  const _Reply(this.status, this.body, this.etag);
  final int status;
  final String body;
  final String? etag;
  Map<String, dynamic> checked() {
    if (status < 200 || status >= 300)
      throw StateError('CloudTV 请求失败（$status）');
    return jsonDecode(body) as Map<String, dynamic>;
  }
}
