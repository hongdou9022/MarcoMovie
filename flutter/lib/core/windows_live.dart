import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:xml/xml.dart';
import 'package:crypto/crypto.dart';
import 'models.dart';
import 'source_playback.dart';

typedef WindowsProgram = ({DateTime start, DateTime? end, String title});
typedef WindowsGuide = Map<String, List<WindowsProgram>>;
typedef GuideInput = ({Uint8List bytes, String channel, DateTime day});

class WindowsLive {
  static bool managed(LiveSource source) =>
      source.subscriptionId.startsWith('cloudtv-managed:');

  static String signature(String key, String url, Map<String, String> headers) {
    final keys = headers.keys.toList()..sort();
    return sha256
        .convert(utf8.encode(jsonEncode([
          key,
          url,
          for (final k in keys) [k, headers[k]]
        ])))
        .toString();
  }

  static LiveSource? aggregate(List<LiveSource> sources, String subscription) {
    if (sources.length < 2) return null;
    final members = [
      for (final source in sources.take(6))
        signature(source.subscriptionId, source.url, source.headers)
    ]..sort();
    final id = sha256.convert(utf8.encode(jsonEncode(members)));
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

  static DateTime? _jsonTime(Object? v, DateTime day) {
    if (v == null) return null;
    final s = v.toString().trim();
    if (RegExp(r'^\d{10}(?:\d{3})?$').hasMatch(s)) {
      return DateTime.fromMillisecondsSinceEpoch(
          int.parse(s) * (s.length == 10 ? 1000 : 1));
    }
    final m = RegExp(r'^(\d{1,2}):(\d{2})(?::(\d\d))?$').firstMatch(s);
    if (m != null) {
      final h = int.parse(m[1]!),
          min = int.parse(m[2]!),
          sec = int.parse(m[3] ?? '0');
      if (h > 24 || min > 59 || sec > 59 || h == 24 && (min + sec != 0))
        return null;
      return DateTime(day.year, day.month, day.day, h, min, sec);
    }
    if (RegExp(r'^\d{14}$').hasMatch(s)) return _time(s);
    return DateTime.tryParse(s)?.toLocal();
  }

  static List<WindowsProgram> _sorted(List<WindowsProgram> rows) {
    rows.sort((a, b) => a.start.compareTo(b.start));
    for (var i = 0; i < rows.length - 1; i++) {
      final p = rows[i];
      if (p.end == null &&
          rows[i + 1].start.isAfter(p.start) &&
          rows[i + 1].start.difference(p.start) <= const Duration(days: 1)) {
        rows[i] = (start: p.start, end: rows[i + 1].start, title: p.title);
      }
    }
    return rows;
  }

  static WindowsGuide _jsonGuide(Object? root, DateTime day, String channel) {
    const lists = ['epg_data', 'data', 'list', 'programs', 'epg'];
    final result = <String, List<WindowsProgram>>{};
    final collisions = <String>{};
    bool add(Object? value, String name, DateTime date) {
      var entries = value;
      for (var level = 0; level < 2 && entries is Map; level++) {
        final item = entries;
        final rawDate = item['date']?.toString() ?? '';
        date = DateTime.tryParse(rawDate) ?? date;
        name =
            (item['channel_name'] ?? item['channel'] ?? name).toString().trim();
        entries = null;
        for (final field in lists) {
          if (item[field] is List || item[field] is Map) {
            entries = item[field];
            break;
          }
        }
      }
      if (entries is! List || name.isEmpty) return false;
      final rows = <WindowsProgram>[];
      for (final item in entries.whereType<Map>()) {
        final title = (item['title'] ??
                item['name'] ??
                item['program'] ??
                item['t'] ??
                '')
            .toString()
            .trim();
        final d = DateTime.tryParse('${item['date']}') ?? date;
        final start = _jsonTime(
            item['start'] ??
                item['start_time'] ??
                item['starttime'] ??
                item['startTime'] ??
                item['s'],
            d);
        var end = _jsonTime(
            item['end'] ??
                item['stop'] ??
                item['end_time'] ??
                item['endtime'] ??
                item['endTime'] ??
                item['e'],
            d);
        if (start == null || title.isEmpty) continue;
        if (end != null &&
            end.isBefore(start) &&
            start.difference(end) <= const Duration(days: 1)) {
          end = DateTime(end.year, end.month, end.day + 1, end.hour, end.minute,
              end.second);
        }
        if (end != null && !end.isAfter(start)) continue;
        rows.add((start: start, end: end, title: title));
      }
      if (entries.isNotEmpty && rows.isEmpty)
        throw const FormatException('节目单条目无效');
      final key = channelKey(name);
      if (result.containsKey(key)) collisions.add(key);
      result[key] = _sorted(rows);
      return true;
    }

    if (!add(root, channel, day)) {
      if (root is! Map) throw const FormatException('节目单格式无效');
      for (final entry in root.entries) {
        if (entry.value is Map || entry.value is List)
          add(entry.value, entry.key.toString(), day);
      }
    }
    if (result.isEmpty) throw const FormatException('无法识别节目单');
    result.removeWhere((k, _) => collisions.contains(k));
    return result;
  }

  static Future<WindowsGuide> guide(GuideInput input) async {
    final bytes = input.bytes;
    final compressed = bytes.length > 2 && bytes[0] == 31 && bytes[1] == 139;
    final chunks = Stream<List<int>>.value(bytes);
    final out = BytesBuilder(copy: false);
    await for (final chunk
        in compressed ? chunks.transform(gzip.decoder) : chunks) {
      if (out.length + chunk.length > 16 * 1024 * 1024)
        throw const FormatException('节目单过大');
      out.add(chunk);
    }
    final body = utf8.decode(out.takeBytes()).trim();
    if (body.startsWith('{') || body.startsWith('[')) {
      return _jsonGuide(jsonDecode(body), input.day, input.channel);
    }
    if (body.contains('<!ENTITY')) throw const FormatException('节目单无效');
    final root = XmlDocument.parse(body).rootElement;
    if (root.localName != 'tv') throw const FormatException('需要 XMLTV 节目单');
    final names = <String, Set<String>>{};
    final shows = <String, List<WindowsProgram>>{};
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
    for (final item in root.findElements('programme')) {
      final id = item.getAttribute('channel'),
          title = item.getElement('title')?.innerText.trim();
      final start = _time(item.getAttribute('start'));
      final end = _time(item.getAttribute('stop'));
      if (id == null ||
          title == null ||
          start == null ||
          title.isEmpty ||
          end != null && !end.isAfter(start)) continue;
      (names[channelKey(id)] ??= {}).add(id);
      (shows[id] ??= []).add((start: start, end: end, title: title));
    }
    for (final list in shows.values) {
      _sorted(list);
    }
    return {
      for (final e in names.entries)
        if (e.value.length == 1 && shows.containsKey(e.value.single))
          e.key: shows[e.value.single]!
    };
  }

  static String endpoint(String template, String channel, DateTime day) {
    final ymd = day.toIso8601String().substring(0, 10);
    final value = template
        .replaceAll(RegExp('%7b', caseSensitive: false), '{')
        .replaceAll(RegExp('%7d', caseSensitive: false), '}')
        .replaceAll(
            RegExp(r'\{(?:channel|name|tvg[-_]?name)\}', caseSensitive: false),
            Uri.encodeComponent(channel))
        .replaceAll(RegExp(r'\{(?:date|day)\}', caseSensitive: false), ymd);
    final uri = Uri.tryParse(value);
    if (uri == null ||
        !['http', 'https'].contains(uri.scheme) ||
        uri.host.isEmpty ||
        uri.userInfo.isNotEmpty) throw const FormatException('无效的节目单地址');
    if (RegExp(r'/diyp(?:/|$)', caseSensitive: false).hasMatch(uri.path) ||
        uri.queryParameters.containsKey('ch')) {
      return uri.replace(queryParameters: {
        ...uri.queryParameters,
        'ch': channel,
        'date': ymd
      }).toString();
    }
    return uri.toString();
  }

  static int days(CmsEpisode stream) =>
      (int.tryParse(stream.windowsGuide['catchup-days'] ?? '') ?? 7)
          .clamp(1, 14);

  static CmsEpisode? replay(
      CmsEpisode stream, WindowsProgram program, DateTime now) {
    final start = program.start;
    final stop = program.end ?? start.add(const Duration(hours: 1));
    if (start.millisecondsSinceEpoch <= 0 ||
        stop.isAfter(now) ||
        !stop.isAfter(start) ||
        start.isBefore(now.subtract(Duration(days: days(stream))))) return null;
    final base = Uri.tryParse(stream.url);
    if (base == null ||
        !['https', 'http'].contains(base.scheme) ||
        base.host.isEmpty) return null;
    final mode = stream.windowsGuide['catchup']?.trim().toLowerCase() ?? '';
    var src = stream.windowsGuide['catchup-source'] ?? '';
    var append = mode == 'append';
    final b = start.millisecondsSinceEpoch ~/ 1000,
        e = stop.millisecondsSinceEpoch ~/ 1000;
    if (src.isEmpty) {
      if (mode == 'flussonic') {
        final path = base.path.replaceFirst(
            RegExp(r'/(?:index|video|playlist)\.m3u8$'),
            '/timeshift_abs-$b.m3u8');
        if (path != base.path) src = base.replace(path: path).toString();
      }
      if (src.isEmpty) {
        if (mode != 'shift' && mode != 'flussonic') return null;
        src = '?utc=$b&lutc=$e';
        append = true;
      }
    }
    String two(int n) => n.toString().padLeft(2, '0');
    Map<String, String> parts(DateTime t) => {
          'yyyy': '${t.year}',
          'MM': two(t.month),
          'dd': two(t.day),
          'HH': two(t.hour),
          'mm': two(t.minute),
          'ss': two(t.second)
        };
    final values = {
      'start': '$b',
      'utc': '$b',
      'end': '$e',
      'utcend': '$e',
      'duration': '${(e - b).clamp(60, 86400 * 14)}',
      'Y': '${start.year}',
      'm': two(start.month),
      'd': two(start.day),
      'H': two(start.hour),
      'M': two(start.minute),
      'S': two(start.second)
    };
    var rendered =
        src.replaceAllMapped(RegExp(r'\$\{\(([be])\)([^}]+)\}'), (m) {
      final t = m[1] == 'e' ? stop : start;
      if (m[2]!.toLowerCase() == 'timestamp')
        return '${t.millisecondsSinceEpoch ~/ 1000}';
      final fields = parts(t);
      return m[2]!.replaceAllMapped(
          RegExp('yyyy|MM|dd|HH|mm|ss'), (v) => fields[v[0]]!);
    });
    rendered = rendered.replaceAllMapped(
        RegExp(r'\$?\{(\w+)\}'), (m) => values[m[1]] ?? m[0]!);
    if (RegExp(r'[{}\r\n\\]').hasMatch(rendered)) return null;
    if (append || rendered.startsWith('?') || rendered.startsWith('&')) {
      final suffix = rendered.replaceFirst(RegExp(r'^[?&]'), '');
      rendered = '${base.removeFragment()}${base.hasQuery ? "&" : "?"}$suffix';
    }
    final target = base.resolveUri(Uri.tryParse(rendered) ?? base);
    if (!['http', 'https'].contains(target.scheme) ||
        target.host.isEmpty ||
        target.userInfo.isNotEmpty ||
        target == base) return null;
    return CmsEpisode(
        name: program.title,
        url: target.toString(),
        headers: SourcePlayback.headersForOrigin(stream.headers, base, target));
  }
}
