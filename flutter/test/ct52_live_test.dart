import 'dart:convert';
import 'dart:typed_data';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/ui/windows/windows_programs.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_live.dart';
import 'package:shared_preferences/shared_preferences.dart';

Future<WindowsGuide> guide(Uint8List bytes) =>
    WindowsLive.guide((bytes: bytes, day: DateTime(2026, 3, 1), channel: '示例'));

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
    final data = await guide(Uint8List.fromList(gzip.encode(body)));
    expect(data, await guide(body));
    expect(data.containsKey('同名'), false);
    expect(data['A'], data['HD1']);
    final earlier =
        DateTime.utc(2026, 3, 1, 5).toLocal().toString().substring(5, 16);
    expect(data['HD1']!.first.start.toString().substring(5, 16), earlier);
    expect(data['HD1']!.first.title, '一');
    expect(data['HD1']!.last.title, '二');
    await expectLater(guide(utf8.encode('<html/>')), throwsFormatException);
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
    expect(
        WindowsLive.aggregate(
                sources.take(6).toList().reversed.toList(), 'owner')!
            .subscriptionId,
        id);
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
    await storage.rememberWindowsChannel(source, channel);
    await storage.saveLiveSnapshot(source, const [
      LiveGroup(name: '测试', channels: [channel])
    ]);
    await storage.saveLiveSnapshot(source, const []);
    final other = login('account2');
    await storage.rememberWindowsChannel(source, channel);
    expect(storage.windowsLastSource, '');
    expect(storage.windowsLastChannel(other.subscriptionId), '');
    expect(storage.loadLiveSnapshot(other), isNull);
    expect(storage.loadLiveSnapshot(source), isNull);
    expect(storage.windowsLastChannel(source.subscriptionId), '');
    final back = login('account1');
    expect(storage.loadLiveSnapshot(source), isNull);
    await storage.clearLiveSnapshot(source);
    await storage.rememberWindowsChannel(
        source, const LiveChannel(name: '迟到', group: '旧', urls: ['old']));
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

  test(
      'published live identity survives a rename but expires on removal or new playback settings',
      () async {
    SharedPreferences.setMockInitialValues({});
    final dir = await Directory.systemTemp.createTemp('ct52source');
    addTearDown(() => dir.delete(recursive: true));
    final storage = StorageService(await SharedPreferences.getInstance(),
        dataDirectory: dir, secureStore: InMemorySecureCredentialStore());
    final profile = WindowsCatalog('a');
    storage.useWindowsCatalog(profile);
    LiveSource publish(
        {String name = 'a', String path = 'a', String agent = 'a'}) {
      profile.replace(
          jsonEncode({
            'sites': [],
            'lives': [
              {
                'key': 'ct_one',
                'name': name,
                'url': 'https://tv.invalid/$path',
                'ua': agent
              }
            ]
          }),
          null);
      return profile.config.lives.single;
    }

    final first = publish();
    expect(identical(first, publish()), isTrue);
    const channel =
        LiveChannel(name: '频道', group: '组', urls: ['https://tv.invalid/live']);
    await storage.rememberWindowsChannel(first, channel);
    await storage.saveLiveSnapshot(first, const [
      LiveGroup(name: '组', channels: [channel])
    ]);
    final renamed = publish(name: 'b');
    expect(storage.windowsLastSource, renamed.subscriptionId);
    expect(storage.loadLiveSnapshot(renamed), isNotEmpty);
    expect(storage.loadLiveSnapshot(first), isNull);
    for (final change in [
      () => publish(path: 'new'),
      () => publish(agent: 'other')
    ]) {
      final source = change();
      expect(storage.windowsLastSource, isEmpty);
      expect(storage.windowsLastChannel(source.subscriptionId), isEmpty);
      expect(storage.loadLiveSnapshot(source), isNull);
    }
    final back = publish();
    profile.replace('{"sites":[],"lives":[]}', null);
    expect(storage.loadLiveSnapshot(back), isNull);
    expect(storage.windowsLastChannel(back.subscriptionId), isEmpty);
    expect(storage.windowsLastSource, isEmpty);
  }, skip: !Platform.isWindows);

  test('DIYP variants, multi-channel guide, trailing fragments, and midnight',
      () async {
    const row = {'name': '深夜', 'start_time': '23:30', 'end': '00:20'};
    final one = await guide(utf8.encode(jsonEncode({
      'date': '20260301',
      'data': {
        'epg_data': [row]
      }
    })));
    expect(one['示例']!.single.end, DateTime(2026, 3, 2, 0, 20));
    final multi = await guide(utf8.encode(jsonEncode({
      '甲': [row],
      '乙': {
        'programs': [
          {'t': '午间', 's': '12:30'},
          {'t': '晚间', 's': '18:10'}
        ]
      }
    })));
    expect(multi['乙']!.first.end, DateTime(2026, 3, 1, 18, 10));
    expect(multi['甲'], one['示例']);
    await expectLater(
        guide(utf8.encode('{"epg_data":[]}x')), throwsFormatException);
    await expectLater(guide(utf8.encode('[{"title":"错","s":"25:66"}]')),
        throwsFormatException);
    final url = WindowsLive.endpoint(
        'https://tv.invalid/diyp', '频道 & 一', DateTime(2026, 4, 5));
    expect(
        Uri.parse(url).queryParameters, {'ch': '频道 & 一', 'date': '2026-04-05'});
  });
  test(
      'per-stream catchup metadata survives snapshots and limits replay credentials',
      () async {
    const m3u = r'''#EXTM3U x-tvg-url="https://tv.invalid/guide.xml"
#EXTINF:-1 tvg-name="示例台" catchup="append" catchup-days="3" catchup-source="?begin=${(b)yyyyMMddHHmmss}&end=${end}&duration={duration}",频道
https://tv.invalid/index.m3u8?one=1''';
    final groups = await CmsClient().fetchLiveGroups(const LiveSource(
        name: '示例',
        url: 'https://tv.invalid/list',
        inlineContent: m3u,
        subscriptionId: 'cloudtv-managed:one:ct_1'));
    final stream =
        LiveGroup.fromJson(jsonDecode(jsonEncode(groups.single.toJson())))!
            .channels
            .single
            .episodes
            .single;
    expect(stream.windowsGuide['tvg-name'], '示例台');
    expect(stream.windowsGuide['epg'], 'https://tv.invalid/guide.xml');
    final p = (
      start: DateTime(2026, 4, 6, 11),
      end: DateTime(2026, 4, 6, 12),
      title: '过去'
    );
    final now = DateTime(2026, 4, 7);
    final result = WindowsLive.replay(stream, p, now)!;
    final params = Uri.parse(result.url).queryParameters;
    expect(params['one'], '1');
    expect(params['begin'], '20260406110000');
    expect(params['duration'], '3600');
    expect(WindowsLive.replay(stream, p, p.start), isNull);
    expect(WindowsLive.replay(stream, p, DateTime(2026, 4, 10)), isNull);
    CmsEpisode custom(String mode, [String source = '']) => CmsEpisode(
        name: '源',
        url: stream.url,
        windowsGuide: {'catchup': mode, 'catchup-source': source},
        headers: const {'Cookie': 'test', 'User-Agent': 'test'});
    expect(WindowsLive.replay(custom('shift'), p, now)!.url, contains('&utc='));
    expect(WindowsLive.replay(custom('flussonic'), p, now)!.url,
        contains('/timeshift_abs-'));
    expect(
        WindowsLive.replay(
                custom('default', 'https://archive.invalid/{utc}'), p, now)!
            .headers,
        {'User-Agent': 'test'});
    expect(WindowsLive.replay(custom('default', 'file:///example'), p, now),
        isNull);
  }, skip: !Platform.isWindows);
  testWidgets('guide retries, switches days, and returns only a past replay',
      (tester) async {
    bool failed = true;
    WindowsProgram? chosen;
    await tester.pumpWidget(MaterialApp(
        home: Scaffold(
            body: Builder(
                builder: (context) => TextButton(
                    onPressed: () async {
                      chosen = await showDialog<WindowsProgram>(
                          context: context,
                          builder: (_) => WindowsPrograms(
                              name: '频道',
                              stream: const CmsEpisode(
                                  name: '直播',
                                  url: 'https://tv.invalid/live',
                                  windowsGuide: {'catchup': 'shift'}),
                              load: (day, refresh) async {
                                if (failed) {
                                  failed = false;
                                  throw const FormatException();
                                }
                                return [
                                  (
                                    start: day,
                                    end: day.add(const Duration(hours: 1)),
                                    title: '节目'
                                  )
                                ];
                              }));
                    },
                    child: const Text('节目单'))))));
    await tester.tap(find.text('节目单'));
    await tester.pumpAndSettle();
    await tester.tap(find.textContaining('加载失败'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('昨天'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('回看'));
    await tester.pumpAndSettle();
    expect(chosen?.title, '节目');
  });
}
