// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:math' as math;

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../../core/models.dart';
import '../live_station_badge.dart';
import 'windows_fluent_tokens.dart';

/// Structured PC-desktop Live TV workspace for Windows.
///
/// Organizes Live TV cleanly into 3 direct-action zones:
/// 1. **Top Command Bar**: Live source selector dropdown (with duplicate-name
///    disambiguation & total channel count) paired with a grouped source
///    management toolbar (`独立导入` / `测速归类` / `管理来源`).
/// 2. **Primary Theater Stage (Left)**: Embedded live player with a direct
///    now-playing info & 1-click line-switcher strip underneath (or a clean
///    quick-start grid when idle).
/// 3. **Integrated Channel Navigator (Right)**: Unified search bar + vertical
///    category rail (`全部`, `央视`, `卫视`, …) + high-density channel list.
class WindowsLiveWorkspace extends StatelessWidget {
  final double horizontalPadding;
  final List<LiveSource> sources;
  final int selectedSourceIndex;
  final List<LiveGroup> displayGroups;
  final int selectedGroupIndex;
  final TextEditingController searchController;
  final String searchQuery;
  final bool loading;
  final bool probing;
  final String? errorMessage;
  final LiveChannel? activeChannel;
  final int activeLineIndex;
  final Widget playerWidget;
  final ValueChanged<int> onSelectSource;
  final ValueChanged<int> onSelectGroup;
  final ValueChanged<String> onSearchChanged;
  final VoidCallback onClearSearch;
  final VoidCallback onReloadSource;
  final void Function(LiveChannel channel, [int lineIndex]) onPlayChannel;
  final VoidCallback onImportSource;
  final VoidCallback onToggleProbe;
  final VoidCallback onManageSources;
  final VoidCallback? onExpandFullscreen;

  const WindowsLiveWorkspace({
    super.key,
    required this.horizontalPadding,
    required this.sources,
    required this.selectedSourceIndex,
    required this.displayGroups,
    required this.selectedGroupIndex,
    required this.searchController,
    required this.searchQuery,
    required this.loading,
    required this.probing,
    required this.errorMessage,
    required this.activeChannel,
    required this.activeLineIndex,
    required this.playerWidget,
    required this.onSelectSource,
    required this.onSelectGroup,
    required this.onSearchChanged,
    required this.onClearSearch,
    required this.onReloadSource,
    required this.onPlayChannel,
    required this.onImportSource,
    required this.onToggleProbe,
    required this.onManageSources,
    this.onExpandFullscreen,
  });

  /// Disambiguates duplicate source names (e.g. two `Kimentanm` entries from
  /// different URLs/subscriptions) so the selector never shows confusing clones.
  static List<String> disambiguatedSourceLabels(List<LiveSource> sources) {
    final totals = <String, int>{};
    for (final s in sources) {
      final key = s.name.trim();
      totals[key] = (totals[key] ?? 0) + 1;
    }
    final seen = <String, int>{};
    return [
      for (final s in sources)
        () {
          final base = s.name.trim().isEmpty ? '未命名直播源' : s.name.trim();
          if ((totals[base] ?? 0) <= 1) return base;
          final idx = (seen[base] ?? 0) + 1;
          seen[base] = idx;
          final host = Uri.tryParse(s.url)?.host ?? '';
          if (host.isNotEmpty) {
            final shortHost = host.replaceFirst(RegExp(r'^www\.'), '');
            return '$base #$idx ($shortHost)';
          }
          return '$base #$idx';
        }(),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final safeSourceIdx =
        sources.isEmpty ? 0 : selectedSourceIndex.clamp(0, sources.length - 1);
    final sourceLabels = disambiguatedSourceLabels(sources);
    final activeSourceLabel =
        sourceLabels.isNotEmpty ? sourceLabels[safeSourceIdx] : '未选择直播源';

    final query = searchQuery.trim().toLowerCase();
    final safeGroupIdx = displayGroups.isEmpty
        ? -1
        : selectedGroupIndex.clamp(-1, displayGroups.length - 1);
    final totalChannelCount = displayGroups.fold<int>(
      0,
      (sum, g) => sum + g.channels.length,
    );
    final channels = <LiveChannel>[
      for (var i = 0; i < displayGroups.length; i++)
        if (query.isNotEmpty || safeGroupIdx < 0 || i == safeGroupIdx)
          for (final ch in displayGroups[i].channels)
            if (query.isEmpty ||
                ch.name.toLowerCase().contains(query) ||
                displayGroups[i].name.toLowerCase().contains(query))
              ch,
    ];

    return Padding(
      key: const ValueKey('windows-live-workspace'),
      padding: EdgeInsets.fromLTRB(
        horizontalPadding,
        8,
        horizontalPadding,
        18,
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          _buildCommandBar(
            context,
            t: t,
            sourceLabels: sourceLabels,
            safeSourceIdx: safeSourceIdx,
            activeSourceLabel: activeSourceLabel,
            totalChannelCount: totalChannelCount,
          ),
          const SizedBox(height: 12),
          Expanded(
            child: LayoutBuilder(
              builder: (context, box) {
                final isWide = box.maxWidth >= 900;
                final showDualPaneRight = box.maxWidth >= 1140;
                final rightPanelWidth = showDualPaneRight
                    ? math.min(430.0, math.max(380.0, box.maxWidth * 0.34))
                    : 320.0;

                final stageColumn = _buildStageColumn(
                  context,
                  t: t,
                  activeSourceLabel: activeSourceLabel,
                  totalChannelCount: totalChannelCount,
                  quickPickChannels: channels.take(6).toList(growable: false),
                );
                final navigatorPanel = _buildChannelNavigator(
                  context,
                  t: t,
                  channels: channels,
                  totalChannelCount: totalChannelCount,
                  dualPane: showDualPaneRight,
                );

                if (isWide) {
                  return Row(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Expanded(child: stageColumn),
                      const SizedBox(width: 16),
                      SizedBox(width: rightPanelWidth, child: navigatorPanel),
                    ],
                  );
                }
                return SingleChildScrollView(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      SizedBox(
                        height: (box.maxWidth * 9 / 16).clamp(210.0, 360.0) +
                            (activeChannel != null ? 58.0 : 0.0),
                        child: stageColumn,
                      ),
                      const SizedBox(height: 12),
                      SizedBox(height: 400, child: navigatorPanel),
                    ],
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildCommandBar(
    BuildContext context, {
    required WinFluentTokens t,
    required List<String> sourceLabels,
    required int safeSourceIdx,
    required String activeSourceLabel,
    required int totalChannelCount,
  }) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
      decoration: WinFluentTokens.ceramicDecoration(
        dark: t.dark,
        radius: WinFluentTokens.radiusCard,
      ),
      child: LayoutBuilder(
        builder: (context, box) {
          final compact = box.maxWidth < 900;
          final showSourceCaption = box.maxWidth >= 980;
          final sourceSelector = PopupMenuButton<int>(
            key: const ValueKey('windows-live-source-picker'),
            tooltip: '切换直播源',
            initialValue: safeSourceIdx,
            color: t.elevatedSurface,
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(10),
              side: BorderSide(color: t.strokeStrong),
            ),
            onSelected: onSelectSource,
            itemBuilder: (_) => [
              for (var i = 0; i < sources.length; i++)
                PopupMenuItem<int>(
                  value: i,
                  child: Row(
                    children: [
                      Icon(
                        i == safeSourceIdx
                            ? CupertinoIcons.checkmark_alt
                            : CupertinoIcons.tv,
                        size: 14,
                        color:
                            i == safeSourceIdx ? t.accent : t.inkSecondary,
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          sourceLabels[i],
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            color: i == safeSourceIdx
                                ? t.accent
                                : t.inkPrimary,
                            fontSize: 13,
                            fontWeight: i == safeSourceIdx
                                ? FontWeight.w600
                                : FontWeight.w400,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
            ],
            child: Container(
              constraints: const BoxConstraints(minHeight: 34, maxWidth: 280),
              padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
              decoration: BoxDecoration(
                color: t.controlFill,
                borderRadius: BorderRadius.circular(
                  WinFluentTokens.radiusControl,
                ),
                border: Border.all(color: t.strokeSubtle),
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(
                    CupertinoIcons.antenna_radiowaves_left_right,
                    size: 14,
                    color: t.accent,
                  ),
                  const SizedBox(width: 8),
                  Flexible(
                    child: Text(
                      activeSourceLabel,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: t.inkPrimary,
                        fontSize: 13,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  if (totalChannelCount > 0) ...[
                    const SizedBox(width: 8),
                    Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 6,
                        vertical: 1.5,
                      ),
                      decoration: BoxDecoration(
                        color: t.accentMuted,
                        borderRadius: BorderRadius.circular(4),
                      ),
                      child: Text(
                        '$totalChannelCount',
                        style: TextStyle(
                          color: t.accent,
                          fontSize: 11,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ],
                  const SizedBox(width: 6),
                  Icon(
                    CupertinoIcons.chevron_down,
                    size: 12,
                    color: t.inkSecondary,
                  ),
                ],
              ),
            ),
          );

          final managementGroup = Wrap(
            spacing: 6,
            runSpacing: 6,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              WinFluentButton(
                '独立导入',
                key: const ValueKey('windows-live-import-btn'),
                icon: CupertinoIcons.add,
                compact: true,
                onPressed: onImportSource,
              ),
              if (displayGroups.isNotEmpty)
                WinFluentButton(
                  probing ? '停止测速' : '测速归类',
                  key: const ValueKey('windows-live-probe-btn'),
                  icon: probing
                      ? CupertinoIcons.stop_fill
                      : CupertinoIcons.speedometer,
                  primary: probing,
                  compact: true,
                  onPressed: onToggleProbe,
                ),
              WinFluentButton(
                '管理来源',
                key: const ValueKey('windows-live-manage-btn'),
                icon: CupertinoIcons.slider_horizontal_3,
                compact: true,
                onPressed: onManageSources,
              ),
            ],
          );

          if (compact) {
            return Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    Text(
                      '直播',
                      style: TextStyle(
                        color: t.inkPrimary,
                        fontSize: 18,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(width: 12),
                    Expanded(child: sourceSelector),
                  ],
                ),
                const SizedBox(height: 8),
                managementGroup,
              ],
            );
          }

          return Row(
            children: [
              Text(
                '直播',
                style: TextStyle(
                  color: t.inkPrimary,
                  fontSize: 19,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.2,
                ),
              ),
              const SizedBox(width: 14),
              Container(
                width: 1,
                height: 20,
                color: t.strokeSubtle,
              ),
              const SizedBox(width: 14),
              if (showSourceCaption) ...[
                Text(
                  '当前直播源',
                  style: TextStyle(
                    color: t.inkTertiary,
                    fontSize: 12,
                    fontWeight: FontWeight.w500,
                  ),
                ),
                const SizedBox(width: 8),
              ],
              Flexible(child: sourceSelector),
              if (sources.length > 1) ...[
                const SizedBox(width: 8),
                Text(
                  '共 ${sources.length} 个源',
                  style: TextStyle(
                    color: t.inkTertiary,
                    fontSize: 12,
                  ),
                ),
              ],
              const Spacer(),
              managementGroup,
            ],
          );
        },
      ),
    );
  }

  Widget _buildStageColumn(
    BuildContext context, {
    required WinFluentTokens t,
    required String activeSourceLabel,
    required int totalChannelCount,
    required List<LiveChannel> quickPickChannels,
  }) {
    final ch = activeChannel;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Expanded(
          child: Container(
            decoration: BoxDecoration(
              color: const Color(0xFF0E1014),
              borderRadius: BorderRadius.circular(WinFluentTokens.radiusCard),
              border: Border.all(color: t.strokeSubtle),
            ),
            clipBehavior: Clip.antiAlias,
            child: ch != null
                ? playerWidget
                : _buildIdleQuickStart(
                    context,
                    t: t,
                    activeSourceLabel: activeSourceLabel,
                    totalChannelCount: totalChannelCount,
                    quickPickChannels: quickPickChannels,
                  ),
          ),
        ),
        if (ch != null) ...[
          const SizedBox(height: 10),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
            decoration: BoxDecoration(
              color: t.cardSurface,
              borderRadius: BorderRadius.circular(WinFluentTokens.radiusCard),
              border: Border.all(color: t.strokeSubtle),
            ),
            child: Row(
              children: [
                LiveStationBadge(channel: ch, size: 32, radius: 7),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        ch.name,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: t.inkPrimary,
                          fontSize: 14,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        '${ch.group} · 线路 ${activeLineIndex + 1}/${math.max(1, ch.urls.length)}${LiveHealthVisual.badgeText(ch) != null ? ' · ${LiveHealthVisual.badgeText(ch)}' : ''}',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: t.inkSecondary,
                          fontSize: 11.5,
                        ),
                      ),
                    ],
                  ),
                ),
                if (ch.urls.length > 1) ...[
                  const SizedBox(width: 10),
                  Flexible(
                    child: SingleChildScrollView(
                      scrollDirection: Axis.horizontal,
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          for (var i = 0; i < ch.urls.length; i++) ...[
                            if (i > 0) const SizedBox(width: 6),
                            WinFluentButton(
                              i < ch.episodes.length &&
                                      ch.episodes[i].name.trim().isNotEmpty
                                  ? ch.episodes[i].name.trim()
                                  : '线路 ${i + 1}',
                              primary: i == activeLineIndex,
                              compact: true,
                              onPressed: () => onPlayChannel(ch, i),
                            ),
                          ],
                        ],
                      ),
                    ),
                  ),
                ],
                if (onExpandFullscreen != null) ...[
                  const SizedBox(width: 8),
                  WinFluentButton(
                    '全屏',
                    icon: CupertinoIcons.fullscreen,
                    compact: true,
                    onPressed: onExpandFullscreen,
                  ),
                ],
              ],
            ),
          ),
        ],
      ],
    );
  }

  Widget _buildIdleQuickStart(
    BuildContext context, {
    required WinFluentTokens t,
    required String activeSourceLabel,
    required int totalChannelCount,
    required List<LiveChannel> quickPickChannels,
  }) {
    return Container(
      decoration: const BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: <Color>[
            Color(0xFF151922),
            Color(0xFF0E1117),
          ],
        ),
      ),
      padding: const EdgeInsets.all(28),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 520),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Container(
                width: 48,
                height: 48,
                decoration: BoxDecoration(
                  color: const Color(0xFF1F2430),
                  borderRadius: BorderRadius.circular(12),
                  border: Border.all(color: const Color(0x24FFFFFF)),
                ),
                alignment: Alignment.center,
                child: const Icon(
                  CupertinoIcons.tv,
                  size: 22,
                  color: Color(0xFFE2BD82),
                ),
              ),
              const SizedBox(height: 14),
              const Text(
                '选择右侧频道，开始观看',
                style: TextStyle(
                  color: Color(0xFFF6F2EC),
                  fontSize: 16,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 6),
              Text(
                loading
                    ? '正在加载「$activeSourceLabel」频道列表…'
                    : '$activeSourceLabel · 共 $totalChannelCount 个频道 · ${displayGroups.length} 个分类',
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: Color(0x99EDE5DA),
                  fontSize: 12.5,
                ),
              ),
              if (quickPickChannels.isNotEmpty) ...[
                const SizedBox(height: 18),
                WinFluentButton(
                  '立即播放首个频道',
                  key: const ValueKey('windows-live-quick-play-first'),
                  icon: CupertinoIcons.play_fill,
                  primary: true,
                  onPressed: () => onPlayChannel(quickPickChannels.first),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildChannelNavigator(
    BuildContext context, {
    required WinFluentTokens t,
    required List<LiveChannel> channels,
    required int totalChannelCount,
    required bool dualPane,
  }) {
    final searchBar = Padding(
      padding: const EdgeInsets.fromLTRB(12, 12, 12, 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Text(
                '频道选择',
                style: TextStyle(
                  color: t.inkPrimary,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const Spacer(),
              Text(
                '${channels.length} / $totalChannelCount',
                style: TextStyle(
                  color: t.inkTertiary,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w500,
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          TextField(
            controller: searchController,
            style: TextStyle(color: t.inkPrimary, fontSize: 13),
            decoration: InputDecoration(
              hintText: '搜索全部频道',
              hintStyle: TextStyle(color: t.inkTertiary, fontSize: 12.5),
              prefixIcon: Icon(
                CupertinoIcons.search,
                size: 15,
                color: t.inkSecondary,
              ),
              suffixIcon: searchQuery.trim().isNotEmpty
                  ? IconButton(
                      tooltip: '清除搜索',
                      icon: Icon(
                        CupertinoIcons.xmark_circle_fill,
                        size: 15,
                        color: t.inkTertiary,
                      ),
                      onPressed: onClearSearch,
                    )
                  : null,
              filled: true,
              fillColor: t.controlFill,
              isDense: true,
              contentPadding: const EdgeInsets.symmetric(
                horizontal: 10,
                vertical: 9,
              ),
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(
                  WinFluentTokens.radiusControl,
                ),
                borderSide: BorderSide(color: t.strokeSubtle),
              ),
              enabledBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(
                  WinFluentTokens.radiusControl,
                ),
                borderSide: BorderSide(color: t.strokeSubtle),
              ),
              focusedBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(
                  WinFluentTokens.radiusControl,
                ),
                borderSide: BorderSide(color: t.accent, width: 1.4),
              ),
            ),
            onChanged: (v) {
              if (searchController.value.isComposingRangeValid) return;
              onSearchChanged(v);
            },
            onSubmitted: onSearchChanged,
          ),
        ],
      ),
    );

    final channelList = channels.isEmpty
        ? Center(
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (loading) ...[
                    SizedBox(
                      width: 20,
                      height: 20,
                      child: CircularProgressIndicator(
                        strokeWidth: 2,
                        color: t.accent,
                      ),
                    ),
                    const SizedBox(height: 10),
                  ],
                  Text(
                    errorMessage ??
                        (loading
                            ? '正在加载频道…'
                            : (searchQuery.trim().isNotEmpty
                                ? '没有匹配频道'
                                : '当前直播源暂无频道')),
                    textAlign: TextAlign.center,
                    style: TextStyle(color: t.inkSecondary, fontSize: 13),
                  ),
                  if (!loading) ...[
                    const SizedBox(height: 12),
                    WinFluentButton(
                      errorMessage != null || searchQuery.trim().isEmpty
                          ? '重新加载'
                          : '清除搜索',
                      compact: true,
                      onPressed:
                          errorMessage != null || searchQuery.trim().isEmpty
                              ? onReloadSource
                              : onClearSearch,
                    ),
                  ],
                ],
              ),
            ),
          )
        : ListView.builder(
            key: const PageStorageKey('windows-live-channels'),
            padding: const EdgeInsets.fromLTRB(8, 6, 8, 10),
            itemCount: channels.length,
            itemBuilder: (_, i) {
              final ch = channels[i];
              final isPlaying = activeChannel != null &&
                  (identical(ch, activeChannel) ||
                      (ch.name == activeChannel!.name &&
                          ch.group == activeChannel!.group));
              final speedBadge = LiveHealthVisual.badgeText(ch);
              return Padding(
                padding: const EdgeInsets.only(bottom: 3),
                child: Material(
                  color: Colors.transparent,
                  child: InkWell(
                    borderRadius: BorderRadius.circular(8),
                    hoverColor: t.controlHover,
                    onTap: () => onPlayChannel(ch),
                    child: Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 7,
                      ),
                      decoration: BoxDecoration(
                        color: isPlaying ? t.accentMuted : Colors.transparent,
                        borderRadius: BorderRadius.circular(8),
                        border: Border.all(
                          color: isPlaying
                              ? t.accent.withValues(alpha: 0.45)
                              : Colors.transparent,
                        ),
                      ),
                      child: Row(
                        children: [
                          Container(
                            width: 3,
                            height: 22,
                            margin: const EdgeInsets.only(right: 8),
                            decoration: BoxDecoration(
                              color: isPlaying ? t.accent : Colors.transparent,
                              borderRadius: BorderRadius.circular(2),
                            ),
                          ),
                          LiveStationBadge(
                            channel: ch,
                            size: 32,
                            radius: 7,
                          ),
                          const SizedBox(width: 9),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Text(
                                  ch.name,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    color: isPlaying
                                        ? t.accent
                                        : t.inkPrimary,
                                    fontSize: 13,
                                    fontWeight: isPlaying
                                        ? FontWeight.w600
                                        : FontWeight.w500,
                                  ),
                                ),
                                const SizedBox(height: 1.5),
                                Text(
                                  '${ch.group} · ${ch.urls.length} 线路${speedBadge != null ? ' · $speedBadge' : ''}',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    color: t.inkTertiary,
                                    fontSize: 11,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          if (ch.urls.length > 1)
                            PopupMenuButton<int>(
                              tooltip: '选择线路',
                              padding: EdgeInsets.zero,
                              iconSize: 16,
                              icon: Icon(
                                CupertinoIcons.ellipsis_vertical,
                                size: 15,
                                color: t.inkSecondary,
                              ),
                              color: t.elevatedSurface,
                              onSelected: (line) => onPlayChannel(ch, line),
                              itemBuilder: (_) => [
                                for (var line = 0;
                                    line < ch.urls.length;
                                    line++)
                                  PopupMenuItem<int>(
                                    value: line,
                                    child: Text(
                                      line < ch.episodes.length &&
                                              ch.episodes[line].name.isNotEmpty
                                          ? ch.episodes[line].name
                                          : '线路 ${line + 1}',
                                    ),
                                  ),
                              ],
                            ),
                        ],
                      ),
                    ),
                  ),
                ),
              );
            },
          );

    return Container(
      decoration: BoxDecoration(
        color: t.cardSurface,
        borderRadius: BorderRadius.circular(WinFluentTokens.radiusCard),
        border: Border.all(color: t.strokeSubtle),
      ),
      clipBehavior: Clip.antiAlias,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          searchBar,
          if (loading)
            LinearProgressIndicator(
              minHeight: 2,
              color: t.accent,
              backgroundColor: t.controlFill,
            )
          else
            Divider(height: 1, color: t.strokeSubtle),
          if (dualPane && displayGroups.isNotEmpty)
            Expanded(
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Container(
                    key: const ValueKey('windows-live-category-rail'),
                    width: 118,
                    decoration: BoxDecoration(
                      color: t.stageCanvas,
                      border: Border(
                        right: BorderSide(color: t.strokeSubtle),
                      ),
                    ),
                    child: ListView(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 6,
                        vertical: 8,
                      ),
                      children: [
                        _LiveCategoryRailItem(
                          label: '全部',
                          count: totalChannelCount,
                          selected: selectedGroupIndex < 0,
                          tokens: t,
                          onTap: () => onSelectGroup(-1),
                        ),
                        for (var i = 0; i < displayGroups.length; i++)
                          _LiveCategoryRailItem(
                            label: displayGroups[i].name,
                            count: displayGroups[i].channels.length,
                            selected: selectedGroupIndex == i,
                            tokens: t,
                            onTap: () => onSelectGroup(i),
                          ),
                      ],
                    ),
                  ),
                  Expanded(child: channelList),
                ],
              ),
            )
          else ...[
            if (displayGroups.isNotEmpty)
              Container(
                key: const ValueKey('windows-live-category-strip'),
                height: 40,
                decoration: BoxDecoration(
                  color: t.stageCanvas,
                  border: Border(
                    bottom: BorderSide(color: t.strokeSubtle),
                  ),
                ),
                child: ListView(
                  scrollDirection: Axis.horizontal,
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 6,
                  ),
                  children: [
                    _LiveCategoryChip(
                      label: '全部',
                      selected: selectedGroupIndex < 0,
                      tokens: t,
                      onTap: () => onSelectGroup(-1),
                    ),
                    for (var i = 0; i < displayGroups.length; i++) ...[
                      const SizedBox(width: 6),
                      _LiveCategoryChip(
                        label:
                            '${displayGroups[i].name} (${displayGroups[i].channels.length})',
                        selected: selectedGroupIndex == i,
                        tokens: t,
                        onTap: () => onSelectGroup(i),
                      ),
                    ],
                  ],
                ),
              ),
            Expanded(child: channelList),
          ],
        ],
      ),
    );
  }
}

class _LiveCategoryRailItem extends StatelessWidget {
  final String label;
  final int count;
  final bool selected;
  final WinFluentTokens tokens;
  final VoidCallback onTap;

  const _LiveCategoryRailItem({
    required this.label,
    required this.count,
    required this.selected,
    required this.tokens,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 3),
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          borderRadius: BorderRadius.circular(6),
          hoverColor: tokens.controlHover,
          onTap: onTap,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 7),
            decoration: BoxDecoration(
              color: selected ? tokens.accentMuted : Colors.transparent,
              borderRadius: BorderRadius.circular(6),
            ),
            child: Row(
              children: [
                Container(
                  width: 3,
                  height: 14,
                  margin: const EdgeInsets.only(right: 6),
                  decoration: BoxDecoration(
                    color: selected ? tokens.accent : Colors.transparent,
                    borderRadius: BorderRadius.circular(2),
                  ),
                ),
                Expanded(
                  child: Text(
                    label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: selected ? tokens.accent : tokens.inkSecondary,
                      fontSize: 12,
                      fontWeight:
                          selected ? FontWeight.w600 : FontWeight.w500,
                    ),
                  ),
                ),
                const SizedBox(width: 4),
                Text(
                  '$count',
                  style: TextStyle(
                    color: selected
                        ? tokens.accent.withValues(alpha: 0.85)
                        : tokens.inkTertiary,
                    fontSize: 10.5,
                    fontWeight: FontWeight.w500,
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

class _LiveCategoryChip extends StatelessWidget {
  final String label;
  final bool selected;
  final WinFluentTokens tokens;
  final VoidCallback onTap;

  const _LiveCategoryChip({
    required this.label,
    required this.selected,
    required this.tokens,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        borderRadius: BorderRadius.circular(6),
        onTap: onTap,
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: selected ? tokens.accent : tokens.controlFill,
            borderRadius: BorderRadius.circular(6),
            border: Border.all(
              color: selected ? tokens.accent : tokens.strokeSubtle,
            ),
          ),
          child: Text(
            label,
            style: TextStyle(
              color: selected ? tokens.accentForeground : tokens.inkPrimary,
              fontSize: 11.5,
              fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
            ),
          ),
        ),
      ),
    );
  }
}
