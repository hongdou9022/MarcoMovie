// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// ignore_for_file: depend_on_referenced_packages, invalid_use_of_visible_for_testing_member
import 'dart:async';
import 'dart:io';
import 'dart:isolate';

import 'package:flutter/foundation.dart';
import 'package:path_provider_platform_interface/path_provider_platform_interface.dart';
import 'package:path_provider_windows/path_provider_windows.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_platform_interface.dart';
import 'package:shared_preferences_platform_interface/types.dart';
import 'package:shared_preferences_windows/shared_preferences_windows.dart';

class _WindowsDataDirPathProvider extends PathProviderWindows {
  final String _root;

  _WindowsDataDirPathProvider(this._root);

  String _sub(String name) {
    final dir = Directory('$_root${Platform.pathSeparator}$name');
    if (!dir.existsSync()) {
      dir.createSync(recursive: true);
    }
    return dir.path;
  }

  @override
  Future<String?> getApplicationSupportPath() async {
    final dir = Directory(_root);
    if (!dir.existsSync()) {
      dir.createSync(recursive: true);
    }
    return dir.path;
  }

  @override
  Future<String?> getApplicationDocumentsPath() async => _sub('documents');

  @override
  Future<String?> getApplicationCachePath() async => _sub('cache');

  @override
  Future<String?> getDownloadsPath() async => _sub('downloads');
}

/// Optional Windows desktop profile directory override via `--data-dir=<path>`
/// or `MARCOMOVIE_DATA_DIR=<path>`. No-op when unset (default behavior unchanged).
void configureWindowsDataDirOverride(List<String> args) {
  if (kIsWeb ||
      !Platform.isWindows ||
      Platform.environment.containsKey('FLUTTER_TEST')) {
    return;
  }
  String raw = '';
  for (var i = 0; i < args.length; i++) {
    final a = args[i];
    if (a.startsWith('--data-dir=')) {
      raw = a.substring('--data-dir='.length).trim();
      break;
    }
    if (a == '--data-dir' && i + 1 < args.length) {
      raw = args[i + 1].trim();
      break;
    }
  }
  if (raw.isEmpty) {
    raw = (Platform.environment['MARCOMOVIE_DATA_DIR'] ?? '').trim();
  }
  if (raw.isEmpty) return;

  final dir = Directory(raw);
  if (!dir.existsSync()) {
    dir.createSync(recursive: true);
  }
  final provider = _WindowsDataDirPathProvider(dir.absolute.path);
  PathProviderPlatform.instance = provider;
  final spStore = SharedPreferencesStorePlatform.instance;
  if (spStore is SharedPreferencesWindows) {
    spStore.pathProvider = provider;
  }
}

/// Keep one owner of the Windows plugin cache. Its JSON encoding and synchronous
/// file I/O must never run on the rendering isolate, even for a single key.
class WindowsPreferencesWorker extends SharedPreferencesStorePlatform {
  WindowsPreferencesWorker(this._path);
  final Future<String?> _path;
  final _pending = <int, Completer<Object>>{};
  final _ready = Completer<SendPort>();
  final _responses = ReceivePort();
  int _serial = 0;
  bool _started = false;

  static Future<void> _serve((SendPort, String) args) async {
    final (reply, path) = args;
    final store = SharedPreferencesWindows()
      ..pathProvider = _WindowsDataDirPathProvider(path);
    final inbox = ReceivePort();
    reply.send(inbox.sendPort);
    await for (final message in inbox) {
      if (message == null) break;
      final (id, command, data) = message as (int, String, Object);
      try {
        final Object result;
        switch (command) {
          case 'get':
            result = await store.getAllWithParameters(data as GetAllParameters);
          case 'clear':
            result = await store.clearWithParameters(data as ClearParameters);
          case 'remove':
            result = await store.remove(data as String);
          default:
            final (type, key, value) = data as (String, String, Object);
            result = await store.setValue(type, key, value);
        }
        reply.send((id, result));
      } catch (error) {
        // Never send preference contents in an error.
        reply.send(
            (id, StateError('Windows preferences: ${error.runtimeType}')));
      }
    }
    inbox.close();
  }

  Future<void> _start() async {
    _responses.listen((event) {
      if (event is SendPort) {
        _ready.complete(event);
      } else if (event is (int, Object)) {
        final (id, result) = event;
        final done = _pending.remove(id);
        if (result is StateError) {
          done?.completeError(result);
        } else {
          done?.complete(result);
        }
      } else {
        _stop();
      }
    });
    try {
      final path = await _path;
      if (path == null) throw StateError('No Windows support path');
      await Isolate.spawn(_serve, (_responses.sendPort, path),
          onExit: _responses.sendPort,
          onError: _responses.sendPort,
          debugName: 'windows-preferences');
    } catch (_) {
      _stop();
    }
  }

  void _stop() {
    _responses.close();
    final error = StateError('Windows preferences worker stopped');
    if (!_ready.isCompleted) _ready.completeError(error);
    for (final done in _pending.values) {
      done.completeError(error);
    }
    _pending.clear();
    _closed = true;
  }

  bool _closed = false;
  Future<T> _call<T>(String command, Object data) async {
    if (!_started) {
      _started = true;
      unawaited(_start());
    }
    final port = await _ready.future;
    if (_closed) throw StateError('Windows preferences unavailable');
    final id = ++_serial;
    final done = _pending[id] = Completer<Object>();
    port.send((id, command, data));
    return (await done.future) as T;
  }

  @visibleForTesting
  Future<void> close() async {
    if (_started && !_closed) (await _ready.future).send(null);
  }

  @override
  Future<bool> setValue(String type, String key, Object value) =>
      _call('set', (type, key, value));
  @override
  Future<bool> remove(String key) => _call('remove', key);
  @override
  Future<bool> clear() => clearWithPrefix('flutter.');
  @override
  Future<bool> clearWithPrefix(String prefix) => clearWithParameters(
      ClearParameters(filter: PreferencesFilter(prefix: prefix)));
  @override
  Future<bool> clearWithParameters(ClearParameters parameters) =>
      _call('clear', parameters);
  @override
  Future<Map<String, Object>> getAll() => getAllWithPrefix('flutter.');
  @override
  Future<Map<String, Object>> getAllWithPrefix(String prefix) =>
      getAllWithParameters(
          GetAllParameters(filter: PreferencesFilter(prefix: prefix)));
  @override
  Future<Map<String, Object>> getAllWithParameters(
          GetAllParameters parameters) =>
      _call('get', parameters);
}

void configureWindowsPreferencesWorker() {
  if (kIsWeb ||
      !Platform.isWindows ||
      Platform.environment.containsKey('FLUTTER_TEST')) return;
  final store = SharedPreferencesStorePlatform.instance;
  if (store is SharedPreferencesWindows) {
    SharedPreferencesStorePlatform.instance = WindowsPreferencesWorker(
        store.pathProvider.getApplicationSupportPath());
  }
}
