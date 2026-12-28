// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';

import '../../core/artwork/hero_artwork_coordinator.dart';
import '../../core/storage_service.dart';
import 'windows_fluent_tokens.dart';

/// Windows Settings -> TMDB official metadata & artwork configuration card.
///
/// Persists user-supplied TMDB API key / v4 Bearer token + optional reverse
/// proxy URLs directly into [StorageService] and immediately updates
/// [HeroArtworkCoordinator.instance] (fixing 0.7.7's dead-code TMDB channel).
class WindowsTmdbSettingsCard extends StatefulWidget {
  final StorageService storage;
  final VoidCallback? onChanged;

  const WindowsTmdbSettingsCard({
    super.key,
    required this.storage,
    this.onChanged,
  });

  @override
  State<WindowsTmdbSettingsCard> createState() =>
      _WindowsTmdbSettingsCardState();
}

class _WindowsTmdbSettingsCardState extends State<WindowsTmdbSettingsCard> {
  late bool _enabled;
  late final TextEditingController _apiKeyCtrl;
  late final TextEditingController _apiBaseCtrl;
  late final TextEditingController _imageBaseCtrl;
  bool _obscureKey = true;
  bool _testing = false;
  bool _saving = false;
  String? _statusMessage;
  bool _statusOk = false;

  @override
  void initState() {
    super.initState();
    final cfg = widget.storage.tmdbConfig;
    _enabled = cfg.enabled;
    _apiKeyCtrl = TextEditingController(text: cfg.apiKey);
    _apiBaseCtrl = TextEditingController(
      text: cfg.apiBaseUrl == TmdbUserConfig.defaultApiBaseUrl
          ? ''
          : cfg.apiBaseUrl,
    );
    _imageBaseCtrl = TextEditingController(
      text: cfg.imageBaseUrl == TmdbUserConfig.defaultImageBaseUrl
          ? ''
          : cfg.imageBaseUrl,
    );
  }

  @override
  void dispose() {
    _apiKeyCtrl.dispose();
    _apiBaseCtrl.dispose();
    _imageBaseCtrl.dispose();
    super.dispose();
  }

  TmdbUserConfig _draftConfig() => TmdbUserConfig(
        enabled: _enabled,
        apiKey: _apiKeyCtrl.text.trim(),
        apiBaseUrl: _apiBaseCtrl.text.trim().isEmpty
            ? TmdbUserConfig.defaultApiBaseUrl
            : _apiBaseCtrl.text.trim(),
        imageBaseUrl: _imageBaseCtrl.text.trim().isEmpty
            ? TmdbUserConfig.defaultImageBaseUrl
            : _imageBaseCtrl.text.trim(),
      );

  Future<void> _save() async {
    setState(() {
      _saving = true;
      _statusMessage = null;
    });
    try {
      final cfg = _draftConfig();
      await widget.storage.setTmdbConfig(cfg);
      widget.onChanged?.call();
      if (mounted) {
        setState(() {
          _statusOk = true;
          _statusMessage = cfg.isConfigured
              ? '已保存并启用 TMDB 高清横图与官方艺术字通道'
              : '已保存配置（未填写 Key 时仅使用国内结构化精准匹配，绝不盲抓错图）';
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _statusOk = false;
          _statusMessage = '保存失败：$e';
        });
      }
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _testConnection() async {
    setState(() {
      _testing = true;
      _statusMessage = null;
    });
    final res = await HeroArtworkCoordinator.instance
        .testTmdbConnection(_draftConfig());
    if (mounted) {
      setState(() {
        _testing = false;
        _statusOk = res.ok;
        _statusMessage = res.message;
      });
    }
  }

  Future<void> _clearArtworkCache() async {
    await HeroArtworkCoordinator.instance.clearCache(deleteDiskFiles: true);
    if (mounted) {
      setState(() {
        _statusOk = true;
        _statusMessage = '已清空本地海报与艺术字缓存（artwork_v2），下次访问首页将重新精准拉取';
      });
    }
  }

  InputDecoration _fieldDecoration(
    WinFluentTokens t, {
    required String label,
    required String hint,
    Widget? suffix,
  }) {
    return InputDecoration(
      labelText: label,
      hintText: hint,
      labelStyle: TextStyle(color: t.inkSecondary, fontSize: 12.5),
      hintStyle: TextStyle(color: t.inkTertiary, fontSize: 12.5),
      filled: true,
      fillColor: t.controlFill,
      isDense: true,
      contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
      suffixIcon: suffix,
      border: OutlineInputBorder(
        borderRadius: BorderRadius.circular(WinFluentTokens.radiusControl),
        borderSide: BorderSide(color: t.strokeSubtle),
      ),
      enabledBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(WinFluentTokens.radiusControl),
        borderSide: BorderSide(color: t.strokeSubtle),
      ),
      focusedBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(WinFluentTokens.radiusControl),
        borderSide: BorderSide(color: t.accent, width: 1.5),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final t = WinFluentTokens.of(context);
    return WinFluentSurface(
      key: const ValueKey('win-tmdb-settings-card'),
      padding: const EdgeInsets.all(18),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'TMDB 官方海报与透明艺术字（ClearLogo）',
                      style: TextStyle(
                        color: t.inkPrimary,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      '未配置 Key 时已自动启用免配置 TMDB 公开艺术字与国内结构化片源匹配；配置个人 TMDB v3 API Key 或 v4 Bearer Token 后，可进一步解锁官方 4K 无字横图与自定义反代加速。',
                      style: TextStyle(
                        color: t.inkSecondary,
                        fontSize: 12.5,
                        height: 1.45,
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 12),
              Switch(
                key: const ValueKey('win-tmdb-enabled-switch'),
                value: _enabled,
                activeThumbColor: t.accent,
                onChanged: (v) => setState(() => _enabled = v),
              ),
            ],
          ),
          const SizedBox(height: 14),
          TextField(
            key: const ValueKey('win-tmdb-api-key-input'),
            controller: _apiKeyCtrl,
            obscureText: _obscureKey,
            style: TextStyle(color: t.inkPrimary, fontSize: 13),
            decoration: _fieldDecoration(
              t,
              label: 'TMDB API Key / v4 Read Access Token',
              hint: '粘贴 32 位 v3 Key 或 eyJ... 开头的 v4 Token（仅保存于本机）',
              suffix: IconButton(
                tooltip: _obscureKey ? '显示' : '隐藏',
                icon: Icon(
                  _obscureKey ? CupertinoIcons.eye : CupertinoIcons.eye_slash,
                  size: 16,
                  color: t.inkSecondary,
                ),
                onPressed: () => setState(() => _obscureKey = !_obscureKey),
              ),
            ),
          ),
          const SizedBox(height: 10),
          LayoutBuilder(
            builder: (context, constraints) {
              final apiField = TextField(
                key: const ValueKey('win-tmdb-api-base-input'),
                controller: _apiBaseCtrl,
                style: TextStyle(color: t.inkPrimary, fontSize: 13),
                decoration: _fieldDecoration(
                  t,
                  label: '自定义 API 代理地址（可选）',
                  hint: TmdbUserConfig.defaultApiBaseUrl,
                ),
              );
              final imageField = TextField(
                key: const ValueKey('win-tmdb-image-base-input'),
                controller: _imageBaseCtrl,
                style: TextStyle(color: t.inkPrimary, fontSize: 13),
                decoration: _fieldDecoration(
                  t,
                  label: '自定义图片 CDN 代理（可选）',
                  hint: TmdbUserConfig.defaultImageBaseUrl,
                ),
              );
              if (constraints.maxWidth < 460) {
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    apiField,
                    const SizedBox(height: 10),
                    imageField,
                  ],
                );
              }
              return Row(
                children: [
                  Expanded(child: apiField),
                  const SizedBox(width: 10),
                  Expanded(child: imageField),
                ],
              );
            },
          ),
          const SizedBox(height: 14),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              WinFluentButton(
                _saving ? '保存中…' : '保存配置',
                key: const ValueKey('win-tmdb-save-btn'),
                icon: CupertinoIcons.checkmark_alt,
                primary: true,
                onPressed: _saving ? null : () => unawaited(_save()),
              ),
              WinFluentButton(
                _testing ? '测试中…' : '测试连通性',
                key: const ValueKey('win-tmdb-test-btn'),
                icon: CupertinoIcons.antenna_radiowaves_left_right,
                onPressed: _testing ? null : () => unawaited(_testConnection()),
              ),
              WinFluentButton(
                '清理海报/艺术字缓存',
                key: const ValueKey('win-tmdb-clear-cache-btn'),
                icon: CupertinoIcons.trash,
                onPressed: () => unawaited(_clearArtworkCache()),
              ),
            ],
          ),
          if (_statusMessage != null) ...[
            const SizedBox(height: 10),
            Text(
              _statusMessage!,
              style: TextStyle(
                color: _statusOk ? t.success : t.warning,
                fontSize: 12.5,
                fontWeight: FontWeight.w500,
              ),
            ),
          ],
        ],
      ),
    );
  }
}
