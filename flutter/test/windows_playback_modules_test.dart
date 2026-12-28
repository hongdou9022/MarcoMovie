// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/mdk_platform_player.dart';
import 'package:marco_movie/core/windows_video_quality.dart';
import 'package:marco_movie/core/windows_modules.dart';
import 'package:marco_movie/core/windows_video_output.dart';
import 'package:marco_movie/ui/player_screen.dart';
import 'package:marco_movie/ui/windows/windows_module_panel.dart';
import 'package:marco_movie/ui/windows_appearance.dart';

import 'test_storage_helper.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('automatic VOD favors MDK and retains MPV preferences', () async {
    final storage = await initTestStorage();
    expect(storage.windowsVodEngine, WindowsPlaybackEngine.mdk);
    await storage.setWindowsPlaybackEngine('mpv');
    expect(storage.windowsVodEngine, WindowsPlaybackEngine.mpv);
    await storage.setWindowsPlaybackEngine('auto');
    expect(storage.windowsVodEngine, WindowsPlaybackEngine.mdk);
    final custom = await initTestStorage(initialPrefs: {
      WindowsVideoQualityController.prefKeyQualityPreset: 'cinemaUltra',
    });
    expect(custom.windowsVodEngine, WindowsPlaybackEngine.mpv);
    await custom.setWindowsPlaybackEngine('mdk');
    expect(custom.windowsVodEngine, WindowsPlaybackEngine.mdk);
  });
  test('UHD texture uses physical pixels, fit and source bounds', () {
    Size? target(Size size, double dpi, BoxFit fit) =>
        windowsTextureSize(3840, 2160, size, dpi, fit);
    expect(target(const Size(1280, 800), 1, BoxFit.contain),
        const Size(1280, 720));
    expect(target(const Size(1280, 720), 1.5, BoxFit.contain),
        const Size(1920, 1080));
    expect(
        target(const Size(900, 1080), 1, BoxFit.cover), const Size(1920, 1080));
    expect(target(const Size(1920, 1080), 2, BoxFit.contain), isNull);
    expect(target(const Size(5120, 2880), 1, BoxFit.contain), isNull);
    expect(target(Size.zero, 1, BoxFit.contain), isNull);
    expect(
        windowsTextureSize(2160, 3840, const Size(540, 960), 1, BoxFit.contain),
        const Size(540, 960));
    expect(
        windowsTextureSize(1920, 1080, const Size(800, 450), 1, BoxFit.contain),
        isNull);
  });

  test('prepare once near the effective end, never on startup or live', () {
    bool prepare(int pos, int length, [int outro = 0]) =>
        windowsShouldPrepareEpisode(
            Duration(seconds: pos), Duration(seconds: length), outro);
    expect(prepare(15, 0), isFalse);
    expect(prepare(4, 10), isFalse);
    expect(prepare(5, 10), isTrue);
    expect(prepare(64, 100), isFalse);
    expect(prepare(65, 100), isTrue);
    expect(prepare(44, 100, 20), isFalse);
    expect(prepare(45, 100, 20), isTrue);
    expect(prepare(45, 100, 90), isFalse);
  });

  test('seamless playback is independently configurable', () async {
    final storage = await initTestStorage();
    expect(storage.windowsSeamlessEpisodes, isTrue);
    await storage.setWindowsSeamlessEpisodes(false);
    expect(storage.windowsSeamlessEpisodes, isFalse);
  });

  CmsSite source(String api) =>
      CmsSite(key: api, name: '测试片源', type: 3, api: api);
  test('module suggestions exclude built-in sources and ordinary APIs', () {
    expect(windowsModuleFor(source('https://example.invalid/a.py?q=1')),
        WindowsModule.python);
    expect(
        windowsModuleFor(source('csp_LocalScript.py')), WindowsModule.python);
    expect(windowsModuleFor(source('catpaw://site/api/movies')),
        WindowsModule.node);
    expect(windowsModuleFor(source('catpaw://site/api/drpy')), isNull);
    expect(windowsModuleFor(source('https://example.invalid/list')), isNull);
    expect(windowsModuleFor(source('csp_LocalRule.js')), isNull);
  });

  test('a bad archive never replaces a working runtime or enables it',
      () async {
    final app = await Directory.systemTemp.createTemp('windows-modules-');
    addTearDown(() => app.delete(recursive: true));
    final store =
        WindowsModules(root: Directory('${app.path}/modules'), app: app);
    const node = WindowsModule.node;
    final bundled =
        await File('${app.path}/data/node/node.exe').create(recursive: true);
    expect(File(store.executable(node)!).absolute.path, bundled.absolute.path);
    await store.setEnabled(node, false);
    expect(store.executable(node), isNull);
    await expectLater(
        store.install(node,
            fetch: (_, __) async => Uint8List.fromList([1, 2, 3])),
        throwsFormatException);
    expect(store.busy, isNull);
    expect(store.enabled(node), isFalse);
    expect(store.root.listSync().whereType<Directory>(), isEmpty);
    await store.setEnabled(node, true);
    final path = store.directory(node).path;
    await File('$path/.verified').create(recursive: true);
    await File('$path/node.exe').create();
    expect(store.executable(node), isNot(bundled.absolute.path));
    await store.uninstall(node);
    expect(store.executable(node), bundled.absolute.path);
    expect(bundled.existsSync(), isTrue);
  });

  test('module rename retries transient locks only', () async {
    var attempts = 0;
    final result = await WindowsModules.retryFileOperation(() async {
      if (++attempts < 3) {
        throw FileSystemException(
            'locked', '', OSError('sharing', attempts == 1 ? 5 : 32));
      }
      return true;
    });
    expect(result, isTrue);
    expect(attempts, 3);
    await expectLater(WindowsModules.retryFileOperation<void>(() async {
      attempts++;
      throw const FileSystemException(
          'disk full', '', OSError('disk full', 112));
    }), throwsA(isA<FileSystemException>()));
    expect(attempts, 4);
  });

  test('module fallback stays on HTTPS and rejects unverified mirror bytes',
      () async {
    final app = await Directory.systemTemp.createTemp('module-fallback-');
    addTearDown(() => app.delete(recursive: true));
    final store =
        WindowsModules(root: Directory('${app.path}/modules'), app: app);
    for (final m in WindowsModule.values) {
      for (final pin in m.artifacts) {
        final urls = WindowsModules.downloadUrls(pin);
        expect(urls, hasLength(2));
        expect(urls.first.host, pin.host);
        expect(urls.last.host, isNot(pin.host));
        expect(
            urls.every((u) =>
                u.scheme == 'https' &&
                u.pathSegments.last == pin.path.split('/').last),
            isTrue);
      }
    }
    final hosts = <String>[];
    await expectLater(
        store.install(WindowsModule.python, download: (uri, _) async {
          hosts.add(uri.host);
          if (hosts.length == 1) throw const SocketException('offline');
          return Uint8List.fromList([1, 2, 3]);
        }),
        throwsFormatException);
    expect(hosts, ['www.python.org', 'cdn.npmmirror.com']);
    expect(store.message, contains('SHA-256'));
    expect(store.downloaded(WindowsModule.python), isFalse);
    expect(store.root.listSync(), isEmpty);
  });

  testWidgets('module manager shows the sources using each runtime',
      (tester) async {
    final appearance = WindowsAppearance(Directory.systemTemp);
    await tester.pumpWidget(MaterialApp(
        home: WindowsAppearanceScope(
            controller: appearance,
            child: Scaffold(
                body: SingleChildScrollView(
                    child: WindowsModulePanel(
                        sites: [source('csp_LocalScript.py')],
                        onChanged: () {}))))));
    expect(find.textContaining('1 个片源使用 · 测试片源'), findsOneWidget);
    expect(find.textContaining('QuickJS'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
