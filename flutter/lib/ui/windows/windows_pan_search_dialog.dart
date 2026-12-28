// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../../core/models.dart';
import '../../core/pan_search_hub.dart';
import '../../core/storage_service.dart';
import 'windows_fluent_tokens.dart';

/// Opens the Windows 11 Ceramic & Frosted-Glass Pan-Search (`盘搜`) management
/// dialog supporting self-hosted PanSou servers, custom HTTP GET/POST APIs
/// (with JSON import), and automatic extraction of pan-search sites from added
/// subscriptions.
Future<void> showWindowsPanSearchConfigDialog({
  required BuildContext context,
  required StorageService storage,
  required List<CmsSite> subscriptionSites,
  VoidCallback? onChanged,
}) async {
  await showWinFluentDialog<void>(
    context: context,
    title: '盘搜服务与接口配置',
    subtitle: '配置 PanSou 地址、自定义盘搜 HTTP 接口，并自动归类订阅源中的盘搜站点',
    maxWidth: 780,
    maxHeight: 660,
    builder: (_) => WindowsPanSearchConfigPanel(
      storage: storage,
      subscriptionSites: subscriptionSites,
      onChanged: onChanged,
    ),
  );
}

class WindowsPanSearchConfigPanel extends StatefulWidget {
  final StorageService storage;
  final List<CmsSite> subscriptionSites;
  final VoidCallback? onChanged;

  const WindowsPanSearchConfigPanel({
    super.key,
    required this.storage,
    required this.subscriptionSites,
    this.onChanged,
  });

  @override
  State<WindowsPanSearchConfigPanel> createState() =>
      _WindowsPanSearchConfigPanelState();
}

class _WindowsPanSearchConfigPanelState
    extends State<WindowsPanSearchConfigPanel> {
  int _section = 0; // 0 = PanSou, 1 = Custom API, 2 = Extracted Subscription
  late List<PanSouInstance> _panSouList;
  late List<CustomPanApi> _customApis;
  String _statusMessage = '';
  bool _statusIsError = false;
  final Set<String> _testingIds = <String>{};

  @override
  void initState() {
    super.initState();
    _reload();
  }

  void _reload() {
    _panSouList = List<PanSouInstance>.of(
      PanSearchHub.loadPanSouInstances(widget.storage),
    );
    _customApis = List<CustomPanApi>.of(
      PanSearchHub.loadCustomPanApis(widget.storage),
    );
  }

  void _notifyParent() {
    widget.onChanged?.call();
  }

  void _setStatus(String msg, {bool error = false}) {
    if (!mounted) return;
    setState(() {
      _statusMessage = msg;
      _statusIsError = error;
    });
  }

  Future<void> _openPanSouEditor([PanSouInstance? existing]) async {
    final nameCtrl = TextEditingController(text: existing?.name ?? '');
    final urlCtrl = TextEditingController(text: existing?.baseUrl ?? '');
    final authCtrl = TextEditingController(text: existing?.auth ?? '');
    final selectedClouds = Set<String>.from(existing?.cloudTypes ?? const <String>[]);
    String formError = '';

    await showWinFluentDialog<void>(
      context: context,
      title: existing == null ? '添加 PanSou 地址' : '编辑 PanSou 地址',
      subtitle: '兼容 PanSou /api/search 标准聚合接口（支持可选 Token 或 用户名:密码 登录）',
      maxWidth: 560,
      maxHeight: 560,
      builder: (dialogCtx) => StatefulBuilder(
        builder: (ctx, setDialogState) {
          final t = WinFluentTokens.of(ctx);
          return SingleChildScrollView(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _fieldLabel(t, '显示名称（可选）'),
                const SizedBox(height: 6),
                _fluentInput(
                  t: t,
                  key: const ValueKey('win-pansou-name-input'),
                  controller: nameCtrl,
                  hint: '例如：自建 PanSou',
                ),
                const SizedBox(height: 14),
                _fieldLabel(t, 'PanSou 服务地址 *'),
                const SizedBox(height: 6),
                _fluentInput(
                  t: t,
                  key: const ValueKey('win-pansou-url-input'),
                  controller: urlCtrl,
                  hint: '例如：http://127.0.0.1:8888 或 https://pansou.example',
                ),
                const SizedBox(height: 14),
                _fieldLabel(t, '认证凭据（可选）'),
                const SizedBox(height: 6),
                _fluentInput(
                  t: t,
                  key: const ValueKey('win-pansou-auth-input'),
                  controller: authCtrl,
                  hint: '留空免密；或填 JWT Token / 用户名:密码',
                ),
                const SizedBox(height: 14),
                _fieldLabel(t, '限定网盘类型（不选则搜索全部网盘）'),
                const SizedBox(height: 8),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: [
                    for (final opt in PanSearchHub.supportedCloudFilterOptions)
                      WinFluentButton(
                        opt.label,
                        compact: true,
                        selected: selectedClouds.contains(opt.code),
                        onPressed: () {
                          setDialogState(() {
                            if (!selectedClouds.remove(opt.code)) {
                              selectedClouds.add(opt.code);
                            }
                          });
                        },
                      ),
                  ],
                ),
                if (formError.isNotEmpty) ...[
                  const SizedBox(height: 12),
                  Text(
                    formError,
                    style: TextStyle(color: t.danger, fontSize: 12.5),
                  ),
                ],
                const SizedBox(height: 18),
                Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  children: [
                    WinFluentButton(
                      '取消',
                      onPressed: () => Navigator.of(dialogCtx).maybePop(),
                    ),
                    const SizedBox(width: 8),
                    WinFluentButton(
                      '保存',
                      key: const ValueKey('win-pansou-save-btn'),
                      primary: true,
                      onPressed: () async {
                        final normUrl =
                            PanSearchHub.normalizePanSouBaseUrl(urlCtrl.text);
                        if (normUrl.isEmpty) {
                          setDialogState(() {
                            formError = '请输入有效的 http:// 或 https:// 服务地址';
                          });
                          return;
                        }
                        final host = Uri.parse(normUrl).host;
                        final cleanName = nameCtrl.text.trim().isNotEmpty
                            ? nameCtrl.text.trim()
                            : 'PanSou ($host)';
                        final entry = PanSouInstance(
                          id: existing?.id ?? PanSearchHub.generateId('ps'),
                          name: cleanName,
                          baseUrl: normUrl,
                          auth: authCtrl.text.trim(),
                          cloudTypes: selectedClouds.toList(growable: false),
                          enabled: existing?.enabled ?? true,
                        );
                        final next = List<PanSouInstance>.of(_panSouList);
                        final idx = next.indexWhere((e) => e.id == entry.id);
                        if (idx >= 0) {
                          next[idx] = entry;
                        } else {
                          next.add(entry);
                        }
                        await PanSearchHub.savePanSouInstances(
                          widget.storage,
                          next,
                        );
                        if (!mounted) return;
                        setState(() => _panSouList = next);
                        _setStatus('已保存 PanSou 服务：${entry.name}');
                        _notifyParent();
                        if (dialogCtx.mounted) {
                          Navigator.of(dialogCtx).maybePop();
                        }
                      },
                    ),
                  ],
                ),
              ],
            ),
          );
        },
      ),
    );
    nameCtrl.dispose();
    urlCtrl.dispose();
    authCtrl.dispose();
  }

  Future<void> _openCustomApiEditor([CustomPanApi? existing]) async {
    final nameCtrl = TextEditingController(text: existing?.name ?? '');
    final urlCtrl = TextEditingController(text: existing?.url ?? '');
    final headersCtrl = TextEditingController(
      text: existing == null || existing.headers.isEmpty
          ? ''
          : const JsonEncoder.withIndent('  ').convert(existing.headers),
    );
    final bodyCtrl = TextEditingController(text: existing?.bodyTemplate ?? '');
    var method = existing?.method ?? 'GET';
    var formError = '';

    await showWinFluentDialog<void>(
      context: context,
      title: existing == null ? '添加自定义盘搜接口' : '编辑自定义盘搜接口',
      subtitle: '支持占位符 {wd} / {keyword} / {page}，自动解析网盘分享链接、PanSou JSON 或 MacCMS JSON',
      maxWidth: 580,
      maxHeight: 600,
      builder: (dialogCtx) => StatefulBuilder(
        builder: (ctx, setDialogState) {
          final t = WinFluentTokens.of(ctx);
          return SingleChildScrollView(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(
                  children: [
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          _fieldLabel(t, '接口名称（可选）'),
                          const SizedBox(height: 6),
                          _fluentInput(
                            t: t,
                            key: const ValueKey('win-panapi-name-input'),
                            controller: nameCtrl,
                            hint: '例如：聚合盘搜 API',
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(width: 12),
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        _fieldLabel(t, '请求方式'),
                        const SizedBox(height: 6),
                        Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            WinFluentButton(
                              'GET',
                              selected: method == 'GET',
                              onPressed: () =>
                                  setDialogState(() => method = 'GET'),
                            ),
                            const SizedBox(width: 6),
                            WinFluentButton(
                              'POST',
                              selected: method == 'POST',
                              onPressed: () =>
                                  setDialogState(() => method = 'POST'),
                            ),
                          ],
                        ),
                      ],
                    ),
                  ],
                ),
                const SizedBox(height: 14),
                _fieldLabel(t, '接口 URL *（可用 {wd} 表示搜索词，{page} 表示页码）'),
                const SizedBox(height: 6),
                _fluentInput(
                  t: t,
                  key: const ValueKey('win-panapi-url-input'),
                  controller: urlCtrl,
                  hint: '例如：https://panapi.example/search?wd={wd}',
                ),
                const SizedBox(height: 14),
                _fieldLabel(t, '自定义请求头（可选，JSON 或 Key: Value 换行）'),
                const SizedBox(height: 6),
                _fluentInput(
                  t: t,
                  controller: headersCtrl,
                  maxLines: 3,
                  hint: '{"Authorization": "Bearer ..."}',
                ),
                if (method == 'POST') ...[
                  const SizedBox(height: 14),
                  _fieldLabel(t, 'POST 请求体模板（可选，留空自动发送 JSON）'),
                  const SizedBox(height: 6),
                  _fluentInput(
                    t: t,
                    controller: bodyCtrl,
                    maxLines: 3,
                    hint: '{"kw": "{wd}", "page": {page}}',
                  ),
                ],
                if (formError.isNotEmpty) ...[
                  const SizedBox(height: 12),
                  Text(
                    formError,
                    style: TextStyle(color: t.danger, fontSize: 12.5),
                  ),
                ],
                const SizedBox(height: 18),
                Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  children: [
                    WinFluentButton(
                      '取消',
                      onPressed: () => Navigator.of(dialogCtx).maybePop(),
                    ),
                    const SizedBox(width: 8),
                    WinFluentButton(
                      '保存',
                      key: const ValueKey('win-panapi-save-btn'),
                      primary: true,
                      onPressed: () async {
                        final rawUrl = urlCtrl.text.trim();
                        if (!PanSearchHub.isValidHttpEndpoint(rawUrl)) {
                          setDialogState(() {
                            formError = '请输入有效的 http:// 或 https:// 接口地址';
                          });
                          return;
                        }
                        final host = Uri.parse(rawUrl).host;
                        final cleanName = nameCtrl.text.trim().isNotEmpty
                            ? nameCtrl.text.trim()
                            : '自定义盘搜 ($host)';
                        final entry = CustomPanApi(
                          id: existing?.id ?? PanSearchHub.generateId('api'),
                          name: cleanName,
                          url: rawUrl,
                          method: method,
                          headers: PanSearchHub.parseHeaderInput(
                            headersCtrl.text,
                          ),
                          bodyTemplate: bodyCtrl.text.trim(),
                          enabled: existing?.enabled ?? true,
                        );
                        final next = List<CustomPanApi>.of(_customApis);
                        final idx = next.indexWhere((e) => e.id == entry.id);
                        if (idx >= 0) {
                          next[idx] = entry;
                        } else {
                          next.add(entry);
                        }
                        await PanSearchHub.saveCustomPanApis(
                          widget.storage,
                          next,
                        );
                        if (!mounted) return;
                        setState(() => _customApis = next);
                        _setStatus('已保存自定义接口：${entry.name}');
                        _notifyParent();
                        if (dialogCtx.mounted) {
                          Navigator.of(dialogCtx).maybePop();
                        }
                      },
                    ),
                  ],
                ),
              ],
            ),
          );
        },
      ),
    );
    nameCtrl.dispose();
    urlCtrl.dispose();
    headersCtrl.dispose();
    bodyCtrl.dispose();
  }

  Future<void> _openJsonImportDialog() async {
    final jsonCtrl = TextEditingController();
    var formError = '';
    await showWinFluentDialog<void>(
      context: context,
      title: 'JSON 批量导入盘搜配置',
      subtitle: '支持导入包含 pansou / apis 列表或单条接口对象的 JSON 配置',
      maxWidth: 560,
      maxHeight: 500,
      builder: (dialogCtx) => StatefulBuilder(
        builder: (ctx, setDialogState) {
          final t = WinFluentTokens.of(ctx);
          return Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              _fluentInput(
                t: t,
                key: const ValueKey('win-pan-json-import-input'),
                controller: jsonCtrl,
                maxLines: 8,
                hint:
                    '{\n  "pansou": [{"name": "自建PanSou", "baseUrl": "http://127.0.0.1:8888"}],\n  "apis": [{"name": "自定义盘搜", "url": "https://panapi.example/api?wd={wd}"}]\n}',
              ),
              if (formError.isNotEmpty) ...[
                const SizedBox(height: 10),
                Text(
                  formError,
                  style: TextStyle(color: t.danger, fontSize: 12.5),
                ),
              ],
              const SizedBox(height: 16),
              Row(
                mainAxisAlignment: MainAxisAlignment.end,
                children: [
                  WinFluentButton(
                    '取消',
                    onPressed: () => Navigator.of(dialogCtx).maybePop(),
                  ),
                  const SizedBox(width: 8),
                  WinFluentButton(
                    '导入',
                    key: const ValueKey('win-pan-json-import-submit'),
                    primary: true,
                    onPressed: () async {
                      try {
                        final parsed = PanSearchHub.parseImportedConfigJson(
                          jsonCtrl.text,
                        );
                        final nextPanSou = List<PanSouInstance>.of(_panSouList);
                        for (final item in parsed.panSou) {
                          if (!nextPanSou.any((e) => e.baseUrl == item.baseUrl)) {
                            nextPanSou.add(item);
                          }
                        }
                        final nextApis = List<CustomPanApi>.of(_customApis);
                        for (final api in parsed.customApis) {
                          if (!nextApis.any((e) => e.url == api.url)) {
                            nextApis.add(api);
                          }
                        }
                        await PanSearchHub.savePanSouInstances(
                          widget.storage,
                          nextPanSou,
                        );
                        await PanSearchHub.saveCustomPanApis(
                          widget.storage,
                          nextApis,
                        );
                        if (!mounted) return;
                        setState(() {
                          _panSouList = nextPanSou;
                          _customApis = nextApis;
                        });
                        _setStatus(
                          '导入完成：新增/匹配 ${parsed.panSou.length} 个 PanSou、${parsed.customApis.length} 个自定义接口',
                        );
                        _notifyParent();
                        if (dialogCtx.mounted) {
                          Navigator.of(dialogCtx).maybePop();
                        }
                      } catch (e) {
                        setDialogState(() {
                          formError = e is FormatException
                              ? e.message
                              : 'JSON 解析失败，请检查格式';
                        });
                      }
                    },
                  ),
                ],
              ),
            ],
          );
        },
      ),
    );
    jsonCtrl.dispose();
  }

  Future<void> _testPanSou(PanSouInstance inst) async {
    if (_testingIds.contains(inst.id)) return;
    setState(() => _testingIds.add(inst.id));
    try {
      final count = await PanSearchHub.testPanSouInstance(inst);
      _setStatus('「${inst.name}」连通正常，测试词返回 $count 条网盘资源');
    } catch (e) {
      _setStatus('「${inst.name}」测试失败：$e', error: true);
    } finally {
      if (mounted) setState(() => _testingIds.remove(inst.id));
    }
  }

  Future<void> _testCustomApi(CustomPanApi api) async {
    if (_testingIds.contains(api.id)) return;
    setState(() => _testingIds.add(api.id));
    try {
      final count = await PanSearchHub.testCustomPanApi(api);
      _setStatus('「${api.name}」连通正常，测试词返回 $count 条网盘资源');
    } catch (e) {
      _setStatus('「${api.name}」测试失败：$e', error: true);
    } finally {
      if (mounted) setState(() => _testingIds.remove(api.id));
    }
  }

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    final includeVod = widget.storage.panSearchIncludeNetdiskVod;
    final extractedSites = PanSearchHub.extractSubscriptionPanSites(
      widget.subscriptionSites,
      includeNetdiskVod: includeVod,
    );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Wrap(
          spacing: 8,
          runSpacing: 8,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            WinFluentButton(
              'PanSou 服务 (${_panSouList.length})',
              key: const ValueKey('win-pan-tab-pansou'),
              icon: CupertinoIcons.cloud,
              selected: _section == 0,
              onPressed: () => setState(() => _section = 0),
            ),
            WinFluentButton(
              '自定义接口 (${_customApis.length})',
              key: const ValueKey('win-pan-tab-custom'),
              icon: CupertinoIcons.chevron_left_slash_chevron_right,
              selected: _section == 1,
              onPressed: () => setState(() => _section = 1),
            ),
            WinFluentButton(
              '订阅源自动归类 (${extractedSites.length})',
              key: const ValueKey('win-pan-tab-extracted'),
              icon: CupertinoIcons.sparkles,
              selected: _section == 2,
              onPressed: () => setState(() => _section = 2),
            ),
          ],
        ),
        if (_statusMessage.isNotEmpty) ...[
          const SizedBox(height: 10),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
            decoration: BoxDecoration(
              color: (_statusIsError ? t.danger : t.success)
                  .withValues(alpha: 0.12),
              borderRadius: BorderRadius.circular(8),
              border: Border.all(
                color: (_statusIsError ? t.danger : t.success)
                    .withValues(alpha: 0.30),
              ),
            ),
            child: Text(
              _statusMessage,
              style: TextStyle(
                color: _statusIsError ? t.danger : t.inkPrimary,
                fontSize: 12.5,
              ),
            ),
          ),
        ],
        const SizedBox(height: 12),
        Expanded(
          child: switch (_section) {
            0 => _buildPanSouTab(t),
            1 => _buildCustomApiTab(t),
            _ => _buildExtractedSitesTab(t, extractedSites),
          },
        ),
      ],
    );
  }

  Widget _buildPanSouTab(WinFluentTokens t) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Expanded(
              child: Text(
                '支持接入自建或公共 PanSou 聚合盘搜后端（/api/search），结果可直接展开夸克、UC、阿里、百度分享目录选集播放。',
                style: TextStyle(color: t.inkSecondary, fontSize: 12.5),
              ),
            ),
            const SizedBox(width: 10),
            WinFluentButton(
              'JSON 导入',
              compact: true,
              icon: CupertinoIcons.tray_arrow_down,
              onPressed: _openJsonImportDialog,
            ),
            const SizedBox(width: 6),
            WinFluentButton(
              '添加 PanSou',
              key: const ValueKey('win-pansou-add-btn'),
              primary: true,
              compact: true,
              icon: CupertinoIcons.add,
              onPressed: () => _openPanSouEditor(),
            ),
          ],
        ),
        const SizedBox(height: 12),
        Expanded(
          child: _panSouList.isEmpty
              ? Center(
                  child: Text(
                    '尚未添加 PanSou 地址。点击右上角「添加 PanSou」即可接入自建盘搜服务。',
                    style: TextStyle(color: t.inkTertiary, fontSize: 13),
                  ),
                )
              : ListView.separated(
                  itemCount: _panSouList.length,
                  separatorBuilder: (_, __) => const SizedBox(height: 8),
                  itemBuilder: (context, index) {
                    final item = _panSouList[index];
                    final testing = _testingIds.contains(item.id);
                    final cloudText = item.cloudTypes.isEmpty
                        ? '全部网盘'
                        : item.cloudTypes.join(', ');
                    return WinFluentSurface(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 14,
                        vertical: 11,
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Flexible(
                                      child: Text(
                                        item.name,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(
                                          color: t.inkPrimary,
                                          fontSize: 14,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ),
                                    const SizedBox(width: 8),
                                    WinFluentBadge(cloudText),
                                  ],
                                ),
                                const SizedBox(height: 4),
                                Text(
                                  item.baseUrl,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    color: t.inkSecondary,
                                    fontSize: 12,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(width: 8),
                          WinFluentButton(
                            testing ? '测试中…' : '测速',
                            compact: true,
                            onPressed: testing ? null : () => _testPanSou(item),
                          ),
                          const SizedBox(width: 6),
                          WinFluentButton(
                            '编辑',
                            compact: true,
                            onPressed: () => _openPanSouEditor(item),
                          ),
                          const SizedBox(width: 6),
                          WinFluentButton(
                            item.enabled ? '已启用' : '已停用',
                            compact: true,
                            selected: item.enabled,
                            onPressed: () async {
                              final next = List<PanSouInstance>.of(_panSouList);
                              next[index] =
                                  item.copyWith(enabled: !item.enabled);
                              await PanSearchHub.savePanSouInstances(
                                widget.storage,
                                next,
                              );
                              if (!mounted) return;
                              setState(() => _panSouList = next);
                              _notifyParent();
                            },
                          ),
                          const SizedBox(width: 6),
                          WinFluentButton(
                            '删除',
                            compact: true,
                            danger: true,
                            onPressed: () async {
                              final next = List<PanSouInstance>.of(_panSouList)
                                ..removeAt(index);
                              await PanSearchHub.savePanSouInstances(
                                widget.storage,
                                next,
                              );
                              if (!mounted) return;
                              setState(() => _panSouList = next);
                              _notifyParent();
                            },
                          ),
                        ],
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }

  Widget _buildCustomApiTab(WinFluentTokens t) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Expanded(
              child: Text(
                '支持自定义 GET / POST 盘搜接口（自动识别 JSON 与 HTML 响应中的网盘分享链接与提取码）。',
                style: TextStyle(color: t.inkSecondary, fontSize: 12.5),
              ),
            ),
            const SizedBox(width: 10),
            WinFluentButton(
              'JSON 导入',
              key: const ValueKey('win-panapi-json-import-btn'),
              compact: true,
              icon: CupertinoIcons.tray_arrow_down,
              onPressed: _openJsonImportDialog,
            ),
            const SizedBox(width: 6),
            WinFluentButton(
              '添加接口',
              key: const ValueKey('win-panapi-add-btn'),
              primary: true,
              compact: true,
              icon: CupertinoIcons.add,
              onPressed: () => _openCustomApiEditor(),
            ),
          ],
        ),
        const SizedBox(height: 12),
        Expanded(
          child: _customApis.isEmpty
              ? Center(
                  child: Text(
                    '尚未添加自定义盘搜接口。支持通过「添加接口」填写或「JSON 导入」批量导入。',
                    style: TextStyle(color: t.inkTertiary, fontSize: 13),
                  ),
                )
              : ListView.separated(
                  itemCount: _customApis.length,
                  separatorBuilder: (_, __) => const SizedBox(height: 8),
                  itemBuilder: (context, index) {
                    final api = _customApis[index];
                    final testing = _testingIds.contains(api.id);
                    return WinFluentSurface(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 14,
                        vertical: 11,
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Flexible(
                                      child: Text(
                                        api.name,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(
                                          color: t.inkPrimary,
                                          fontSize: 14,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ),
                                    const SizedBox(width: 8),
                                    WinFluentBadge(api.method),
                                  ],
                                ),
                                const SizedBox(height: 4),
                                Text(
                                  api.url,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    color: t.inkSecondary,
                                    fontSize: 12,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(width: 8),
                          WinFluentButton(
                            testing ? '测试中…' : '测速',
                            compact: true,
                            onPressed:
                                testing ? null : () => _testCustomApi(api),
                          ),
                          const SizedBox(width: 6),
                          WinFluentButton(
                            '编辑',
                            compact: true,
                            onPressed: () => _openCustomApiEditor(api),
                          ),
                          const SizedBox(width: 6),
                          WinFluentButton(
                            api.enabled ? '已启用' : '已停用',
                            compact: true,
                            selected: api.enabled,
                            onPressed: () async {
                              final next = List<CustomPanApi>.of(_customApis);
                              next[index] =
                                  api.copyWith(enabled: !api.enabled);
                              await PanSearchHub.saveCustomPanApis(
                                widget.storage,
                                next,
                              );
                              if (!mounted) return;
                              setState(() => _customApis = next);
                              _notifyParent();
                            },
                          ),
                          const SizedBox(width: 6),
                          WinFluentButton(
                            '删除',
                            compact: true,
                            danger: true,
                            onPressed: () async {
                              final next = List<CustomPanApi>.of(_customApis)
                                ..removeAt(index);
                              await PanSearchHub.saveCustomPanApis(
                                widget.storage,
                                next,
                              );
                              if (!mounted) return;
                              setState(() => _customApis = next);
                              _notifyParent();
                            },
                          ),
                        ],
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }

  Widget _buildExtractedSitesTab(
    WinFluentTokens t,
    List<CmsSite> extractedSites,
  ) {
    final autoExtract = widget.storage.panSearchAutoExtract;
    final includeVod = widget.storage.panSearchIncludeNetdiskVod;
    final disabledKeys = widget.storage.disabledExtractedPanKeys;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        WinFluentSurface(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
          child: Column(
            children: [
              Row(
                children: [
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '自动从已添加订阅源中提取盘搜站点',
                          style: TextStyle(
                            color: t.inkPrimary,
                            fontSize: 13.5,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          '开启后自动将订阅源内的盘搜源归类至「盘搜」模式，避免与影视订阅源混杂',
                          style: TextStyle(
                            color: t.inkSecondary,
                            fontSize: 12,
                          ),
                        ),
                      ],
                    ),
                  ),
                  Switch.adaptive(
                    key: const ValueKey('win-pan-auto-extract-switch'),
                    value: autoExtract,
                    activeTrackColor: t.accent,
                    onChanged: (val) async {
                      await widget.storage.setPanSearchAutoExtract(val);
                      if (!mounted) return;
                      setState(() {});
                      _notifyParent();
                    },
                  ),
                ],
              ),
              Divider(height: 12, color: t.strokeSubtle),
              Row(
                children: [
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '同时纳入 4K 网盘影视站（如玩偶 / 多多 / 蜡笔等）',
                          style: TextStyle(
                            color: t.inkPrimary,
                            fontSize: 13.5,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          '开启后在「盘搜」模式下也会一并检索订阅源中的网盘影视站点',
                          style: TextStyle(
                            color: t.inkSecondary,
                            fontSize: 12,
                          ),
                        ),
                      ],
                    ),
                  ),
                  Switch.adaptive(
                    key: const ValueKey('win-pan-include-vod-switch'),
                    value: includeVod,
                    activeTrackColor: t.accent,
                    onChanged: (val) async {
                      await widget.storage.setPanSearchIncludeNetdiskVod(val);
                      if (!mounted) return;
                      setState(() {});
                      _notifyParent();
                    },
                  ),
                ],
              ),
            ],
          ),
        ),
        const SizedBox(height: 12),
        Expanded(
          child: extractedSites.isEmpty
              ? Center(
                  child: Text(
                    '当前已启用的订阅源中暂未检测到可用盘搜站点（可尝试开启上方「纳入 4K 网盘影视站」或添加 PanSou 地址）。',
                    textAlign: TextAlign.center,
                    style: TextStyle(color: t.inkTertiary, fontSize: 12.5),
                  ),
                )
              : ListView.separated(
                  itemCount: extractedSites.length,
                  separatorBuilder: (_, __) => const SizedBox(height: 8),
                  itemBuilder: (context, index) {
                    final site = extractedSites[index];
                    final selKey = PanSearchHub.siteSelectionKey(site);
                    final enabled = autoExtract &&
                        !disabledKeys.contains(selKey) &&
                        !disabledKeys.contains(site.key);
                    final isDedicated =
                        PanSearchHub.isDedicatedPanSearchSite(site);
                    return WinFluentSurface(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 14,
                        vertical: 10,
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Flexible(
                                      child: Text(
                                        site.name,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(
                                          color: t.inkPrimary,
                                          fontSize: 13.5,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ),
                                    const SizedBox(width: 8),
                                    WinFluentBadge(
                                      isDedicated ? '纯盘搜源' : '网盘影视源',
                                    ),
                                  ],
                                ),
                                const SizedBox(height: 3),
                                Text(
                                  '${site.group} · ${site.api}',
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
                          WinFluentButton(
                            enabled ? '参与盘搜' : '已排除',
                            compact: true,
                            selected: enabled,
                            onPressed: !autoExtract
                                ? null
                                : () async {
                                    await widget.storage
                                        .setExtractedPanSiteEnabled(
                                      selKey,
                                      !enabled,
                                    );
                                    if (!mounted) return;
                                    setState(() {});
                                    _notifyParent();
                                  },
                          ),
                        ],
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }

  Widget _fieldLabel(WinFluentTokens t, String text) => Text(
        text,
        style: TextStyle(
          color: t.inkSecondary,
          fontSize: 12.5,
          fontWeight: FontWeight.w600,
        ),
      );

  Widget _fluentInput({
    required WinFluentTokens t,
    Key? key,
    required TextEditingController controller,
    required String hint,
    int maxLines = 1,
  }) {
    return Container(
      decoration: BoxDecoration(
        color: t.controlFill,
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: t.strokeSubtle),
      ),
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
      child: TextField(
        key: key,
        controller: controller,
        maxLines: maxLines,
        style: TextStyle(color: t.inkPrimary, fontSize: 13.5),
        decoration: InputDecoration(
          hintText: hint,
          hintStyle: TextStyle(color: t.inkTertiary, fontSize: 13),
          border: InputBorder.none,
          isDense: true,
          contentPadding: const EdgeInsets.symmetric(vertical: 10),
        ),
      ),
    );
  }
}
