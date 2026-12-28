// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:ffi';
import 'dart:io';
import 'dart:isolate';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';

enum WindowsOutputMode {
  auto('自动'),
  native('原生'),
  eco('节能');

  const WindowsOutputMode(this.label);
  final String label;
}

@immutable
class WindowsGpuProfile {
  const WindowsGpuProfile(
      this.name, this.uma, this.vram, this.memory, this.level, this.fp16,
      [this.mode = WindowsOutputMode.auto]);
  final String name;
  final int uma, vram, memory, level;
  final bool fp16;
  final WindowsOutputMode mode;
  static const unknown = WindowsGpuProfile('未识别显卡', -1, 0, 0, 0, false);
  static const _key = 'windows.uhd.output';
  static final current = ValueNotifier<WindowsGpuProfile?>(null);
  static Future<void>? _loading;
  static Future<void> get ready => _loading ?? Future.value();
  static Future<void> initialize() => _loading ??= _load();
  static Future<void> _load() async {
    var gpu = unknown;
    try {
      gpu = parse(await Isolate.run(_query));
    } catch (_) {}
    try {
      final saved = (await SharedPreferences.getInstance()).getString(_key);
      for (final m in WindowsOutputMode.values) {
        if (m.name == saved) gpu = gpu.withMode(m);
      }
    } catch (_) {}
    current.value = gpu;
  }

  static String _query() {
    final p = DynamicLibrary.open(
            '${File(Platform.resolvedExecutable).parent.path}/media_kit_video_plugin.dll')
        .lookupFunction<Pointer<Uint16> Function(), Pointer<Uint16> Function()>(
            'MarcoWindowsAdapter')();
    if (p == nullptr) return '';
    final codes = <int>[];
    for (int i = 0; i < 256 && p[i] != 0; i++) {
      codes.add(p[i]);
    }
    return String.fromCharCodes(codes);
  }

  static WindowsGpuProfile parse(String raw) {
    final parts = raw.split('|');
    if (parts.length != 6 || parts.last.trim().isEmpty) return unknown;
    final values = parts.take(5).map(int.tryParse).toList();
    if (values.contains(null) ||
        ![-1, 0, 1].contains(values[1]) ||
        values[2]! < 0 ||
        values[3]! <= 0) {
      return unknown;
    }
    return WindowsGpuProfile(parts.last.trim(), values[1]!, values[2]!,
        values[3]!, values[0]!, values[4] == 1);
  }

  WindowsGpuProfile withMode(WindowsOutputMode next) =>
      WindowsGpuProfile(name, uma, vram, memory, level, fp16, next);
  Future<void> select(WindowsOutputMode next) async {
    final prefs = await SharedPreferences.getInstance();
    if (await prefs.setString(_key, next.name)) current.value = withMode(next);
  }

  // Conservative eligibility thresholds, not a benchmark score. Shared GPU
  // memory is not additive to dedicated memory. Never enable shaders by default.
  int get tier {
    if (level < 11 || !fp16 || memory < 3584 || uma < 0) return 0;
    if (uma == 1 || memory < 7168 || vram < 2048) return 1;
    return vram >= 6000 && memory >= 11264 ? 3 : 2;
  }

  bool get allowCinema => tier >= 2;
  int? get maxLongEdge => mode == WindowsOutputMode.eco ||
          (mode == WindowsOutputMode.auto &&
              uma >= 0 && (level < 11 || memory < 7168))
      ? 2560
      : null;
  String get availability => ['基础播放', '轻量超分', '均衡超分、旗舰画质', '全部超分、旗舰画质'][tier];
  String? lock(int preset, int width, int height) {
    if (preset == 0) return null;
    if (width >= 3200 && height >= 1200 || height >= 3200 && width >= 1200) {
      return '4K 及以上片源暂停超分';
    }
    if (preset <= tier) return null;
    if (uma < 0) return '未能确认显卡能力，暂不启用超分';
    return [
      '',
      '需要支持 FP16 的 D3D11 显卡和约 4 GB 内存',
      '需要独显、2 GB 显存和约 8 GB 内存',
      '需要独显、6 GB 显存和约 12 GB 内存'
    ][preset];
  }
}
