import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/io_client.dart';
import 'package:marco_movie/core/cms_client.dart';
import 'package:marco_movie/core/cms_parser.dart';

void main() {
  final source = Platform.environment['CLOUDTV_LOOPBACK_FIXTURE'];
  test(
    'Windows original CMS client: search, third episode, range and frame at 95 seconds',
    () async {
      final uri = Uri.parse(source!);
      expect(uri.host, '127.0.0.1');
      expect(uri.scheme, 'http');
      final http = IOClient(HttpClient()..findProxy = (_) => 'DIRECT');
      addTearDown(http.close);
      final client = CmsClient(client: http);
      final config = await http.get(uri);
      expect(config.statusCode, 200);
      final site = CmsParser.parseConfig(
        utf8.decode(config.bodyBytes),
        origin: uri.toString(),
      ).sites.single;
      expect(site.key, 'ct_sample');
      final home = await client.fetchHome(site);
      expect(home.$1.any((row) => row.id == '7'), isTrue);
      expect(
        (await client.fetchCategory(
          site,
          '7',
          1,
        )).videos.any((v) => v.id == '42'),
        isTrue,
      );
      final video = (await client.fetchSearch(
        site,
        'CloudTV',
      )).videos.singleWhere((v) => v.id == '42');
      final details = await client.fetchDetail(site, video, forceRefresh: true);
      final ep = details.lines.single.episodes[2];
      expect(ep.name, 'Episode 3');
      final url = Uri.parse(ep.url);
      expect(url.host, uri.host);
      expect(url.port, uri.port);
      final slice = await http.get(url, headers: {'Range': 'bytes=0-31'});
      expect(slice.statusCode, 206);
      expect(slice.bodyBytes.length, 32);
      final matrixUri = uri.resolve('/cases.json');
      final response = await http.get(matrixUri);
      final all = CmsParser.parseConfig(
        utf8.decode(response.bodyBytes),
        origin: matrixUri.toString(),
      ).sites;
      final compatible = all.where((s) => [0, 1, 4].contains(s.type)).toList();
      expect(compatible.length, 3);
      for (final s in compatible) {
        final c = await client.fetchHome(s);
        expect(c.$1.any((v) => v.id == '7'), isTrue, reason: s.key + ' home');
        expect(
          (await client.fetchCategory(
            s,
            '7',
            1,
          )).videos.any((v) => v.id == '42'),
          isTrue,
          reason: s.key + ' category',
        );
        final found = (await client.fetchSearch(
          s,
          'CloudTV',
        )).videos.singleWhere((v) => v.id == '42');
        final full = await client.fetchDetail(s, found, forceRefresh: true);
        expect(
          (await client.resolveEpisodeForPlayback(
            s,
            full.lines.single.episodes[2],
          )).url,
          ep.url,
          reason: s.key + ' third episode',
        );
      }
      final frame = await Process.run('ffmpeg', [
        '-v',
        'error',
        '-ss',
        '95',
        '-i',
        url.toString(),
        '-frames:v',
        '1',
        '-f',
        'framemd5',
        '-',
      ]);
      expect(frame.exitCode, 0);
      expect(frame.stdout.toString(), matches(RegExp(r'^0,', multiLine: true)));
    },
    skip: source == null
        ? 'Run web/scripts/flutter_media_probe.py with the local fixture'
        : false,
    timeout: const Timeout(Duration(seconds: 60)),
  );
}
