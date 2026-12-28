import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:flutter/material.dart';
import 'package:marco_movie/ui/windows/windows_drive_browser.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'ct52_drives_test.dart' show storageForTest;

class _Folders extends CmsClient {
  @override
  Future<CmsListing> fetchCategory(CmsSite site, String categoryId, int page,
      {List<String> childIds = const [], CmsFilter? filter}) async {
    return CmsListing(
        page: page,
        pageCount: categoryId.isEmpty ? 1 : 2,
        videos: [
          if (categoryId.isEmpty)
            const CmsVideo(id: 'sub', title: '测试目录', tag: 'media-folder')
          else
            CmsVideo(id: 'v$page', title: '文件 $page'),
        ]);
  }
}

void main() {
  testWidgets(
      'CT118 desktop browser scrolls pages, goes back and drops files on logout',
      (tester) async {
    final storage = await storageForTest();
    final c = WindowsCatalog('owner')
      ..applyDrives({
        'schemaVersion': 1,
        'revision': 1,
        'drives': {'uc': '__pus=mock_fixture'}
      });
    storage.useWindowsCatalog(c);
    String? played;
    await tester.pumpWidget(MaterialApp(
        home: Scaffold(
            body: WindowsDriveBrowser(
                storage: storage,
                client: _Folders(),
                open: (s, v) => played = v.id))));
    await tester.pumpAndSettle();
    expect(find.text('测试目录'), findsOneWidget);
    await tester.tap(find.text('测试目录'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('加载更多'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('文件 2'));
    expect(played, 'v2');
    await tester.tap(find.byTooltip('上一级'));
    await tester.pumpAndSettle();
    expect(find.text('文件 2'), findsNothing);
    storage.useWindowsCatalog(null);
    await tester.pumpAndSettle();
    expect(find.text('测试目录'), findsNothing);
    expect(find.textContaining('重新打开云盘'), findsOneWidget);
  }, skip: !Platform.isWindows);
}
