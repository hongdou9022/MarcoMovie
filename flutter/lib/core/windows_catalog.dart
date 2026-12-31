import 'dart:convert';
import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import 'artwork/hero_artwork_coordinator.dart';
import 'cms_parser.dart';
import 'models.dart';
import 'windows_routes.dart';
import 'windows_ratings.dart';
import 'windows_live.dart';

/// The device snapshot is separate from manual imports, backups and LAN sync.
class WindowsCatalog {
  WindowsCatalog(this.owner);
  final String owner;
  final routes = WindowsRoutes();
  String get subscription => 'cloudtv-managed:$owner';
  String get prefix => 'ct@$owner@';
  CmsConfig config = const CmsConfig();
  String? etag, body;
  final seen = <String, String>{};
  final aliases = <String, String>{};
  LiveSource? aggregate;
  final liveInfo = <String, Map>{};
  final drives = <String, String>{};
  void Function()? onDrivesChanged;
  TmdbUserConfig tmdb = const TmdbUserConfig(enabled: false);
  Map<String, bool> ratings = {};
  final ratingProvider = ValueNotifier<WindowsRatings?>(null);
  WindowsRatings? get scores => ratingProvider.value;
  String driveStatus = '未读取，使用本机授权';
  String mediaStatus = '尚未取得网站配置';
  static bool managed(CmsSite s) =>
      s.subscriptionId.startsWith('cloudtv-managed:');
  static bool isLine(String key) =>
      RegExp(r'^ct_[a-zA-Z0-9_-]{1,128}$').hasMatch(key);

  LiveSource? liveById(String id) {
    if (aggregate?.subscriptionId == id) return aggregate;
    return config.lives.where((s) => s.subscriptionId == id).firstOrNull;
  }

  bool ownsLive(LiveSource source) =>
      identical(liveById(source.subscriptionId), source);

  void replace(String raw, String? tag) {
    if (raw == body) {
      etag = tag;
      return;
    }
    final root = jsonDecode(raw) as Map;
    final sites = root['sites'] as List;
    final lives = (root['lives'] ?? const []) as List;
    final keys = <String>{};
    for (final x in [...sites, ...lives]) {
      if (x is! Map ||
          x['key'] is! String ||
          !isLine(x['key']) ||
          !keys.add(x['key']) ||
          x['name'] is! String ||
          x['name'].trim().isEmpty) {
        throw const FormatException('线路身份无效');
      }
    }
    final parsed = sites.isEmpty && lives.isEmpty
        ? const CmsConfig()
        : CmsParser.parseConfig(raw,
            subscriptionId: subscription, defaultGroup: 'CloudTV');
    if (parsed.sites.length != sites.length ||
        parsed.lives.length != lives.length ||
        parsed.sites
            .any((s) => !keys.contains(s.key) || s.isEffectivelyPrivate) ||
        parsed.lives.any((s) => !s.supported || s.isEffectivelyPrivate)) {
      throw const FormatException('目录不完整');
    }
    final next = <String, String>{};
    final verified = <String, String>{};
    final claimed = <String>{};
    for (final item in sites.cast<Map>()) {
      final key = item['key'] as String;
      final signature = sha256
          .convert(utf8.encode(jsonEncode([
            for (final field in [
              'type',
              'api',
              'jar',
              'ext',
              'playUrl',
              'header',
              'headers',
              'parse',
              'jx'
            ])
              item[field],
            root['spider'],
          ])))
          .toString();
      next[key] = signature;
      for (final alt in (item['ctAlternates'] ?? const []) as List) {
        if (alt is! String ||
            !isLine(alt) ||
            keys.contains(alt) ||
            !claimed.add(alt)) {
          throw const FormatException('备用线路冲突');
        }
        if (seen[alt] == signature) verified[alt] = key;
      }
    }
    final details = <String, Map>{};
    final liveSources = <LiveSource>[];
    for (var i = 0; i < lives.length; i++) {
      final item = lives[i] as Map;
      final source = parsed.lives[i];
      final uri = Uri.parse(source.url);
      if (!const {'https', 'http'}.contains(uri.scheme) ||
          uri.host.isEmpty ||
          uri.userInfo.isNotEmpty ||
          uri.hasFragment ||
          uri.hasQuery ||
          source.plugin != null) {
        throw const FormatException('直播地址无效');
      }
      final headers = <String, String>{
        for (final field in const {
          'ua': 'User-Agent',
          'referer': 'Referer',
          'origin': 'Origin'
        }.entries)
          if (item[field.key] is String &&
              !RegExp(r'[\r\n]').hasMatch(item[field.key]))
            field.value: item[field.key],
      };
      final key = '$subscription:${item['key']}';
      final id = '$key:${WindowsLive.signature(key, source.url, headers)}';
      details[id] = item;
      liveSources.add(source.copyWith(subscriptionId: id, headers: headers));
    }
    config = CmsConfig(
        sites: [
          for (final site in parsed.sites)
            site.copyWith(key: '$prefix${site.key}', searchable: true)
        ],
        lives: liveSources,
        parses: parsed.parses,
        rules: parsed.rules,
        ads: parsed.ads,
        spider: parsed.spider);
    for (final site in config.sites) {
      WindowsRoutes.owners[site] = routes;
    }
    routes.searchBook.invalidate();
    body = raw;
    etag = tag;
    aggregate = WindowsLive.aggregate(liveSources, subscription);
    if (aggregate != null) details[aggregate!.subscriptionId] = const {};
    liveInfo
      ..clear()
      ..addAll(details);
    aliases
      ..clear()
      ..addAll(verified);
    seen.addAll(next);
  }

  void applyDrives(Map data) {
    if (data['schemaVersion'] != 1 || data['revision'] is! int) {
      throw const FormatException();
    }
    final values = Map<String, String>.from(data['drives'] as Map);
    if (values.values
        .any((v) => !RegExp(r'^[\x20-\x7e]{10,8192}$').hasMatch(v))) {
      throw const FormatException();
    }
    final changed = values.length != drives.length ||
        values.entries.any((e) => drives[e.key] != e.value);
    drives
      ..clear()
      ..addAll(values);
    if (changed) {
      if (onDrivesChanged != null) {
        onDrivesChanged!();
      } else {
        routes.searchBook.invalidate();
      }
    }
    driveStatus = values.isEmpty
        ? '网站未配置，使用本机授权'
        : '网站优先 · ${values.keys.join('、')}，其他使用本机授权';
  }

  void applyMedia(Map data, {RatingRead? read}) {
    if (data['schemaVersion'] != 1 || data['revision'] is! int) {
      throw const FormatException();
    }
    final t = data['tmdb'] as Map;
    String proxy(String field, String fallback) {
      final raw = t[field] ?? '';
      if (raw == '') return fallback;
      final u = Uri.parse(raw);
      if (u.scheme != 'https' ||
          u.host.isEmpty ||
          u.userInfo.isNotEmpty ||
          u.hasQuery ||
          u.hasFragment) {
        throw const FormatException();
      }
      return raw;
    }

    final next = TmdbUserConfig(
        enabled: t['mode'] == 'enabled',
        apiKey: t['mode'] == 'enabled' ? t['apiKey'] : '',
        apiBaseUrl: proxy('apiProxy', TmdbUserConfig.defaultApiBaseUrl),
        imageBaseUrl: proxy('imageProxy', TmdbUserConfig.defaultImageBaseUrl),
        language: const {'zh-CN', 'zh-TW', 'en-US'}.contains(t['language'])
            ? t['language']
            : 'zh-CN');
    final flags = Map<String, bool>.from(data['ratings'] ?? {});
    final String key =
        data['mdblist']?['mode'] == 'enabled' ? data['mdblist']['apiKey'] : '';
    tmdb = next;
    ratings = flags;
    ratingProvider.value = WindowsRatings(next, key, flags, read: read);
    mediaStatus = [
      tmdb.isConfigured ? '管理员提供 TMDB · ${tmdb.language}' : '管理员未开启 TMDB',
      if (key.isNotEmpty) 'MDBList 已启用'
    ].join(' · ');
  }
}
