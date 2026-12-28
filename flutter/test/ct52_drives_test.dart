import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/personal_netdisk_library.dart';
import 'package:marco_movie/core/media_library_connectors.dart';
import 'package:marco_movie/ui/windows/windows_drive_browser.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/cms_parser.dart';
import 'package:marco_movie/core/models.dart';
import 'package:marco_movie/core/secure_credential_store.dart';
import 'package:marco_movie/core/storage_service.dart';
import 'package:marco_movie/core/windows_catalog.dart';
import 'package:marco_movie/core/windows_drive_search.dart';
import 'package:marco_movie/core/windows_routes.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _Cloud extends PersonalCloudDriveClient {
  _Cloud() : super(credentialReader: (_) async => '');
  @override
  Future<PersonalCloudPage> listFolder(PersonalCloudProvider provider,
      {String folderId = '',
      int page = 1,
      String marker = '',
      String driveId = ''}) async {
    return PersonalCloudPage(
        provider: provider,
        folderId: folderId,
        items: [
          PersonalCloudItem(
              provider: provider, id: 'file1', name: '我的影片.mp4', isDir: false)
        ],
        page: 1,
        pageCount: 1,
        hasMore: false,
        accountId: 'memberA');
  }

  @override
  Future<CmsEpisode> resolveFile(
      {required PersonalCloudProvider provider,
      required String fileId,
      required String name,
      String driveId = '',
      String path = '',
      String rawRef = '',
      String expectedAccountId = '',
      String expectedCookieAccountId = ''}) async {
    expect(expectedAccountId, 'memberA');
    return CmsEpisode(name: name, url: 'https://video.invalid/$fileId.mp4');
  }
}

Future<StorageService> storageForTest() async {
  SharedPreferences.setMockInitialValues({});
  return StorageService(await SharedPreferences.getInstance(),
      fileStore: InMemoryStorageFileStore(),
      secureStore: InMemorySecureCredentialStore());
}

void main() {
  test(
      'CT118 one account root lists, favorites and resolves, old pages fail on withdrawal',
      () async {
    final storage = await storageForTest();
    final catalog = WindowsCatalog('owner');
    storage.useWindowsCatalog(catalog);
    void publish(Map<String, String> drives) => catalog
        .applyDrives({'schemaVersion': 1, 'revision': 1, 'drives': drives});
    publish({'uc_tv': 'onlyaccelerator'});
    expect(WindowsDriveDirectory.available(storage), false);
    publish({'uc': '__pus=synthetic_credential'});
    expect(WindowsDriveDirectory.available(storage), true);
    final dir = WindowsDriveDirectory(storage, client: _Cloud());
    addTearDown(dir.close);
    final site = dir.roots.single;
    final client = CmsClient();
    final item = (await client.fetchCategory(site, '', 1)).videos.single;
    expect(await storage.toggleFavorite(site, item), true);
    expect(storage.isFavorite(site.key, item.id), true);
    expect(storage.getFavorites(), isEmpty);
    expect(storage.exportSyncPayload(), isNot(contains(item.id)));
    await storage.upsertWatchHistory(WatchHistoryEntry(
        site: site.key,
        id: item.id,
        title: item.title,
        position: 12345,
        duration: 60000,
        updated: 100000));
    expect(
        storage.getWatchHistory(windowsSite: site.key).single.position, 12345);
    expect(storage.getWatchHistory(), isEmpty);
    expect(storage.exportSyncPayload(), isNot(contains(site.key)));
    expect(
        (await client.resolveEpisodeForPlayback(
                site, item.lines.first.episodes.first))
            .url,
        'https://video.invalid/file1.mp4');
    expect(storage.getSubscriptions(), isEmpty);
    publish({});
    expect(dir.current, false);
    expect(storage.getWatchHistory(windowsSite: site.key), isEmpty);
    expect(storage.isFavorite(site.key, item.id), false);
    await expectLater(client.fetchCategory(site, '', 2),
        throwsA(isA<PersonalCloudException>()));
    await expectLater(
        client.resolveEpisodeForPlayback(site, item.lines.first.episodes.first),
        throwsA(isA<PersonalCloudException>()));
  }, skip: !Platform.isWindows);

  test(
      'CT118 AList opens a real loopback directory then scopes and removes the mount',
      () async {
    final storage = await storageForTest();
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    final paths = <String>[];
    server.listen((request) async {
      final data = jsonDecode(await utf8.decoder.bind(request).join());
      final path = data['path'];
      paths.add(path);
      request.response.headers.contentType = ContentType.json;
      request.response.write(jsonEncode({
        'code': 200,
        'data': {
          'content': [
            if (path == '/media')
              {'name': '资料', 'is_dir': true}
            else
              {'name': '合成剧.mp4', 'is_dir': false}
          ],
          'total': 1
        }
      }));
      await request.response.close();
    });
    final entry = await AlistNasLibrary.login('http://127.0.0.1:${server.port}',
        group: '目录',
        rootPath: '/media',
        label: '测试挂载',
        isPrivate: false,
        localScope: '${storage.windowsMountScope}|');
    await storage.setWindowsFolderLink(entry.id, entry.name);
    final mount = storage.windowsAlistMounts.single;
    final client = CmsClient();
    final folder = (await client.fetchCategory(mount, '', 1)).videos.single;
    final file =
        (await client.fetchCategory(mount, folder.id, 1)).videos.single;
    expect(file.id, '/media/资料/合成剧.mp4');
    expect(paths, ['/media', '/media', '/media/资料']);
    expect(await storage.toggleFavorite(mount, file), true);
    await storage.upsertWatchHistory(WatchHistoryEntry(
        site: mount.key,
        id: file.id,
        title: file.title,
        position: 4500,
        duration: 120000,
        updated: 100000));
    expect(
        storage.getWatchHistory(windowsSite: mount.key).single.position, 4500);
    expect(storage.exportSyncPayload(), isNot(contains('合成剧.mp4')));
    expect(storage.getFavorites(), isEmpty);
    expect(storage.windowsFileFavorites(mount), contains(file.id));
    final opened = await AlistNasLibrary.open(mount);
    final detail = await client.fetchDetail(mount, file);
    storage.useWindowsCatalog(WindowsCatalog('other'));
    expect(storage.windowsAlistMounts, isEmpty);
    await expectLater(client.fetchCategory(mount, '', 1), throwsStateError);
    await expectLater(client.fetchDetail(mount, file), throwsStateError);
    await expectLater(
        opened.resolve(detail.lines.first.episodes.first), throwsStateError);
    expect(paths, ['/media', '/media', '/media/资料']);
    expect(storage.isFavorite(mount.key, file.id), false);
    expect(storage.getWatchHistory(windowsSite: mount.key), isEmpty);
    storage.useWindowsCatalog(null);
    expect(storage.isFavorite(mount.key, file.id), true);
    await storage.setWindowsFolderLink(entry.id, null);
    expect(WindowsDriveDirectory.available(storage), false);
  }, skip: !Platform.isWindows);

  const ordinary = CmsSite(
      key: 'ct@owner@ct_uc', name: '普通站', type: 1, api: 'https://site.invalid');
  bool show(CmsVideo video,
          [Set<String> keys = const {}, CmsSite site = ordinary]) =>
      WindowsDriveSearch(keys).filter(site, [video]).isNotEmpty;
  CmsVideo hit(String note,
          {String id = '123',
          String title = '合成剧',
          List<CmsLine> lines = const []}) =>
      CmsVideo(id: id, title: title, remarks: note, lines: lines);
  CmsLine line(String name, String url) =>
      CmsLine(name: name, episodes: [CmsEpisode(name: '正片', url: url)]);
  test(
      'CT118 device credentials and drive evidence, preserving independent libraries and direct routes',
      () {
    for (final key in ['115', '123', '139', '189']) {
      expect(show(hit('SUCCESS 更新至 $key 集')), isTrue);
      final numeric = hit('', lines: [line(key, 'opaque')]);
      expect(show(numeric), isFalse);
      expect(show(numeric, {key}), isTrue);
    }
    const hosts = {
      'quark': 'pan.quark.cn',
      'uc': 'drive.uc.cn',
      'ali': 'alipan.com',
      'baidu': 'pan.baidu.com',
      '115': '115.com',
      '189': 'cloud.189.cn',
      '139': 'yun.139.com',
      '123': '123pan.com',
      'thunder': 'pan.xunlei.com',
      'pikpak': 'mypikpak.com',
      'guangya': 'guangyapan.com'
    };
    for (final e in hosts.entries) {
      final url = 'https://${e.value}/s/fixture';
      for (final v in [
        hit('', id: url),
        hit('', lines: [line('高清', url)])
      ]) {
        expect(show(v), isFalse, reason: e.key);
        expect(show(v, {e.key}), true);
      }
    }
    expect(show(hit('UC网盘'), {'uc_tv'}), false);
    expect(show(hit('夸克 / UC'), {'uc'}), true);
    expect(show(hit('网盘'), {'uc_tv'}), false);
    expect(
        show(hit('百度', id: 'push://https://pan.quark.cn/s/fixture'), {'baidu'}),
        false);
    expect(show(hit('高清', title: '阿里巴巴与四十大盗')), true);
    expect(show(hit('高清', title: '剧【百度网盘】')), false);
    final cloud = ordinary.copyWith(name: '四盘聚合', api: 'csp_Wogg');
    expect(show(hit('高清'), {}, cloud), false);
    expect(show(hit('高清'), {'uc'}, cloud), true);
    expect(show(hit('高清'), {'bili', 'uc_tv'}, cloud), false);
    expect(
        show(hit('百度'), {}, ordinary.copyWith(api: 'alist://account/fixture')),
        true);
    final lines = [
      line('夸克', 'https://drive.uc.cn/s/fixture'),
      line('百度网盘', 'opaque')
    ];
    final mixed = hit('高清', lines: lines);
    expect(show(mixed, {'quark'}), false);
    expect(show(mixed, {'baidu'}), true);
    lines.add(line('备用', 'https://direct.invalid/video.m3u8'));
    expect(show(mixed, {}, cloud), true);
    expect(mixed.lines, hasLength(3));
    expect(show(hit('夸克', id: 'https://direct.invalid/file.mp4')), true);
    final onlyFrom = CmsParser.parseListing(jsonEncode({
      'list': [
        {'vod_id': 'f', 'vod_name': '剧名', 'vod_play_from': r'UC$$$天翼云盘'}
      ]
    })).videos.single;
    expect(show(onlyFrom, {'quark'}), false);
    expect(show(onlyFrom, {'189'}), true);
  }, skip: !Platform.isWindows);
  test(
      'CT118 managed search invalidates cached and pending results on authorization changes',
      () async {
    SharedPreferences.setMockInitialValues({});
    final dir = await Directory.systemTemp.createTemp('ct118');
    addTearDown(() => dir.delete(recursive: true));
    final storage = StorageService(await SharedPreferences.getInstance(),
        dataDirectory: dir, secureStore: InMemorySecureCredentialStore());
    final profile = WindowsCatalog('owner')
      ..replace(
          jsonEncode({
            'sites': [
              {
                'key': 'ct_s',
                'name': '站点',
                'type': 1,
                'api': 'https://site.invalid/main'
              }
            ]
          }),
          null);
    storage.useWindowsCatalog(profile);
    profile.routes.network = 'lan';
    final site = profile.config.sites.single;
    int calls = 0;
    final started = Completer<void>(), release = Completer<void>();
    final client = CmsClient(client: MockClient((q) async {
      if (++calls == 4) {
        started.complete();
        await release.future;
      }
      return http.Response.bytes(
          utf8.encode(jsonEncode({
            'list': [
              {'vod_id': 'v', 'vod_name': '剧', 'vod_remarks': 'UC网盘'}
            ]
          })),
          200,
          headers: {'content-type': 'application/json; charset=utf-8'});
    }));
    Future<List<(CmsSite, List<CmsVideo>)>> search() =>
        WindowsSearchScope(() => true)
            .run(() => client.searchAcrossSites([site], '剧').toList());
    expect(await search(), isEmpty);
    profile.applyDrives({
      'schemaVersion': 1,
      'revision': 1,
      'drives': {'uc': '__pus=synthetic123456'}
    });
    expect(await search(), hasLength(1));
    expect(await search(), hasLength(1));
    expect(calls, 2);
    profile.applyDrives({'schemaVersion': 1, 'revision': 2, 'drives': {}});
    expect(await search(), isEmpty);
    final pending = search();
    await started.future;
    storage.useWindowsCatalog(null);
    release.complete();
    expect(await pending, isEmpty);
    expect(profile.routes.searchBook.read(site.key)!.total, 3);
  }, skip: !Platform.isWindows);
}
