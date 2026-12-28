// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../apple_theme.dart';
import 'windows_fluent_tokens.dart';

/// Immersive floating twin-capsule navigation rail for Windows desktop.
///
/// Floats directly over the edge-to-edge full-bleed Hero & page canvas using
/// matte frosted ceramic (`WinFrostedCeramic`) capsules so imagery softly
/// glows through while scrolling page cards stay solid ceramic:
/// - **Primary Capsule**: 5 core destinations (`首页 / 发现 / 直播 / 搜索 / 我的`)
///   with a warm ivory active pill (`Ctrl+F` triggers floating search).
/// - **Utility Mini-Capsule**: Quick Source Switcher (with status dot), optional
///   Depot Switcher, Settings, and a compact expand/collapse label toggle.
///   (Source Health and Theme live cleanly inside Settings without cluttering
///   the primary rail.)
class WindowsFluentNavRail extends StatelessWidget {
  static const double expandedWidth = 176.0;
  static const double compactWidth = 56.0;
  static const double islandLeftMargin = 16.0;

  /// Horizontal clearance pages keep on the left so titles/grids align cleanly
  /// beside the floating capsules while Hero artwork bleeds full-width behind.
  static double contentLeftClearance({required bool expanded}) =>
      islandLeftMargin + (expanded ? expandedWidth : compactWidth) + 16.0;

  final String activePage;
  final bool expanded;
  final VoidCallback onToggleExpanded;
  final ValueChanged<String> onSelectPage;
  final String activeSiteName;
  final bool activeSiteHealthy;
  final bool hasDepots;
  final int activeDownloadCount;
  final VoidCallback onOpenSourcePicker;
  final VoidCallback? onOpenDepotPicker;
  final VoidCallback? onOpenSourceHealth;
  final VoidCallback? onOpenAppearance;
  final bool showStandaloneBrand;
  final VoidCallback? onBrandTap;
  final bool floatingOverDarkHero;
  final bool canExpand;

  const WindowsFluentNavRail({
    super.key,
    required this.activePage,
    required this.expanded,
    required this.onToggleExpanded,
    required this.onSelectPage,
    required this.activeSiteName,
    required this.activeSiteHealthy,
    required this.hasDepots,
    required this.activeDownloadCount,
    required this.onOpenSourcePicker,
    required this.onOpenDepotPicker,
    this.onOpenSourceHealth,
    this.onOpenAppearance,
    this.showStandaloneBrand = false,
    this.onBrandTap,
    this.floatingOverDarkHero = false,
    this.canExpand = true,
  });

  static const List<
      ({
        String id,
        String label,
        String shortcut,
        IconData icon,
        IconData activeIcon,
      })> _primaryItems = [
    (
      id: 'home',
      label: '首页',
      shortcut: 'Alt+1',
      icon: CupertinoIcons.house,
      activeIcon: CupertinoIcons.house_fill,
    ),
    (
      id: 'discover',
      label: '发现',
      shortcut: 'Alt+2',
      icon: CupertinoIcons.compass,
      activeIcon: CupertinoIcons.compass_fill,
    ),
    (
      id: 'live',
      label: '直播',
      shortcut: 'Alt+3',
      icon: CupertinoIcons.tv,
      activeIcon: CupertinoIcons.tv_fill,
    ),
    (
      id: 'search',
      label: '搜索',
      shortcut: 'Ctrl+F',
      icon: CupertinoIcons.search,
      activeIcon: CupertinoIcons.search,
    ),
    (
      id: 'library',
      label: '我的',
      shortcut: 'Alt+5',
      icon: CupertinoIcons.bookmark,
      activeIcon: CupertinoIcons.bookmark_fill,
    ),
  ];

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final useDarkCapsule = t.dark || floatingOverDarkHero;
    final capsuleWidth = expanded ? expandedWidth : compactWidth;

    return AnimatedContainer(
      key: const ValueKey('windows-fluent-nav-rail'),
      duration: WinFluentTokens.standardMotion,
      curve: WinFluentTokens.crispCurve,
      width: capsuleWidth,
      child: LayoutBuilder(
        builder: (context, box) {
          final showLabels = expanded && box.maxWidth >= 132;
          final capsuleRadius = showLabels ? 20.0 : 28.0;
          final tightHeight = box.hasBoundedHeight && box.maxHeight < 460;

          Widget buildCapsule({
            required List<Widget> children,
            EdgeInsetsGeometry? padding,
          }) {
            return WinFrostedCeramic(
              radius: capsuleRadius,
              darkOverride: useDarkCapsule,
              blurSigma: 15.0,
              padding: padding ??
                  EdgeInsets.symmetric(
                    vertical: 7,
                    horizontal: showLabels ? 8 : 6,
                  ),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: showLabels
                    ? CrossAxisAlignment.stretch
                    : CrossAxisAlignment.center,
                children: children,
              ),
            );
          }

          return SingleChildScrollView(
            primary: false,
            clipBehavior: tightHeight ? Clip.hardEdge : Clip.none,
            physics: const ClampingScrollPhysics(),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                if (showStandaloneBrand) ...[
                  buildCapsule(
                    padding: EdgeInsets.symmetric(
                      vertical: 8,
                      horizontal: showLabels ? 10 : 6,
                    ),
                    children: [
                      GestureDetector(
                        key: const ValueKey('home-brand-logo'),
                        behavior: HitTestBehavior.opaque,
                        onTap: onBrandTap,
                        child: Align(
                          alignment: showLabels
                              ? Alignment.centerLeft
                              : Alignment.center,
                          child: MarcoBrandLogo(
                            iconSize: showLabels ? 24 : 22,
                            showWordmark: showLabels,
                            forceLightInk: useDarkCapsule,
                            darkSurfaceOverride: useDarkCapsule,
                          ),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                ],

                // Capsule 1: 5 Core Destinations (Frosted Ceramic)
                buildCapsule(
                  children: [
                    for (var i = 0; i < _primaryItems.length; i++) ...[
                      if (i > 0) SizedBox(height: showLabels ? 3 : 4),
                      _FloatingIslandButton(
                        key: ValueKey<String>('win-nav-${_primaryItems[i].id}'),
                        icon: activePage == _primaryItems[i].id
                            ? _primaryItems[i].activeIcon
                            : _primaryItems[i].icon,
                        label: _primaryItems[i].label,
                        tooltip: _primaryItems[i].id == 'search'
                            ? '搜索影片 · ${_primaryItems[i].shortcut}'
                            : '${_primaryItems[i].label} · ${_primaryItems[i].shortcut}',
                        selected: activePage == _primaryItems[i].id,
                        expanded: showLabels,
                        darkCapsule: useDarkCapsule,
                        badgeCount: _primaryItems[i].id == 'library'
                            ? activeDownloadCount
                            : 0,
                        onTap: () => onSelectPage(_primaryItems[i].id),
                      ),
                    ],
                  ],
                ),

                const SizedBox(height: 10),

                // Capsule 2: Streamlined Utility Mini-Capsule (Sources, Settings,
                // and expand/collapse toggle; Source Health & Theme live in Settings)
                buildCapsule(
                  padding: EdgeInsets.symmetric(
                    vertical: 6,
                    horizontal: showLabels ? 8 : 6,
                  ),
                  children: [
                    _FloatingIslandButton(
                      key: const ValueKey('win-nav-source-compact'),
                      icon: CupertinoIcons.slider_horizontal_3,
                      label: activeSiteName.isNotEmpty ? activeSiteName : '切换片源',
                      tooltip: activeSiteName.isNotEmpty
                          ? '切换片源 · $activeSiteName'
                          : '切换片源',
                      selected: false,
                      expanded: showLabels,
                      darkCapsule: useDarkCapsule,
                      statusDotColor: activeSiteName.isEmpty
                          ? null
                          : (activeSiteHealthy ? t.success : t.warning),
                      onTap: onOpenSourcePicker,
                    ),
                    if (hasDepots && onOpenDepotPicker != null) ...[
                      SizedBox(height: showLabels ? 3 : 4),
                      _FloatingIslandButton(
                        key: const ValueKey('win-nav-depot-compact'),
                        icon: CupertinoIcons.archivebox,
                        label: '多仓切换',
                        tooltip: '切换多仓订阅',
                        selected: false,
                        expanded: showLabels,
                        darkCapsule: useDarkCapsule,
                        onTap: onOpenDepotPicker!,
                      ),
                    ],
                    SizedBox(height: showLabels ? 3 : 4),
                    _FloatingIslandButton(
                      key: const ValueKey('win-nav-settings'),
                      icon: CupertinoIcons.gear_alt,
                      label: '设置',
                      tooltip: '设置',
                      selected: activePage == 'settings',
                      expanded: showLabels,
                      darkCapsule: useDarkCapsule,
                      onTap: () => onSelectPage('settings'),
                    ),
                    if (canExpand) ...[
                      Padding(
                        padding: EdgeInsets.symmetric(
                          horizontal: showLabels ? 8 : 9,
                          vertical: 5,
                        ),
                        child: Divider(
                          height: 1,
                          color: useDarkCapsule
                              ? const Color(0x1EFFF7EB)
                              : const Color(0x141F1914),
                        ),
                      ),
                      _FloatingIslandToggleButton(
                        key: const ValueKey('win-nav-toggle'),
                        expanded: showLabels,
                        darkCapsule: useDarkCapsule,
                        onTap: onToggleExpanded,
                      ),
                    ],
                  ],
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}

class _FloatingIslandButton extends StatefulWidget {
  final IconData icon;
  final String label;
  final String tooltip;
  final bool selected;
  final bool expanded;
  final bool darkCapsule;
  final int badgeCount;
  final Color? statusDotColor;
  final VoidCallback onTap;

  const _FloatingIslandButton({
    super.key,
    required this.icon,
    required this.label,
    required this.tooltip,
    required this.selected,
    required this.expanded,
    required this.darkCapsule,
    this.badgeCount = 0,
    this.statusDotColor,
    required this.onTap,
  });

  @override
  State<_FloatingIslandButton> createState() => _FloatingIslandButtonState();
}

class _FloatingIslandButtonState extends State<_FloatingIslandButton> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final selectedBg = widget.darkCapsule
        ? const Color(0xFFF5EFE6)
        : const Color(0xFF1E1A17);
    final selectedFg = widget.darkCapsule
        ? const Color(0xFF141210)
        : const Color(0xFFFAF6F0);
    final idleFg = widget.darkCapsule
        ? (_hovered ? const Color(0xFFFAF6F0) : const Color(0xB8ECE5DB))
        : (_hovered ? const Color(0xFF141210) : const Color(0x9E26201B));
    final hoverBg = widget.darkCapsule
        ? const Color(0x1CFFF7EB)
        : const Color(0x101F1914);

    final iconWidget = Stack(
      clipBehavior: Clip.none,
      children: [
        Icon(
          widget.icon,
          size: 18,
          color: widget.selected ? selectedFg : idleFg,
        ),
        if (widget.badgeCount > 0)
          Positioned(
            right: -6,
            top: -5,
            child: Container(
              padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
              decoration: BoxDecoration(
                color: const Color(0xFFE2BD82),
                borderRadius: BorderRadius.circular(999),
              ),
              child: Text(
                widget.badgeCount > 9 ? '9+' : '${widget.badgeCount}',
                style: const TextStyle(
                  color: Color(0xFF141210),
                  fontSize: 9,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          )
        else if (widget.statusDotColor != null)
          Positioned(
            right: -3,
            top: -2,
            child: Container(
              width: 7,
              height: 7,
              decoration: BoxDecoration(
                color: widget.statusDotColor,
                shape: BoxShape.circle,
                border: Border.all(
                  color: widget.darkCapsule
                      ? const Color(0xFF161412)
                      : const Color(0xFFFCF9F4),
                  width: 1.3,
                ),
              ),
            ),
          ),
      ],
    );

    final pill = widget.expanded
        ? AnimatedContainer(
            key: const ValueKey('island-btn-expanded'),
            duration: WinFluentTokens.fastMotion,
            curve: WinFluentTokens.crispCurve,
            height: 40,
            padding: const EdgeInsets.symmetric(horizontal: 12),
            decoration: BoxDecoration(
              color: widget.selected
                  ? selectedBg
                  : (_hovered ? hoverBg : Colors.transparent),
              borderRadius: BorderRadius.circular(14),
            ),
            child: Row(
              children: [
                iconWidget,
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    widget.label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: widget.selected ? selectedFg : idleFg,
                      fontSize: 13,
                      fontWeight:
                          widget.selected ? FontWeight.w700 : FontWeight.w500,
                      letterSpacing: 0.1,
                    ),
                  ),
                ),
              ],
            ),
          )
        : AnimatedContainer(
            key: const ValueKey('island-btn-compact'),
            duration: WinFluentTokens.fastMotion,
            curve: WinFluentTokens.crispCurve,
            width: 40,
            height: 40,
            alignment: Alignment.center,
            decoration: BoxDecoration(
              color: widget.selected
                  ? selectedBg
                  : (_hovered ? hoverBg : Colors.transparent),
              borderRadius: BorderRadius.circular(999),
            ),
            child: iconWidget,
          );

    return Tooltip(
      message: widget.tooltip,
      waitDuration: const Duration(milliseconds: 220),
      preferBelow: false,
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap,
          child: pill,
        ),
      ),
    );
  }
}

class _FloatingIslandToggleButton extends StatefulWidget {
  final bool expanded;
  final bool darkCapsule;
  final VoidCallback onTap;

  const _FloatingIslandToggleButton({
    super.key,
    required this.expanded,
    required this.darkCapsule,
    required this.onTap,
  });

  @override
  State<_FloatingIslandToggleButton> createState() =>
      _FloatingIslandToggleButtonState();
}

class _FloatingIslandToggleButtonState
    extends State<_FloatingIslandToggleButton> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final fg = widget.darkCapsule
        ? (_hovered ? const Color(0xFFFAF6F0) : const Color(0x96EAE2D6))
        : (_hovered ? const Color(0xFF141210) : const Color(0x801E1A17));
    final hoverBg = widget.darkCapsule
        ? const Color(0x1CFFF7EB)
        : const Color(0x101F1914);

    return Tooltip(
      message: widget.expanded ? '收起导航胶囊' : '展开导航标签',
      waitDuration: const Duration(milliseconds: 260),
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap,
          child: AnimatedContainer(
            key: ValueKey<bool>(widget.expanded),
            duration: WinFluentTokens.fastMotion,
            width: widget.expanded ? double.infinity : 36,
            height: 28,
            padding: EdgeInsets.symmetric(horizontal: widget.expanded ? 10 : 0),
            alignment: Alignment.center,
            decoration: BoxDecoration(
              color: _hovered ? hoverBg : Colors.transparent,
              borderRadius: BorderRadius.circular(999),
            ),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.center,
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  widget.expanded
                      ? CupertinoIcons.chevron_left_2
                      : CupertinoIcons.chevron_right_2,
                  size: 12.5,
                  color: fg,
                ),
                if (widget.expanded) ...[
                  const SizedBox(width: 6),
                  Text(
                    '收起导航',
                    style: TextStyle(
                      color: fg,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w500,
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
