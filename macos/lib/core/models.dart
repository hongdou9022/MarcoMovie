/// Core domain models shared across macOS, iOS, iPadOS, Windows, and Android backup schemas.
library;

import 'dart:convert';

import 'package:crypto/crypto.dart';

import 'csp_bridge.dart';
import 'live_catalog_parser.dart';
import 'spider_plugin_registry.dart';
import 'wogg_netdisk_adapter.dart';

class CmsDepot {
  final String name;
  final String url;
  final String subscriptionId;
  const CmsDepot({
    required this.name,
    required this.url,
    this.subscriptionId = '',
  });
  Map<String, dynamic> toJson() => {
    'name': name,
    'url': url,
    'subscriptionId': subscriptionId,
  };
  factory CmsDepot.fromJson(Map<String, dynamic> json) {
    return CmsDepot(
      name: (json['name'] ?? '').toString().trim(),
      url: (json['url'] ?? '').toString().trim(),
      subscriptionId: (json['subscriptionId'] ?? '').toString(),
    );
  }
}

class SubscriptionEntry {
  final String id;
  final String name;
  final String url;
  final String group;
  final String format;
  final bool isPrivate;
  final bool enabled;
  final String rawContent;
  final int siteCount;
  final int liveCount;
  final int updatedAt;
  final String warehouseUrl;
  final String activeDepotName;
  final List<CmsDepot> depots;
  const SubscriptionEntry({
    required this.id,
    required this.name,
    this.url = '',
    this.group = '默认分组',
    this.format = 'JSON',
    this.isPrivate = false,
    this.enabled = true,
    this.rawContent = '',
    this.siteCount = 0,
    this.liveCount = 0,
    this.updatedAt = 0,
    this.warehouseUrl = '',
    this.activeDepotName = '',
    this.depots = const [],
  });
  SubscriptionEntry copyWith({
    String? id,
    String? name,
    String? url,
    String? group,
    String? format,
    bool? isPrivate,
    bool? enabled,
    String? rawContent,
    int? siteCount,
    int? liveCount,
    int? updatedAt,
    String? warehouseUrl,
    String? activeDepotName,
    List<CmsDepot>? depots,
  }) {
    return SubscriptionEntry(
      id: id ?? this.id,
      name: name ?? this.name,
      url: url ?? this.url,
      group: group ?? this.group,
      format: format ?? this.format,
      isPrivate: isPrivate ?? this.isPrivate,
      enabled: enabled ?? this.enabled,
      rawContent: rawContent ?? this.rawContent,
      siteCount: siteCount ?? this.siteCount,
      liveCount: liveCount ?? this.liveCount,
      updatedAt: updatedAt ?? this.updatedAt,
      warehouseUrl: warehouseUrl ?? this.warehouseUrl,
      activeDepotName: activeDepotName ?? this.activeDepotName,
      depots: depots ?? this.depots,
    );
  }

  bool get isEffectivelyPrivate =>
      isPrivate || group.contains('隐私') || group.contains('私密');
  Map<String, dynamic> toJson() => {
    'id': id,
    'name': name,
    'url': url,
    'group': group,
    'format': format,
    'isPrivate': isEffectivelyPrivate,
    'enabled': enabled,
    'rawContent': rawContent,
    'siteCount': siteCount,
    'liveCount': liveCount,
    'updatedAt': updatedAt,
    'warehouseUrl': warehouseUrl,
    'activeDepotName': activeDepotName,
    'depots': depots.map((d) => d.toJson()).toList(),
  };
  factory SubscriptionEntry.fromJson(Map<String, dynamic> json) {
    final g = (json['group'] ?? '').toString().trim();
    final f = (json['format'] ?? '').toString().trim();
    final cleanGroup = g.isEmpty ? '默认分组' : g;
    return SubscriptionEntry(
      id: (json['id'] ?? '').toString().trim(),
      name: (json['name'] ?? '订阅源').toString().trim(),
      url: (json['url'] ?? '').toString().trim(),
      group: cleanGroup,
      format: f.isEmpty ? 'JSON' : f,
      isPrivate:
          json['isPrivate'] == true ||
          json['private'] == true ||
          json['hidden'] == true ||
          (json['space'] ?? '').toString().trim().toLowerCase() == 'private' ||
          cleanGroup.contains('隐私') ||
          cleanGroup.contains('私密'),
      enabled: json['enabled'] != false,
      rawContent: (json['rawContent'] ?? '').toString(),
      siteCount: (json['siteCount'] as num?)?.toInt() ?? 0,
      liveCount: (json['liveCount'] as num?)?.toInt() ?? 0,
      updatedAt: (json['updatedAt'] as num?)?.toInt() ?? 0,
      warehouseUrl: (json['warehouseUrl'] ?? '').toString(),
      activeDepotName: (json['activeDepotName'] ?? '').toString(),
      depots: (json['depots'] as List? ?? const [])
          .whereType<Map>()
          .map((d) => CmsDepot.fromJson(Map<String, dynamic>.from(d)))
          .toList(),
    );
  }
}

class CmsFilter {
  final String primaryTab;
  final String categoryId;
  final String genreLabel;
  final String area;
  final String year;
  const CmsFilter({
    this.primaryTab = 'recommend',
    this.categoryId = '',
    this.genreLabel = '',
    this.area = '',
    this.year = '',
  });
  bool get hasSubFilter =>
      categoryId.isNotEmpty ||
      genreLabel.isNotEmpty ||
      area.isNotEmpty ||
      year.isNotEmpty;
  int get activeDimensionCount =>
      (categoryId.isNotEmpty || genreLabel.isNotEmpty ? 1 : 0) +
      (area.isNotEmpty ? 1 : 0) +
      (year.isNotEmpty ? 1 : 0);
  CmsFilter copyWith({
    String? primaryTab,
    String? categoryId,
    String? genreLabel,
    String? area,
    String? year,
  }) {
    return CmsFilter(
      primaryTab: primaryTab ?? this.primaryTab,
      categoryId: categoryId ?? this.categoryId,
      genreLabel: genreLabel ?? this.genreLabel,
      area: area ?? this.area,
      year: year ?? this.year,
    );
  }
}

class CmsSite {
  static const String statusOk = 'ok';
  static const String statusNeedsJar = 'needs-jar';
  static const String statusUnsupportedType = 'unsupported-type';
  static const String statusAdapterMissing = 'adapter-missing';
  static const String statusExtTooLarge = 'ext-too-large';
  static const String statusCustomSiteUrl = 'custom-site-url';
  static const String statusParserRequired = 'parser-required';
  static const int maxExtSize = 128 * 1024;

  final String key;
  final String? originalKey;
  String get sourceKey => originalKey ?? key;
  final String name;
  final int type;
  final String api;
  final String? originalApi;
  String get sourceApi => originalApi ?? api;
  final String playUrl;
  final bool searchable;
  final String ext;
  final bool extTooLarge;
  final bool requiresParser;
  /// Original JSON string value for full-name JS Spider init. [ext] keeps the
  /// existing normalized URL/plugin representation; object values have no raw string.
  final String? rawExtension;
  /// Site override and the owning subscription's plugin declaration, respectively.
  /// Keep both on the site: a merged subscription has no single global plugin.
  final String jar;
  final String spider;
  String get pluginReference => jar.isNotEmpty ? jar : spider;
  final Map<String, String> headers;
  final String group;
  final bool isPrivate;
  final String subscriptionId;
  const CmsSite({
    required this.key,
    this.originalKey,
    this.originalApi,
    required this.name,
    required this.type,
    required this.api,
    this.playUrl = '',
    this.searchable = true,
    this.ext = '',
    this.extTooLarge = false,
    this.requiresParser = false,
    this.rawExtension,
    this.jar = '',
    this.spider = '',
    this.headers = const {},
    this.group = '默认分组',
    this.isPrivate = false,
    this.subscriptionId = '',
  });

  bool get isExtTooLarge => extTooLarge || ext.length > maxExtSize;

  CmsSite copyWith({
    String? key,
    String? name,
    int? type,
    String? api,
    String? playUrl,
    bool? searchable,
    String? ext,
    bool? extTooLarge,
    bool? requiresParser,
    String? rawExtension,
    String? jar,
    String? spider,
    Map<String, String>? headers,
    String? group,
    bool? isPrivate,
    String? subscriptionId,
  }) {
    return CmsSite(
      key: key ?? this.key,
      originalKey: originalKey ?? this.key,
      originalApi: originalApi ?? this.api,
      name: name ?? this.name,
      type: type ?? this.type,
      api: api ?? this.api,
      playUrl: playUrl ?? this.playUrl,
      searchable: searchable ?? this.searchable,
      ext: ext ?? this.ext,
      extTooLarge: extTooLarge ?? this.extTooLarge,
      requiresParser: requiresParser ?? this.requiresParser,
      rawExtension: rawExtension ?? (ext == null ? this.rawExtension : null),
      jar: jar ?? this.jar,
      spider: spider ?? this.spider,
      headers: headers ?? this.headers,
      group: group ?? this.group,
      isPrivate: isPrivate ?? this.isPrivate,
      subscriptionId: subscriptionId ?? this.subscriptionId,
    );
  }

  bool get isHttpApi {
    final lower = api.trim().toLowerCase();
    return lower.startsWith('http://') || lower.startsWith('https://');
  }

  bool get isM3uVodApi {
    return api.trim().toLowerCase().startsWith('m3u_vod://');
  }

  bool get isScriptOrJarApi {
    final lower = api.trim().toLowerCase().split('?').first;
    return isRemoteScriptSource ||
        isPythonSource ||
        lower.startsWith('csp_') ||
        lower.startsWith('hipy_') ||
        lower.startsWith('py_') ||
        lower.endsWith('.js') ||
        lower.endsWith('.mjs') ||
        lower.endsWith('.jar') ||
        lower.endsWith('.py');
  }

  bool get isJavaScriptSource {
    final lowerApi = api.trim().toLowerCase();
    final path = lowerApi.split(RegExp(r'[?#]')).first;
    final extTrim = ext.trim();
    final extLower = extTrim.toLowerCase();
    final extHead = extLower.split(RegExp(r'\$\$\$|\$|\s')).first;
    final extPath = extHead.split(RegExp(r'[?#]')).first;
    final extIsJs = extPath.endsWith('.js') || extPath.endsWith('.mjs');
    final extIsHttpJs =
        extIsJs &&
        (extHead.startsWith('http://') || extHead.startsWith('https://'));
    final isExplicitJsCsp = lowerApi.contains('drpy') ||
        RegExp(
          r'^csp_(?:js|javascript|quickjs|catjs|catvod|openjs)(?:v?\d+|guard|spider)*$',
        ).hasMatch(lowerApi);
    final extHasJsOrUrlOrInline = extIsJs ||
        extHead.startsWith('http://') ||
        extHead.startsWith('https://') ||
        extTrim.startsWith('{') ||
        extLower.contains('var rule') ||
        extLower.contains('let rule') ||
        extLower.contains('const rule') ||
        extLower.contains('export ') ||
        extLower.contains('module.exports') ||
        extLower.contains('__jsevalreturn');
    return api == 'csp_LocalScript.js' ||
        ((type == 3 || type == 1 || type == 0 || type == -1) &&
            isHttpApi &&
            (path.endsWith('.js') || path.endsWith('.mjs'))) ||
        (type == 3 && isExplicitJsCsp && extHasJsOrUrlOrInline) ||
        (type == 3 &&
            !isHttpApi &&
            extIsHttpJs &&
            !CspBridge.isP2pOnlySite(this));
  }

  /// TVBox type 3 declares a script, even when a gateway hides its extension.
  /// Android JARs still require their own runtime/explicit portable adapter.
  bool get isRemoteScriptSource => type == 3 && isHttpApi &&
      Uri.tryParse(api)?.path.toLowerCase().endsWith('.jar') != true;

  bool get isDrpySource {
    final lowerApi = api.trim().toLowerCase();
    return api == 'csp_LocalRule.js' ||
        RegExp(r'^csp_drpy(?:2|3|s|hiker|_?js)?(?:v?\d+|guard|spider)*$')
            .hasMatch(lowerApi);
  }

  bool get isPythonSource {
    final lowerApi = api.trim().toLowerCase();
    final apiPath = lowerApi.split(RegExp(r'[?#]')).first;
    final extTrim = ext.trim().toLowerCase();
    final extHead = extTrim.split(RegExp(r'\$\$\$|\$|\s')).first;
    final extPath = extHead.split(RegExp(r'[?#]')).first;
    if (api == 'csp_LocalScript.py') return true;
    if (isHttpApi && apiPath.endsWith('.py')) {
      return type == 3 || type == 4 || type == -1;
    }
    if ((type == 3 || type == 4) && extPath.endsWith('.py')) {
      if (lowerApi.startsWith('csp_hipy') ||
          lowerApi.startsWith('hipy_') ||
          lowerApi.startsWith('csp_py') ||
          lowerApi.startsWith('py_')) {
        return true;
      }
      if ((extHead.startsWith('http://') || extHead.startsWith('https://')) &&
          !CspBridge.isP2pOnlySite(this)) {
        return true;
      }
    }
    return false;
  }

  /// Supports standard JSON/XML CMS (`type` 0 or 1), remote HTTP spider endpoints (`type` 4),
  /// M3U/TXT VOD playlists (`m3u_vod://`), and TVBox `csp_*` / `.js` spider sites via `CspBridge`.
  bool get isEmby => api.startsWith('emby://account/');
  bool get isCatPaw => api.startsWith('catpaw://');
  bool get usesAdapterPack =>
      key != 'mydrive' &&
      !isExtTooLarge &&
      (type == 3 || isScriptOrJarApi) &&
      !CspBridge.hasAdapter(this) &&
      SpiderPluginRegistry.instance.matchAdapterRule(this) != null;

  bool get usesSpiderGateway =>
      key != 'mydrive' &&
      !isExtTooLarge &&
      (type == 3 || isScriptOrJarApi) &&
      !CspBridge.hasAdapter(this) &&
      SpiderPluginRegistry.instance.matchAdapterRule(this) == null &&
      SpiderPluginRegistry.instance.canGatewayHandle(this);

  bool get canBrowse =>
      key != 'mydrive' &&
      (isEmby ||
          isCatPaw ||
          (type == 4 && isHttpApi) ||
          (isScriptOrJarApi
              ? (CspBridge.hasAdapter(this) ||
                    SpiderPluginRegistry.instance.hasPluginOrGatewaySupport(
                      this,
                    ))
              : isM3uVodApi ||
                    ((isHttpApi || isScriptOrJarApi) &&
                        (type == 0 ||
                            type == 1 ||
                            type == 4 ||
                            type == 3 ||
                            type == -1))));
  bool get isEffectivelyPrivate =>
      isPrivate || group.contains('隐私') || group.contains('私密');
  bool get requiresPluginRuntime => !canBrowse;
  String get capabilityStatus {
    if (isExtTooLarge) {
      return statusExtTooLarge;
    }
    if (key == 'mydrive') {
      return statusUnsupportedType;
    }
    if ((type == 3 || isScriptOrJarApi) &&
        (CspBridge.hasAdapter(this) ||
            SpiderPluginRegistry.instance.hasPluginOrGatewaySupport(this))) {
      return statusOk;
    }
    if (isEmby || isCatPaw || isM3uVodApi || (type == 4 && isHttpApi)) {
      return statusOk;
    }
    if ((type == 3 || isScriptOrJarApi) && CspBridge.isNetdiskSite(this)) {
      return statusAdapterMissing;
    }
    if (type == 3 || isScriptOrJarApi) {
      return statusNeedsJar;
    }
    if (type != 0 && type != 1 && type != 4 && !(type == -1 && isHttpApi)) {
      return statusUnsupportedType;
    }
    if (!isHttpApi) {
      return statusCustomSiteUrl;
    }
    return statusOk;
  }

  /// Non-blocking playback-stage hint for sites marked `parse: 1` without a built-in `playUrl`.
  String get playbackHint {
    if (requiresParser && playUrl.trim().isEmpty) {
      return capabilityReason(statusParserRequired);
    }
    return '';
  }

  static String capabilityReason(String status) {
    return switch (status) {
      statusOk => '正常可用',
      statusNeedsJar => '此来源需要 Spider / JS / JAR 运行环境，基础版尚未支持',
      statusUnsupportedType => '暂不支持此类型来源，已保留在列表中',
      statusAdapterMissing => '此网盘源的原始插件尚未适配当前设备，无法读取原始网盘线路',
      statusExtTooLarge => '扩展参数超过大小上限，无法加载',
      statusCustomSiteUrl => '此来源不是可直接请求的 HTTP(S) CMS',
      statusParserRequired => '需要解析器，当前环境缺少可用解析配置',
      _ => '此来源暂不可用',
    };
  }

  String get limitation => unsupportedReason;

  bool get supported => capabilityStatus == statusOk;

  String get unsupportedReason {
    final status = capabilityStatus;
    if (status == statusOk || status == statusExtTooLarge) {
      return capabilityReason(status);
    }
    final lowerApi = api.trim().toLowerCase();
    if (lowerApi.startsWith('csp_sixv')) {
      return '该线路依赖 P2P / 磁力种子协议，受当前系统沙盒限制暂不支持';
    }
    if (CspBridge.isP2pOnlySite(this)) {
      return '需 Android 原生 P2P 组件，macOS 可用跨源搜索兜底';
    }
    if (lowerApi == 'csp_music' ||
        lowerApi == 'csp_musicguard' ||
        lowerApi.startsWith('csp_wexaiyueyue') ||
        lowerApi.startsWith('csp_ainewguanying') ||
        lowerApi.startsWith('csp_ainewlibvio') ||
        lowerApi.startsWith('csp_soaipansoo')) {
      return '该线路依赖交互式人机验证，当前设备暂不支持';
    }
    if (lowerApi.startsWith('csp_aipan1me')) {
      return '该线路依赖论坛回复解锁，当前设备暂不支持';
    }
    if (lowerApi.startsWith('csp_aidj') ||
        lowerApi.startsWith('csp_manjuaihongguo') ||
        lowerApi.startsWith('csp_bookhongguo')) {
      return '该线路使用专有加密流保护，当前设备暂不支持';
    }
    if (lowerApi.startsWith('csp_emby') ||
        lowerApi.startsWith('csp_alist') ||
        lowerApi.startsWith('csp_webdav') ||
        lowerApi.startsWith('csp_diyvod') ||
        lowerApi.startsWith('csp_fakeai115')) {
      return '该线路为自建服务模板（Emby / AList / WebDAV），需配置私有服务器参数';
    }
    if (lowerApi.startsWith('csp_maiduidui')) {
      return '该线路上游接口启用了专有设备签名限制，当前设备暂不支持';
    }
    if (lowerApi.startsWith('csp_sportaifeiqiu')) {
      return '该线路上游接口已失效或停服，当前暂不可用';
    }
    if (lowerApi.startsWith('csp_sssp')) {
      return '该线路包含受限第三方插件接口，当前设备暂不支持';
    }
    if (CspBridge.guardAdapterFor(this) != null) {
      return capabilityReason(status);
    }
    if (lowerApi.startsWith('csp_manjuai') ||
        lowerApi.startsWith('csp_duanjuai') ||
        lowerApi.startsWith('csp_anime') ||
        lowerApi.startsWith('csp_book') ||
        lowerApi.startsWith('csp_childrenai') ||
        lowerApi.startsWith('csp_musicai') ||
        lowerApi.startsWith('csp_sportai') ||
        lowerApi.startsWith('csp_liveaibili')) {
      return '该线路依赖 Android 原生加密组件（.so），iOS 与桌面端暂不支持';
    }
    return capabilityReason(capabilityStatus);
  }

  /// Detailed, actionable troubleshooting guidance for unknown or unadapted
  /// plugins (preserving [unsupportedReason] verbatim for legacy diagnostics).
  String get actionableUnsupportedHint {
    final base = unsupportedReason;
    final status = capabilityStatus;
    if (status == statusOk) return base;
    final cleanApi = api.trim();
    final apiTag = cleanApi.isNotEmpty &&
            !cleanApi.startsWith('http://') &&
            !cleanApi.startsWith('https://')
        ? '（插件标识：$cleanApi）'
        : '';
    if (CspBridge.isP2pOnlySite(this)) {
      return '$base$apiTag\n\n处理建议：需 Android 原生 P2P 组件，macOS 可用跨源搜索兜底。';
    }
    if (CspBridge.guardAdapterFor(this) != null &&
        pluginReference.trim().isEmpty) {
      return '$base$apiTag\n\n处理建议：当前订阅缺少该站点所需的 spider / jar 插件地址，请补全原订阅配置后重新导入，或在「设置 → 蜘蛛扩展与网关」导入适配包 / 连接局域网蜘蛛网关。';
    }
    if (WoggNetdiskAdapter.matchesApiName(cleanApi) && ext.trim().isEmpty) {
      return '$base$apiTag\n\n处理建议：当前网盘站点缺少站点域名配置（ext），请在原订阅中补全，或在「切换片源」中编辑线路补充站点地址。';
    }
    if (status == statusAdapterMissing) {
      return '$base$apiTag\n\n处理建议：可在「设置 → 蜘蛛扩展与网关」导入适配包或连接局域网 Android 蜘蛛网关，也可切换到已适配的 4K 网盘或标准 HTTP 站点。';
    }
    if (status == statusNeedsJar) {
      return '$base$apiTag\n\n处理建议：macOS 无法直接执行安卓 DEX/JAR 插件。可在「设置 → 蜘蛛扩展与网关」导入兼容适配包或连接局域网蜘蛛网关，或切换其他可用站点。';
    }
    return '$base$apiTag';
  }
}

class SiteOverride {
  final String? name;
  final String? group;
  final String? api;
  final String? playUrl;
  final String? ext;
  final bool? searchable;

  const SiteOverride({
    this.name,
    this.group,
    this.api,
    this.playUrl,
    this.ext,
    this.searchable,
  });

  bool get isEmpty =>
      name == null &&
      group == null &&
      api == null &&
      playUrl == null &&
      ext == null &&
      searchable == null;

  SiteOverride copyWith({
    String? name,
    bool clearName = false,
    String? group,
    bool clearGroup = false,
    String? api,
    bool clearApi = false,
    String? playUrl,
    bool clearPlayUrl = false,
    String? ext,
    bool clearExt = false,
    bool? searchable,
    bool clearSearchable = false,
  }) {
    return SiteOverride(
      name: clearName ? null : (name ?? this.name),
      group: clearGroup ? null : (group ?? this.group),
      api: clearApi ? null : (api ?? this.api),
      playUrl: clearPlayUrl ? null : (playUrl ?? this.playUrl),
      ext: clearExt ? null : (ext ?? this.ext),
      searchable: clearSearchable ? null : (searchable ?? this.searchable),
    );
  }

  Map<String, dynamic> toJson() => {
    if (name != null) 'name': name,
    if (group != null) 'group': group,
    if (api != null) 'api': api,
    if (playUrl != null) 'playUrl': playUrl,
    if (ext != null) 'ext': ext,
    if (searchable != null) 'searchable': searchable,
  };

  factory SiteOverride.fromJson(Map<String, dynamic> json) {
    String? optStr(String key, {bool allowEmpty = false}) {
      if (!json.containsKey(key) || json[key] == null) return null;
      if (json[key] is! String) {
        throw FormatException('线路覆盖字段 $key 类型无效');
      }
      final v = (json[key] as String).trim();
      if (!allowEmpty && v.isEmpty) return null;
      return v;
    }

    bool? optBool(String key) {
      if (!json.containsKey(key) || json[key] == null) return null;
      if (json[key] is! bool) {
        throw FormatException('线路覆盖字段 $key 类型无效');
      }
      return json[key] as bool;
    }

    return SiteOverride(
      name: optStr('name'),
      group: optStr('group'),
      api: optStr('api'),
      playUrl: optStr('playUrl', allowEmpty: true),
      ext: json.containsKey('ext') && json['ext'] is String
          ? json['ext'] as String
          : (json.containsKey('ext') && json['ext'] != null
                ? throw const FormatException('线路覆盖字段 ext 类型无效')
                : null),
      searchable: optBool('searchable'),
    );
  }

  CmsSite applyTo(CmsSite site) {
    if (isEmpty) return site;
    var nextType = site.type;
    final nextApi = api?.trim();
    if (nextApi != null && nextApi.isNotEmpty && nextApi != site.api) {
      final lower = nextApi.toLowerCase();
      if ((lower.startsWith('http://') || lower.startsWith('https://')) &&
          !lower.endsWith('.js') &&
          !lower.endsWith('.mjs') &&
          !lower.endsWith('.py') &&
          !lower.endsWith('.jar') &&
          nextType != 0 &&
          nextType != 1 &&
          nextType != 4) {
        nextType = lower.contains('xml') ? 0 : 1;
      }
    }
    final nextPlayUrl = playUrl != null ? playUrl!.trim() : site.playUrl;
    final nextExt = ext != null ? ext! : site.ext;
    return CmsSite(
      key: site.key,
      originalKey: site.sourceKey,
      originalApi: site.sourceApi,
      name: (name != null && name!.trim().isNotEmpty) ? name!.trim() : site.name,
      type: nextType,
      api: (nextApi != null && nextApi.isNotEmpty) ? nextApi : site.api,
      playUrl: nextPlayUrl,
      searchable: searchable ?? site.searchable,
      ext: nextExt,
      extTooLarge: ext != null
          ? nextExt.length > CmsSite.maxExtSize
          : site.extTooLarge,
      requiresParser: playUrl != null
          ? nextPlayUrl.isNotEmpty
          : site.requiresParser,
      rawExtension: ext != null
          ? (nextExt.isEmpty ? null : nextExt)
          : site.rawExtension,
      jar: site.jar,
      spider: site.spider,
      headers: site.headers,
      group: (group != null && group!.trim().isNotEmpty)
          ? group!.trim()
          : site.group,
      isPrivate: site.isPrivate,
      subscriptionId: site.subscriptionId,
    );
  }
}

class LiveSource {
  final String name;
  final String url;
  final Map<String, String> headers;
  final String group;
  final bool isPrivate;
  final String subscriptionId;
  /// Catalogue base URL and script owner survive subscription reloads.
  final String origin;
  final String inlineContent;
  final CmsSite? plugin;
  const LiveSource({
    required this.name,
    required this.url,
    this.headers = const {},
    this.group = '默认分组',
    this.isPrivate = false,
    this.subscriptionId = '',
    this.origin = '',
    this.inlineContent = '',
    this.plugin,
  });
  CmsSite get playbackSite => plugin ?? CmsSite(
    key: 'live:$subscriptionId:$name:$url', name: name, type: 1,
    api: url.startsWith('http') ? url : origin, headers: headers,
    group: group, isPrivate: isEffectivelyPrivate, subscriptionId: subscriptionId,
  );
  bool get isEffectivelyPrivate =>
      isPrivate || group.contains('隐私') || group.contains('私密');
  bool get isLocalPluginProxy =>
      plugin == null &&
      inlineContent.isEmpty &&
      LiveCatalogParser.isLocalPluginProxy(url);
  bool get supported {
    if (inlineContent.isNotEmpty) return true;
    if (plugin != null) return CspBridge.supportsLivePlugin(playbackSite);
    final u = url.trim();
    if (u.isEmpty || LiveCatalogParser.isLocalPluginProxy(u)) return false;
    if (u.startsWith('data:')) return u.contains('base64,');
    final uri = Uri.tryParse(u);
    return uri != null &&
        const {'http', 'https'}.contains(uri.scheme.toLowerCase()) &&
        uri.host.isNotEmpty;
  }
  LiveSource copyWith({
    String? name,
    String? url,
    Map<String, String>? headers,
    String? group,
    bool? isPrivate,
    String? subscriptionId,
    String? origin,
    String? inlineContent,
    CmsSite? plugin,
  }) {
    return LiveSource(
      name: name ?? this.name,
      url: url ?? this.url,
      headers: headers ?? this.headers,
      group: group ?? this.group,
      isPrivate: isPrivate ?? this.isPrivate,
      subscriptionId: subscriptionId ?? this.subscriptionId,
      origin: origin ?? this.origin,
      inlineContent: inlineContent ?? this.inlineContent,
      plugin: (plugin ?? this.plugin)?.copyWith(
        group: group ?? this.group, isPrivate: isPrivate ?? this.isPrivate,
        subscriptionId: subscriptionId ?? this.subscriptionId,
      ),
    );
  }
}

class CmsParse {
  final String name;
  final String url;
  final int type;
  final Map<String, String> headers;
  const CmsParse({
    required this.name,
    required this.url,
    this.type = 0,
    this.headers = const {},
  });
}

class CmsSniffRule {
  final String name;
  final List<String> hosts;
  final List<String> regex;
  final List<String> exclude;
  final String script;
  final String click;

  const CmsSniffRule({
    this.name = '',
    this.hosts = const [],
    this.regex = const [],
    this.exclude = const [],
    this.script = '',
    this.click = '',
  });

  bool get isEmpty =>
      name.trim().isEmpty &&
      hosts.isEmpty &&
      regex.isEmpty &&
      exclude.isEmpty &&
      script.trim().isEmpty &&
      click.trim().isEmpty;

  String get effectiveScript =>
      click.trim().isNotEmpty ? click.trim() : script.trim();

  String get combinedClickScript {
    final s = script.trim();
    final c = click.trim();
    final normalizedClick = c.isEmpty ? '' : _normalizeClickSnippet(c);
    if (s.isNotEmpty && normalizedClick.isNotEmpty) {
      return s == normalizedClick ? s : '$s\n$normalizedClick';
    }
    return s.isNotEmpty ? s : normalizedClick;
  }

  static String _normalizeClickSnippet(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return '';
    final looksLikeJs = trimmed.contains('(') ||
        trimmed.contains(';') ||
        trimmed.contains('=') ||
        trimmed.contains('{') ||
        trimmed.contains('=>') ||
        trimmed.contains('\n');
    if (looksLikeJs) return trimmed;
    final quoted = jsonEncode(trimmed);
    return 'try{var _el=document.querySelector($quoted);if(_el)_el.click();}catch(_){}';
  }

  bool matchesHost(String host) {
    final normalizedHost = host.trim().toLowerCase();
    if (normalizedHost.isEmpty || hosts.isEmpty) return false;
    for (final rawPattern in hosts) {
      final pattern = rawPattern.trim().toLowerCase();
      if (pattern.isEmpty) continue;
      if (pattern == '*') return true;
      if (pattern.startsWith('*.')) {
        final suffix = pattern.substring(2);
        if (suffix.isNotEmpty &&
            (normalizedHost == suffix || normalizedHost.endsWith('.$suffix'))) {
          return true;
        }
        continue;
      }
      if (pattern.startsWith('.')) {
        final suffix = pattern.substring(1);
        if (suffix.isNotEmpty &&
            (normalizedHost == suffix || normalizedHost.endsWith('.$suffix'))) {
          return true;
        }
        continue;
      }
      if (pattern.contains('*')) {
        final escaped = RegExp.escape(pattern).replaceAll(r'\*', '.*');
        if (RegExp('^$escaped\$', caseSensitive: false).hasMatch(normalizedHost)) {
          return true;
        }
        continue;
      }
      if (normalizedHost == pattern || normalizedHost.endsWith('.$pattern')) {
        return true;
      }
    }
    return false;
  }

  static List<String> _stringList(dynamic raw) {
    if (raw is List) {
      return List<String>.unmodifiable(
        raw
            .map((e) => (e ?? '').toString().trim())
            .where((s) => s.isNotEmpty),
      );
    }
    if (raw is String) {
      final trimmed = raw.trim();
      if (trimmed.isEmpty) return const [];
      return List<String>.unmodifiable([trimmed]);
    }
    return const [];
  }

  Map<String, dynamic> toJson() => {
        if (name.isNotEmpty) 'name': name,
        if (hosts.isNotEmpty) 'hosts': hosts,
        if (regex.isNotEmpty) 'regex': regex,
        if (exclude.isNotEmpty) 'exclude': exclude,
        if (script.isNotEmpty) 'script': script,
        if (click.isNotEmpty) 'click': click,
      };

  factory CmsSniffRule.fromJson(Map<String, dynamic> json) {
    return CmsSniffRule(
      name: (json['name'] ?? '').toString().trim(),
      hosts: _stringList(json['hosts'] ?? json['host']),
      regex: _stringList(json['regex']),
      exclude: _stringList(json['exclude'] ?? json['excludes']),
      script: (json['script'] ?? '').toString().trim(),
      click: (json['click'] ?? '').toString().trim(),
    );
  }
}

class CmsConfig {
  final List<CmsSite> sites;
  final List<LiveSource> lives;
  final List<CmsDepot> depots;
  final List<CmsParse> parses;
  final List<CmsSniffRule> rules;
  final List<String> ads;
  final String spider;
  final String wallpaper;
  final List<Map<String, dynamic>> doh;
  const CmsConfig({
    this.sites = const [],
    this.lives = const [],
    this.depots = const [],
    this.parses = const [],
    this.rules = const [],
    this.ads = const [],
    this.spider = '',
    this.wallpaper = '',
    this.doh = const [],
  });
  List<CmsSniffRule> sniffRulesForHost(String host) =>
      rules.where((r) => r.matchesHost(host)).toList(growable: false);
  List<CmsSite> get supportedSites => List<CmsSite>.unmodifiable(sites);
  List<CmsSite> get publicSupportedSites => sites
      .where((s) => !s.isEffectivelyPrivate)
      .toList(growable: false);
  List<CmsSite> get privateSupportedSites => sites
      .where((s) => s.isEffectivelyPrivate)
      .toList(growable: false);

  List<CmsSite> get availableSites =>
      sites.where((s) => s.supported).toList(growable: false);
  List<CmsSite> get publicAvailableSites => sites
      .where((s) => s.supported && !s.isEffectivelyPrivate)
      .toList(growable: false);
  List<CmsSite> get privateAvailableSites => sites
      .where((s) => s.supported && s.isEffectivelyPrivate)
      .toList(growable: false);

  int get availableSiteCount => availableSites.length;
  int get publicAvailableSiteCount => publicAvailableSites.length;
  List<LiveSource> get publicLives =>
      lives.where((l) => !l.isEffectivelyPrivate).toList(growable: false);
  List<LiveSource> get privateLives =>
      lives.where((l) => l.isEffectivelyPrivate).toList(growable: false);
  List<LiveSource> get supportedLives =>
      lives.where((l) => l.supported).toList(growable: false);
  List<LiveSource> get publicSupportedLives => lives
      .where((l) => l.supported && !l.isEffectivelyPrivate)
      .toList(growable: false);
  List<LiveSource> get privateSupportedLives => lives
      .where((l) => l.supported && l.isEffectivelyPrivate)
      .toList(growable: false);
  List<CmsSite> get pluginOnlySites => sites
      .where(
        (s) =>
            !s.supported &&
            !CspBridge.isMyDriveSite(s) &&
            !CspBridge.isNetdiskSite(s) &&
            !CspBridge.isP2pOnlySite(s) &&
            !(s.api.toLowerCase().startsWith('csp_xpathguard') && s.ext.trim().isEmpty),
      )
      .toList(growable: false);
  List<CmsSite> get unadaptedPluginSites => sites
      .where((s) => !s.supported && !CspBridge.isMyDriveSite(s))
      .toList(growable: false);
  Iterable<CmsSite> get scriptOwners sync* {
    yield* sites;
    for (final live in lives) {
      if (live.plugin != null) yield live.playbackSite;
    }
  }
  bool get isMultiDepotOnly =>
      sites.isEmpty && lives.isEmpty && depots.isNotEmpty;
}

class CmsCategory {
  final String id;
  final String name;

  /// MacCMS `type_pid`; empty or `0` for top-level categories.
  final String parentId;
  const CmsCategory({required this.id, required this.name, this.parentId = ''});
  bool get isTopLevel => parentId.isEmpty || parentId == '0';
}

class CmsEpisode {
  final String name;
  final String url;
  final Map<String, String> headers;

  /// Ephemeral server playback metadata; never part of subscription/history backups.
  final Map<String, dynamic> playbackSession;
  /// Short-lived quality choices returned for one episode; not saved in history.
  final List<CmsEpisode> variants;
  final String externalAudioUrl;

  /// Optional structured source metadata (e.g. Emby ParentIndexNumber / IndexNumber / ItemId)
  /// and optional file/container metadata hints used by unified episode recognition.
  final int? sourceSeasonNumber;
  final int? sourceEpisodeNumber;
  final String sourceItemId;
  final String originalFileName;
  final String directoryPath;
  final Map<String, String> containerTags;

  /// True when [name] was synthetically generated by the app (e.g. `第 1 集`
  /// or `正片` from a CMS entry whose upstream label was empty). Generated
  /// labels are for display only and must never be parsed as episode-number
  /// evidence.
  final bool nameIsGenerated;

  const CmsEpisode({
    required this.name,
    required this.url,
    this.headers = const {},
    this.playbackSession = const {},
    this.variants = const [],
    this.externalAudioUrl = '',
    this.sourceSeasonNumber,
    this.sourceEpisodeNumber,
    this.sourceItemId = '',
    this.originalFileName = '',
    this.directoryPath = '',
    this.containerTags = const {},
    this.nameIsGenerated = false,
  });
  String? get cloudProvider {
    final uri = Uri.tryParse(url);
    if (uri == null || uri.userInfo.isNotEmpty || uri.hasPort) return null;
    if (uri.scheme == 'mmcloud' && const {'uc', 'baidu', 'ali'}.contains(uri.host)) return uri.host;
    if ((uri.scheme == 'mmwogg' && uri.host == 'quark') ||
        (uri.scheme == 'mmquark' && uri.host == 'owned')) return 'quark';
    return null;
  }

  bool get isScriptEpisode => url.startsWith('mmjs://play?');
  bool get isGatewayEpisode => url.startsWith('mmgw://play?');
  bool get needsSourceResolution =>
      isScriptEpisode || isGatewayEpisode || url.startsWith('mmcloud://') || url.startsWith('mmemby://play?') || url.startsWith('mmpaw://play?') || url.startsWith('mmt4://play?') || url.startsWith('mmt4rule://play?') || url.startsWith('mmappget://play?') || url.startsWith('mmquark://owned?') || url.startsWith('mmwogg://quark?');

  /// Whether [url] points to an already-downloaded local file (offline playback).
  bool get isLocalFile {
    final raw = url.trim();
    return raw.startsWith('/') ||
        RegExp(r'^[a-zA-Z]:[\\/]').hasMatch(raw) ||
        raw.toLowerCase().startsWith('file://');
  }

  bool get isDirectPlayable {
    if (isLocalFile) return true;
    final u = url.trim().toLowerCase();
    if (!u.startsWith('http://') &&
        !u.startsWith('https://') &&
        !u.startsWith('rtmp://') &&
        !u.startsWith('rtsp://')) {
      return false;
    }
    if (u.contains('tuxiaobei.com/play/') ||
        u.contains('youlai.cn/jijiu/article/') ||
        u.contains('api.bilibili.com/x/player/playurl')) {
      return true;
    }
    final pathOnly = u.split('?').first.split('#').first;
    if (pathOnly.endsWith('.html') ||
        pathOnly.endsWith('.htm') ||
        pathOnly.contains('/share/')) {
      return false;
    }
    if (pathOnly.contains('/play/') &&
        !RegExp(
          r'\.(?:m3u8?|mp4|flv|mkv|ts|webm|mpd|mov|avi)$',
          caseSensitive: false,
        ).hasMatch(pathOnly)) {
      return false;
    }
    return true;
  }
}

class CmsLine {
  final String name;
  final List<CmsEpisode> episodes;
  const CmsLine({required this.name, required this.episodes});
}

class CmsVideo {
  final String id;
  final String title;
  final String poster;
  final String remarks;
  final String year;
  final String area;
  final String actor;
  final String description;
  final String tag;
  final double? doubanScore;
  final int? rtScore;
  final List<CmsLine> lines;
  final List<String> sourceWarnings;
  const CmsVideo({
    required this.id,
    required this.title,
    this.poster = '',
    this.remarks = '',
    this.year = '',
    this.area = '',
    this.actor = '',
    this.description = '',
    this.tag = '',
    this.doubanScore,
    this.rtScore,
    this.lines = const [],
    this.sourceWarnings = const [],
  });
}

class CmsListing {
  final int page;
  final int pageCount;
  final List<CmsVideo> videos;
  /// The requested subfilters were delegated to this source's category method.
  /// Its opaque filter values need not appear in returned video metadata.
  final bool sourceFiltered;
  const CmsListing({this.page = 1, this.pageCount = 1, this.videos = const [],
    this.sourceFiltered = false});
}

enum LiveStreamHealth {
  unknown,
  fast,
  smooth,
  slow,
  unreachable,
}

class StandaloneLiveSource {
  final String id;
  final String name;
  final String url;
  final String inlineContent;
  final String userAgent;
  final String logoTemplate;
  final bool autoCategorize;
  final bool enabled;
  final int updatedAt;

  const StandaloneLiveSource({
    required this.id,
    required this.name,
    this.url = '',
    this.inlineContent = '',
    this.userAgent = '',
    this.logoTemplate = '',
    this.autoCategorize = true,
    this.enabled = true,
    this.updatedAt = 0,
  });

  LiveSource toLiveSource() {
    final trimmedUa = userAgent.trim();
    return LiveSource(
      name: name.trim().isEmpty ? '自建直播源' : name.trim(),
      url: url.trim(),
      headers: trimmedUa.isNotEmpty ? {'User-Agent': trimmedUa} : const {},
      group: '电视直播',
      subscriptionId: 'standalone_live:$id',
      origin: url.trim(),
      inlineContent: inlineContent,
    );
  }

  StandaloneLiveSource copyWith({
    String? id,
    String? name,
    String? url,
    String? inlineContent,
    String? userAgent,
    String? logoTemplate,
    bool? autoCategorize,
    bool? enabled,
    int? updatedAt,
  }) {
    return StandaloneLiveSource(
      id: id ?? this.id,
      name: name ?? this.name,
      url: url ?? this.url,
      inlineContent: inlineContent ?? this.inlineContent,
      userAgent: userAgent ?? this.userAgent,
      logoTemplate: logoTemplate ?? this.logoTemplate,
      autoCategorize: autoCategorize ?? this.autoCategorize,
      enabled: enabled ?? this.enabled,
      updatedAt: updatedAt ?? this.updatedAt,
    );
  }

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'url': url,
        if (inlineContent.isNotEmpty) 'inlineContent': inlineContent,
        if (userAgent.isNotEmpty) 'userAgent': userAgent,
        if (logoTemplate.isNotEmpty) 'logoTemplate': logoTemplate,
        'autoCategorize': autoCategorize,
        'enabled': enabled,
        'updatedAt': updatedAt,
      };

  static StandaloneLiveSource? fromJson(dynamic raw) {
    if (raw is! Map) return null;
    final id = (raw['id'] ?? '').toString().trim();
    final name = (raw['name'] ?? '').toString().trim();
    final url = (raw['url'] ?? '').toString().trim();
    final inlineContent = (raw['inlineContent'] ?? '').toString();
    if (id.isEmpty || (url.isEmpty && inlineContent.trim().isEmpty)) {
      return null;
    }
    return StandaloneLiveSource(
      id: id,
      name: name.isEmpty ? '自建直播源' : name,
      url: url,
      inlineContent: inlineContent,
      userAgent: (raw['userAgent'] ?? '').toString().trim(),
      logoTemplate: (raw['logoTemplate'] ?? '').toString().trim(),
      autoCategorize: raw['autoCategorize'] != false,
      enabled: raw['enabled'] != false,
      updatedAt: (raw['updatedAt'] as num?)?.toInt() ?? 0,
    );
  }
}

class LiveChannel {
  final String name;
  final String group;
  final List<String> urls;
  final String logo;
  final List<CmsEpisode> streams;
  final LiveStreamHealth health;
  final int? latencyMs;
  final int? reachableCount;
  const LiveChannel({
    required this.name,
    required this.group,
    required this.urls,
    this.logo = '',
    this.streams = const [],
    this.health = LiveStreamHealth.unknown,
    this.latencyMs,
    this.reachableCount,
  });
  List<CmsEpisode> get episodes => streams.isNotEmpty ? streams : [
    for (var i = 0; i < urls.length; i++)
      CmsEpisode(name: '线路 ${i + 1}', url: urls[i]),
  ];

  LiveChannel copyWith({
    String? name,
    String? group,
    List<String>? urls,
    String? logo,
    List<CmsEpisode>? streams,
    LiveStreamHealth? health,
    int? latencyMs,
    bool clearLatency = false,
    int? reachableCount,
    bool clearReachableCount = false,
  }) {
    return LiveChannel(
      name: name ?? this.name,
      group: group ?? this.group,
      urls: urls ?? this.urls,
      logo: logo ?? this.logo,
      streams: streams ?? this.streams,
      health: health ?? this.health,
      latencyMs: clearLatency ? null : (latencyMs ?? this.latencyMs),
      reachableCount: clearReachableCount
          ? null
          : (reachableCount ?? this.reachableCount),
    );
  }

  Map<String, dynamic> toJson() => {
        'name': name,
        'group': group,
        'urls': urls,
        if (logo.isNotEmpty) 'logo': logo,
        if (streams.isNotEmpty)
          'streams': [
            for (final s in streams)
              {
                'name': s.name,
                'url': s.url,
                if (s.headers.isNotEmpty) 'headers': s.headers,
              },
          ],
        if (health != LiveStreamHealth.unknown) 'health': health.name,
        if (latencyMs != null) 'latencyMs': latencyMs,
        if (reachableCount != null) 'reachableCount': reachableCount,
      };

  static LiveChannel? fromJson(dynamic raw) {
    if (raw is! Map) return null;
    final name = (raw['name'] ?? '').toString().trim();
    final group = (raw['group'] ?? '').toString().trim();
    final urlsRaw = raw['urls'];
    final urls = urlsRaw is List
        ? urlsRaw.map((e) => e.toString()).where((e) => e.isNotEmpty).toList()
        : <String>[];
    final streamsRaw = raw['streams'];
    final streams = <CmsEpisode>[];
    if (streamsRaw is List) {
      for (final item in streamsRaw.whereType<Map>()) {
        final u = (item['url'] ?? '').toString().trim();
        if (u.isEmpty) continue;
        final hRaw = item['headers'];
        final headers = hRaw is Map
            ? hRaw.map((k, v) => MapEntry(k.toString(), v.toString()))
            : const <String, String>{};
        streams.add(CmsEpisode(
          name: (item['name'] ?? '线路 ${streams.length + 1}').toString(),
          url: u,
          headers: headers,
        ));
      }
    }
    if (name.isEmpty || (urls.isEmpty && streams.isEmpty)) return null;
    final healthStr = (raw['health'] ?? '').toString();
    final health = LiveStreamHealth.values.firstWhere(
      (h) => h.name == healthStr,
      orElse: () => LiveStreamHealth.unknown,
    );
    return LiveChannel(
      name: name,
      group: group.isEmpty ? '综合频道' : group,
      urls: urls.isNotEmpty ? urls : streams.map((s) => s.url).toList(),
      logo: (raw['logo'] ?? '').toString(),
      streams: streams,
      health: health,
      latencyMs: (raw['latencyMs'] as num?)?.toInt(),
      reachableCount: (raw['reachableCount'] as num?)?.toInt(),
    );
  }
}

class LiveGroup {
  final String name;
  final List<LiveChannel> channels;
  const LiveGroup({required this.name, required this.channels});

  Map<String, dynamic> toJson() => {
        'name': name,
        'channels': [for (final ch in channels) ch.toJson()],
      };

  static LiveGroup? fromJson(dynamic raw) {
    if (raw is! Map) return null;
    final name = (raw['name'] ?? '').toString().trim();
    final chRaw = raw['channels'];
    if (name.isEmpty || chRaw is! List) return null;
    final channels = <LiveChannel>[];
    for (final item in chRaw) {
      final parsed = LiveChannel.fromJson(item);
      if (parsed != null) channels.add(parsed);
    }
    if (channels.isEmpty) return null;
    return LiveGroup(name: name, channels: channels);
  }
}

class WatchHistoryEntry {
  /// Prefix for opaque, non-streamable, credential-free media identity tokens
  /// aligned bit-for-bit with Android `WatchHistory.windowsMediaIdentityForUrl`.
  static const String mediaIdPrefix = 'mid:v1:';
  static const String episodeKeyPrefix = 'epk1:';

  static const Set<String> _safeIdentityQueryKeys = <String>{
    'id',
    'fid',
    'file_id',
    'fileid',
    'vid',
    'item_id',
    'itemid',
    'share_id',
    'shareid',
    'fs_id',
    'fsid',
    'path',
    'name',
    'ep',
    'episode',
    'sid',
    'v',
    'p',
    'cid',
    'bvid',
    'aid',
    'playid',
    'media_id',
    'mediaid',
    'file',
    'dir',
    'folder',
    'drive_id',
    'driveid',
    'pan_id',
    'panid',
    'uk',
    'surl',
    'pwd_id',
    'vod_id',
    'nid',
    'part',
    'part_id',
    'partid',
    'ratingkey',
    'rating_key',
    'episode_id',
    'episodeid',
    'stream_id',
    'streamid',
    'asset_id',
    'assetid',
    'provider',
    'drive',
    'ref',
    'account',
    'fids',
    'channel_id',
    'channelid',
  };

  static final RegExp _canonicalMediaIdRe = RegExp(r'^mid:v1:[0-9a-f]{32}$');
  static final RegExp _canonicalEpisodeKeyRe = RegExp(r'^epk1:[0-9a-f]{24}$');
  static final RegExp _tmdbKeyRe = RegExp(r'^(?:tv|movie):\d+$');
  static final RegExp _digitsOnlyRe = RegExp(r'^\d+$');
  static final RegExp _year4Re = RegExp(r'^(?:19|20)\d{2}$');
  static final RegExp _sensitiveQueryParamRe = RegExp(
    r'(?:^|&)(?:token|sign|sig|signature|auth|auth_key|access_token|secret|pass|password|pwd|cookie|session|expires|expire|exp|key|api_key|apikey|stoken|bduss|x-oss-signature|x-amz-signature)=',
    caseSensitive: false,
  );
  static final RegExp _seasonEpRe = RegExp(
    r'(?:s|season\s*)0*(\d{1,2})\s*[._\-\s]*e(?:p)?\.?\s*0*(\d{1,4})',
    caseSensitive: false,
  );
  static final RegExp _explicitEpRe = RegExp(
    r'(?:第\s*0*(\d{1,4})\s*[集话話回期]|(?:^|[^a-z0-9])ep?\.?\s*0*(\d{1,4})(?:$|[^a-z0-9]))',
    caseSensitive: false,
  );
  static final RegExp _cnEpRe = RegExp(
    r'第\s*([一二三四五六七八九十百零两兩]{1,5})\s*[集话話回期]',
  );
  static final RegExp _seasonOnlyRe = RegExp(
    r'(?:第\s*0*(\d{1,2})\s*季|第\s*([一二三四五六七八九十]{1,3})\s*季|season\s*0*(\d{1,2})|(?:^|[^a-z0-9])s0*(\d{1,2})(?:$|[^a-z0-9]))',
    caseSensitive: false,
  );
  static final RegExp _noiseNumbersRe = RegExp(
    r'(?:\b(?:2160|1080|720|480|360)p\b|\b(?:4k|8k|2k|10bit|8bit|hdr10|dv|h264|h265|x264|x265|hevc|avc|aac|ac3|eac3|dts|ddp5\.?1|5\.1|7\.1)\b|\b(?:19|20)\d{2}\b)',
    caseSensitive: false,
  );
  static final RegExp _trailerExtraRe = RegExp(
    r'(?:预告|先导|花絮|彩蛋|特辑|宣传片|片花|定档|终极版|\b(?:pv|mv|trailer|teaser|preview|sp|ova)\b)',
    caseSensitive: false,
  );

  static bool isCanonicalMediaId(String value) =>
      _canonicalMediaIdRe.hasMatch(value.trim());

  static bool isCanonicalEpisodeKey(String value) =>
      _canonicalEpisodeKeyRe.hasMatch(value.trim());

  static bool _isLoopbackHost(String host) {
    final h = host.trim().toLowerCase();
    return h == '127.0.0.1' ||
        h == 'localhost' ||
        h == '::1' ||
        h.startsWith('127.');
  }

  static bool isSensitiveOrEphemeralUrl(String rawUrl) {
    final trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return true;
    final lower = trimmed.toLowerCase();
    if (lower.startsWith('proxy:')) return true;
    final uri = Uri.tryParse(trimmed);
    if (uri != null && uri.hasAuthority && _isLoopbackHost(uri.host)) {
      return true;
    }
    if (uri != null && uri.hasQuery && _sensitiveQueryParamRe.hasMatch(uri.query)) {
      return true;
    }
    return false;
  }

  /// Derives a deterministic, non-streamable, credential-free `mid:v1:` token
  /// aligned bit-for-bit with Android `WatchHistory.windowsMediaIdentityForUrl`.
  static String mediaIdentityForUrl(String rawUrl) {
    final trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return '';
    if (isCanonicalMediaId(trimmed)) return trimmed;

    String canonical = trimmed;
    final uri = Uri.tryParse(trimmed);
    if (uri != null && uri.scheme.isNotEmpty) {
      final scheme = uri.scheme.toLowerCase();
      if (scheme == 'proxy') return '';
      final host = uri.host.toLowerCase();
      if (uri.hasAuthority && _isLoopbackHost(host)) return '';
      final hasExplicitPort = uri.hasPort &&
          !((scheme == 'http' && uri.port == 80) ||
              (scheme == 'https' && uri.port == 443));
      final keptQuery = <String, List<String>>{};
      if (uri.hasQuery) {
        final entries = uri.queryParametersAll.entries.toList()
          ..sort((a, b) => a.key.toLowerCase().compareTo(b.key.toLowerCase()));
        for (final entry in entries) {
          final lowerKey = entry.key.toLowerCase();
          if (_safeIdentityQueryKeys.contains(lowerKey)) {
            keptQuery[lowerKey] = entry.value;
          }
        }
      }
      final buf = StringBuffer()
        ..write(scheme)
        ..write(':');
      if (uri.hasAuthority) {
        buf.write('//');
        buf.write(host);
        if (hasExplicitPort) {
          buf.write(':${uri.port}');
        }
      }
      buf.write(uri.path);
      if (keptQuery.isNotEmpty) {
        buf.write('?');
        var first = true;
        for (final entry in keptQuery.entries) {
          for (final val in entry.value) {
            if (!first) buf.write('&');
            first = false;
            buf.write(
              '${Uri.encodeQueryComponent(entry.key)}=${Uri.encodeQueryComponent(val)}',
            );
          }
        }
      }
      canonical = buf.toString();
    } else {
      canonical = trimmed.replaceAll(
        RegExp(
          r'([?&|;\s])(token|sign|sig|signature|auth|auth_key|access_token|secret|pass|password|pwd|cookie|session|expires|expire|exp|key|api_key|apikey)=[^&|;\s]*',
          caseSensitive: false,
        ),
        r'$1',
      );
    }

    if (canonical.isEmpty) return '';
    final digest = sha256.convert(utf8.encode(canonical)).toString();
    return '$mediaIdPrefix${digest.substring(0, 32)}';
  }

  /// Derives an Android-compatible `epk1:<24hex>` episode fingerprint for
  /// non-sensitive upstream URLs (returns `''` for ephemeral/signed URLs).
  static String stableEpisodeKey(String rawUrl) {
    final trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return '';
    if (isCanonicalEpisodeKey(trimmed)) return trimmed;
    if (isSensitiveOrEphemeralUrl(trimmed)) return '';
    final hashIdx = trimmed.indexOf('#');
    final noFrag = hashIdx >= 0 ? trimmed.substring(0, hashIdx) : trimmed;
    final qIdx = noFrag.indexOf('?');
    final basePart = qIdx >= 0 ? noFrag.substring(0, qIdx) : noFrag;
    final rawQuery = qIdx >= 0 ? noFrag.substring(qIdx + 1) : '';
    final lowerBase = basePart.toLowerCase();
    String canonical;
    if (lowerBase.startsWith('http://') || lowerBase.startsWith('https://')) {
      final uri = Uri.tryParse(basePart);
      if (uri == null || uri.host.isEmpty) return '';
      final proto = uri.scheme.toLowerCase();
      final host = uri.host.toLowerCase();
      final portPart = uri.hasPort &&
              !((proto == 'http' && uri.port == 80) ||
                  (proto == 'https' && uri.port == 443))
          ? ':${uri.port}'
          : '';
      canonical = '$proto://$host$portPart${uri.path}';
    } else {
      canonical = basePart;
    }
    if (canonical.isEmpty) return '';
    if (rawQuery.isNotEmpty) {
      final pairs = rawQuery
          .split('&')
          .where((p) => p.isNotEmpty)
          .where((p) {
            final eq = p.indexOf('=');
            final k = (eq >= 0 ? p.substring(0, eq) : p).toLowerCase();
            return _safeIdentityQueryKeys.contains(k);
          })
          .toList()
        ..sort();
      if (pairs.isNotEmpty) {
        canonical = '$canonical?${pairs.join('&')}';
      }
    }
    final digest = sha256.convert(utf8.encode(canonical)).toString();
    return '$episodeKeyPrefix${digest.substring(0, 24)}';
  }

  static bool _containsAsciiWord(String lower, String word) =>
      RegExp('(?:^|[^a-z0-9])$word(?:\$|[^a-z0-9])').hasMatch(lower);

  /// Canonical cross-platform netdisk drive key (`quark` / `uc` / `baidu` / `ali`),
  /// aligned with Android `WatchHistory.detectDriveKeyFromLineName`.
  static String detectDriveKeyFromLineName(String raw) {
    final lower = raw.trim().toLowerCase();
    if (lower.isEmpty) return '';
    if (lower.contains('夸克') ||
        lower.contains('夸父') ||
        lower.contains('kuake') ||
        lower.contains('quark') ||
        lower.contains('pan.quark.cn') ||
        _containsAsciiWord(lower, 'qk') ||
        lower.contains('qkpan') ||
        lower.contains('qk原画') ||
        lower.contains('qk4k') ||
        lower.contains('qk智')) {
      return 'quark';
    }
    if (lower.contains('优汐') ||
        lower.contains('优视') ||
        lower.contains('優視') ||
        lower.contains('ucpan') ||
        lower.contains('drive.uc.cn') ||
        lower.contains('fast.uc.cn') ||
        _containsAsciiWord(lower, 'uc')) {
      return 'uc';
    }
    if (lower.contains('百度') ||
        lower.contains('百盘') ||
        lower.contains('bdpan') ||
        lower.contains('摆渡') ||
        lower.contains('嘟嘟') ||
        lower.contains('baidu') ||
        lower.contains('baidupan') ||
        lower.contains('pan.baidu.com') ||
        lower.contains('yun.baidu.com') ||
        lower.contains('bdwp')) {
      return 'baidu';
    }
    if (lower.contains('阿里') ||
        lower.contains('阿雲') ||
        lower.contains('阿盤') ||
        lower.contains('阿狸') ||
        lower.contains('alipan') ||
        lower.contains('aliyundrive') ||
        lower.contains('aliyun') ||
        _containsAsciiWord(lower, 'ali')) {
      return 'ali';
    }
    return '';
  }

  static String detectDriveKeyFromUrl(String rawUrl) {
    var trimmed = rawUrl.trim().toLowerCase();
    if (trimmed.isEmpty) return '';
    if (trimmed.startsWith('mmshare://')) {
      trimmed = trimmed.substring('mmshare://'.length);
    } else if (trimmed.startsWith('push://')) {
      trimmed = trimmed.substring('push://'.length);
    }
    if (trimmed.startsWith('quark://') || trimmed.contains('pan.quark.cn')) {
      return 'quark';
    }
    if (trimmed.startsWith('uc://') ||
        trimmed.contains('drive.uc.cn') ||
        trimmed.contains('fast.uc.cn')) {
      return 'uc';
    }
    if (trimmed.startsWith('baidu://') ||
        trimmed.contains('pan.baidu.com') ||
        trimmed.contains('yun.baidu.com')) {
      return 'baidu';
    }
    if (trimmed.startsWith('ali://') ||
        trimmed.startsWith('alipan://') ||
        trimmed.contains('alipan.com') ||
        trimmed.contains('aliyundrive.com')) {
      return 'ali';
    }
    return '';
  }

  static String extractShareUrl(String rawUrl) {
    var trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return '';
    if (trimmed.toLowerCase().startsWith('mmshare://')) {
      trimmed = trimmed.substring('mmshare://'.length).trim();
    }
    final lower = trimmed.toLowerCase();
    if (lower.contains('pan.quark.cn/s/') ||
        lower.contains('drive.uc.cn/s/') ||
        lower.contains('fast.uc.cn/s/') ||
        lower.contains('pan.baidu.com/s/') ||
        lower.contains('alipan.com/s/') ||
        lower.contains('aliyundrive.com/s/')) {
      final qIdx = trimmed.indexOf('?');
      final hIdx = trimmed.indexOf('#');
      var cut = trimmed.length;
      if (qIdx >= 0 && qIdx < cut) cut = qIdx;
      if (hIdx >= 0 && hIdx < cut) cut = hIdx;
      return trimmed.substring(0, cut).trim();
    }
    return '';
  }

  static String sanitizeDriveKey(String raw) {
    final lower = raw.trim().toLowerCase();
    if (const {'quark', 'uc', 'baidu', 'ali'}.contains(lower)) {
      return lower;
    }
    return detectDriveKeyFromLineName(lower);
  }

  static int? _parseCnNumeral(String raw) {
    const map = <String, int>{
      '零': 0,
      '〇': 0,
      '一': 1,
      '二': 2,
      '两': 2,
      '兩': 2,
      '三': 3,
      '四': 4,
      '五': 5,
      '六': 6,
      '七': 7,
      '八': 8,
      '九': 9,
    };
    var total = 0;
    var current = 0;
    for (final rune in raw.runes) {
      final ch = String.fromCharCode(rune);
      if (ch == '百') {
        total += (current == 0 ? 1 : current) * 100;
        current = 0;
      } else if (ch == '十') {
        total += (current == 0 ? 1 : current) * 10;
        current = 0;
      } else if (map.containsKey(ch)) {
        current = map[ch]!;
      } else {
        return null;
      }
    }
    total += current;
    return total > 0 ? total : null;
  }

  static ({int? season, int? episode}) extractSeasonAndEpisode(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return (season: null, episode: null);
    int? season;
    int? episode;
    final se = _seasonEpRe.firstMatch(trimmed);
    if (se != null) {
      season = int.tryParse(se.group(1)!);
      episode = int.tryParse(se.group(2)!);
      return (season: season, episode: episode);
    }
    final sm = _seasonOnlyRe.firstMatch(trimmed);
    if (sm != null) {
      season = int.tryParse(sm.group(1) ?? sm.group(3) ?? sm.group(4) ?? '') ??
          (sm.group(2) != null ? _parseCnNumeral(sm.group(2)!) : null);
    }
    final em = _explicitEpRe.firstMatch(trimmed);
    if (em != null) {
      episode = int.tryParse(em.group(1) ?? em.group(2) ?? '');
      return (season: season, episode: episode);
    }
    final cn = _cnEpRe.firstMatch(trimmed);
    if (cn != null) {
      episode = _parseCnNumeral(cn.group(1)!);
      return (season: season, episode: episode);
    }
    final stripped = trimmed
        .replaceAll(_noiseNumbersRe, ' ')
        .replaceAll(
          RegExp(r'\.(?:mkv|mp4|m4v|ts|flv|avi|mov|m3u8|webm)\b', caseSensitive: false),
          ' ',
        );
    int? looseFound;
    for (final m in RegExp(r'(?:^|[^0-9])0*(\d{1,4})(?:$|[^0-9])').allMatches(stripped)) {
      final v = int.tryParse(m.group(1)!);
      if (v != null && v > 0 && v <= 2000) {
        looseFound = v;
      }
    }
    return (season: season, episode: looseFound);
  }

  static String sanitizeTmdbKey(String raw) {
    final trimmed = raw.trim().toLowerCase();
    final m = RegExp(r'^(movie|tv):(\d+)$').firstMatch(trimmed);
    if (m == null) return '';
    return '${m.group(1)}:${m.group(2)}';
  }

  static String sanitizeDoubanId(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return '';
    final m = RegExp(r'(\d{5,12})').firstMatch(trimmed);
    return m?.group(1) ?? '';
  }

  static String sanitizeMediaYear(String raw) {
    final m = RegExp(r'(?<!\d)((?:19|20)\d{2})(?!\d)').firstMatch(raw);
    return m?.group(1) ?? '';
  }

  static int? extractEpisodeNumber(String raw) =>
      extractSeasonAndEpisode(raw).episode;

  static bool isGenericEpisodeLabel(String raw) {
    final lower = raw.trim().toLowerCase();
    if (lower.isEmpty) return true;
    return const <String>{
      '正片',
      '全集',
      '高清',
      '超清',
      '蓝光',
      '原画',
      '极速',
      '流畅',
      '4k',
      '2k',
      '1080p',
      '720p',
      'hd',
      'bd',
      'tc',
      'ts',
      '国语',
      '粤语',
      '中字',
      '播放',
      '原画播放',
      '4k 原画',
      '4k原画',
    }.contains(lower);
  }

  static bool isTrailerOrExtraName(String raw) =>
      raw.trim().isNotEmpty && _trailerExtraRe.hasMatch(raw.trim());

  final String site;
  final String id;
  final String title;
  final String poster;
  final String line;
  final String lineId;
  final String driveKey;
  final String episode;
  final String episodeKey;
  final String episodeMediaId;
  final String shareUrl;
  final String tmdbKey;
  final String doubanId;
  final String mediaYear;
  final int index;
  final int position;
  final int duration;
  final int updated;
  const WatchHistoryEntry({
    required this.site,
    required this.id,
    required this.title,
    this.poster = '',
    this.line = '',
    this.lineId = '',
    this.driveKey = '',
    this.episode = '',
    this.episodeKey = '',
    this.episodeMediaId = '',
    this.shareUrl = '',
    this.tmdbKey = '',
    this.doubanId = '',
    this.mediaYear = '',
    this.index = 0,
    this.position = 0,
    this.duration = 0,
    this.updated = 0,
  });

  String get effectiveDriveKey {
    final direct = sanitizeDriveKey(driveKey);
    if (direct.isNotEmpty) return direct;
    final fromShare = detectDriveKeyFromUrl(shareUrl);
    if (fromShare.isNotEmpty) return fromShare;
    return detectDriveKeyFromLineName(line);
  }

  String get effectiveMediaId {
    final trimmed = episodeMediaId.trim();
    if (trimmed.isEmpty) return '';
    return isCanonicalMediaId(trimmed) ? trimmed : mediaIdentityForUrl(trimmed);
  }

  String get effectiveEpisodeKey {
    final trimmed = episodeKey.trim();
    if (trimmed.isEmpty) return '';
    return isCanonicalEpisodeKey(trimmed) ? trimmed : stableEpisodeKey(trimmed);
  }

  /// Checks whether [candidateLineName] / [candidateEpisodeUrl] refers to the
  /// same playback line or equivalent netdisk drive (e.g. Android `夸父智1` <->
  /// macOS `夸克网盘`, Android `嘟嘟无限2` <-> macOS `百度网盘 5`).
  bool isCompatibleLine(
    String candidateLineName, {
    String candidateLineId = '',
    String candidateEpisodeUrl = '',
  }) {
    final histDrive = effectiveDriveKey;
    final candDrive = detectDriveKeyFromUrl(candidateEpisodeUrl).isNotEmpty
        ? detectDriveKeyFromUrl(candidateEpisodeUrl)
        : detectDriveKeyFromLineName(candidateLineName);
    if (histDrive.isNotEmpty && candDrive.isNotEmpty) {
      return histDrive == candDrive;
    }
    if (lineId.trim().isNotEmpty &&
        candidateLineId.trim().isNotEmpty &&
        lineId.trim() == candidateLineId.trim()) {
      return true;
    }
    final hl = line.trim().toLowerCase();
    final cl = candidateLineName.trim().toLowerCase();
    if (hl.isEmpty || cl.isEmpty) return true;
    return hl == cl;
  }

  /// Cross-platform episode matcher aligned with Android `HistoryResumeMatcher`:
  /// matches by `episodeMediaId` / `episodeKey`, then compatible line + exact
  /// episode name, then compatible line + season & episode number, and finally
  /// compatible line + index when neither side carries conflicting episode IDs.
  bool matchesEpisode({
    required String candidateLineName,
    required String candidateEpisodeName,
    String candidateEpisodeUrl = '',
    required int candidateIndex,
    String candidateLineId = '',
    int? candidateEpisodeNumber,
    int? candidateSeasonNumber,
  }) {
    final histDrive = effectiveDriveKey;
    final candDrive = detectDriveKeyFromUrl(candidateEpisodeUrl).isNotEmpty
        ? detectDriveKeyFromUrl(candidateEpisodeUrl)
        : detectDriveKeyFromLineName(candidateLineName);
    if (histDrive.isNotEmpty && candDrive.isNotEmpty && histDrive != candDrive) {
      return false;
    }

    final histParsed = extractSeasonAndEpisode(episode);
    final candParsed = extractSeasonAndEpisode(candidateEpisodeName);
    final histEpNum = histParsed.episode;
    final candEpNum = candidateEpisodeNumber ?? candParsed.episode;
    final histSeason = histParsed.season;
    final candSeason = candidateSeasonNumber ?? candParsed.season;
    final histTrailer = isTrailerOrExtraName(episode);
    final candTrailer = isTrailerOrExtraName(candidateEpisodeName);

    if (histTrailer != candTrailer) return false;
    if (histEpNum != null && candEpNum != null && histEpNum != candEpNum) {
      return false;
    }
    if (histSeason != null && candSeason != null && histSeason != candSeason) {
      return false;
    }

    // Tier 0: Unique confirmed cross-platform fingerprint (`mid:v1:` or `epk1:`).
    final storedMid = effectiveMediaId;
    final candMid = mediaIdentityForUrl(candidateEpisodeUrl);
    if (storedMid.isNotEmpty && candMid.isNotEmpty && storedMid == candMid) {
      return true;
    }
    final storedEpKey = effectiveEpisodeKey;
    final candEpKey = stableEpisodeKey(candidateEpisodeUrl);
    if (storedEpKey.isNotEmpty &&
        candEpKey.isNotEmpty &&
        storedEpKey == candEpKey) {
      return true;
    }

    if (!isCompatibleLine(
      candidateLineName,
      candidateLineId: candidateLineId,
      candidateEpisodeUrl: candidateEpisodeUrl,
    )) {
      return false;
    }

    // Tier 1: Exact non-generic episode title match.
    final he = episode.trim();
    final ce = candidateEpisodeName.trim();
    if (he.isNotEmpty && !isGenericEpisodeLabel(he) && he == ce) {
      return true;
    }

    // Tier 2: Season + Episode number match (bridges Android `第54集` <-> macOS `S01E54.4K.mp4`).
    if (histEpNum != null && candEpNum != null && histEpNum == candEpNum) {
      return true;
    }

    // Tier 3: Index fallback when neither side has conflicting episode numbers.
    if (histEpNum == null && candEpNum == null && index == candidateIndex) {
      return true;
    }
    if (isGenericEpisodeLabel(he) && index == candidateIndex) {
      return true;
    }
    return false;
  }

  WatchHistoryEntry copyWith({
    String? site,
    String? id,
    String? title,
    String? poster,
    String? line,
    String? lineId,
    String? driveKey,
    String? episode,
    String? episodeKey,
    String? episodeMediaId,
    String? shareUrl,
    String? tmdbKey,
    String? doubanId,
    String? mediaYear,
    int? index,
    int? position,
    int? duration,
    int? updated,
  }) => WatchHistoryEntry(
    site: site ?? this.site,
    id: id ?? this.id,
    title: title ?? this.title,
    poster: poster ?? this.poster,
    line: line ?? this.line,
    lineId: lineId ?? this.lineId,
    driveKey: driveKey ?? this.driveKey,
    episode: episode ?? this.episode,
    episodeKey: episodeKey ?? this.episodeKey,
    episodeMediaId: episodeMediaId ?? this.episodeMediaId,
    shareUrl: shareUrl ?? this.shareUrl,
    tmdbKey: tmdbKey ?? this.tmdbKey,
    doubanId: doubanId ?? this.doubanId,
    mediaYear: mediaYear ?? this.mediaYear,
    index: index ?? this.index,
    position: position ?? this.position,
    duration: duration ?? this.duration,
    updated: updated ?? this.updated,
  );

  String get key => '$site\n$id';
  bool get complete =>
      duration >= 60000 &&
      position >= duration - (duration * 0.05).round().clamp(15000, 120000);
  int get resumePosition => complete ? 0 : (position < 0 ? 0 : position);
  double get progressFraction {
    if (duration <= 0) return 0.0;
    return (position / duration).clamp(0.0, 1.0);
  }

  Map<String, dynamic> toJson() {
    final effLineId = lineId.trim();
    final effDrive = sanitizeDriveKey(driveKey);
    final effEpKey = effectiveEpisodeKey;
    final effMediaId = effectiveMediaId;
    final effShare = extractShareUrl(shareUrl);
    final effTmdb = _tmdbKeyRe.hasMatch(tmdbKey.trim()) ? tmdbKey.trim() : '';
    final effDouban =
        _digitsOnlyRe.hasMatch(doubanId.trim()) ? doubanId.trim() : '';
    final effYear =
        _year4Re.hasMatch(mediaYear.trim()) ? mediaYear.trim() : '';
    return {
      'site': site,
      'id': id,
      'title': title,
      'poster': poster,
      'line': line,
      if (effLineId.isNotEmpty) 'lineId': effLineId,
      if (effDrive.isNotEmpty) 'driveKey': effDrive,
      'episode': episode,
      if (effEpKey.isNotEmpty) 'episodeKey': effEpKey,
      if (effMediaId.isNotEmpty) 'episodeMediaId': effMediaId,
      if (effShare.isNotEmpty) 'shareUrl': effShare,
      if (effTmdb.isNotEmpty) 'tmdbKey': effTmdb,
      if (effDouban.isNotEmpty) 'doubanId': effDouban,
      if (effYear.isNotEmpty) 'mediaYear': effYear,
      'index': index,
      'position': position < 0 ? 0 : position,
      'duration': duration < 0 ? 0 : duration,
      'updated': updated,
    };
  }

  factory WatchHistoryEntry.fromJson(Map<String, dynamic> json) {
    final pos = (json['position'] as num?)?.toInt() ?? 0;
    final dur = (json['duration'] as num?)?.toInt() ?? 0;
    final rawLine = (json['line'] ?? '').toString();
    final rawDrive = (json['driveKey'] ?? '').toString().trim();
    final rawShare = (json['shareUrl'] ?? '').toString().trim();
    final rawEpUrl = (json['episodeUrl'] ?? '').toString().trim();
    final rawEpKey = (json['episodeKey'] ?? '').toString().trim();
    final rawMediaId = (json['episodeMediaId'] ?? '').toString().trim();
    final derivedDrive = rawDrive.isNotEmpty
        ? sanitizeDriveKey(rawDrive)
        : (detectDriveKeyFromUrl(rawShare).isNotEmpty
            ? detectDriveKeyFromUrl(rawShare)
            : (detectDriveKeyFromUrl(rawEpUrl).isNotEmpty
                ? detectDriveKeyFromUrl(rawEpUrl)
                : detectDriveKeyFromLineName(rawLine)));
    final derivedMediaId = rawMediaId.isNotEmpty
        ? (isCanonicalMediaId(rawMediaId)
            ? rawMediaId
            : mediaIdentityForUrl(rawMediaId))
        : mediaIdentityForUrl(rawEpUrl);
    final derivedEpKey = rawEpKey.isNotEmpty
        ? (isCanonicalEpisodeKey(rawEpKey)
            ? rawEpKey
            : stableEpisodeKey(rawEpKey))
        : stableEpisodeKey(rawEpUrl);
    final rawTmdb = (json['tmdbKey'] ?? '').toString().trim();
    final rawDouban = (json['doubanId'] ?? '').toString().trim();
    final rawYear = (json['mediaYear'] ?? '').toString().trim();
    return WatchHistoryEntry(
      site: (json['site'] ?? '').toString(),
      id: (json['id'] ?? '').toString(),
      title: (json['title'] ?? '').toString(),
      poster: (json['poster'] ?? '').toString(),
      line: rawLine,
      lineId: (json['lineId'] ?? '').toString().trim(),
      driveKey: derivedDrive,
      episode: (json['episode'] ?? '').toString(),
      episodeKey: derivedEpKey,
      episodeMediaId: derivedMediaId,
      shareUrl: extractShareUrl(rawShare),
      tmdbKey: _tmdbKeyRe.hasMatch(rawTmdb) ? rawTmdb : '',
      doubanId: _digitsOnlyRe.hasMatch(rawDouban) ? rawDouban : '',
      mediaYear: _year4Re.hasMatch(rawYear) ? rawYear : '',
      index: (json['index'] as num?)?.toInt() ?? 0,
      position: pos < 0 ? 0 : pos,
      duration: dur < 0 ? 0 : dur,
      updated: (json['updated'] as num?)?.toInt() ?? 0,
    );
  }
}

class FavoriteEntry {
  final String site;
  final String id;
  final String title;
  final String poster;
  final String remarks;
  final int updated;
  const FavoriteEntry({
    required this.site,
    required this.id,
    required this.title,
    this.poster = '',
    this.remarks = '',
    this.updated = 0,
  });
  String get key => '$site\n$id';
  Map<String, dynamic> toJson() => {
    'site': site,
    'id': id,
    'title': title,
    'poster': poster,
    'remarks': remarks,
    'updated': updated,
  };
  factory FavoriteEntry.fromJson(Map<String, dynamic> json) {
    return FavoriteEntry(
      site: (json['site'] ?? '').toString(),
      id: (json['id'] ?? '').toString(),
      title: (json['title'] ?? '').toString(),
      poster: (json['poster'] ?? '').toString(),
      remarks: (json['remarks'] ?? '').toString(),
      updated: (json['updated'] as num?)?.toInt() ?? 0,
    );
  }
}
