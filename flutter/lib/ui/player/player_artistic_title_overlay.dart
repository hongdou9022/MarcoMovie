// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:math' as math;
import 'dart:typed_data';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../../core/artwork/hero_artwork_coordinator.dart';
import '../windows/windows_fluent_tokens.dart';
import '../windows/windows_hero_stage.dart';
import 'player_hud_prefs.dart';

/// Transparent cinema title-art watermark overlaid in the player viewport.
///
/// Matches Android Mobile / TV's `播放页透明艺术字` design:
/// - Pulls verified transparent PNG ClearLogo from [HeroArtworkCoordinator]
///   (0ms hit when Home/Detail already resolved it; zero network when private
///   or live stream).
/// - Falls back to [WindowsCinemaTitleArt]'s refined editorial display lockup.
/// - Modes: `always` (常显), `fade` (渐隐 — 8s after playback/episode/HUD hide),
///   `off` (隐藏).
/// - Automatically yields whenever player HUD controls are expanded so it never
///   collides with the top header or bottom progress bar.
class PlayerArtisticTitleWatermark extends StatefulWidget {
  final String title;
  final String year;
  final bool? preferTv;
  final String episodeKey;
  final bool isLive;
  final bool isPrivate;
  final bool embedded;
  final bool controlsVisible;
  final bool screenLocked;
  final double topSafeInset;
  final double bottomSafeInset;
  final PlayerHudPrefsData prefs;
  final Duration fadeDelay;

  const PlayerArtisticTitleWatermark({
    super.key,
    required this.title,
    this.year = '',
    this.preferTv,
    this.episodeKey = '',
    this.isLive = false,
    this.isPrivate = false,
    this.embedded = false,
    required this.controlsVisible,
    this.screenLocked = false,
    this.topSafeInset = 0.0,
    this.bottomSafeInset = 0.0,
    required this.prefs,
    this.fadeDelay = const Duration(seconds: 8),
  });

  @override
  State<PlayerArtisticTitleWatermark> createState() =>
      _PlayerArtisticTitleWatermarkState();
}

class _PlayerArtisticTitleWatermarkState
    extends State<PlayerArtisticTitleWatermark> {
  HeroArtworkBundle? _bundle;
  Timer? _fadeTimer;
  bool _fadeExpired = false;
  int _resolveToken = 0;

  @override
  void initState() {
    super.initState();
    HeroArtworkCoordinator.instance.revision.addListener(_onArtworkRevision);
    _syncArtwork();
    _restartFadeTimerIfNeeded();
  }

  @override
  void didUpdateWidget(covariant PlayerArtisticTitleWatermark oldWidget) {
    super.didUpdateWidget(oldWidget);
    final workChanged = oldWidget.title != widget.title ||
        oldWidget.year != widget.year ||
        oldWidget.preferTv != widget.preferTv ||
        oldWidget.isPrivate != widget.isPrivate ||
        oldWidget.isLive != widget.isLive;
    if (workChanged) {
      _syncArtwork();
    }
    final modeChanged =
        oldWidget.prefs.artisticTitleMode != widget.prefs.artisticTitleMode;
    final episodeChanged = oldWidget.episodeKey != widget.episodeKey;
    final hudJustHidden =
        oldWidget.controlsVisible && !widget.controlsVisible;
    if (workChanged || episodeChanged || modeChanged || hudJustHidden) {
      _restartFadeTimerIfNeeded();
    }
  }

  @override
  void dispose() {
    _fadeTimer?.cancel();
    HeroArtworkCoordinator.instance.revision
        .removeListener(_onArtworkRevision);
    super.dispose();
  }

  void _onArtworkRevision() {
    if (!mounted || widget.isPrivate || widget.isLive) return;
    final clean = widget.title.trim();
    if (clean.isEmpty) return;
    final hit = HeroArtworkCoordinator.instance.peekCached(
      title: clean,
      year: widget.year,
      preferTv: widget.preferTv,
    );
    if (hit != null && !identical(hit, _bundle)) {
      setState(() => _bundle = hit);
    }
  }

  void _syncArtwork() {
    final clean = widget.title.trim();
    if (clean.isEmpty || widget.isPrivate || widget.isLive) {
      _bundle = null;
      return;
    }
    final cached = HeroArtworkCoordinator.instance.peekCached(
      title: clean,
      year: widget.year,
      preferTv: widget.preferTv,
    );
    _bundle = cached;
    if (cached != null && cached.hasVerifiedClearLogo) return;
    final token = ++_resolveToken;
    unawaited(
      HeroArtworkCoordinator.instance
          .resolve(
            title: clean,
            year: widget.year,
            preferTv: widget.preferTv,
            isPrivate: widget.isPrivate,
          )
          .then((resolved) {
        if (!mounted || token != _resolveToken || resolved == null) return;
        setState(() => _bundle = resolved);
      }).catchError((Object _) {}),
    );
  }

  void _restartFadeTimerIfNeeded() {
    _fadeTimer?.cancel();
    _fadeTimer = null;
    final mode = PlayerHudPrefs.clampArtisticTitleMode(
      widget.prefs.artisticTitleMode,
    );
    if (mode != PlayerHudPrefs.artisticModeFade) {
      if (_fadeExpired) {
        setState(() => _fadeExpired = false);
      }
      return;
    }
    if (_fadeExpired) {
      setState(() => _fadeExpired = false);
    }
    _fadeTimer = Timer(widget.fadeDelay, () {
      if (mounted) {
        setState(() => _fadeExpired = true);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final title = widget.title.trim();
    if (title.isEmpty || widget.embedded) {
      return const SizedBox.shrink();
    }
    final mode = PlayerHudPrefs.clampArtisticTitleMode(
      widget.prefs.artisticTitleMode,
    );
    final pos = PlayerHudPrefs.clampArtisticTitlePosition(
      widget.prefs.artisticTitlePosition,
    );
    final scalePct = PlayerHudPrefs.clampArtisticTitleScale(
      widget.prefs.artisticTitleScale,
    );

    final shouldShow = mode != PlayerHudPrefs.artisticModeOff &&
        !widget.controlsVisible &&
        !(mode == PlayerHudPrefs.artisticModeFade && _fadeExpired);

    final double targetOpacity = !shouldShow
        ? 0.0
        : (mode == PlayerHudPrefs.artisticModeFade ? 0.86 : 0.78);
    final Duration fadeDuration = shouldShow
        ? const Duration(milliseconds: 320)
        : (mode == PlayerHudPrefs.artisticModeFade && _fadeExpired
            ? const Duration(milliseconds: 650)
            : const Duration(milliseconds: 200));

    final alignment = switch (pos) {
      PlayerHudPrefs.artisticPosTopRight => Alignment.topRight,
      PlayerHudPrefs.artisticPosBottomLeft => Alignment.bottomLeft,
      PlayerHudPrefs.artisticPosBottomRight => Alignment.bottomRight,
      _ => Alignment.topLeft,
    };
    final isRight = pos == PlayerHudPrefs.artisticPosTopRight ||
        pos == PlayerHudPrefs.artisticPosBottomRight;

    return Positioned.fill(
      child: IgnorePointer(
        child: LayoutBuilder(
          builder: (context, constraints) {
            final ratio = scalePct / 100.0;
            final viewportW = constraints.maxWidth.isFinite
                ? constraints.maxWidth
                : 1280.0;
            final maxW = math.min(viewportW * 0.36, 224.0 * ratio).clamp(72.0, 420.0);
            final maxH = (62.0 * ratio).clamp(24.0, 118.0);
            final fontSize = (23.0 * ratio).clamp(13.0, 40.0);
            final logoBytes = _bundle?.clearLogoPngBytes;

            return Padding(
              padding: EdgeInsets.fromLTRB(
                24,
                math.max(18.0, widget.topSafeInset + 14.0),
                24,
                math.max(20.0, widget.bottomSafeInset + 18.0),
              ),
              child: Align(
                alignment: alignment,
                child: AnimatedOpacity(
                  key: const ValueKey('player-artistic-title-opacity'),
                  opacity: targetOpacity,
                  duration: fadeDuration,
                  curve: shouldShow ? Curves.easeOutCubic : Curves.easeIn,
                  child: ConstrainedBox(
                    constraints: BoxConstraints(
                      maxWidth: maxW,
                      maxHeight: maxH + 26,
                    ),
                    child: Align(
                      alignment: isRight
                          ? Alignment.centerRight
                          : Alignment.centerLeft,
                      widthFactor: 1.0,
                      heightFactor: 1.0,
                      child: _PlayerArtisticLockup(
                        key: const ValueKey('player-artistic-title-watermark'),
                        title: title,
                        clearLogoPngBytes: logoBytes,
                        clearLogoDarkInk: _bundle?.clearLogoDarkInk ?? false,
                        clearLogoIsLocalized:
                            _bundle?.clearLogoIsLocalized ?? true,
                        maxLogoHeight: maxH,
                        maxLogoWidth: maxW,
                        fontSize: fontSize,
                        alignRight: isRight,
                      ),
                    ),
                  ),
                ),
              ),
            );
          },
        ),
      ),
    );
  }
}

class _PlayerArtisticLockup extends StatelessWidget {
  final String title;
  final Uint8List? clearLogoPngBytes;
  final bool clearLogoDarkInk;
  final bool clearLogoIsLocalized;
  final double maxLogoHeight;
  final double maxLogoWidth;
  final double fontSize;
  final bool alignRight;

  const _PlayerArtisticLockup({
    super.key,
    required this.title,
    this.clearLogoPngBytes,
    this.clearLogoDarkInk = false,
    this.clearLogoIsLocalized = true,
    required this.maxLogoHeight,
    required this.maxLogoWidth,
    required this.fontSize,
    this.alignRight = false,
  });

  @override
  Widget build(BuildContext context) {
    final hasLogo =
        clearLogoPngBytes != null && clearLogoPngBytes!.isNotEmpty;
    if (hasLogo) {
      final img = Image.memory(
        clearLogoPngBytes!,
        fit: BoxFit.contain,
        alignment: alignRight ? Alignment.centerRight : Alignment.centerLeft,
        filterQuality: FilterQuality.high,
        gaplessPlayback: true,
      );
      return ConstrainedBox(
        constraints: BoxConstraints(
          maxWidth: maxLogoWidth,
          maxHeight: maxLogoHeight,
        ),
        child: clearLogoDarkInk
            ? ColorFiltered(
                colorFilter: const ColorFilter.mode(
                  Color(0xF8FAF6F0),
                  BlendMode.srcIn,
                ),
                child: img,
              )
            : img,
      );
    }
    return WindowsCinemaTitleArt(
      title: title,
      semanticsKeySuffix: 'player-watermark',
      clearLogoPngBytes: null,
      maxLogoHeight: maxLogoHeight,
      maxLogoWidth: maxLogoWidth,
      fontSize: fontSize,
      maxLines: 1,
    );
  }
}

/// Interactive configuration panel for `播放页透明艺术字` shared between the
/// Desktop Player quick dialog and Windows Settings -> 播放.
class PlayerArtisticTitleSettingsPanel extends StatefulWidget {
  final PlayerHudPrefs hudPrefs;
  final String previewTitle;
  final String previewYear;
  final bool? previewPreferTv;
  final bool darkSurface;
  final VoidCallback? onChanged;

  const PlayerArtisticTitleSettingsPanel({
    super.key,
    required this.hudPrefs,
    this.previewTitle = 'MARCO 影院',
    this.previewYear = '',
    this.previewPreferTv,
    this.darkSurface = false,
    this.onChanged,
  });

  @override
  State<PlayerArtisticTitleSettingsPanel> createState() =>
      _PlayerArtisticTitleSettingsPanelState();
}

class _PlayerArtisticTitleSettingsPanelState
    extends State<PlayerArtisticTitleSettingsPanel> {
  @override
  void initState() {
    super.initState();
    widget.hudPrefs.addListener(_onPrefsChanged);
  }

  @override
  void didUpdateWidget(covariant PlayerArtisticTitleSettingsPanel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.hudPrefs, widget.hudPrefs)) {
      oldWidget.hudPrefs.removeListener(_onPrefsChanged);
      widget.hudPrefs.addListener(_onPrefsChanged);
    }
  }

  @override
  void dispose() {
    widget.hudPrefs.removeListener(_onPrefsChanged);
    super.dispose();
  }

  void _onPrefsChanged() {
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final data = widget.hudPrefs.data;
    final mode = PlayerHudPrefs.clampArtisticTitleMode(data.artisticTitleMode);
    final pos =
        PlayerHudPrefs.clampArtisticTitlePosition(data.artisticTitlePosition);
    final scale =
        PlayerHudPrefs.clampArtisticTitleScale(data.artisticTitleScale);
    final enabled = mode != PlayerHudPrefs.artisticModeOff;

    final inkPrimary =
        widget.darkSurface ? const Color(0xFFF6F2EC) : t.inkPrimary;
    final inkSecondary =
        widget.darkSurface ? const Color(0xFFAFA79C) : t.inkSecondary;
    final accent =
        widget.darkSurface ? const Color(0xFFE2BD82) : t.accent;
    final chipBg = widget.darkSurface
        ? Colors.white.withValues(alpha: 0.08)
        : t.controlFill;
    final chipBorder = widget.darkSurface
        ? Colors.white.withValues(alpha: 0.12)
        : t.strokeSubtle;
    final summary = PlayerHudPrefs.describeArtisticTitleSummary(
      mode: mode,
      position: pos,
      scale: scale,
    );

    final sampleTitle = widget.previewTitle.trim().isNotEmpty
        ? widget.previewTitle.trim()
        : 'MARCO 影院';
    final cachedBundle = HeroArtworkCoordinator.instance.peekCached(
      title: sampleTitle,
      year: widget.previewYear,
      preferTv: widget.previewPreferTv,
    );
    final previewAlignment = switch (pos) {
      PlayerHudPrefs.artisticPosTopRight => Alignment.topRight,
      PlayerHudPrefs.artisticPosBottomLeft => Alignment.bottomLeft,
      PlayerHudPrefs.artisticPosBottomRight => Alignment.bottomRight,
      _ => Alignment.topLeft,
    };
    final previewAlignRight = pos == PlayerHudPrefs.artisticPosTopRight ||
        pos == PlayerHudPrefs.artisticPosBottomRight;

    Widget chipButton({
      required Key key,
      required String label,
      required bool selected,
      required VoidCallback onTap,
    }) {
      return Expanded(
        child: Material(
          color: Colors.transparent,
          child: InkWell(
            key: key,
            onTap: onTap,
            borderRadius: BorderRadius.circular(9),
            child: AnimatedContainer(
              duration: const Duration(milliseconds: 140),
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
              alignment: Alignment.center,
              decoration: BoxDecoration(
                color: selected ? accent : chipBg,
                borderRadius: BorderRadius.circular(9),
                border: Border.all(
                  color: selected ? accent : chipBorder,
                ),
              ),
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: selected
                      ? (widget.darkSurface
                          ? const Color(0xFF14110E)
                          : t.accentForeground)
                      : inkPrimary,
                  fontSize: 12.5,
                  fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
                ),
              ),
            ),
          ),
        ),
      );
    }

    return Column(
      key: const ValueKey('player-artistic-title-settings-panel'),
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text(
          '播放时在画面角落显示透明片名艺术字（优先使用 TMDB / 官方 ClearLogo，未命中时自动采用电影感衬线排版），展开播放控制栏时自动避让。',
          style: TextStyle(
            color: inkSecondary,
            fontSize: 12.5,
            height: 1.45,
          ),
        ),
        const SizedBox(height: 12),
        // Live 16:9 cinema preview box
        Container(
          key: const ValueKey('player-artistic-title-preview-stage'),
          height: 122,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(12),
            gradient: const LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: [Color(0xFF0A0E16), Color(0xFF171412)],
            ),
            border: Border.all(color: Colors.white.withValues(alpha: 0.12)),
          ),
          child: Stack(
            children: [
              Positioned.fill(
                child: Padding(
                  padding: const EdgeInsets.all(14),
                  child: Align(
                    alignment: previewAlignment,
                    child: AnimatedOpacity(
                      opacity: !enabled
                          ? 0.0
                          : (mode == PlayerHudPrefs.artisticModeFade
                              ? 0.86
                              : 0.78),
                      duration: const Duration(milliseconds: 180),
                      child: _PlayerArtisticLockup(
                        title: sampleTitle,
                        clearLogoPngBytes: cachedBundle?.clearLogoPngBytes,
                        clearLogoDarkInk:
                            cachedBundle?.clearLogoDarkInk ?? false,
                        clearLogoIsLocalized:
                            cachedBundle?.clearLogoIsLocalized ?? true,
                        maxLogoHeight: (34.0 * (scale / 100.0)).clamp(16.0, 56.0),
                        maxLogoWidth: (136.0 * (scale / 100.0)).clamp(64.0, 220.0),
                        fontSize: (15.0 * (scale / 100.0)).clamp(10.0, 26.0),
                        alignRight: previewAlignRight,
                      ),
                    ),
                  ),
                ),
              ),
              Positioned(
                top: 8,
                right: 8,
                child: Container(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
                  decoration: BoxDecoration(
                    color: const Color(0x88000000),
                    borderRadius: BorderRadius.circular(999),
                  ),
                  child: Text(
                    summary,
                    key: const ValueKey('player-artistic-title-preview-badge'),
                    style: const TextStyle(
                      color: Color(0xD9FFFFFF),
                      fontSize: 11,
                      fontWeight: FontWeight.w500,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        Text(
          '显示模式',
          style: TextStyle(
            color: inkPrimary,
            fontSize: 13,
            fontWeight: FontWeight.w600,
          ),
        ),
        const SizedBox(height: 8),
        Row(
          children: [
            for (var i = 0; i < PlayerHudPrefs.artisticTitleModes.length; i++) ...[
              if (i > 0) const SizedBox(width: 8),
              chipButton(
                key: ValueKey(
                  'artistic-mode-${PlayerHudPrefs.artisticTitleModes[i]}',
                ),
                label: PlayerHudPrefs.artisticTitleModeLabel(
                  PlayerHudPrefs.artisticTitleModes[i],
                ),
                selected: mode == PlayerHudPrefs.artisticTitleModes[i],
                onTap: () async {
                  await widget.hudPrefs.setArtisticTitleMode(
                    PlayerHudPrefs.artisticTitleModes[i],
                  );
                  widget.onChanged?.call();
                },
              ),
            ],
          ],
        ),
        const SizedBox(height: 14),
        AnimatedOpacity(
          opacity: enabled ? 1.0 : 0.45,
          duration: const Duration(milliseconds: 160),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                '显示位置',
                style: TextStyle(
                  color: inkPrimary,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  for (var i = 0;
                      i < PlayerHudPrefs.artisticTitlePositions.length;
                      i++) ...[
                    if (i > 0) const SizedBox(width: 8),
                    chipButton(
                      key: ValueKey(
                        'artistic-pos-${PlayerHudPrefs.artisticTitlePositions[i]}',
                      ),
                      label: PlayerHudPrefs.artisticTitlePositionLabel(
                        PlayerHudPrefs.artisticTitlePositions[i],
                      ),
                      selected:
                          pos == PlayerHudPrefs.artisticTitlePositions[i],
                      onTap: () async {
                        await widget.hudPrefs.setArtisticTitlePosition(
                          PlayerHudPrefs.artisticTitlePositions[i],
                        );
                        widget.onChanged?.call();
                      },
                    ),
                  ],
                ],
              ),
              const SizedBox(height: 14),
              Row(
                children: [
                  Expanded(
                    child: Text(
                      '艺术字大小',
                      style: TextStyle(
                        color: inkPrimary,
                        fontSize: 13,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  Text(
                    '$scale%',
                    key: const ValueKey('artistic-scale-value'),
                    style: TextStyle(
                      color: accent,
                      fontSize: 12.5,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ],
              ),
              SliderTheme(
                data: SliderTheme.of(context).copyWith(
                  activeTrackColor: accent,
                  inactiveTrackColor: chipBorder,
                  thumbColor: accent,
                  overlayColor: accent.withValues(alpha: 0.16),
                  trackHeight: 3,
                ),
                child: Slider(
                  key: const ValueKey('artistic-scale-slider'),
                  value: scale.toDouble(),
                  min: PlayerHudPrefs.minArtisticTitleScale.toDouble(),
                  max: PlayerHudPrefs.maxArtisticTitleScale.toDouble(),
                  divisions: 26,
                  onChanged: enabled
                      ? (v) {
                          unawaited(
                            widget.hudPrefs.setArtisticTitleScale(v.round()),
                          );
                          widget.onChanged?.call();
                        }
                      : null,
                ),
              ),
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Text(
                    '50% 小巧',
                    style: TextStyle(color: inkSecondary, fontSize: 11),
                  ),
                  Text(
                    '100% 标准',
                    style: TextStyle(color: inkSecondary, fontSize: 11),
                  ),
                  Text(
                    '180% 醒目',
                    style: TextStyle(color: inkSecondary, fontSize: 11),
                  ),
                ],
              ),
            ],
          ),
        ),
        const SizedBox(height: 12),
        Align(
          alignment: Alignment.centerRight,
          child: TextButton.icon(
            key: const ValueKey('artistic-reset-btn'),
            onPressed: () async {
              await widget.hudPrefs.resetArtisticTitleDefaults();
              widget.onChanged?.call();
            },
            style: TextButton.styleFrom(
              foregroundColor: inkSecondary,
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
            ),
            icon: const Icon(CupertinoIcons.arrow_counterclockwise, size: 14),
            label: const Text(
              '恢复默认（常显 · 左上角 · 100%）',
              style: TextStyle(fontSize: 12),
            ),
          ),
        ),
      ],
    );
  }
}

/// Presents the dark-cinema modal dialog for configuring player artistic title
/// watermark settings directly inside [PlayerScreen].
Future<void> showPlayerArtisticTitleDialog(
  BuildContext context, {
  required PlayerHudPrefs hudPrefs,
  required String previewTitle,
  String previewYear = '',
  bool? previewPreferTv,
}) {
  return showDialog<void>(
    context: context,
    barrierColor: Colors.black.withValues(alpha: 0.55),
    builder: (ctx) => Dialog(
      backgroundColor: const Color(0xF2171614),
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(16),
        side: BorderSide(color: Colors.white.withValues(alpha: 0.14)),
      ),
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 460),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 18, 20, 14),
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(
                  children: [
                    const Icon(
                      CupertinoIcons.textformat,
                      size: 18,
                      color: Color(0xFFE2BD82),
                    ),
                    const SizedBox(width: 8),
                    const Expanded(
                      child: Text(
                        '播放页透明艺术字',
                        style: TextStyle(
                          color: Color(0xFFF6F2EC),
                          fontSize: 16,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                    IconButton(
                      tooltip: '关闭',
                      onPressed: () => Navigator.of(ctx).pop(),
                      icon: const Icon(
                        CupertinoIcons.xmark,
                        size: 16,
                        color: Color(0xFFAFA79C),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 6),
                PlayerArtisticTitleSettingsPanel(
                  hudPrefs: hudPrefs,
                  previewTitle: previewTitle,
                  previewYear: previewYear,
                  previewPreferTv: previewPreferTv,
                  darkSurface: true,
                ),
              ],
            ),
          ),
        ),
      ),
    ),
  );
}
