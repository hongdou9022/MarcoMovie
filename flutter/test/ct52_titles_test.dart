import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/windows_title_search.dart';
import 'package:marco_movie/core/windows_titles.g.dart';
import 'package:marco_movie/ui/windows/windows_title_suggestions.dart';

void main() {
  List<String> lookup(String q, [List<String> recent = const []]) =>
      suggestWindowsTitles((text: q, recent: recent));
  test('CT117 offline titles, initials, polyphones and canonical aliases', () {
    expect(
        windowsTitleRows.trim().split('\n').length, greaterThanOrEqualTo(1567));
    expect('\t'.allMatches(windowsTitleRows).length, greaterThanOrEqualTo(138));
    for (final entry in const {
      'ttnkh': '泰坦尼克号',
      'TTNKH': '泰坦尼克号',
      'xskdjs': '肖申克的救赎',
      'lldq': '流浪地球',
      'LL  DQ': '流浪地球',
      'zhz': '甄嬛传',
      'zl2': '战狼2',
      'bwbj': '霸王别姬',
      'dmkj': '盗梦空间',
      'xjcy': '星际穿越',
      'qyqx': '千与千寻',
      'agzz': '阿甘正传',
      'rzdf': '让子弹飞',
      'gh': '光环',
      'hgf': '黑寡妇',
      'ghz': '古惑仔',
      'guanghuan': '光环',
      'heiguafu': '黑寡妇',
      'wbsys': '我不是药神',
      'ttn': '泰坦尼克号',
      'cj1995': '肖申克的救赎',
      'tdnh': '泰坦尼克号',
      'fl4': '复仇者联盟4：终局之战',
      'hgzhz': '甄嬛传',
      'lldiqiu': '流浪地球',
    }.entries) {
      final result = lookup(entry.key);
      expect(result.firstOrNull, entry.value,
          reason: '${entry.key} -> $result');
      expect(result.toSet(), hasLength(result.length));
      expect(result.length, lessThanOrEqualTo(6));
    }
    expect(lookup('xpq'), contains('流浪地球'));
    expect(lookup('qingyn'), contains('庆余年'));
    expect(lookup('nezha').first, contains('哪吒'));
    final gh = lookup('gh');
    expect(gh, contains('古惑仔'));
    expect(gh, isNot(contains('轧戏')));
    expect(gh, isNot(contains('红海行动')));
  });
  test('CT117 public suggestions are bounded to this request', () {
    const recent = ['流浪地球：飞跃特别篇', '星际迷航：全新热剧测试'];
    final titles = lookup('lldq', recent);
    expect(titles.first, '流浪地球');
    expect(titles, contains(recent.first));
    expect(lookup('xjmhqxrjcs', recent), contains(recent.last));
    expect(lookup('xjmhqxrjcs'), isEmpty);
    for (final q in ['l', '1234', '肖申克', 'a://xxx', 'q' * 49]) {
      expect(lookup(q), isEmpty);
    }
  });

  testWidgets('CT117 composing, explicit selection and cancelled input',
      (tester) async {
    final text = TextEditingController();
    addTearDown(text.dispose);
    final searches = <String>[];
    await tester.pumpWidget(MaterialApp(
        home: Scaffold(
            body: WindowsTitleSuggestions(
                controller: text,
                submitted: '',
                recent: const [],
                onSelect: searches.add))));
    text.value = const TextEditingValue(
        text: 'ttnkh', composing: TextRange(start: 0, end: 5));
    await tester.pump(const Duration(milliseconds: 200));
    expect(find.byType(ActionChip), findsNothing);
    text.text = 'lldq';
    await tester.pump(const Duration(milliseconds: 100));
    text.text = 'ttnkh';
    await tester.pump(const Duration(milliseconds: 151));
    for (var i = 0; i < 50 && find.byType(ActionChip).evaluate().isEmpty; i++) {
      await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 20)));
      await tester.pump();
    }
    expect(searches, isEmpty);
    expect(find.text('流浪地球'), findsNothing);
    await tester.tap(find.text('泰坦尼克号'));
    await tester.pump();
    expect(searches, ['泰坦尼克号']);
    expect(text.text, '泰坦尼克号');
    expect(find.byType(ActionChip), findsNothing);
  });
}
