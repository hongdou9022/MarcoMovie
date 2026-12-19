import 'package:flutter/material.dart';

import '../../core/cloudtv_windows.dart';
import '../../core/storage_service.dart';

class WindowsCloudTvCard extends StatefulWidget {
  const WindowsCloudTvCard({
    super.key,
    required this.storage,
    required this.onChanged,
  });
  final StorageService storage;
  final VoidCallback onChanged;
  @override
  State<WindowsCloudTvCard> createState() => _CloudState();
}

class _CloudState extends State<WindowsCloudTvCard> {
  late final service = CloudTvWindows(widget.storage);
  final url = TextEditingController(),
      user = TextEditingController(),
      password = TextEditingController();
  String message = '';
  bool busy = false;
  @override
  void initState() {
    super.initState();
    service.load().then((_) {
      if (mounted) setState(() {});
    });
  }

  @override
  void dispose() {
    url.dispose();
    user.dispose();
    password.dispose();
    super.dispose();
  }

  Future<void> act(Future<String> Function() fn) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      final result = await fn();
      if (mounted) {
        setState(() => message = result);
        widget.onChanged();
      }
    } on CloudTvPreferenceConflict {
      if (!mounted) return;
      final decision = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('CloudTV 设置冲突'),
          content: const Text('其他同类设备也改动了相同设置。请选择要保留的版本，取消不会覆盖任一端。'),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('取消'),
            ),
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('采用服务器'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('保留本机改动'),
            ),
          ],
        ),
      );
      if (decision != null && mounted) {
        try {
          await service.resolvePreferenceConflict(decision);
          if (mounted) {
            setState(() => message = '冲突已处理');
            widget.onChanged();
          }
        } catch (_) {
          if (mounted) setState(() => message = '没有完成同步；本机设置保留。');
        }
      }
    } catch (_) {
      if (mounted) setState(() => message = '操作未成功，请检查登录状态、网络和服务地址。');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Card(
    child: Padding(
      padding: const EdgeInsets.all(20),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            'CloudTV 账号与托管订阅',
            style: Theme.of(context).textTheme.titleLarge,
          ),
          const SizedBox(height: 12),
          if (!service.loggedIn) ...[
            TextField(
              controller: url,
              decoration: const InputDecoration(labelText: 'HTTPS 服务地址'),
            ),
            TextField(
              controller: user,
              decoration: const InputDecoration(labelText: '用户名'),
            ),
            TextField(
              controller: password,
              obscureText: true,
              decoration: const InputDecoration(labelText: '密码'),
            ),
            ElevatedButton(
              onPressed: busy
                  ? null
                  : () => act(() async {
                      final p = password.text;
                      password.clear();
                      await service.login(url.text, user.text, p);
                      final n = await service.sync();
                      return '已登录并同步 $n 条线路';
                    }),
              child: const Text('登录'),
            ),
          ] else ...[
            Text('当前账号：' + service.username),
            Wrap(
              spacing: 8,
              children: [
                ElevatedButton(
                  onPressed: busy
                      ? null
                      : () =>
                            act(() async => '已同步 ${await service.sync()} 条线路'),
                  child: const Text('更新托管订阅'),
                ),
                TextButton(
                  onPressed: busy
                      ? null
                      : () => act(() async {
                          await service.logout();
                          return '已退出，手工订阅未变';
                        }),
                  child: const Text('退出账号'),
                ),
              ],
            ),
          ],
          if (busy) const LinearProgressIndicator(),
          if (message.isNotEmpty) Text(message),
        ],
      ),
    ),
  );
}
