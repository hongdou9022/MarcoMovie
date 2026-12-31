import 'dart:convert';
import 'dart:ffi';

import 'package:flutter/foundation.dart';
import 'package:package_info_plus/package_info_plus.dart';

import 'cloudtv_update_key.dart';
import 'windows_update_cng.dart';

class WindowsUpdateTarget {
  const WindowsUpdateTarget(this.build, this.os);

  final int build;
  final int os;

  // Windows CI sets ProductVersion to versionName+buildNumber from
  // edition-versions.json. Never infer a build from the display version.
  static Future<WindowsUpdateTarget> installed() async {
    if (Abi.current() != Abi.windowsX64) {
      throw UnsupportedError('仅适用于 Windows x64');
    }
    final info = await PackageInfo.fromPlatform();
    return WindowsUpdateTarget(
        int.parse(info.buildNumber), windowsUpdateOsMajor());
  }

  String get path {
    _require(build > 0 && build < 2147483647 && os > 0 && os <= 999);
    return '/api/v2/me/updates?build=$build&abi=x64&os=$os&channel=stable';
  }
}

class WindowsRelease {
  WindowsRelease._(this.repository, this.version, this.build, this.notes,
      this.expiresAt, this.size, this.checksum, this.url, this.proxies);
  final String repository;
  final String version;
  final int build;
  final String notes;
  final int expiresAt;
  final int size;
  final String checksum;
  final String url;
  final List<String> proxies;

  String get name => url.split('/').last;
  bool get expired => DateTime.now().millisecondsSinceEpoch >= expiresAt;
  bool samePackage(WindowsRelease other) =>
      url == other.url &&
      build == other.build &&
      size == other.size &&
      checksum == other.checksum;

  Iterable<Uri> get routes sync* {
    for (final prefix in proxies) {
      yield Uri.parse('$prefix$url');
    }
    yield Uri.parse(url);
  }
}

void _require(bool condition) {
  if (!condition) throw const FormatException('更新清单校验失败');
}

int _positive(dynamic value, [int max = 9007199254740991]) {
  _require(value is int && value > 0 && value <= max);
  return value as int;
}

Map _exact(dynamic value, List<String> fields) {
  _require(value is Map &&
      value.length == fields.length &&
      fields.every(value.containsKey));
  return value as Map;
}

Uint8List _binary(dynamic text) {
  _require(text is String && text.isNotEmpty && text.length <= 65536);
  final raw = base64Decode(text);
  _require(base64Encode(raw) == text);
  return raw;
}

String _repository(dynamic name) {
  _require(name is String &&
      name.length <= 140 &&
      RegExp(r'^[a-zA-Z0-9][a-zA-Z0-9-]{0,38}/[a-zA-Z0-9._-]{1,100}$')
          .hasMatch(name));
  final parts = (name as String).split('/');
  _require(!parts.first.endsWith('-') &&
      !parts.first.contains('--') &&
      parts.last != '.' &&
      parts.last != '..' &&
      !name.toLowerCase().endsWith('.git'));
  return name;
}

// Validate raw spelling first. Uri.parse would erase explicit ports and "..".
String _proxy(dynamic value) {
  const scheme = 'https://';
  _require(value is String && value.length <= 240 && value.startsWith(scheme));
  final match = RegExp(r'^([a-z0-9.-]+)((?:/[a-zA-Z0-9._~-]+)*)/$')
      .firstMatch(value.substring(scheme.length));
  _require(match != null);
  final host = match![1]!;
  final labels = host.split('.');
  const reserved = {
    'localhost',
    'local',
    'lan',
    'internal',
    'home',
    'arpa',
    'onion',
    'test',
    'invalid',
    'example',
    'localdomain',
    'intranet'
  };
  _require(host != 'github.com' &&
      host != 'raw.githubusercontent.com' &&
      host.length <= 253 &&
      labels.length > 1 &&
      RegExp(r'^[a-z]{2,63}$').hasMatch(labels.last) &&
      !reserved.contains(labels.last) &&
      labels
          .every(RegExp(r'^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$').hasMatch) &&
      !match[2]!.split('/').any((s) => s == '.' || s == '..'));
  return value;
}

class WindowsUpdateManifest {
  const WindowsUpdateManifest() : _modulus = cloudTvUpdateModulus;
  @visibleForTesting
  const WindowsUpdateManifest.forTesting(this._modulus);
  final String _modulus;

  WindowsRelease verify(Map reply, WindowsUpdateTarget target) {
    _require(reply['state'] == 'available' && reply['channel'] == 'stable');
    final envelope =
        _exact(reply['manifest'], ['schema', 'payload', 'signature']);
    _require(_positive(envelope['schema']) == 1 &&
        utf8.encode(jsonEncode(envelope)).length <= 65536);
    final data = _binary(envelope['payload']);
    _require(verifyWindowsUpdateSignature(
        data, _binary(envelope['signature']), _binary(_modulus)));
    final index = _exact(jsonDecode(utf8.decode(data)), [
      'schema',
      'repository',
      'serial',
      'issuedAt',
      'expiresAt',
      'releases'
    ]);
    final repo = _repository(index['repository']);
    _require(_positive(index['schema']) == 1 &&
        repo.toLowerCase() == _repository(reply['repository']).toLowerCase());
    _positive(index['serial']);
    final issued = _positive(index['issuedAt']);
    final expires = _positive(index['expiresAt']);
    final now = DateTime.now().millisecondsSinceEpoch;
    _require(issued <= now + 300000 &&
        expires > now &&
        expires > issued &&
        expires - issued <= const Duration(days: 366).inMilliseconds);

    final raw = reply['proxies'];
    _require(raw is List && raw.length <= 6);
    final proxies = List<String>.unmodifiable((raw as List).map(_proxy));
    _require(proxies.toSet().length == proxies.length);

    final releases = index['releases'];
    _require(releases is List && releases.length <= 8);
    final seen = <String>{};
    WindowsRelease? result;
    WindowsRelease? firstWindows;
    int? firstMinimum;
    for (final entry in releases) {
      final r = _exact(entry, [
        'platform',
        'channel',
        'versionName',
        'build',
        'minOS',
        'notes',
        'artifacts'
      ]);
      final platform = r['platform'];
      final channel = r['channel'];
      final version = r['versionName'];
      final build = _positive(r['build'], 2147483646);
      final min = _positive(r['minOS'], 999);
      final notes = r['notes'];
      _require((channel == 'stable' || channel == 'preview') &&
          seen.add('$platform:$channel'));
      _require(version is String &&
          version.length <= 48 &&
          RegExp(r'^[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?$')
              .hasMatch(version) &&
          (channel != 'stable' || !version.contains('-')));
      _require(notes is String &&
          notes.length <= 2000 &&
          !RegExp(r'[\uD800-\uDFFF]', unicode: true).hasMatch(notes));
      final assets = r['artifacts'];
      _require(assets is Map && assets.isNotEmpty);
      final abis = switch (platform) {
        'windows' => const ['x64'],
        'android-mobile' || 'android-tv' => const ['arm64-v8a', 'armeabi-v7a'],
        'ios' => const ['arm64'],
        _ => const <String>[],
      };
      final root = 'https://github.com/$repo/releases';
      final tag = 'cloudtv-$platform-v$version';
      for (final abi in assets.keys) {
        _require(abis.contains(abi));
        if (platform == 'ios') {
          final url = _exact(assets[abi], ['url'])['url'];
          _require(url is String &&
              url.length <= 512 &&
              (url == '$root/tag/$tag' ||
                  url.startsWith('https://') &&
                      RegExp(r'^(?:testflight\.apple\.com/join/[a-zA-Z0-9]+|apps\.apple\.com/(?:[A-Za-z]{2}/)?app/(?:[a-zA-Z0-9_-]+/)?id[0-9]+)$')
                          .hasMatch(url.substring('https://'.length))));
          continue;
        }
        final asset = _exact(assets[abi], ['url', 'size', 'sha256']);
        final size = _positive(
            asset['size'], platform == 'windows' ? 2147483647 : 134217728);
        final hash = asset['sha256'];
        final ext = platform == 'windows' ? 'zip' : 'apk';
        final url =
            '$root/download/$tag/MarcoMovie-$version-$platform-$abi.$ext';
        _require(asset['url'] == url &&
            hash is String &&
            RegExp(r'^[a-f0-9]{64}$').hasMatch(hash));
        if (platform != 'windows') continue;
        final candidate = WindowsRelease._(
            repo, version, build, notes, expires, size, hash, url, proxies);
        // A preview may be promoted to stable, never swapped under the same
        // numeric build or release tag.
        if (firstWindows != null &&
            (firstWindows.build == build || firstWindows.version == version)) {
          _require(firstWindows.samePackage(candidate) && firstMinimum == min);
        }
        firstWindows = candidate;
        firstMinimum = min;
        if (channel == 'stable') {
          _require(build > target.build && min <= target.os);
          result = candidate;
        }
      }
    }
    _require(result != null);
    return result!;
  }
}
