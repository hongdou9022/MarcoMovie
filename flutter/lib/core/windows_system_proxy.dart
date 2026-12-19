// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:ffi' as ffi;
import 'dart:io';

import 'package:flutter/foundation.dart';

/// Snapshot of Windows Internet Settings (WinINet) system proxy configuration.
@immutable
class WindowsSystemProxyConfig {
  final bool enabled;
  final String server;
  final String overrideList;

  const WindowsSystemProxyConfig({
    required this.enabled,
    required this.server,
    this.overrideList = '',
  });

  static const WindowsSystemProxyConfig disabled = WindowsSystemProxyConfig(
    enabled: false,
    server: '',
    overrideList: '',
  );
}

typedef _GetProcessHeapNative = ffi.Pointer<ffi.Void> Function();
typedef _GetProcessHeapDart = ffi.Pointer<ffi.Void> Function();

typedef _HeapAllocNative = ffi.Pointer<ffi.Void> Function(
  ffi.Pointer<ffi.Void> hHeap,
  ffi.Uint32 dwFlags,
  ffi.IntPtr dwBytes,
);
typedef _HeapAllocDart = ffi.Pointer<ffi.Void> Function(
  ffi.Pointer<ffi.Void> hHeap,
  int dwFlags,
  int dwBytes,
);

typedef _HeapFreeNative = ffi.Int32 Function(
  ffi.Pointer<ffi.Void> hHeap,
  ffi.Uint32 dwFlags,
  ffi.Pointer<ffi.Void> lpMem,
);
typedef _HeapFreeDart = int Function(
  ffi.Pointer<ffi.Void> hHeap,
  int dwFlags,
  ffi.Pointer<ffi.Void> lpMem,
);

typedef _RegOpenKeyExWNative = ffi.Int32 Function(
  ffi.IntPtr hKey,
  ffi.Pointer<ffi.Uint16> lpSubKey,
  ffi.Uint32 ulOptions,
  ffi.Uint32 samDesired,
  ffi.Pointer<ffi.IntPtr> phkResult,
);
typedef _RegOpenKeyExWDart = int Function(
  int hKey,
  ffi.Pointer<ffi.Uint16> lpSubKey,
  int ulOptions,
  int samDesired,
  ffi.Pointer<ffi.IntPtr> phkResult,
);

typedef _RegQueryValueExWNative = ffi.Int32 Function(
  ffi.IntPtr hKey,
  ffi.Pointer<ffi.Uint16> lpValueName,
  ffi.Pointer<ffi.Uint32> lpReserved,
  ffi.Pointer<ffi.Uint32> lpType,
  ffi.Pointer<ffi.Uint8> lpData,
  ffi.Pointer<ffi.Uint32> lpcbData,
);
typedef _RegQueryValueExWDart = int Function(
  int hKey,
  ffi.Pointer<ffi.Uint16> lpValueName,
  ffi.Pointer<ffi.Uint32> lpReserved,
  ffi.Pointer<ffi.Uint32> lpType,
  ffi.Pointer<ffi.Uint8> lpData,
  ffi.Pointer<ffi.Uint32> lpcbData,
);

typedef _RegCloseKeyNative = ffi.Int32 Function(ffi.IntPtr hKey);
typedef _RegCloseKeyDart = int Function(int hKey);

/// Synchronous, zero-subprocess Windows system proxy resolver for Dart
/// [HttpClient.findProxy].
///
/// Dart's built-in [HttpClient.findProxyFromEnvironment] only checks
/// `HTTP_PROXY` / `HTTPS_PROXY` environment variables and ignores the Windows
/// System Proxy (`HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings`)
/// configured by Clash, v2rayN, Mihomo, Shadowsocks, and system VPN tools.
class WindowsSystemProxy {
  static const Duration _cacheTtl = Duration(seconds: 3);
  static const int _hkeyCurrentUser = 0x80000001;
  static const int _keyRead = 0x20019;
  static const int _regSz = 1;
  static const int _regExpandSz = 2;
  static const int _regDword = 4;
  static const int _heapZeroMemory = 0x00000008;

  static WindowsSystemProxyConfig? _cachedConfig;
  static DateTime? _cachedAt;
  static bool _nativeLoadFailed = false;
  static _Win32RegistryBindings? _bindings;

  @visibleForTesting
  static WindowsSystemProxyConfig? Function()? debugConfigReader;

  @visibleForTesting
  static Map<String, String>? debugEnvironmentOverride;

  @visibleForTesting
  static void resetForTesting() {
    _cachedConfig = null;
    _cachedAt = null;
    debugConfigReader = null;
    debugEnvironmentOverride = null;
  }

  /// Drops the short-lived registry cache so proxy toggles apply immediately.
  static void invalidateCache() {
    _cachedConfig = null;
    _cachedAt = null;
  }

  /// Returns `PROXY host:port` when an active HTTP/HTTPS proxy applies to [uri]
  /// (env vars take precedence, then Windows Registry System Proxy), or
  /// `DIRECT` otherwise.
  static String findProxy(Uri uri) =>
      resolveProxyDirective(uri, appendDirectFallback: false);

  /// Same as [findProxy], but returns `PROXY host:port; DIRECT` so raw
  /// [HttpClient] callers without [ResilientHttpClient] automatically fall back
  /// to direct sockets if a local proxy port is closed.
  static String findProxyWithDirectFallback(Uri uri) =>
      resolveProxyDirective(uri, appendDirectFallback: true);

  /// Returns `true` when [uri] currently resolves through a configured HTTP
  /// proxy (environment or Windows system proxy).
  static bool hasActiveProxyFor(Uri uri) => findProxy(uri) != 'DIRECT';

  static String resolveProxyDirective(
    Uri uri, {
    required bool appendDirectFallback,
  }) {
    if (_shouldAlwaysBypassHost(uri.host)) {
      return 'DIRECT';
    }
    final envRule = HttpClient.findProxyFromEnvironment(
      uri,
      environment: debugEnvironmentOverride,
    );
    if (envRule.isNotEmpty && envRule.trim().toUpperCase() != 'DIRECT') {
      if (appendDirectFallback && !envRule.toUpperCase().contains('DIRECT')) {
        return '$envRule; DIRECT';
      }
      return envRule;
    }

    final cfg = _readEffectiveConfig();
    if (cfg == null || !cfg.enabled || cfg.server.trim().isEmpty) {
      return 'DIRECT';
    }
    if (shouldBypassProxy(uri.host, cfg.overrideList)) {
      return 'DIRECT';
    }
    final proxyHostPort = selectProxyHostPort(cfg.server, uri.scheme);
    if (proxyHostPort == null || proxyHostPort.isEmpty) {
      return 'DIRECT';
    }
    return appendDirectFallback
        ? 'PROXY $proxyHostPort; DIRECT'
        : 'PROXY $proxyHostPort';
  }

  static bool _shouldAlwaysBypassHost(String rawHost) {
    final host = _stripBrackets(rawHost.trim().toLowerCase());
    if (host.isEmpty) return true;
    if (host == 'localhost' ||
        host.endsWith('.localhost') ||
        host.endsWith('.local') ||
        host.endsWith('.lan')) {
      return true;
    }
    final ip = InternetAddress.tryParse(host);
    if (ip == null) return false;
    if (ip.isLoopback || ip.isLinkLocal) return true;
    if (ip.type == InternetAddressType.IPv4) {
      final b = ip.rawAddress;
      if (b.length == 4) {
        if (b[0] == 10) return true;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
        if (b[0] == 192 && b[1] == 168) return true;
        if (b[0] == 169 && b[1] == 254) return true;
        if (b[0] == 127) return true;
      }
    }
    return false;
  }

  static String _stripBrackets(String host) {
    if (host.startsWith('[') && host.endsWith(']') && host.length > 2) {
      return host.substring(1, host.length - 1);
    }
    return host;
  }

  /// Parses Windows `ProxyServer` value:
  /// - Single endpoint: `127.0.0.1:7890` or `http://127.0.0.1:7890`
  /// - Scheme map: `http=127.0.0.1:7890;https=127.0.0.1:7890;socks=127.0.0.1:7891`
  ///
  /// Dart's [HttpClient] supports HTTP/HTTPS CONNECT proxies (`PROXY host:port`)
  /// and does not speak SOCKS5, so pure `socks=` entries are ignored.
  static String? selectProxyHostPort(String rawServer, String targetScheme) {
    final trimmed = rawServer.trim();
    if (trimmed.isEmpty) return null;
    final scheme = targetScheme.trim().toLowerCase();

    if (!trimmed.contains('=')) {
      return _normalizeHostPort(trimmed);
    }

    final map = <String, String>{};
    for (final segment in trimmed.split(';')) {
      final part = segment.trim();
      if (part.isEmpty) continue;
      final eq = part.indexOf('=');
      if (eq <= 0) continue;
      final proto = part.substring(0, eq).trim().toLowerCase();
      final endpoint = _normalizeHostPort(part.substring(eq + 1).trim());
      if (endpoint != null && endpoint.isNotEmpty) {
        map[proto] = endpoint;
      }
    }
    if (scheme == 'https') {
      return map['https'] ?? map['http'];
    }
    if (scheme == 'http') {
      return map['http'] ?? map['https'];
    }
    return map['https'] ?? map['http'];
  }

  static String? _normalizeHostPort(String raw) {
    var value = raw.trim();
    if (value.isEmpty) return null;
    // Reject proxy-directive delimiters, userinfo, backslashes, or control chars.
    if (RegExp(r'[\s;,@\\\r\n\x00-\x1f]').hasMatch(value)) return null;
    if (RegExp(r'^socks5?h?://', caseSensitive: false).hasMatch(value)) {
      return null;
    }
    if (RegExp(r'^https?://', caseSensitive: false).hasMatch(value)) {
      final parsed = Uri.tryParse(value);
      if (parsed == null ||
          parsed.host.isEmpty ||
          parsed.userInfo.isNotEmpty ||
          parsed.hasQuery ||
          parsed.hasFragment ||
          (parsed.path.isNotEmpty && parsed.path != '/')) {
        return null;
      }
      final port = parsed.hasPort
          ? parsed.port
          : (parsed.isScheme('https') ? 443 : 80);
      if (port <= 0 || port > 65535) return null;
      if (!RegExp(r'^[a-zA-Z0-9._:\-]+$').hasMatch(parsed.host)) return null;
      final host = parsed.host.contains(':') ? '[${parsed.host}]' : parsed.host;
      return '$host:$port';
    }
    if (value.contains('/')) return null;
    final parsed = Uri.tryParse('http://$value');
    if (parsed == null ||
        parsed.host.isEmpty ||
        parsed.userInfo.isNotEmpty ||
        !parsed.hasPort) {
      return null;
    }
    if (parsed.port <= 0 || parsed.port > 65535) return null;
    if (!RegExp(r'^[a-zA-Z0-9._:\-]+$').hasMatch(parsed.host)) return null;
    final host = parsed.host.contains(':') ? '[${parsed.host}]' : parsed.host;
    return '$host:${parsed.port}';
  }

  /// Evaluates Windows `ProxyOverride` rules (`localhost;127.*;*.cn;<local>`).
  static bool shouldBypassProxy(String rawHost, String rawOverrideList) {
    final host = _stripBrackets(rawHost.trim().toLowerCase());
    if (host.isEmpty) return true;
    final trimmed = rawOverrideList.trim();
    if (trimmed.isEmpty) return false;
    for (final rawRule in trimmed.split(RegExp(r'[;,\s]+'))) {
      var rule = rawRule.trim().toLowerCase();
      if (rule.isEmpty) continue;
      if (rule == '<local>') {
        if (!host.contains('.')) return true;
        continue;
      }
      if (rule.startsWith('http://')) rule = rule.substring(7);
      if (rule.startsWith('https://')) rule = rule.substring(8);
      final colonIdx = rule.lastIndexOf(':');
      if (colonIdx > 0 && !rule.contains(']')) {
        final maybePort = rule.substring(colonIdx + 1);
        if (RegExp(r'^\d+$').hasMatch(maybePort)) {
          rule = rule.substring(0, colonIdx);
        }
      }
      if (rule == host) return true;
      if (rule.startsWith('*.') && host.endsWith(rule.substring(1))) {
        return true;
      }
      if (rule.contains('*') || rule.contains('?')) {
        final escaped = RegExp.escape(rule)
            .replaceAll(r'\*', '.*')
            .replaceAll(r'\?', '.');
        if (RegExp('^$escaped\$', caseSensitive: false).hasMatch(host)) {
          return true;
        }
      }
    }
    return false;
  }

  static WindowsSystemProxyConfig? _readEffectiveConfig() {
    if (debugConfigReader != null) {
      return debugConfigReader!();
    }
    if (kIsWeb ||
        !Platform.isWindows ||
        Platform.environment.containsKey('FLUTTER_TEST')) {
      return null;
    }
    final now = DateTime.now();
    if (_cachedAt != null && now.difference(_cachedAt!) < _cacheTtl) {
      return _cachedConfig;
    }
    final fresh = _readRegistryConfig();
    _cachedConfig = fresh;
    _cachedAt = now;
    return fresh;
  }

  static WindowsSystemProxyConfig _readRegistryConfig() {
    if (_nativeLoadFailed) return WindowsSystemProxyConfig.disabled;
    try {
      final b = _bindings ??= _Win32RegistryBindings.load();
      return b.readInternetSettingsProxy();
    } catch (_) {
      _nativeLoadFailed = true;
      return WindowsSystemProxyConfig.disabled;
    }
  }
}

class _Win32RegistryBindings {
  final _GetProcessHeapDart getProcessHeap;
  final _HeapAllocDart heapAlloc;
  final _HeapFreeDart heapFree;
  final _RegOpenKeyExWDart regOpenKeyExW;
  final _RegQueryValueExWDart regQueryValueExW;
  final _RegCloseKeyDart regCloseKey;

  _Win32RegistryBindings._({
    required this.getProcessHeap,
    required this.heapAlloc,
    required this.heapFree,
    required this.regOpenKeyExW,
    required this.regQueryValueExW,
    required this.regCloseKey,
  });

  factory _Win32RegistryBindings.load() {
    final kernel32 = ffi.DynamicLibrary.open('kernel32.dll');
    final advapi32 = ffi.DynamicLibrary.open('advapi32.dll');
    return _Win32RegistryBindings._(
      getProcessHeap: kernel32.lookupFunction<_GetProcessHeapNative,
          _GetProcessHeapDart>('GetProcessHeap'),
      heapAlloc:
          kernel32.lookupFunction<_HeapAllocNative, _HeapAllocDart>('HeapAlloc'),
      heapFree:
          kernel32.lookupFunction<_HeapFreeNative, _HeapFreeDart>('HeapFree'),
      regOpenKeyExW: advapi32.lookupFunction<_RegOpenKeyExWNative,
          _RegOpenKeyExWDart>('RegOpenKeyExW'),
      regQueryValueExW: advapi32.lookupFunction<_RegQueryValueExWNative,
          _RegQueryValueExWDart>('RegQueryValueExW'),
      regCloseKey: advapi32
          .lookupFunction<_RegCloseKeyNative, _RegCloseKeyDart>('RegCloseKey'),
    );
  }

  ffi.Pointer<ffi.Void> _alloc(ffi.Pointer<ffi.Void> heap, int bytes) {
    final ptr = heapAlloc(heap, WindowsSystemProxy._heapZeroMemory, bytes);
    if (ptr == ffi.nullptr) {
      throw StateError('HeapAlloc failed');
    }
    return ptr;
  }

  ffi.Pointer<ffi.Uint16> _allocUtf16(
    ffi.Pointer<ffi.Void> heap,
    String text,
  ) {
    final units = text.codeUnits;
    final ptr = _alloc(heap, (units.length + 1) * 2).cast<ffi.Uint16>();
    final view = ptr.asTypedList(units.length + 1);
    for (var i = 0; i < units.length; i++) {
      view[i] = units[i];
    }
    view[units.length] = 0;
    return ptr;
  }

  int? _readDword(
    ffi.Pointer<ffi.Void> heap,
    int hKey,
    String valueName,
  ) {
    final namePtr = _allocUtf16(heap, valueName);
    final typePtr = _alloc(heap, 4).cast<ffi.Uint32>();
    final sizePtr = _alloc(heap, 4).cast<ffi.Uint32>();
    final dataPtr = _alloc(heap, 4).cast<ffi.Uint8>();
    try {
      sizePtr.value = 4;
      final rc = regQueryValueExW(
        hKey,
        namePtr,
        ffi.nullptr,
        typePtr,
        dataPtr,
        sizePtr,
      );
      if (rc != 0 || typePtr.value != WindowsSystemProxy._regDword) {
        return null;
      }
      return dataPtr.cast<ffi.Uint32>().value;
    } finally {
      heapFree(heap, 0, namePtr.cast());
      heapFree(heap, 0, typePtr.cast());
      heapFree(heap, 0, sizePtr.cast());
      heapFree(heap, 0, dataPtr.cast());
    }
  }

  String _readString(
    ffi.Pointer<ffi.Void> heap,
    int hKey,
    String valueName,
  ) {
    final namePtr = _allocUtf16(heap, valueName);
    final typePtr = _alloc(heap, 4).cast<ffi.Uint32>();
    final sizePtr = _alloc(heap, 4).cast<ffi.Uint32>();
    ffi.Pointer<ffi.Uint8> dataPtr = ffi.nullptr;
    try {
      var rc = regQueryValueExW(
        hKey,
        namePtr,
        ffi.nullptr,
        typePtr,
        ffi.nullptr,
        sizePtr,
      );
      final byteLen = sizePtr.value;
      if (rc != 0 ||
          byteLen <= 0 ||
          byteLen > 32768 ||
          (typePtr.value != WindowsSystemProxy._regSz &&
              typePtr.value != WindowsSystemProxy._regExpandSz)) {
        return '';
      }
      dataPtr = _alloc(heap, byteLen + 2).cast<ffi.Uint8>();
      sizePtr.value = byteLen;
      rc = regQueryValueExW(
        hKey,
        namePtr,
        ffi.nullptr,
        typePtr,
        dataPtr,
        sizePtr,
      );
      if (rc != 0) return '';
      final effectiveBytes = sizePtr.value.clamp(0, byteLen);
      final u16Count = effectiveBytes ~/ 2;
      if (u16Count <= 0) return '';
      final units = dataPtr.cast<ffi.Uint16>().asTypedList(u16Count);
      var end = units.length;
      while (end > 0 && units[end - 1] == 0) {
        end--;
      }
      return String.fromCharCodes(units.sublist(0, end)).trim();
    } finally {
      heapFree(heap, 0, namePtr.cast());
      heapFree(heap, 0, typePtr.cast());
      heapFree(heap, 0, sizePtr.cast());
      if (dataPtr != ffi.nullptr) {
        heapFree(heap, 0, dataPtr.cast());
      }
    }
  }

  WindowsSystemProxyConfig readInternetSettingsProxy() {
    final heap = getProcessHeap();
    if (heap == ffi.nullptr) return WindowsSystemProxyConfig.disabled;
    final subKeyPtr = _allocUtf16(
      heap,
      r'Software\Microsoft\Windows\CurrentVersion\Internet Settings',
    );
    final hKeyOut = _alloc(heap, ffi.sizeOf<ffi.IntPtr>()).cast<ffi.IntPtr>();
    var opened = false;
    try {
      final rc = regOpenKeyExW(
        WindowsSystemProxy._hkeyCurrentUser,
        subKeyPtr,
        0,
        WindowsSystemProxy._keyRead,
        hKeyOut,
      );
      if (rc != 0) return WindowsSystemProxyConfig.disabled;
      opened = true;
      final hKey = hKeyOut.value;
      final enabled = (_readDword(heap, hKey, 'ProxyEnable') ?? 0) != 0;
      if (!enabled) return WindowsSystemProxyConfig.disabled;
      final server = _readString(heap, hKey, 'ProxyServer');
      final overrideList = _readString(heap, hKey, 'ProxyOverride');
      return WindowsSystemProxyConfig(
        enabled: server.isNotEmpty,
        server: server,
        overrideList: overrideList,
      );
    } finally {
      if (opened) {
        regCloseKey(hKeyOut.value);
      }
      heapFree(heap, 0, subKeyPtr.cast());
      heapFree(heap, 0, hKeyOut.cast());
    }
  }
}
