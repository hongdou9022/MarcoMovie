// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' show ImageFilter;

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:window_manager/window_manager.dart';

import '../core/windows_chrome_bridge.dart';
import 'apple_theme.dart';
import 'ios_glass_popover.dart';
import 'windows/windows_floating_search.dart';
import 'windows_appearance.dart';

/// Declarative per-route slot configuration for the unified 38px Windows
/// Fluent title bar. Replaces dual-titlebar depth races with a single source
/// of truth.
@immutable
class WindowsTitleBarConfig {
  final bool showBack;
  final VoidCallback? onBack;
  final bool showBrand;
  final VoidCallback? onBrandTap;
  final bool showSearchBox;
  final String searchPlaceholder;
  final String searchQuery;
  final VoidCallback? onOpenSearch;
  final bool privacyUnlocked;
  final VoidCallback? onLockPrivacy;

  /// When true, the 38px title bar floats transparently at `y = 0` directly
  /// over the Hero / page canvas and smoothly fades in a subtle translucent
  /// backdrop only as [WindowsImmersiveFrame.scrollProgress] increases.
  final bool transparentOnTop;

  /// Forces high-contrast light ivory caption/brand ink while floating at the
  /// top of a dark full-bleed Hero stage (even when Light Theme is active).
  final bool lightInkOnTop;

  const WindowsTitleBarConfig({
    this.showBack = false,
    this.onBack,
    this.showBrand = true,
    this.onBrandTap,
    this.showSearchBox = false,
    this.searchPlaceholder = '搜索影片、演员或剧集…',
    this.searchQuery = '',
    this.onOpenSearch,
    this.privacyUnlocked = false,
    this.onLockPrivacy,
    this.transparentOnTop = true,
    this.lightInkOnTop = false,
  });

  static const WindowsTitleBarConfig standard = WindowsTitleBarConfig();
}

/// Unified Windows 11 Fluent desktop frame owning a single 38px native-style
/// title bar across the entire app lifecycle (hidden cleanly in fullscreen and
/// restored reliably when exiting fullscreen from maximized state — #86).
///
/// Uses transparent chrome at scroll top transitioning into matte frosted
/// ceramic (`WinFrostedCeramic`) on scroll, paired with native Win32 DWM
/// (`syncAppearance`) and exact Maximize button bounds for Windows 11 Snap
/// Layouts (`HTMAXBUTTON`).
class WindowsImmersiveFrame extends StatefulWidget {
  static const double titleBarHeight = 46.0;
  static final pictureInPicture = ValueNotifier<bool>(false);

  /// True while [PlayerScreen] has screen-lock active so window caption buttons
  /// and drag-to-move regions cannot be triggered accidentally.
  static final ValueNotifier<bool> interactionLocked = ValueNotifier<bool>(
    false,
  );

  /// True while a root modal overlay (such as [RemoteNoticeGate]) covers the
  /// underlying app chrome, locking native Win32 `HTMAXBUTTON` Snap Layouts
  /// without mutating [interactionLocked].
  static final ValueNotifier<bool> modalOverlayActive = ValueNotifier<bool>(
    false,
  );

  /// Reference count of mounted dark immersive pages (Detail + Player) so
  /// caption icons stay high-contrast light even when a light desktop theme is active.
  static final ValueNotifier<int> darkSurfaceDepth = ValueNotifier<int>(0);

  /// Reference count of active non-embedded [PlayerScreen] instances (strictly
  /// separate from [darkSurfaceDepth] so `Ctrl+F` works on Detail pages while
  /// remaining disabled during active video playback).
  static final ValueNotifier<int> playerSurfaceDepth = ValueNotifier<int>(0);

  /// Reference count of active modal [PopupRoute]s tracked by
  /// [WindowsModalRouteObserver] so `Ctrl+F` never intercepts input over dialogs.
  static final ValueNotifier<int> activeModalRouteCount = ValueNotifier<int>(0);

  /// Active title-bar slot configuration pushed by the Windows Fluent shell.
  static final ValueNotifier<WindowsTitleBarConfig> titleBarConfig =
      ValueNotifier<WindowsTitleBarConfig>(WindowsTitleBarConfig.standard);

  /// Active standalone floating search bar request triggered globally by `Ctrl+F`.
  static final ValueNotifier<WindowsFloatingSearchRequest?> activeFloatingSearch =
      ValueNotifier<WindowsFloatingSearchRequest?>(null);

  /// Global callback wired by the Windows shell so `Ctrl+F` opens the floating
  /// search bar from ANY page (including pushed Detail routes).
  static VoidCallback? onInvokeGlobalSearch;

  /// Normalized vertical scroll progress (`0.0` at top -> `1.0` scrolled past
  /// top Hero band) driving the seamless fade-in of the floating top chrome.
  static final ValueNotifier<double> scrollProgress = ValueNotifier<double>(0.0);

  static void updateScrollOffset(double pixels) {
    final next = (pixels / 110.0).clamp(0.0, 1.0);
    if ((scrollProgress.value - next).abs() >= 0.015 ||
        (next == 0.0 && scrollProgress.value != 0.0) ||
        (next == 1.0 && scrollProgress.value != 1.0)) {
      scrollProgress.value = next;
    }
  }

  /// Live maximized state synchronized from [windowManager].
  static final ValueNotifier<bool> maximized = ValueNotifier<bool>(false);

  /// Live window focus state synchronized from [windowManager].
  static final ValueNotifier<bool> focused = ValueNotifier<bool>(true);

  /// Authoritative fullscreen flag synchronized from [DesktopPlayerWindow] and
  /// [toggleFullScreenWindow].
  static final ValueNotifier<bool> fullScreen = ValueNotifier<bool>(false);
  static final ValueNotifier<int> _fullScreenSyncRevision = ValueNotifier<int>(
    0,
  );

  static Future<void> _windowActionQueue = Future<void>.value();

  static Future<T> _enqueueWindowAction<T>(Future<T> Function() action) {
    final result = _windowActionQueue.then((_) => action());
    _windowActionQueue =
        result.then<void>((_) {}, onError: (Object _, StackTrace __) {});
    return result;
  }

  /// Pushes the authoritative fullscreen state and forces mounted frames to
  /// reconcile even if local state drifted via a missed native callback.
  static void notifyFullScreen(bool value) {
    if (fullScreen.value != value) {
      fullScreen.value = value;
    } else {
      _fullScreenSyncRevision.value += 1;
    }
  }

  /// Minimizes the Windows desktop window cleanly.
  static Future<void> minimizeWindow() => _enqueueWindowAction(() async {
        try {
          await windowManager.minimize();
        } catch (_) {}
      });

  /// Toggles window maximize/restore state (leaving fullscreen first if active).
  static Future<void> toggleMaximizeWindow() => _enqueueWindowAction(() async {
        try {
          if (await windowManager.isFullScreen()) {
            await _setFullScreenInternal(false);
            return;
          }
          if (await windowManager.isMaximized()) {
            await windowManager.unmaximize();
            maximized.value = false;
          } else {
            await windowManager.maximize();
            maximized.value = true;
          }
        } catch (_) {}
      });

  /// Closes the Windows desktop window cleanly.
  static Future<void> closeWindow() => _enqueueWindowAction(() async {
        try {
          await windowManager.close();
        } catch (_) {}
      });

  /// Toggles native fullscreen on Windows with the maximized-exit bounce fix
  /// (#86) so exiting fullscreen while maximized never strands window controls.
  static Future<void> toggleFullScreenWindow() =>
      _enqueueWindowAction(() async {
        try {
          final current = await windowManager.isFullScreen();
          await _setFullScreenInternal(!current);
        } catch (_) {}
      });

  static Future<bool> _safeIsMaximized() async {
    try {
      return await windowManager.isMaximized();
    } catch (_) {
      return false;
    }
  }

  static Future<void> _repairWindowsMaximizedExit() async {
    if (!await _safeIsMaximized()) return;
    try {
      await windowManager.unmaximize();
      for (var i = 0; i < 12; i++) {
        if (!await _safeIsMaximized()) break;
        await Future<void>.delayed(const Duration(milliseconds: 16));
      }
      if (!await _safeIsMaximized()) {
        await windowManager.maximize();
        for (var i = 0; i < 12; i++) {
          if (await _safeIsMaximized()) break;
          await Future<void>.delayed(const Duration(milliseconds: 16));
        }
      }
    } catch (_) {}
  }

  static Future<void> _setFullScreenInternal(bool target) async {
    var wasFull = false;
    try {
      wasFull = await windowManager.isFullScreen();
      if (wasFull != target) {
        await windowManager.setFullScreen(target);
      }
    } finally {
      final actual = await windowManager.isFullScreen().catchError((_) => false);
      if (wasFull && !actual) {
        await _repairWindowsMaximizedExit();
      }
      try {
        await windowManager.setTitleBarStyle(
          TitleBarStyle.hidden,
          windowButtonVisibility: false,
        );
      } catch (_) {}
      maximized.value = await _safeIsMaximized();
      notifyFullScreen(actual);
    }
  }

  final Widget child;
  final bool attachWindowListener;

  const WindowsImmersiveFrame({
    super.key,
    required this.child,
    this.attachWindowListener = true,
  });

  @override
  State<WindowsImmersiveFrame> createState() => _WindowsImmersiveFrameState();
}

class _WindowsImmersiveFrameState extends State<WindowsImmersiveFrame>
    with WindowListener {
  bool _isFullScreen = false;
  bool _isMaximized = false;
  bool _isFocused = true;
  bool _syncInFlight = false;
  bool _syncPending = false;
  WindowsAppearance? _appearance;

  @override
  void initState() {
    super.initState();
    WindowsChromeBridge.ensureInitialized();
    _isFullScreen = WindowsImmersiveFrame.fullScreen.value;
    _isMaximized = WindowsImmersiveFrame.maximized.value;
    _isFocused = WindowsImmersiveFrame.focused.value;
    WindowsImmersiveFrame.fullScreen.addListener(_onFullScreenNotifierChanged);
    WindowsImmersiveFrame.pictureInPicture.addListener(_onPipChanged);
    WindowsImmersiveFrame._fullScreenSyncRevision
        .addListener(_onFullScreenNotifierChanged);
    WindowsImmersiveFrame.darkSurfaceDepth.addListener(_pushDwmState);
    WindowsImmersiveFrame.maximized.addListener(_onMaximizedNotifierChanged);
    WindowsImmersiveFrame.interactionLocked.addListener(_onLockChanged);
    HardwareKeyboard.instance.addHandler(_handleGlobalKeyboardEvent);
    if (widget.attachWindowListener) {
      windowManager.addListener(this);
      unawaited(_syncWindowState());
    }
  }

  bool _handleGlobalKeyboardEvent(KeyEvent event) {
    if (event is! KeyDownEvent) return false;
    final key = event.logicalKey;
    final ctrlPressed = HardwareKeyboard.instance.isControlPressed &&
        !HardwareKeyboard.instance.isAltPressed &&
        !HardwareKeyboard.instance.isMetaPressed;
    if (ctrlPressed &&
        (key == LogicalKeyboardKey.keyF || key == LogicalKeyboardKey.keyK)) {
      if (WindowsImmersiveFrame.playerSurfaceDepth.value > 0 ||
          WindowsImmersiveFrame.fullScreen.value ||
          WindowsImmersiveFrame.interactionLocked.value ||
          WindowsImmersiveFrame.modalOverlayActive.value ||
          WindowsImmersiveFrame.activeModalRouteCount.value > 0 ||
          activeAppleModalSheetCount.value > 0 ||
          activeIosGlassPopoverCount.value > 0) {
        return false;
      }
      final handler = WindowsImmersiveFrame.onInvokeGlobalSearch;
      if (handler != null) {
        handler();
        return true;
      }
    }
    return false;
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final next = WindowsAppearanceScope.maybeOf(context);
    if (!identical(_appearance, next)) {
      _appearance?.removeListener(_pushDwmState);
      _appearance = next;
      _appearance?.addListener(_pushDwmState);
    }
    _pushDwmState();
  }

  void _onMaximizedNotifierChanged() {
    final next = WindowsImmersiveFrame.maximized.value;
    if (mounted && _isMaximized != next) {
      setState(() => _isMaximized = next);
    }
  }

  void _onPipChanged() {
    if (!mounted) return;
    setState(() {});
    if (WindowsImmersiveFrame.pictureInPicture.value) {
      unawaited(WindowsChromeBridge.setTitleBarHitZones(
          titleBarHeight: 0, maximizeButtonRect: null, locked: true));
    }
  }

  void _onLockChanged() {
    if (WindowsImmersiveFrame.interactionLocked.value) {
      unawaited(
        WindowsChromeBridge.setTitleBarHitZones(
          titleBarHeight: 0.0,
          maximizeButtonRect: null,
          locked: true,
        ),
      );
    }
  }

  void _pushDwmState() {
    if (!mounted) return;
    final appearance = _appearance;
    final dark = WindowsImmersiveFrame.darkSurfaceDepth.value > 0 ||
        (appearance?.dark ?? true);
    // Keep DWM system backdrop solid (`1` = DWMSBT_NONE) because Flutter paints
    // the full opaque canvas backdrop itself; enabling Mica (`2`) without full
    // glass DWM margins can trigger dark border artifacts on some Win11 GPUs.
    const backdrop = 1;
    unawaited(
      WindowsChromeBridge.syncAppearance(
        dark: dark,
        fullscreen: _isFullScreen,
        backdrop: backdrop,
      ),
    );
  }

  void _onFullScreenNotifierChanged() {
    final full = WindowsImmersiveFrame.fullScreen.value;
    if (mounted && _isFullScreen != full) {
      setState(() => _isFullScreen = full);
    }
    _pushDwmState();
    if (full) {
      unawaited(
        WindowsChromeBridge.setTitleBarHitZones(
          titleBarHeight: 0.0,
          maximizeButtonRect: null,
          locked: false,
        ),
      );
    } else if (widget.attachWindowListener) {
      unawaited(_syncWindowState());
    }
  }

  Future<void> _syncWindowState() async {
    if (_syncInFlight) {
      _syncPending = true;
      return;
    }
    _syncInFlight = true;
    try {
      do {
        _syncPending = false;
        final full = await windowManager.isFullScreen();
        final max = await windowManager.isMaximized();
        if (!mounted) return;
        WindowsImmersiveFrame.maximized.value = max;
        if (full != _isFullScreen || max != _isMaximized) {
          setState(() {
            _isFullScreen = full;
            _isMaximized = max;
          });
        }
      } while (_syncPending && mounted);
    } catch (_) {
    } finally {
      _syncInFlight = false;
    }
  }

  @override
  void dispose() {
    _appearance?.removeListener(_pushDwmState);
    WindowsImmersiveFrame.fullScreen
        .removeListener(_onFullScreenNotifierChanged);
    WindowsImmersiveFrame.pictureInPicture.removeListener(_onPipChanged);
    WindowsImmersiveFrame._fullScreenSyncRevision
        .removeListener(_onFullScreenNotifierChanged);
    WindowsImmersiveFrame.darkSurfaceDepth.removeListener(_pushDwmState);
    WindowsImmersiveFrame.maximized.removeListener(_onMaximizedNotifierChanged);
    WindowsImmersiveFrame.interactionLocked.removeListener(_onLockChanged);
    HardwareKeyboard.instance.removeHandler(_handleGlobalKeyboardEvent);
    if (widget.attachWindowListener) {
      windowManager.removeListener(this);
    }
    super.dispose();
  }

  @override
  void onWindowEnterFullScreen() {
    if (mounted && !_isFullScreen) setState(() => _isFullScreen = true);
    _pushDwmState();
  }

  @override
  void onWindowLeaveFullScreen() {
    if (mounted && _isFullScreen) setState(() => _isFullScreen = false);
    _pushDwmState();
    unawaited(_syncWindowState());
  }

  @override
  void onWindowMaximize() {
    WindowsImmersiveFrame.maximized.value = true;
    if (mounted && !_isMaximized) setState(() => _isMaximized = true);
    unawaited(_syncWindowState());
  }

  @override
  void onWindowUnmaximize() {
    WindowsImmersiveFrame.maximized.value = false;
    if (mounted && _isMaximized) setState(() => _isMaximized = false);
    unawaited(_syncWindowState());
  }

  @override
  void onWindowRestore() {
    unawaited(_syncWindowState());
  }

  @override
  void onWindowResize() {
    unawaited(_syncWindowState());
  }

  @override
  void onWindowFocus() {
    WindowsImmersiveFrame.focused.value = true;
    if (mounted && !_isFocused) setState(() => _isFocused = true);
    unawaited(_syncWindowState());
  }

  @override
  void onWindowBlur() {
    WindowsImmersiveFrame.focused.value = false;
    if (mounted && _isFocused) setState(() => _isFocused = false);
  }

  Future<void> _toggleMaximize() async {
    await WindowsImmersiveFrame.toggleMaximizeWindow();
    if (mounted) {
      setState(() => _isMaximized = WindowsImmersiveFrame.maximized.value);
    }
  }

  @override
  Widget build(BuildContext context) {
    final mq = MediaQuery.of(context);
    final hideCaption = _isFullScreen || WindowsImmersiveFrame.pictureInPicture.value;
    final topInset = hideCaption
        ? mq.padding.top
        : math.max(mq.padding.top, WindowsImmersiveFrame.titleBarHeight);
    final topViewPadding = hideCaption
        ? mq.viewPadding.top
        : math.max(mq.viewPadding.top, WindowsImmersiveFrame.titleBarHeight);

    return Stack(
      fit: StackFit.expand,
      children: [
        MediaQuery(
          data: mq.copyWith(
            padding: mq.padding.copyWith(top: topInset),
            viewPadding: mq.viewPadding.copyWith(top: topViewPadding),
          ),
          child: widget.child,
        ),
        if (!hideCaption)
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            height: WindowsImmersiveFrame.titleBarHeight,
            child: ListenableBuilder(
              listenable: Listenable.merge([
                WindowsImmersiveFrame.interactionLocked,
                WindowsImmersiveFrame.modalOverlayActive,
              ]),
              builder: (context, titleBar) {
                final hidden = WindowsImmersiveFrame.interactionLocked.value ||
                    WindowsImmersiveFrame.modalOverlayActive.value;
                return IgnorePointer(
                  ignoring: hidden,
                  child: AnimatedOpacity(
                    opacity: hidden ? 0.0 : 1.0,
                    duration: const Duration(milliseconds: 140),
                    child: titleBar,
                  ),
                );
              },
              child: ValueListenableBuilder<WindowsTitleBarConfig>(
                valueListenable: WindowsImmersiveFrame.titleBarConfig,
                builder: (context, cfg, _) => WindowsTitleBar(
                  isMaximized: _isMaximized,
                  isFocused: _isFocused,
                  isFullScreen: _isFullScreen,
                  config: cfg,
                  onToggleFullScreen: () => unawaited(
                    WindowsImmersiveFrame.toggleFullScreenWindow(),
                  ),
                  onMinimize: () => unawaited(
                    WindowsImmersiveFrame.minimizeWindow(),
                  ),
                  onToggleMaximize: _toggleMaximize,
                  onClose: () => unawaited(
                    WindowsImmersiveFrame.closeWindow(),
                  ),
                ),
              ),
            ),
          ),
        // Global Ctrl+F standalone floating search bar overlay. Hosted inside a
        // local Overlay when mounted above MaterialApp's Navigator so TextField
        // selection menus and Tooltip never throw `No Overlay widget found`.
        Positioned.fill(
          child: ValueListenableBuilder<WindowsFloatingSearchRequest?>(
            valueListenable: WindowsImmersiveFrame.activeFloatingSearch,
            builder: (context, req, _) {
              if (req == null) return const SizedBox.shrink();
              final searchWidget = WindowsFloatingSearchOverlay(
                key: const ValueKey('windows-root-floating-search'),
                request: req,
              );
              if (Overlay.maybeOf(context) != null) return searchWidget;
              return _WindowsSearchLocalOverlayHost(
                listenable: WindowsImmersiveFrame.activeFloatingSearch,
                builder: (ctx) {
                  final active = WindowsImmersiveFrame.activeFloatingSearch.value;
                  if (active == null) return const SizedBox.shrink();
                  return WindowsFloatingSearchOverlay(
                    key: const ValueKey('windows-root-floating-search'),
                    request: active,
                  );
                },
              );
            },
          ),
        ),
      ],
    );
  }
}

/// Compact 38px Windows 11 Fluent title bar with optional back arrow, brand
/// mark, integrated `Ctrl+K` global search bar, and standard Win11 caption
/// controls (with live `HTMAXBUTTON` hit-zone reporting for Snap Layouts).
class WindowsTitleBar extends StatefulWidget {
  final bool isMaximized;
  final bool isFocused;
  final bool isFullScreen;
  final WindowsTitleBarConfig config;
  final VoidCallback? onToggleFullScreen;
  final VoidCallback onMinimize;
  final VoidCallback onToggleMaximize;
  final VoidCallback onClose;

  const WindowsTitleBar({
    super.key,
    required this.isMaximized,
    required this.isFocused,
    this.isFullScreen = false,
    this.config = WindowsTitleBarConfig.standard,
    this.onToggleFullScreen,
    required this.onMinimize,
    required this.onToggleMaximize,
    required this.onClose,
  });

  @override
  State<WindowsTitleBar> createState() => _WindowsTitleBarState();
}

class _WindowsTitleBarState extends State<WindowsTitleBar> {
  final GlobalKey _maximizeKey = GlobalKey();
  bool _hitZoneScheduled = false;

  @override
  void initState() {
    super.initState();
    WindowsImmersiveFrame.interactionLocked.addListener(_scheduleHitZoneSync);
    WindowsImmersiveFrame.modalOverlayActive.addListener(_scheduleHitZoneSync);
  }

  @override
  void dispose() {
    WindowsImmersiveFrame.interactionLocked.removeListener(_scheduleHitZoneSync);
    WindowsImmersiveFrame.modalOverlayActive.removeListener(_scheduleHitZoneSync);
    super.dispose();
  }

  void _scheduleHitZoneSync() {
    if (_hitZoneScheduled) return;
    _hitZoneScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _hitZoneScheduled = false;
      if (!mounted) return;
      final locked = WindowsImmersiveFrame.interactionLocked.value ||
          WindowsImmersiveFrame.modalOverlayActive.value;
      final ro = _maximizeKey.currentContext?.findRenderObject();
      if (ro is RenderBox && ro.hasSize && ro.attached) {
        final topLeft = ro.localToGlobal(Offset.zero);
        final rect = locked ? Rect.zero : (topLeft & ro.size);
        unawaited(
          WindowsChromeBridge.setTitleBarHitZones(
            titleBarHeight: WindowsImmersiveFrame.titleBarHeight,
            maximizeButtonRect: rect,
            locked: locked,
          ),
        );
      } else if (locked) {
        unawaited(
          WindowsChromeBridge.setTitleBarHitZones(
            titleBarHeight: WindowsImmersiveFrame.titleBarHeight,
            maximizeButtonRect: Rect.zero,
            locked: true,
          ),
        );
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final winAppearance = WindowsAppearanceScope.maybeOf(context);
    return ValueListenableBuilder<int>(
      valueListenable: WindowsImmersiveFrame.darkSurfaceDepth,
      builder: (context, darkDepth, _) {
        return ValueListenableBuilder<double>(
          valueListenable: WindowsImmersiveFrame.scrollProgress,
          builder: (context, scrollT, _) {
            final baseDark = darkDepth > 0 || (winAppearance?.dark ?? true);
            final clampedScroll = scrollT.clamp(0.0, 1.0);
            final floatingOverHero = widget.config.transparentOnTop &&
                clampedScroll < 0.68;
            final effectiveDark =
                baseDark || (floatingOverHero && widget.config.lightInkOnTop);
            _scheduleHitZoneSync();
            return _buildBar(
              context,
              winAppearance: winAppearance,
              isDark: effectiveDark,
              themeDark: baseDark,
              darkDepth: darkDepth,
              scrollT: clampedScroll,
              floatingOverHero: floatingOverHero,
            );
          },
        );
      },
    );
  }

  Widget _buildBar(
    BuildContext context, {
    required WindowsAppearance? winAppearance,
    required bool isDark,
    required bool themeDark,
    required int darkDepth,
    required double scrollT,
    required bool floatingOverHero,
  }) {
    final cfg = widget.config;
    final Color solidBg = darkDepth > 0
        ? const Color(0xD8151311)
        : (themeDark ? const Color(0xDC181614) : const Color(0xE6F7F3EC));
    final Color barBg = !cfg.transparentOnTop
        ? solidBg
        : solidBg.withValues(alpha: solidBg.a * scrollT);
    final double barBlur = (!cfg.transparentOnTop ? 12.0 : 12.0 * scrollT);
    final Color bottomHairline = !cfg.transparentOnTop
        ? (themeDark ? const Color(0x22FFF5E6) : const Color(0x1C1E1A17))
        : (themeDark
            ? const Color(0x22FFF5E6).withValues(alpha: 0.16 * scrollT)
            : const Color(0x1C1E1A17).withValues(alpha: 0.14 * scrollT));

    return Material(
      type: MaterialType.transparency,
      child: LayoutBuilder(
        builder: (context, box) {
          final hasExtraLeftChrome =
              (cfg.showBack && cfg.onBack != null) ||
                  (cfg.privacyUnlocked && cfg.onLockPrivacy != null);
          final showFullWordmark =
              box.maxWidth >= (hasExtraLeftChrome ? 640 : 560);
          final Widget barInner = DecoratedBox(
            key: const ValueKey('windows-immersive-title-bar'),
            decoration: BoxDecoration(
              color: barBg,
              border: bottomHairline.a > 0
                  ? Border(bottom: BorderSide(color: bottomHairline, width: 1))
                  : null,
            ),
            child: Stack(
              fit: StackFit.expand,
              children: [
                // Base full-width native drag area
                const Positioned.fill(
                  child: DragToMoveArea(child: SizedBox.expand()),
                ),
                // Left + Right clusters (permanent center search bar removed;
                // global search is summoned anywhere via Ctrl+F floating bar)
                Row(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    // Left: optional Back + Brand visual asset (Flexible prevents
                    // horizontal overflow on narrow windows under DPI scaling)
                    Flexible(
                      flex: 0,
                      child: ConstrainedBox(
                        constraints: BoxConstraints(
                          maxWidth: math.max(120.0, box.maxWidth - 196.0),
                        ),
                        child: Padding(
                          padding: const EdgeInsets.only(left: 12),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (cfg.showBack && cfg.onBack != null) ...[
                                _TitleBarInlineButton(
                                  key: const ValueKey('win-titlebar-back'),
                                  tooltip: '返回',
                                  icon: CupertinoIcons.chevron_left,
                                  darkSurface: isDark,
                                  onTap: cfg.onBack!,
                                ),
                                const SizedBox(width: 4),
                              ],
                              if (cfg.showBrand)
                                Flexible(
                                  child: MouseRegion(
                                    cursor: cfg.onBrandTap != null
                                        ? SystemMouseCursors.click
                                        : SystemMouseCursors.basic,
                                    child: GestureDetector(
                                      key: const ValueKey('home-brand-logo'),
                                      behavior: HitTestBehavior.opaque,
                                      onTap: cfg.onBrandTap,
                                      child: Padding(
                                        padding: const EdgeInsets.symmetric(
                                          horizontal: 6,
                                          vertical: 2,
                                        ),
                                        child: Opacity(
                                          opacity:
                                              widget.isFocused ? 0.98 : 0.68,
                                          child: MarcoBrandLogo(
                                            iconSize:
                                                showFullWordmark ? 36 : 26,
                                            showWordmark: showFullWordmark,
                                            forceLightInk: isDark,
                                            darkSurfaceOverride: isDark,
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              if (cfg.privacyUnlocked &&
                                  cfg.onLockPrivacy != null) ...[
                                const SizedBox(width: 8),
                                _PrivacyBadgePill(
                                  darkSurface: isDark,
                                  onTap: cfg.onLockPrivacy!,
                                ),
                              ],
                            ],
                          ),
                        ),
                      ),
                    ),
                    const Expanded(
                      child: DragToMoveArea(child: SizedBox.expand()),
                    ),
                    // Right: Standard Windows 11 caption controls
                    _WindowsCaptionButton(
                      key: const ValueKey('win-titlebar-fullscreen'),
                      tooltip: widget.isFullScreen ? '退出全屏 (F11)' : '全屏 (F11)',
                      onTap: widget.onToggleFullScreen ??
                          () => unawaited(
                                WindowsImmersiveFrame.toggleFullScreenWindow(),
                              ),
                      icon: widget.isFullScreen
                          ? CupertinoIcons.fullscreen_exit
                          : CupertinoIcons.fullscreen,
                      iconSize: 12.5,
                      darkSurface: isDark,
                    ),
                    _WindowsCaptionButton(
                      key: const ValueKey('win-titlebar-minimize'),
                      tooltip: '最小化',
                      onTap: widget.onMinimize,
                      icon: CupertinoIcons.minus,
                      iconSize: 13,
                      darkSurface: isDark,
                    ),
                    ValueListenableBuilder<bool>(
                      valueListenable: WindowsChromeBridge.maximizeNcHovered,
                      builder: (context, ncHovered, _) => _WindowsCaptionButton(
                        key: const ValueKey('win-titlebar-maximize'),
                        measureKey: _maximizeKey,
                        tooltip: widget.isMaximized ? '向下还原' : '最大化',
                        onTap: widget.onToggleMaximize,
                        icon: widget.isMaximized
                            ? CupertinoIcons.uiwindow_split_2x1
                            : CupertinoIcons.square,
                        iconSize: 12,
                        darkSurface: isDark,
                        externalHover: ncHovered,
                      ),
                    ),
                    _WindowsCaptionButton(
                      key: const ValueKey('win-titlebar-close'),
                      tooltip: '关闭',
                      isClose: true,
                      onTap: widget.onClose,
                      icon: CupertinoIcons.xmark,
                      iconSize: 13,
                      darkSurface: isDark,
                    ),
                  ],
                ),
              ],
            ),
          );
          if (barBlur > 0.8) {
            return ClipRect(
              child: BackdropFilter(
                filter: ImageFilter.blur(sigmaX: barBlur, sigmaY: barBlur),
                child: barInner,
              ),
            );
          }
          return barInner;
        },
      ),
    );
  }
}

class _PrivacyBadgePill extends StatelessWidget {
  final bool darkSurface;
  final VoidCallback onTap;

  const _PrivacyBadgePill({
    required this.darkSurface,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      child: GestureDetector(
        key: const ValueKey('win-titlebar-privacy-pill'),
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
          decoration: BoxDecoration(
            color: darkSurface
                ? const Color(0x338B5CF6)
                : const Color(0x1F7C3AED),
            borderRadius: BorderRadius.circular(5),
            border: Border.all(
              color: const Color(0x668B5CF6),
              width: 1,
            ),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                CupertinoIcons.lock_open_fill,
                size: 11,
                color: darkSurface
                    ? const Color(0xFFC4B5FD)
                    : const Color(0xFF6D28D9),
              ),
              const SizedBox(width: 4),
              Text(
                '隐私空间 · 锁定',
                style: TextStyle(
                  fontSize: 11,
                  fontWeight: FontWeight.w600,
                  color: darkSurface
                      ? const Color(0xFFDDD6FE)
                      : const Color(0xFF5B21B6),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _TitleBarInlineButton extends StatefulWidget {
  final String tooltip;
  final IconData icon;
  final bool darkSurface;
  final VoidCallback onTap;

  const _TitleBarInlineButton({
    super.key,
    required this.tooltip,
    required this.icon,
    required this.darkSurface,
    required this.onTap,
  });

  @override
  State<_TitleBarInlineButton> createState() => _TitleBarInlineButtonState();
}

class _TitleBarInlineButtonState extends State<_TitleBarInlineButton> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final bg = _hovered
        ? (widget.darkSurface
            ? const Color(0x1EFFFFFF)
            : const Color(0x120F172A))
        : Colors.transparent;
    final fg = widget.darkSurface
        ? const Color(0xE0FFFFFF)
        : const Color(0xE018212F);

    final box = AnimatedContainer(
      duration: const Duration(milliseconds: 100),
      width: 30,
      height: 26,
      margin: const EdgeInsets.symmetric(vertical: 6),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(5),
      ),
      alignment: Alignment.center,
      child: Icon(widget.icon, size: 13.5, color: fg),
    );

    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: Overlay.maybeOf(context) != null
            ? Tooltip(
                message: widget.tooltip,
                waitDuration: const Duration(milliseconds: 500),
                child: box,
              )
            : box,
      ),
    );
  }
}

class _WindowsCaptionButton extends StatefulWidget {
  final GlobalKey? measureKey;
  final String tooltip;
  final IconData icon;
  final double iconSize;
  final bool isClose;
  final bool darkSurface;
  final bool externalHover;
  final VoidCallback onTap;

  const _WindowsCaptionButton({
    super.key,
    this.measureKey,
    required this.tooltip,
    required this.icon,
    required this.iconSize,
    required this.onTap,
    this.isClose = false,
    this.darkSurface = true,
    this.externalHover = false,
  });

  @override
  State<_WindowsCaptionButton> createState() => _WindowsCaptionButtonState();
}

class _WindowsCaptionButtonState extends State<_WindowsCaptionButton> {
  bool _hovered = false;
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final activeHover = _hovered || widget.externalHover;
    final Color bg;
    if (_pressed) {
      bg = widget.isClose
          ? const Color(0xFFC50F1F)
          : (widget.darkSurface
              ? const Color(0x2EFFFFFF)
              : const Color(0x1E0F172A));
    } else if (activeHover) {
      bg = widget.isClose
          ? const Color(0xFFE81123)
          : (widget.darkSurface
              ? const Color(0x1FFFFFFF)
              : const Color(0x120F172A));
    } else {
      bg = Colors.transparent;
    }

    final iconColor = (activeHover && widget.isClose)
        ? Colors.white
        : (widget.darkSurface
            ? const Color(0xD8FFFFFF)
            : const Color(0xD818212F));

    final buttonBox = AnimatedContainer(
      key: widget.measureKey,
      duration: const Duration(milliseconds: 100),
      width: 46,
      height: WindowsImmersiveFrame.titleBarHeight,
      color: bg,
      alignment: Alignment.center,
      child: Icon(
        widget.icon,
        size: widget.iconSize,
        color: iconColor,
      ),
    );

    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() {
        _hovered = false;
        _pressed = false;
      }),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: (_) => setState(() => _pressed = true),
        onTapUp: (_) => setState(() => _pressed = false),
        onTapCancel: () => setState(() => _pressed = false),
        onTap: widget.onTap,
        child: Overlay.maybeOf(context) != null
            ? Tooltip(
                message: widget.tooltip,
                waitDuration: const Duration(milliseconds: 550),
                child: buttonBox,
              )
            : buttonBox,
      ),
    );
  }
}

/// Navigator observer tracking active modal [PopupRoute]s so global `Ctrl+F`
/// never opens floating search over an open dialog, menu, or bottom sheet.
class WindowsModalRouteObserver extends NavigatorObserver {
  final Set<Route<dynamic>> _activePopups = <Route<dynamic>>{};

  void _sync() {
    WindowsImmersiveFrame.activeModalRouteCount.value = _activePopups.length;
  }

  void reset() {
    if (_activePopups.isEmpty) return;
    _activePopups.clear();
    _sync();
  }

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (route is PopupRoute) {
      _activePopups.add(route);
      _sync();
    }
  }

  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (_activePopups.remove(route)) _sync();
  }

  @override
  void didRemove(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (_activePopups.remove(route)) _sync();
  }

  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    var changed = false;
    if (oldRoute != null && _activePopups.remove(oldRoute)) changed = true;
    if (newRoute is PopupRoute && _activePopups.add(newRoute)) changed = true;
    if (changed) _sync();
  }
}

/// Hosts a local [Overlay] ancestor above [MaterialApp]'s [Navigator] so
/// [WindowsFloatingSearchOverlay] (TextField selection, Tooltip) never throws
/// `No Overlay widget found` when hosted in [WindowsImmersiveFrame].
class _WindowsSearchLocalOverlayHost extends StatefulWidget {
  final Listenable listenable;
  final WidgetBuilder builder;

  const _WindowsSearchLocalOverlayHost({
    required this.listenable,
    required this.builder,
  });

  @override
  State<_WindowsSearchLocalOverlayHost> createState() =>
      _WindowsSearchLocalOverlayHostState();
}

class _WindowsSearchLocalOverlayHostState
    extends State<_WindowsSearchLocalOverlayHost> {
  late final OverlayEntry _entry;

  @override
  void initState() {
    super.initState();
    _entry = OverlayEntry(
      builder: (overlayContext) => ListenableBuilder(
        listenable: widget.listenable,
        builder: (ctx, _) => widget.builder(ctx),
      ),
    );
  }

  @override
  void dispose() {
    _entry
      ..remove()
      ..dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Overlay(initialEntries: <OverlayEntry>[_entry]);
  }
}
