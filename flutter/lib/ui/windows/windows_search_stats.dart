import 'package:flutter/material.dart';
import '../../core/windows_catalog.dart';
import '../../core/windows_routes.dart';

class WindowsSearchStats extends StatefulWidget {
  const WindowsSearchStats({super.key, required this.profile});
  final WindowsCatalog profile;
  @override
  State<WindowsSearchStats> createState() => _WindowsSearchStatsState();
}

class _WindowsSearchStatsState extends State<WindowsSearchStats> {
  Future<void> reset(
      String site, String name, WindowsSearchTotals snapshot) async {
    final profile = widget.profile;
    final journal = profile.routes;
    final config = profile.config;
    final ok = await showDialog<bool>(
        context: context,
        builder: (ctx) => AlertDialog(
                title: Text('重置「$name」的搜索统计？'),
                content: const Text('仅清除当前账号和网络下的该来源统计，保留播放评分和其他来源记录。'),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(ctx, false),
                      child: const Text('取消')),
                  FilledButton(
                      onPressed: () => Navigator.pop(ctx, true),
                      child: const Text('重置'))
                ]));
    if (ok != true || !mounted || widget.profile != profile) return;
    await journal.refresh();
    if (!mounted || widget.profile != profile) return;
    final cleared = profile.config == config &&
        await journal.searchBook.clear(site, snapshot);
    if (!mounted || widget.profile != profile) return;
    setState(() {});
    if (!cleared) {
      ScaffoldMessenger.maybeOf(context)
          ?.showSnackBar(const SnackBar(content: Text('网络、订阅或统计已变化，请重新确认')));
    }
  }

  String describe(WindowsSearchTotals? v) {
    if (v == null || v.total == 0) return '暂无样本';
    String rate(int n) => '${(n * 100 / v.total).toStringAsFixed(1)}%';
    return '成功率 ${rate(v.ok)} · 命中率 ${rate(v.hits)} · 平均响应 ${v.meanMs == null ? "未知" : "${v.meanMs} ms"}\n'
        '命中 ${v.hits} · 无匹配 ${v.empty} · 失败 ${v.failed} · 超时 ${v.timeouts}';
  }

  @override
  Widget build(BuildContext context) {
    final journal = widget.profile.routes;
    return ExpansionTile(
        title: const Text('搜索源统计'),
        subtitle: Text(journal.network.isEmpty
            ? '网络标识暂不可用，暂停统计'
            : '当前网络 · 仅计实际搜索，缓存和取消不计入'),
        onExpansionChanged: (open) async {
          if (!open) return;
          await journal.refresh();
          if (mounted) setState(() {});
        },
        children: [
          for (final site in widget.profile.config.sites)
            if (site.searchable && site.supported)
              Builder(builder: (context) {
                final stats = journal.searchBook.read(site.key);
                return ListTile(
                    title: Text(site.name),
                    subtitle: Text(describe(stats)),
                    trailing: IconButton(
                        tooltip: '重置搜索统计',
                        icon: const Icon(Icons.restart_alt),
                        onPressed: stats == null
                            ? null
                            : () => reset(site.key, site.name, stats)));
              })
        ]);
  }
}
