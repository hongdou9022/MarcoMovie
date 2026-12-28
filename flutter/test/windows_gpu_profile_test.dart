// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:io';
import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/windows_modules.dart';
import 'package:marco_movie/core/windows_gpu_profile.dart';
import 'package:marco_movie/core/windows_video_output.dart';
import 'package:marco_movie/core/windows_video_quality.dart';

import 'package:marco_movie/core/anime4k_controller.dart';
import 'package:marco_movie/core/mdk_platform_player.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'test_storage_helper.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('locked settings do not force MPV or overwrite saved choices', () async {
    final storage = await initTestStorage(initialPrefs: {
      WindowsVideoQualityController.prefKeyQualityPreset: 'cinemaUltra',
      Anime4kController.prefKeyPreset: 'quality',
    });
    final quality =
        WindowsVideoQualityController(platformOverride: TargetPlatform.windows);
    final anime = Anime4kController(platformOverride: TargetPlatform.windows);
    addTearDown(() {
      WindowsGpuProfile.current.value = null;
      quality.dispose();
      anime.dispose();
    });
    WindowsGpuProfile.current.value =
        WindowsGpuProfile.parse('11|1|256|15700|1|UMA');
    expect(storage.windowsVodEngine, WindowsPlaybackEngine.mdk);
    await quality.loadSaved();
    expect(quality.qualityPreset, WindowsQualityPreset.balancedHq);
    expect(await anime.loadSavedPreset(), Anime4kPreset.off);
    final prefs = await SharedPreferences.getInstance();
    expect(prefs.getString(Anime4kController.prefKeyPreset), 'quality');
    expect(prefs.getString(WindowsVideoQualityController.prefKeyQualityPreset),
        'cinemaUltra');
    WindowsGpuProfile.current.value =
        WindowsGpuProfile.parse('11|0|8192|15700|1|Discrete');
    expect(storage.windowsVodEngine, WindowsPlaybackEngine.mpv);
    await quality.loadSaved();
    expect(quality.qualityPreset, WindowsQualityPreset.cinemaUltra);
    expect(await anime.loadSavedPreset(), Anime4kPreset.quality);
  });
  test('Windows GPU capability and UHD budget follow the default adapter', () {
    final uma = WindowsGpuProfile.parse('11|1|8192|15800|1|Integrated GPU');
    final mid = WindowsGpuProfile.parse('11|0|4096|15800|1|Dedicated');
    final high = WindowsGpuProfile.parse('11|0|8192|15800|1|Dedicated');
    expect(WindowsGpuProfile.parse('11|0|0|0|1|').tier, 0);
    expect(WindowsGpuProfile.parse('11|0|8192|32000|0|No FP16').tier, 0);
    expect(WindowsGpuProfile.parse('11|-1|8192|32000|1|Unknown').tier, 0);
    expect(uma.tier, 1);
    expect(uma.maxLongEdge, isNull);
    expect(WindowsGpuProfile.parse('11|1|128|4000|1|Small').maxLongEdge, 2560);
    expect(WindowsGpuProfile.parse('10|0|512|16000|1|Old').maxLongEdge, 2560);
    expect(WindowsGpuProfile.unknown.maxLongEdge, isNull);
    expect(mid.tier, 2);
    expect(high.tier, 3);
    expect(uma.lock(2, 1280, 720), isNotNull);
    expect(high.lock(3, 1280, 720), isNull);
    expect(high.lock(1, 3840, 2160), isNotNull);
    expect(high.lock(0, 3840, 2160), isNull);
    expect(uma.withMode(WindowsOutputMode.native).maxLongEdge, isNull);
    expect(high.withMode(WindowsOutputMode.eco).maxLongEdge, 2560);
    expect(high.maxLongEdge, isNull);
    expect(
        windowsTextureSize(
            3840, 2160, const Size(1920, 1080), 2, BoxFit.contain,
            maxLongEdge: uma.maxLongEdge),
        isNull);
    expect(
        windowsTextureSize(3840, 2160, const Size(1280, 720), 1, BoxFit.contain,
            maxLongEdge: uma.maxLongEdge),
        const Size(1280, 720));
    expect(
        windowsTextureSize(
            2160, 3840, const Size(2160, 3840), 1, BoxFit.contain,
            maxLongEdge: uma.withMode(WindowsOutputMode.eco).maxLongEdge),
        const Size(1440, 2560));
    WindowsGpuProfile.current.value = uma;
    addTearDown(() => WindowsGpuProfile.current.value = null);
    expect(
        WindowsVideoQualityController.locked(WindowsQualityPreset.cinemaUltra),
        isTrue);
    expect(
        WindowsVideoQualityController.locked(WindowsQualityPreset.balancedHq),
        isFalse);
  });
  test('optional groups never run as executables and require a Python host',
      () async {
    final root = await Directory.systemTemp.createTemp('movie-dep-');
    addTearDown(() => root.delete(recursive: true));
    final store = WindowsModules(root: root, app: root);
    expect(store.runnerArgs('runner.py'), ['-I', 'runner.py']);
    for (final m in WindowsModule.values.where((m) => m.isAddon)) {
      expect(store.executable(m), isNull);
      expect(
          m.artifacts.every((a) =>
              a.host == 'files.pythonhosted.org' &&
              a.path.endsWith('.whl') &&
              a.digest.length == 64),
          isTrue);
      await expectLater(store.install(m), throwsFormatException);
    }
  });
  final fixture = Platform.environment['MARCOMOVIE_MODULE_FIXTURE'];
  test(
      'pinned wheels install, run together in isolated Python and can be disabled',
      () async {
    final root = await Directory.systemTemp.createTemp('movie-modules-');
    addTearDown(() => root.delete(recursive: true));
    final store = WindowsModules(root: root, app: Directory(fixture!));
    for (final m in WindowsModule.values.where((m) => m.isAddon)) {
      await store.install(m,
          fetch: (a, _) =>
              File('$fixture/wheels/${a.path.split('/').last}').readAsBytes());
      expect(store.installed(m), isTrue, reason: m.name);
    }
    final file = File('${root.path}/check imports.py');
    await file.writeAsString(
        'import sys,html5lib,yaml,jsonpath_ng.ext,jmespath,regex,google.protobuf.message,brotli,PIL.Image\nassert len(sys.argv)==1\nassert jmespath.search("v", {"v":1})==1\nassert PIL.Image.new("RGB",(2,2)).size==(2,2)\n');
    final result = await Process.run(
        store.executable(WindowsModule.python)!, store.runnerArgs(file.path));
    expect(result.exitCode, 0, reason: result.stderr.toString());
    for (final m in WindowsModule.values.where((m) => m.isAddon)) {
      await store.setEnabled(m, false);
      expect(
          store
              .runnerArgs(file.path)
              .any((s) => s.contains(store.directory(m).absolute.path)),
          isFalse);
      await store.uninstall(m);
      expect(store.installed(m), isFalse);
    }
    expect(store.runnerArgs(file.path), ['-I', file.path]);
  }, skip: fixture == null);
}
