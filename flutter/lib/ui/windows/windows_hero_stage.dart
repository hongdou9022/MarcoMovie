// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../../core/artwork/canonical_artwork_matcher.dart';
import '../../core/artwork/hero_artwork_coordinator.dart';
import '../../core/models.dart';
import '../../core/storage_service.dart';
import '../poster_image.dart';
import 'windows_fluent_tokens.dart';

/// Descriptor for a single featured spotlight entry in [WindowsSplitCinemaHero].
class WindowsHeroEntry {
  final String id;
  final CmsSite site;
  final CmsVideo video;
  final String badge;

  const WindowsHeroEntry({
    required this.id,
    required this.site,
    required this.video,
    this.badge = '',
  });
}

/// Shared adaptive orientation detector for Windows Home Hero and Detail Hero.
///
/// Automatically chooses 2:3 vertical official key-art posters when the window
/// is narrow, vertical, or half-screen snapped, and 16:9 widescreen stills on
/// standard/ultrawide desktop windows.
abstract final class WindowsHeroOrientation {
  static bool shouldUsePortrait({
    required double containerWidth,
    required double containerHeight,
    required Size viewportSize,
  }) {
    final containerAspect =
        containerWidth / math.max(1.0, containerHeight);
    // Never stretch a 2:3 vertical poster across an ultra-wide short banner
    // (e.g. 660x302 = 2.19:1) even when narrow!
    if (containerAspect >= 1.40) return false;
    if (containerWidth < 680.0) return true;
    if (containerAspect < 1.18) return true;
    final viewportAspect =
        viewportSize.width / math.max(1.0, viewportSize.height);
    if (viewportAspect < 0.96 && containerAspect < 1.32) return true;
    return false;
  }
}

/// Shared cinema display title widget used by BOTH the Home Immersive Hero and
/// every Windows Detail page:
/// - Renders verified transparent PNG ClearLogos (from TMDB or zero-config
///   Douban -> Cinemeta -> Metahub) in their true original colors, only
///   brightening genuinely dark monochrome ink logos.
/// - When an English ClearLogo is shown for a CJK title, renders a quiet
///   tracked Chinese subtitle directly underneath so the title & season remain
///   effortlessly scannable.
/// - When no PNG ClearLogo exists, renders a refined editorial serif/display
///   cinema lockup (no raw bloated system bold text, no cheesy yellow gradient).
class WindowsCinemaTitleArt extends StatelessWidget {
  final String title;
  final String siteName;
  final String semanticsKeySuffix;
  final Uint8List? clearLogoPngBytes;
  final bool clearLogoDarkInk;
  final bool clearLogoIsLocalized;
  final double maxLogoHeight;
  final double maxLogoWidth;
  final double fontSize;
  final int maxLines;

  static const String _editorialFontFamily = 'STZhongsong';
  static const List<String> _editorialFontFallback = <String>[
    'Noto Serif SC',
    'Source Han Serif SC',
    'FZShuSong-Z01S',
    'STSong',
    'SimSun',
    'NSimSun',
    'FangSong',
    'KaiTi',
    'Microsoft YaHei UI',
    'Segoe UI',
  ];

  const WindowsCinemaTitleArt({
    super.key,
    required this.title,
    this.siteName = '',
    required this.semanticsKeySuffix,
    this.clearLogoPngBytes,
    this.clearLogoDarkInk = false,
    this.clearLogoIsLocalized = true,
    this.maxLogoHeight = 84.0,
    this.maxLogoWidth = 440.0,
    this.fontSize = 40.0,
    this.maxLines = 2,
  });

  @override
  Widget build(BuildContext context) {
    final hasLogo =
        clearLogoPngBytes != null && clearLogoPngBytes!.isNotEmpty;
    final editorial = CanonicalArtworkMatcher.splitEditorialTitle(
      title,
      siteName: siteName,
    );

    if (hasLogo) {
      final showSubCaption = !clearLogoIsLocalized &&
          CanonicalArtworkMatcher.containsCjk(title);
      final captionText = [
        if (editorial.eyebrow.isNotEmpty) editorial.eyebrow,
        editorial.mainTitle,
        if (editorial.badge.isNotEmpty) editorial.badge,
      ].where((s) => s.isNotEmpty).join(' · ');

      final logoImg = Image.memory(
        clearLogoPngBytes!,
        key: ValueKey<String>(
          'win-hero-clearlogo-$semanticsKeySuffix',
        ),
        fit: BoxFit.contain,
        alignment: Alignment.centerLeft,
        filterQuality: FilterQuality.high,
        gaplessPlayback: true,
        errorBuilder: (_, __, ___) => _buildEditorialTitle(editorial),
      );

      return Semantics(
        label: title,
        header: true,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            ConstrainedBox(
              constraints: BoxConstraints(
                maxHeight: maxLogoHeight,
                maxWidth: maxLogoWidth,
              ),
              child: clearLogoDarkInk
                  ? ColorFiltered(
                      colorFilter: const ColorFilter.mode(
                        Color(0xF8FAF6F0),
                        BlendMode.srcIn,
                      ),
                      child: logoImg,
                    )
                  : logoImg,
            ),
            if (showSubCaption && captionText.isNotEmpty) ...[
              const SizedBox(height: 6),
              Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Container(
                    width: 14,
                    height: 1.4,
                    color: const Color(0xB8E2BD82),
                  ),
                  const SizedBox(width: 8),
                  Flexible(
                    child: Text(
                      captionText,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        color: Color(0xE0F4EFE7),
                        fontSize: 13.5,
                        fontWeight: FontWeight.w500,
                        letterSpacing: 1.4,
                        shadows: <Shadow>[
                          Shadow(
                            color: Color(0xB3000000),
                            blurRadius: 10,
                            offset: Offset(0, 1),
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ],
          ],
        ),
      );
    }

    return _buildEditorialTitle(editorial);
  }

  Widget _buildEditorialTitle(
    ({String mainTitle, String eyebrow, String badge}) editorial,
  ) {

    final isCjk = CanonicalArtworkMatcher.containsCjk(editorial.mainTitle);
    final displayTitle =
        editorial.mainTitle.isNotEmpty ? editorial.mainTitle : title;
    final isShortChineseTitle = isCjk && displayTitle.runes.length <= 4;
    final effectiveSize = editorial.eyebrow.isNotEmpty
        ? (fontSize * 1.04).clamp(24.0, 52.0)
        : (isShortChineseTitle
            ? (fontSize * 1.18).clamp(28.0, 58.0)
            : fontSize);

    final baseTitleStyle = TextStyle(
      fontFamily: _editorialFontFamily,
      fontFamilyFallback: _editorialFontFallback,
      color: const Color(0xFFFAF7F2),
      fontSize: effectiveSize,
      height: 1.12,
      letterSpacing: isCjk
          ? (isShortChineseTitle
              ? (effectiveSize >= 34 ? 5.0 : 2.6)
              : (effectiveSize >= 32 ? 2.4 : 1.2))
          : -0.4,
      fontWeight: FontWeight.w700,
    );

    return Semantics(
      label: title,
      header: true,
      child: Column(
        key: ValueKey<String>('win-hero-title-$semanticsKeySuffix'),
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (editorial.eyebrow.isNotEmpty) ...[
            Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Container(
                  width: 16,
                  height: 1.5,
                  color: const Color(0xCCE2BD82),
                ),
                const SizedBox(width: 8),
                Flexible(
                  child: Text(
                    editorial.eyebrow,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      color: Color(0xFFEBD0A0),
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                      letterSpacing: 2.2,
                      shadows: <Shadow>[
                        Shadow(
                          color: Color(0xAA000000),
                          blurRadius: 10,
                          offset: Offset(0, 1),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 4),
          ],
          Wrap(
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 12,
            runSpacing: 6,
            children: [
              Stack(
                children: [
                  // Keep dark drop shadows strictly OUTSIDE ShaderMask so
                  // BlendMode.srcIn never tints or clips blur to a faint box.
                  ExcludeSemantics(
                    child: Text(
                      displayTitle,
                      maxLines: maxLines,
                      overflow: TextOverflow.ellipsis,
                      style: baseTitleStyle.copyWith(
                        color: const Color(0xFF14110E),
                        shadows: const <Shadow>[
                          Shadow(
                            color: Color(0xC0000000),
                            blurRadius: 16,
                            offset: Offset(0, 3),
                          ),
                          Shadow(
                            color: Color(0x70000000),
                            blurRadius: 5,
                            offset: Offset(0, 1),
                          ),
                        ],
                      ),
                    ),
                  ),
                  ShaderMask(
                    key: ValueKey<String>(
                      'win-hero-title-sheen-$semanticsKeySuffix',
                    ),
                    blendMode: BlendMode.srcIn,
                    shaderCallback: (bounds) => const LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: <Color>[
                        Color(0xFFFFFDF9),
                        Color(0xFFF6ECDD),
                        Color(0xFFEAD4B4),
                      ],
                      stops: <double>[0.0, 0.62, 1.0],
                    ).createShader(bounds),
                    child: Text(
                      displayTitle,
                      maxLines: maxLines,
                      overflow: TextOverflow.ellipsis,
                      style: baseTitleStyle,
                    ),
                  ),
                ],
              ),
              if (editorial.badge.isNotEmpty)
                Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 3.5,
                  ),
                  decoration: BoxDecoration(
                    color: const Color(0x2AE2BD82),
                    borderRadius: BorderRadius.circular(6),
                    border: Border.all(
                      color: const Color(0x70E2BD82),
                      width: 0.9,
                    ),
                  ),
                  child: Text(
                    editorial.badge,
                    style: const TextStyle(
                      color: Color(0xFFF3DEC0),
                      fontSize: 12.5,
                      fontWeight: FontWeight.w600,
                      letterSpacing: 1.2,
                    ),
                  ),
                ),
            ],
          ),
        ],
      ),
    );
  }
}

/// Full-bleed immersive cinema spotlight showcase for Windows Home.
///
/// Architectural guarantees:
/// - **Zero small portrait card boxes**: Artwork always fills the cinema stage
///   edge-to-edge so Home feels truly immersive like a premiere theater screen.
/// - **Zero blank hero screens**: Renders the show's own HD [PosterImage]
///   full-bleed immediately from frame 1 (smart upper-third focal crop), and
///   cross-fades seamlessly into the identity-verified 16:9 widescreen still
///   from [HeroArtworkCoordinator] (TMDB / Douban Rexxar 1600x900 / iQIYI 1080p)
///   as soon as pre-verified bytes arrive.
/// - **Zero runtime blur**: 0 `BackdropFilter`, 0 `ImageFilter.blur` — pure GPU
///   directional theater scrims melting smoothly into the warm obsidian canvas.
class WindowsSplitCinemaHero extends StatefulWidget {
  final List<WindowsHeroEntry> entries;
  final double height;
  final bool isPrivate;
  final bool edgeToEdge;
  final double leftOverlayClearance;
  final double topOverlayClearance;
  final StorageService storage;
  final ValueChanged<WindowsHeroEntry> onPlay;
  final ValueChanged<WindowsHeroEntry> onOpenDetail;
  final ValueChanged<WindowsHeroEntry> onToggleFavorite;
  final ValueChanged<WindowsHeroEntry>? onPrefetchEntry;

  const WindowsSplitCinemaHero({
    super.key,
    required this.entries,
    required this.height,
    required this.isPrivate,
    this.edgeToEdge = false,
    this.leftOverlayClearance = 0.0,
    this.topOverlayClearance = 0.0,
    required this.storage,
    required this.onPlay,
    required this.onOpenDetail,
    required this.onToggleFavorite,
    this.onPrefetchEntry,
  });

  @override
  State<WindowsSplitCinemaHero> createState() => _WindowsSplitCinemaHeroState();
}

class _WindowsSplitCinemaHeroState extends State<WindowsSplitCinemaHero> {
  int _index = 0;
  Timer? _autoTimer;
  final List<Timer> _staggerTimers = <Timer>[];
  bool _hovered = false;
  final Map<String, HeroArtworkBundle> _resolvedById =
      <String, HeroArtworkBundle>{};
  final Map<String, _CinemaAmbientPalette> _extractedPalettes =
      <String, _CinemaAmbientPalette>{};
  final Set<String> _failedPrimaryUrls = <String>{};

  void _markPrimaryUrlFailed(String url) {
    if (url.isEmpty || _failedPrimaryUrls.contains(url)) return;
    _failedPrimaryUrls.add(url);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) setState(() {});
    });
  }
  final Set<String> _extractingIds = <String>{};

  int get _safeIndex =>
      widget.entries.isEmpty ? 0 : _index.clamp(0, widget.entries.length - 1);

  WindowsHeroEntry get _current => widget.entries[_safeIndex];

  void _extractPaletteForEntry(String entryId, Uint8List bytes) {
    if (_extractedPalettes.containsKey(entryId) ||
        _extractingIds.contains(entryId) ||
        bytes.length < 32) {
      return;
    }
    _extractingIds.add(entryId);
    unawaited(
      _CinemaAmbientPalette.extractFromImageBytes(bytes).then((extracted) {
        _extractingIds.remove(entryId);
        if (!mounted || extracted == null) return;
        setState(() => _extractedPalettes[entryId] = extracted);
      }).catchError((Object _) {
        _extractingIds.remove(entryId);
      }),
    );
  }

  @override
  void initState() {
    super.initState();
    HeroArtworkCoordinator.instance.revision.addListener(_onArtworkRevision);
    _resolveActiveAndNext();
    _restartAutoTimer();
  }

  @override
  void didUpdateWidget(covariant WindowsSplitCinemaHero oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.entries.isEmpty) {
      _index = 0;
      _autoTimer?.cancel();
      return;
    }
    if (_index >= widget.entries.length) {
      _index = 0;
    }
    if (oldWidget.entries.length != widget.entries.length ||
        (oldWidget.entries.isNotEmpty &&
            oldWidget.entries.first.id != widget.entries.first.id) ||
        oldWidget.isPrivate != widget.isPrivate) {
      _failedPrimaryUrls.clear();
      _resolveActiveAndNext();
      _restartAutoTimer();
    }
  }

  void _cancelStaggerTimers() {
    for (final timer in _staggerTimers) {
      timer.cancel();
    }
    _staggerTimers.clear();
  }

  @override
  void dispose() {
    _autoTimer?.cancel();
    _cancelStaggerTimers();
    HeroArtworkCoordinator.instance.revision.removeListener(_onArtworkRevision);
    super.dispose();
  }

  void _restartAutoTimer() {
    _autoTimer?.cancel();
    if (widget.entries.length <= 1) return;
    _autoTimer = Timer.periodic(const Duration(seconds: 8), (_) {
      if (!mounted || _hovered || widget.entries.length <= 1) return;
      _selectIndex((_safeIndex + 1) % widget.entries.length);
    });
  }

  void _selectIndex(int next) {
    if (widget.entries.isEmpty) return;
    final clamped = next % widget.entries.length;
    if (clamped == _safeIndex) return;
    setState(() => _index = clamped);
    _resolveActiveAndNext();
    _restartAutoTimer();
  }

  bool _inferPreferTv(CmsVideo v) => HeroArtworkCoordinator.inferPreferTv(
        title: v.title,
        remarks: v.remarks,
        tag: v.tag,
      );

  void _onArtworkRevision() {
    if (!mounted || widget.entries.isEmpty || widget.isPrivate) return;
    bool changed = false;
    for (final entry in widget.entries) {
      final hit = HeroArtworkCoordinator.instance.peekCached(
        title: entry.video.title,
        year: entry.video.year,
        siteName: entry.site.name,
        preferTv: _inferPreferTv(entry.video),
      );
      if (hit != null && !identical(_resolvedById[entry.id], hit)) {
        _resolvedById[entry.id] = hit;
        changed = true;
        final palBytes =
            hit.backdropMemoryBytes ?? hit.portraitPosterMemoryBytes;
        if (palBytes != null) {
          _extractPaletteForEntry(entry.id, palBytes);
        }
      }
    }
    if (changed && mounted) {
      setState(() {});
    }
  }

  void _resolveActiveAndNext() {
    _cancelStaggerTimers();
    if (widget.entries.isEmpty || widget.isPrivate) return;
    final activeEntry = widget.entries[_safeIndex];
    widget.onPrefetchEntry?.call(activeEntry);

    void triggerResolve(WindowsHeroEntry entry) {
      if (!mounted) return;
      final preferTv = _inferPreferTv(entry.video);
      final cached = HeroArtworkCoordinator.instance.peekCached(
        title: entry.video.title,
        year: entry.video.year,
        siteName: entry.site.name,
        preferTv: preferTv,
      );
      if (cached != null) {
        if (!identical(_resolvedById[entry.id], cached)) {
          _resolvedById[entry.id] = cached;
          if (mounted) {
            WidgetsBinding.instance.addPostFrameCallback((_) {
              if (mounted) setState(() {});
            });
          }
        }
        if (cached.backdropMemoryBytes != null) {
          _extractPaletteForEntry(entry.id, cached.backdropMemoryBytes!);
        } else if (cached.portraitPosterMemoryBytes != null) {
          _extractPaletteForEntry(entry.id, cached.portraitPosterMemoryBytes!);
        }
        if (cached.hasVerifiedClearLogo &&
            cached.hasVerifiedBackdrop &&
            cached.hasVerifiedPortraitPoster) {
          return;
        }
      }
      if (Platform.environment.containsKey('FLUTTER_TEST')) return;
      unawaited(
        HeroArtworkCoordinator.instance
            .resolve(
              title: entry.video.title,
              year: entry.video.year,
              siteName: entry.site.name,
              preferTv: preferTv,
              isPrivate: widget.isPrivate,
            )
            .then((bundle) {
              if (!mounted || bundle == null) return;
              if (!identical(_resolvedById[entry.id], bundle)) {
                setState(() => _resolvedById[entry.id] = bundle);
                final palBytes = bundle.backdropMemoryBytes ??
                    bundle.portraitPosterMemoryBytes;
                if (palBytes != null) {
                  _extractPaletteForEntry(entry.id, palBytes);
                }
              }
            })
            .catchError((Object _) {}),
      );
    }

    // Resolve visible slide IMMEDIATELY with uncontended bandwidth; stagger
    // offscreen slides by 320ms each so the active Hero paints in <600ms.
    triggerResolve(activeEntry);
    if (Platform.environment.containsKey('FLUTTER_TEST')) return;
    for (var offset = 1; offset < widget.entries.length; offset++) {
      final idx = (_safeIndex + offset) % widget.entries.length;
      final entry = widget.entries[idx];
      final cached = HeroArtworkCoordinator.instance.peekCached(
        title: entry.video.title,
        year: entry.video.year,
        siteName: entry.site.name,
        preferTv: _inferPreferTv(entry.video),
      );
      if (cached != null) {
        _resolvedById[entry.id] = cached;
        continue;
      }
      _staggerTimers.add(
        Timer(Duration(milliseconds: 320 * offset), () {
          triggerResolve(entry);
        }),
      );
    }
  }

  String _cleanSynopsis(CmsVideo v) {
    final desc = v.description
        .replaceAll(RegExp(r'<[^>]+>'), '')
        .replaceAll(
          RegExp(r'【(?:玩偶哥哥|木偶|雷鲸|欧歌|闪电|多多|蜡笔)[^】]{0,12}】'),
          '',
        )
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
    if (desc.isNotEmpty) return desc;
    if (v.actor.trim().isNotEmpty) return '主演：${v.actor.trim()}';
    return '点击立即播放，或进入详情页浏览高清片源、选集列表与演职阵容。';
  }

  @override
  Widget build(BuildContext context) {
    if (widget.entries.isEmpty) return const SizedBox.shrink();
    final t = WinFluentTokens.of(context);
    final entry = _current;
    final video = entry.video;
    final resolved = widget.isPrivate ? null : _resolvedById[entry.id];
    final hasVerifiedBackdrop =
        resolved != null && resolved.hasVerifiedBackdrop;
    final isFav = widget.storage.isFavorite(
      entry.site.key,
      video.id,
      forPrivate: widget.isPrivate,
    );

    final metaTokens = <String>[
      if (video.year.trim().isNotEmpty) video.year.trim(),
      if (video.area.trim().isNotEmpty) video.area.trim(),
      if (video.tag.trim().isNotEmpty) video.tag.trim(),
      if (video.remarks.trim().isNotEmpty) video.remarks.trim(),
    ].take(4).toList(growable: false);

    final palette = _extractedPalettes[entry.id] ??
        _CinemaAmbientPalette.forSeed(video.title);

    return MouseRegion(
      onEnter: (_) => _hovered = true,
      onExit: (_) => _hovered = false,
      child: SizedBox(
        key: const ValueKey('windows-home-hero-row'),
        height: widget.height,
        child: Container(
          key: const ValueKey('windows-hero-card-0'),
          height: widget.height,
          decoration: BoxDecoration(
            color: widget.edgeToEdge
                ? Colors.transparent
                : const Color(0xFF100E0C),
            borderRadius: widget.edgeToEdge
                ? BorderRadius.zero
                : BorderRadius.circular(20),
            border: widget.edgeToEdge
                ? null
                : Border.all(color: const Color(0x1CFFF7EB), width: 1),
            boxShadow: widget.edgeToEdge || !t.dark
                ? null
                : <BoxShadow>[
                    BoxShadow(
                      color:
                          Colors.black.withValues(alpha: t.dark ? 0.45 : 0.16),
                      blurRadius: 34,
                      offset: const Offset(0, 14),
                    ),
                  ],
          ),
          clipBehavior: widget.edgeToEdge ? Clip.none : Clip.antiAlias,
          child: LayoutBuilder(
            builder: (context, box) {
              final viewportSize = MediaQuery.sizeOf(context);
              final usePortraitArt = WindowsHeroOrientation.shouldUsePortrait(
                containerWidth: box.maxWidth,
                containerHeight: box.maxHeight,
                viewportSize: viewportSize,
              );
              final hasVerifiedPortrait =
                  resolved != null && resolved.hasVerifiedPortraitPoster;
              final availableContentH =
                  math.max(120.0, box.maxHeight - widget.topOverlayClearance);
              final compact = box.maxWidth < 760 || availableContentH < 310;
              final veryShort = availableContentH < 278;
              final hPad = widget.edgeToEdge
                  ? WinFluentTokens.stagePadding(box.maxWidth)
                  : (compact ? 24.0 : 38.0);
              final effectiveContentW =
                  box.maxWidth - widget.leftOverlayClearance - hPad * 2;
              final showVisualThumbStrip = widget.entries.length > 1 &&
                  effectiveContentW >= 820 &&
                  !veryShort;

              final Uint8List? primaryMemBytes = usePortraitArt
                  ? (hasVerifiedPortrait
                      ? resolved.portraitPosterMemoryBytes
                      : (hasVerifiedBackdrop
                          ? resolved.backdropMemoryBytes
                          : null))
                  : (hasVerifiedBackdrop
                      ? resolved.backdropMemoryBytes
                      : null);
              final String rawPrimaryUrl = usePortraitArt
                  ? (hasVerifiedPortrait
                      ? resolved.portraitPosterUrl
                      : (hasVerifiedBackdrop ? resolved.backdropUrl : ''))
                  : (hasVerifiedBackdrop ? resolved.backdropUrl : '');
              final String primaryUrl =
                  rawPrimaryUrl.isNotEmpty && !_failedPrimaryUrls.contains(rawPrimaryUrl)
                      ? rawPrimaryUrl
                      : '';
              final Map<String, String> primaryHeaders = usePortraitArt
                  ? (hasVerifiedPortrait
                      ? resolved.portraitPosterHeaders
                      : (resolved?.backdropHeaders ?? const <String, String>{}))
                  : (resolved?.backdropHeaders ?? const <String, String>{});
              final Alignment primaryAlignment = usePortraitArt
                  ? const Alignment(0.0, -0.22)
                  : const Alignment(0.0, -0.66);
              final hasDecodedPrimaryMem =
                  primaryMemBytes != null && primaryMemBytes.isNotEmpty;

              // Portrait-only fallback on wide landscape desktop: always keep
              // mounted underneath network-loaded backdrops so Home Hero shows
              // crisp key art immediately during load and NEVER goes blank if
              // a widescreen CDN URL fails!
              final Uint8List? fallbackPortraitMem =
                  !usePortraitArt && hasVerifiedPortrait
                      ? resolved.portraitPosterMemoryBytes
                      : null;
              final String fallbackPortraitUrl = !usePortraitArt &&
                      hasVerifiedPortrait &&
                      !_failedPrimaryUrls.contains(resolved.portraitPosterUrl)
                  ? resolved.portraitPosterUrl
                  : '';
              final Map<String, String> fallbackPortraitHeaders =
                  !usePortraitArt && hasVerifiedPortrait
                      ? resolved.portraitPosterHeaders
                      : const <String, String>{};

              final Widget backdropStack = Stack(
                fit: StackFit.expand,
                children: [
                  // Layer 1A: Warm cinema ambient canopy (always underneath so
                  // there is never a harsh black flash during decode/switch)
                  Positioned.fill(
                    child: AnimatedSwitcher(
                      duration: const Duration(milliseconds: 420),
                      switchInCurve: Curves.easeOutCubic,
                      switchOutCurve: Curves.easeInCubic,
                      child: _WarmCinemaAmbientStage(
                        key: ValueKey<String>(
                          'ambient-${entry.id}-${palette.primaryGlow.toARGB32()}',
                        ),
                        palette: palette,
                      ),
                    ),
                  ),

                  // Layer 1B: Resilient fallback artwork underneath network-loaded
                  // Layer 1C (only unmounted when decoded memory bytes already paint).
                  if (!hasDecodedPrimaryMem)
                    if (usePortraitArt)
                      if (video.poster.trim().isNotEmpty ||
                          (!widget.isPrivate && video.title.trim().isNotEmpty))
                        Positioned.fill(
                          child: AnimatedSwitcher(
                            duration: const Duration(milliseconds: 360),
                            child: SizedBox.expand(
                              key: ValueKey<String>(
                                'win-hero-poster-bg-${entry.id}',
                              ),
                              child: PosterImage(
                                url: video.poster,
                                title: widget.isPrivate
                                    ? ''
                                    : CanonicalArtworkMatcher.cleanTitle(
                                        video.title,
                                        siteName: entry.site.name,
                                      ),
                                year: widget.isPrivate ? '' : video.year,
                                fit: BoxFit.cover,
                                alignment: const Alignment(0.0, -0.22),
                                highRes: true,
                                strictHighRes: false,
                                isPrivate: widget.isPrivate,
                                onBytesLoaded: (bytes) =>
                                    _extractPaletteForEntry(entry.id, bytes),
                                placeholder: const SizedBox.shrink(),
                              ),
                            ),
                          ),
                        )
                      else
                        const SizedBox.shrink()
                    else
                      Positioned.fill(
                        child: WindowsLandscapePortraitFallback(
                          key: ValueKey<String>(
                            'win-hero-portrait-fallback-${entry.id}',
                          ),
                          memBytes: fallbackPortraitMem,
                          verifiedUrl: fallbackPortraitUrl,
                          verifiedHeaders: fallbackPortraitHeaders,
                          cmsPosterUrl: video.poster,
                          title: widget.isPrivate
                              ? ''
                              : CanonicalArtworkMatcher.cleanTitle(
                                  video.title,
                                  siteName: entry.site.name,
                                ),
                          year: widget.isPrivate ? '' : video.year,
                          isPrivate: widget.isPrivate,
                          onBytesLoaded: (bytes) =>
                              _extractPaletteForEntry(entry.id, bytes),
                        ),
                      ),

                  // Layer 1C: Verified orientation-matched HD artwork
                  // (16:9 widescreen still on landscape desktop; 2:3 vertical
                  // official poster on narrow / portrait / snapped windows)
                  if (hasDecodedPrimaryMem)
                    Positioned.fill(
                      child: Image.memory(
                        primaryMemBytes,
                        key: ValueKey<String>(
                          'win-fluent-hero-bg-mem-${entry.id}-${usePortraitArt ? 'vt' : 'hz'}',
                        ),
                        fit: BoxFit.cover,
                        alignment: primaryAlignment,
                        filterQuality: FilterQuality.high,
                        gaplessPlayback: true,
                      ),
                    )
                  else if (primaryUrl.isNotEmpty)
                    Positioned.fill(
                      child: Image.network(
                        primaryUrl,
                        key: ValueKey<String>(
                          'win-fluent-hero-bg-${entry.id}-${usePortraitArt ? 'vt' : 'hz'}-$primaryUrl',
                        ),
                        headers: primaryHeaders.isEmpty ? null : primaryHeaders,
                        fit: BoxFit.cover,
                        alignment: primaryAlignment,
                        filterQuality: FilterQuality.high,
                        gaplessPlayback: true,
                        frameBuilder: (context, child, frame, wasSync) {
                          if (wasSync) return child;
                          return AnimatedOpacity(
                            opacity: frame == null ? 0.0 : 1.0,
                            duration: const Duration(milliseconds: 260),
                            curve: Curves.easeOutCubic,
                            child: child,
                          );
                        },
                        errorBuilder: (_, __, ___) {
                          _markPrimaryUrlFailed(primaryUrl);
                          return const SizedBox.shrink();
                        },
                      ),
                    ),

                  // Layer 2: Unobstructed theater readability cushions (zero blur,
                  // NO opaque bottom block — upper cinema frame shines clear
                  // while subtle top vignette keeps floating y=0 controls crisp!)
                  const Positioned.fill(
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          begin: Alignment.topCenter,
                          end: Alignment.bottomCenter,
                          colors: <Color>[
                            Color(0x700E0D0C),
                            Color(0x2A0E0D0C),
                            Color(0x000E0D0C),
                          ],
                          stops: <double>[0.0, 0.14, 0.28],
                        ),
                      ),
                    ),
                  ),
                  Positioned.fill(
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: RadialGradient(
                          center: const Alignment(-0.78, 0.84),
                          radius: 0.96,
                          colors: <Color>[
                            Color(t.dark ? 0xA80E0D0C : 0xC80E0D0C),
                            Color(t.dark ? 0x520E0D0C : 0x6A0E0D0C),
                            const Color(0x000E0D0C),
                          ],
                          stops: const <double>[0.0, 0.50, 1.0],
                        ),
                      ),
                    ),
                  ),
                  if (!widget.edgeToEdge)
                    const Positioned.fill(
                      child: DecoratedBox(
                        decoration: BoxDecoration(
                          gradient: LinearGradient(
                            begin: Alignment.bottomCenter,
                            end: Alignment.topCenter,
                            colors: <Color>[
                              Color(0xCC0E0D0C),
                              Color(0x4C0E0D0C),
                              Color(0x000E0D0C),
                            ],
                            stops: <double>[0.0, 0.34, 0.68],
                          ),
                        ),
                      ),
                    ),
                ],
              );

              return Stack(
                fit: StackFit.expand,
                children: [
                  // Leaf orientation marker so tests can verify active mode
                  // without unmounting & remounting the Hero Stack on resize.
                  SizedBox.shrink(
                    key: ValueKey<String>(
                      'win-hero-orientation-${usePortraitArt ? 'portrait' : 'landscape'}',
                    ),
                  ),
                  // Seamless GPU alpha-dissolve mask (BlendMode.dstIn, zero blur)
                  // so the bottom edge of the immersive Hero melts effortlessly
                  // into ANY backdrop gradient (dark, tinted, light, or wallpaper)
                  // with mathematically ZERO horizontal cut-off line.
                  Positioned.fill(
                    child: widget.edgeToEdge
                        ? ShaderMask(
                            key: const ValueKey('windows-hero-seamless-mask'),
                            blendMode: BlendMode.dstIn,
                            shaderCallback: (Rect bounds) =>
                                const LinearGradient(
                              begin: Alignment.topCenter,
                              end: Alignment.bottomCenter,
                              colors: <Color>[
                                Color(0xFFFFFFFF),
                                Color(0xFFFFFFFF),
                                Color(0xECFFFFFF),
                                Color(0xAEFFFFFF),
                                Color(0x54FFFFFF),
                                Color(0x16FFFFFF),
                                Color(0x00FFFFFF),
                              ],
                              stops: <double>[
                                0.0,
                                0.65,
                                0.76,
                                0.84,
                                0.91,
                                0.97,
                                1.0,
                              ],
                            ).createShader(bounds),
                            child: backdropStack,
                          )
                        : backdropStack,
                  ),

                  // Layer 3: Editorial Overlay + Bottom-Right Visual Filmstrip
                  // (kept outside dstIn alpha mask so ClearLogo, serif title,
                  // buttons, and thumbnails remain 100% crisp and opaque)
                  Padding(
                    padding: EdgeInsets.fromLTRB(
                      hPad + widget.leftOverlayClearance,
                      widget.topOverlayClearance +
                          (veryShort ? 14 : (compact ? 22 : 34)),
                      hPad,
                      veryShort
                          ? 16
                          : (widget.edgeToEdge
                              ? (compact ? 38 : 58)
                              : (compact ? 20 : 28)),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        Row(
                          crossAxisAlignment: CrossAxisAlignment.end,
                          children: [
                            Expanded(
                              child: ConstrainedBox(
                                constraints:
                                    const BoxConstraints(maxWidth: 526),
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    // Editorial champagne-gold kicker
                                    Row(
                                      children: [
                                        Container(
                                          width: 3,
                                          height: 13,
                                          decoration: BoxDecoration(
                                            color: const Color(0xFFE2BD82),
                                            borderRadius:
                                                BorderRadius.circular(2),
                                          ),
                                        ),
                                        const SizedBox(width: 9),
                                        if (entry.badge.isNotEmpty) ...[
                                          Text(
                                            entry.badge,
                                            style: const TextStyle(
                                              color: Color(0xFFE8C892),
                                              fontSize: 12,
                                              fontWeight: FontWeight.w600,
                                              letterSpacing: 0.8,
                                            ),
                                          ),
                                          if (entry.site.name.isNotEmpty)
                                            const Padding(
                                              padding: EdgeInsets.symmetric(
                                                horizontal: 8,
                                              ),
                                              child: Text(
                                                '·',
                                                style: TextStyle(
                                                  color: Color(0x66FFF7EB),
                                                  fontSize: 12,
                                                  fontWeight: FontWeight.w700,
                                                ),
                                              ),
                                            ),
                                        ],
                                        if (entry.site.name.isNotEmpty)
                                          Flexible(
                                            child: ConstrainedBox(
                                              constraints: const BoxConstraints(
                                                maxWidth: 220,
                                              ),
                                              child: Text(
                                                entry.site.name,
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                                style: const TextStyle(
                                                  color: Color(0xCCE6DFD5),
                                                  fontSize: 12,
                                                  fontWeight: FontWeight.w500,
                                                ),
                                              ),
                                            ),
                                          ),
                                      ],
                                    ),
                                    SizedBox(
                                      height:
                                          veryShort ? 6 : (compact ? 10 : 14),
                                    ),

                                    // Verified ClearLogo PNG OR refined editorial cinema lockup
                                    WindowsCinemaTitleArt(
                                      title: video.title,
                                      siteName: entry.site.name,
                                      semanticsKeySuffix: entry.id,
                                      clearLogoPngBytes:
                                          resolved?.clearLogoPngBytes,
                                      clearLogoDarkInk:
                                          resolved?.clearLogoDarkInk ?? false,
                                      clearLogoIsLocalized:
                                          resolved?.clearLogoIsLocalized ?? true,
                                      maxLogoHeight:
                                          veryShort ? 38 : (compact ? 68 : 104),
                                      maxLogoWidth:
                                          math.min(480, box.maxWidth * 0.54),
                                      fontSize: veryShort
                                          ? 22
                                          : (compact ? 28 : 44),
                                      maxLines: veryShort ? 1 : 2,
                                    ),

                                    if (metaTokens.isNotEmpty) ...[
                                      SizedBox(height: veryShort ? 4 : 10),
                                      WindowsCinemaMetadata(metaTokens, compact: veryShort),
                                    ],

                                    if (availableContentH >= 256) ...[
                                      SizedBox(height: veryShort ? 4 : 10),
                                      ConstrainedBox(
                                        constraints:
                                            const BoxConstraints(maxWidth: 520),
                                        child: Text(
                                          _cleanSynopsis(video),
                                          maxLines:
                                              veryShort ? 1 : (compact ? 2 : 2),
                                          overflow: TextOverflow.ellipsis,
                                          style: const TextStyle(
                                            color: Color(0xCCE2DBD0),
                                            fontSize: 13.5,
                                            height: 1.56,
                                            shadows: <Shadow>[
                                              Shadow(
                                                color: Color(0x88000000),
                                                blurRadius: 8,
                                              ),
                                            ],
                                          ),
                                        ),
                                      ),
                                    ],

                                    SizedBox(
                                      height:
                                          veryShort ? 10 : (compact ? 16 : 22),
                                    ),

                                    // Luminous Warm Ivory Cinema CTA + translucent secondary actions
                                    Wrap(
                                      spacing: 10,
                                      runSpacing: 8,
                                      crossAxisAlignment:
                                          WrapCrossAlignment.center,
                                      children: [
                                        WindowsCinemaAction(
                                          label: '立即播放',
                                          key: const ValueKey(
                                            'win-hero-play-btn',
                                          ),
                                          icon: CupertinoIcons.play_fill,
                                          primary: true,
                                          onPressed: () =>
                                              widget.onPlay(entry),
                                        ),
                                        WindowsCinemaAction(
                                          key: const ValueKey(
                                            'win-hero-detail-btn',
                                          ),
                                          label: '影片详情',
                                          icon: CupertinoIcons.info_circle,
                                          onPressed: () =>
                                              widget.onOpenDetail(entry),
                                        ),
                                        _HeroIconCircleButton(
                                          key: const ValueKey(
                                            'win-hero-fav-btn',
                                          ),
                                          tooltip: isFav ? '取消收藏' : '加入收藏',
                                          icon: isFav
                                              ? CupertinoIcons.heart_fill
                                              : CupertinoIcons.heart,
                                          active: isFav,
                                          onPressed: () =>
                                              widget.onToggleFavorite(entry),
                                        ),
                                      ],
                                    ),

                                    // Compact pill selector when window is narrow/short
                                    if (widget.entries.length > 1 &&
                                        !showVisualThumbStrip) ...[
                                      SizedBox(height: veryShort ? 8 : 14),
                                      _HeroFilmstripSelector(
                                        entries: widget.entries,
                                        selectedIndex: _safeIndex,
                                        onSelect: _selectIndex,
                                      ),
                                    ],
                                  ],
                                ),
                              ),
                            ),

                            // Bottom-right immersive visual thumbnail filmstrip switcher
                            if (showVisualThumbStrip) ...[
                              const SizedBox(width: 24),
                              _HeroVisualThumbStrip(
                                entries: widget.entries,
                                selectedIndex: _safeIndex,
                                isPrivate: widget.isPrivate,
                                onSelect: _selectIndex,
                              ),
                            ],
                          ],
                        ),
                      ],
                    ),
                  ),
                ],
              );
            },
          ),
        ),
      ),
    );
  }
}

class _CinemaAmbientPalette {
  final Color primaryGlow;
  final Color secondaryGlow;
  final Color deepBase;

  const _CinemaAmbientPalette({
    required this.primaryGlow,
    required this.secondaryGlow,
    required this.deepBase,
  });

  static const List<_CinemaAmbientPalette> _presets = <_CinemaAmbientPalette>[
    _CinemaAmbientPalette(
      primaryGlow: Color(0xFF5A252C),
      secondaryGlow: Color(0xFF3E261B),
      deepBase: Color(0xFF130F0E),
    ),
    _CinemaAmbientPalette(
      primaryGlow: Color(0xFF5A3B1E),
      secondaryGlow: Color(0xFF342218),
      deepBase: Color(0xFF13100D),
    ),
    _CinemaAmbientPalette(
      primaryGlow: Color(0xFF1F4238),
      secondaryGlow: Color(0xFF2F2A1E),
      deepBase: Color(0xFF0E1311),
    ),
    _CinemaAmbientPalette(
      primaryGlow: Color(0xFF42284D),
      secondaryGlow: Color(0xFF3A2329),
      deepBase: Color(0xFF120F15),
    ),
    _CinemaAmbientPalette(
      primaryGlow: Color(0xFF5B3120),
      secondaryGlow: Color(0xFF3A2720),
      deepBase: Color(0xFF14100E),
    ),
    _CinemaAmbientPalette(
      primaryGlow: Color(0xFF4E3921),
      secondaryGlow: Color(0xFF332318),
      deepBase: Color(0xFF120F0D),
    ),
  ];

  static _CinemaAmbientPalette forSeed(String seed) {
    return _presets[seed.hashCode.abs() % _presets.length];
  }

  /// Extracts a cinema-safe, warm-harmonized ambient glow palette directly
  /// from real poster image bytes using a tiny 24x24 GPU-friendly decode.
  static Future<_CinemaAmbientPalette?> extractFromImageBytes(
    Uint8List bytes,
  ) async {
    ui.Codec? codec;
    ui.Image? image;
    try {
      codec = await ui.instantiateImageCodec(
        bytes,
        targetWidth: 24,
        targetHeight: 24,
      );
      final frame = await codec.getNextFrame();
      image = frame.image;
      final byteData = await image.toByteData(
        format: ui.ImageByteFormat.rawRgba,
      );
      if (byteData == null) return null;
      final rgba = byteData.buffer.asUint8List();
      double weightedR = 0;
      double weightedG = 0;
      double weightedB = 0;
      double totalWeight = 0;
      double bestSatScore = -1;
      Color? vibrantColor;

      for (var i = 0; i + 3 < rgba.length; i += 4) {
        final a = rgba[i + 3];
        if (a < 180) continue;
        final r = rgba[i];
        final g = rgba[i + 1];
        final b = rgba[i + 2];
        final hsl = HSLColor.fromColor(Color.fromARGB(255, r, g, b));
        if (hsl.lightness < 0.08 || hsl.lightness > 0.92) continue;
        final w = 0.25 + hsl.saturation * 1.4;
        weightedR += r * w;
        weightedG += g * w;
        weightedB += b * w;
        totalWeight += w;
        final satScore =
            hsl.saturation * (1.0 - (hsl.lightness - 0.45).abs() * 1.3);
        if (satScore > bestSatScore && hsl.saturation >= 0.22) {
          bestSatScore = satScore;
          vibrantColor = Color.fromARGB(255, r, g, b);
        }
      }
      if (totalWeight <= 0) return null;
      final avgColor = Color.fromARGB(
        255,
        (weightedR / totalWeight).round().clamp(0, 255),
        (weightedG / totalWeight).round().clamp(0, 255),
        (weightedB / totalWeight).round().clamp(0, 255),
      );
      final primaryHsl = HSLColor.fromColor(vibrantColor ?? avgColor);
      final secondaryHsl = HSLColor.fromColor(avgColor);
      final primaryGlow = primaryHsl
          .withSaturation(primaryHsl.saturation.clamp(0.28, 0.56))
          .withLightness(primaryHsl.lightness.clamp(0.24, 0.34))
          .toColor();
      final secondaryGlow = secondaryHsl
          .withSaturation(secondaryHsl.saturation.clamp(0.20, 0.44))
          .withLightness(secondaryHsl.lightness.clamp(0.16, 0.24))
          .toColor();
      final deepBase = primaryHsl
          .withSaturation(primaryHsl.saturation.clamp(0.12, 0.28))
          .withLightness(0.075)
          .toColor();
      return _CinemaAmbientPalette(
        primaryGlow: primaryGlow,
        secondaryGlow: secondaryGlow,
        deepBase: deepBase,
      );
    } catch (_) {
      return null;
    } finally {
      image?.dispose();
      codec?.dispose();
    }
  }
}

/// Multi-layered pure-GPU warm cinema canopy glow (zero runtime blur).
class _WarmCinemaAmbientStage extends StatelessWidget {
  final _CinemaAmbientPalette palette;

  const _WarmCinemaAmbientStage({super.key, required this.palette});

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: BoxDecoration(color: palette.deepBase),
      child: Stack(
        fit: StackFit.expand,
        children: [
          DecoratedBox(
            decoration: BoxDecoration(
              gradient: RadialGradient(
                center: const Alignment(0.72, -0.22),
                radius: 1.15,
                colors: <Color>[
                  palette.primaryGlow.withValues(alpha: 0.92),
                  palette.primaryGlow.withValues(alpha: 0.36),
                  palette.deepBase.withValues(alpha: 0.0),
                ],
                stops: const <double>[0.0, 0.48, 1.0],
              ),
            ),
          ),
          DecoratedBox(
            decoration: BoxDecoration(
              gradient: RadialGradient(
                center: const Alignment(-0.55, 0.85),
                radius: 1.05,
                colors: <Color>[
                  palette.secondaryGlow.withValues(alpha: 0.55),
                  palette.deepBase.withValues(alpha: 0.0),
                ],
                stops: const <double>[0.0, 1.0],
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Sleek bottom-right visual thumbnail filmstrip switcher for wide Hero stage.
class _HeroVisualThumbStrip extends StatelessWidget {
  final List<WindowsHeroEntry> entries;
  final int selectedIndex;
  final bool isPrivate;
  final ValueChanged<int> onSelect;

  const _HeroVisualThumbStrip({
    required this.entries,
    required this.selectedIndex,
    required this.isPrivate,
    required this.onSelect,
  });

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        for (var i = 0; i < entries.length; i++) ...[
          if (i > 0) const SizedBox(width: 8),
          _HeroVisualThumbCard(
            key: ValueKey<String>('win-hero-dot-$i'),
            entry: entries[i],
            selected: i == selectedIndex,
            isPrivate: isPrivate,
            onTap: () => onSelect(i),
          ),
        ],
      ],
    );
  }
}

class _HeroVisualThumbCard extends StatefulWidget {
  final WindowsHeroEntry entry;
  final bool selected;
  final bool isPrivate;
  final VoidCallback onTap;

  const _HeroVisualThumbCard({
    super.key,
    required this.entry,
    required this.selected,
    required this.isPrivate,
    required this.onTap,
  });

  @override
  State<_HeroVisualThumbCard> createState() => _HeroVisualThumbCardState();
}

class _HeroVisualThumbCardState extends State<_HeroVisualThumbCard> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final active = widget.selected;
    final cleanThumbTitle = CanonicalArtworkMatcher.cleanTitle(
      widget.entry.video.title,
      siteName: widget.entry.site.name,
    );
    final effectiveThumbTitle = cleanThumbTitle.isNotEmpty
        ? cleanThumbTitle
        : widget.entry.video.title;
    return Tooltip(
      message: effectiveThumbTitle,
      waitDuration: const Duration(milliseconds: 300),
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap,
          child: AnimatedContainer(
            duration: WinFluentTokens.standardMotion,
            curve: WinFluentTokens.crispCurve,
            width: active ? 96 : 68,
            height: 46,
            decoration: BoxDecoration(
              color: const Color(0xFF1A1714),
              borderRadius: BorderRadius.circular(8),
              border: Border.all(
                color: active
                    ? const Color(0xFFE8C892)
                    : (_hovered
                        ? const Color(0x66FFF7EB)
                        : const Color(0x28FFF7EB)),
                width: active ? 1.8 : 1.0,
              ),
              boxShadow: active && WinFluentTokens.of(context).dark
                  ? const <BoxShadow>[
                      BoxShadow(
                        color: Color(0x70000000),
                        blurRadius: 12,
                        offset: Offset(0, 4),
                      ),
                    ]
                  : null,
            ),
            clipBehavior: Clip.antiAlias,
            child: Stack(
              fit: StackFit.expand,
              children: [
                Opacity(
                  opacity: active ? 1.0 : (_hovered ? 0.85 : 0.60),
                  child: PosterImage(
                    url: widget.entry.video.poster,
                    title: widget.isPrivate ? '' : effectiveThumbTitle,
                    year: widget.isPrivate ? '' : widget.entry.video.year,
                    fit: BoxFit.cover,
                    alignment: const Alignment(0.0, -0.25),
                    isPrivate: widget.isPrivate,
                    placeholder: const ColoredBox(color: Color(0xFF1D1A17)),
                  ),
                ),
                const Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  height: 22,
                  child: DecoratedBox(
                    decoration: BoxDecoration(
                      gradient: LinearGradient(
                        begin: Alignment.bottomCenter,
                        end: Alignment.topCenter,
                        colors: <Color>[
                          Color(0xD80E0C0A),
                          Color(0x000E0C0A),
                        ],
                      ),
                    ),
                  ),
                ),
                if (active)
                  Positioned(
                    left: 5,
                    right: 5,
                    bottom: 3,
                    child: Text(
                      effectiveThumbTitle,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        color: Color(0xFFFAF6F0),
                        fontSize: 9.5,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Shared by the home spotlight and the detail header.
class WindowsCinemaMetadata extends StatelessWidget {
  final List<String> entries;
  final bool compact;
  const WindowsCinemaMetadata(this.entries, {super.key, this.compact = false});

  @override
  Widget build(BuildContext context) => Text.rich(
    TextSpan(children: [
      for (var i = 0; i < entries.length; i++) ...[
        if (i > 0) const TextSpan(text: '   /   ', style: TextStyle(color: Color(0x80E8C892))),
        TextSpan(
          text: entries[i],
          style: i == 0 ? const TextStyle(
              color: Color(0xFFF4D4A0), fontWeight: FontWeight.w600) : null,
        ),
      ],
    ]),
    maxLines: 1,
    overflow: TextOverflow.ellipsis,
    style: TextStyle(color: const Color(0xFFF1ECE5), fontSize: compact ? 12 : 13,
        fontWeight: FontWeight.w500, height: 1.4),
  );
}

class WindowsCinemaAction extends StatelessWidget {
  const WindowsCinemaAction({super.key, required this.label, required this.icon,
    required this.onPressed, this.active = false, this.primary = false});
  final String label;
  final IconData icon;
  final VoidCallback? onPressed;
  final bool active, primary;

  @override
  Widget build(BuildContext context) {
    const ivory = Color(0xFFF7F2E9);
    final foreground = primary ? const Color(0xFF181512) :
        active ? const Color(0xFFF4D29D) : ivory;
    return TextButton.icon(
      onPressed: onPressed,
      style: TextButton.styleFrom(
        minimumSize: const Size(0, 40),
        visualDensity: VisualDensity.standard,
        tapTargetSize: MaterialTapTargetSize.shrinkWrap,
        padding: EdgeInsets.symmetric(horizontal: primary ? 21 : 15),
        foregroundColor: foreground,
        disabledForegroundColor: const Color(0xBBFFFFFF),
        backgroundColor: primary ? ivory : active ? const Color(0xEB392D20) : const Color(0xDC1D1A18),
        disabledBackgroundColor: const Color(0xCC282420),
        overlayColor: foreground,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
        side: BorderSide(color: primary ? const Color(0xFAFFFFFF) :
            active ? const Color(0x99E2BD82) : const Color(0x38FFF7EB)),
        textStyle: Theme.of(context).textTheme.labelLarge?.copyWith(fontSize: 13.5,fontWeight: primary ? FontWeight.w700 : FontWeight.w500),
      ),
      icon: Icon(icon,size: 16),
      label: Text(label, maxLines: 1,overflow: TextOverflow.ellipsis),
    );
  }
}

class _HeroIconCircleButton extends StatefulWidget {
  final String tooltip;
  final IconData icon;
  final bool active;
  final VoidCallback onPressed;

  const _HeroIconCircleButton({
    super.key,
    required this.tooltip,
    required this.icon,
    required this.active,
    required this.onPressed,
  });

  @override
  State<_HeroIconCircleButton> createState() => _HeroIconCircleButtonState();
}

class _HeroIconCircleButtonState extends State<_HeroIconCircleButton> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    return Tooltip(
      message: widget.tooltip,
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onPressed,
          child: AnimatedContainer(
            duration: WinFluentTokens.fastMotion,
            width: 40,
            height: 40,
            alignment: Alignment.center,
            decoration: BoxDecoration(
              color: widget.active
                  ? const Color(0xEB352B1E)
                  : (_hovered
                      ? const Color(0xF52C2926)
                      : const Color(0xEB1F1D1B)),
              borderRadius: BorderRadius.circular(8),
              border: Border.all(
                color: widget.active
                    ? const Color(0x88E2BD82)
                    : (_hovered
                        ? const Color(0x4DFFF7EB)
                        : const Color(0x2EFFF7EB)),
                width: 1,
              ),
            ),
            child: Icon(
              widget.icon,
              size: 16,
              color: widget.active
                  ? const Color(0xFFE8C892)
                  : const Color(0xFFF5F0E8),
            ),
          ),
        ),
      ),
    );
  }
}

/// Compact pill selector for narrow/short Hero layouts.
class _HeroFilmstripSelector extends StatelessWidget {
  final List<WindowsHeroEntry> entries;
  final int selectedIndex;
  final ValueChanged<int> onSelect;

  const _HeroFilmstripSelector({
    required this.entries,
    required this.selectedIndex,
    required this.onSelect,
  });

  @override
  Widget build(BuildContext context) {
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (var i = 0; i < entries.length; i++) ...[
            if (i > 0) const SizedBox(width: 8),
            _HeroFilmstripDot(
              key: ValueKey<String>('win-hero-dot-$i'),
              title: CanonicalArtworkMatcher.cleanTitle(
                entries[i].video.title,
                siteName: entries[i].site.name,
              ).isNotEmpty
                  ? CanonicalArtworkMatcher.cleanTitle(
                      entries[i].video.title,
                      siteName: entries[i].site.name,
                    )
                  : entries[i].video.title,
              selected: i == selectedIndex,
              onTap: () => onSelect(i),
            ),
          ],
        ],
      ),
    );
  }
}

class _HeroFilmstripDot extends StatefulWidget {
  final String title;
  final bool selected;
  final VoidCallback onTap;

  const _HeroFilmstripDot({
    super.key,
    required this.title,
    required this.selected,
    required this.onTap,
  });

  @override
  State<_HeroFilmstripDot> createState() => _HeroFilmstripDotState();
}

class _HeroFilmstripDotState extends State<_HeroFilmstripDot> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    return Tooltip(
      message: widget.title,
      waitDuration: const Duration(milliseconds: 350),
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap,
          child: AnimatedContainer(
            duration: WinFluentTokens.standardMotion,
            curve: WinFluentTokens.crispCurve,
            padding: EdgeInsets.symmetric(
              horizontal: widget.selected ? 11 : 7,
              vertical: 5,
            ),
            decoration: BoxDecoration(
              color: widget.selected
                  ? const Color(0x28E2BD82)
                  : (_hovered
                      ? const Color(0x1CFFF7EB)
                      : const Color(0x10FFF7EB)),
              borderRadius: BorderRadius.circular(999),
              border: Border.all(
                color: widget.selected
                    ? const Color(0x55E2BD82)
                    : Colors.transparent,
                width: 1,
              ),
            ),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                AnimatedContainer(
                  duration: WinFluentTokens.fastMotion,
                  width: widget.selected ? 16 : 6,
                  height: 4,
                  decoration: BoxDecoration(
                    color: widget.selected
                        ? const Color(0xFFE8C892)
                        : const Color(0x66FFF7EB),
                    borderRadius: BorderRadius.circular(2),
                  ),
                ),
                if (widget.selected) ...[
                  const SizedBox(width: 7),
                  ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 112),
                    child: Text(
                      widget.title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        color: Color(0xFFF3DEC0),
                        fontSize: 11,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Renders a crisp, unboxed, left-feathered vertical key-art composition across
/// the right ~64% of a widescreen desktop Hero when a show has no 16:9 still
/// yet. Prevents the 6-7x blurry magnification & head-chopping of stretching a
/// small portrait thumbnail full-width, while preserving an edge-to-edge
/// theater aesthetic (0 frames, 0 borders, 0 runtime blur).
class WindowsLandscapePortraitFallback extends StatelessWidget {
  final Uint8List? memBytes;
  final String verifiedUrl;
  final Map<String, String> verifiedHeaders;
  final String cmsPosterUrl;
  final String title;
  final String year;
  final bool isPrivate;
  final ValueChanged<Uint8List>? onBytesLoaded;

  const WindowsLandscapePortraitFallback({
    super.key,
    this.memBytes,
    this.verifiedUrl = '',
    this.verifiedHeaders = const <String, String>{},
    this.cmsPosterUrl = '',
    this.title = '',
    this.year = '',
    this.isPrivate = false,
    this.onBytesLoaded,
  });

  @override
  Widget build(BuildContext context) {
    final hasMem = memBytes != null && memBytes!.isNotEmpty;
    final hasVerified = verifiedUrl.trim().isNotEmpty;
    final hasCms = cmsPosterUrl.trim().isNotEmpty;
    if (!hasMem && !hasVerified && !hasCms && title.trim().isEmpty) {
      return const SizedBox.shrink();
    }

    final Widget art;
    if (hasMem) {
      art = Image.memory(
        memBytes!,
        fit: BoxFit.cover,
        alignment: const Alignment(0.0, -0.78),
        filterQuality: FilterQuality.medium,
        gaplessPlayback: true,
      );
    } else if (hasVerified) {
      var u = verifiedUrl.trim();
      if (u.contains('img9.doubanio.com')) {
        u = u.replaceFirst('img9.doubanio.com', 'img3.doubanio.com');
      }
      final headers = verifiedHeaders.isNotEmpty
          ? verifiedHeaders
          : (u.toLowerCase().contains('doubanio.com')
              ? const <String, String>{
                  'Referer': 'https://m.douban.com/',
                  'User-Agent':
                      'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15',
                }
              : const <String, String>{});
      art = Image.network(
        u,
        headers: headers.isEmpty ? null : headers,
        fit: BoxFit.cover,
        alignment: const Alignment(0.0, -0.78),
        filterQuality: FilterQuality.medium,
        gaplessPlayback: true,
        errorBuilder: (_, __, ___) => _cmsPoster(),
      );
    } else {
      art = _cmsPoster();
    }

    return LayoutBuilder(
      builder: (context, box) {
        // Keep a portrait-faithful aspect (~0.78 of stage height, capped at 52%
        // of wide stage width) on the right so vertical key art never zooms
        // 2.5x or chops top titles/faces while a 16:9 backdrop is unavailable.
        final double maxAllowedW = math.max(240.0, box.maxWidth * 0.52);
        final double artWidth =
            (box.maxHeight * 0.78).clamp(math.min(240.0, maxAllowedW), maxAllowedW);
        return Align(
          alignment: Alignment.centerRight,
          child: SizedBox(
            width: artWidth,
            height: box.maxHeight,
            child: ShaderMask(
              blendMode: BlendMode.dstIn,
              shaderCallback: (Rect bounds) => const LinearGradient(
                begin: Alignment.centerLeft,
                end: Alignment.centerRight,
                colors: <Color>[
                  Color(0x00FFFFFF),
                  Color(0x66FFFFFF),
                  Color(0xD8FFFFFF),
                  Color(0xFFFFFFFF),
                ],
                stops: <double>[0.0, 0.18, 0.36, 0.54],
              ).createShader(bounds),
              child: art,
            ),
          ),
        );
      },
    );
  }

  Widget _cmsPoster() {
    if (cmsPosterUrl.trim().isEmpty && (isPrivate || title.trim().isEmpty)) {
      return const SizedBox.shrink();
    }
    return PosterImage(
      url: cmsPosterUrl,
      title: isPrivate ? '' : title,
      year: isPrivate ? '' : year,
      fit: BoxFit.cover,
      alignment: const Alignment(0.0, -0.78),
      highRes: true,
      strictHighRes: false,
      isPrivate: isPrivate,
      onBytesLoaded: onBytesLoaded,
      placeholder: const SizedBox.shrink(),
    );
  }
}
