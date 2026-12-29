// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:collection';
import 'dart:math' as math;

import 'package:flutter/foundation.dart'
    show TargetPlatform, ValueListenable, defaultTargetPlatform, kIsWeb, listEquals;
import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';

import '../../core/danmu/block_filter.dart';
import '../../core/danmu/danmu_prefs.dart';
import '../../core/danmu/provider.dart';
import '../../core/danmu/segment_cache.dart';
import '../../core/ohos_runtime.dart';

class DanmuPainterEntry {
  final TextPainter fill;
  final TextPainter stroke;
  final double width;
  final double height;

  DanmuPainterEntry({
    required this.fill,
    required this.stroke,
    required this.width,
    required this.height,
  });

  void dispose() {
    fill.dispose();
    stroke.dispose();
  }
}

/// Bounded LRU object pool for pre-laid-out [TextPainter] pairs (stroke + fill).
/// Eliminates per-frame text layout during scrolling so 4K 300-item frames paint < 8ms.
class DanmuTextPainterPool {
  static const int defaultMaxEntries = 384;

  final int maxEntries;
  final LinkedHashMap<String, DanmuPainterEntry> _entries =
      LinkedHashMap<String, DanmuPainterEntry>();

  int hitCount = 0;
  int missCount = 0;
  int evictionCount = 0;

  DanmuTextPainterPool({this.maxEntries = defaultMaxEntries})
      : assert(maxEntries > 0);

  int get length => _entries.length;

  DanmuPainterEntry acquire({
    required String text,
    required int rgbColor,
    required double fontSize,
    required double opacity,
  }) {
    final sizeTenths = (fontSize * 10).round();
    final alphaByte = (opacity.clamp(0.0, 1.0) * 255).round();
    final colorHex = rgbColor & 0xFFFFFF;
    final key = '$sizeTenths|$alphaByte|$colorHex|$text';

    final existing = _entries.remove(key);
    if (existing != null) {
      _entries[key] = existing;
      hitCount++;
      return existing;
    }

    missCount++;
    while (_entries.length >= maxEntries) {
      final oldestKey = _entries.keys.first;
      final removed = _entries.remove(oldestKey);
      removed?.dispose();
      evictionCount++;
    }

    final strokeWidth = math.max(1.8, fontSize * 0.11);
    final strokeAlpha = (alphaByte * 0.90).round().clamp(0, 255);
    final strokePaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth
      ..strokeJoin = StrokeJoin.round
      ..strokeCap = StrokeCap.round
      ..color = Color.fromARGB(strokeAlpha, 0, 0, 0);

    final strokePainter = TextPainter(
      text: TextSpan(
        text: text,
        style: TextStyle(
          fontSize: fontSize,
          fontWeight: FontWeight.w700,
          foreground: strokePaint,
          height: 1.15,
        ),
      ),
      textDirection: TextDirection.ltr,
      maxLines: 1,
    )..layout();

    final fillColor = Color((alphaByte << 24) | colorHex);
    final fillPainter = TextPainter(
      text: TextSpan(
        text: text,
        style: TextStyle(
          fontSize: fontSize,
          fontWeight: FontWeight.w700,
          color: fillColor,
          height: 1.15,
        ),
      ),
      textDirection: TextDirection.ltr,
      maxLines: 1,
    )..layout();

    final entry = DanmuPainterEntry(
      fill: fillPainter,
      stroke: strokePainter,
      width: fillPainter.width,
      height: fillPainter.height,
    );
    _entries[key] = entry;
    return entry;
  }

  void clear() {
    for (final e in _entries.values) {
      e.dispose();
    }
    _entries.clear();
  }

  void dispose() => clear();
}

class DanmuActiveEntry {
  final DanmuItem item;
  final int lane;
  final int durationMs;
  final double width;
  final double velocityPxPerMs;
  final int visibleFromMs;
  // Fixed comments retain their original expiry when waiting for a lane.
  // Deferred scrolls start at the right edge and get a full traversal.
  int get startMs => item.mode == 1 ? visibleFromMs : item.timeMs;
  double x = 0;
  double y = 0;

  DanmuActiveEntry({
    required this.item,
    required this.lane,
    required this.durationMs,
    required this.width,
    required this.velocityPxPerMs,
    this.visibleFromMs = 0,
  });
}

/// Collision-free linear kinematics danmu lane allocator (`>= 24px` right-entry & tail-exit gap).
class DanmuLayoutEngine {
  DanmuLayoutEngine({this.avoidMixedOverlap=false});
  final bool avoidMixedOverlap;
  int _physicalRows=0;
  bool _occupied(int row,int startMs,{bool pinned=false}){
    if(!avoidMixedOverlap)return false;
    final bottom=_physicalRows-1-row;
    if(row<0||bottom<0)return true;
    if(row<maxSupportedLanes&&(_topPinnedUntilMs[row]>startMs||(pinned&&_tailExitTimeMs[row]>startMs)))return true;
    return bottom<maxSupportedLanes&&_bottomPinnedUntilMs[bottom]>startMs;
  }
  static const int minRows = 2;
  static const int maxSupportedLanes = 24;
  static const double clearancePx = 24.0;
  static const double lineHeightFactor = 1.42;
  static const int pinnedDurationMs = 4000;
  static const int baseScrollDurationMs = 7600;
  static const double minBottomSafeInset = 44.0;
  static const int desktopMaxOnScreen = 300;
  static const int mobileMaxOnScreen = 120;

  final List<double> _entryClearTimeMs =
      List<double>.filled(maxSupportedLanes, double.negativeInfinity);
  final List<double> _tailExitTimeMs =
      List<double>.filled(maxSupportedLanes, double.negativeInfinity);
  final List<double> _prevVelocity =
      List<double>.filled(maxSupportedLanes, 0.0);
  final List<int> _topPinnedUntilMs = List<int>.filled(maxSupportedLanes, -1);
  final List<int> _bottomPinnedUntilMs =
      List<int>.filled(maxSupportedLanes, -1);

  final Map<String, DanmuActiveEntry> _active = <String, DanmuActiveEntry>{};
  final Queue<(String, int)> _droppedOrder = Queue();
  final Set<(String, int)> _droppedIds = {};
  (String, int) _dropKey(DanmuItem item) =>
      (item.id, avoidMixedOverlap ? item.timeMs : 0);

  // A single, whole-second burst. Never reserve a lane before admission.
  final _burst = <(DanmuItem,double)>[];
  int? _lastEffectiveMs;
  double _lastViewW = -1;
  double _lastViewH = -1;
  double _lastFontSize = -1;
  double _lastTopInset = -1;
  double _lastBottomSafeInset = -1;

  List<DanmuActiveEntry> get activeEntries => activeIterable.toList(growable: false);
  Iterable<DanmuActiveEntry> get activeIterable => avoidMixedOverlap
      ? _active.values.where((e) => e.visibleFromMs <= (_lastEffectiveMs ?? -1))
      : _active.values;
  int get activeCount => avoidMixedOverlap ? activeIterable.length : _active.length;
  final _safeAfter = List<int>.filled(maxSupportedLanes, 0);
  final _fresh = List<DanmuActiveEntry?>.filled(maxSupportedLanes, null);
  double _lastArea = -1;

  // No row is permanently reserved. A pin can replace a never-painted scroll
  // during reconstruction, or wait for the centre to clear in its original life.
  (int, int)? _windowsPin(DanmuItem pin, double width, double viewWidth,
      int rows, int now, int alreadyPainted) {
    if (rows < 4 || (pin.mode == 4 && _physicalRows != rows) || pin.timeMs + pinnedDurationMs - now < 1000) return null;
    _fresh.fillRange(0, rows, null);
    _safeAfter.fillRange(0, rows, now);
    final room = math.max(0.0, (viewWidth - width) / 2 - clearancePx);
    var index = 0;
    for (final e in _active.values) {
      if (e.item.mode == 4 || e.item.mode == 5) return null;
      final r = e.lane;
      final fresh = index++ >= alreadyPainted;
      if (r >= rows) continue;
      final clear = (e.startMs + e.durationMs - room / e.velocityPxPerMs).ceil();
      if (clear <= now) continue;
      if (fresh && _fresh[r] == null) {
        _fresh[r] = e;
      } else {
        _safeAfter[r] = math.max(_safeAfter[r], clear);
      }
    }
    int lane = -1, start = pin.timeMs + pinnedDurationMs - 999;
    for (var i = 0; i < rows; i++) {
      final r = pin.mode == 4 ? rows - 1 - i : i;
      if (_safeAfter[r] < start) {
        lane = r;
        start = _safeAfter[r];
      }
    }
    if (lane < 0) return null;
    final displaced = _fresh[lane];
    if (displaced != null) {
      _active.remove(displaced.item.id);
      _recordDropped(displaced.item);
      _entryClearTimeMs[lane] = double.negativeInfinity;
      _tailExitTimeMs[lane] = double.negativeInfinity;
      _prevVelocity[lane] = 0;
    }
    final bottom = pin.mode == 4;
    final slot = bottom ? rows - 1 - lane : lane;
    (bottom ? _bottomPinnedUntilMs : _topPinnedUntilMs)[slot] =
        pin.timeMs + pinnedDurationMs;
    return (slot, start);
  }

  static int computeMaxRows({
    required double viewHeight,
    required double topInset,
    required double bottomSafeInset,
    required double area,
    required double fontSize,
    required int rowCap,
  }) {
    final cap = rowCap.clamp(minRows, maxSupportedLanes);
    if (viewHeight <= 0 || fontSize <= 0) return minRows;
    final clampedArea = area.clamp(0.25, 1.0);
    final bottomReserve =
        clampedArea >= 0.75 ? math.max(minBottomSafeInset, bottomSafeInset) : 0.0;
    final usableHeight =
        math.max(0.0, viewHeight - math.max(0.0, topInset) - bottomReserve);
    final rows = ((usableHeight * clampedArea) / (fontSize * lineHeightFactor))
        .floor();
    return rows.clamp(minRows, cap);
  }

  static int computeScrollDurationMs(double speedMultiplier) {
    final mult = speedMultiplier.clamp(0.5, 2.0);
    return math.max(2500, (baseScrollDurationMs / mult).round());
  }

  void reset() {
    for (var i = 0; i < maxSupportedLanes; i++) {
      _entryClearTimeMs[i] = double.negativeInfinity;
      _tailExitTimeMs[i] = double.negativeInfinity;
      _prevVelocity[i] = 0.0;
      _topPinnedUntilMs[i] = -1;
      _bottomPinnedUntilMs[i] = -1;
    }
    _active.clear();
    _burst.clear();
    _droppedOrder.clear();
    _droppedIds.clear();
    _lastEffectiveMs = null;
  }

  int allocateScrollLane({
    required int startMs,
    required double viewWidth,
    required double textWidth,
    required int durationMs,
    required int maxRows,
  }) {
    final rows = maxRows.clamp(avoidMixedOverlap ? 1 : minRows, maxSupportedLanes);
    final vCurr = (viewWidth + textWidth) / durationMs;
    final arriveLeftMs = startMs + (viewWidth / vCurr);
    for (var r = 0; r < rows; r++) {
      if (_occupied(r,startMs) || startMs < _entryClearTimeMs[r]) continue;
      if (vCurr > _prevVelocity[r] && arriveLeftMs < _tailExitTimeMs[r]) {
        continue;
      }
      _entryClearTimeMs[r] = startMs + (textWidth + clearancePx) / vCurr;
      _tailExitTimeMs[r] = startMs + durationMs + (clearancePx / vCurr);
      _prevVelocity[r] = vCurr;
      return r;
    }
    return -1;
  }

  int allocateTopLane(int startMs, int maxRows) {
    final rows = maxRows.clamp(avoidMixedOverlap ? 1 : minRows, maxSupportedLanes);
    for (var r = 0; r < rows; r++) {
      if (_occupied(r,startMs,pinned:true)) continue;
      if (_topPinnedUntilMs[r] < 0 || startMs >= _topPinnedUntilMs[r]) {
        _topPinnedUntilMs[r] = startMs + pinnedDurationMs;
        return r;
      }
    }
    return -1;
  }

  int allocateBottomLane(int startMs, int maxRows) {
    final rows = maxRows.clamp(avoidMixedOverlap ? 1 : minRows, maxSupportedLanes);
    for (var r = 0; r < rows; r++) {
      if (_occupied(_physicalRows-1-r,startMs,pinned:true)) continue;
      if (_bottomPinnedUntilMs[r] < 0 || startMs >= _bottomPinnedUntilMs[r]) {
        _bottomPinnedUntilMs[r] = startMs + pinnedDurationMs;
        return r;
      }
    }
    return -1;
  }

  void purgeBlocked(DanmuBlockFilter filter) {
    _burst.clear();
    if (filter.isEmpty || _active.isEmpty) return;
    if (!avoidMixedOverlap) {
      _active.removeWhere((_, entry) => filter.isBlocked(entry.item.text));
      return;
    }
    final removedScrollLanes = <int>{};
    _active.removeWhere((_, entry) {
      if (!filter.isBlocked(entry.item.text)) return false;
      if (entry.item.mode == 4 || entry.item.mode == 5) {
        final until = entry.item.mode == 4 ? _bottomPinnedUntilMs : _topPinnedUntilMs;
        until[entry.lane] = -1;
      } else {
        removedScrollLanes.add(entry.lane);
      }
      return true;
    });
    // Preserve the last remaining scroll's headway when a newer one is blocked.
    for (final r in removedScrollLanes) {
      _entryClearTimeMs[r] = _tailExitTimeMs[r] = double.negativeInfinity;
      _prevVelocity[r] = 0;
    }
    for (final entry in _active.values) {
      final r = entry.lane;
      if (!removedScrollLanes.contains(r) || entry.item.mode == 4 || entry.item.mode == 5) continue;
      final v = entry.velocityPxPerMs;
      _entryClearTimeMs[r] = entry.startMs + (entry.width + clearancePx) / v;
      _tailExitTimeMs[r] = entry.startMs + entry.durationMs + clearancePx / v;
      _prevVelocity[r] = v;
    }
  }

  void step({
    required int effectiveMs,
    required List<DanmuItem> candidates,
    required double viewWidth,
    required double viewHeight,
    required double fontSize,
    required double topInset,
    required double bottomSafeInset,
    required double area,
    required int rowCap,
    required int maxOnScreenItems,
    required int scrollDurationMs,
    required bool showScroll,
    required bool showTop,
    required bool showBottom,
    required double Function(DanmuItem item) measureWidth,
  }) {
    if (viewWidth <= 0 || viewHeight <= 0 || effectiveMs < 0) {
      reset();
      return;
    }

    final lineHeight = fontSize * lineHeightFactor;
    final safeBottom = math.max(minBottomSafeInset, bottomSafeInset);
    final available = math.max(0.0, viewHeight - topInset - safeBottom);
    final selectedHeight = math.min(available, (viewHeight - topInset) * area.clamp(0.0, 1.0));
    _physicalRows = lineHeight > 0 ? (selectedHeight / lineHeight).floor() : 0;
    if (avoidMixedOverlap && (_physicalRows < 1 || rowCap < 1)) {
      reset();
      return;
    }
    final maxRows = avoidMixedOverlap
        ? math.min(_physicalRows, math.min(rowCap, maxSupportedLanes))
        : computeMaxRows(
      viewHeight: viewHeight,
      topInset: topInset,
      bottomSafeInset: bottomSafeInset,
      area: area,
      fontSize: fontSize,
      rowCap: rowCap,
    );

    // Do NOT include maxRows/area here: adaptive or area row changes only constrain
    // NEW lane admissions so already in-flight danmu never reset or teleport.
    final geometryChanged = viewWidth != _lastViewW ||
        viewHeight != _lastViewH ||
        (fontSize - _lastFontSize).abs() > 0.25 ||
        (topInset - _lastTopInset).abs() > 0.5 ||
        (bottomSafeInset - _lastBottomSafeInset).abs() > 0.5;
    final timeJumped = _lastEffectiveMs != null &&
        (effectiveMs < _lastEffectiveMs! - 100 ||
            effectiveMs > _lastEffectiveMs! + 3000);

    if (geometryChanged || timeJumped || (avoidMixedOverlap && area != _lastArea)) {
      _lastArea = area;
      reset();
      _lastViewW = viewWidth;
      _lastViewH = viewHeight;
      _lastFontSize = fontSize;
      _lastTopInset = topInset;
      _lastBottomSafeInset = bottomSafeInset;
    }
    _lastEffectiveMs = effectiveMs;

    // 1. Expire finished or mode-disabled entries
    if (_active.isNotEmpty) {
      final expired = <String>[];
      for (final entry in _active.entries) {
        final item = entry.value.item;
        final age = effectiveMs - entry.value.startMs;
        final modeDisabled = (item.mode == 1 && !showScroll) ||
            (item.mode == 5 && !showTop) ||
            (item.mode == 4 && !showBottom);
        final waiting = avoidMixedOverlap && effectiveMs < entry.value.visibleFromMs;
        final cancel = waiting && (entry.value.lane >= maxRows || _active.length > maxOnScreenItems);
        if (modeDisabled || cancel || age < 0 || age > entry.value.durationMs ||
            (avoidMixedOverlap && age == entry.value.durationMs)) {
          if (avoidMixedOverlap && (item.mode == 4 || item.mode == 5)) {
            final until = item.mode == 4 ? _bottomPinnedUntilMs : _topPinnedUntilMs;
            until[entry.value.lane] = -1;
            if (cancel) _recordDropped(item);
          }
          expired.add(entry.key);
        }
      }
      for (final id in expired) {
        _active.remove(id);
      }
    }

    if (_burst.isNotEmpty) {
      final age = effectiveMs - _burst.first.$1.timeMs;
      if (!showScroll || age < 0 || age > 600 || age >= scrollDurationMs ||
          _active.length >= maxOnScreenItems) {
        _burst.clear();
      } else if (_burst.length > maxRows) {
        _burst.length = maxRows;
      }
    }
    final queued = _burst.length;
    var seen = 0;
    var previousScroll = -1;
    final alreadyPainted = _active.length;
    var triedPin = false;
    // 2. Admit newly arriving candidates
    for (final item in candidates) {
      final age = effectiveMs - item.timeMs;
      if (age < 0) break;
      if (item.mode == 1 && !showScroll) continue;
      if (item.mode == 5 && !showTop) continue;
      if (item.mode == 4 && !showBottom) continue;
      final tied = item.mode == 1 && previousScroll == item.timeMs;
      if (item.mode == 1) previousScroll = item.timeMs;
      if (seen < queued && identical(item, _burst[seen].$1)) {
        seen++;
        continue;
      }
      final duration =
          (item.mode == 4 || item.mode == 5) ? pinnedDurationMs : scrollDurationMs;
      if (age > duration || (avoidMixedOverlap && age == duration)) continue;
      if (_active.containsKey(item.id) || _droppedIds.contains(_dropKey(item))) {
        continue;
      }
      if (_active.length >= maxOnScreenItems) {
        _recordDropped(item);
        continue;
      }
      final width = measureWidth(item);
      if (avoidMixedOverlap && (!width.isFinite || width <= 0)) continue;
      var visibleFrom = item.timeMs;
      int lane;
      if (item.mode == 5) {
        lane = allocateTopLane(item.timeMs, maxRows);
      } else if (item.mode == 4) {
        lane = allocateBottomLane(item.timeMs, maxRows);
      } else {
        lane = allocateScrollLane(
          startMs: item.timeMs,
          viewWidth: viewWidth,
          textWidth: width,
          durationMs: duration,
          maxRows: maxRows,
        );
      }
      if (lane < 0 && avoidMixedOverlap && !triedPin &&
          (item.mode == 4 || item.mode == 5)) {
        triedPin = true;
        final slot = _windowsPin(item, width, viewWidth, maxRows, effectiveMs, alreadyPainted);
        if (slot != null) {
          lane = slot.$1;
          visibleFrom = slot.$2;
        }
      }
      if (lane < 0) {
        if (avoidMixedOverlap && tied && age <= 100 && item.timeMs % 1000 == 0 &&
            _burst.length < maxRows &&
            (_burst.isEmpty || _burst.first.$1.timeMs == item.timeMs)) {
          _burst.add((item,width));
        }
        _recordDropped(item);
        continue;
      }
      _active[item.id] = DanmuActiveEntry(
        item: item,
        lane: lane,
        durationMs: duration,
        width: width,
        velocityPxPerMs: (viewWidth + width) / duration,
        visibleFromMs: visibleFrom,
      );
    }

    // The same items must still be in this filtered snapshot. Let normal
    // arrivals, including pins queued by _windowsPin, use the lanes first.
    if (seen != queued) _burst.clear();
    if (_burst.isNotEmpty && !_active.values.any((entry) => entry.item.mode != 1)) {
      var keep = 0;
      for (var i = 0; i < _burst.length; i++) {
        final (item,width) = _burst[i];
        if (_active.length >= maxOnScreenItems) break;
        final lane = allocateScrollLane(startMs:effectiveMs,viewWidth:viewWidth,
            textWidth:width,durationMs:scrollDurationMs,maxRows:maxRows);
        if (lane < 0) {
          _burst[keep++] = _burst[i];
        } else {
          _active[item.id] = DanmuActiveEntry(
            item:item,lane:lane,durationMs:scrollDurationMs,width:width,
            velocityPxPerMs:(viewWidth + width) / scrollDurationMs,
            visibleFromMs:effectiveMs,
          );
        }
      }
      _burst.length = keep;
    }

    // 3. Update draw coordinates
    for (final entry in _active.values) {
      final age = effectiveMs - entry.startMs;
      if (entry.item.mode == 5) {
        entry.x = (viewWidth - entry.width) * 0.5;
        entry.y = topInset + entry.lane * lineHeight;
      } else if (entry.item.mode == 4) {
        entry.x = (viewWidth - entry.width) * 0.5;
        entry.y = avoidMixedOverlap
            ? topInset + (_physicalRows - entry.lane - 1) * lineHeight
            : viewHeight - safeBottom - (entry.lane + 1) * lineHeight;
      } else {
        entry.x = viewWidth - entry.velocityPxPerMs * age;
        entry.y = topInset + entry.lane * lineHeight;
      }
    }
  }

  void _recordDropped(DanmuItem item) {
    final id = _dropKey(item);
    if (_droppedIds.add(id)) {
      _droppedOrder.addLast(id);
      if (_droppedOrder.length > (avoidMixedOverlap ? 4096 : 512)) {
        _droppedIds.remove(_droppedOrder.removeFirst());
      }
    }
  }
}

class DanmuLayerPainter extends CustomPainter {
  final DanmuLayoutEngine layoutEngine;
  final DanmuTextPainterPool painterPool;
  final DanmuSettings settings;
  final double effectiveFontSize;
  final double bottomSafeInset;
  final double topInset;
  final int maxOnScreenItems;
  final int Function() resolveRawPositionMs;
  final List<DanmuItem> Function(int rawPosMs) resolveCandidates;

  DanmuLayerPainter({
    required this.layoutEngine,
    required this.painterPool,
    required this.settings,
    required this.effectiveFontSize,
    required this.bottomSafeInset,
    required this.topInset,
    required this.maxOnScreenItems,
    required this.resolveRawPositionMs,
    required this.resolveCandidates,
    super.repaint,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (OhosRuntime.isOhos || !settings.effectiveEnabled) return;
    if (size.width <= 0 || size.height <= 0) return;

    final rawPosMs = resolveRawPositionMs();
    final effectiveMs =
        DanmuSegmentCache.computeEffectiveMs(rawPosMs, settings.timeOffsetMs);
    if (effectiveMs < 0) return;

    final candidates = resolveCandidates(rawPosMs);
    final scrollDurationMs =
        DanmuLayoutEngine.computeScrollDurationMs(settings.speedMultiplier);

    layoutEngine.step(
      effectiveMs: effectiveMs,
      candidates: candidates,
      viewWidth: size.width,
      viewHeight: size.height,
      fontSize: effectiveFontSize,
      topInset: topInset,
      bottomSafeInset: bottomSafeInset,
      area: settings.displayArea,
      rowCap: settings.maxRows,
      maxOnScreenItems: maxOnScreenItems,
      scrollDurationMs: scrollDurationMs,
      showScroll: settings.showScroll,
      showTop: settings.showTop,
      showBottom: settings.showBottom,
      measureWidth: (item) => painterPool
          .acquire(
            text: item.text,
            rgbColor: item.rgbColor,
            fontSize: effectiveFontSize,
            opacity: settings.opacity,
          )
          .width,
    );

    canvas.save();
    canvas.clipRect(Offset.zero & size);
    for (final entry in layoutEngine.activeIterable) {
      final tp = painterPool.acquire(
        text: entry.item.text,
        rgbColor: entry.item.rgbColor,
        fontSize: effectiveFontSize,
        opacity: settings.opacity,
      );
      final offset = Offset(entry.x, entry.y);
      tp.stroke.paint(canvas, offset);
      tp.fill.paint(canvas, offset);
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant DanmuLayerPainter oldDelegate) {
    return oldDelegate.settings != settings ||
        oldDelegate.effectiveFontSize != effectiveFontSize ||
        oldDelegate.bottomSafeInset != bottomSafeInset ||
        oldDelegate.maxOnScreenItems != maxOnScreenItems;
  }
}

/// Standalone, collision-free danmu overlay widget backed by [CustomPainter],
/// a [Ticker] synchronized with `playSpeed.clamp(0.5, 2.0)`, and a bounded [DanmuTextPainterPool].
///
/// Automatically renders [SizedBox.shrink] when [OhosRuntime.isOhos] is true.
class DanmuLayer extends StatefulWidget {
  final DanmuSettings settings;
  final int positionMs;
  /// Optional high-frequency position notifier driven directly by the player's
  /// position stream so danmu keeps scrolling smoothly even when the parent
  /// skips `setState` (e.g. fullscreen with hidden progress bar / auto-hidden HUD).
  final ValueListenable<int>? positionListenable;
  final bool playing;
  final double playSpeed;
  final DanmuSegmentCache? segmentCache;
  final List<DanmuItem> items;
  final double bottomSafeInset;
  final double topInset;
  final bool? isDesktopOverride;

  const DanmuLayer({
    super.key,
    required this.settings,
    required this.positionMs,
    this.positionListenable,
    required this.playing,
    this.playSpeed = 1.0,
    this.segmentCache,
    this.items = const <DanmuItem>[],
    this.bottomSafeInset = DanmuLayoutEngine.minBottomSafeInset,
    this.topInset = 8.0,
    this.isDesktopOverride,
  });

  @override
  State<DanmuLayer> createState() => _DanmuLayerState();
}

bool get _windowsDanmu =>
    !kIsWeb && defaultTargetPlatform == TargetPlatform.windows;

/// Monotonic sub-tick media clock interpolator that re-anchors smoothly whenever
/// `playSpeed` changes (e.g. M2 long-press 2.0x boost release -> 1.0x), preventing
/// backward jumps that would trigger [DanmuLayoutEngine.reset].
class DanmuClockInterpolator {
  int _lastReportedPosMs = 0;
  int _anchorPosMs = 0;
  Duration _anchorTickElapsed = Duration.zero;
  Duration _lastTickElapsed = Duration.zero;
  double _clampedPlaySpeed = 1.0;

  // Windows keeps the last drawn position separate from the player sample.
  // Feeding the rounded display value back into the anchor adds up at 1.5x.
  final bool _windows = _windowsDanmu;
  int _displayFloorMs = 0;
  Duration _reportTick = Duration.zero;

  DanmuClockInterpolator({int initialPosMs = 0, double playSpeed = 1.0})
      : _lastReportedPosMs = initialPosMs,
        _anchorPosMs = initialPosMs,
        _clampedPlaySpeed = playSpeed.clamp(0.5, 2.0);

  double get playSpeed => _clampedPlaySpeed;

  void onTickerStarted(int rawPositionMs) {
    _lastReportedPosMs = rawPositionMs;
    _anchorPosMs = rawPositionMs;
    _anchorTickElapsed = Duration.zero;
    _lastTickElapsed = Duration.zero;
    if (_windows) {
      _displayFloorMs = rawPositionMs;
      _reportTick = Duration.zero;
    }
  }

  void onTick(Duration elapsed) {
    _lastTickElapsed = elapsed;
  }

  void setPlaySpeed(double newSpeed, {required bool playing}) {
    final next = newSpeed.clamp(0.5, 2.0);
    if (playing) {
      _anchorPosMs =
          _windows ? _windowsEstimate() : currentPositionMs(playing: true);
      _anchorTickElapsed = _lastTickElapsed;
    }
    _clampedPlaySpeed = next;
  }

  void onExternalPosition(int newPosMs, {required bool playing}) {
    if (_windows) {
      final delta = newPosMs - _lastReportedPosMs;
      if (playing && delta == 0) return;
      if (!playing || delta < 0 || delta > 1200) _displayFloorMs = newPosMs;
      _anchorPosMs = _lastReportedPosMs = newPosMs;
      _anchorTickElapsed = _reportTick = _lastTickElapsed;
      return;
    }
    if (!playing) {
      _lastReportedPosMs = newPosMs;
      _anchorPosMs = newPosMs;
      _anchorTickElapsed = _lastTickElapsed;
      return;
    }
    final current = currentPositionMs(playing: true);
    final isLargeJump = (newPosMs - _lastReportedPosMs).abs() > 1200;
    if (!isLargeJump && newPosMs >= _lastReportedPosMs && newPosMs < current) {
      // Forward player tick slightly behind extrapolated speed-boost estimate: stay monotonic.
      _anchorPosMs = current;
    } else {
      _anchorPosMs = newPosMs;
    }
    _lastReportedPosMs = newPosMs;
    _anchorTickElapsed = _lastTickElapsed;
  }

  int _windowsEstimate() {
    // A speed change may move the anchor, but cannot renew a stalled sample.
    final elapsed = (_lastTickElapsed - _anchorTickElapsed).inMicroseconds;
    const horizon = Duration(milliseconds: 500);
    final budget = horizon.inMicroseconds -
        (_anchorTickElapsed - _reportTick).inMicroseconds;
    final micros = math.max(0, math.min(elapsed, budget));
    return _anchorPosMs + (micros * _clampedPlaySpeed / 1000).round();
  }

  int currentPositionMs({required bool playing}) {
    if (!playing) return _lastReportedPosMs;
    if (_windows) {
      _displayFloorMs = math.max(_displayFloorMs, _windowsEstimate());
      return _displayFloorMs;
    }
    final dtMs = (_lastTickElapsed - _anchorTickElapsed).inMilliseconds;
    if (dtMs <= 0) return _anchorPosMs;
    final advance = math.min(1000, (dtMs * _clampedPlaySpeed).round());
    return _anchorPosMs + advance;
  }
}

class _DanmuLayerState extends State<DanmuLayer>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  final DanmuLayoutEngine _layoutEngine =
      DanmuLayoutEngine(avoidMixedOverlap: _windowsDanmu);
  final DanmuTextPainterPool _painterPool = DanmuTextPainterPool();
  final ValueNotifier<int> _frameTick = ValueNotifier<int>(0);
  late final DanmuClockInterpolator _clock;
  Ticker? _ticker;
  bool _lifecycleObserverRegistered = false;
  bool _appBackgrounded = false;
  DanmuBlockFilter _blockFilter = DanmuBlockFilter.empty;

  bool get _isDesktop {
    if (widget.isDesktopOverride != null) return widget.isDesktopOverride!;
    if (kIsWeb) return true;
    return defaultTargetPlatform == TargetPlatform.windows ||
        defaultTargetPlatform == TargetPlatform.macOS ||
        defaultTargetPlatform == TargetPlatform.linux;
  }

  int get _externalPositionMs =>
      widget.positionListenable?.value ?? widget.positionMs;

  bool _visible(DanmuSettings settings) =>
      settings.effectiveEnabled && (!_windowsDanmu || settings.hasVisibleMode);

  // Smooth drawing must not trigger a sparse-window review ahead of playback.
  int get _cachePositionMs =>
      _windowsDanmu ? _externalPositionMs : _interpolatedRawPositionMs();

  void _onExternalPositionListenableChanged() {
    final posMs = widget.positionListenable?.value;
    if (posMs == null || !mounted) return;
    _clock.onExternalPosition(posMs, playing: widget.playing);
    if (!widget.playing &&
        !OhosRuntime.isOhos &&
        _visible(widget.settings)) {
      widget.segmentCache?.onPlaybackTick(posMs, playing: false);
      _frameTick.value++;
    }
  }

  @override
  void initState() {
    super.initState();
    _clock = DanmuClockInterpolator(
      initialPosMs: _externalPositionMs,
      playSpeed: widget.playSpeed,
    );
    _blockFilter = widget.settings.buildBlockFilter();
    widget.positionListenable?.addListener(_onExternalPositionListenableChanged);
    _attachCache(widget.segmentCache);
    if (!OhosRuntime.isOhos) {
      _ticker = createTicker(_onTick);
      WidgetsBinding.instance.addObserver(this);
      _lifecycleObserverRegistered = true;
      _syncTickerState();
    }
  }

  void _attachCache(DanmuSegmentCache? cache) {
    if (cache == null || cache.isDisposed) return;
    if (_windowsDanmu) _layoutEpoch = cache.layoutEpoch;
    cache.addListener(_onCacheUpdated);
    cache.setVisibleModes(scroll: widget.settings.showScroll,
        top: widget.settings.showTop, bottom: widget.settings.showBottom);
    cache.setTimeOffsetMs(widget.settings.timeOffsetMs);
    cache.setBlockFilter(_blockFilter);
    if (!OhosRuntime.isOhos && _visible(widget.settings)) {
      cache.onPlaybackTick(
        _cachePositionMs,
        playing: widget.playing,
      );
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    final backgrounded = state != AppLifecycleState.resumed;
    if (_appBackgrounded == backgrounded) return;
    _appBackgrounded = backgrounded;
    _syncTickerState();
  }

  @override
  void didUpdateWidget(covariant DanmuLayer oldWidget) {
    super.didUpdateWidget(oldWidget);
    var shouldRepaint = false;

    if (oldWidget.segmentCache != widget.segmentCache) {
      final oldCache = oldWidget.segmentCache;
      if (oldCache != null && !oldCache.isDisposed) {
        oldCache.removeListener(_onCacheUpdated);
      }
      _layoutEngine.reset();
      if (_windowsDanmu) {
        _clock.onExternalPosition(_externalPositionMs, playing: false);
      }
      _attachCache(widget.segmentCache);
      shouldRepaint = true;
    }

    if (!listEquals(oldWidget.settings.blockRules, widget.settings.blockRules)) {
      _blockFilter = widget.settings.buildBlockFilter();
      widget.segmentCache?.setBlockFilter(_blockFilter);
      _layoutEngine.purgeBlocked(_blockFilter);
      shouldRepaint = true;
    }

    if (oldWidget.settings.timeOffsetMs != widget.settings.timeOffsetMs) {
      widget.segmentCache?.setTimeOffsetMs(widget.settings.timeOffsetMs);
      _layoutEngine.reset();
      if (!OhosRuntime.isOhos && _visible(widget.settings)) {
        widget.segmentCache?.onPlaybackTick(
          _cachePositionMs,
          playing: widget.playing,
        );
      }
      shouldRepaint = true;
    }

    final wasVisible = _visible(oldWidget.settings);
    final visible = _visible(widget.settings);
    if (_windowsDanmu && wasVisible && !visible) {
      _layoutEngine.reset();
    }
    if (oldWidget.settings.showScroll != widget.settings.showScroll ||
        oldWidget.settings.showTop != widget.settings.showTop ||
        oldWidget.settings.showBottom != widget.settings.showBottom) {
      widget.segmentCache?.setVisibleModes(scroll: widget.settings.showScroll,
          top: widget.settings.showTop, bottom: widget.settings.showBottom);
      if (!widget.settings.showScroll) _layoutEngine._burst.clear();
      shouldRepaint = true;
    }

    if (oldWidget.playSpeed != widget.playSpeed) {
      _clock.setPlaySpeed(widget.playSpeed, playing: widget.playing);
      shouldRepaint = true;
    }

    if (oldWidget.positionListenable != widget.positionListenable) {
      oldWidget.positionListenable
          ?.removeListener(_onExternalPositionListenableChanged);
      widget.positionListenable
          ?.addListener(_onExternalPositionListenableChanged);
      _clock.onExternalPosition(_externalPositionMs, playing: widget.playing);
      shouldRepaint = true;
    }

    if (widget.positionListenable == null &&
        oldWidget.positionMs != widget.positionMs) {
      _clock.onExternalPosition(widget.positionMs, playing: widget.playing);
      if (!widget.playing &&
          !OhosRuntime.isOhos &&
          _visible(widget.settings)) {
        widget.segmentCache?.onPlaybackTick(widget.positionMs, playing: false);
      }
      shouldRepaint = true;
    }

    if (oldWidget.playing != widget.playing ||
        oldWidget.settings.enabled != widget.settings.enabled ||
        (_windowsDanmu && wasVisible != visible)) {
      _syncTickerState();
      if (!wasVisible && visible && !OhosRuntime.isOhos) {
        widget.segmentCache?.onPlaybackTick(
          _cachePositionMs,
          playing: widget.playing,
        );
      }
      shouldRepaint = true;
    }

    if (shouldRepaint) {
      _frameTick.value++;
    }
  }

  int? _layoutEpoch;
  void _onCacheUpdated() {
    final epoch = widget.segmentCache?.layoutEpoch;
    if (_layoutEngine.avoidMixedOverlap && epoch != _layoutEpoch) {
      _layoutEpoch = epoch;
      _layoutEngine.reset();
      _clock.onExternalPosition(_externalPositionMs, playing: false);
    }
    if (mounted) _frameTick.value++;
  }

  void _syncTickerState() {
    final ticker = _ticker;
    if (ticker == null) return;
    final shouldRun = !OhosRuntime.isOhos &&
        !_appBackgrounded &&
        _visible(widget.settings) &&
        widget.playing;
    if (shouldRun && !ticker.isActive) {
      _clock.onTickerStarted(_externalPositionMs);
      ticker.start();
    } else if (!shouldRun && ticker.isActive) {
      ticker.stop();
    }
  }

  void _onTick(Duration elapsed) {
    _clock.onTick(elapsed);
    widget.segmentCache
        ?.onPlaybackTick(_cachePositionMs, playing: widget.playing);
    _frameTick.value++;
  }

  int _interpolatedRawPositionMs() {
    return _clock.currentPositionMs(playing: widget.playing);
  }

  List<DanmuItem> _resolveCandidates(int rawPosMs) {
    final cache = widget.segmentCache;
    if (cache != null) {
      return cache.snapshotForPosition(rawPosMs);
    }
    if (widget.items.isEmpty) return const <DanmuItem>[];
    final effectiveMs =
        DanmuSegmentCache.computeEffectiveMs(rawPosMs, widget.settings.timeOffsetMs);
    if (effectiveMs < 0) return const <DanmuItem>[];
    final minTimeMs = effectiveMs - DanmuSegmentCache.visibleLifetimeMs;
    var lo = 0;
    var hi = widget.items.length;
    while (lo < hi) {
      final mid = (lo + hi) >>> 1;
      if (widget.items[mid].timeMs < minTimeMs) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    final out = <DanmuItem>[];
    final hasFilter = !_blockFilter.isEmpty;
    for (var i = lo; i < widget.items.length; i++) {
      final item = widget.items[i];
      if (item.timeMs > effectiveMs) break;
      if (item.timeMs < minTimeMs) continue;
      if (hasFilter && _blockFilter.isBlocked(item.text)) continue;
      out.add(item);
    }
    return out;
  }

  @override
  void dispose() {
    widget.positionListenable
        ?.removeListener(_onExternalPositionListenableChanged);
    final cache = widget.segmentCache;
    if (cache != null && !cache.isDisposed) {
      cache.removeListener(_onCacheUpdated);
    }
    if (_lifecycleObserverRegistered) {
      WidgetsBinding.instance.removeObserver(this);
      _lifecycleObserverRegistered = false;
    }
    _ticker?.dispose();
    _painterPool.dispose();
    _frameTick.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (OhosRuntime.isOhos || !_visible(widget.settings)) {
      return const SizedBox.shrink();
    }
    final scaler = MediaQuery.textScalerOf(context).clamp(
      minScaleFactor: 0.85,
      maxScaleFactor: 1.35,
    );
    final effectiveFontSize = scaler.scale(widget.settings.fontSize);
    final itemCap = _isDesktop
        ? DanmuLayoutEngine.desktopMaxOnScreen
        : DanmuLayoutEngine.mobileMaxOnScreen;

    return IgnorePointer(
      child: RepaintBoundary(
        child: CustomPaint(
          painter: DanmuLayerPainter(
            layoutEngine: _layoutEngine,
            painterPool: _painterPool,
            settings: widget.settings,
            effectiveFontSize: effectiveFontSize,
            bottomSafeInset: widget.bottomSafeInset,
            topInset: widget.topInset,
            maxOnScreenItems: itemCap,
            resolveRawPositionMs: _interpolatedRawPositionMs,
            resolveCandidates: _resolveCandidates,
            repaint: _frameTick,
          ),
          size: Size.infinite,
        ),
      ),
    );
  }
}
