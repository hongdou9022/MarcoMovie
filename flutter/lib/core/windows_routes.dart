import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'package:crypto/crypto.dart';
import 'models.dart';
import 'windows_episode_map.dart';
import 'work_aggregation.dart';

part 'windows_search.dart';

/// An automatic jump must have one playable target. The ordinal of a missing
/// episode is not an identifier, particularly after a source reorders its list.
class WindowsEpisodes {
  static final _opaque = RegExp(
      r'^local-[a-f0-9]{8}-[a-f0-9]{4}-3[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$');
  static bool isOpaque(String id) => _opaque.hasMatch(id);

  // Android LibraryWire.localEpisode uses UUID.nameUUIDFromBytes. Index is
  // only one input to that fingerprint; it is never a fallback by itself.
  static String localId(String vod, String label, int index) {
    final bytes = md5
        .convert(utf8.encode('$vod\n${label.trim()}\n$index'))
        .bytes
        .toList();
    bytes[6] = (bytes[6] & 15) | 48;
    bytes[8] = (bytes[8] & 63) | 128;
    final s = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
    return 'local-${s.substring(0, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}-${s.substring(16, 20)}-${s.substring(20)}';
  }

  static String caption(String id) {
    if (id.startsWith('local-')) return '分集待匹配';
    if (id == 'feature') return '正片';
    final date =
        RegExp(r'^d(\d{8})(?:-(a|b|extra|pure|full))?$').firstMatch(id);
    if (date != null) {
      const suffix = {
        'a': '上',
        'b': '下',
        'extra': '加更',
        'pure': '纯享',
        'full': '完整版'
      };
      return '${date[1]}${suffix[date[2]] ?? ''}';
    }
    return id.replaceFirstMapped(RegExp(r'^ep-(\d+)$'), (m) => '第${m[1]}集');
  }

  /// Reuse the current object if still present. After a refresh, only an
  /// unambiguous pair of label and address can stand in for that object.
  static int? playingIndex(List<CmsEpisode> episodes, CmsEpisode playing) {
    final same = episodes.indexOf(playing);
    if (same >= 0) {
      return episodes.lastIndexOf(playing) == same ? same : null;
    }
    if (playing.url.trim().isEmpty || playing.name.trim().isEmpty) return null;
    int? found;
    for (var i = 0; i < episodes.length; i++) {
      final candidate = episodes[i];
      if (candidate.name != playing.name || candidate.url != playing.url) {
        continue;
      }
      if (found != null) return null;
      found = i;
    }
    return found;
  }

  static String edition(String text) {
    final label = text.toLowerCase();
    return [
      if (RegExp(r"导演(?:剪辑)?版|導演(?:剪輯)?版|director[’'s ]*cut").hasMatch(label))
        'director',
      if (RegExp(r'加长版|加長版|extended\s*(?:cut|edition)').hasMatch(label))
        'extended',
      if (RegExp(r'沉浸版|沉浸式').hasMatch(label)) 'immersive',
      if (RegExp(r'加更|抢鲜版|抢先版').hasMatch(label)) 'bonus',
      if (RegExp(r'剪辑版|剪輯版').hasMatch(label)) 'edit',
      if (RegExp(r'番外').hasMatch(label)) 'extra',
      if (RegExp(r'特别篇|特別篇|特别版|特別版|\bsp\b|\bspecial\b').hasMatch(label))
        'special',
      if (RegExp(r'预告|預告|trailer').hasMatch(label)) 'trailer',
    ].join('/');
  }

  static String videoEdition(CmsVideo video) =>
      edition('${video.title} ${video.tag} ${video.remarks}');

  static bool sameVideo(CmsVideo saved, CmsVideo current,
      {int? season, bool mapped = false}) {
    if (videoEdition(saved) != videoEdition(current)) return false;
    final a = WorkAggregation.extractIdentity(saved);
    final b = WorkAggregation.extractIdentity(current);
    if (season != null &&
        (a.seasonNumber != null && a.seasonNumber != season ||
            b.seasonNumber != null && b.seasonNumber != season)) {
      return false;
    }
    final expected = season ?? a.seasonNumber;
    if (expected != null && expected > 1 && b.seasonNumber == null && !mapped) {
      return false;
    }
    // Only a confirmed range mapping can supply a missing season on a compilation.
    if (mapped && b.seasonNumber == null && a.seasonNumber != null) {
      return WorkAggregation.isSameWorkIdentity(a, b.refineWith(a));
    }
    if (season != null && a.seasonNumber == null && b.seasonNumber == season) {
      return WorkAggregation.isSameWorkIdentity(a.refineWith(b), b);
    }
    return WorkAggregation.isSameWorkIdentity(a, b);
  }

  static bool sameLine(String title, String previous, String candidate) {
    if (edition('$title $previous') != edition('$title $candidate')) {
      return false;
    }
    int? season(String text) =>
        WorkAggregation.extractIdentity(CmsVideo(id: '', title: '剧名 $text'))
            .seasonNumber;
    final expected = season(previous) ?? season(title);
    final next = season(candidate);
    return next == null || next == (expected ?? 1);
  }

  static String? coordinate(String raw) {
    final s = raw.trim().toLowerCase();
    if (s == 'feature' || s == '正片') return 'feature';
    final n = RegExp(
            r'^(?:s(\d{1,3})-?e|第\s*|ep(?:isode)?[- ]*)?(\d{1,6}|1000000)\s*[集话話期]?$')
        .firstMatch(s);
    if (n == null) {
      final tag = WindowsEpisodeMap.tag(s);
      return tag != null && tag.startsWith('s') && tag.contains('-e')
          ? coordinate(tag)
          : tag;
    }
    return 's${int.parse(n[1] ?? '1')}e${int.parse(n[2]!)}';
  }

  static int? find(CmsLine line, String label,
      {String mediaId = '', bool exactLabel = false}) {
    final id = coordinate(label);
    final found = <int>[];
    for (int i = 0; i < line.episodes.length; i++) {
      final e = line.episodes[i];
      if (e.url.trim().isEmpty) continue;
      if (mediaId.isNotEmpty &&
          WatchHistoryEntry.mediaIdentityForUrl(e.url) == mediaId) {
        if (id == null || e.nameIsGenerated || id == coordinate(e.name)) {
          return i;
        }
      }
      if (e.nameIsGenerated) continue;
      if (id != null
          ? id == coordinate(e.name)
          : exactLabel &&
              label.trim().isNotEmpty &&
              label.trim() == e.name.trim()) {
        found.add(i);
      }
    }
    return found.length == 1 ? found.single : null;
  }

  static (int, int)? resume(
      List<CmsLine> lines, WatchHistoryEntry h, int selected,
      {bool manual = false}) {
    final order = <int>{
      if (!manual) ...[
        for (int i = 0; i < lines.length; i++)
          if (h.lineId.isNotEmpty && h.lineId == lines[i].id) i,
        for (int i = 0; i < lines.length; i++)
          if (h.line.isNotEmpty && h.line == lines[i].name) i,
      ],
      selected,
      if (!manual) ...List.generate(lines.length, (i) => i)
    };
    for (final i in order) {
      final line = lines[i];
      if (!sameLine(h.title, h.line, line.name)) continue;
      final same =
          h.lineId.isNotEmpty ? h.lineId == line.id : h.line == line.name;
      if (isOpaque(h.episode)) {
        for (var j = 0; j < line.episodes.length; j++) {
          final e = line.episodes[j];
          if (!e.nameIsGenerated &&
              e.name.trim().isNotEmpty &&
              e.url.trim().isNotEmpty &&
              localId(h.id, e.name, j) == h.episode) {
            return (i, j);
          }
        }
        continue;
      }
      final index = find(line, h.episode,
          mediaId: same ? h.effectiveMediaId : '', exactLabel: same);
      if (index != null) return (i, index);
    }
    return null;
  }
}

typedef RouteRow = Map<String, dynamic>;
String _digest(String text) =>
    sha256.convert(utf8.encode(text)).toString().substring(0, 24);

/// Only locally hashed media and network identifiers are retained.
class WindowsRoutes {
  static final owners = Expando<WindowsRoutes>();
  late final searchBook = WindowsSearchBook(this);
  String _network = '';
  String get network => _network;
  set network(String value) {
    if (_network != value) searchBook.invalidate();
    _network = value;
  }

  List<RouteRow> samples = [];
  Future<void> Function(Map<String, dynamic>)? save;
  Future<void>? _flushing;
  bool _dirty = false;
  int _epoch = 0;
  static Future<String> fingerprint() async {
    try {
      final adapters =
          await NetworkInterface.list(type: InternetAddressType.any);
      final active = [
        for (final a in adapters)
          for (final ip in a.addresses)
            if (!ip.isLoopback && !ip.isLinkLocal) '${a.index}/${ip.address}'
      ]..sort();
      if (active.isNotEmpty) return _digest(active.join('|'));
    } catch (_) {}
    return '';
  }

  Future<void> refresh() async {
    final epoch = ++_epoch;
    final current = await fingerprint();
    if (epoch == _epoch) network = current;
  }

  Iterable<RouteRow> get visible =>
      samples.where((s) => s['network'] == network);
  Future<void> reset(String site) async {
    samples.removeWhere((e) => e['network'] == network && e['site'] == site);
    await _flush();
  }

  Future<void> _flush() {
    _dirty = true;
    return _flushing ??= Future<void>.microtask(() async {
      try {
        while (_dirty) {
          _dirty = false;
          await save?.call(
              {'samples': samples.toList(), 'searchStats': searchBook.dump()});
        }
      } catch (_) {
        // Local measurements must never prevent a search or playback.
      } finally {
        _flushing = null;
      }
    });
  }

  void observe(String started, String site,
      {CmsLine? line,
      String vod = '',
      String episode = '',
      int? search,
      int? frame,
      int height = 0,
      bool failure = false,
      bool stall = false}) {
    if (started.isEmpty || started != network || !site.startsWith('ct@')) {
      return;
    }
    final row = <String, dynamic>{
      'network': network,
      'site': site,
      't': DateTime.now().millisecondsSinceEpoch,
      if (search != null) 'search': search,
      if (line != null) ...{
        'line': _digest(line.id.isEmpty ? line.name : line.id),
        'film': _digest(vod),
        'episode': _digest(episode),
        if (frame != null) 'frame': frame,
        'height': height,
        'failure': failure,
        'stall': stall
      }
    };
    samples.insert(0, row);
    if (search != null) {
      int n = 0;
      samples.removeWhere((r) =>
          r['search'] != null &&
          r['site'] == site &&
          r['network'] == network &&
          ++n > 8);
    }
    if (samples.length > 600) samples.length = 600;
    unawaited(_flush());
  }

  int score(String site,
      {CmsLine? line, String vod = '', String episode = ''}) {
    final key =
        line == null ? '' : _digest(line.id.isEmpty ? line.name : line.id);
    final film = _digest(vod), ep = _digest(episode);
    final cutoff = DateTime.now().millisecondsSinceEpoch - 14 * 86400000;
    final local = visible.where((s) => s['site'] == site && s['t'] >= cutoff);
    final matches = local
        .where(
            (s) => s.containsKey('line') && (line == null || s['line'] == key))
        .take(24);
    double total = 50, weight = 1;
    int failures = 0;
    bool streak = true;
    for (final s in matches) {
      final w = s['film'] != film
          ? 1.0
          : s['episode'] == ep
              ? 5.0
              : 2.0;
      if (s['failure'] == true) {
        if (streak) failures++;
        weight += w;
        continue;
      }
      if (s['stall'] == true) {
        total += w * 22;
        weight += w;
        continue;
      }
      streak = false;
      final fast = (1 - (s['frame'] as int) / 10000).clamp(0.0, 1.0);
      final sharp = min(1, (s['height'] as int) / 1080);
      total += w * (24 + fast * 42 + sharp * 34);
      weight += w;
    }
    final search = local
        .where((s) => s.containsKey('search'))
        .firstOrNull?['search'] as int?;
    final adjustment =
        search == null ? 0 : ((2000 - search) / 700).clamp(-4, 2);
    return (total / weight + adjustment - min(36, failures * 15))
        .round()
        .clamp(0, 100);
  }

  List<int> rank(String site, String vod, List<CmsLine> lines, List<int> order,
      {String? episode}) {
    final scores = <int, int>{
      for (final i in order)
        i: score(site,
            line: lines[i],
            vod: vod,
            episode: episode ?? lines[i].episodes.firstOrNull?.name ?? '')
    };
    final ranked = List.of(order);
    ranked.sort((a, b) {
      final delta = scores[b]!.compareTo(scores[a]!);
      return delta == 0 ? order.indexOf(a).compareTo(order.indexOf(b)) : delta;
    });
    return ranked;
  }
}

class WindowsRouteAttempt {
  WindowsRouteAttempt(this.routes, this.site, this.vod, this.line, this.episode)
      : network = routes.network;
  final WindowsRoutes routes;
  final String site, vod, episode, network;
  final CmsLine line;
  final clock = Stopwatch()..start();
  bool ready = false, failed = false;
  int? stalledAt;
  void frame(int width, int height) {
    if (ready || failed || min(width, height) <= 0) return;
    ready = true;
    routes.observe(network, site,
        line: line,
        vod: vod,
        episode: episode,
        frame: clock.elapsedMilliseconds,
        height: min(width, height));
  }

  void buffering(bool value) {
    if (!ready || failed) return;
    if (value) {
      stalledAt ??= clock.elapsedMilliseconds;
      return;
    }
    final start = stalledAt;
    stalledAt = null;
    if (start != null && clock.elapsedMilliseconds - start >= 1200) {
      routes.observe(network, site,
          line: line, vod: vod, episode: episode, stall: true);
    }
  }

  void fail() {
    if (failed) return;
    failed = true;
    routes.observe(network, site,
        line: line, vod: vod, episode: episode, failure: true);
  }
}
