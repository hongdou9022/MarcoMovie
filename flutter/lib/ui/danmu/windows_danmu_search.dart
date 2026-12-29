// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'package:flutter/material.dart';
import '../../core/danmu/provider.dart';
import '../../core/danmu/windows_danmu_provider.dart';

typedef WindowsDanmuSearch = Stream<List<DanmuCandidate>> Function(
    String title, int? episode, DanmuCancelToken token);

class WindowsDanmuSearchDialog extends StatefulWidget {
  final String keyword;
  final WindowsDanmuSearch search;
  const WindowsDanmuSearchDialog(
      {super.key, required this.keyword, required this.search});

  @override
  State<WindowsDanmuSearchDialog> createState() =>
      _WindowsDanmuSearchDialogState();
}

class _WindowsDanmuSearchDialogState extends State<WindowsDanmuSearchDialog> {
  late final _title = TextEditingController(text: widget.keyword);
  final _number = TextEditingController();
  final _sources = <String, List<DanmuCandidate>>{};
  final _all = <DanmuCandidate>[];
  final _seen = <String>{};
  String _filter = '';
  DanmuCancelToken? _request;
  bool _loading = false;
  String? _message;

  @override
  void dispose() {
    _request?.cancel();
    _title.dispose();
    _number.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    final title = _title.text.trim();
    final raw = _number.text.trim();
    final number = int.tryParse(raw);
    if (title.isEmpty || raw.isNotEmpty && (number == null || number <= 0)) {
      setState(() => _message = '请填写片名，集数可留空或填写正整数');
      return;
    }
    _request?.cancel();
    final token = _request = DanmuCancelToken();
    setState(() {
      _sources.clear();
      _seen.clear();
      _all.clear();
      _filter = '';
      _message = null;
      _loading = true;
    });
    bool current() => mounted && _request == token && !token.isCancelled;
    try {
      await for (final batch in widget.search(title, number, token)) {
        if (!current()) return;
        setState(() {
          for (final c in batch) {
            if (!_seen.add(c.boundEpisodeId)) continue;
            _all.add(c);
            (_sources[c.sourceOrigin] ??= []).add(c);
          }
        });
      }
    } on Object {
      if (current() && _all.isEmpty) _message = '暂时无法读取目录，请稍后再试';
    } finally {
      if (mounted && _request == token) {
        setState(() {
          _loading = false;
          if (_all.isEmpty) {
            _message ??= token.isCancelled ? '本次搜索已结束' : '未找到剧集，请检查片名或稍后重试';
          }
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final rows = _sources[_filter] ?? _all;
    return AlertDialog(
      insetPadding: const EdgeInsets.all(14),
      title: const Text('手动匹配弹幕'),
      content: SizedBox(
          width: 620,
          height: 460,
          child: Column(children: [
            Row(children: [
              Expanded(
                  child: TextField(
                controller: _title,
                autofocus: true,
                maxLength: 120,
                decoration:
                    const InputDecoration(labelText: '片名', counterText: ''),
                onSubmitted: (_) => _submit(),
              )),
              const SizedBox(width: 10),
              SizedBox(
                  width: 76,
                  child: TextField(
                    controller: _number,
                    keyboardType: TextInputType.number,
                    decoration: const InputDecoration(labelText: '集数选填'),
                    onSubmitted: (_) => _submit(),
                  )),
              IconButton(
                  tooltip: '搜索弹幕',
                  onPressed: _submit,
                  icon: const Icon(Icons.search)),
            ]),
            const SizedBox(height: 8),
            if (_loading) const LinearProgressIndicator(minHeight: 2),
            if (_sources.isNotEmpty)
              SizedBox(
                  height: 48,
                  child: ListView(
                    scrollDirection: Axis.horizontal,
                    children: [
                      for (final source in ['', ..._sources.keys])
                        Padding(
                          padding: const EdgeInsets.only(right: 6),
                          child: ChoiceChip(
                            label: Text(source.isEmpty
                                ? '全部 (${_all.length})'
                                : WindowsDanmuProvider.label(source)),
                            selected: source == _filter,
                            onSelected: (_) => setState(() => _filter = source),
                          ),
                        )
                    ],
                  )),
            if (_message != null) Text(_message!),
            Expanded(
                child: _all.isEmpty && !_loading && _message == null
                    ? const Center(child: Text('输入片名后搜索，选择与播放版本相同的剧集。'))
                    : ListView.builder(
                        key: ValueKey(_filter),
                        itemCount: rows.length,
                        itemBuilder: (context, i) {
                          final c = rows[i];
                          return ListTile(
                            key: ValueKey(c.boundEpisodeId),
                            title: Text(c.episodeTitle,
                                style: const TextStyle(
                                    fontWeight: FontWeight.w600)),
                            subtitle: Text(
                                '${WindowsDanmuProvider.label(c.sourceOrigin)} · ${c.animeTitle}'),
                            trailing:
                                c.confidence == 1 ? const Text('匹配本集') : null,
                            onTap: () {
                              _request?.cancel();
                              Navigator.of(context).pop(c);
                            },
                          );
                        },
                      )),
          ])),
      actions: [
        TextButton(
            onPressed: () => Navigator.pop(context), child: const Text('关闭'))
      ],
    );
  }
}
