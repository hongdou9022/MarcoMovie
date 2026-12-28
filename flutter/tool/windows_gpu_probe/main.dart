// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:marco_movie/core/windows_gpu_profile.dart';
import 'dart:io';
import 'dart:ffi' hide Size;
import 'dart:async';
import 'package:flutter/material.dart';
import 'package:marco_movie/core/video_kernel.dart';
import 'package:marco_movie/core/windows_video_quality.dart';
import 'package:media_kit/media_kit.dart';
import 'package:window_manager/window_manager.dart';

void main(List<String> args) async {
  WidgetsFlutterBinding.ensureInitialized();
  final log = File('run.txt');
  void note(String s) =>
      log.writeAsStringSync('${DateTime.now().toIso8601String()} $s\n',
          mode: FileMode.append);
  try {
    await windowManager.ensureInitialized();
    await windowManager.setMaximumSize(const Size(8192, 8192));
    await windowManager.setTitleBarStyle(TitleBarStyle.hidden);
    if (args.isEmpty || !['mdk', 'mpv'].contains(args.first)) exit(2);
    await WindowsGpuProfile.initialize();
    final gpu = WindowsGpuProfile.current.value!;
    final active = gpu.withMode(args.contains('--eco')
        ? WindowsOutputMode.eco
        : args.contains('--native')
            ? WindowsOutputMode.native
            : WindowsOutputMode.auto);
    WindowsGpuProfile.current.value = active;
    note(
        'adapter=${gpu.name} UMA=${gpu.uma} VRAM=${gpu.vram} RAM=${gpu.memory} tier=${gpu.tier} mode=${active.mode.name} cap=${active.maxLongEdge}');
    final useMdk = args.first == 'mdk';
    final frames =
        DynamicLibrary.open(useMdk ? 'fvp.dll' : 'media_kit_video_plugin.dll')
            .lookupFunction<Int64 Function(Int32), int Function(int)>(
                'MarcoVideoFrames');
    if (useMdk) MdkPlatformPlayer.ensureInitialized();
    final k = VideoKernel.create(
        hwdec: 'auto-safe',
        windowsEngine:
            useMdk ? WindowsPlaybackEngine.mdk : WindowsPlaybackEngine.mpv);
    final c = k.mediaKitController;
    final p = k.player;
    final n = useMdk ? null : p.platform as NativePlayer;
    final q = WindowsVideoQualityController(persistLocally: false);
    note('start $pid $args');
    final view = WidgetsBinding.instance.platformDispatcher.views.first;

    runApp(MaterialApp(
        home: Scaffold(
            backgroundColor: Colors.black,
            body: SizedBox.expand(
                child: k.buildVideoSurface(
                    fit: BoxFit.contain,
                    videoWidth: 3840,
                    videoHeight: 2160,
                    externalSubtitleOverlay: true)))));
    if (n != null) {
      await c!.platform.future;
      await n.setProperty('cache-on-disk', 'no');
      await n.setProperty('vd-lavc-threads', '0');
      await n.setProperty('vd-lavc-dr', 'yes');
      q.attachPlayer(p);
      await q.applyAll(p);
    }
    p.stream.error.listen((s) => note('player error'));
    await p.open(Media(File('uhd.mp4').absolute.path));
    if (c != null) {
      await c.waitUntilFirstFrameRendered.timeout(Duration(seconds: 10));
    }
    if (n != null) await n.setProperty('loop-file', 'inf');
    Future<Map<String, String>> report(String name) async {
      final data = <String, String>{};
      for (final key in [
        'mpv-version',
        'hwdec-current',
        'video-params/pixelformat',
        'video-format',
        'video-out-params/dw',
        'time-pos',
        'frame-drop-count',
        'decoder-frame-drop-count',
        'video-timing-offset',
        'container-fps',
        'video-params/gamma'
      ]) {
        try {
          if (n != null) data[key] = await n.getProperty(key);
        } catch (_) {}
      }
      final size =
          useMdk ? k.mdkPlatform!.windowsTextureTarget : c!.rect.value?.size;
      note(
          '$name view=${view.physicalSize.width}x${view.physicalSize.height} decoder=${k.mdkPlatform?.activeVideoDecoderName ?? data['hwdec-current']} target=${size?.width ?? p.state.width}x${size?.height ?? p.state.height} outputReady=${useMdk ? (k.mdkPlatform!.textureId ?? -1) >= 0 : c!.rect.value != null} position=${p.state.position} source=${p.state.width}x${p.state.height} playing=${p.state.playing} $data');
      return data;
    }

    final stress = args.contains('--stress');
    final sizes = args.skip(1).where((arg) => !arg.startsWith('--'));
    for (final opt in sizes) {
      final dpr = view.devicePixelRatio;
      final w = int.parse(opt);
      note('resizing $opt');
      if (w == 0) {
        await windowManager.setFullScreen(true);
      } else {
        if (await windowManager.isFullScreen()) {
          await windowManager.setFullScreen(false);
        }
        await windowManager
            .setBounds(Rect.fromLTWH(0, 0, w / dpr, w * 9 / 16 / dpr));
        await Future.delayed(Duration(milliseconds: 300));
        await windowManager.setSize(Size(
            (2 * w - view.physicalSize.width) / dpr,
            (2 * w * 9 / 16 - view.physicalSize.height) / dpr));
      }
      if (stress && n != null) {
        // Keep rendering across resize and end-of-file loops. Do not seek
        // here, since a seek would hide a stalled renderer or reset drops.
        frames(0);
        await Future.delayed(const Duration(milliseconds: 830));
        final acquired = frames(2);
        final direct = frames(4);
        final copied = frames(5);
        final rect = c!.rect.value;
        note('stress $opt acquired=$acquired direct=$direct copied=$copied '
            'texture=${rect?.width}x${rect?.height} '
            'view=${view.physicalSize.width}x${view.physicalSize.height}');
        if (acquired == 0) note('stalled $opt');
        continue;
      }
      if (useMdk) {
        await p.seek(Duration.zero);
      } else {
        await n!.setProperty('time-pos', '0');
      }
      await Future.delayed(Duration(milliseconds: 1700));
      final start = await report('BEGIN $opt');
      final before = p.state.position;
      frames(0);
      final clock = Stopwatch()..start();
      await Future.delayed(Duration(seconds: 6));
      clock.stop();
      final produced = frames(1);
      final acquired = frames(2);
      final gap = frames(3);
      final direct = frames(4);
      final copied = frames(5);
      final late = frames(6);
      final bad = frames(7);
      final advance = (p.state.position - before).inMilliseconds;
      final end = await report('END $opt');
      String delta(String field) {
        final a = int.tryParse(start[field] ?? '');
        final b = int.tryParse(end[field] ?? '');
        return a == null || b == null || b < a ? 'n/a' : (b - a).toString();
      }

      final seconds = clock.elapsedMicroseconds / 1000000;
      note('frames $opt produced=$produced acquired=$acquired '
          'fps=${(acquired / seconds).toStringAsFixed(2)} '
          'maxGapMs=${(gap / 1000).toStringAsFixed(1)} '
          'direct=$direct copied=$copied gapOver25ms=$late renderErrors=$bad '
          'advanceMs=$advance outputDrops=${delta("frame-drop-count")} '
          'decoderDrops=${delta("decoder-frame-drop-count")}');
      if (advance < 5000 || acquired == 0 || bad > 0) note('stalled $opt');
    }
    if (await windowManager.isFullScreen()) {
      await windowManager.setFullScreen(false);
    }
    await p.dispose();
    note('done');
    exit(0);
  } catch (e) {
    note('ERROR ${e.runtimeType}');
    exit(1);
  }
}
