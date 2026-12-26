import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:xml/xml.dart';
import 'package:crypto/crypto.dart';
import 'models.dart';

class WindowsLive {
  static bool managed(LiveSource source) =>
      source.subscriptionId.startsWith('cloudtv-managed:');

  static LiveSource? aggregate(List<LiveSource> sources, String subscription) {
    if (sources.length < 2) return null;
    final id = sha256.convert(utf8.encode(jsonEncode([
      for (final source in sources.take(6))
        [source.subscriptionId, source.url, source.headers]
    ])));
    return LiveSource(
        name: '智能聚合', url: '', subscriptionId: '$subscription:aggregate-$id');
  }

  static Future<({List<LiveGroup> groups, bool partial})> combine(
      List<LiveSource> sources,
      Future<List<LiveGroup>> Function(LiveSource) fetch) async {
    final responses = await Future.wait(sources.take(6).map((s) async {
      try {
        return await fetch(s);
      } catch (_) {
        return const <LiveGroup>[];
      }
    }));
    final groups = responses.expand((g) => g).toList();
    if (groups.isEmpty) throw const FormatException('聚合来源暂时不可用');
    return (groups: groups, partial: responses.any((r) => r.isEmpty));
  }

  static void validate(String raw) {
    final text = raw.trim();
    if (text.isEmpty ||
        RegExp(r'^<(?:html|!doctype\s+html)', caseSensitive: false)
            .hasMatch(text)) {
      throw const FormatException('网站未返回直播列表');
    }
    if (text.startsWith('{') || text.startsWith('[')) {
      jsonDecode(text);
    }
    if (text.startsWith('#EXTM3U')) {
      bool awaiting = false;
      for (final entry in const LineSplitter().convert(text)) {
        final line = entry.trim();
        if (line.startsWith('#EXTINF:')) {
          if (awaiting) throw const FormatException('直播列表不完整');
          awaiting = true;
        } else if (line.isNotEmpty && !line.startsWith('#')) {
          awaiting = false;
        }
      }
      if (awaiting) throw const FormatException('直播列表不完整');
    }
  }

  static String channelKey(String s) =>
      s.toUpperCase().replaceAll(RegExp(r'[\s\-]+'), '');
  static DateTime? _time(String? value) {
    final m = RegExp(
            r'^(\d{4})(\d\d)(\d\d)(\d\d)(\d\d)(\d\d)\s*([+-])?(\d\d)?(\d\d)?$')
        .firstMatch(value ?? '');
    if (m == null) return null;
    int n(int i) => int.parse(m[i] ?? '0');
    final delta = (n(8) * 60 + n(9)) * (m[7] == '-' ? -1 : 1);
    return DateTime.utc(n(1), n(2), n(3), n(4), n(5), n(6))
        .subtract(Duration(minutes: delta))
        .toLocal();
  }

  static Future<Map<String, List<String>>> guide(Uint8List bytes) async {
    final compressed = bytes.length > 2 && bytes[0] == 31 && bytes[1] == 139;
    final chunks = Stream<List<int>>.value(bytes);
    final out = BytesBuilder(copy: false);
    await for (final chunk
        in compressed ? chunks.transform(gzip.decoder) : chunks) {
      if (out.length + chunk.length > 16 * 1024 * 1024) {
        throw const FormatException('节目单过大');
      }
      out.add(chunk);
    }
    final body = utf8.decode(out.takeBytes());
    if (body.contains('<!ENTITY')) throw const FormatException('节目单无效');
    final root = XmlDocument.parse(body).rootElement;
    if (root.localName != 'tv') throw const FormatException('需要 XMLTV 节目单');
    final names = <String, Set<String>>{};
    final result = <String, List<String>>{};
    for (final channel in root.findElements('channel')) {
      final id = channel.getAttribute('id');
      if (id == null) continue;
      for (final n in [
        id,
        ...channel.findElements('display-name').map((e) => e.innerText)
      ]) {
        (names[channelKey(n)] ??= {}).add(id);
      }
    }
    final shows = <String, List<(DateTime, String)>>{};
    for (final item in root.findElements('programme')) {
      final id = item.getAttribute('channel'),
          title = item.getElement('title')?.innerText.trim();
      final start = _time(item.getAttribute('start'));
      if (id == null || title == null || start == null || title.isEmpty) {
        continue;
      }
      (shows[id] ??= []).add((start, title));
    }
    for (final e in names.entries) {
      if (e.value.length != 1) continue;
      final list = shows[e.value.single];
      if (list == null) continue;
      list.sort((a, b) => a.$1.compareTo(b.$1));
      result[e.key] = [
        for (final p in list) '${p.$1.toString().substring(5, 16)}    ${p.$2}'
      ];
    }
    return result;
  }
}
