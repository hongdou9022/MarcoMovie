// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import '../../core/windows_title_search.dart';
import '../../core/windows_titles.g.dart' show windowsUnicodeLicense;

class WindowsTitleSuggestions extends StatefulWidget {
  const WindowsTitleSuggestions({
    super.key,
    required this.controller,
    required this.submitted,
    required this.recent,
    required this.onSelect,
  });

  final TextEditingController controller;
  final String submitted;
  final List<String> recent;
  final ValueChanged<String> onSelect;

  @override
  State<WindowsTitleSuggestions> createState() =>
      _WindowsTitleSuggestionsState();
}

class _WindowsTitleSuggestionsState extends State<WindowsTitleSuggestions> {
  Timer? _timer;
  int _generation = 0;
  List<String> _titles = const [];
  static bool _registered = false;
  @override
  void initState() {
    super.initState();
    if (!_registered) {
      _registered = true;
      LicenseRegistry.addLicense(() async* {
        yield const LicenseEntryWithLineBreaks(
            ['Unicode Unihan'], windowsUnicodeLicense);
      });
    }
    widget.controller.addListener(_changed);
    _changed();
  }

  @override
  void didUpdateWidget(WindowsTitleSuggestions oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.controller != widget.controller) {
      oldWidget.controller.removeListener(_changed);
      widget.controller.addListener(_changed);
    }
    if (oldWidget.controller != widget.controller ||
        oldWidget.submitted != widget.submitted ||
        !listEquals(oldWidget.recent, widget.recent)) {
      _changed();
    }
  }

  void _changed() {
    final generation = ++_generation;
    _timer?.cancel();
    final value = widget.controller.value;
    if (_titles.isNotEmpty) setState(() => _titles = const []);
    if (value.isComposingRangeValid && !value.composing.isCollapsed ||
        value.text.trim() == widget.submitted ||
        windowsTitleKey(value.text).isEmpty) {
      return;
    }
    _timer = Timer(const Duration(milliseconds: 150), () async {
      final result = await compute(
          suggestWindowsTitles, (text: value.text, recent: widget.recent));
      if (mounted && _generation == generation) {
        setState(() => _titles = result);
      }
    });
  }

  @override
  void dispose() {
    _generation++;
    _timer?.cancel();
    widget.controller.removeListener(_changed);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (_titles.isEmpty) return const SizedBox.shrink();
    return Padding(
      padding: const EdgeInsets.only(top: 10),
      child: Wrap(spacing: 8, runSpacing: 4, children: [
        for (final title in _titles)
          ActionChip(
            label: Text(title, maxLines: 1, overflow: TextOverflow.ellipsis),
            onPressed: () {
              widget.controller.value = TextEditingValue(
                  text: title,
                  selection: TextSelection.collapsed(offset: title.length));
              widget.onSelect(title);
            },
          ),
      ]),
    );
  }
}
