// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:ui' show ImageFilter;

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../windows_appearance.dart';

/// Windows 11 Ceramic & Frosted-Glass design tokens.
///
/// Material Language (**温润陶瓷 + 细磨砂毛玻璃**):
/// - **Primary Structural Surfaces (`WinFluentSurface`, `WinPanel`, cards, rows)**:
///   Solid satin kiln-fired porcelain/ceramic with subtle top-to-bottom glaze
///   gradient, fine `1px` porcelain rim, grounded physical contact shadows, and
///   **zero `BackdropFilter`** so dense grids scroll at locked 60/120/144fps.
/// - **Floating Overlay Chrome (`WinFrostedCeramic` — nav capsules, `Ctrl+F`
///   floating search, modal dialogs, scrolled title bar, player HUD/popovers)**:
///   Subtle matte frosted glass (`BackdropFilter` sigma 14–16) layered beneath
///   high-density satin ceramic glaze (`82–88%` opacity) with crisp `1px` kiln
///   border and zero glossy liquid-glass specular arcs.
@immutable
class WinFluentTokens {
  final bool dark;
  final Color shellCanvas;
  final Color stageCanvas;
  final Color cardSurface;
  final Color cardHover;
  final Color elevatedSurface;
  final Color controlFill;
  final Color controlHover;
  final Color strokeSubtle;
  final Color strokeStrong;
  final Color accent;
  final Color accentMuted;
  final Color accentForeground;
  final Color ctaFill;
  final Color ctaForeground;
  final Color inkPrimary;
  final Color inkSecondary;
  final Color inkTertiary;
  final Color success;
  final Color warning;
  final Color danger;

  const WinFluentTokens({
    required this.dark,
    required this.shellCanvas,
    required this.stageCanvas,
    required this.cardSurface,
    required this.cardHover,
    required this.elevatedSurface,
    required this.controlFill,
    required this.controlHover,
    required this.strokeSubtle,
    required this.strokeStrong,
    required this.accent,
    required this.accentMuted,
    required this.accentForeground,
    required this.ctaFill,
    required this.ctaForeground,
    required this.inkPrimary,
    required this.inkSecondary,
    required this.inkTertiary,
    required this.success,
    required this.warning,
    required this.danger,
  });

  static const double radiusControl = 10.0;
  static const double radiusCard = 14.0;
  static const double radiusPoster = 12.0;
  static const double radiusPanel = 16.0;
  static const double radiusStage = 16.0;

  static const Duration fastMotion = Duration(milliseconds: 120);
  static const Duration standardMotion = Duration(milliseconds: 180);
  static const Curve crispCurve = Curves.easeOutCubic;

  /// Warm Obsidian Cinema Gallery palette — atmospheric, velvety dark charcoal
  /// with brushed champagne-gold accents and luminous warm ivory primary CTAs.
  static const WinFluentTokens darkTokens = WinFluentTokens(
    dark: true,
    shellCanvas: Color(0xFF0E0D0C),
    stageCanvas: Color(0xFF11100F),
    cardSurface: Color(0xFF181614),
    cardHover: Color(0xFF221F1C),
    elevatedSurface: Color(0xFF1E1B18),
    controlFill: Color(0xFF1D1A17),
    controlHover: Color(0xFF292521),
    strokeSubtle: Color(0x0EFFF7EB),
    strokeStrong: Color(0x1EFFF7EB),
    accent: Color(0xFFE2BD82),
    accentMuted: Color(0x22E2BD82),
    accentForeground: Color(0xFF161310),
    ctaFill: Color(0xFFF5F0E8),
    ctaForeground: Color(0xFF141210),
    inkPrimary: Color(0xFFF5F1EB),
    inkSecondary: Color(0xFFA89F94),
    inkTertiary: Color(0xFF746D64),
    success: Color(0xFF52C896),
    warning: Color(0xFFE5AD5B),
    danger: Color(0xFFE06C65),
  );

  /// Warm Alabaster Paper Gallery palette — editorial cream surfaces with
  /// antique bronze-gold highlights and espresso ink.
  static const WinFluentTokens lightTokens = WinFluentTokens(
    dark: false,
    shellCanvas: Color(0xFFF3EFE8),
    stageCanvas: Color(0xFFF8F5F0),
    cardSurface: Color(0xFFFDFBF8),
    cardHover: Color(0xFFF2ECE3),
    elevatedSurface: Color(0xFFFFFFFF),
    controlFill: Color(0xFFECE6DD),
    controlHover: Color(0xFFE2DACF),
    strokeSubtle: Color(0x121F1914),
    strokeStrong: Color(0x221F1914),
    accent: Color(0xFF9A6B2F),
    accentMuted: Color(0x1A9A6B2F),
    accentForeground: Color(0xFFFFFFFF),
    ctaFill: Color(0xFF1E1A17),
    ctaForeground: Color(0xFFFAF6F0),
    inkPrimary: Color(0xFF1E1A17),
    inkSecondary: Color(0xFF635A50),
    inkTertiary: Color(0xFF8F8579),
    success: Color(0xFF21875E),
    warning: Color(0xFFB8761A),
    danger: Color(0xFFC4453E),
  );

  static WinFluentTokens of(BuildContext context) {
    final isDark = winDark(context);
    return isDark ? darkTokens : lightTokens;
  }

  /// Satin ceramic (温润陶瓷) surface decoration with directional porcelain
  /// glaze gradient, kiln-fired 1px rim, and physical contact shadow (0 blur).
  static BoxDecoration ceramicDecoration({
    required bool dark,
    double radius = radiusPanel,
    bool elevated = false,
    Color? color,
    Color? borderColor,
  }) {
    final glazeTop = color ??
        (dark
            ? (elevated ? const Color(0xFF262320) : const Color(0xFF1F1D1A))
            : (elevated ? const Color(0xFFFFFFFF) : const Color(0xFFFFFEFC)));
    final glazeBottom = color ??
        (dark
            ? (elevated ? const Color(0xFF1B1917) : const Color(0xFF171513))
            : (elevated ? const Color(0xFFF6F1E9) : const Color(0xFFF8F4ED)));
    final rim = borderColor ??
        (dark
            ? (elevated ? const Color(0x2AFFF5E6) : const Color(0x1CFFF5E6))
            : (elevated ? const Color(0x261F1914) : const Color(0x181F1914)));
    return BoxDecoration(
      color: glazeBottom,
      gradient: LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        colors: <Color>[glazeTop, glazeBottom],
      ),
      borderRadius: BorderRadius.circular(radius),
      border: Border.all(color: rim, width: 1.0),
      boxShadow: !dark ? null : elevated
          ? <BoxShadow>[
              BoxShadow(
                color: Colors.black.withValues(alpha: dark ? 0.42 : 0.09),
                blurRadius: 22,
                offset: const Offset(0, 9),
              ),
              BoxShadow(
                color: Colors.black.withValues(alpha: dark ? 0.24 : 0.05),
                blurRadius: 4,
                offset: const Offset(0, 1.5),
              ),
            ]
          : <BoxShadow>[
              BoxShadow(
                color: Colors.black.withValues(alpha: dark ? 0.20 : 0.045),
                blurRadius: 8,
                offset: const Offset(0, 2),
              ),
            ],
    );
  }

  static double stagePadding(double width) {
    if (width >= 1440) return 28.0;
    if (width >= 1040) return 22.0;
    return 16.0;
  }
}

/// Frosted Ceramic (**陶瓷 + 细磨砂毛玻璃**) floating chrome surface.
///
/// Combines a restrained matte frosted-glass backdrop blur (`sigma 14–16`) with
/// a high-density satin porcelain/kiln glaze gradient, subtle top satin edge,
/// crisp 1px rim, and grounded contact shadow — completely replacing glossy
/// iOS Liquid Glass bubbles on Windows floating overlays.
class WinFrostedCeramic extends StatelessWidget {
  final Widget child;
  final double radius;
  final bool? darkOverride;
  final double blurSigma;
  final EdgeInsetsGeometry? padding;
  final Color? borderColor;
  final double borderWidth;
  final bool elevated;
  final double? width;
  final double? height;

  const WinFrostedCeramic({
    super.key,
    required this.child,
    this.radius = WinFluentTokens.radiusPanel,
    this.darkOverride,
    this.blurSigma = 15.0,
    this.padding,
    this.borderColor,
    this.borderWidth = 1.0,
    this.elevated = true,
    this.width,
    this.height,
  });

  @override
  Widget build(BuildContext context) {
    final isDark = darkOverride ?? winDark(context);
    final borderRadius = BorderRadius.circular(radius);
    final glazeTop = isDark ? const Color(0xD824211E) : const Color(0xE4FFFDF9);
    final glazeBottom =
        isDark ? const Color(0xE8171513) : const Color(0xEEF4EFE7);
    final rim = borderColor ??
        (isDark ? const Color(0x2EFFF5E6) : const Color(0x241F1914));
    final topEdgeSheen =
        isDark ? const Color(0x18FFFFFF) : const Color(0xB8FFFFFF);

    Widget content = child;
    if (padding != null) {
      content = Padding(padding: padding!, child: content);
    }

    return Container(
      width: width,
      height: height,
      decoration: BoxDecoration(
        borderRadius: borderRadius,
        boxShadow: elevated && isDark && winDark(context)
            ? <BoxShadow>[
                BoxShadow(
                  color: Colors.black.withValues(alpha: isDark ? 0.46 : 0.13),
                  blurRadius: 26,
                  offset: const Offset(0, 10),
                ),
                BoxShadow(
                  color: Colors.black.withValues(alpha: isDark ? 0.24 : 0.06),
                  blurRadius: 5,
                  offset: const Offset(0, 2),
                ),
              ]
            : null,
      ),
      child: ClipRRect(
        borderRadius: borderRadius,
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: blurSigma, sigmaY: blurSigma),
          child: DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: <Color>[glazeTop, glazeBottom],
              ),
              borderRadius: borderRadius,
              border: Border.all(color: rim, width: borderWidth),
            ),
            child: Stack(
              fit: StackFit.passthrough,
              children: [
                Material(type: MaterialType.transparency, child: content),
                if (!isDark)
                  Positioned(
                    bottom: 1, left: radius * .65, right: radius * .65,
                    height: 1,
                    child: const IgnorePointer(child: ColoredBox(color: Color(0x140F0D09))),
                  ),
                Positioned(
                  top: 0,
                  left: radius * 0.4,
                  right: radius * 0.4,
                  height: 1.0,
                  child: IgnorePointer(
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          colors: <Color>[
                            topEdgeSheen.withValues(alpha: 0.0),
                            topEdgeSheen,
                            topEdgeSheen.withValues(alpha: 0.0),
                          ],
                        ),
                      ),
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

/// Crisp satin ceramic surface container with zero `BackdropFilter`.
class WinFluentSurface extends StatelessWidget {
  final Widget child;
  final EdgeInsetsGeometry padding;
  final double radius;
  final bool elevated;
  final Color? color;
  final Color? borderColor;

  const WinFluentSurface({
    super.key,
    required this.child,
    this.padding = const EdgeInsets.all(16),
    this.radius = WinFluentTokens.radiusPanel,
    this.elevated = false,
    this.color,
    this.borderColor,
  });

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    return Container(
      padding: padding,
      decoration: WinFluentTokens.ceramicDecoration(
        dark: t.dark,
        radius: radius,
        elevated: elevated,
        color: color,
        borderColor: borderColor,
      ),
      child: Material(type: MaterialType.transparency, child: child),
    );
  }
}

/// WinUI 3 Fluent action button (primary accent, subtle control fill, or ghost).
class WinFluentButton extends StatefulWidget {
  final String label;
  final IconData? icon;
  final VoidCallback? onPressed;
  final bool primary;
  final bool cinemaCta;
  final bool cinemaCtaOnDark;
  final bool selected;
  final bool compact;
  final bool danger;

  const WinFluentButton(
    this.label, {
    super.key,
    required this.onPressed,
    this.icon,
    this.primary = false,
    this.cinemaCta = false,
    this.cinemaCtaOnDark = false,
    this.selected = false,
    this.compact = false,
    this.danger = false,
  });

  @override
  State<WinFluentButton> createState() => _WinFluentButtonState();
}

class _WinFluentButtonState extends State<WinFluentButton> {
  bool _hovered = false;
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final enabled = widget.onPressed != null;

    Color bg;
    Color fg;
    Color border;

    if (!enabled) {
      bg = t.controlFill.withValues(alpha: 0.55);
      fg = t.inkTertiary;
      border = Colors.transparent;
    } else if (widget.cinemaCta) {
      final fill =
          widget.cinemaCtaOnDark ? const Color(0xFFF5F0E8) : t.ctaFill;
      final hoverFill =
          widget.cinemaCtaOnDark ? const Color(0xFFFFFFFF) : (t.dark ? const Color(0xFFFFFFFF) : const Color(0xFF2D2722));
      bg = _pressed
          ? fill.withValues(alpha: 0.86)
          : (_hovered ? hoverFill : fill);
      fg = widget.cinemaCtaOnDark ? const Color(0xFF141210) : t.ctaForeground;
      border = Colors.transparent;
    } else if (widget.primary) {
      bg = _pressed
          ? t.accent.withValues(alpha: 0.82)
          : (_hovered ? t.accent.withValues(alpha: 0.92) : t.accent);
      fg = t.accentForeground;
      border = Colors.transparent;
    } else if (widget.danger) {
      bg = _pressed
          ? t.danger.withValues(alpha: 0.26)
          : (_hovered
              ? t.danger.withValues(alpha: 0.18)
              : t.danger.withValues(alpha: 0.11));
      fg = t.danger;
      border = t.danger.withValues(alpha: 0.26);
    } else if (widget.selected) {
      bg = _hovered ? t.accentMuted.withValues(alpha: 0.28) : t.accentMuted;
      fg = t.accent;
      border = t.accent.withValues(alpha: 0.32);
    } else {
      bg = _pressed
          ? t.controlHover
          : (_hovered ? t.controlHover : t.controlFill);
      fg = t.inkPrimary;
      border = _hovered ? t.strokeStrong : t.strokeSubtle;
    }

    final radius = widget.cinemaCta
        ? WinFluentTokens.radiusControl
        : (widget.compact ? 6.0 : WinFluentTokens.radiusControl);

    return MouseRegion(
      cursor: enabled ? SystemMouseCursors.click : SystemMouseCursors.basic,
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() {
        _hovered = false;
        _pressed = false;
      }),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: enabled ? (_) => setState(() => _pressed = true) : null,
        onTapUp: enabled ? (_) => setState(() => _pressed = false) : null,
        onTapCancel: () => setState(() => _pressed = false),
        onTap: widget.onPressed,
        child: AnimatedContainer(
          duration: WinFluentTokens.fastMotion,
          curve: WinFluentTokens.crispCurve,
          height: widget.cinemaCta ? 40 : (widget.compact ? 30 : 36),
          padding: EdgeInsets.symmetric(
            horizontal: widget.cinemaCta ? 22 : (widget.compact ? 11 : 16),
          ),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.circular(radius),
            border: border == Colors.transparent
                ? null
                : Border.all(color: border, width: 1),
            gradient: widget.cinemaCta && enabled
                ? winButtonFinish(bg, _pressed)
                : null,
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              if (widget.icon != null) ...[
                Icon(widget.icon, size: widget.compact ? 14 : 15, color: fg),
                const SizedBox(width: 6),
              ],
              Flexible(
                child: Text(
                  widget.label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: fg,
                    fontSize: widget.compact ? 12.5 : 13,
                    fontWeight: (widget.primary || widget.selected)
                        ? FontWeight.w600
                        : FontWeight.w500,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Compact Fluent metadata badge (year / rating / quality / source).
class WinFluentBadge extends StatelessWidget {
  final String label;
  final Color? color;
  final Color? backgroundColor;
  final IconData? icon;
  final double? maxWidth;

  const WinFluentBadge(
    this.label, {
    super.key,
    this.color,
    this.backgroundColor,
    this.icon,
    this.maxWidth,
  });

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final fg = color ?? t.inkSecondary;
    final bg = backgroundColor ?? t.controlFill;
    return Container(
      constraints: maxWidth != null
          ? BoxConstraints(maxWidth: maxWidth!)
          : null,
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(6),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (icon != null) ...[
            Icon(icon, size: 11, color: fg),
            const SizedBox(width: 4),
          ],
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: fg,
                fontSize: 11.5,
                fontWeight: FontWeight.w600,
                height: 1.2,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Native Windows 11 Pivot bar (underline accent indicator, crisp hover, zero blur).
class WinFluentPivotBar extends StatelessWidget {
  final List<({String id, String label, IconData? icon, int? badge})> items;
  final String selectedId;
  final ValueChanged<String> onSelect;

  const WinFluentPivotBar({
    super.key,
    required this.items,
    required this.selectedId,
    required this.onSelect,
  });

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    return Container(
      decoration: BoxDecoration(
        border: Border(bottom: BorderSide(color: t.strokeSubtle, width: 1)),
      ),
      child: SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final item in items)
              _WinPivotTab(
                key: ValueKey<String>('win-pivot-${item.id}'),
                label: item.label,
                icon: item.icon,
                badge: item.badge,
                selected: item.id == selectedId,
                onTap: () => onSelect(item.id),
              ),
          ],
        ),
      ),
    );
  }
}

class _WinPivotTab extends StatefulWidget {
  final String label;
  final IconData? icon;
  final int? badge;
  final bool selected;
  final VoidCallback onTap;

  const _WinPivotTab({
    super.key,
    required this.label,
    required this.icon,
    required this.badge,
    required this.selected,
    required this.onTap,
  });

  @override
  State<_WinPivotTab> createState() => _WinPivotTabState();
}

class _WinPivotTabState extends State<_WinPivotTab> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final fg = widget.selected
        ? t.inkPrimary
        : (_hovered ? t.inkPrimary : t.inkSecondary);
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: Container(
          padding: const EdgeInsets.fromLTRB(14, 10, 14, 0),
          color: _hovered && !widget.selected
              ? t.controlFill.withValues(alpha: 0.45)
              : Colors.transparent,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (widget.icon != null) ...[
                    Icon(
                      widget.icon,
                      size: 14,
                      color: widget.selected ? t.accent : fg,
                    ),
                    const SizedBox(width: 6),
                  ],
                  Text(
                    widget.label,
                    style: TextStyle(
                      color: fg,
                      fontSize: 13.5,
                      fontWeight:
                          widget.selected ? FontWeight.w600 : FontWeight.w500,
                    ),
                  ),
                  if ((widget.badge ?? 0) > 0) ...[
                    const SizedBox(width: 6),
                    Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 5.5,
                        vertical: 1,
                      ),
                      decoration: BoxDecoration(
                        color: widget.selected ? t.accent : t.controlHover,
                        borderRadius: BorderRadius.circular(999),
                      ),
                      child: Text(
                        '${widget.badge}',
                        style: TextStyle(
                          color: widget.selected
                              ? t.accentForeground
                              : t.inkSecondary,
                          fontSize: 10.5,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                  ],
                ],
              ),
              const SizedBox(height: 8),
              AnimatedContainer(
                duration: WinFluentTokens.fastMotion,
                height: 2.5,
                width: widget.selected ? 28 : 0,
                decoration: BoxDecoration(
                  color: t.accent,
                  borderRadius: BorderRadius.circular(2),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Shows a frosted ceramic desktop modal dialog with Esc dismissal.
Future<T?> showWinFluentDialog<T>({
  required BuildContext context,
  required String title,
  String? subtitle,
  required Widget Function(BuildContext dialogContext) builder,
  Widget Function(BuildContext dialogContext)? footerBuilder,
  double maxWidth = 640,
  double maxHeight = 620,
}) {
  return showDialog<T>(
    context: context,
    barrierColor: Colors.black.withValues(alpha: 0.56),
    builder: (dialogCtx) {
      final t = WinFluentTokens.of(dialogCtx);
      return Shortcuts(
        shortcuts: const <ShortcutActivator, Intent>{
          SingleActivator(LogicalKeyboardKey.escape): DismissIntent(),
        },
        child: Actions(
          actions: <Type, Action<Intent>>{
            DismissIntent: CallbackAction<DismissIntent>(
              onInvoke: (_) {
                Navigator.of(dialogCtx).maybePop();
                return null;
              },
            ),
          },
          child: Dialog(
            backgroundColor: Colors.transparent,
            elevation: 0,
            insetPadding: const EdgeInsets.all(24),
            child: ConstrainedBox(
              constraints: BoxConstraints(
                maxWidth: maxWidth,
                maxHeight: maxHeight,
              ),
              child: WinFrostedCeramic(
                radius: WinFluentTokens.radiusPanel,
                darkOverride: t.dark,
                blurSigma: 16.0,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Padding(
                      padding: const EdgeInsets.fromLTRB(20, 16, 12, 12),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  title,
                                  style: TextStyle(
                                    color: t.inkPrimary,
                                    fontSize: 16,
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                                if (subtitle != null &&
                                    subtitle.isNotEmpty) ...[
                                  const SizedBox(height: 3),
                                  Text(
                                    subtitle,
                                    style: TextStyle(
                                      color: t.inkSecondary,
                                      fontSize: 12.5,
                                    ),
                                  ),
                                ],
                              ],
                            ),
                          ),
                          IconButton(
                            tooltip: '关闭 (Esc)',
                            icon: Icon(
                              CupertinoIcons.xmark,
                              size: 16,
                              color: t.inkSecondary,
                            ),
                            onPressed: () => Navigator.of(dialogCtx).maybePop(),
                          ),
                        ],
                      ),
                    ),
                    Divider(height: 1, color: t.strokeSubtle),
                    Flexible(
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(20, 14, 20, 16),
                        child: builder(dialogCtx),
                      ),
                    ),
                    if (footerBuilder != null) ...[
                      Divider(height: 1, color: t.strokeSubtle),
                      Padding(
                        padding: const EdgeInsets.fromLTRB(20, 12, 20, 14),
                        child: footerBuilder(dialogCtx),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
        ),
      );
    },
  );
}

/// Directional light stays inside the control, including during press.
LinearGradient winButtonFinish(Color fill, bool pressed) {
  final light = Color.alphaBlend(const Color(0x18FFFFFF), fill);
  final shade = Color.alphaBlend(const Color(0x10000000), fill);
  return LinearGradient(
    begin: Alignment.topCenter,
    end: Alignment.bottomCenter,
    colors: pressed ? [shade, fill] : [light, fill, shade],
  );
}
