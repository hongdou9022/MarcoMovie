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
    tester.view.physicalSize = const Size(1440, 840);
    await tester.pumpAndSettle();
    await tester.tap(find.text('桌面示例').first);
    expect(query, '桌面示例');
    expect(tester.takeException(), isNull);
  }, skip: !Platform.isWindows);
}
