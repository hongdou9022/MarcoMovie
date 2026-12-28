// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../../core/catpaw_host.dart';
import '../../core/models.dart';
import '../../core/python_source_host.dart';
import '../../core/windows_modules.dart';
import '../windows_appearance.dart';
import 'windows_fluent_tokens.dart';

WindowsModule? windowsModuleFor(CmsSite site) {
  final source = site.resolvedAdapterSite;
  if (source.isPythonSource) return WindowsModule.python;
  if (source.isCatPaw && Uri.tryParse(source.api)?.path != '/api/drpy') {
    return WindowsModule.node;
  }
  return null;
}

String windowsModuleSummary(List<CmsSite> sites) {
  final required =
      sites.map(windowsModuleFor).whereType<WindowsModule>().toSet();
  final missing =
      required.where((m) => WindowsModules.instance.executable(m) == null);
  if (missing.isNotEmpty) {
    return '导入的片源需要下载或启用 ${missing.map((m) => m.label).join('、')}';
  }
  return required.isEmpty ? '按需下载猫源与 Python 脚本运行环境' : '已识别的片源模块均已就绪';
}

class WindowsModulePanel extends StatefulWidget {
  const WindowsModulePanel(
      {super.key, required this.sites, required this.onChanged});
  final List<CmsSite> sites;
  final VoidCallback onChanged;
  @override
  State<WindowsModulePanel> createState() => _WindowsModulePanelState();
}

class _WindowsModulePanelState extends State<WindowsModulePanel> {
  final store = WindowsModules.instance;
  bool working = false;
  String feedback = '';
  Future<void> _run(WindowsModule m, Future<void> Function() action) async {
    if (working || store.busy != null) return;
    setState(() {
      working = true;
      feedback = '';
    });
    final previous = store.message;
    try {
      if (m == WindowsModule.node) {
        await CatPawHost.instance.close();
      } else {
        await PythonSourceHost.instance.resetWindowsRuntime();
      }
      await action();
      if (mounted) widget.onChanged();
    } catch (e) {
      if (mounted) {
        setState(() => feedback = store.message != previous
            ? store.message
            : WindowsModules.describeError(e));
      }
    } finally {
      if (mounted) setState(() => working = false);
    }
  }

  Widget _row(WindowsModule m) {
    final used = widget.sites
        .where((s) => windowsModuleFor(s) == m)
        .map((s) => s.name)
        .toList();
    final installed = store.installed(m);
    final waiting = m.isAddon && store.executable(WindowsModule.python) == null;
    final on = store.enabled(m);
    final local = store.downloaded(m);
    final status = waiting
        ? '需先启用 Python'
        : !installed
            ? '未安装'
            : !on
                ? '已停用'
                : local
                    ? '已下载'
                    : '随应用安装';
    final hint = m.isAddon
        ? m.description
        : m == WindowsModule.node
            ? '猫源服务包 · Node.js 官方源 / npmmirror'
            : 'Python 官方源 / PyPI · 备用 npmmirror / 阿里云';
    final sources = m.isAddon
        ? 'PyPI  ·  import ${m.probe}'
        : used.isEmpty
            ? '当前未识别到依赖此模块的片源'
            : '${used.length} 个片源使用 · ${used.take(3).join('、')}${used.length > 3 ? ' 等' : ''}';
    final t = WinFluentTokens.of(context);
    final required = used.isNotEmpty && (!installed || !on);
    final tone = installed && on
        ? t.success
        : required
            ? t.accent
            : t.inkSecondary;
    final actions = Wrap(spacing: 8, runSpacing: 6, children: [
      WinButton(
          !installed
              ? '下载安装'
              : on
                  ? '停用'
                  : '启用',
          icon: !installed ? CupertinoIcons.arrow_down_circle : null,
          selected: !installed || !on,
          onPressed:
              working || store.busy != null || (waiting && (!installed || !on))
                  ? null
                  : () => _run(
                      m,
                      () => !installed
                          ? store.install(m)
                          : store.setEnabled(m, !on))),
      if (installed)
        WinButton('重新下载',
            onPressed: working || waiting || store.busy != null
                ? null
                : () => _run(m, () => store.install(m))),
      if (local)
        WinButton('卸载下载版',
            foregroundColor: t.danger,
            onPressed: working || store.busy != null
                ? null
                : () => _run(m, () => store.uninstall(m))),
    ]);
    final info =
        Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Wrap(
          spacing: 10,
          runSpacing: 4,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            Text(m.label,
                style: TextStyle(
                    fontWeight: FontWeight.w600,
                    fontSize: 15,
                    color: t.inkPrimary)),
            DecoratedBox(
                decoration: BoxDecoration(
                    color: tone.withValues(alpha: .10),
                    borderRadius: BorderRadius.circular(6)),
                child: Padding(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                    child: Text(required ? '片源需要 · $status' : status,
                        style: TextStyle(
                            color: tone,
                            fontSize: 12,
                            fontWeight: FontWeight.w500)))),
          ]),
      const SizedBox(height: 6),
      Text(hint,
          style: TextStyle(color: t.inkSecondary, fontSize: 12, height: 1.55)),
      Text(sources,
          style: TextStyle(color: t.inkSecondary, fontSize: 12, height: 1.55)),
    ]);
    return Padding(
        key: ValueKey('windows-module-${m.name}'),
        padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 18),
        child: LayoutBuilder(builder: (context, box) {
          final stacked = box.maxWidth < 510 || installed;
          return Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Container(
                width: 38,
                height: 38,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                    color: t.accentMuted,
                    borderRadius: BorderRadius.circular(10)),
                child: Icon(
                    m == WindowsModule.node
                        ? CupertinoIcons.cube_box
                        : CupertinoIcons.chevron_left_slash_chevron_right,
                    color: t.accent,
                    size: 20)),
            const SizedBox(width: 14),
            Expanded(
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                  info,
                  if (stacked) ...[const SizedBox(height: 14), actions],
                ])),
            if (!stacked) ...[
              const SizedBox(width: 12),
              Padding(padding: const EdgeInsets.only(top: 12), child: actions)
            ],
          ]);
        }));
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
      listenable: store,
      builder: (context, _) {
        final scripts = widget.sites
            .where((s) =>
                s.isDrpySource ||
                s.isJavaScriptSource ||
                (s.isCatPaw && Uri.tryParse(s.api)?.path == '/api/drpy'))
            .length;
        final message = feedback.isNotEmpty ? feedback : store.message;
        return Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              WinSettingsGroup(
                  header: '模块管理',
                  footer: '安装前自动校验 SHA-256。优先使用下载版，卸载后保留内置版本。请仅导入可信脚本。',
                  children: [
                    WinSettingsRow(
                        title: windowsModuleSummary(widget.sites),
                        icon: CupertinoIcons.layers_alt,
                        subtitle: '按当前片源自动识别，普通影视接口和直播列表无需下载。'),
                    if (message.isNotEmpty)
                      Padding(
                          padding: const EdgeInsets.all(14),
                          child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(message,
                                    style: TextStyle(
                                        color: winInk(context), fontSize: 13)),
                                if (store.busy != null) ...[
                                  const SizedBox(height: 8),
                                  LinearProgressIndicator(
                                      value: store.progress,
                                      color: winAccent(context))
                                ],
                              ])),
                    for (final m
                        in WindowsModule.values.where((m) => !m.isAddon))
                      _row(m),
                  ]),
              const SizedBox(height: 18),
              WinSettingsGroup(
                  header: 'Python 扩展',
                  footer: '按脚本的 import 或缺失模块提示选装。扩展随 Python 一起运行，停用后下次加载脚本时生效。',
                  children: [
                    for (final m
                        in WindowsModule.values.where((m) => m.isAddon))
                      _row(m),
                  ]),
              const SizedBox(height: 18),
              WinSettingsGroup(
                  header: '内置脚本支持',
                  footer: 'Android JAR 不能直接在 Windows 运行，可在「蜘蛛扩展与网关」配置适配规则或网关。',
                  children: [
                    WinSettingsRow(
                        title: 'QuickJS · JS / DRPY',
                        icon: CupertinoIcons.chevron_left_slash_chevron_right,
                        subtitle: '识别到 $scripts 个 JS 或 DRPY 片源',
                        value: '内置'),
                  ]),
            ]);
      });
}
