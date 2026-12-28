// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/widgets.dart';
import 'package:media_kit_video/media_kit_video.dart';

bool isWindowsUhd(int width, int height) =>
    math.max(width, height) >= 3200 && math.min(width, height) >= 1200;

/// Physical presentation size. Never crop the texture or upscale above source.
/// null restores media_kit's source-sized output, including after a DPI change.
Size? windowsTextureSize(
    int width, int height, Size viewport, double dpr, BoxFit fit,
    {int? maxLongEdge}) {
  if (!isWindowsUhd(width, height) ||
      !viewport.isFinite ||
      viewport.isEmpty ||
      !dpr.isFinite ||
      dpr <= 0) {
    return null;
  }
  final x = viewport.width * dpr / width;
  final y = viewport.height * dpr / height;
  var factor = switch (fit) {
    BoxFit.contain || BoxFit.scaleDown => math.min(x, y),
    BoxFit.cover || BoxFit.fill => math.max(x, y),
    BoxFit.fitWidth => x,
    BoxFit.fitHeight => y,
    BoxFit.none => 1.0,
  };
  if (maxLongEdge != null) {
    factor = math.min(factor, maxLongEdge / math.max(width, height));
  }
  if (factor >= 1 || factor <= 0) return null;
  return Size((width * factor).ceilToDouble().clamp(2, width.toDouble()),
      (height * factor).ceilToDouble().clamp(2, height.toDouble()));
}

/// Avoid reallocating Direct3D textures on every tick of a window resize.
class WindowsVideoOutput extends StatefulWidget {
  final VideoController controller;
  final Size? target;
  final Widget child;

  const WindowsVideoOutput(
      {super.key,
      required this.controller,
      required this.target,
      required this.child});

  @override
  State<WindowsVideoOutput> createState() => _WindowsVideoOutputState();
}

class _WindowsVideoOutputState extends State<WindowsVideoOutput> {
  Timer? _timer;
  Size? _requested;
  bool _retried = false;

  @override
  void initState() {
    super.initState();
    widget.controller.rect.addListener(_schedule);
    _schedule();
  }

  @override
  void didUpdateWidget(WindowsVideoOutput oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.controller != oldWidget.controller) {
      oldWidget.controller.rect.removeListener(_schedule);
      widget.controller.rect.addListener(_schedule);
      _requested = null;
      _retried = false;
    }
    if (widget.controller != oldWidget.controller ||
        widget.target != oldWidget.target) {
      _schedule();
    }
  }

  void _schedule() {
    _timer?.cancel();
    // The native plugin starts with a 1x1 bootstrap texture. Resizing that
    // while it creates the first real surface can race its unregister callback.
    final rect = widget.controller.rect.value;
    if (rect == null || rect.width <= 1 || rect.height <= 1) return;
    if (widget.target == rect.size) {
      _retried = false;
      return;
    }
    _timer = Timer(const Duration(milliseconds: 350), () async {
      final size = widget.target;
      final controller = widget.controller;
      try {
        // A videoParams change can reset the native texture to source size
        // without updating media_kit's last explicit setSize request.
        if (size != null && _requested == size) {
          if (_retried) return;
          _retried = true;
          await controller.setSize();
          if (!mounted ||
              controller != widget.controller ||
              size != widget.target) {
            return;
          }
        } else {
          _retried = false;
        }
        _requested = size;
        await controller.setSize(
            width: size?.width.toInt(), height: size?.height.toInt());
      } catch (e) {
        debugPrint('Windows video resize unavailable: $e');
      }
    });
  }

  @override
  Widget build(BuildContext context) => widget.child;

  @override
  void dispose() {
    _timer?.cancel();
    widget.controller.rect.removeListener(_schedule);
    super.dispose();
  }
}
