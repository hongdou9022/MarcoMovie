// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:collection';
import 'dart:convert';
import 'dart:io';

import 'package:http/http.dart' as http;

import 'cms_parser.dart';
import 'csp_bridge.dart';
import 'models.dart';
import 'resilient_http_client.dart';
import 'storage_service.dart';

/// Active global search mode (`订阅源搜索` vs `盘搜`).
enum PanSearchMode {
  subscription('subscription'),
  panSearch('pan');

  final String wireValue;
  const PanSearchMode(this.wireValue);

  static PanSearchMode fromWire(String? raw) {
    final normalized = (raw ?? '').trim().toLowerCase();
    if (normalized == 'pan' || normalized == 'pan_search' || normalized == 'pansou') {
      return PanSearchMode.panSearch;
    }
    return PanSearchMode.subscription;
  }
}

/// Self-hosted or public PanSou (`/api/search`) service configuration.
class PanSouInstance {
  final String id;
  final String name;
  final String baseUrl;
  /// Optional Bearer JWT token or `username:password` credentials for `/api/auth/login`.
  final String auth;
  /// Optional cloud drive type filter (e.g. `['quark', 'ali', 'baidu', 'uc']`). Empty = all.
  final List<String> cloudTypes;
  final bool enabled;

  const PanSouInstance({
    required this.id,
    required this.name,
    required this.baseUrl,
    this.auth = '',
    this.cloudTypes = const <String>[],
    this.enabled = true,
  });

  PanSouInstance copyWith({
    String? id,
    String? name,
    String? baseUrl,
    String? auth,
    List<String>? cloudTypes,
    bool? enabled,
  }) {
    return PanSouInstance(
      id: id ?? this.id,
      name: name ?? this.name,
      baseUrl: baseUrl ?? this.baseUrl,
      auth: auth ?? this.auth,
      cloudTypes: cloudTypes ?? this.cloudTypes,
      enabled: enabled ?? this.enabled,
    );
  }

  Map<String, dynamic> toJson() => <String, dynamic>{
        'id': id,
        'name': name,
        'baseUrl': baseUrl,
        'auth': auth,
        'cloudTypes': cloudTypes,
        'enabled': enabled,
      };

  factory PanSouInstance.fromJson(Map<String, dynamic> json) {
    final rawUrl = (json['baseUrl'] ?? json['url'] ?? json['api'] ?? '')
        .toString()
        .trim();
    final normUrl = PanSearchHub.normalizePanSouBaseUrl(rawUrl);
    final rawName = (json['name'] ?? json['title'] ?? '').toString().trim();
    final rawId = (json['id'] ?? json['key'] ?? '').toString().trim();
    final rawTypes = json['cloudTypes'] ?? json['cloud_types'];
    final types = <String>[];
    if (rawTypes is List) {
      for (final entry in rawTypes) {
        final t = entry.toString().trim().toLowerCase();
        if (t.isNotEmpty && !types.contains(t)) types.add(t);
      }
    } else if (rawTypes is String && rawTypes.trim().isNotEmpty) {
      for (final part in rawTypes.split(RegExp(r'[,;\s]+'))) {
        final t = part.trim().toLowerCase();
        if (t.isNotEmpty && !types.contains(t)) types.add(t);
      }
    }
    return PanSouInstance(
      id: rawId.isNotEmpty ? rawId : PanSearchHub.generateId('ps'),
      name: rawName.isNotEmpty
          ? rawName
          : (Uri.tryParse(normUrl)?.host.isNotEmpty == true
              ? 'PanSou (${Uri.parse(normUrl).host})'
              : 'PanSou'),
      baseUrl: normUrl,
      auth: (json['auth'] ?? json['token'] ?? '').toString().trim(),
      cloudTypes: List<String>.unmodifiable(types),
      enabled: json['enabled'] != false,
    );
  }

  CmsSite toVirtualSite() => CmsSite(
        key: 'pansou_$id',
        name: name.trim().isEmpty ? 'PanSou' : name.trim(),
        type: 4,
        api: 'pansou://$id',
        searchable: true,
        ext: jsonEncode(toJson()),
        group: '盘搜',
        subscriptionId: 'pan_hub',
      );
}

/// User-defined HTTP GET/POST pan-search API configuration.
class CustomPanApi {
  final String id;
  final String name;
  final String url;
  final String method;
  final Map<String, String> headers;
  final String bodyTemplate;
  final bool enabled;

  const CustomPanApi({
    required this.id,
    required this.name,
    required this.url,
    this.method = 'GET',
    this.headers = const <String, String>{},
    this.bodyTemplate = '',
    this.enabled = true,
  });

  CustomPanApi copyWith({
    String? id,
    String? name,
    String? url,
    String? method,
    Map<String, String>? headers,
    String? bodyTemplate,
    bool? enabled,
  }) {
    return CustomPanApi(
      id: id ?? this.id,
      name: name ?? this.name,
      url: url ?? this.url,
      method: method ?? this.method,
      headers: headers ?? this.headers,
      bodyTemplate: bodyTemplate ?? this.bodyTemplate,
      enabled: enabled ?? this.enabled,
    );
  }

  Map<String, dynamic> toJson() => <String, dynamic>{
        'id': id,
        'name': name,
        'url': url,
        'method': method.toUpperCase() == 'POST' ? 'POST' : 'GET',
        'headers': headers,
        'bodyTemplate': bodyTemplate,
        'enabled': enabled,
      };

  factory CustomPanApi.fromJson(Map<String, dynamic> json) {
    final rawUrl = (json['url'] ?? json['api'] ?? '').toString().trim();
    final rawName = (json['name'] ?? json['title'] ?? '').toString().trim();
    final rawId = (json['id'] ?? json['key'] ?? '').toString().trim();
    final rawMethod =
        (json['method'] ?? 'GET').toString().trim().toUpperCase();
    final parsedHeaders = <String, String>{};
    final rawHeaders = json['headers'];
    if (rawHeaders is Map) {
      for (final entry in rawHeaders.entries) {
        final k = entry.key.toString().trim();
        final v = entry.value.toString().trim();
        if (k.isNotEmpty && v.isNotEmpty) {
          parsedHeaders[k] = v;
        }
      }
    } else if (rawHeaders is String && rawHeaders.trim().isNotEmpty) {
      parsedHeaders.addAll(PanSearchHub.parseHeaderInput(rawHeaders));
    }
    return CustomPanApi(
      id: rawId.isNotEmpty ? rawId : PanSearchHub.generateId('api'),
      name: rawName.isNotEmpty
          ? rawName
          : (Uri.tryParse(rawUrl)?.host.isNotEmpty == true
              ? '自定义盘搜 (${Uri.parse(rawUrl).host})'
              : '自定义盘搜'),
      url: rawUrl,
      method: rawMethod == 'POST' ? 'POST' : 'GET',
      headers: Map<String, String>.unmodifiable(parsedHeaders),
      bodyTemplate:
          (json['bodyTemplate'] ?? json['body'] ?? '').toString().trim(),
      enabled: json['enabled'] != false,
    );
  }

  CmsSite toVirtualSite() => CmsSite(
        key: 'panapi_$id',
        name: name.trim().isEmpty ? '自定义盘搜' : name.trim(),
        type: 4,
        api: 'panapi://$id',
        searchable: true,
        ext: jsonEncode(toJson()),
        headers: headers,
        group: '盘搜',
        subscriptionId: 'pan_hub',
      );
}

/// Unified Pan-Search (`盘搜`) classifier, store helper, HTTP executor, and
/// universal cloud-share response parser for Windows / Flutter.
class PanSearchHub {
  static const int maxResponseBytes = 4 * 1024 * 1024;
  static const int maxRedirects = 5;
  static const int maxParsedItems = 200;
  static const int _maxCachedVideos = 600;
  static const int _maxConfiguredEntries = 64;
  static int _idCounter = 0;

  static final LinkedHashMap<String, CmsVideo> _detailVideoCache =
      LinkedHashMap<String, CmsVideo>();
  static final Map<String, ({String token, DateTime expiresAt})> _jwtCache =
      <String, ({String token, DateTime expiresAt})>{};

  static const Set<String> _dedicatedGuardAdapters = <String>{
    'seedhub-v1',
    'szps-v1',
    'ypanso-v1',
    'bpanso-v1',
    'kkss-v1',
    'uuss-v1',
  };

  static const List<String> _dedicatedApiOrKeyTokens = <String>[
    'pansou',
    'pansearch',
    'pan_search',
    's_zps',
    'szps',
    'seedhub',
    'juju',
    'ypanso',
    'bpanso',
    'kkss',
    'uuss',
    'yiso',
    'panhunt',
    'aipanso',
    'pikasou',
    'qianfan',
    'hunhepan',
    'xiaozhitiao',
    'xzys',
    'panyq',
    'misou',
    'miaosou',
    'upyunso',
    'alipansou',
    'qupansou',
    'pan666',
    'tgsearch',
    'tgsou',
    'tg_search',
    'pan131',
    'kuake_so',
    'quarkso',
    'baiduso',
    'ucso',
    'soai',
    'sokaka',
    'wexxiaopan',
  ];

  static const List<String> _dedicatedNameTokens = <String>[
    '盘搜',
    '搜盘',
    '云盘搜',
    '网盘搜',
    '聚剧',
    '四盘',
    '易搜',
    '云搜',
    '趣盘搜',
    '爱盘搜',
    '米搜',
    '秒搜',
    '皮卡搜',
    '千帆',
    '大盘搜',
    '混合盘',
    '小纸条',
    '盘友圈',
    '百搜',
    '夸克搜',
    '阿里搜',
    '百度搜',
    'uc搜',
    '天翼搜',
    '115搜',
    'tg搜',
    'tg搜索',
    '电报搜',
    '频道搜',
    '聚合盘',
    '种子搜',
    '咔咔搜',
    '找盘',
    '小盘搜',
  ];

  static const List<({String code, String label})> supportedCloudFilterOptions =
      <({String code, String label})>[
    (code: 'quark', label: '夸克网盘'),
    (code: 'uc', label: 'UC网盘'),
    (code: 'ali', label: '阿里云盘'),
    (code: 'baidu', label: '百度网盘'),
    (code: '115', label: '115网盘'),
    (code: 'tianyi', label: '天翼云盘'),
    (code: 'xunlei', label: '迅雷云盘'),
    (code: '123', label: '123云盘'),
    (code: 'pikpak', label: 'PikPak'),
  ];

  static String generateId(String prefix) {
    final now = DateTime.now().microsecondsSinceEpoch;
    _idCounter = (_idCounter + 1) & 0xFFFFF;
    return '${prefix}_${now.toRadixString(36)}_${_idCounter.toRadixString(36)}';
  }

  static String siteSelectionKey(CmsSite site) =>
      '${site.subscriptionId.trim()}:${site.key.trim()}';

  /// Normalizes a PanSou base URL (stripping trailing `/api/search` or `/`).
  static String normalizePanSouBaseUrl(String raw) {
    var trimmed = raw.trim();
    if (trimmed.isEmpty) return '';
    if (!trimmed.contains('://')) {
      trimmed = 'http://$trimmed';
    }
    final uri = Uri.tryParse(trimmed);
    if (uri == null ||
        (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.trim().isEmpty) {
      return '';
    }
    var path = uri.path.trim();
    path = path.replaceAll(RegExp(r'/+$'), '');
    if (path.toLowerCase().endsWith('/api/search')) {
      path = path.substring(0, path.length - '/api/search'.length);
    } else if (path.toLowerCase().endsWith('/api')) {
      path = path.substring(0, path.length - '/api'.length);
    }
    final cleanUri = Uri(
      scheme: uri.scheme.toLowerCase(),
      host: uri.host,
      port: uri.hasPort ? uri.port : null,
      path: path,
    );
    return cleanUri.toString().replaceAll(RegExp(r'/+$'), '');
  }

  static bool isValidHttpEndpoint(String raw) {
    final uri = Uri.tryParse(raw.trim());
    return uri != null &&
        (uri.scheme == 'http' || uri.scheme == 'https') &&
        uri.host.trim().isNotEmpty;
  }

  static Map<String, String> parseHeaderInput(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return const <String, String>{};
    final out = <String, String>{};
    if (trimmed.startsWith('{')) {
      try {
        final decoded = jsonDecode(trimmed);
        if (decoded is Map) {
          for (final e in decoded.entries) {
            final k = e.key.toString().trim();
            final v = e.value.toString().trim();
            if (k.isNotEmpty && v.isNotEmpty && !_hasControlChars(k) && !_hasControlChars(v)) {
              out[k] = v;
            }
          }
          return out;
        }
      } catch (_) {}
    }
    for (final line in trimmed.split(RegExp(r'\r?\n'))) {
      final sep = line.indexOf(':');
      if (sep <= 0) continue;
      final k = line.substring(0, sep).trim();
      final v = line.substring(sep + 1).trim();
      if (k.isNotEmpty && v.isNotEmpty && !_hasControlChars(k) && !_hasControlChars(v)) {
        out[k] = v;
      }
    }
    return out;
  }

  static bool _hasControlChars(String s) =>
      s.contains('\r') || s.contains('\n') || s.contains('\x00');

  /// Returns true when [site] is a dedicated pan-search / cloud-drive index
  /// spider inside a subscription (as opposed to a standard VOD site or
  /// utility/config/push/personal-library entry).
  static bool isDedicatedPanSearchSite(CmsSite site) {
    if (!site.searchable) return false;
    if (site.isPanSearchHub ||
        site.isEmby ||
        site.isExternalMediaLibrary ||
        CspBridge.isPickerHiddenUtilitySite(site) ||
        CspBridge.isDoubanSite(site) ||
        CspBridge.isMyDriveSite(site) ||
        CspBridge.isHuyaSite(site) ||
        CspBridge.isDouyuSite(site)) {
      return false;
    }
    final lowerKey = site.key.trim().toLowerCase();
    final lowerSourceKey = site.sourceKey.trim().toLowerCase();
    final lowerApi = site.api.trim().toLowerCase();
    final lowerName = site.name.trim().toLowerCase();
    if (lowerKey == 'config' ||
        lowerKey == 'setting' ||
        lowerKey == 'mydrive' ||
        lowerKey == 'push_agent' ||
        lowerApi.startsWith('csp_config') ||
        lowerApi.startsWith('csp_push') ||
        lowerName.contains('配置中心') ||
        lowerName.contains('网盘配置') ||
        lowerName.contains('设置中心')) {
      return false;
    }
    final adapter = CspBridge.guardAdapterFor(site);
    if (adapter != null && _dedicatedGuardAdapters.contains(adapter)) {
      return true;
    }
    final combinedCode = '$lowerKey|$lowerSourceKey|$lowerApi|${site.ext.toLowerCase()}';
    for (final token in _dedicatedApiOrKeyTokens) {
      if (combinedCode.contains(token)) return true;
    }
    for (final token in _dedicatedNameTokens) {
      if (lowerName.contains(token)) return true;
    }
    return false;
  }

  /// Returns true when [site] belongs in `盘搜` auto-extraction from
  /// subscriptions. When [includeNetdiskVod] is true, 4K netdisk VOD sites
  /// (e.g. `玩偶哥哥` / `多多` / `蜡笔` / `木偶`) are also included alongside
  /// dedicated pan-search index sites.
  static bool isSubscriptionPanSite(
    CmsSite site, {
    bool includeNetdiskVod = false,
  }) {
    if (isDedicatedPanSearchSite(site)) return true;
    if (!includeNetdiskVod) return false;
    if (!site.searchable ||
        site.isPanSearchHub ||
        site.isEmby ||
        site.isExternalMediaLibrary ||
        CspBridge.isPickerHiddenUtilitySite(site) ||
        CspBridge.isDoubanSite(site) ||
        CspBridge.isMyDriveSite(site)) {
      return false;
    }
    final adapter = CspBridge.guardAdapterFor(site);
    if (adapter == 'push-v1') return false;
    return CspBridge.isPanOrNetdiskSite(site);
  }

  static List<CmsSite> extractSubscriptionPanSites(
    Iterable<CmsSite> sites, {
    bool includeNetdiskVod = false,
  }) {
    final out = <CmsSite>[];
    final seen = <String>{};
    for (final site in sites) {
      if (!site.supported || !site.searchable) continue;
      if (!isSubscriptionPanSite(site, includeNetdiskVod: includeNetdiskVod)) {
        continue;
      }
      if (seen.add(siteSelectionKey(site))) {
        out.add(site);
      }
    }
    return out;
  }

  static List<PanSouInstance> loadPanSouInstances(StorageService storage) {
    final raw = storage.panSouInstancesRaw;
    if (raw.trim().isEmpty) return const <PanSouInstance>[];
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! List) return const <PanSouInstance>[];
      final out = <PanSouInstance>[];
      final seenIds = <String>{};
      for (final item in decoded) {
        if (item is! Map) continue;
        final inst = PanSouInstance.fromJson(Map<String, dynamic>.from(item));
        if (inst.baseUrl.isEmpty) continue;
        if (seenIds.add(inst.id)) {
          out.add(inst);
          if (out.length >= _maxConfiguredEntries) break;
        }
      }
      return out;
    } catch (_) {
      return const <PanSouInstance>[];
    }
  }

  static Future<void> savePanSouInstances(
    StorageService storage,
    List<PanSouInstance> instances,
  ) async {
    final bounded = instances
        .where((e) => e.baseUrl.trim().isNotEmpty)
        .take(_maxConfiguredEntries)
        .map((e) => e.toJson())
        .toList(growable: false);
    await storage.setPanSouInstancesRaw(jsonEncode(bounded));
  }

  static List<CustomPanApi> loadCustomPanApis(StorageService storage) {
    final raw = storage.customPanApisRaw;
    if (raw.trim().isEmpty) return const <CustomPanApi>[];
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! List) return const <CustomPanApi>[];
      final out = <CustomPanApi>[];
      final seenIds = <String>{};
      for (final item in decoded) {
        if (item is! Map) continue;
        final api = CustomPanApi.fromJson(Map<String, dynamic>.from(item));
        if (!isValidHttpEndpoint(api.url)) continue;
        if (seenIds.add(api.id)) {
          out.add(api);
          if (out.length >= _maxConfiguredEntries) break;
        }
      }
      return out;
    } catch (_) {
      return const <CustomPanApi>[];
    }
  }

  static Future<void> saveCustomPanApis(
    StorageService storage,
    List<CustomPanApi> apis,
  ) async {
    final bounded = apis
        .where((e) => isValidHttpEndpoint(e.url))
        .take(_maxConfiguredEntries)
        .map((e) => e.toJson())
        .toList(growable: false);
    await storage.setCustomPanApisRaw(jsonEncode(bounded));
  }

  /// Builds virtual [CmsSite] entries for all enabled PanSou servers and
  /// custom pan-search APIs. Never returned in Privacy Space sessions so
  /// private search queries never leak to public user-configured endpoints.
  static List<CmsSite> configuredVirtualSites(
    StorageService storage, {
    bool isPrivateSession = false,
  }) {
    if (isPrivateSession) return const <CmsSite>[];
    final out = <CmsSite>[];
    for (final inst in loadPanSouInstances(storage)) {
      if (inst.enabled && inst.baseUrl.isNotEmpty) {
        out.add(inst.toVirtualSite());
      }
    }
    for (final api in loadCustomPanApis(storage)) {
      if (api.enabled && isValidHttpEndpoint(api.url)) {
        out.add(api.toVirtualSite());
      }
    }
    return out;
  }

  /// Partitions searchable sites according to the active [mode]:
  /// - [PanSearchMode.subscription]: subscription VOD sites (excluding
  ///   dedicated pan-search index sites when auto-extraction is active, so the
  ///   two modes stay cleanly separated without losing fallback if a user only
  ///   imported pan-search sites and disabled auto-extract).
  /// - [PanSearchMode.panSearch]: configured PanSou instances + configured
  ///   Custom Pan APIs + enabled auto-extracted subscription pan-search sites.
  static List<CmsSite> partitionSitesForMode({
    required Iterable<CmsSite> subscriptionSites,
    required PanSearchMode mode,
    required StorageService storage,
    required bool isPrivateSession,
  }) {
    final autoExtract = storage.panSearchAutoExtract;
    final includeNetdiskVod = storage.panSearchIncludeNetdiskVod;
    if (mode == PanSearchMode.subscription) {
      final sourceList = subscriptionSites.toList(growable: false);
      if (!autoExtract) return sourceList;
      final vodOnly = sourceList
          .where((s) => !isDedicatedPanSearchSite(s))
          .toList(growable: false);
      return vodOnly;
    }

    final out = <CmsSite>[
      ...configuredVirtualSites(storage, isPrivateSession: isPrivateSession),
    ];
    if (autoExtract) {
      final disabled = storage.disabledExtractedPanKeys;
      final extracted = extractSubscriptionPanSites(
        subscriptionSites,
        includeNetdiskVod: includeNetdiskVod,
      );
      for (final site in extracted) {
        final key = siteSelectionKey(site);
        if (!disabled.contains(key) && !disabled.contains(site.key)) {
          out.add(site);
        }
      }
    }
    return out;
  }

  /// Parses an imported JSON document containing PanSou servers and/or custom
  /// pan-search HTTP API definitions.
  static ({List<PanSouInstance> panSou, List<CustomPanApi> customApis})
      parseImportedConfigJson(String rawJson) {
    final cleaned = CmsParser.stripJsonComments(rawJson).trim();
    if (cleaned.isEmpty) {
      throw const FormatException('导入内容为空');
    }
    final decoded = jsonDecode(cleaned);
    final panSou = <PanSouInstance>[];
    final customApis = <CustomPanApi>[];

    void ingestItem(Map<String, dynamic> map, {String? forceKind}) {
      final kind = (forceKind ?? map['kind'] ?? map['type'] ?? '')
          .toString()
          .trim()
          .toLowerCase();
      final hasBaseUrl = map.containsKey('baseUrl') ||
          map.containsKey('cloudTypes') ||
          map.containsKey('cloud_types');
      final rawUrl =
          (map['url'] ?? map['baseUrl'] ?? map['api'] ?? '').toString().trim();
      final looksLikePanSou = kind == 'pansou' ||
          (kind.isEmpty &&
              hasBaseUrl &&
              !rawUrl.contains('{wd}') &&
              !rawUrl.contains('{keyword}') &&
              !rawUrl.contains('{q}'));
      if (looksLikePanSou) {
        final inst = PanSouInstance.fromJson(map);
        if (inst.baseUrl.isNotEmpty) panSou.add(inst);
      } else {
        final api = CustomPanApi.fromJson(map);
        if (isValidHttpEndpoint(api.url)) customApis.add(api);
      }
    }

    if (decoded is List) {
      for (final entry in decoded) {
        if (entry is Map) {
          ingestItem(Map<String, dynamic>.from(entry));
        }
      }
    } else if (decoded is Map) {
      final root = Map<String, dynamic>.from(decoded);
      var matchedGroup = false;
      for (final key in const ['pansou', 'panSou', 'pansou_instances']) {
        final list = root[key];
        if (list is List) {
          matchedGroup = true;
          for (final entry in list.whereType<Map>()) {
            ingestItem(
              Map<String, dynamic>.from(entry),
              forceKind: 'pansou',
            );
          }
        }
      }
      for (final key in const ['apis', 'customApis', 'custom_apis', 'pan_apis']) {
        final list = root[key];
        if (list is List) {
          matchedGroup = true;
          for (final entry in list.whereType<Map>()) {
            ingestItem(
              Map<String, dynamic>.from(entry),
              forceKind: 'api',
            );
          }
        }
      }
      if (!matchedGroup) {
        ingestItem(root);
      }
    } else {
      throw const FormatException('JSON 格式不正确，需为对象或数组');
    }

    if (panSou.isEmpty && customApis.isEmpty) {
      throw const FormatException('未识别到有效的 HTTP/HTTPS PanSou 地址或自定义接口');
    }
    return (panSou: panSou, customApis: customApis);
  }

  /// Executes a search against a virtual `pansou://<id>` or `panapi://<id>`
  /// [CmsSite].
  static Future<CmsListing> fetchSearch(
    CmsSite site,
    String keyword, {
    int page = 1,
    StorageService? storage,
    http.Client? httpClient,
    Duration timeout = const Duration(seconds: 12),
  }) async {
    final kw = keyword.trim();
    if (kw.isEmpty) return const CmsListing();

    if (site.api.startsWith('pansou://')) {
      PanSouInstance? instance;
      if (site.ext.trim().startsWith('{')) {
        try {
          instance = PanSouInstance.fromJson(
            Map<String, dynamic>.from(jsonDecode(site.ext) as Map),
          );
        } catch (_) {}
      }
      if (instance == null || instance.baseUrl.isEmpty) {
        final id = site.api.substring('pansou://'.length).trim();
        final store = storage ?? await StorageService.init();
        for (final item in loadPanSouInstances(store)) {
          if (item.id == id) {
            instance = item;
            break;
          }
        }
      }
      if (instance == null || instance.baseUrl.isEmpty) {
        throw const FormatException('PanSou 实例未配置或地址无效');
      }
      final videos = await executePanSouSearch(
        instance,
        kw,
        httpClient: httpClient,
        timeout: timeout,
      );
      return CmsListing(page: 1, pageCount: 1, videos: videos);
    }

    if (site.api.startsWith('panapi://')) {
      CustomPanApi? api;
      if (site.ext.trim().startsWith('{')) {
        try {
          api = CustomPanApi.fromJson(
            Map<String, dynamic>.from(jsonDecode(site.ext) as Map),
          );
        } catch (_) {}
      }
      if (api == null || !isValidHttpEndpoint(api.url)) {
        final id = site.api.substring('panapi://'.length).trim();
        final store = storage ?? await StorageService.init();
        for (final item in loadCustomPanApis(store)) {
          if (item.id == id) {
            api = item;
            break;
          }
        }
      }
      if (api == null || !isValidHttpEndpoint(api.url)) {
        throw const FormatException('自定义盘搜接口未配置或地址无效');
      }
      final videos = await executeCustomApiSearch(
        api,
        kw,
        page: page,
        httpClient: httpClient,
        timeout: timeout,
      );
      return CmsListing(page: page, pageCount: page, videos: videos);
    }

    throw const FormatException('不支持的盘搜站点协议');
  }

  static Future<int> testPanSouInstance(
    PanSouInstance instance, {
    String keyword = '流浪地球',
    http.Client? httpClient,
  }) async {
    final videos = await executePanSouSearch(
      instance,
      keyword,
      httpClient: httpClient,
      timeout: const Duration(seconds: 10),
    );
    return videos.length;
  }

  static Future<int> testCustomPanApi(
    CustomPanApi api, {
    String keyword = '流浪地球',
    http.Client? httpClient,
  }) async {
    final videos = await executeCustomApiSearch(
      api,
      keyword,
      httpClient: httpClient,
      timeout: const Duration(seconds: 10),
    );
    return videos.length;
  }

  static Future<List<CmsVideo>> executePanSouSearch(
    PanSouInstance instance,
    String keyword, {
    http.Client? httpClient,
    Duration timeout = const Duration(seconds: 12),
  }) async {
    final base = normalizePanSouBaseUrl(instance.baseUrl);
    if (base.isEmpty) {
      throw const FormatException('PanSou 服务地址无效');
    }
    final ownsClient = httpClient == null;
    final client = httpClient ?? http.Client();
    try {
      final headers = <String, String>{
        'Accept': 'application/json, text/plain, */*',
        'User-Agent': 'MarcoMovie/1.0 (PanSearchHub)',
      };
      final token = await _resolvePanSouBearerToken(
        base,
        instance.auth,
        client: client,
        timeout: timeout,
      );
      if (token.isNotEmpty) {
        headers['Authorization'] = 'Bearer $token';
      }

      final queryParams = <String, String>{
        'kw': keyword.trim(),
        'res': 'merge',
        if (instance.cloudTypes.isNotEmpty)
          'cloud_types': instance.cloudTypes.join(','),
      };
      final getUri = Uri.parse('$base/api/search')
          .replace(queryParameters: queryParams);

      String? body;
      int statusCode = 0;
      try {
        final resp = await _sendBoundedRequest(
          client: client,
          method: 'GET',
          uri: getUri,
          headers: headers,
          timeout: timeout,
        );
        statusCode = resp.statusCode;
        if (statusCode >= 200 && statusCode < 300) {
          body = resp.body;
        }
      } catch (_) {
        // Fall through to POST /api/search fallback if GET failed on custom deployments.
      }

      if (body == null ||
          statusCode == 405 ||
          statusCode == 404 ||
          statusCode == 400) {
        final postPayload = <String, dynamic>{
          'kw': keyword.trim(),
          'res': 'merge',
          if (instance.cloudTypes.isNotEmpty)
            'cloud_types': instance.cloudTypes,
        };
        final postResp = await _sendBoundedRequest(
          client: client,
          method: 'POST',
          uri: Uri.parse('$base/api/search'),
          headers: <String, String>{
            ...headers,
            'Content-Type': 'application/json; charset=utf-8',
          },
          body: jsonEncode(postPayload),
          timeout: timeout,
        );
        if (postResp.statusCode == 401 && instance.auth.contains(':')) {
          _jwtCache.remove('$base|${instance.auth}');
          final refreshed = await _resolvePanSouBearerToken(
            base,
            instance.auth,
            client: client,
            timeout: timeout,
            forceRefresh: true,
          );
          if (refreshed.isNotEmpty) {
            final retryResp = await _sendBoundedRequest(
              client: client,
              method: 'POST',
              uri: Uri.parse('$base/api/search'),
              headers: <String, String>{
                ...headers,
                'Authorization': 'Bearer $refreshed',
                'Content-Type': 'application/json; charset=utf-8',
              },
              body: jsonEncode(postPayload),
              timeout: timeout,
            );
            if (retryResp.statusCode < 200 || retryResp.statusCode >= 300) {
              throw HttpException('PanSou HTTP ${retryResp.statusCode}');
            }
            body = retryResp.body;
          }
        } else if (postResp.statusCode >= 200 && postResp.statusCode < 300) {
          body = postResp.body;
        } else {
          throw HttpException('PanSou HTTP ${postResp.statusCode}');
        }
      }

      if (body == null) {
        throw HttpException('PanSou 请求失败 (HTTP $statusCode)');
      }
      final videos = parseUniversalPayload(
        body,
        keyword: keyword,
        sourceLabel: instance.name,
      );
      _cacheVideos(videos);
      return videos;
    } finally {
      if (ownsClient) client.close();
    }
  }

  static Future<String> _resolvePanSouBearerToken(
    String base,
    String rawAuth, {
    required http.Client client,
    required Duration timeout,
    bool forceRefresh = false,
  }) async {
    final trimmed = rawAuth.trim();
    if (trimmed.isEmpty) return '';
    if (trimmed.toLowerCase().startsWith('bearer ')) {
      return trimmed.substring(7).trim();
    }
    if (!trimmed.contains(':')) {
      return trimmed;
    }
    final cacheKey = '$base|$trimmed';
    final cached = _jwtCache[cacheKey];
    if (!forceRefresh &&
        cached != null &&
        DateTime.now().isBefore(cached.expiresAt)) {
      return cached.token;
    }
    final sep = trimmed.indexOf(':');
    final username = trimmed.substring(0, sep).trim();
    final password = trimmed.substring(sep + 1).trim();
    if (username.isEmpty || password.isEmpty) return '';
    final resp = await _sendBoundedRequest(
      client: client,
      method: 'POST',
      uri: Uri.parse('$base/api/auth/login'),
      headers: const <String, String>{
        'Content-Type': 'application/json; charset=utf-8',
        'Accept': 'application/json',
      },
      body: jsonEncode(<String, String>{
        'username': username,
        'password': password,
      }),
      timeout: timeout,
    );
    if (resp.statusCode < 200 || resp.statusCode >= 300) {
      throw HttpException('PanSou 登录失败 (HTTP ${resp.statusCode})');
    }
    final decoded = jsonDecode(resp.body);
    String token = '';
    if (decoded is Map) {
      token = (decoded['token'] ??
              (decoded['data'] is Map ? decoded['data']['token'] : '') ??
              '')
          .toString()
          .trim();
    }
    if (token.isEmpty) {
      throw const FormatException('PanSou 登录未返回有效 Token');
    }
    _jwtCache[cacheKey] = (
      token: token,
      expiresAt: DateTime.now().add(const Duration(hours: 12)),
    );
    return token;
  }

  static Future<List<CmsVideo>> executeCustomApiSearch(
    CustomPanApi api,
    String keyword, {
    int page = 1,
    http.Client? httpClient,
    Duration timeout = const Duration(seconds: 12),
  }) async {
    final rawUrl = api.url.trim();
    if (!isValidHttpEndpoint(rawUrl)) {
      throw const FormatException('自定义盘搜接口地址无效');
    }
    final encodedKw = Uri.encodeQueryComponent(keyword.trim());
    final method = api.method.toUpperCase() == 'POST' ? 'POST' : 'GET';

    String resolvedUrl = _applyPlaceholders(
      rawUrl,
      keyword: encodedKw,
      page: page,
    );
    if (method == 'GET' &&
        !_containsKeywordPlaceholder(rawUrl)) {
      final parsed = Uri.parse(resolvedUrl);
      final qp = Map<String, String>.from(parsed.queryParameters);
      if (!qp.containsKey('wd') &&
          !qp.containsKey('kw') &&
          !qp.containsKey('keyword') &&
          !qp.containsKey('q')) {
        qp['wd'] = keyword.trim();
      }
      resolvedUrl = parsed.replace(queryParameters: qp).toString();
    }

    final uri = Uri.tryParse(resolvedUrl);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https')) {
      throw const FormatException('自定义盘搜请求地址无效');
    }

    final headers = <String, String>{
      'Accept': 'application/json, text/plain, text/html, */*',
      'User-Agent': 'MarcoMovie/1.0 (PanSearchHub)',
      ...api.headers,
    };

    String? postBody;
    if (method == 'POST') {
      final tpl = api.bodyTemplate.trim();
      if (tpl.isEmpty) {
        headers.putIfAbsent(
          'Content-Type',
          () => 'application/json; charset=utf-8',
        );
        postBody = jsonEncode(<String, dynamic>{
          'kw': keyword.trim(),
          'wd': keyword.trim(),
          'keyword': keyword.trim(),
          'page': page,
        });
      } else {
        final isJsonTpl = tpl.startsWith('{') || tpl.startsWith('[');
        headers.putIfAbsent(
          'Content-Type',
          () => isJsonTpl
              ? 'application/json; charset=utf-8'
              : 'application/x-www-form-urlencoded; charset=utf-8',
        );
        final jsonEscapedKw = jsonEncode(keyword.trim());
        final safeJsonKw =
            jsonEscapedKw.substring(1, jsonEscapedKw.length - 1);
        postBody = _applyPlaceholders(
          tpl,
          keyword: isJsonTpl ? safeJsonKw : encodedKw,
          page: page,
        );
      }
    }

    final ownsClient = httpClient == null;
    final client = httpClient ?? http.Client();
    try {
      final resp = await _sendBoundedRequest(
        client: client,
        method: method,
        uri: uri,
        headers: headers,
        body: postBody,
        timeout: timeout,
      );
      if (resp.statusCode < 200 || resp.statusCode >= 300) {
        throw HttpException('接口返回 HTTP ${resp.statusCode}');
      }
      final videos = parseUniversalPayload(
        resp.body,
        keyword: keyword,
        sourceLabel: api.name,
      );
      _cacheVideos(videos);
      return videos;
    } finally {
      if (ownsClient) client.close();
    }
  }

  static final RegExp _placeholderRegex =
      RegExp(r'\{(?:wd|kw|keyword|q|page|pg)\}|\*\*');

  static bool _containsKeywordPlaceholder(String template) =>
      template.contains('{wd}') ||
      template.contains('{kw}') ||
      template.contains('{keyword}') ||
      template.contains('{q}') ||
      template.contains('**');

  static String _applyPlaceholders(
    String template, {
    required String keyword,
    required int page,
  }) {
    return template.replaceAllMapped(_placeholderRegex, (m) {
      final token = m.group(0)!;
      if (token == '{page}' || token == '{pg}') return '$page';
      return keyword;
    });
  }

  static Future<({int statusCode, String body})> _sendBoundedRequest({
    required http.Client client,
    required String method,
    required Uri uri,
    required Map<String, String> headers,
    String? body,
    required Duration timeout,
  }) async {
    final stopwatch = Stopwatch()..start();
    Duration remainingBudget() {
      final rem = timeout - stopwatch.elapsed;
      if (rem <= Duration.zero) {
        throw TimeoutException('盘搜请求超时', timeout);
      }
      return rem;
    }

    var currentUri = uri;
    var currentMethod = method;
    var currentBody = body;
    var currentHeaders = Map<String, String>.from(headers);

    for (var redirectCount = 0; redirectCount <= maxRedirects; redirectCount++) {
      if (currentUri.scheme != 'http' && currentUri.scheme != 'https') {
        throw const FormatException('拒绝非 HTTP(S) 盘搜请求协议');
      }
      final request = http.Request(currentMethod, currentUri)
        ..followRedirects = false;
      currentHeaders.forEach((k, v) {
        if (!_hasControlChars(k) && !_hasControlChars(v)) {
          request.headers[k] = v;
        }
      });
      if (currentBody != null && currentMethod != 'GET' && currentMethod != 'HEAD') {
        request.body = currentBody;
      }

      final streamed = await client.send(request).timeout(remainingBudget());
      final code = streamed.statusCode;
      if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
        // Drain/abort redirect body stream cleanly
        unawaited(streamed.stream.drain<void>().catchError((_) {}));
        final location = streamed.headers['location']?.trim() ?? '';
        if (location.isEmpty || redirectCount == maxRedirects) {
          throw HttpException('重定向次数过多或目标缺失 (HTTP $code)');
        }
        final nextUri = currentUri.resolve(location);
        if (nextUri.scheme != 'http' && nextUri.scheme != 'https') {
          throw const FormatException('拒绝重定向到非 HTTP(S) 协议');
        }
        if (currentUri.scheme == 'https' && nextUri.scheme == 'http') {
          throw const FormatException('拒绝从 HTTPS 降级重定向到 HTTP');
        }
        final curPort = currentUri.hasPort
            ? currentUri.port
            : (currentUri.scheme == 'https' ? 443 : 80);
        final nextPort = nextUri.hasPort
            ? nextUri.port
            : (nextUri.scheme == 'https' ? 443 : 80);
        if (nextUri.host.toLowerCase() != currentUri.host.toLowerCase() ||
            nextPort != curPort ||
            nextUri.scheme != currentUri.scheme) {
          currentHeaders.removeWhere((k, _) {
            final lk = k.toLowerCase();
            return lk == 'authorization' ||
                lk == 'cookie' ||
                lk == 'proxy-authorization';
          });
        }
        if (code == 301 || code == 302 || code == 303) {
          currentMethod = 'GET';
          currentBody = null;
          currentHeaders.removeWhere((k, _) {
            final lk = k.toLowerCase();
            return lk == 'content-type' || lk == 'content-length';
          });
        }
        currentUri = nextUri;
        continue;
      }

      final builder = BytesBuilder(copy: false);
      var total = 0;
      await (() async {
        await for (final chunk in streamed.stream) {
          remainingBudget();
          total += chunk.length;
          if (total > maxResponseBytes) {
            throw const FormatException('盘搜响应体积超过 4 MB 安全限制');
          }
          builder.add(chunk);
        }
      })().timeout(remainingBudget());
      final bytes = builder.takeBytes();
      final decoded = utf8.decode(bytes, allowMalformed: true);
      return (statusCode: code, body: decoded);
    }
    throw const HttpException('盘搜请求超过最大重定向次数');
  }

  /// Resolves a detail [CmsVideo] for a virtual `pansou://` or `panapi://`
  /// item, using either existing `fallback.lines`, in-memory LRU cache, or
  /// stateless `mmps://` ID decoding so bookmarks and history survive restarts.
  static CmsVideo resolveDetailVideo(CmsSite site, CmsVideo fallback) {
    if (fallback.lines.any((l) => l.episodes.isNotEmpty)) {
      return fallback;
    }
    final cached = _detailVideoCache[fallback.id];
    if (cached != null) {
      _detailVideoCache.remove(fallback.id);
      _detailVideoCache[fallback.id] = cached;
      return cached;
    }
    if (fallback.id.startsWith('mmps://')) {
      final encoded = fallback.id.substring('mmps://'.length).trim();
      try {
        final padded = base64Url.normalize(encoded);
        final payload = jsonDecode(utf8.decode(base64Url.decode(padded)));
        if (payload is Map) {
          final rawUrl = (payload['u'] ?? '').toString().trim();
          final driveName = (payload['d'] ?? '').toString().trim();
          if (rawUrl.isNotEmpty) {
            final epUrl = _toPlayableEpisodeUrl(rawUrl);
            final label =
                driveName.isNotEmpty ? driveName : detectDriveLabel(rawUrl);
            return CmsVideo(
              id: fallback.id,
              title: fallback.title,
              poster: fallback.poster,
              remarks: fallback.remarks.isNotEmpty ? fallback.remarks : label,
              year: fallback.year,
              description: fallback.description,
              lines: <CmsLine>[
                CmsLine(
                  name: label,
                  episodes: <CmsEpisode>[
                    CmsEpisode(
                      name: fallback.title.isNotEmpty ? fallback.title : '网盘资源',
                      url: epUrl,
                    ),
                  ],
                ),
              ],
            );
          }
        }
      } catch (_) {}
    }
    return fallback;
  }

  static void _cacheVideos(List<CmsVideo> videos) {
    for (final v in videos) {
      if (v.id.isEmpty) continue;
      _detailVideoCache.remove(v.id);
      _detailVideoCache[v.id] = v;
      while (_detailVideoCache.length > _maxCachedVideos) {
        _detailVideoCache.remove(_detailVideoCache.keys.first);
      }
    }
  }

  /// Universal parser accepting:
  /// 1. PanSou `/api/search` (`data.merged_by_type` and `data.results`)
  /// 2. Standard MacCMS VOD JSON (`list: [{vod_name, vod_play_from, vod_play_url}]`)
  /// 3. Generic JSON arrays/objects (`results`, `items`, `disks`, `links`, `data`)
  /// 4. Raw HTML / plain text containing cloud-drive share links + nearby passcodes.
  static List<CmsVideo> parseUniversalPayload(
    String rawBody, {
    required String keyword,
    String sourceLabel = '',
  }) {
    final trimmed = rawBody.trim();
    if (trimmed.isEmpty) return const <CmsVideo>[];

    final candidates = <_ParsedShareEntry>[];
    final seenShareUrls = <String>{};

    void recordCandidate({
      required String rawUrl,
      String title = '',
      String password = '',
      String driveHint = '',
      String note = '',
      String poster = '',
      String datetime = '',
    }) {
      if (candidates.length >= maxParsedItems) return;
      final cleanedUrl = _cleanExtractedUrl(rawUrl);
      if (cleanedUrl.isEmpty || !detectIsCloudShareUrl(cleanedUrl)) return;
      final urlWithPwd = _attachPasscode(cleanedUrl, password);
      final dedupKey =
          ResilientHttpClient.normalizeCloudShareUrl(urlWithPwd) ?? urlWithPwd;
      if (!seenShareUrls.add(dedupKey)) return;

      final resolvedDrive = driveHint.trim().isNotEmpty
          ? _friendlyDriveLabel(driveHint, urlWithPwd)
          : detectDriveLabel(urlWithPwd);
      var cleanTitle = _stripHtmlTags(title).trim();
      if (cleanTitle.isEmpty || cleanTitle.startsWith('http')) {
        final cleanNote = _stripHtmlTags(note).trim();
        cleanTitle = cleanNote.isNotEmpty
            ? cleanNote
            : (keyword.trim().isNotEmpty ? keyword.trim() : '网盘分享资源');
      }
      candidates.add(
        _ParsedShareEntry(
          title: cleanTitle,
          shareUrl: urlWithPwd,
          driveLabel: resolvedDrive,
          note: _stripHtmlTags(note).trim(),
          poster: poster.trim(),
          datetime: datetime.trim(),
        ),
      );
    }

    if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
      try {
        final cleanedJson = CmsParser.stripJsonComments(trimmed);
        final decoded = jsonDecode(cleanedJson);

        // Case A: Standard MacCMS VOD listing (`list: [{vod_name, vod_play_url, ...}]`)
        if (decoded is Map<String, dynamic> &&
            decoded['list'] is List &&
            (decoded['list'] as List)
                .any((e) => e is Map && e.containsKey('vod_name'))) {
          final parsedCms = CmsParser.parseListing(cleanedJson);
          if (parsedCms.videos.isNotEmpty) {
            return parsedCms.videos
                .take(maxParsedItems)
                .map(_normalizeCmsVideoShareLines)
                .toList();
          }
        }

        _extractFromJsonNode(
          decoded,
          driveContext: '',
          titleContext: '',
          onFound: recordCandidate,
        );
      } catch (_) {
        // Fall through to raw HTML/text cloud link extraction.
      }
    }

    if (candidates.isEmpty) {
      _extractFromRawText(trimmed, keyword: keyword, onFound: recordCandidate);
    }

    final out = <CmsVideo>[];
    for (final item in candidates) {
      final epUrl = _toPlayableEpisodeUrl(item.shareUrl);
      final encodedId = base64Url
          .encode(
            utf8.encode(
              jsonEncode(<String, String>{
                'u': item.shareUrl,
                'd': item.driveLabel,
              }),
            ),
          )
          .replaceAll('=', '');
      final descParts = <String>[
        if (sourceLabel.trim().isNotEmpty) '来源：${sourceLabel.trim()}',
        '网盘：${item.driveLabel}',
        if (item.datetime.isNotEmpty && !item.datetime.startsWith('0001'))
          '时间：${item.datetime}',
        if (item.note.isNotEmpty && item.note != item.title) item.note,
      ];
      out.add(
        CmsVideo(
          id: 'mmps://$encodedId',
          title: item.title,
          poster: item.poster,
          remarks: item.driveLabel,
          description: descParts.join('\n'),
          lines: <CmsLine>[
            CmsLine(
              name: item.driveLabel,
              episodes: <CmsEpisode>[
                CmsEpisode(name: item.title, url: epUrl),
              ],
            ),
          ],
        ),
      );
    }
    return out;
  }

  static CmsVideo _normalizeCmsVideoShareLines(CmsVideo video) {
    if (video.lines.isEmpty) return video;
    final lines = <CmsLine>[];
    for (final line in video.lines) {
      final eps = <CmsEpisode>[
        for (final ep in line.episodes)
          CmsEpisode(
            name: ep.name,
            url: _toPlayableEpisodeUrl(ep.url),
          ),
      ];
      lines.add(CmsLine(id: line.id, name: line.name, episodes: eps));
    }
    return CmsVideo(
      id: video.id,
      title: video.title,
      poster: video.poster,
      backdrop: video.backdrop,
      backdropFocus: video.backdropFocus,
      clearLogo: video.clearLogo,
      remarks: video.remarks,
      year: video.year,
      area: video.area,
      actor: video.actor,
      description: video.description,
      tag: video.tag,
      doubanScore: video.doubanScore,
      rtScore: video.rtScore,
      lines: lines,
      sourceWarnings: video.sourceWarnings,
    );
  }

  static String _toPlayableEpisodeUrl(String rawShareUrl) {
    final trimmed = rawShareUrl.trim();
    if (trimmed.startsWith('mmshare://')) return trimmed;
    final normalized = ResilientHttpClient.normalizeCloudShareUrl(trimmed);
    if (normalized != null && normalized.isNotEmpty) {
      return 'mmshare://$normalized';
    }
    return trimmed;
  }

  static void _extractFromJsonNode(
    Object? node, {
    required String driveContext,
    required String titleContext,
    required void Function({
      required String rawUrl,
      String title,
      String password,
      String driveHint,
      String note,
      String poster,
      String datetime,
    }) onFound,
    int depth = 0,
  }) {
    if (node == null || depth > 8) return;
    if (node is List) {
      for (final item in node) {
        _extractFromJsonNode(
          item,
          driveContext: driveContext,
          titleContext: titleContext,
          onFound: onFound,
          depth: depth + 1,
        );
      }
      return;
    }
    if (node is! Map) return;

    // 1. PanSou `merged_by_type` map (`{"quark": [...], "aliyun": [...], ...}`)
    final mergedByType = node['merged_by_type'];
    if (mergedByType is Map) {
      for (final entry in mergedByType.entries) {
        _extractFromJsonNode(
          entry.value,
          driveContext: entry.key.toString(),
          titleContext: titleContext,
          onFound: onFound,
          depth: depth + 1,
        );
      }
    }

    final itemTitle = _firstNonEmptyString(
      node,
      const ['title', 'name', 'vod_name', 'note', 'filename', 'resource_name'],
    );
    final effectiveTitle = itemTitle.isNotEmpty ? itemTitle : titleContext;
    final itemPwd = _firstNonEmptyString(
      node,
      const ['password', 'pwd', 'passcode', 'code', 'extract_code'],
    );
    final itemNote = _firstNonEmptyString(
      node,
      const ['note', 'content', 'des', 'description', 'vod_content'],
    );
    final itemPoster = _firstNonEmptyString(
      node,
      const ['poster', 'pic', 'vod_pic', 'cover', 'image'],
    );
    final itemTime = _firstNonEmptyString(
      node,
      const ['datetime', 'time', 'updated_at', 'created_at', 'date'],
    );
    final itemDrive = _firstNonEmptyString(
      node,
      const ['type', 'cloud_type', 'drive', 'pan_type', 'provider'],
    );
    final effectiveDrive = itemDrive.isNotEmpty ? itemDrive : driveContext;

    // Direct URL field on this object
    final directUrl = _firstNonEmptyString(
      node,
      const ['url', 'link', 'share_url', 'shareUrl', 'pan_url', 'href'],
    );
    if (directUrl.isNotEmpty && detectIsCloudShareUrl(directUrl)) {
      onFound(
        rawUrl: directUrl,
        title: effectiveTitle,
        password: itemPwd,
        driveHint: effectiveDrive,
        note: itemNote,
        poster: itemPoster,
        datetime: itemTime,
      );
    }

    // Nested `links` array inside PanSou `results[]` item
    final links = node['links'];
    if (links is List) {
      for (final link in links) {
        if (link is String && detectIsCloudShareUrl(link)) {
          onFound(
            rawUrl: link,
            title: effectiveTitle,
            password: itemPwd,
            driveHint: effectiveDrive,
            note: itemNote,
            poster: itemPoster,
            datetime: itemTime,
          );
        } else if (link is Map) {
          _extractFromJsonNode(
            link,
            driveContext: effectiveDrive,
            titleContext: effectiveTitle,
            onFound: onFound,
            depth: depth + 1,
          );
        }
      }
    }

    // Traverse standard container fields (`data`, `results`, `list`, `items`, `disks`, `rows`)
    for (final containerKey in const [
      'data',
      'results',
      'list',
      'items',
      'disks',
      'rows',
      'resources',
    ]) {
      final child = node[containerKey];
      if (child is Map || child is List) {
        _extractFromJsonNode(
          child,
          driveContext: effectiveDrive,
          titleContext: effectiveTitle,
          onFound: onFound,
          depth: depth + 1,
        );
      }
    }

    // If this map itself represents drive-keyed arrays (e.g. `{"quark": [...], "baidu": [...]}`)
    for (final entry in node.entries) {
      final k = entry.key.toString().toLowerCase();
      if (_knownDriveTypeAlias(k) != null &&
          (entry.value is List || entry.value is Map)) {
        _extractFromJsonNode(
          entry.value,
          driveContext: k,
          titleContext: effectiveTitle,
          onFound: onFound,
          depth: depth + 1,
        );
      }
    }
  }

  static final RegExp _cloudUrlRegex = RegExp(
    r'https?://(?:pan\.quark\.cn|drive\.uc\.cn|fast\.uc\.cn|(?:www\.)?alipan\.com|(?:www\.)?aliyundrive\.com|pan\.baidu\.com|yun\.baidu\.com|(?:www\.)?115\.com|115cdn\.com|anxia\.com|cloud\.189\.cn|pan\.xunlei\.com|(?:www\.)?123pan\.com|(?:www\.)?123684\.com|(?:www\.)?123865\.com|(?:www\.)?123912\.com|caiyun\.139\.com|mypikpak\.com)/[^\s"<>' "'" r'\)\]\u3000]+',
    caseSensitive: false,
  );

  static final RegExp _nearbyPwdRegex = RegExp(
    r'(?:(?:提取码|密码|访问码|口令)\s*[:：=]?\s*|(?<![A-Za-z0-9_-])(?:pwd|passcode|password|code)\s*[:：=]\s*)([A-Za-z0-9]{4,8})(?![A-Za-z0-9_-])',
    caseSensitive: false,
  );

  static final RegExp _pwdBoundaryRegex = RegExp(
    r'<\s*(?:/p\b|/div\b|/li\b|/tr\b|a\b)|https?://',
    caseSensitive: false,
  );

  static void _extractFromRawText(
    String text, {
    required String keyword,
    required void Function({
      required String rawUrl,
      String title,
      String password,
      String driveHint,
      String note,
      String poster,
      String datetime,
    }) onFound,
  }) {
    final matches = _cloudUrlRegex.allMatches(text).toList(growable: false);
    for (var i = 0; i < matches.length; i++) {
      if (i >= maxParsedItems * 2) break;
      final match = matches[i];
      final url = match.group(0) ?? '';
      if (url.isEmpty) continue;
      var afterEnd =
          (match.end + 48 <= text.length) ? match.end + 48 : text.length;
      if (i + 1 < matches.length && matches[i + 1].start < afterEnd) {
        afterEnd = matches[i + 1].start;
      }
      var tail = text.substring(match.end, afterEnd);
      final boundary = _pwdBoundaryRegex.firstMatch(tail);
      if (boundary != null) {
        tail = tail.substring(0, boundary.start);
      }
      final pwdMatch = _nearbyPwdRegex.firstMatch(tail);
      final pwd = pwdMatch?.group(1) ?? '';

      final prevEnd = i > 0 ? matches[i - 1].end : 0;
      final minStart = match.start > 96 ? match.start - 96 : 0;
      final beforeStart = prevEnd > minStart ? prevEnd : minStart;
      final head = _stripHtmlTags(text.substring(beforeStart, match.start))
          .split(RegExp(r'[\r\n]+'))
          .map((s) => s.trim())
          .where((s) => s.isNotEmpty && !s.startsWith('http'))
          .toList();
      final inferredTitle = head.isNotEmpty ? head.last : keyword.trim();
      onFound(
        rawUrl: url,
        title: inferredTitle,
        password: pwd,
      );
    }
  }

  static bool detectIsCloudShareUrl(String rawUrl) {
    final trimmed = _cleanExtractedUrl(rawUrl);
    if (trimmed.isEmpty) return false;
    if (ResilientHttpClient.normalizeCloudShareUrl(trimmed) != null) {
      return true;
    }
    final uri = Uri.tryParse(trimmed);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https')) {
      return false;
    }
    final host = uri.host.toLowerCase();
    return host == 'pan.quark.cn' ||
        host == 'drive.uc.cn' ||
        host == 'fast.uc.cn' ||
        host.endsWith('alipan.com') ||
        host.endsWith('aliyundrive.com') ||
        host == 'pan.baidu.com' ||
        host == 'yun.baidu.com' ||
        host.endsWith('115.com') ||
        host.endsWith('115cdn.com') ||
        host.endsWith('anxia.com') ||
        host == 'cloud.189.cn' ||
        host == 'pan.xunlei.com' ||
        host.endsWith('123pan.com') ||
        host.endsWith('123684.com') ||
        host.endsWith('123865.com') ||
        host.endsWith('123912.com') ||
        host == 'caiyun.139.com' ||
        host.endsWith('mypikpak.com');
  }

  static String detectDriveLabel(String rawUrl) {
    final uri = Uri.tryParse(_cleanExtractedUrl(rawUrl));
    final host = (uri?.host ?? '').toLowerCase();
    if (host.contains('quark')) return '夸克网盘';
    if (host.contains('uc.cn')) return 'UC网盘';
    if (host.contains('alipan') || host.contains('aliyundrive')) {
      return '阿里云盘';
    }
    if (host.contains('baidu')) return '百度网盘';
    if (host.contains('115') || host.contains('anxia')) return '115网盘';
    if (host.contains('189.cn')) return '天翼云盘';
    if (host.contains('xunlei')) return '迅雷云盘';
    if (host.contains('123pan') ||
        host.contains('123684') ||
        host.contains('123865') ||
        host.contains('123912')) {
      return '123云盘';
    }
    if (host.contains('139.com')) return '移动云盘';
    if (host.contains('pikpak')) return 'PikPak';
    return '网盘资源';
  }

  static String? _knownDriveTypeAlias(String rawType) {
    return switch (rawType.trim().toLowerCase()) {
      'quark' || 'kuake' => '夸克网盘',
      'uc' => 'UC网盘',
      'ali' || 'aliyun' || 'alipan' => '阿里云盘',
      'baidu' || 'bd' => '百度网盘',
      '115' => '115网盘',
      'tianyi' || '189' => '天翼云盘',
      'xunlei' || 'thunder' => '迅雷云盘',
      '123' || '123pan' => '123云盘',
      'mobile' || '139' || 'caiyun' => '移动云盘',
      'pikpak' => 'PikPak',
      _ => null,
    };
  }

  static String _friendlyDriveLabel(String hint, String fallbackUrl) {
    final alias = _knownDriveTypeAlias(hint);
    if (alias != null) return alias;
    final fromUrl = detectDriveLabel(fallbackUrl);
    if (fromUrl != '网盘资源') return fromUrl;
    return hint.trim().isNotEmpty ? hint.trim() : fromUrl;
  }

  static String _cleanExtractedUrl(String raw) {
    var s = raw.trim();
    if (s.startsWith('push://')) {
      s = s.substring('push://'.length).trim();
    } else if (s.startsWith('mmshare://')) {
      s = s.substring('mmshare://'.length).trim();
    }
    s = s.replaceAll('&amp;', '&');
    while (s.isNotEmpty &&
        const ['.', ',', ';', ')', ']', '>', '"', "'", '，', '。', '；']
            .contains(s[s.length - 1])) {
      s = s.substring(0, s.length - 1).trim();
    }
    return s;
  }

  static String _attachPasscode(String url, String password) {
    final pwd = password.trim();
    if (pwd.isEmpty || pwd.toLowerCase() == 'null') {
      return ResilientHttpClient.normalizeCloudShareUrl(url) ?? url;
    }
    final normalizedWithPwd =
        ResilientHttpClient.normalizeCloudShareUrl('$url 提取码:$pwd');
    if (normalizedWithPwd != null) return normalizedWithPwd;
    if (url.contains('pwd=') || url.contains('password=')) return url;
    final sep = url.contains('?') ? '&' : '?';
    return '$url${sep}pwd=${Uri.encodeQueryComponent(pwd)}';
  }

  static String _firstNonEmptyString(Map map, List<String> keys) {
    for (final k in keys) {
      final v = map[k];
      if (v != null) {
        final s = v.toString().trim();
        if (s.isNotEmpty && s != 'null') return s;
      }
    }
    return '';
  }

  static String _stripHtmlTags(String input) {
    if (!input.contains('<') && !input.contains('&')) return input;
    return input
        .replaceAll(RegExp(r'<[^>]*>'), ' ')
        .replaceAll('&nbsp;', ' ')
        .replaceAll('&amp;', '&')
        .replaceAll('&lt;', '<')
        .replaceAll('&gt;', '>')
        .replaceAll('&quot;', '"')
        .replaceAll(RegExp(r'\s+'), ' ');
  }
}

class _ParsedShareEntry {
  final String title;
  final String shareUrl;
  final String driveLabel;
  final String note;
  final String poster;
  final String datetime;

  const _ParsedShareEntry({
    required this.title,
    required this.shareUrl,
    required this.driveLabel,
    this.note = '',
    this.poster = '',
    this.datetime = '',
  });
}
