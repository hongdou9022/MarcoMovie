import 'package:flutter/material.dart';

import '../../core/models.dart';
import '../../core/windows_live.dart';

class WindowsPrograms extends StatefulWidget {
  const WindowsPrograms(
      {super.key,
      required this.name,
      required this.stream,
      required this.load});
  final String name;
  final CmsEpisode stream;
  final Future<List<WindowsProgram>> Function(DateTime day, bool refresh) load;
  @override
  State<WindowsPrograms> createState() => _WindowsProgramsState();
}

class _WindowsProgramsState extends State<WindowsPrograms> {
  late final today = DateUtils.dateOnly(DateTime.now());
  late DateTime day = today;
  int generation = 0;
  bool loading = false, failed = false;
  List<WindowsProgram> rows = const [];
  @override
  void initState() {
    super.initState();
    _read(day);
  }

  Future<void> _read(DateTime date, {bool refresh = false}) async {
    final request = ++generation;
    setState(() {
      loading = true;
      failed = false;
      if (date != day) rows = const [];
      day = date;
    });
    try {
      final result = await widget.load(date, refresh);
      if (!mounted || request != generation) return;
      setState(() {
        rows = result.where((p) => DateUtils.isSameDay(p.start, date)).toList();
        loading = false;
      });
    } catch (_) {
      if (!mounted || request != generation) return;
      setState(() {
        loading = false;
        failed = true;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final now = DateTime.now();
    final days = WindowsLive.days(widget.stream);
    return AlertDialog(
        title: Text('${widget.name} · 节目单',
            maxLines: 1, overflow: TextOverflow.ellipsis),
        content: SizedBox(
            width: 590,
            height: 420,
            child: Column(children: [
              SizedBox(
                  height: 46,
                  child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: days + 2,
                      separatorBuilder: (_, i) => const SizedBox(width: 6),
                      itemBuilder: (_, i) {
                        final d = DateTime(today.year, today.month,
                            today.day + (i == days + 1 ? 1 : -i));
                        return ChoiceChip(
                            label: Text(i == 0
                                ? '今天'
                                : i == 1
                                    ? '昨天'
                                    : i == days + 1
                                        ? '明天'
                                        : '${d.month}/${d.day}'),
                            selected: d == day,
                            onSelected: (_) => _read(d));
                      })),
              if (loading) const LinearProgressIndicator(),
              if (failed)
                TextButton.icon(
                    onPressed: () => _read(day, refresh: true),
                    icon: const Icon(Icons.refresh),
                    label: const Text('节目单加载失败，重试')),
              Expanded(
                  child: rows.isEmpty
                      ? Center(
                          child: Text(loading
                              ? '正在加载节目单…'
                              : failed
                                  ? '请选择其他日期或重试'
                                  : '当天暂无节目单'))
                      : ListView.builder(
                          key: ValueKey(day),
                          itemCount: rows.length,
                          itemBuilder: (context, index) {
                            final item = rows[index];
                            final replay =
                                WindowsLive.replay(widget.stream, item, now) !=
                                    null;
                            final current = !item.start.isAfter(now) &&
                                (item.end ??
                                        item.start
                                            .add(const Duration(hours: 1)))
                                    .isAfter(now);
                            return ListTile(
                                leading: Text(
                                    item.start.toString().substring(11, 16)),
                                title: Text(item.title,
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis),
                                trailing: Text(replay
                                    ? '回看'
                                    : current
                                        ? '正在播出'
                                        : item.start.isAfter(now)
                                            ? '预告'
                                            : '已播'),
                                enabled: replay || current,
                                selected: current,
                                onTap: replay
                                    ? () => Navigator.pop(context, item)
                                    : null);
                          })),
            ])),
        actions: [
          TextButton(
              onPressed: loading ? null : () => _read(day, refresh: true),
              child: const Text('刷新节目单')),
          TextButton(
              onPressed: () => Navigator.pop(context), child: const Text('关闭'))
        ]);
  }
}
