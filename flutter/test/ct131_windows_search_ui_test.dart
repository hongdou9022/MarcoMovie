// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/ui/adaptive_shell.dart';
import 'package:marco_movie/ui/windows_appearance.dart';

import 'test_storage_helper.dart';
import 'windows_v4_ui_test.dart' show WindowsFixtureClient;

class _Client extends WindowsFixtureClient {
  final calls = <(String, String)>[];
  final responses = <Completer<CmsListing>>[];
  @override
  Future<CmsListing> fetchSearch(CmsSite site, String keyword, {int page = 1}) {
    calls.add((site.name, keyword));
    responses.add(Completer<CmsListing>());
    return responses.last.future;
  }

  void hit(int index, String title) => responses[index].complete(
      CmsListing(videos: [CmsVideo(id: 'result$index', title: title)]));
}

final _input = find.byKey(const ValueKey('windows-search-input'));
final _progress = find.byKey(const ValueKey('win-search-progress'));

Future<StorageService> _open(
    WidgetTester tester, _Client client, Size size) async {
  tester.view.physicalSize = size;
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.resetPhysicalSize);
  addTearDown(tester.view.resetDevicePixelRatio);
  final storage = await initTestStorage();
  await tester.runAsync(() => storage.saveConfig(jsonEncode({
        'sites': [
          for (final i in [1, 2])
            {
              'key': 'fixture$i',
              'name': '片源$i',
              'type': 1,
              'api': 'https://fixture.invalid/$i'
            },
        ],
      })));
  final appearance = WindowsAppearance(Directory.systemTemp);
  addTearDown(appearance.dispose);
  await tester.pumpWidget(MaterialApp(
    builder: (_, child) =>
        WindowsAppearanceScope(controller: appearance, child: child!),
    home: AdaptiveShell(
        storage: storage,
        client: client,
        onSetPreventCloseForTest: (_) async {},
        onFlushHistoryForTest: () async {},
        onFlushSyncForTest: (_) async {},
        onCloseHostForTest: () async {},
        onCloseScriptsForTest: () async {},
        onDestroyWindowForTest: () async {}),
  ));
  await tester.pumpAndSettle();
  await tester.tap(find.byTooltip('搜索影片 · Ctrl+K'));
  await tester.pumpAndSettle();
  return storage;
}

Future<void> _submit(WidgetTester tester, String text) async {
  await tester.enterText(_input, text);
  await tester.testTextInput.receiveAction(TextInputAction.search);
  await tester.pump();
  await tester.pump(const Duration(milliseconds: 200));
}

void main() {
  final windows = TargetPlatformVariant.only(TargetPlatform.windows);
  testWidgets('CT140 IME confirmation keeps focus and commits Chinese text before searching', (tester) async {
    final client = _Client();
    await _open(tester, client, const Size(920, 620));
    await tester.showKeyboard(_input);
    void update(String text, TextRange composing) {
      tester.testTextInput.updateEditingValue(TextEditingValue(
        text: text,
        selection: TextSelection.collapsed(offset: text.length),
        composing: composing,
      ));
    }
    update('houhui', const TextRange(start: 0, end: 6));
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pump();
    expect(client.calls, isEmpty);
    expect(tester.testTextInput.hasAnyClients, isTrue);
    update('后会友期', const TextRange.collapsed(4));
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pump(const Duration(milliseconds: 250));
    expect(client.calls.map((e) => e.$2), ['后会友期','后会友期']);
    client.hit(0, '后会友期');
    client.hit(1, '后会友期');
    await tester.pumpAndSettle();
    await tester.pumpWidget(const SizedBox.shrink());
  }, variant: windows, skip: !Platform.isWindows);
  testWidgets(
      'CT131 narrow window streams cards, persistent progress retries just the failure after the toast disappears',
      (tester) async {
    final client = _Client();
    await _open(tester, client, const Size(720, 520));
    await _submit(tester, '私密关键字');
    expect(client.calls, hasLength(2));
    client.hit(1, '最先到达');
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));
    expect(find.text('最先到达'), findsWidgets);
    expect(find.byType(LinearProgressIndicator), findsWidgets);
    expect(_progress, findsOneWidget);
    client.responses.first.completeError(
        const SocketException('https://account.invalid/search?token=private'));
    await tester.pumpAndSettle();
    expect(find.text('详情'), findsOneWidget);
    expect(find.textContaining('网络连接失败'), findsWidgets);
    expect(find.textContaining('account.invalid'), findsNothing);
    await tester.pump(const Duration(seconds: 6));
    await tester.pumpAndSettle();
    // Editing without submitting must not change the retry query.
    await tester.enterText(_input, '未提交');
    await tester.pump();
    await tester.tap(_progress);
    await tester.pumpAndSettle();
    final dialog = find.byType(Dialog);
    expect(dialog, findsOneWidget);
    expect(find.descendant(of: dialog, matching: find.textContaining('本机')),
        findsNWidgets(2));
    for (final secret in ['account.invalid', 'token', '私密关键字', '未提交']) {
      expect(find.descendant(of: dialog, matching: find.textContaining(secret)),
          findsNothing);
    }
    await tester.tap(find.text('重试'));
    await tester.pump();
    expect(client.calls, hasLength(3));
    expect(client.calls.last, client.calls.first);
    expect(find.text('重试'), findsNothing);
    client.hit(2, '重试到达');
    await tester.pumpAndSettle();
    expect(find.textContaining('网络连接失败'), findsNothing);
    await tester.tap(find.byTooltip('关闭 (Esc)'));
    await tester.pumpAndSettle();
    expect(find.text('最先到达'), findsWidgets);
    expect(find.text('重试到达'), findsWidgets);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  }, variant: windows, skip: !Platform.isWindows);

  testWidgets(
      'CT131 wide window invalidates pending retries, the dialog and late events on new searches and account changes',
      (tester) async {
    final client = _Client();
    final storage = await _open(tester, client, const Size(1280, 800));
    await _submit(tester, '第一轮');
    client.hit(0, '第一轮已有');
    await tester.pump(const Duration(seconds: 3));
    await tester.tap(_progress);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    await tester.tap(find.text('重试'));
    await tester.pump();
    expect(client.calls.last, client.calls[1]);
    await tester.tap(find.byTooltip('关闭 (Esc)'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    await _submit(tester, '第二轮');
    expect(client.calls, hasLength(5));
    client.hit(1, '第一轮迟到');
    client.responses[2].completeError(TimeoutException('第一轮迟到'));
    client.hit(3, '第二轮已到');
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    expect(find.textContaining('第一轮'), findsNothing);
    expect(find.textContaining('请求超时'), findsNothing);
    expect(find.text('第二轮已到'), findsWidgets);
    await tester.tap(_progress);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    storage.windowsAccountChanged.value++;
    client.hit(4, '旧账号结果');
    await tester.pumpAndSettle();
    expect(find.text('本次搜索已结束'), findsOneWidget);
    expect(find.text('旧账号结果'), findsNothing);
    expect(find.text('重试'), findsNothing);
    await tester.tap(find.byTooltip('关闭 (Esc)'));
    await tester.pumpAndSettle();
    expect(_progress, findsNothing);
    expect(tester.widget<TextField>(_input).controller!.text, isEmpty);
    await storage.setWindowsCloseAction('exit');
    await _submit(tester, '关闭窗口');
    final dynamic state = tester.state(find.byType(AdaptiveShell));
    final closing = state.onWindowClose() as Future<void>;
    client.hit(5, '关窗后');
    client.responses[6].completeError(StateError('关窗后'));
    await tester.pump();
    await closing;
    expect(find.text('关窗后'), findsNothing);
    expect(find.textContaining('暂时无法读取'), findsNothing);
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pump(const Duration(seconds: 40));
    expect(tester.takeException(), isNull);
  }, variant: windows, skip: !Platform.isWindows);
  testWidgets(
      'CT131 leaving search cancels pending rows but preserves existing cards',
      (tester) async {
    final client = _Client();
    await _open(tester, client, const Size(1280, 800));
    await _submit(tester, '影片');
    client.hit(0, '已收到的结果');
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));
    expect(find.text('已收到的结果'), findsWidgets);
    await tester.tap(find.byTooltip('设置'));
    await tester.pump();
    client.hit(1, '离开后的结果');
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('搜索影片 · Ctrl+K'));
    await tester.pumpAndSettle();
    expect(find.text('已收到的结果'), findsWidgets);
    expect(find.text('离开后的结果'), findsNothing);
    expect(client.calls, hasLength(2));
    expect(_progress, findsNothing);
    await tester.pumpWidget(const SizedBox.shrink());
    expect(tester.takeException(), isNull);
  }, variant: windows, skip: !Platform.isWindows);
}
