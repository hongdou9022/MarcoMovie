import 'package:flutter/material.dart';
import '../../core/models.dart';
import '../../core/windows_library.dart';

Future<void> showWindowsSources(BuildContext context, WindowsLibrary library,
        {CmsSite? site, CmsVideo? video}) =>
    showDialog<void>(
        context: context,
        builder: (_) => _Bindings(library: library, site: site, video: video));

class _Bindings extends StatefulWidget {
  const _Bindings({required this.library, this.site, this.video});
  final WindowsLibrary library;
  final CmsSite? site;
  final CmsVideo? video;
  @override
  State<_Bindings> createState() => _BindingsState();
}

class _BindingsState extends State<_Bindings> {
  WindowsLibrary get library => widget.library;
  String filter = '', status = '';
  bool busy = false;
  String label(Json m) => [
        m['title'],
        if (m['year'] != null) m['year'],
        if (m['season'] != null) '第${m['season']}季'
      ].join(' · ');
  String range(Json s) {
    final scope = s['scope'];
    return switch (scope?['kind']) {
      'season' => '第${scope['season']}季',
      'date' || 'absolute' => '${scope['from']} 至 ${scope['to']}',
      _ => '全部剧集'
    };
  }

  Future<Json?> chooseMedia([String? exclude]) async {
    final all =
        library.mediaChoices.where((e) => e['mediaId'] != exclude).toList();
    String query = '';
    return showDialog<Json>(
        context: context,
        builder: (ctx) => StatefulBuilder(builder: (ctx, update) {
              final matches = all
                  .where((m) => label(m).toLowerCase().contains(query))
                  .toList();
              return AlertDialog(
                  title: const Text('选择已有影片'),
                  content: SizedBox(
                      width: 500,
                      height: 400,
                      child: Column(children: [
                        TextField(
                            autofocus: true,
                            decoration:
                                const InputDecoration(labelText: '搜索片名、年份或季数'),
                            onChanged: (s) =>
                                update(() => query = s.trim().toLowerCase())),
                        Expanded(
                            child: matches.isEmpty
                                ? const Center(child: Text('未找到可关联的影片'))
                                : ListView.builder(
                                    itemCount: matches.length,
                                    itemBuilder: (_, i) => ListTile(
                                        title: Text(label(matches[i])),
                                        subtitle: Text(
                                            '影片编号 ${matches[i]['mediaId']}'),
                                        onTap: () =>
                                            Navigator.pop(ctx, matches[i]))))
                      ])),
                  actions: [
                    TextButton(
                        onPressed: () => Navigator.pop(ctx),
                        child: const Text('取消'))
                  ]);
            }));
  }

  Future<void> editScope(Json source, {required bool split}) async {
    final old = source['scope']?['kind'] ?? 'whole';
    String kind = old == 'whole' ? 'absolute' : old, message = '';
    final mapping = source['mapping'];
    String lines = [
      for (final x in mapping?['segments'] ?? const [])
        "${x['from']}-${x['to']} ${x['season']} ${x['first']}"
    ].join('\n');
    String pairs = [
      for (final x in mapping?['exceptions'] ?? const [])
        "${x['from']} ${x['to']}"
    ].join('\n');
    final targets = <Json>[source];
    final inputs = <String>[''];
    bool saving = false;
    final applied = await showDialog<bool>(
        context: context,
        barrierDismissible: false,
        builder: (ctx) => StatefulBuilder(builder: (ctx, update) {
              final hint = switch (kind) {
                'date' => '日期起止，例如 20260101-20261231',
                'season' => '原站标注的季号，例如 2',
                _ => '总集范围、目标季和起始集，例如 13-24 2 1'
              };
              Future<void> save() async {
                if (saving || !library.active) return;
                update(() {
                  saving = true;
                  message = '';
                });
                try {
                  if (split) {
                    await library.splitSource(source, kind, inputs.first, [
                      for (int i = 1; i < targets.length; i++)
                        (targets[i], inputs[i])
                    ]);
                  } else {
                    await library.editMapping(source, lines, pairs);
                  }
                  if (ctx.mounted) Navigator.pop(ctx, true);
                } on FormatException catch (e) {
                  message = e.message;
                } catch (_) {
                  message = '来源已变化或保存失败，请刷新后重新选择。';
                } finally {
                  if (ctx.mounted) update(() => saving = false);
                }
              }

              return AlertDialog(
                  title: Text(split ? '拆分范围' : '分集映射'),
                  scrollable: true,
                  content: SizedBox(
                      width: 560,
                      child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                                '${source['title']} · ${library.siteName(source)} · ${source['editionId']} · ${range(source)}'),
                            const SizedBox(height: 12),
                            if (split) ...[
                              const Text(
                                  '按范围分给 2 至 5 部同版影片。第一段保留原片，区间包含首尾。已有进度不能转移到其他影片。'),
                              if (old == 'whole')
                                DropdownButtonFormField<String>(
                                    initialValue: kind,
                                    decoration: const InputDecoration(
                                        labelText: '拆分方式'),
                                    items: const [
                                      DropdownMenuItem(
                                          value: 'absolute',
                                          child: Text('按总集号')),
                                      DropdownMenuItem(
                                          value: 'season', child: Text('按季号')),
                                      DropdownMenuItem(
                                          value: 'date', child: Text('按日期'))
                                    ],
                                    onChanged: saving
                                        ? null
                                        : (v) => update(() {
                                              kind = v!;
                                              inputs.fillRange(
                                                  0, inputs.length, '');
                                            })),
                              const SizedBox(height: 12),
                              Text(hint),
                              for (int i = 0; i < targets.length; i++)
                                TextFormField(
                                    key: ValueKey(
                                        (kind, i, targets[i]['mediaId'])),
                                    initialValue: inputs[i],
                                    enabled: !saving,
                                    decoration: InputDecoration(
                                        labelText:
                                            '第${i + 1}段 · ${label(targets[i])}'),
                                    onChanged: (v) => inputs[i] = v),
                              Wrap(children: [
                                if (targets.length < 5)
                                  TextButton.icon(
                                      onPressed: saving
                                          ? null
                                          : () async {
                                              final film = await chooseMedia(
                                                  source['mediaId']);
                                              if (ctx.mounted && film != null) {
                                                update(() {
                                                  targets.add(film);
                                                  inputs.add('');
                                                });
                                              }
                                            },
                                      icon: const Icon(Icons.add),
                                      label: const Text('选择目标影片')),
                                if (targets.length > 1)
                                  TextButton(
                                      onPressed: saving
                                          ? null
                                          : () => update(() {
                                                targets.removeLast();
                                                inputs.removeLast();
                                              }),
                                      child: const Text('移除末段'))
                              ])
                            ] else ...[
                              const Text('每行一条。仅同步已列出的区间和例外，清空两栏可恢复默认编号。'),
                              if (old != 'date') ...[
                                const SizedBox(height: 12),
                                const Text('按总集范围、目标季和起始集填写，例如 13-24 2 1。'),
                                TextFormField(
                                    initialValue: lines,
                                    minLines: 2,
                                    maxLines: 8,
                                    enabled: !saving,
                                    decoration: const InputDecoration(
                                        labelText: '连续区间（最多 8 段）'),
                                    onChanged: (v) => lines = v),
                              ],
                              const SizedBox(height: 12),
                              const Text(
                                  '原站标签与目标集号之间用空格分隔，例如 特别篇1 S02E05 或 2026-03-01上 S02E06。'),
                              TextFormField(
                                  initialValue: pairs,
                                  minLines: 2,
                                  maxLines: 16,
                                  enabled: !saving,
                                  decoration: const InputDecoration(
                                      labelText: '单集例外（最多 16 条）'),
                                  onChanged: (v) => pairs = v),
                            ],
                            if (message.isNotEmpty)
                              Text(message,
                                  style: TextStyle(
                                      color: Theme.of(ctx).colorScheme.error))
                          ])),
                  actions: [
                    TextButton(
                        onPressed:
                            saving ? null : () => Navigator.pop(ctx, false),
                        child: const Text('取消')),
                    FilledButton(
                        onPressed: saving ? null : save,
                        child: const Text('确认并同步'))
                  ]);
            }));
    if (applied == true && mounted) {
      setState(() => status = '已加入同步队列，可在“追剧与同步”查看结果。');
    }
  }

  Future<void> change(String action, [Json? source]) async {
    if (busy || !library.active) return;
    final s = source;
    if (s != null && (action == '拆分范围' || action == '分集映射')) {
      return editScope(s, split: action == '拆分范围');
    }
    final target = const ['合并影片', '关联已有影片'].contains(action)
        ? await chooseMedia(s?['mediaId'])
        : null;
    if (!mounted ||
        !library.active ||
        target == null && const ['合并影片', '关联已有影片'].contains(action)) {
      return;
    }
    String edition = 'main';
    final editions = <String, String>{
      'main': '默认版本',
      for (final e in target?['profile']?['editions'] ?? const [])
        e['editionId']: e['label']
    };
    final warning = switch (action) {
      '解除绑定' => '解除此来源与影片的关联，保留观影进度和收藏。',
      '标记争议' => '暂停此来源的自动续播和进度关联。已有进度会保留。',
      '确认关联' => '请核对影片、季数和版本。确认后恢复自动关联。',
      '合并影片' => '将原片的来源、收藏及历史归入目标影片。同步后不能撤销合并，进度不一致时网站会拒绝操作。',
      _ => '仅关联同一影片的同一版本，不会根据标题自动合并。'
    };
    final confirmed = await showDialog<bool>(
        context: context,
        builder: (ctx) => AlertDialog(
                title: Text(action),
                scrollable: true,
                content: SizedBox(
                    width: 450,
                    child: Column(
                        mainAxisSize: MainAxisSize.min,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(s == null
                              ? '${widget.site!.name} · ${widget.video!.title}'
                              : '${s['title']} · ${library.siteName(s)} · ${s['editionId']} · ${range(s)}'),
                          if (target != null) Text('目标影片　${label(target)}'),
                          const SizedBox(height: 10),
                          Text(warning),
                          if (action == '关联已有影片' && editions.length > 1)
                            DropdownButtonFormField<String>(
                                initialValue: edition,
                                decoration:
                                    const InputDecoration(labelText: '影片版本'),
                                items: [
                                  for (final e in editions.entries)
                                    DropdownMenuItem(
                                        value: e.key, child: Text(e.value))
                                ],
                                onChanged: (v) => edition = v ?? 'main'),
                        ])),
                actions: [
                  TextButton(
                      onPressed: () => Navigator.pop(ctx),
                      child: const Text('取消')),
                  FilledButton(
                      onPressed: () => Navigator.pop(ctx, true),
                      child: const Text('确认并同步'))
                ]));
    if (confirmed != true || !mounted || !library.active) return;
    setState(() {
      busy = true;
      status = '';
    });
    try {
      switch (action) {
        case '关联已有影片':
          await library.bindSource(widget.site!, widget.video!, target!,
              edition: edition);
        case '合并影片':
          await library.mergeMedia(s!, target!);
        case '解除绑定':
          await library.reviewSource(s!, 'unbind');
        case '标记争议':
          await library.reviewSource(s!, 'dispute');
        case '确认关联':
          await library.reviewSource(s!, 'confirm');
      }
      status = '已加入同步队列，可在“追剧与同步”查看结果。';
    } on FormatException catch (e) {
      status = e.message;
    } catch (_) {
      status = '记录已变化或保存失败，请刷新后重新选择。';
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
      listenable: library,
      builder: (ctx, _) {
        final sources = library.active
            ? library.sourceChoices
                .where((s) =>
                    (widget.site == null ||
                        s['site'] == widget.site!.key &&
                            s['vodId'] == widget.video!.id) &&
                    ('${s['title']} ${library.siteName(s)}'
                        .toLowerCase()
                        .contains(filter)))
                .toList()
            : <Json>[];
        return AlertDialog(
            title: const Text('来源与分集'),
            content: SizedBox(
                width: 650,
                height: 480,
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      if (widget.site == null)
                        TextField(
                            decoration:
                                const InputDecoration(labelText: '搜索片名或站点'),
                            onChanged: (v) => setState(
                                () => filter = v.trim().toLowerCase())),
                      if (status.isNotEmpty)
                        Padding(
                            padding: const EdgeInsets.symmetric(vertical: 8),
                            child: Text(status)),
                      Expanded(
                          child: sources.isEmpty
                              ? const Center(child: Text('暂无已同步的来源'))
                              : ListView.builder(
                                  itemCount: sources.length,
                                  itemBuilder: (_, i) {
                                    final s = sources[i];
                                    final disputed = s['status'] == 'disputed';
                                    final pending = library.pending.containsKey(
                                        'binding:${s['sourceId']}');
                                    final exceptions =
                                        s['mapping']?['exceptions'] ?? const [];
                                    return ListTile(
                                        title: Text(
                                            '${s['title']} · ${library.siteName(s)}'),
                                        subtitle: Text([
                                          '${s['vodId']} · ${s['editionId']} · ${range(s)}',
                                          if (disputed) '关联有争议',
                                          if (pending) '等待同步或处理冲突',
                                          for (final e in exceptions)
                                            '${e['from']} → ${e['to']}'
                                        ].join('\n')),
                                        trailing: PopupMenuButton<String>(
                                            tooltip: '管理来源',
                                            enabled: !busy && !pending,
                                            onSelected: (v) => change(v, s),
                                            itemBuilder: (_) => [
                                                  for (final a in [
                                                    if (library.schema ==
                                                        2) ...[
                                                      disputed
                                                          ? '确认关联'
                                                          : '标记争议',
                                                      if (!disputed) ...[
                                                        '分集映射',
                                                        if (s['scope']
                                                                ?['kind'] !=
                                                            'season')
                                                          '拆分范围',
                                                      ]
                                                    ] else
                                                      '合并影片',
                                                    '解除绑定'
                                                  ])
                                                    PopupMenuItem(
                                                        value: a,
                                                        child: Text(a))
                                                ]));
                                  })),
                    ])),
            actions: [
              if (widget.site != null &&
                  library.schema == 2 &&
                  sources.isEmpty &&
                  library.active)
                FilledButton(
                    onPressed: busy ? null : () => change('关联已有影片'),
                    child: const Text('关联已有影片')),
              TextButton(
                  onPressed: () => Navigator.pop(ctx), child: const Text('关闭'))
            ]);
      });
}
