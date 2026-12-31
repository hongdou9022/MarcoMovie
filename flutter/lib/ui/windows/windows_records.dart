import 'package:flutter/material.dart';
import '../../core/cloudtv_windows.dart';
import '../../core/storage_service.dart';
import '../../core/windows_library.dart';
import '../../core/windows_routes.dart';
import 'windows_sources.dart';

class WindowsRecords extends StatefulWidget {
  const WindowsRecords(
      {super.key, required this.storage, required this.onSearch});
  final StorageService storage;
  final ValueChanged<String> onSearch;
  @override
  State<WindowsRecords> createState() => _RecordsState();
}

class _RecordsState extends State<WindowsRecords> {
  late final WindowsLibrary library = widget.storage.windowsLibrary!;
  bool busy = false;

  Future<void> sync() async {
    if (busy || !library.active) return;
    setState(() => busy = true);
    try {
      await CloudTvWindows(widget.storage)
          .syncRecords(library.catalog, schedule: true);
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(const SnackBar(content: Text('暂未同步，请检查网络与账号')));
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> episodes() async {
    await showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
                title: const Text('分集进度'),
                content: SizedBox(
                    width: 540,
                    height: 400,
                    child: ListenableBuilder(
                        listenable: library,
                        builder: (context, _) {
                          final items = library.episodes;
                          if (!library.active || items.isEmpty) {
                            return const Center(child: Text('暂无已同步的进度'));
                          }
                          return ListView.builder(
                              itemCount: items.length,
                              itemBuilder: (context, i) {
                                final p = items[i];
                                final int time = p['positionMs'] ~/ 1000;
                                final label =
                                    '${p['editionId']} · ${WindowsEpisodes.caption(p['episodeId'])}';
                                return ListTile(
                                    title: Text(p['title']),
                                    subtitle: Text(
                                        '$label · ${time ~/ 60}:${(time % 60).toString().padLeft(2, '0')}'),
                                    trailing: IconButton(
                                        tooltip: '清除本集进度',
                                        icon: const Icon(Icons.restart_alt),
                                        onPressed: () async {
                                          final confirm = await showDialog<
                                                  bool>(
                                              context: ctx,
                                              builder: (c) => AlertDialog(
                                                      title:
                                                          const Text('清除本集进度？'),
                                                      content: Text(
                                                          '${p['title']}\n$label\n同步后会清除此集的跨设备进度，保留历史和其他集。'),
                                                      actions: [
                                                        TextButton(
                                                            onPressed: () =>
                                                                Navigator.pop(
                                                                    c),
                                                            child: const Text(
                                                                '取消')),
                                                        FilledButton(
                                                            onPressed: () =>
                                                                Navigator.pop(
                                                                    c, true),
                                                            child: const Text(
                                                                '清除本集'))
                                                      ]));
                                          if (confirm != true || !mounted) {
                                            return;
                                          }
                                          final ok =
                                              await library.clearEpisode(p);
                                          if (!ok && ctx.mounted) {
                                            await showDialog<void>(
                                                context: ctx,
                                                builder: (c) => AlertDialog(
                                                        title: const Text(
                                                            '进度已变化或仍在同步，请刷新后重新选择'),
                                                        actions: [
                                                          TextButton(
                                                              onPressed: () =>
                                                                  Navigator.pop(
                                                                      c),
                                                              child: const Text(
                                                                  '关闭'))
                                                        ]));
                                          }
                                        }));
                              });
                        })),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(ctx),
                      child: const Text('关闭'))
                ]));
  }

  Future<void> edit([Map? item]) async {
    String title = item?['title'] ?? '';
    int days = item?['days'] ?? 0;
    String? error;
    final result = await showDialog<int>(
        context: context,
        builder: (ctx) => StatefulBuilder(
            builder: (ctx, update) => AlertDialog(
                  title: Text(item == null ? '添加追剧' : '修改排期'),
                  scrollable: true,
                  content: SizedBox(
                      width: 420,
                      child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            TextFormField(
                                autofocus: item == null,
                                initialValue: title,
                                readOnly: item != null,
                                onChanged: (v) => title = v,
                                maxLength: 100,
                                decoration: InputDecoration(
                                    labelText: '片名', errorText: error)),
                            const Text('可选多个更新日，留空表示未定档'),
                            Wrap(spacing: 6, children: [
                              for (int i = 0; i < 7; i++)
                                FilterChip(
                                    label: Text('周${'一二三四五六日'[i]}'),
                                    selected: (days & (1 << i)) != 0,
                                    onSelected: (_) =>
                                        update(() => days ^= 1 << i))
                            ])
                          ])),
                  actions: [
                    if (item != null)
                      TextButton(
                          onPressed: () => Navigator.pop(ctx, -1),
                          child: const Text('取消追剧')),
                    TextButton(
                        onPressed: () => Navigator.pop(ctx),
                        child: const Text('返回')),
                    FilledButton(
                        onPressed: () {
                          if (title.trim().isEmpty ||
                              title.contains('://') ||
                              RegExp(r'[\x00-\x1f\x7f]').hasMatch(title)) {
                            update(() => error = '请输入有效片名');
                            return;
                          }
                          if (item == null &&
                              library.shows.containsKey(title.trim())) {
                            update(() => error = '已在追剧列表中');
                            return;
                          }
                          Navigator.pop(ctx, days);
                        },
                        child: const Text('保存')),
                  ],
                )));
    if (result != null && mounted && library.active) {
      await library.editSchedule(title, result < 0 ? null : result);
    }
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
      listenable: library,
      builder: (ctx, _) => ListView(children: [
            Wrap(
                spacing: 12,
                runSpacing: 8,
                crossAxisAlignment: WrapCrossAlignment.center,
                children: [
                  Text(library.status),
                  FilledButton.icon(
                      onPressed: busy ? null : sync,
                      icon: const Icon(Icons.sync),
                      label: const Text('立即同步')),
                  OutlinedButton.icon(
                      onPressed: () => showWindowsSources(context, library),
                      icon: const Icon(Icons.link),
                      label: const Text('来源与分集')),
                  OutlinedButton.icon(
                      onPressed: episodes,
                      icon: const Icon(Icons.history),
                      label: const Text('分集进度')),
                  OutlinedButton.icon(
                      onPressed:
                          library.shows.length >= 200 ? null : () => edit(),
                      icon: const Icon(Icons.add),
                      label: const Text('添加追剧')),
                ]),
            if (busy) const LinearProgressIndicator(),
            for (final conflict in library.conflicts)
              Card(
                  child: Padding(
                      padding: const EdgeInsets.all(14),
                      child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                                '${conflict['row']['title']} · ${switch (conflict['kind']) {
                              'favorite' => '收藏',
                              'remove' => '移除观看记录',
                              'clearEpisode' => '清除本集进度',
                              'binding' => '管理来源',
                              _ => WindowsEpisodes.caption(conflict['row']['episode'])
                            }}'),
                            Text(library.describeConflict(conflict)),
                            Wrap(spacing: 8, children: [
                              TextButton(
                                  onPressed: busy
                                      ? null
                                      : () => library.resolve(
                                          conflict['stamp'], false),
                                  child: const Text('采用网站记录')),
                              if (!library.lockedConflict(conflict))
                                TextButton(
                                    onPressed: busy
                                        ? null
                                        : () => library.resolve(
                                            conflict['stamp'], true),
                                    child: Text(conflict['kind'] == 'play'
                                        ? '采用待确认进度'
                                        : '保留本机改动')),
                            ])
                          ]))),
            const Divider(height: 28),
            Text('我的追剧 · ${library.shows.length}',
                style: Theme.of(context).textTheme.titleMedium),
            Text(library.scheduleStatus),
            for (final day in [
              DateTime.now().weekday - 1,
              for (int i = 0; i < 7; i++)
                if (i != DateTime.now().weekday - 1) i,
              7
            ])
              for (final show in library.shows.values)
                if (day == 7
                    ? show['days'] == 0
                    : (show['days'] & (1 << day)) != 0)
                  ListTile(
                    leading: Text(day == 7
                        ? '待定'
                        : day == DateTime.now().weekday - 1
                            ? '今天'
                            : '周${'一二三四五六日'[day]}'),
                    title: Text(show['title']),
                    onTap: () => widget.onSearch(show['title']),
                    trailing: IconButton(
                        tooltip: '修改排期',
                        icon: const Icon(Icons.edit_calendar),
                        onPressed: () => edit(show)),
                  )
          ]));
}
