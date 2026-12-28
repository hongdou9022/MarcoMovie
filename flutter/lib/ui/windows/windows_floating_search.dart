// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:math' as math;

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'windows_fluent_tokens.dart';

/// Request payload passed to [WindowsFloatingSearchOverlay] when invoked
/// globally via `Ctrl+F`.
class WindowsFloatingSearchRequest {
  final String initialQuery;
  final List<String> history;
  final bool isPrivate;
  final bool showAiSearch;
  final VoidCallback? onOpenAiSearch;
  final String searchMode;
  final ValueChanged<String>? onSearchModeChanged;
  final VoidCallback? onOpenPanConfig;
  final Rect? Function()? resolveTargetBarRect;
  final ValueChanged<String> onCommitSearch;
  final VoidCallback onDismissed;

  const WindowsFloatingSearchRequest({
    required this.initialQuery,
    required this.history,
    required this.isPrivate,
    this.showAiSearch = false,
    this.onOpenAiSearch,
    this.searchMode = 'subscription',
    this.onSearchModeChanged,
    this.onOpenPanConfig,
    this.resolveTargetBarRect,
    required this.onCommitSearch,
    required this.onDismissed,
  });
}

/// Standalone Windows 11 Fluent floating search bar invoked globally with
/// `Ctrl+F`.
///
/// - Uses matte frosted ceramic (`WinFrostedCeramic`) floating surface (zero
///   iOS Liquid Glass specular arcs).
/// - Submitting a search (Enter, button, or history chip) smoothly morphs the
///   floating search bar into the full Search page's header search box with
///   continuous motion while live results stream underneath.
class WindowsFloatingSearchOverlay extends StatefulWidget {
  final WindowsFloatingSearchRequest request;

  const WindowsFloatingSearchOverlay({
    super.key,
    required this.request,
  });

  @override
  State<WindowsFloatingSearchOverlay> createState() =>
      _WindowsFloatingSearchOverlayState();
}

class _WindowsFloatingSearchOverlayState
    extends State<WindowsFloatingSearchOverlay> with TickerProviderStateMixin {
  late final TextEditingController _controller;
  late final FocusNode _focusNode;
  late final AnimationController _entryCtrl;
  late final AnimationController _expandCtrl;
  final GlobalKey _barKey = GlobalKey();

  bool _expanding = false;
  bool _dismissing = false;
  late String _activeMode;
  Rect? _startBarRect;
  Rect? _targetBarRect;

  @override
  void initState() {
    super.initState();
    _activeMode = widget.request.searchMode;
    _controller = TextEditingController(text: widget.request.initialQuery);
    if (_controller.text.isNotEmpty) {
      _controller.selection = TextSelection(
        baseOffset: 0,
        extentOffset: _controller.text.length,
      );
    }
    _focusNode = FocusNode();
    _entryCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 190),
      reverseDuration: const Duration(milliseconds: 140),
    )..forward();
    _expandCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 320),
    );
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && !_expanding && !_dismissing) {
        _focusNode.requestFocus();
      }
    });
  }

  @override
  void dispose() {
    _entryCtrl.dispose();
    _expandCtrl.dispose();
    _focusNode.dispose();
    _controller.dispose();
    super.dispose();
  }

  Future<void> _dismiss() async {
    if (_dismissing || _expanding) return;
    _dismissing = true;
    _focusNode.unfocus();
    await _entryCtrl.reverse();
    if (mounted) {
      widget.request.onDismissed();
    }
  }

  Rect _fallbackTargetRect(Size viewport) {
    final pad = WinFluentTokens.stagePadding(viewport.width);
    const leftClearance = 88.0;
    const topBar = 46.0;
    final left = math.min(leftClearance + pad, math.max(16.0, viewport.width - 296.0));
    final width = math.max(240.0, viewport.width - left - pad);
    return Rect.fromLTWH(left, topBar + 64.0, width, 54.0);
  }

  double _floatingWidthFor(Size viewport) {
    final maxAllowed = math.max(280.0, viewport.width - 32.0);
    return (viewport.width * 0.48).clamp(math.min(420.0, maxAllowed), math.min(620.0, maxAllowed));
  }

  Future<void> _submit(String raw) async {
    if (_expanding || _dismissing) return;
    final kw = raw.trim();
    if (kw.isEmpty) {
      _focusNode.requestFocus();
      return;
    }
    _controller.text = kw;
    _focusNode.unfocus();

    final box = _barKey.currentContext?.findRenderObject() as RenderBox?;
    final viewport = MediaQuery.sizeOf(context);
    final floatingWidth = _floatingWidthFor(viewport);
    final floatingLeft = (viewport.width - floatingWidth) / 2;
    final floatingTop = (viewport.height * 0.17).clamp(64.0, 168.0);
    if (box != null && box.hasSize) {
      final rawRect = box.localToGlobal(Offset.zero) & box.size;
      _startBarRect = Rect.fromLTWH(
        rawRect.left,
        rawRect.top,
        rawRect.width,
        rawRect.height.clamp(48.0, 64.0),
      );
    } else {
      _startBarRect = Rect.fromLTWH(floatingLeft, floatingTop, floatingWidth, 56.0);
    }

    setState(() => _expanding = true);

    // Trigger navigation + search immediately so results begin streaming
    // underneath while the floating bar morphs seamlessly into the Search page.
    widget.request.onCommitSearch(kw);

    // Wait one frame so the Search page mounts and reports its real search bar rect.
    await WidgetsBinding.instance.endOfFrame;
    if (!mounted) return;
    _targetBarRect =
        widget.request.resolveTargetBarRect?.call() ??
            _fallbackTargetRect(viewport);

    await _expandCtrl.forward();
    if (mounted) {
      widget.request.onDismissed();
    }
  }

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final viewport = MediaQuery.sizeOf(context);
    final floatingWidth = _floatingWidthFor(viewport);
    final floatingTop = (viewport.height * 0.17).clamp(64.0, 168.0);
    final maxCardHeight = math.max(140.0, viewport.height - floatingTop - 24.0);
    final history = widget.request.history.take(8).toList(growable: false);

    return CallbackShortcuts(
      bindings: <ShortcutActivator, VoidCallback>{
        const SingleActivator(LogicalKeyboardKey.escape): () => _dismiss(),
      },
      child: FocusScope(
        autofocus: true,
        child: Material(
          key: const ValueKey('windows-floating-search-overlay'),
          type: MaterialType.transparency,
          child: AnimatedBuilder(
            animation: Listenable.merge(<Listenable>[_entryCtrl, _expandCtrl]),
            builder: (context, _) {
              final entryT = Curves.easeOutCubic.transform(_entryCtrl.value);
              final expandT = Curves.easeOutCubic.transform(_expandCtrl.value);

              if (_expanding) {
                final startRect = _startBarRect ??
                    Rect.fromLTWH(
                      (viewport.width - floatingWidth) / 2,
                      floatingTop,
                      floatingWidth,
                      56.0,
                    );
                final endRect = _targetBarRect ?? _fallbackTargetRect(viewport);
                final currentRect = Rect.lerp(startRect, endRect, expandT)!;
                final barOpacity = expandT < 0.72
                    ? 1.0
                    : (1.0 - ((expandT - 0.72) / 0.28)).clamp(0.0, 1.0);
                final scrimOpacity = (1.0 - expandT * 1.25).clamp(0.0, 1.0);
                final pageExpandHeight =
                    (viewport.height - currentRect.bottom).clamp(0.0, viewport.height) *
                        expandT;
                final pageVeilOpacity = (1.0 - expandT).clamp(0.0, 1.0) * 0.55;

                return IgnorePointer(
                  child: Stack(
                    fit: StackFit.expand,
                    children: [
                      if (scrimOpacity > 0.005)
                        ColoredBox(
                          color: Colors.black.withValues(
                            alpha: (t.dark ? 0.44 : 0.20) * scrimOpacity,
                          ),
                        ),
                      // Expanding search-page veil unfolding smoothly below the
                      // morphing bar so the bar visibly expands into the page.
                      if (pageVeilOpacity > 0.01 && pageExpandHeight > 4)
                        Positioned(
                          key: const ValueKey(
                            'windows-floating-search-expand-veil',
                          ),
                          left: currentRect.left,
                          top: currentRect.bottom - 4,
                          width: currentRect.width,
                          height: pageExpandHeight,
                          child: Opacity(
                            opacity: pageVeilOpacity,
                            child: Container(
                              decoration: BoxDecoration(
                                color: t.stageCanvas,
                                borderRadius: const BorderRadius.vertical(
                                  bottom: Radius.circular(12),
                                ),
                                border: Border.all(color: t.strokeSubtle),
                              ),
                            ),
                          ),
                        ),
                      Positioned(
                        left: currentRect.left,
                        top: currentRect.top,
                        width: currentRect.width,
                        height: currentRect.height,
                        child: Opacity(
                          opacity: barOpacity,
                          child: WinFrostedCeramic(
                            radius: 14.0 - 4.0 * expandT,
                            darkOverride: t.dark,
                            blurSigma: 16.0 * (1.0 - expandT * 0.5),
                            borderColor: Color.lerp(
                              t.accent.withValues(alpha: 0.72),
                              t.strokeSubtle,
                              expandT,
                            ),
                            borderWidth: 1.2,
                            padding: const EdgeInsets.symmetric(horizontal: 16),
                            child: Row(
                              children: [
                                Icon(
                                  CupertinoIcons.search,
                                  size: 16,
                                  color: t.accent,
                                ),
                                const SizedBox(width: 12),
                                Expanded(
                                  child: Text(
                                    _controller.text.trim(),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: t.inkPrimary,
                                      fontSize: 14.5,
                                      fontWeight: FontWeight.w500,
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 10),
                                SizedBox(
                                  width: 16,
                                  height: 16,
                                  child: CircularProgressIndicator(
                                    strokeWidth: 2,
                                    color: t.accent,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ],
                  ),
                );
              }

              return Stack(
                fit: StackFit.expand,
                children: [
                  GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: _dismiss,
                    child: ColoredBox(
                      color: Colors.black.withValues(
                        alpha: (t.dark ? 0.44 : 0.22) * entryT,
                      ),
                    ),
                  ),
                  Positioned(
                    top: floatingTop,
                    left: 0,
                    right: 0,
                    child: Center(
                      child: Opacity(
                        opacity: entryT,
                        child: Transform.translate(
                          offset: Offset(0, (1.0 - entryT) * -14.0),
                          child: Transform.scale(
                            scale: 0.97 + 0.03 * entryT,
                            child: ConstrainedBox(
                              constraints: BoxConstraints(
                                maxWidth: floatingWidth,
                                minWidth: floatingWidth,
                                maxHeight: maxCardHeight,
                              ),
                              child: WinFrostedCeramic(
                                radius: 16.0,
                                darkOverride: t.dark,
                                blurSigma: 18.0,
                                borderColor: t.accent.withValues(
                                  alpha: t.dark ? 0.50 : 0.42,
                                ),
                                borderWidth: 1.2,
                                child: SingleChildScrollView(
                                  child: Column(
                                    mainAxisSize: MainAxisSize.min,
                                    crossAxisAlignment:
                                        CrossAxisAlignment.stretch,
                                    children: [
                                      Padding(
                                        key: _barKey,
                                        padding: const EdgeInsets.fromLTRB(
                                          16,
                                          6,
                                          10,
                                          6,
                                        ),
                                          child: Row(
                                            children: [
                                              Icon(
                                                CupertinoIcons.search,
                                                size: 17,
                                                color: t.accent,
                                              ),
                                              const SizedBox(width: 12),
                                              Expanded(
                                                child: TextField(
                                                  key: const ValueKey(
                                                    'windows-floating-search-input',
                                                  ),
                                                  controller: _controller,
                                                  focusNode: _focusNode,
                                                  autofocus: true,
                                                  textInputAction:
                                                      TextInputAction.search,
                                                  style: TextStyle(
                                                    color: t.inkPrimary,
                                                    fontSize: 15,
                                                    fontWeight: FontWeight.w500,
                                                  ),
                                                  decoration: InputDecoration(
                                                    hintText: widget
                                                            .request.isPrivate
                                                        ? '在隐私空间中搜索影片…'
                                                        : (_activeMode == 'pan'
                                                            ? '搜索网盘分享资源（PanSou / 盘搜源）…'
                                                            : '搜索影片、剧集、演员…'),
                                                    hintStyle: TextStyle(
                                                      color: t.inkTertiary,
                                                      fontSize: 14.5,
                                                    ),
                                                    border: InputBorder.none,
                                                    isDense: true,
                                                    contentPadding:
                                                        const EdgeInsets
                                                            .symmetric(
                                                      vertical: 12,
                                                    ),
                                                  ),
                                                  onChanged: (_) =>
                                                      setState(() {}),
                                                  onSubmitted: (value) {
                                                    if (_controller.value
                                                        .isComposingRangeValid) {
                                                      return;
                                                    }
                                                    _submit(value);
                                                  },
                                                ),
                                              ),
                                              if (_controller.text.isNotEmpty)
                                                IconButton(
                                                  tooltip: '清空',
                                                  visualDensity:
                                                      VisualDensity.compact,
                                                  icon: Icon(
                                                    CupertinoIcons
                                                        .xmark_circle_fill,
                                                    size: 16,
                                                    color: t.inkTertiary,
                                                  ),
                                                  onPressed: () {
                                                    _controller.clear();
                                                    setState(() {});
                                                    _focusNode.requestFocus();
                                                  },
                                                ),
                                              if (widget.request
                                                      .onSearchModeChanged !=
                                                  null) ...[
                                                const SizedBox(width: 4),
                                                WinFluentButton(
                                                  '订阅源',
                                                  key: const ValueKey(
                                                    'windows-floating-search-mode-vod',
                                                  ),
                                                  compact: true,
                                                  selected:
                                                      _activeMode != 'pan',
                                                  onPressed: () {
                                                    if (_activeMode ==
                                                        'subscription') {
                                                      return;
                                                    }
                                                    setState(() => _activeMode =
                                                        'subscription');
                                                    widget.request
                                                        .onSearchModeChanged!(
                                                      'subscription',
                                                    );
                                                    _focusNode.requestFocus();
                                                  },
                                                ),
                                                const SizedBox(width: 4),
                                                WinFluentButton(
                                                  '盘搜',
                                                  key: const ValueKey(
                                                    'windows-floating-search-mode-pan',
                                                  ),
                                                  compact: true,
                                                  selected:
                                                      _activeMode == 'pan',
                                                  onPressed: () {
                                                    if (_activeMode == 'pan') {
                                                      return;
                                                    }
                                                    setState(() =>
                                                        _activeMode = 'pan');
                                                    widget.request
                                                        .onSearchModeChanged!(
                                                      'pan',
                                                    );
                                                    _focusNode.requestFocus();
                                                  },
                                                ),
                                              ],
                                              if (widget.request.showAiSearch &&
                                                  widget.request
                                                          .onOpenAiSearch !=
                                                      null) ...[
                                                const SizedBox(width: 4),
                                                WinFluentButton(
                                                  'AI 找片',
                                                  icon: CupertinoIcons.sparkles,
                                                  compact: true,
                                                  onPressed: () {
                                                    widget.request
                                                        .onDismissed();
                                                    widget.request
                                                        .onOpenAiSearch!();
                                                  },
                                                ),
                                              ],
                                              const SizedBox(width: 6),
                                              WinFluentButton(
                                                '搜索',
                                                key: const ValueKey(
                                                  'windows-floating-search-submit',
                                                ),
                                                primary: true,
                                                compact: true,
                                                onPressed: () =>
                                                    _submit(_controller.text),
                                              ),
                                            ],
                                          ),
                                        ),
                                        if (history.isNotEmpty) ...[
                                          Divider(
                                            height: 1,
                                            color: t.strokeSubtle,
                                          ),
                                          Padding(
                                            padding: const EdgeInsets.fromLTRB(
                                              16,
                                              10,
                                              16,
                                              12,
                                            ),
                                            child: Column(
                                              crossAxisAlignment:
                                                  CrossAxisAlignment.start,
                                              children: [
                                                Text(
                                                  '最近搜索',
                                                  style: TextStyle(
                                                    color: t.inkTertiary,
                                                    fontSize: 11.5,
                                                    fontWeight: FontWeight.w600,
                                                  ),
                                                ),
                                                const SizedBox(height: 8),
                                                Wrap(
                                                  spacing: 6,
                                                  runSpacing: 6,
                                                  children: [
                                                    for (final word in history)
                                                      WinFluentButton(
                                                        word,
                                                        compact: true,
                                                        onPressed: () =>
                                                            _submit(word),
                                                      ),
                                                  ],
                                                ),
                                              ],
                                            ),
                                          ),
                                        ],
                                        Container(
                                          padding: const EdgeInsets.symmetric(
                                            horizontal: 16,
                                            vertical: 7,
                                          ),
                                          decoration: BoxDecoration(
                                            color: t.controlFill,
                                            borderRadius:
                                                const BorderRadius.vertical(
                                              bottom: Radius.circular(11),
                                            ),
                                            border: Border(
                                              top: BorderSide(
                                                color: t.strokeSubtle,
                                              ),
                                            ),
                                          ),
                                          child: Row(
                                            children: [
                                              _KeyCapHint(
                                                label: 'Enter',
                                                caption: '展开搜索页',
                                                tokens: t,
                                              ),
                                              const SizedBox(width: 14),
                                              _KeyCapHint(
                                                label: 'Esc',
                                                caption: '关闭',
                                                tokens: t,
                                              ),
                                              const Spacer(),
                                              Text(
                                                '全局快捷键 Ctrl+F',
                                                style: TextStyle(
                                                  color: t.inkTertiary,
                                                  fontSize: 11,
                                                ),
                                              ),
                                            ],
                                          ),
                                        ),
                                      ],
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ),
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

class _KeyCapHint extends StatelessWidget {
  final String label;
  final String caption;
  final WinFluentTokens tokens;

  const _KeyCapHint({
    required this.label,
    required this.caption,
    required this.tokens,
  });

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
          decoration: BoxDecoration(
            color: tokens.cardSurface,
            borderRadius: BorderRadius.circular(4),
            border: Border.all(color: tokens.strokeSubtle),
          ),
          child: Text(
            label,
            style: TextStyle(
              color: tokens.inkSecondary,
              fontSize: 10.5,
              fontWeight: FontWeight.w600,
            ),
          ),
        ),
        const SizedBox(width: 5),
        Text(
          caption,
          style: TextStyle(
            color: tokens.inkTertiary,
            fontSize: 11,
          ),
        ),
      ],
    );
  }
}
