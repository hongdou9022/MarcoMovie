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
    }, onError: (Object _) {
      if (mounted) setState(() => message = '无法读取本机账号，请检查数据目录后重试。');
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
    final refresh = widget.onChanged;
    setState(() => busy = true);
    try {
      final result = await fn();
      if (mounted) {
        setState(() => message = result);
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
          }
        } catch (_) {
          if (mounted) setState(() => message = '同步未完成，已保留本机设置。');
        }
      }
    } on CloudFailure catch (failure) {
      if (mounted) setState(() => message = failure.message);
    } catch (_) {
      if (mounted) setState(() => message = '操作未成功，请检查登录状态、网络和服务地址。');
    } finally {
      refresh();
      if (mounted) setState(() => busy = false);
    }
  }

  void signIn() => act(() async {
        final p = password.text;
        password.clear();
        await service.login(url.text, user.text, p);
        return '已登录并同步 ${await service.sync()} 条线路';
      });

  void showDevices() => act(() async {
        final owner = service.catalog!.owner;
        final list = await service.devices();
        if (!mounted) return '';
        final id = await showDialog<String>(
            context: context,
            builder: (ctx) => SimpleDialog(
                  title: const Text('登录设备'),
                  children: [
                    for (final d in list)
                      ListTile(
                        leading: const Icon(Icons.devices),
                        title: Text(
                            "${d['kind']} · ${d['id'].toString().split('-').first}"),
                        subtitle: Text(
                            '最近使用 ${DateTime.fromMillisecondsSinceEpoch(d['last_seen'] as int).toLocal().toString().split('.').first}'),
                        trailing: d['id'] == service.deviceId
                            ? const Text('本机')
                            : d['revoked'] == 1 || d['revoked'] == true
                                ? const Text('已移除')
                                : TextButton(
                                    onPressed: () =>
                                        Navigator.pop(ctx, d['id']),
                                    child: const Text('移除')),
                      ),
                  ],
                ));
        if (id == null || !mounted) return '';
        final confirm = await showDialog<bool>(
            context: context,
            builder: (ctx) => AlertDialog(
                    title: const Text('移除登录设备？'),
                    content:
                        Text('设备 ${id.split('-').first} 将退出账号，与它关联的配对也会解除。'),
                    actions: [
                      TextButton(
                          onPressed: () => Navigator.pop(ctx),
                          child: const Text('取消')),
                      FilledButton(
                          onPressed: () => Navigator.pop(ctx, true),
                          child: const Text('移除')),
                    ]));
        if (confirm != true) return '';
        try {
          await service.revoke(id, owner);
        } catch (_) {
          if (service.catalog?.owner != owner) rethrow;
          final verified = await service.devices();
          if (verified.any((d) =>
              d['id'] == id && d['revoked'] != 1 && d['revoked'] != true)) {
            rethrow;
          }
        }
        return '设备已移除';
      });

  void passwordDialog() => act(() async {
        final owner = service.catalog!.owner;
        String current = '', next = '';
        final ok = await showDialog<bool>(
            context: context,
            builder: (ctx) => AlertDialog(
                    title: const Text('修改后需要重新登录'),
                    content: Column(mainAxisSize: MainAxisSize.min, children: [
                      TextField(
                          obscureText: true,
                          onChanged: (s) => current = s,
                          decoration: const InputDecoration(labelText: '当前密码')),
                      TextField(
                          obscureText: true,
                          onChanged: (s) => next = s,
                          decoration: const InputDecoration(
                              labelText: '新密码（7 至 256 个字符）')),
                    ]),
                    actions: [
                      TextButton(
                          onPressed: () => Navigator.pop(ctx),
                          child: const Text('取消')),
                      FilledButton(
                          onPressed: () => Navigator.pop(ctx, true),
                          child: const Text('确认修改')),
                    ]));
        if (ok != true) return '';
        await service.changePassword(current, next, owner);
        return '密码已修改，请重新登录';
      });

  @override
  Widget build(BuildContext context) => Card(
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                '账号与设备',
                style: Theme.of(context).textTheme.titleLarge,
              ),
              const SizedBox(height: 12),
              if (!service.loggedIn) ...[
                const Text('使用大会员账号登录。登录后使用网站下发的点播和直播，原有本机资料单独保留。'),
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
                  onSubmitted: (_) => signIn(),
                  obscureText: true,
                  decoration: const InputDecoration(labelText: '密码'),
                ),
                ElevatedButton(
                  onPressed: busy ? null : signIn,
                  child: const Text('登录'),
                ),
              ] else ...[
                Text('大会员 · ${service.username}'),
                Text(service.origin),
                if (service.catalog case final profile?) ...[
                  Text(
                      '点播 ${profile.config.sites.length} · 直播 ${profile.config.lives.length}'),
                  Text(profile.mediaStatus),
                  Text(profile.driveStatus),
                ],
                Wrap(
                  spacing: 8,
                  children: [
                    ElevatedButton(
                      onPressed: busy
                          ? null
                          : () => act(
                              () async => '已同步 ${await service.sync()} 条线路'),
                      child: const Text('刷新网站订阅'),
                    ),
                    OutlinedButton(
                        onPressed: busy ? null : showDevices,
                        child: const Text('登录设备')),
                    TextButton(
                        onPressed: busy ? null : passwordDialog,
                        child: const Text('修改密码')),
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
