import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:path_provider/path_provider.dart';

import '../core/storage_service.dart';
import '../core/windows_station_updates.dart';
import '../core/windows_update_download.dart';
import '../core/windows_update_manifest.dart';
import 'windows_appearance.dart';
import 'windows_update_sheet.dart';

/// All Windows entry points use the same policy, including an already open
/// sheet when the active CloudTV account changes.
class WindowsUpdateEntry extends StatelessWidget {
  const WindowsUpdateEntry(
      {super.key,
      required this.storage,
      this.installedVersion = '',
      this.readVersion});
  final StorageService storage;
  final String installedVersion;
  final Future<String> Function()? readVersion;

  @override
  Widget build(BuildContext context) => ValueListenableBuilder<int>(
      valueListenable: storage.windowsAccountChanged,
      builder: (_, epoch, __) {
        if (!storage.windowsUsesStationUpdates) {
          return WindowsUpdateSheet(
              installedVersion: installedVersion, readVersion: readVersion);
        }
        final service = WindowsStationUpdates.of(storage);
        if (service == null) {
          return const Padding(
              padding: EdgeInsets.all(20),
              child: Text('请登录 CloudTV 大会员账号后检查更新'));
        }
        return _StationSheet(
            key: ObjectKey(service), service: service, storage: storage);
      });
}

/// Inside the desktop shell, below player/dialog routes. No modal, focus
/// request or navigation during video playback.
class WindowsUpdateReminder extends StatefulWidget {
  const WindowsUpdateReminder(
      {super.key, required this.service, required this.onView});
  final WindowsStationUpdates service;
  final VoidCallback onView;
  @override
  State<WindowsUpdateReminder> createState() => _ReminderState();
}

class _ReminderState extends State<WindowsUpdateReminder>
    with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(widget.service.automatic());
  }

  @override
  void didUpdateWidget(WindowsUpdateReminder oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.service != widget.service) {
      unawaited(widget.service.automatic());
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(widget.service.automatic());
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ValueListenableBuilder<WindowsRelease?>(
        valueListenable: widget.service.reminder,
        builder: (context, release, _) {
          final service = widget.service;
          if (release == null || !service.active || release.expired) {
            return const SizedBox.shrink();
          }
          return Material(
            elevation: 8,
            borderRadius: BorderRadius.circular(14),
            color: Theme.of(context).colorScheme.surface,
            child: Padding(
              padding: const EdgeInsets.all(14),
              child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('Windows v${release.version} 可用（构建 ${release.build}）',
                        style: const TextStyle(fontWeight: FontWeight.w600)),
                    const SizedBox(height: 10),
                    Wrap(spacing: 6, runSpacing: 6, children: [
                      WinButton('查看更新',
                          selected: true, onPressed: widget.onView),
                      WinButton('稍后', onPressed: service.later),
                      WinButton('跳过此版', onPressed: () async {
                        if (!await service.skip(release) &&
                            context.mounted &&
                            service.active) {
                          ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                              const SnackBar(content: Text('未能保存跳过设置')));
                        }
                      }),
                    ])
                  ]),
            ),
          );
        },
      );
}

class _StationSheet extends StatefulWidget {
  const _StationSheet(
      {super.key, required this.service, required this.storage});
  final WindowsStationUpdates service;
  final StorageService storage;
  @override
  State<_StationSheet> createState() => _SheetState();
}

class _SheetState extends State<_StationSheet> {
  String _status = '正在向网站检查 Windows 更新…';
  WindowsRelease? _release;
  WindowsUpdateDownload? _operation;
  File? _verified;
  bool _checking = true;
  double _progress = 0;
  bool get _active => mounted && widget.service.active;

  @override
  void initState() {
    super.initState();
    widget.storage.windowsAccountChanged.addListener(_cancel);
    scheduleMicrotask(_check);
  }

  @override
  void dispose() {
    widget.storage.windowsAccountChanged.removeListener(_cancel);
    _cancel();
    super.dispose();
  }

  void _cancel() {
    _operation?.cancel();
    _operation = null;
  }

  Future<void> _check() async {
    if (!_active) return;
    setState(() {
      _checking = true;
      _verified = null;
      _release = null;
      _status = '正在向网站检查 Windows 更新…';
    });
    final result = await widget.service.manual();
    if (_active) {
      setState(() {
        _checking = false;
        _release = result.release;
        _status = result.message;
      });
    }
  }

  Future<void> _download(WindowsRelease confirmed) async {
    if (!_active || _checking || _operation != null) return;
    final operation = WindowsUpdateDownload();
    bool current() => _active && _operation == operation;
    setState(() {
      _status = '正在确认网站更新设置…';
      _operation = operation;
      _progress = 0;
    });
    try {
      // A website may disable or withdraw a build while the sheet is open.
      // Do not silently apply an earlier confirmation to a different file.
      final result = await widget.service.manual();
      if (!current()) return;
      final release = result.release;
      if (release == null || !confirmed.samePackage(release)) {
        setState(() {
          _release = release;
          _status = release == null ? result.message : '网站发布了其他版本，请重新确认下载';
        });
        return;
      }
      final directory = await getDownloadsDirectory();
      if (!current()) return;
      if (directory == null) throw const FileSystemException();
      final file =
          await operation.save(release, directory, progress: (route, received) {
        if (!current()) return;
        final p = received / release.size;
        if (received > 0 && p < 1 && p - _progress < .002) return;
        setState(() {
          _progress = p;
          _status = p == 1
              ? '正在校验下载文件…'
              : '正在下载便携包 · 线路 $route/${release.proxies.length + 1} · ${(100 * p).floor()}%';
        });
      });
      if (current()) {
        setState(() {
          _verified = file;
          _status = '便携包已通过 SHA-256 校验。请退出软件后解压到新目录。';
        });
      }
    } catch (_) {
      if (current()) setState(() => _status = '下载或校验失败，请检查网络后重试');
    } finally {
      if (current()) setState(() => _operation = null);
    }
  }

  Future<void> _reveal(File file) async {
    if (!_active || _verified != file) return;
    try {
      if (!await file.exists()) throw const FileSystemException();
      if (!_active || _verified != file) return;
      await Process.start('explorer.exe', ['/select,', file.path],
          mode: ProcessStartMode.detached);
    } catch (_) {
      if (_active) setState(() => _status = '未能打开下载目录，请在系统下载文件夹中查找');
    }
  }

  @override
  Widget build(BuildContext context) {
    final release = _release;
    final verified = _verified;
    final build = widget.service.build;
    return Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(_status,
                  key: const ValueKey('windows-update-status'),
                  style: const TextStyle(
                      fontSize: 16, fontWeight: FontWeight.w600)),
              const SizedBox(height: 10),
              if (build != null) Text('当前构建 $build · Windows x64 便携版 · 正式渠道'),
              if (release != null) ...[
                const SizedBox(height: 12),
                Text(
                    '${release.name} · ${(release.size / 1048576).toStringAsFixed(1)} MB'),
                if (release.notes.isNotEmpty)
                  Padding(
                      padding: const EdgeInsets.only(top: 8),
                      child: Text(release.notes)),
              ],
              const SizedBox(height: 16),
              if (_checking)
                const LinearProgressIndicator()
              else if (_operation != null) ...[
                LinearProgressIndicator(
                    value: _progress == 1 ? null : _progress),
                const SizedBox(height: 10),
                WinButton('取消下载',
                    onPressed: () => setState(() {
                          _cancel();
                          _status = '已取消下载';
                        })),
              ] else
                Wrap(spacing: 8, runSpacing: 8, children: [
                  if (verified != null)
                    WinButton('打开所在目录',
                        selected: true, onPressed: () => _reveal(verified))
                  else if (release != null)
                    WinButton('下载已签名的便携包',
                        selected: true, onPressed: () => _download(release)),
                  WinButton('重新检查', onPressed: _check),
                ]),
            ]));
  }
}
