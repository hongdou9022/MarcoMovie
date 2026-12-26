import 'dart:convert';
import 'dart:typed_data';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_live.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('rejects partial managed lists before replacing the last snapshot', () {
    const m3u = '#EXTM3U\n#EXTINF:-1,频道\nhttps://tv.invalid/live';
    WindowsLive.validate(m3u);
    WindowsLive.validate('频道,https://tv.invalid/live');
    for (final broken in [
      '',
      '<html>',
      '[{',
      '$m3u\n#EXTINF:-1,坏\n#EXTVLCOPT:abc',
      '#EXTM3U\n#EXTINF:-1,甲\n#EXTINF:-1,乙\nurl'
    ]) {
      expect(() => WindowsLive.validate(broken), throwsFormatException);
    }
  });
  test('XMLTV timezone, gzip, unique aliases and programme order', () async {
    final body = utf8.encode('''<tv>
      <channel id="a"><display-name>HD - 1</display-name><display-name>同名</display-name></channel>
      <channel id="b"><display-name>同名</display-name></channel>
      <programme channel="a" start="20260301120000 -0100"><title>二</title></programme>
      <programme channel="a" start="20260301130000 +0800"><title>一</title></programme>
      </tv>''');
    final data = await WindowsLive.guide(Uint8List.fromList(gzip.encode(body)));
    expect(data, await WindowsLive.guide(body));
    expect(data.containsKey('同名'), false);
    expect(data['A'], data['HD1']);
    final earlier =
        DateTime.utc(2026, 3, 1, 5).toLocal().toString().substring(5, 16);
    expect(data['HD1']!.first, '$earlier    一');
    expect(data['HD1']!.last, endsWith('二'));
    await expectLater(
        WindowsLive.guide(utf8.encode('<html/>')), throwsFormatException);
  });
  test('managed 206/Content-Range retries once without concatenating responses',
      () async {
    const source = LiveSource(
        name: '源',
        url: 'https://tv.invalid/list',
        subscriptionId: 'cloudtv-managed:owner:ct_one');
    for (final code in [206, 200]) {
      int count = 0;
      final client = CmsClient(client: MockClient((request) async {
        if (count++ == 0) {
          return http.Response('#EXTM3U', code,
              headers: {'content-range': 'bytes 0-6/99'});
        }
        expect(request.headers['accept-encoding'], 'identity');
        return http.Response(
            '#EXTM3U\n#EXTINF:-1,fixture\nhttps://tv.invalid/one', 200);
      }));
      final groups = await client.fetchLiveGroups(source);
      expect(groups.single.channels.single.name, 'fixture');
      expect(count, 2);
    }
  }, skip: !Platform.isWindows);
  test(
      'aggregation has a six-source budget, deterministic order, and a distinct partial result',
      () async {
    final sources = List.generate(
        7,
        (i) => LiveSource(
            name: '$i',
            url: 'https://tv.invalid/$i',
            subscriptionId: 'cloudtv-managed:owner:ct_$i'));
    final id = WindowsLive.aggregate(sources, 'owner')!.subscriptionId;
    expect(
        id,
        isNot(WindowsLive.aggregate(sources.reversed.toList(), 'owner')!
            .subscriptionId));
    int count = 0;
    final result = await WindowsLive.combine(sources, (source) async {
      count++;
      if (source.name == '2') throw const FormatException();
      return [
        LiveGroup(name: source.name, channels: [
          LiveChannel(name: '一', group: source.name, urls: [source.url])
        ])
      ];
    });
    expect(result.partial, true);
    expect(count, 6);
    expect(result.groups.map((g) => g.name), ['0', '1', '3', '4', '5']);
    await expectLater(
        WindowsLive.combine(sources, (_) async => []), throwsFormatException);
  });
  test('same url on another account cannot restore the channel or its lines',
      () async {
    final dir = await Directory.systemTemp.createTemp('ct52live');
    addTearDown(() => dir.delete(recursive: true));
    SharedPreferences.setMockInitialValues({});
    final storage = StorageService(await SharedPreferences.getInstance(),
        dataDirectory: dir, secureStore: InMemorySecureCredentialStore());
    LiveSource login(String name) {
      final c = WindowsCatalog(name)
        ..replace(
            jsonEncode({
              'sites': [],
              'lives': [
                {'key': 'ct_one', 'name': '一', 'url': 'https://tv.invalid/list'}
              ]
            }),
            '"1"');
      storage.useWindowsCatalog(c);
      return c.config.lives.single;
    }

    final source = login('account1');
    expect(WindowsLive.managed(source), true);
    const channel =
        LiveChannel(name: '频道', group: '测试', urls: ['https://tv.invalid/live']);
    await storage.rememberWindowsChannel(source.subscriptionId, channel);
    await storage.saveLiveSnapshot(source, const [
      LiveGroup(name: '测试', channels: [channel])
    ]);
    await storage.saveLiveSnapshot(source, const []);
    final other = login('account2');
    await storage.rememberWindowsChannel(source.subscriptionId, channel);
    expect(storage.windowsLastSource, '');
    expect(storage.windowsLastChannel(other.subscriptionId), '');
    expect(storage.loadLiveSnapshot(other), isNull);
    final back = login('account1');
    expect(storage.windowsLastSource, back.subscriptionId);
    expect(storage.windowsLastChannel(back.subscriptionId),
        jsonEncode(['测试', '频道']));
    expect(storage.loadLiveSnapshot(back)!.single.channels.single.name,
        channel.name);
    final prefs = await SharedPreferences.getInstance();
    final key = prefs
        .getKeys()
        .singleWhere((k) => k.startsWith(StorageService.keyLiveSnapshotPrefix));
    final data = jsonDecode(prefs.getString(key)!);
    data['updatedAt'] =
        DateTime.now().subtract(const Duration(days: 8)).millisecondsSinceEpoch;
    await prefs.setString(key, jsonEncode(data));
    expect(storage.loadLiveSnapshot(back), isNull);
  }, skip: !Platform.isWindows);
}
