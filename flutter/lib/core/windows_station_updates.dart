import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';

import 'app_update.dart';
import 'cloudtv_windows.dart';
import 'storage_service.dart';
import 'windows_catalog.dart';
import 'windows_update_manifest.dart';

typedef WindowsUpdateResult = ({String message, WindowsRelease? release});

/// One session per bound catalog. A new login, even to the same website,
/// creates a new catalog. A finished check never transfers to another one.
class WindowsStationUpdates {
  WindowsStationUpdates._(this._storage, this._account, this._cloud,
      this._manifest, this._installed)
      : _epoch = _storage.windowsAccountChanged.value {
    _storage.windowsAccountChanged.addListener(_invalidate);
  }

  void _invalidate() {
    _storage.windowsAccountChanged.removeListener(_invalidate);
    _generation++;
    reminder.value = null;
  }

  final StorageService _storage;
  final WindowsCatalog _account;
  final int _epoch;
  final CloudTvWindows _cloud;
  final WindowsUpdateManifest _manifest;
  final Future<WindowsUpdateTarget> Function() _installed;
  final reminder = ValueNotifier<WindowsRelease?>(null);
  static final _sessions = Expando<WindowsStationUpdates>();

  static WindowsStationUpdates? of(StorageService storage) {
    final account = storage.windowsCatalog;
    if (account == null) return null;
    final old = _sessions[account];
    if (old != null && old.active) return old;
    return _sessions[account] = WindowsStationUpdates._(storage, account,
        CloudTvWindows(storage), const WindowsUpdateManifest(), () async {
      final target = await WindowsUpdateTarget.installed();
      if (!(await WindowsInstallDetector.detect()).isPortable) {
        throw UnsupportedError('仅支持 Windows x64 便携版');
      }
      return target;
    });
  }

  @visibleForTesting
  static WindowsStationUpdates bindForTesting(
      CloudTvWindows cloud,
      WindowsUpdateManifest manifest,
      Future<WindowsUpdateTarget> Function() installed) {
    final account = cloud.catalog!;
    return _sessions[account] = WindowsStationUpdates._(
        cloud.storage, account, cloud, manifest, installed);
  }

  bool get active =>
      _storage.windowsCatalog == _account &&
      _epoch == _storage.windowsAccountChanged.value;
  WindowsUpdateTarget? _target;
  int? get build => _target?.build;
  int _generation = 0;
  DateTime? _nextCheck;
  Future<WindowsUpdateResult>? _checking;

  String _scope(WindowsRelease release) => sha256
      .convert(utf8.encode(
          '${_account.owner}\n${release.repository.toLowerCase()}\nstable'))
      .toString();

  void later() {
    _generation++;
    reminder.value = null;
    _nextCheck = DateTime.now().add(const Duration(hours: 6));
  }

  Future<bool> skip(WindowsRelease release) async {
    if (!active) return false;
    later();
    try {
      return await _storage.skipWindowsUpdate(_scope(release), release.build);
    } catch (_) {
      return false;
    }
  }

  Future<void> automatic() async {
    if (!active || _nextCheck?.isAfter(DateTime.now()) == true) return;
    final ticket = ++_generation;
    _nextCheck = DateTime.now().add(const Duration(minutes: 1));
    final result = await _request();
    if (!active || _generation != ticket) return;
    final release = result.release;
    reminder.value = release != null &&
            !release.expired &&
            !_storage.windowsUpdateSkipped(_scope(release), release.build)
        ? release
        : null;
    if (release != null) {
      _nextCheck = DateTime.now().add(const Duration(hours: 6));
    }
  }

  Future<WindowsUpdateResult> manual() {
    later();
    return _request();
  }

  Future<WindowsUpdateResult> _request() =>
      _checking ??= _check().whenComplete(() => _checking = null);

  Future<WindowsUpdateResult> _check() async {
    const changed = (message: '账号已切换，请重新检查', release: null);
    try {
      if (!active) return changed;
      final target = _target ??= await _installed();
      if (!active) return changed;
      final response = await _cloud.checkUpdates(_account, target);
      if (!active) return changed;
      if (response.status == 404) {
        return (message: '当前网站不支持客户端更新', release: null);
      }
      final data = response.checked();
      if (data['state'] == 'available') {
        final release = _manifest.verify(data, target);
        return (
          message: '可更新到 v${release.version}（构建 ${release.build}）',
          release: release
        );
      }
      final message = switch (data['state']) {
        'disabled' => '网站已关闭客户端更新',
        'empty' => '网站尚未发布 Windows 正式版',
        'current' => '当前已是最新版本',
        'incompatible' => '新版本与当前系统或架构不兼容',
        'unavailable' => '网站暂时没有可用的更新清单',
        _ => '无法识别网站的更新信息',
      };
      return (message: message, release: null);
    } on UnsupportedError {
      return (message: '仅支持 Windows x64 便携版', release: null);
    } on FormatException {
      return (message: '更新信息校验失败，已停止更新', release: null);
    } on CloudFailure catch (error) {
      final message = switch (error.status) {
        401 || 403 => '请重新登录并确认大会员设备授权',
        429 => '检查过于频繁，请稍后重试',
        _ => '暂时无法连接网站，请稍后重试',
      };
      return (message: message, release: null);
    } catch (_) {
      return (message: '无法读取版本或连接网站，请稍后重试', release: null);
    }
  }
}
