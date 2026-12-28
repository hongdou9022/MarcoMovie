import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_library.dart';
import 'package:marco_movie/ui/windows/windows_records.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  testWidgets(
      'record management resizes, cancels with escape and hands a scheduled title to search',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(500, 600);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    SharedPreferences.setMockInitialValues({});
    final store = StorageService(await SharedPreferences.getInstance(),
        dataDirectory: Directory.systemTemp,
        secureStore: InMemorySecureCredentialStore());
    final profile = WindowsCatalog('fixture');
    final library = WindowsLibrary(profile, (data) async {}, () {});
    store.useWindowsCatalog(profile, library: library);
    String? query;
    await tester.pumpWidget(MaterialApp(
        home: Scaffold(
            body: WindowsRecords(storage: store, onSearch: (s) => query = s))));
    await tester.tap(find.text('添加追剧'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField), '桌面示例');
    await tester.tap(find.text('周一'));
    await tester.tap(find.text('周三'));
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(library.shows.values.single['days'], 5);
    await tester.tap(find.text('分集进度'));
    await tester.pumpAndSettle();
    expect(find.text('暂无已同步的进度'), findsOneWidget);
    await tester.sendKeyEvent(LogicalKeyboardKey.escape);
    await tester.pumpAndSettle();
    expect(find.byType(AlertDialog), findsNothing);
    library
      ..schema = 2
      ..cursor = 4
      ..rows = {
        'media:m': {
          'kind': 'media',
          'revision': 2,
          'value': {'mediaId': 'm', 'title': '示例影片'}
        },
        'source:s': {
          'kind': 'source',
          'revision': 4,
          'value': {
            'sourceId': 's',
            'mediaId': 'm',
            'lineId': 'movie',
            'editionId': 'main',
            'vodId': 'movie-one',
            'status': 'active',
            'scope': {'kind': 'whole'}
          }
        }
      }
      ..project();
    await tester.pumpAndSettle();
    await tester.tap(find.text('来源与分集'));
    await tester.pumpAndSettle();
    Future<void> dispute() async {
      await tester.tap(find.byTooltip('管理来源'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('标记争议'));
      await tester.pumpAndSettle();
    }

    await tester.tap(find.byTooltip('管理来源'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('分集映射'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).first, '1-12 2 1');
    await tester.enterText(find.byType(TextFormField).last, '17 s02-e005');
    await tester.tap(find.text('确认并同步'));
    await tester.pumpAndSettle();
    expect(find.textContaining('例外越界或与连续区间重叠'), findsOneWidget);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    await dispute();
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(library.pending, isEmpty);
    await dispute();
    library.rows['source:s']!['revision'] = 5;
    await tester.tap(find.text('确认并同步'));
    await tester.pumpAndSettle();
    expect(find.textContaining('请刷新后重新选择'), findsOneWidget);
    expect(library.pending, isEmpty);
    await dispute();
    await tester.tap(find.text('确认并同步'));
    await tester.pumpAndSettle();
    expect(library.pending.values.single['command']['baseRevision'], 5);
    expect(find.textContaining('等待同步或处理冲突'), findsOneWidget);
    await tester.sendKeyEvent(LogicalKeyboardKey.escape);
    await tester.pumpAndSettle();
    tester.view.physicalSize = const Size(1440, 840);
    await tester.pumpAndSettle();
    await tester.tap(find.text('桌面示例').first);
    expect(query, '桌面示例');
    expect(tester.takeException(), isNull);
  }, skip: !Platform.isWindows);
}
