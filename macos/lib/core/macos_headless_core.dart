// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart' show BoxFit, Size;
import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;
import 'package:package_info_plus/package_info_plus.dart';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'anime4k_controller.dart';
import 'app_log.dart';
import 'app_update.dart';
import 'bluray_iso_proxy.dart';
import 'cast_avatar_service.dart';
import 'cloud_media_proxy.dart';
import 'cms_client.dart';
import 'cms_parser.dart';
import 'cross_source_history_merger.dart';
import 'csp_bridge.dart';
import 'curated_discovery.dart';
import 'danmu/block_filter.dart';
import 'danmu/dandanplay_provider.dart';
import 'danmu/danmu_prefs.dart';
import 'danmu/provider.dart';
import 'download_service.dart';
import 'emby_library.dart';
import 'favorite_update_service.dart';
import 'lan_sync_server.dart';
import 'live_channel_organizer.dart';
import 'local_media_proxy.dart';
import 'macos_video_sync.dart';
import 'macos_window_bounds.dart';
import 'media_badges.dart';
import 'models.dart';
import 'netdisk_service.dart';
import 'netdisk_session.dart';
import 'online_subtitle_service.dart';
import 'quark_account.dart';
import 'quark_drive.dart';
import 'remote_notice.dart';
import 'resilient_http_client.dart';
import 'series_scraper.dart';
import 'spider_gateway.dart';
import 'spider_plugin_registry.dart';
import 'storage_service.dart';
import 'stylized_clearlogo_service.dart';
import 'subscription_refresh_service.dart';
import 'subtitle_layout.dart';
import 'tmdb_service.dart';
import 'tracking_rating_service.dart';
import '../ui/poster_image.dart' show PosterLoader;

typedef MacosCoreEventSink = void Function(String eventJson);
typedef MacosCuratedModuleLoader = Future<List<CmsVideo>> Function(
  CuratedModuleSpec spec, {
  required bool forceRefresh,
});
typedef MacosDanmuProviderFactory = DanmuProvider Function(
  DanmuSettings settings,
);
typedef MacosPackageInfoLoader = Future<({String version, String buildNumber})>
    Function();
typedef MacosDownloadsDirResolver = Future<Directory> Function();
typedef MacosRevealInFinderFn = Future<bool> Function(File file);
typedef MacosPosterBytesResolver = Future<Uint8List?> Function({
  required String url,
  required String title,
  required String year,
  required String videoId,
  required String siteKey,
  required bool preferHd,
  required bool isLandscape,
});
typedef MacosDetailEnricher = Future<Map<String, dynamic>?> Function({
  required CmsSite site,
  required CmsVideo video,
  required bool Function() isCancelled,
});

class _RpcException implements Exception {
  final String code;
  final String message;

  const _RpcException(this.code, this.message);

  @override
  String toString() => message;
}

class _PlaybackLeaseBundle {
  bool cancelled = false;
  CloudMediaLease? cloudLease;
  LocalMediaLease? localLease;
  BlurayIsoLease? blurayLease;
  OfflineHlsLease? offlineHlsLease;

  Future<void> close() async {
    cancelled = true;
    final tasks = <Future<void>>[];
    if (localLease != null) {
      tasks.add(localLease!.close().catchError((_) {}));
    }
    if (cloudLease != null) {
      tasks.add(cloudLease!.close().catchError((_) {}));
    }
    if (blurayLease != null) {
      tasks.add(blurayLease!.close().catchError((_) {}));
    }
    if (offlineHlsLease != null) {
      tasks.add(offlineHlsLease!.close().catchError((_) {}));
    }
    if (tasks.isNotEmpty) {
      await Future.wait(tasks);
    }
  }
}

class _CachedPrebufferedEpisode {
  final CmsEpisode episode;
  final DateTime cachedAt;

  const _CachedPrebufferedEpisode({
    required this.episode,
    required this.cachedAt,
  });

  bool isExpired(DateTime now, {Duration ttl = const Duration(seconds: 90)}) =>
      now.difference(cachedAt) > ttl;
}

/// Headless background Dart core engine bridge for the native SwiftUI macOS app.
///
/// Communicates exclusively over `marco_movie/native_core` using UTF-8 JSON
/// request/response envelopes and push events (`onCoreEvent`) so the native
/// macOS SwiftUI frontend reuses 100% of Marco Movie's Dart services without
/// creating a Flutter UI window or calling `runApp`.
class MacosHeadlessCoreBridge {
  static const String channelName = 'marco_movie/native_core';
  static const String keyOfficialNoticeAckVersion =
      'macos_official_notice_ack_version';
  static const String fallbackAppVersion = '0.7.1';
  static const String fallbackBuildNumber = '77';
  static const String _seriesSeasonCalibrationKey = '__series_season__';
  static const String _defaultVodUserAgent =
      'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 '
      '(KHTML, like Gecko) Version/17.0 Safari/605.1.15';
  static const Duration _prebufferedEpisodeTtl = Duration(seconds: 90);

  static MacosHeadlessCoreBridge? _active;
  static MacosHeadlessCoreBridge? get active => _active;

  final StorageService storage;
  final CmsClient client;
  final DownloadService downloadService;
  final MethodChannel channel;
  final MacosCoreEventSink? eventSink;
  final MacosCuratedModuleLoader _curatedModuleLoader;
  final MacosDanmuProviderFactory _danmuProviderFactory;
  final LiveStreamProbeFn? _liveProbeStreamFn;
  final MacosPackageInfoLoader? _packageInfoLoader;
  final MacosDownloadsDirResolver? _downloadsDirResolver;
  final MacosRevealInFinderFn? _revealInFinderFn;
  final MacosPosterBytesResolver? _posterBytesResolver;
  final MacosDetailEnricher? _detailEnricher;
  final http.Client? _updateHttpClient;
  final Duration downloadEventThrottle;

  SharedPreferences? _prefs;
  late final NetdiskService _netdiskService;
  final bool _ownsNetdiskService;
  late final Anime4kController _anime4kController;
  final bool _ownsAnime4kController;
  QuarkDriveClient? _quarkClient;

  bool _started = false;
  bool _disposed = false;
  bool _channelBound = false;
  bool _privateUnlocked = false;
  String _selectedPrivateSiteKey = '';

  String _appVersion = fallbackAppVersion;
  String _buildNumber = fallbackBuildNumber;
  AppUpdate? _lastCheckedUpdate;
  UpdateCancellation? _activeUpdateCancel;
  LanSyncServer? _lanSyncServer;

  Timer? _downloadThrottleTimer;
  bool _downloadEmitPending = false;
  int _detailEnrichGeneration = 0;
  bool _checkingFavoriteUpdates = false;
  Timer? _autoFavoriteUpdateTimer;

  final Map<String, _PlaybackLeaseBundle> _activeLeases = {};
  final Map<String, Completer<void>> _inFlightResolutions = {};
  final Map<String, EmbyPlaybackSession> _activeEmbySessions = {};
  final Map<
    String,
    ({
      String episodeUrl,
      String episodeName,
      int? episodeNumber,
      int? seasonNumber,
    })
  > _activeSessionHistoryMeta = {};
  final Set<String> _releasedPlaybackSessions = <String>{};
  final Map<String, String> _latestPlaybackSessionByVideo = <String, String>{};
  final Map<String, StreamSubscription<(CmsSite, List<CmsVideo>)>>
      _activeSearches = {};
  final Map<String, StreamSubscription<SiteConnectivityProbeResult>>
      _activeSiteProbes = {};
  final Map<String, Completer<void>> _activeLiveProbes = {};
  final Map<String, NetdiskQrSession> _activeQrSessions = {};
  final Set<Completer<void>> _activePlayableDetailCancels = {};
  final Map<String, String> _danmuEpisodeIdToBound = {};
  final Map<String, Map<String, String>> _embyHeaderCache = {};
  final Map<String, _CachedPrebufferedEpisode> _prebufferedEpisodeCache = {};
  Completer<void>? _activePrebufferCancel;

  MacosHeadlessCoreBridge({
    required this.storage,
    required this.client,
    SharedPreferences? prefs,
    DownloadService? downloadService,
    NetdiskService? netdiskService,
    Anime4kController? anime4kController,
    MethodChannel? channel,
    this.eventSink,
    MacosCuratedModuleLoader? curatedModuleLoader,
    MacosDanmuProviderFactory? danmuProviderFactory,
    LiveStreamProbeFn? liveProbeStreamFn,
    MacosPackageInfoLoader? packageInfoLoader,
    MacosDownloadsDirResolver? downloadsDirResolver,
    MacosRevealInFinderFn? revealInFinderFn,
    MacosPosterBytesResolver? posterBytesResolver,
    MacosDetailEnricher? detailEnricher,
    http.Client? updateHttpClient,
    this.downloadEventThrottle = const Duration(milliseconds: 400),
  })  : _prefs = prefs,
        downloadService = downloadService ?? DownloadService.instance,
        channel = channel ?? const MethodChannel(channelName),
        _ownsNetdiskService = netdiskService == null,
        _ownsAnime4kController = anime4kController == null,
        _curatedModuleLoader =
            curatedModuleLoader ?? CuratedDiscoveryService.fetchModule,
        _danmuProviderFactory =
            danmuProviderFactory ?? ((s) => s.buildProvider()),
        _liveProbeStreamFn = liveProbeStreamFn,
        _packageInfoLoader = packageInfoLoader,
        _downloadsDirResolver = downloadsDirResolver,
        _revealInFinderFn = revealInFinderFn,
        _posterBytesResolver = posterBytesResolver,
        _detailEnricher = detailEnricher,
        _updateHttpClient = updateHttpClient {
    _netdiskService =
        netdiskService ?? NetdiskService(quarkAccounts: storage.quarkAccounts);
    _anime4kController = anime4kController ??
        Anime4kController(
          platformOverride: TargetPlatform.macOS,
          prefs: prefs,
        );
  }

  bool get isPrivateUnlocked => _privateUnlocked;
  bool get isStarted => _started;

  @visibleForTesting
  int get activeLeaseCount => _activeLeases.length;

  @visibleForTesting
  int get inFlightResolutionCount => _inFlightResolutions.length;

  /// Creates, binds, and starts the active headless core bridge.
  static Future<MacosHeadlessCoreBridge> start({
    required StorageService storage,
    required CmsClient client,
    SharedPreferences? prefs,
    DownloadService? downloadService,
    NetdiskService? netdiskService,
    Anime4kController? anime4kController,
    MethodChannel? channel,
    MacosCoreEventSink? eventSink,
    MacosCuratedModuleLoader? curatedModuleLoader,
    MacosDanmuProviderFactory? danmuProviderFactory,
    LiveStreamProbeFn? liveProbeStreamFn,
    MacosPackageInfoLoader? packageInfoLoader,
    MacosDownloadsDirResolver? downloadsDirResolver,
    MacosRevealInFinderFn? revealInFinderFn,
    MacosPosterBytesResolver? posterBytesResolver,
    MacosDetailEnricher? detailEnricher,
    http.Client? updateHttpClient,
    Duration downloadEventThrottle = const Duration(milliseconds: 400),
    bool bindChannel = true,
  }) async {
    final prev = _active;
    if (prev != null && !prev._disposed) {
      await prev.dispose();
    }
    final bridge = MacosHeadlessCoreBridge(
      storage: storage,
      client: client,
      prefs: prefs,
      downloadService: downloadService,
      netdiskService: netdiskService,
      anime4kController: anime4kController,
      channel: channel,
      eventSink: eventSink,
      curatedModuleLoader: curatedModuleLoader,
      danmuProviderFactory: danmuProviderFactory,
      liveProbeStreamFn: liveProbeStreamFn,
      packageInfoLoader: packageInfoLoader,
      downloadsDirResolver: downloadsDirResolver,
      revealInFinderFn: revealInFinderFn,
      posterBytesResolver: posterBytesResolver,
      detailEnricher: detailEnricher,
      updateHttpClient: updateHttpClient,
      downloadEventThrottle: downloadEventThrottle,
    );
    _active = bridge;
    await bridge.attach(bindChannel: bindChannel);
    return bridge;
  }

  /// Binds the MethodChannel handler, hooks service listeners, and emits `coreReady`.
  Future<void> attach({bool bindChannel = true}) async {
    if (_started || _disposed) return;
    _prefs ??= await SharedPreferences.getInstance();
    await _loadPackageVersion();

    try {
      await MediaBadges.ensureInitialized();
    } catch (_) {}

    LocalMediaLease.defaultHlsAdStripEnabled = storage.hlsAdStripEnabled;
    try {
      await DiskBlockCache.instance.setCapacityMb(storage.diskCacheMaxMb);
    } catch (_) {}
    _syncTmdbRuntimeConfig();
    _configureClearLogoCacheDir();
    unawaited(TmdbArtworkService.instance.loadCacheFromDisk());
    unawaited(
      StylizedClearLogoService.instance
          .warmMemoryCacheFromDisk(maxEntries: 64)
          .catchError((Object _) {}),
    );

    if (bindChannel) {
      channel.setMethodCallHandler(_handleMethodCall);
      _channelBound = true;
    }

    downloadService.addListener(_onDownloadsChanged);
    storage.watchHistoryRevision.addListener(_onHistoryRevisionChanged);
    _started = true;

    emitEvent('coreReady', const <String, dynamic>{'ready': true});
  }

  void _configureClearLogoCacheDir() {
    try {
      final dir = storage.dataDirectory;
      if (dir.path.trim().isNotEmpty) {
        StylizedClearLogoService.instance.configureCacheDirectory(dir);
      }
    } catch (_) {}
  }

  void _syncTmdbRuntimeConfig() {
    final cfg = TmdbConfig(
      enabled: storage.tmdbEnabled,
      apiKey: storage.tmdbApiKey,
      apiBaseUrl: storage.tmdbApiBaseUrl,
      imageBaseUrl: storage.tmdbImageBaseUrl,
      language: storage.tmdbLanguage,
    );
    TmdbArtworkService.currentConfig = cfg;
    try {
      final dirPath = storage.dataDirectory.path.trim();
      if (dirPath.isNotEmpty) {
        TmdbArtworkService.instance.configureCacheFile(
          '$dirPath${Platform.pathSeparator}tmdb_artwork_cache.json',
        );
      }
    } catch (_) {}
  }

  void _reloadConfigFromStorage() {
    _prebufferedEpisodeCache.clear();
    client.clearDetailCache();
    storage.loadSavedConfig();
  }

  Future<void> _loadPackageVersion() async {
    if (_packageInfoLoader != null) {
      try {
        final info = await _packageInfoLoader();
        if (info.version.trim().isNotEmpty) {
          _appVersion = info.version.trim();
        }
        if (info.buildNumber.trim().isNotEmpty) {
          _buildNumber = info.buildNumber.trim();
        }
        return;
      } catch (_) {}
    }
    try {
      final info = await PackageInfo.fromPlatform();
      if (info.version.trim().isNotEmpty) {
        _appVersion = info.version.trim();
      }
      if (info.buildNumber.trim().isNotEmpty) {
        _buildNumber = info.buildNumber.trim();
      }
    } catch (_) {
      _appVersion = fallbackAppVersion;
      _buildNumber = fallbackBuildNumber;
    }
  }

  Future<SharedPreferences> _ensurePrefs() async =>
      _prefs ??= await SharedPreferences.getInstance();

  Future<Object?> _handleMethodCall(MethodCall call) async {
    return dispatchJson(call.method, call.arguments);
  }

  /// Dispatches a single RPC request and returns a UTF-8 JSON response envelope:
  /// - Success: `{"ok":true,"data":...}`
  /// - Failure: `{"ok":false,"error":"...","code":"..."}`
  Future<String> dispatchJson(String method, Object? rawArgs) async {
    try {
      final args = _decodeArgs(rawArgs);
      final data = await _dispatch(method, args);
      return jsonEncode(<String, dynamic>{
        'ok': true,
        'data': data,
      });
    } on _RpcException catch (e) {
      return jsonEncode(<String, dynamic>{
        'ok': false,
        'error': e.message,
        'code': e.code,
      });
    } on FormatException catch (e) {
      return jsonEncode(<String, dynamic>{
        'ok': false,
        'error': e.message.isNotEmpty ? e.message : '参数或数据格式无效',
        'code': 'format_error',
      });
    } on StateError catch (e) {
      return jsonEncode(<String, dynamic>{
        'ok': false,
        'error': e.message.isNotEmpty ? e.message : '当前状态不允许此操作',
        'code': 'state_error',
      });
    } on Object catch (e, st) {
      final msg = CmsClient.cleanErrorMessage(e);
      AppLog.instance.logError(
        'RPC $method failed: $msg',
        source: 'MacosHeadlessCoreBridge',
        stackTrace: st.toString(),
      );
      return jsonEncode(<String, dynamic>{
        'ok': false,
        'error': msg.isNotEmpty ? msg : '操作失败',
        'code': 'rpc_error',
      });
    }
  }

  /// Emits an asynchronous event from Dart to the Swift host over `onCoreEvent`.
  void emitEvent(String eventName, Map<String, dynamic> payload) {
    if (_disposed) return;
    final encoded = jsonEncode(<String, dynamic>{
      'event': eventName,
      'payload': payload,
    });
    final sink = eventSink;
    if (sink != null) {
      try {
        sink(encoded);
      } catch (e) {
        debugPrint('MacosHeadlessCoreBridge eventSink warning: $e');
      }
      return;
    }
    if (!_channelBound) return;
    unawaited(
      channel.invokeMethod<void>('onCoreEvent', encoded).catchError((Object _) {}),
    );
  }

  void _onDownloadsChanged() {
    if (_disposed) return;
    if (_downloadThrottleTimer?.isActive == true) {
      _downloadEmitPending = true;
      return;
    }
    _emitDownloadsNow();
    _downloadThrottleTimer = Timer(downloadEventThrottle, () {
      if (_disposed) return;
      if (_downloadEmitPending) {
        _downloadEmitPending = false;
        _emitDownloadsNow();
      }
    });
  }

  void _emitDownloadsNow() {
    emitEvent('downloadsUpdated', <String, dynamic>{
      'downloads': _serializeDownloads(),
    });
  }

  void _onHistoryRevisionChanged() {
    if (_disposed) return;
    emitEvent('historyUpdated', <String, dynamic>{
      'history': _serializeHistory(),
    });
  }

  // ---------------------------------------------------------------------------
  // Argument Parsing Helpers
  // ---------------------------------------------------------------------------

  Map<String, dynamic> _decodeArgs(Object? rawArgs) {
    if (rawArgs == null) return const <String, dynamic>{};
    if (rawArgs is Map) {
      return _normalizeMap(rawArgs);
    }
    if (rawArgs is String) {
      final trimmed = rawArgs.trim();
      if (trimmed.isEmpty) return const <String, dynamic>{};
      try {
        final decoded = jsonDecode(trimmed);
        if (decoded is Map) {
          return _normalizeMap(decoded);
        }
        throw const _RpcException('invalid_args', '请求参数必须为 JSON 对象');
      } on _RpcException {
        rethrow;
      } catch (_) {
        throw const _RpcException('invalid_args', '请求参数 JSON 解析失败');
      }
    }
    throw const _RpcException('invalid_args', '不支持的请求参数类型');
  }

  Map<String, dynamic> _normalizeMap(Map<dynamic, dynamic> raw) {
    final out = <String, dynamic>{};
    for (final entry in raw.entries) {
      out[entry.key.toString()] = _normalizeValue(entry.value);
    }
    return out;
  }

  dynamic _normalizeValue(dynamic value) {
    if (value is Map) return _normalizeMap(value);
    if (value is List) return value.map(_normalizeValue).toList();
    return value;
  }

  String _str(Map<String, dynamic> args, String key, [String fallback = '']) {
    final v = args[key];
    if (v == null) return fallback;
    return v.toString();
  }

  String? _optStr(Map<String, dynamic> args, String key) {
    if (!args.containsKey(key) || args[key] == null) return null;
    return args[key].toString();
  }

  bool _bool(Map<String, dynamic> args, String key, [bool fallback = false]) {
    final v = args[key];
    if (v is bool) return v;
    if (v is num) return v != 0;
    if (v is String) {
      final lower = v.trim().toLowerCase();
      if (lower == 'true' || lower == '1') return true;
      if (lower == 'false' || lower == '0') return false;
    }
    return fallback;
  }

  bool? _optBool(Map<String, dynamic> args, String key) {
    if (!args.containsKey(key) || args[key] == null) return null;
    return _bool(args, key);
  }

  int _int(Map<String, dynamic> args, String key, [int fallback = 0]) {
    final v = args[key];
    if (v is int) return v;
    if (v is num) return v.toInt();
    if (v is String) return int.tryParse(v.trim()) ?? fallback;
    return fallback;
  }

  int? _optInt(Map<String, dynamic> args, String key) {
    if (!args.containsKey(key) || args[key] == null) return null;
    final v = args[key];
    if (v is int) return v;
    if (v is num) return v.toInt();
    if (v is String) return int.tryParse(v.trim());
    return null;
  }

  double _double(Map<String, dynamic> args, String key, [double fallback = 0]) {
    final v = args[key];
    if (v is double) return v;
    if (v is num) return v.toDouble();
    if (v is String) return double.tryParse(v.trim()) ?? fallback;
    return fallback;
  }

  List<String> _strList(Map<String, dynamic> args, String key) {
    final v = args[key];
    if (v is List) {
      return v
          .map((e) => e?.toString() ?? '')
          .where((s) => s.isNotEmpty)
          .toList();
    }
    return const <String>[];
  }

  Map<String, String> _strMap(dynamic raw) {
    if (raw is! Map) return const <String, String>{};
    final out = <String, String>{};
    for (final e in raw.entries) {
      final k = e.key.toString().trim();
      if (k.isNotEmpty && e.value != null) {
        out[k] = e.value.toString();
      }
    }
    return out;
  }

  // ---------------------------------------------------------------------------
  // RPC Router
  // ---------------------------------------------------------------------------

  Future<dynamic> _dispatch(String method, Map<String, dynamic> args) async {
    switch (method) {
      // 1. Bootstrap / Notice / Shutdown
      case 'bootstrap':
        return _rpcBootstrap();
      case 'ackOfficialNotice':
      case 'acknowledgeOfficialNotice':
        return _rpcAckOfficialNotice(args);
      case 'shutdown':
        return _rpcShutdown();

      // 2. Privacy
      case 'privacySetPin':
        return _rpcPrivacySetPin(args);
      case 'privacyUnlock':
        return _rpcPrivacyUnlock(args);
      case 'privacyLock':
        return _rpcPrivacyLock();

      // 3. Subscriptions / Depots / Sites / Emby
      case 'importConfig':
        return _rpcImportConfig(args);
      case 'connectEmby':
        return _rpcConnectEmby(args);
      case 'refreshSubscriptions':
        return _rpcRefreshSubscriptions(args);
      case 'switchDepot':
        return _rpcSwitchDepot(args);
      case 'mergeDepots':
        return _rpcMergeDepots(args);
      case 'updateSubscription':
        return _rpcUpdateSubscription(args);
      case 'deleteSubscription':
      case 'deleteSubscriptions':
        return _rpcDeleteSubscription(args);
      case 'selectSite':
        return _rpcSelectSite(args);
      case 'updateSiteOverride':
        return _rpcUpdateSiteOverride(args);
      case 'hideSite':
        return _rpcHideSite(args);
      case 'restoreSite':
        return _rpcRestoreSite(args);
      case 'reorderSites':
        return _rpcReorderSites(args);
      case 'resetRemovedSites':
      case 'restoreAllRemovedSites':
        return _rpcResetRemovedSites();
      case 'probeSitesConnectivity':
        return _rpcProbeSitesConnectivity(args);
      case 'cancelSitesProbe':
        return _rpcCancelSitesProbe(args);
      case 'removeSitesBatch':
        return _rpcRemoveSitesBatch(args);

      // 4. Catalog, Curated, Detail, Search, Cast, Scrape, Source Captcha
      case 'fetchHome':
        return _rpcFetchHome(args);
      case 'fetchCategory':
        return _rpcFetchCategory(args);
      case 'fetchCuratedModules':
        return _rpcFetchCuratedModules(args);
      case 'fetchDetail':
        return _rpcFetchDetail(args);
      case 'resolvePlayableDetail':
        return _rpcFetchDetail(<String, dynamic>{
          ...args,
          'resolveCurated': _bool(args, 'resolveCurated', true),
        });
      case 'searchStart':
        return _rpcSearchStart(args);
      case 'searchCancel':
        return _rpcSearchCancel(args);
      case 'clearSearchHistory':
        return _rpcClearSearchHistory();
      case 'removeSearchKeyword':
        return _rpcRemoveSearchKeyword(args);
      case 'fetchCastAvatars':
        return _rpcFetchCastAvatars(args);
      case 'resolvePoster':
        return _rpcResolvePoster(args);
      case 'resolveHeroBackdrop':
        return _rpcResolveHeroBackdrop(args);
      case 'prefetchHeroArtwork':
        return _rpcPrefetchHeroArtwork(args);
      case 'fetchEpisodeMetadata':
        return _rpcFetchEpisodeMetadata(args);
      case 'searchScrapeCandidates':
        return _rpcSearchScrapeCandidates(args);
      case 'fetchCandidateEpisodes':
        return _rpcFetchCandidateEpisodes(args);
      case 'saveEpisodeCalibration':
        return _rpcSaveEpisodeCalibration(args);
      case 'saveScrapeOverride':
        return _rpcSaveScrapeOverride(args);
      case 'clearScrapeOverride':
        return _rpcClearScrapeOverride(args);
      case 'loadSourceChallenge':
        return _rpcLoadSourceChallenge(args);
      case 'submitSourceChallenge':
        return _rpcSubmitSourceChallenge(args);

      // 5. Live TV
      case 'fetchLiveGroups':
        return _rpcFetchLiveGroups(args);
      case 'importStandaloneLive':
        return _rpcImportStandaloneLive(args);
      case 'deleteStandaloneLive':
        return _rpcDeleteStandaloneLive(args);
      case 'probeLiveChannels':
        return _rpcProbeLiveChannels(args);
      case 'cancelLiveProbe':
        return _rpcCancelLiveProbe(args);

      // 6. Playback Resolution, Leases, Progress, Skip & Anime4K
      case 'resolvePlayback':
        return _rpcResolvePlayback(args);
      case 'releasePlaybackLease':
        return _rpcReleasePlaybackLease(args);
      case 'reportPlaybackProgress':
        return _rpcReportPlaybackProgress(args);
      case 'prebufferNextEpisode':
        return _rpcPrebufferNextEpisode(args);
      case 'setVideoSkip':
        return _rpcSetVideoSkip(args);
      case 'clearAllVideoSkips':
      case 'clearVideoSkipRecords':
        return _rpcClearAllVideoSkips();
      case 'getAnime4kShaders':
        return _rpcGetAnime4kShaders(args);
      case 'computeMpvSubtitlePos':
        return _rpcComputeMpvSubtitlePos(args);

      // 7. Danmaku
      case 'danmuMatchAndOpen':
        return _rpcDanmuMatchAndOpen(args);
      case 'danmuSearchCandidates':
        return _rpcDanmuSearchCandidates(args);
      case 'danmuFetchByEpisodeId':
        return _rpcDanmuFetchByEpisodeId(args);
      case 'danmuGetSettings':
        return _rpcDanmuGetSettings();
      case 'danmuSaveSettings':
        return _rpcDanmuSaveSettings(args);
      case 'danmuValidateBlockRule':
        return _rpcDanmuValidateBlockRule(args);

      // 7b. Online Subtitle Search & Staging
      case 'subtitleOnlineConfigGet':
        return _rpcSubtitleOnlineConfigGet();
      case 'subtitleOnlineConfigSave':
        return _rpcSubtitleOnlineConfigSave(args);
      case 'subtitleOnlineSearch':
        return _rpcSubtitleOnlineSearch(args);
      case 'subtitleOnlineDownload':
        return _rpcSubtitleOnlineDownload(args);

      // 7c. Multi-Platform Ratings & Weekly Follow Calendar
      case 'trackingConfigGet':
        return _rpcTrackingConfigGet();
      case 'trackingConfigSave':
        return _rpcTrackingConfigSave(args);
      case 'trackingTestMdblist':
        return _rpcTrackingTestMdblist(args);
      case 'trackingClearMdblistCache':
        return _rpcTrackingClearMdblistCache();
      case 'trackingLookupRatings':
        return _rpcTrackingLookupRatings(args);
      case 'trackingFetchCalendar':
        return _rpcTrackingFetchCalendar(args);

      // 8. Favorites, History & Downloads
      case 'toggleFavorite':
        return _rpcToggleFavorite(args);
      case 'checkFavoriteUpdates':
        return _rpcCheckFavoriteUpdates(args);
      case 'markFavoriteUpdateRead':
        return _rpcMarkFavoriteUpdateRead(args);
      case 'markAllFavoriteUpdatesRead':
        return _rpcMarkAllFavoriteUpdatesRead();
      case 'removeHistoryItem':
        return _rpcRemoveHistoryItem(args);
      case 'clearHistory':
        return _rpcClearHistory();
      case 'downloadEnqueue':
        return _rpcDownloadEnqueue(args);
      case 'downloadPause':
        return _rpcDownloadPause(args);
      case 'downloadResume':
        return _rpcDownloadResume(args);
      case 'downloadRemove':
        return _rpcDownloadRemove(args);
      case 'downloadOpenFolder':
        return _rpcDownloadOpenFolder();

      // 9. 4K Netdisk & Quark Owned Drive
      case 'netdiskGetStatus':
        return _rpcNetdiskGetStatus();
      case 'netdiskStartQr':
        return _rpcNetdiskStartQr(args);
      case 'netdiskPollQr':
        return _rpcNetdiskPollQr(args);
      case 'netdiskAbortPoll':
        return _rpcNetdiskAbortPoll(args);
      case 'netdiskSaveCredential':
        return _rpcNetdiskSaveCredential(args);
      case 'netdiskClearCredential':
        return _rpcNetdiskClearCredential(args);
      case 'netdiskSetOrder':
        return _rpcNetdiskSetOrder(args);
      case 'netdiskSyncToAllSources':
        return _rpcNetdiskSyncToAllSources();
      case 'netdiskAuditSync':
        return _rpcNetdiskAuditSync();
      case 'quarkListOwned':
        return _rpcQuarkListOwned(args);
      case 'quarkResolveOwned':
        return _rpcQuarkResolveOwned(args);

      // 10. Sync & Backup & Spider Extensions
      case 'syncSaveWebdav':
        return _rpcSyncSaveWebdav(args);
      case 'syncRunWebdav':
        return _rpcSyncRunWebdav();
      case 'syncAuthorizeDanmuOrigin':
        return _rpcSyncAuthorizeDanmuOrigin(args);
      case 'lanSyncStartServer':
        return _rpcLanSyncStartServer();
      case 'lanSyncStopServer':
        return _rpcLanSyncStopServer();
      case 'lanSyncWithPeer':
        return _rpcLanSyncWithPeer(args);
      case 'backupExportJson':
        return _rpcBackupExportJson();
      case 'backupImportJson':
        return _rpcBackupImportJson(args);
      case 'spiderImportPack':
        return _rpcSpiderImportPack(args);
      case 'spiderTogglePack':
        return _rpcSpiderTogglePack(args);
      case 'spiderRemovePack':
        return _rpcSpiderRemovePack(args);
      case 'spiderSaveGateway':
        return _rpcSpiderSaveGateway(args);
      case 'spiderCheckGatewayHealth':
        return _rpcSpiderCheckGatewayHealth();
      case 'spiderDiscoverLanGateways':
        return _rpcSpiderDiscoverLanGateways();

      // 11. Settings, TMDB, Cache, Update & Diagnostics
      case 'settingsUpdate':
        return _rpcSettingsUpdate(args);
      case 'tmdbGetConfig':
        return _rpcTmdbGetConfig();
      case 'tmdbSaveConfig':
        return _rpcTmdbSaveConfig(args);
      case 'tmdbTestConnection':
        return _rpcTmdbTestConnection(args);
      case 'tmdbResolvePoster':
        return _rpcTmdbResolvePoster(args);
      case 'tmdbClearCache':
        return _rpcTmdbClearCache();
      case 'cacheClear':
        return _rpcCacheClear(args);
      case 'updateCheck':
        return _rpcUpdateCheck();
      case 'updateDownload':
        return _rpcUpdateDownload();
      case 'remoteNoticeCached':
        return _rpcRemoteNoticeCached();
      case 'remoteNoticeCheck':
        return _rpcRemoteNoticeCheck();
      case 'remoteNoticeDismiss':
        return _rpcRemoteNoticeDismiss(args);
      case 'diagnosticsExport':
        return _rpcDiagnosticsExport();

      default:
        throw _RpcException('method_not_found', '核心方法未实现: $method');
    }
  }

  // ---------------------------------------------------------------------------
  // 1. Bootstrap, Notice & Shutdown
  // ---------------------------------------------------------------------------

  static const String keyAnime4kDefaultOffMigratedV071 =
      'macos_anime4k_default_off_v071_migrated';

  Future<Map<String, dynamic>> _rpcBootstrap() async {
    final prefs = await _ensurePrefs();
    // One-time v0.7.1 migration: guarantee Anime4K super-resolution defaults to OFF
    // even for users upgrading from v0.7.0 where player HUD toggle-off did not persist.
    if (prefs.getBool(keyAnime4kDefaultOffMigratedV071) != true) {
      await prefs.setString(
        Anime4kController.prefKeyPreset,
        Anime4kPreset.off.id,
      );
      await prefs.setBool(keyAnime4kDefaultOffMigratedV071, true);
    }
    LocalMediaLease.defaultHlsAdStripEnabled = storage.hlsAdStripEnabled;
    try {
      await DiskBlockCache.instance.setCapacityMb(storage.diskCacheMaxMb);
    } catch (_) {}
    _syncTmdbRuntimeConfig();
    _configureClearLogoCacheDir();
    try {
      await TmdbArtworkService.instance
          .loadCacheFromDisk()
          .timeout(const Duration(milliseconds: 400), onTimeout: () {});
    } catch (_) {}
    try {
      await StylizedClearLogoService.instance
          .warmMemoryCacheFromDisk(maxEntries: 64)
          .timeout(const Duration(milliseconds: 200), onTimeout: () {});
    } catch (_) {}
    if (_channelBound &&
        storage.favoriteUpdateCheckEnabled &&
        !_privateUnlocked &&
        storage.getFavorites(forPrivate: false).isNotEmpty) {
      _autoFavoriteUpdateTimer?.cancel();
      _autoFavoriteUpdateTimer = Timer(const Duration(seconds: 4), () {
        if (!_disposed) {
          unawaited(_rpcCheckFavoriteUpdates(const <String, dynamic>{'force': false}).catchError((_) => const <String, dynamic>{}));
        }
      });
    }
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcAckOfficialNotice(
    Map<String, dynamic> args,
  ) async {
    final prefs = await _ensurePrefs();
    final version = _str(args, 'version').trim();
    final target = version.isNotEmpty ? version : _appVersion;
    if (prefs.get(keyOfficialNoticeAckVersion) is! String?) {
      await prefs.remove(keyOfficialNoticeAckVersion);
    }
    await prefs.setString(keyOfficialNoticeAckVersion, target);
    return <String, dynamic>{
      'success': true,
      'officialNoticeAckVersion': target,
      'officialNoticeAcknowledged': true,
    };
  }

  Future<Map<String, dynamic>> _rpcShutdown() async {
    await _releaseAllResources(flushPendingWebdavSync: true);
    return const <String, dynamic>{'success': true};
  }

  Future<void> _releaseAllResources({
    bool flushPendingWebdavSync = false,
  }) async {
    _downloadThrottleTimer?.cancel();
    _downloadThrottleTimer = null;
    _autoFavoriteUpdateTimer?.cancel();
    _autoFavoriteUpdateTimer = null;
    _downloadEmitPending = false;

    _activeUpdateCancel?.cancel();
    _activeUpdateCancel = null;

    if (_activePrebufferCancel != null && !_activePrebufferCancel!.isCompleted) {
      _activePrebufferCancel!.complete();
    }
    _activePrebufferCancel = null;
    _prebufferedEpisodeCache.clear();

    _detailEnrichGeneration++;
    for (final abort in _activePlayableDetailCancels.toList()) {
      if (!abort.isCompleted) abort.complete();
    }
    _activePlayableDetailCancels.clear();

    for (final inFlight in _inFlightResolutions.values) {
      if (!inFlight.isCompleted) inFlight.complete();
    }
    _inFlightResolutions.clear();

    final searches = _activeSearches.values.toList();
    _activeSearches.clear();
    for (final sub in searches) {
      await sub.cancel().catchError((_) {});
    }

    final siteProbes = _activeSiteProbes.values.toList();
    _activeSiteProbes.clear();
    for (final sub in siteProbes) {
      await sub.cancel().catchError((_) {});
    }

    for (final probe in _activeLiveProbes.values) {
      if (!probe.isCompleted) probe.complete();
    }
    _activeLiveProbes.clear();

    final leases = _activeLeases.values.toList();
    _activeLeases.clear();
    await Future.wait(leases.map((l) => l.close().catchError((_) {})));

    final embySessions = _activeEmbySessions.values.toList();
    _activeEmbySessions.clear();
    await Future.wait(embySessions.map((s) => s.stop().catchError((_) {})));

    final lan = _lanSyncServer;
    _lanSyncServer = null;
    if (lan != null && !lan.isClosed) {
      await lan.close(force: true).catchError((_) {});
    }

    try {
      await storage.flushPendingHistory();
    } catch (_) {}

    if (flushPendingWebdavSync) {
      try {
        await storage.flushPendingSync(
          timeout: const Duration(milliseconds: 2600),
          onlyIfPending: true,
        );
      } catch (_) {}
    } else {
      storage.cancelPendingAutoSync();
    }

    try {
      await TmdbArtworkService.instance.flushCache();
    } catch (_) {}

    try {
      await CmsClient.closeScriptSessions();
    } catch (_) {}

    try {
      final tmp = await getTemporaryDirectory();
      await OnlineSubtitleService.clearPrivateSubtitleCache(tmp);
    } catch (_) {}
  }

  /// Releases all listeners, channel handlers, network leases, and background tasks.
  Future<void> dispose() async {
    if (_disposed) return;
    _disposed = true;
    downloadService.removeListener(_onDownloadsChanged);
    storage.watchHistoryRevision.removeListener(_onHistoryRevisionChanged);
    if (_channelBound) {
      channel.setMethodCallHandler(null);
      _channelBound = false;
    }
    await _releaseAllResources();
    if (_ownsNetdiskService) {
      _netdiskService.close();
    }
    _quarkClient?.close();
    _quarkClient = null;
    if (_ownsAnime4kController) {
      _anime4kController.dispose();
    }
    if (identical(_active, this)) {
      _active = null;
    }
  }

  // ---------------------------------------------------------------------------
  // 2. Privacy
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcPrivacySetPin(
    Map<String, dynamic> args,
  ) async {
    final pin = _str(args, 'pin').trim();
    if (pin.length < 4) {
      throw const _RpcException('invalid_pin', '隐私密码长度至少为 4 位');
    }
    await storage.setPrivacyPassword(pin);
    _privateUnlocked = true;
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcPrivacyUnlock(
    Map<String, dynamic> args,
  ) async {
    final pin = _str(args, 'pin').trim();
    if (!storage.hasPrivacyPassword) {
      throw const _RpcException('pin_not_set', '尚未设置隐私密码');
    }
    final valid = await storage.verifyPrivacyPassword(pin);
    if (!valid) {
      throw const _RpcException('invalid_pin', '隐私密码错误，请重新输入');
    }
    _privateUnlocked = true;
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcPrivacyLock() async {
    _privateUnlocked = false;
    _selectedPrivateSiteKey = '';
    storage.clearPrivateVideoSkipRecords();
    try {
      final tmp = await getTemporaryDirectory();
      await OnlineSubtitleService.clearPrivateSubtitleCache(tmp);
    } catch (_) {}
    return _buildAppSnapshot();
  }

  // ---------------------------------------------------------------------------
  // 3. Subscriptions / Depots / Sites / Emby
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcImportConfig(
    Map<String, dynamic> args,
  ) async {
    var url = _str(args, 'url').trim();
    var rawText = _str(args, 'rawText').trim();
    final filePath = _str(args, 'filePath').trim();
    final group = _str(args, 'group', '默认分组').trim();
    final isPrivate = _bool(args, 'isPrivate', _privateUnlocked);
    var name = _str(args, 'name').trim();

    if (filePath.isNotEmpty) {
      final file = File(filePath);
      if (!await file.exists()) {
        throw const _RpcException('file_not_found', '找不到所选配置文件');
      }
      final bytes = await file.readAsBytes();
      final fileName = file.uri.pathSegments.isNotEmpty
          ? file.uri.pathSegments.last
          : file.path;
      rawText = CmsClient.readSubscriptionFile(bytes, fileName);
      if (name.isEmpty) {
        final dot = fileName.lastIndexOf('.');
        name = dot > 0 ? fileName.substring(0, dot) : fileName;
      }
      url = '';
    }

    final backupCandidate = rawText.isNotEmpty ? rawText : url;
    if (backupCandidate.isNotEmpty && CmsParser.isBackupPayload(backupCandidate)) {
      await storage.importValidatedLocalBackupJson(backupCandidate);
      _syncTmdbRuntimeConfig();
      if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
        await storage.syncNetdiskCredentialsToAllSources();
      }
      _reloadConfigFromStorage();
      return _buildAppSnapshot();
    }

    if (url.isEmpty && rawText.isEmpty) {
      throw const _RpcException('invalid_args', '请输入配置地址、粘贴配置内容或选择本地文件');
    }

    final entries = await client.resolveBatchSubscriptions(
      urlInput: url,
      rawTextInput: rawText,
      defaultGroup: group.isEmpty ? '默认分组' : group,
      isPrivate: isPrivate,
      customName: name,
    );
    if (entries.isEmpty) {
      throw const _RpcException('empty_config', '未解析到有效的配置订阅');
    }
    await storage.upsertSubscriptions(entries);
    if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
      await storage.syncNetdiskCredentialsToAllSources();
    }
    _reloadConfigFromStorage();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcConnectEmby(
    Map<String, dynamic> args,
  ) async {
    final useHttps = _bool(args, 'useHttps', true);
    final host = _str(args, 'host').trim();
    final port = _str(args, 'port').trim();
    final path = _str(args, 'path').trim();
    final username = _str(args, 'username').trim();
    final password = _str(args, 'password');
    final group = _str(args, 'group', '媒体库').trim();
    final isPrivate = _bool(args, 'isPrivate', _privateUnlocked);
    final label = _str(args, 'label').trim();

    final address = EmbyLibrary.composeServerAddress(
      useHttps: useHttps,
      hostOrUrl: host,
      port: port,
      path: path,
    );
    final entry = await EmbyLibrary.login(
      address,
      username,
      password,
      group: group.isEmpty ? '媒体库' : group,
      isPrivate: isPrivate,
      label: label,
    );
    await storage.upsertSubscriptions([entry]);
    _embyHeaderCache.clear();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcRefreshSubscriptions(
    Map<String, dynamic> args,
  ) async {
    final subscriptionId = _str(args, 'subscriptionId').trim();
    final allSubs = _visibleSubscriptions();
    final targets = subscriptionId.isNotEmpty
        ? storage
            .getSubscriptions()
            .where((s) => s.id == subscriptionId)
            .toList(growable: false)
        : allSubs;

    if (targets.isEmpty) {
      return <String, dynamic>{
        'refreshedCount': 0,
        'failedCount': 0,
        'message': '暂无可刷新的订阅',
        'snapshot': await _buildAppSnapshot(),
      };
    }

    emitEvent('refreshProgress', <String, dynamic>{
      'completed': 0,
      'total': targets.length,
      'message': '正在刷新 ${targets.length} 个订阅…',
    });

    final service = StagedSubscriptionRefreshService(
      storage: storage,
      client: client,
    );

    final stagedResults = <SubscriptionRefreshItemResult>[];
    final validToCommit = <SubscriptionEntry>[];
    for (var i = 0; i < targets.length; i++) {
      final entry = targets[i];
      emitEvent('refreshProgress', <String, dynamic>{
        'completed': i,
        'total': targets.length,
        'message': '正在刷新：${entry.name} (${i + 1}/${targets.length})',
      });
      final item = await service.stageOne(entry);
      stagedResults.add(item);
      if (item.succeeded && item.stagedEntry != null) {
        validToCommit.add(item.stagedEntry!);
      }
    }

    SubscriptionRefreshSummary summary;
    if (validToCommit.isEmpty) {
      summary = SubscriptionRefreshSummary(results: stagedResults);
    } else {
      try {
        await storage.commitStagedSubscriptionUpdates(validToCommit);
        if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
          await storage.syncNetdiskCredentialsToAllSources();
        }
        _reloadConfigFromStorage();
        summary = SubscriptionRefreshSummary(results: stagedResults);
      } on Object catch (e) {
        final errText = CmsClient.cleanErrorMessage(e);
        final rolledBack = <SubscriptionRefreshItemResult>[
          for (final item in stagedResults)
            if (item.succeeded)
              SubscriptionRefreshItemResult(
                subscriptionId: item.subscriptionId,
                name: item.name,
                succeeded: false,
                previousKept: true,
                errorMessage: '写入中断，已保留上次有效配置（$errText）',
              )
            else
              item,
        ];
        summary = SubscriptionRefreshSummary(
          results: rolledBack,
          commitFailed: true,
          commitError: errText,
        );
      }
    }

    emitEvent('refreshProgress', <String, dynamic>{
      'completed': targets.length,
      'total': targets.length,
      'message': summary.summaryText,
    });

    return <String, dynamic>{
      'refreshedCount': summary.updatedCount,
      'failedCount': summary.failedCount,
      'message': summary.summaryText,
      'snapshot': await _buildAppSnapshot(),
    };
  }

  Future<Map<String, dynamic>> _rpcSwitchDepot(
    Map<String, dynamic> args,
  ) async {
    final subscriptionId = _str(args, 'subscriptionId').trim();
    final depotName = _str(args, 'depotName').trim();
    final depotUrl = _str(args, 'depotUrl').trim();
    if (depotUrl.isEmpty) {
      throw const _RpcException('invalid_args', '仓库地址不能为空');
    }

    final subs = storage.getSubscriptions();
    SubscriptionEntry? owner;
    if (subscriptionId.isNotEmpty) {
      for (final s in subs) {
        if (s.id == subscriptionId) {
          owner = s;
          break;
        }
      }
    }
    owner ??= subs.cast<SubscriptionEntry?>().firstWhere(
          (s) => s != null && s.depots.any((d) => d.url == depotUrl),
          orElse: () => subs.isNotEmpty ? subs.first : null,
        );
    if (owner == null) {
      throw const _RpcException('not_found', '找不到所属的多仓订阅');
    }

    final depot = CmsDepot(
      name: depotName.isEmpty ? depotUrl : depotName,
      url: depotUrl,
      subscriptionId: owner.id,
    );
    final updated = await client.switchSubscriptionDepot(owner, depot);
    await storage.upsertSubscriptions(
      [updated],
      depots: updated.depots,
      activeDepotName: updated.activeDepotName,
    );
    await storage.clearCachedSiteHomes(subscriptionId: owner.id);
    if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
      await storage.syncNetdiskCredentialsToAllSources();
    }
    _reloadConfigFromStorage();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcMergeDepots(
    Map<String, dynamic> args,
  ) async {
    final rawList = args['depots'];
    if (rawList is! List || rawList.isEmpty) {
      throw const _RpcException('invalid_args', '请至少选择一个要合并的子仓库');
    }
    final isPrivate = _bool(args, 'isPrivate', _privateUnlocked);
    final specs = <({String name, String url})>[];
    final seenUrls = <String>{};
    for (final item in rawList) {
      if (item is! Map) continue;
      final rawUrl = (item['url'] ?? '').toString().trim();
      final normalizedUrl = CmsParser.extractAndNormalizeUrl(rawUrl);
      if (normalizedUrl.isEmpty || !seenUrls.add(normalizedUrl)) continue;
      final rawName = (item['name'] ?? '').toString().trim();
      specs.add((
        name: rawName.isEmpty ? '子仓库 ${specs.length + 1}' : rawName,
        url: normalizedUrl,
      ));
      if (specs.length >= 16) break;
    }
    if (specs.isEmpty) {
      throw const _RpcException('invalid_args', '所选子仓库地址无效');
    }

    emitEvent('refreshProgress', <String, dynamic>{
      'completed': 0,
      'total': specs.length,
      'message': '正在读取并合并 ${specs.length} 个子仓库…',
    });

    final now = DateTime.now().millisecondsSinceEpoch;
    final resolvedSlots = List<SubscriptionEntry?>.filled(specs.length, null);
    final failedSlots = List<String?>.filled(specs.length, null);
    var completed = 0;
    var nextIndex = 0;
    final workerCount = specs.length < 4 ? specs.length : 4;

    Future<void> worker() async {
      while (true) {
        final idx = nextIndex++;
        if (idx >= specs.length) return;
        final spec = specs[idx];
        final subId = 'sub_${now}_depot_$idx';
        try {
          final resolved = await client
              .resolveConfigInput(
                urlInput: spec.url,
                defaultGroup: spec.name,
                isPrivate: isPrivate,
                subscriptionId: subId,
                defaultName: spec.name,
              )
              .timeout(const Duration(seconds: 12));
          final fmt = CmsParser.detectSubscriptionFormat(
            resolved.rawConfig,
            origin: resolved.origin,
          );
          if (resolved.config.sites.isEmpty &&
              resolved.config.lives.isEmpty &&
              resolved.depots.isEmpty) {
            failedSlots[idx] = spec.name;
          } else {
            resolvedSlots[idx] = SubscriptionEntry(
              id: subId,
              name: spec.name,
              url: resolved.origin,
              warehouseUrl: resolved.depots.isEmpty ? '' : spec.url,
              activeDepotName: resolved.activeDepotName,
              depots: resolved.depots,
              group: spec.name,
              format: resolved.depots.isNotEmpty ? '多仓' : fmt,
              isPrivate: isPrivate,
              enabled: true,
              rawContent: resolved.rawConfig,
              siteCount: resolved.config.supportedSites.length,
              liveCount: resolved.config.lives.length,
              updatedAt: now + idx,
            );
          }
        } on Object {
          failedSlots[idx] = spec.name;
        } finally {
          completed++;
          if (!_disposed) {
            emitEvent('refreshProgress', <String, dynamic>{
              'completed': completed,
              'total': specs.length,
              'message':
                  '正在合并子仓库：$completed/${specs.length}（${spec.name}）',
            });
          }
        }
      }
    }

    await Future.wait(List.generate(workerCount, (_) => worker()));

    final imported = resolvedSlots.whereType<SubscriptionEntry>().toList();
    final failedNames = failedSlots.whereType<String>().toList();
    if (imported.isEmpty) {
      throw _RpcException(
        'merge_failed',
        failedNames.isEmpty
            ? '所选子仓库均无法读取，请稍后重试'
            : '所选子仓库读取失败（${failedNames.take(3).join("、")}）',
      );
    }

    await storage.upsertSubscriptions(imported);
    if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
      await storage.syncNetdiskCredentialsToAllSources();
    }
    _reloadConfigFromStorage();
    final summaryMsg = failedNames.isEmpty
        ? '已合并导入 ${imported.length} 个子仓库并自动分组'
        : '已合并 ${imported.length} 个子仓库（跳过 ${failedNames.length} 个失效仓：${failedNames.take(2).join("、")}）';

    return <String, dynamic>{
      'importedCount': imported.length,
      'failedCount': failedNames.length,
      'failedNames': failedNames,
      'message': summaryMsg,
      'snapshot': await _buildAppSnapshot(),
    };
  }

  Future<Map<String, dynamic>> _rpcUpdateSubscription(
    Map<String, dynamic> args,
  ) async {
    final id = _str(args, 'id').trim();
    if (id.isEmpty) {
      throw const _RpcException('invalid_args', '订阅 ID 不能为空');
    }
    final existing = storage
        .getSubscriptions()
        .cast<SubscriptionEntry?>()
        .firstWhere((s) => s?.id == id, orElse: () => null);
    if (existing == null) {
      throw _RpcException('not_found', '找不到订阅：$id');
    }

    final enabled = _optBool(args, 'enabled');
    final group = _optStr(args, 'group');
    final isPrivate = _optBool(args, 'isPrivate');
    final nameArg = _optStr(args, 'name');
    final urlArg = _optStr(args, 'url');

    final targetEnabled = enabled ?? existing.enabled;
    final targetGroup =
        (group != null && group.trim().isNotEmpty) ? group.trim() : existing.group;
    final targetPrivate = isPrivate ?? existing.isPrivate;
    final targetName =
        (nameArg != null && nameArg.trim().isNotEmpty) ? nameArg.trim() : existing.name;

    final currentSourceUrl =
        existing.warehouseUrl.isNotEmpty ? existing.warehouseUrl : existing.url;
    final trimmedUrlArg = urlArg?.trim() ?? '';
    final normalizedNewUrl = trimmedUrlArg.isNotEmpty
        ? CmsParser.extractAndNormalizeUrl(trimmedUrlArg)
        : '';
    final normalizedCurrentUrl = currentSourceUrl.isNotEmpty
        ? CmsParser.extractAndNormalizeUrl(currentSourceUrl)
        : '';
    final urlChanged =
        urlArg != null && trimmedUrlArg.isNotEmpty && normalizedNewUrl != normalizedCurrentUrl;

    if (urlChanged) {
      if (existing.format == 'Emby') {
        throw const _RpcException(
          'unsupported_operation',
          'Emby 媒体库不支持直接修改订阅链接，请重新连接媒体库',
        );
      }
      if (!normalizedNewUrl.startsWith('http://') &&
          !normalizedNewUrl.startsWith('https://')) {
        throw const _RpcException('invalid_args', '请输入有效的 HTTP / HTTPS 订阅链接');
      }
      final resolved = await client.resolveConfigInput(
        urlInput: normalizedNewUrl,
        defaultGroup: targetGroup,
        isPrivate: targetPrivate,
        subscriptionId: existing.id,
        defaultName: targetName,
      );
      final fmt = CmsParser.detectSubscriptionFormat(
        resolved.rawConfig,
        origin: resolved.origin,
      );
      final resolvedName = targetName.isNotEmpty
          ? targetName
          : (resolved.activeDepotName.isNotEmpty
              ? resolved.activeDepotName
              : (resolved.config.sites.length == 1
                  ? resolved.config.sites.first.name
                  : (Uri.tryParse(resolved.origin)?.host ?? existing.name)));
      final nextEntry = existing.copyWith(
        name: resolvedName,
        url: resolved.origin,
        warehouseUrl: resolved.depots.isEmpty ? '' : normalizedNewUrl,
        activeDepotName: resolved.activeDepotName,
        depots: resolved.depots,
        group: targetGroup,
        format: resolved.depots.isNotEmpty ? '多仓' : fmt,
        isPrivate: targetPrivate,
        enabled: targetEnabled,
        rawContent: resolved.rawConfig,
        siteCount: resolved.config.supportedSites.length,
        liveCount: resolved.config.lives.length,
        updatedAt: DateTime.now().millisecondsSinceEpoch,
      );
      await storage.updateSubscriptionEntry(nextEntry);
    } else if (nameArg != null) {
      final nextEntry = existing.copyWith(
        name: targetName,
        group: targetGroup,
        isPrivate: targetPrivate,
        enabled: targetEnabled,
        updatedAt: DateTime.now().millisecondsSinceEpoch,
      );
      await storage.updateSubscriptionEntry(nextEntry);
    } else {
      if (enabled != null) {
        await storage.toggleSubscriptionEnabled(id, enabled);
      }
      if (group != null) {
        await storage.updateSubscriptionGroup(id, group);
      }
      if (isPrivate != null) {
        await storage.toggleSubscriptionPrivacy(id, isPrivate);
      }
    }
    if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
      await storage.syncNetdiskCredentialsToAllSources();
    }
    _reloadConfigFromStorage();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcDeleteSubscription(
    Map<String, dynamic> args,
  ) async {
    final ids = _strList(args, 'ids')
        .map((e) => e.trim())
        .where((e) => e.isNotEmpty)
        .toList(growable: false);
    if (ids.isNotEmpty) {
      await storage.deleteSubscriptions(ids);
      _reloadConfigFromStorage();
      return _buildAppSnapshot();
    }
    final id = _str(args, 'id').trim();
    if (id.isEmpty) {
      throw const _RpcException('invalid_args', '订阅 ID 不能为空');
    }
    await storage.deleteSubscription(id);
    _reloadConfigFromStorage();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcSelectSite(Map<String, dynamic> args) async {
    final siteKey = _str(args, 'siteKey').trim();
    if (_privateUnlocked) {
      _selectedPrivateSiteKey = siteKey;
    } else {
      await storage.setSelectedSiteKey(siteKey);
    }
    return <String, dynamic>{'selectedSiteKey': siteKey};
  }

  Future<Map<String, dynamic>> _rpcUpdateSiteOverride(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final site = _findSiteByKey(siteKey);
    if (site == null) {
      throw _RpcException('not_found', '找不到片源：$siteKey');
    }
    final existing = storage.getSiteOverride(site) ?? const SiteOverride();
    final next = existing.copyWith(
      name: _optStr(args, 'name'),
      group: _optStr(args, 'group'),
      api: _optStr(args, 'api'),
      playUrl: _optStr(args, 'playUrl'),
      ext: _optStr(args, 'ext'),
      searchable: _optBool(args, 'searchable'),
    );
    await storage.saveSiteOverride(site, next.isEmpty ? null : next);
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcHideSite(Map<String, dynamic> args) async {
    final siteKey = _str(args, 'siteKey').trim();
    final site = _findSiteByKey(siteKey);
    if (site == null) {
      throw _RpcException('not_found', '找不到片源：$siteKey');
    }
    await storage.hideSite(storage.siteIdentityOf(site));
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcRestoreSite(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    if (siteKey.isEmpty) {
      throw const _RpcException('invalid_args', '片源标识不能为空');
    }
    final removed = <({String identity, CmsSite site})>[
      ...storage.getRemovedSiteEntries(privateMode: _privateUnlocked),
      ...storage.getRemovedSiteEntries(privateMode: !_privateUnlocked),
    ];
    String targetIdentity = siteKey;
    for (final entry in removed) {
      if (entry.site.key == siteKey ||
          entry.site.sourceKey == siteKey ||
          entry.identity == siteKey) {
        targetIdentity = entry.identity;
        break;
      }
    }
    await storage.restoreSite(targetIdentity);
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcReorderSites(
    Map<String, dynamic> args,
  ) async {
    final keys = _strList(args, 'siteKeys');
    final allSites = storage.loadSavedConfig()?.sites ?? const <CmsSite>[];
    final byKey = <String, CmsSite>{for (final s in allSites) s.key: s};
    final identities = <String>[];
    for (final key in keys) {
      final matched = byKey[key];
      identities.add(matched != null ? storage.siteIdentityOf(matched) : key);
    }
    await storage.reorderSites(identities);
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcResetRemovedSites() async {
    await storage.resetRemovedSites(privateMode: _privateUnlocked);
    _reloadConfigFromStorage();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcProbeSitesConnectivity(
    Map<String, dynamic> args,
  ) async {
    final probeId = _str(args, 'probeId').trim();
    if (probeId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少 probeId');
    }
    final requestedList = _strList(args, 'siteKeys')
        .map((k) => k.trim())
        .where((k) => k.isNotEmpty)
        .toList(growable: false);
    final timeoutMs = _int(args, 'timeoutMs', 8000).clamp(2000, 20000);

    final prev = _activeSiteProbes.remove(probeId);
    await prev?.cancel().catchError((_) {});

    final List<CmsSite> targetSites;
    if (requestedList.isEmpty) {
      targetSites = _visibleSites();
    } else {
      final found = <CmsSite>[];
      final seenKeys = <String>{};
      for (final key in requestedList) {
        if (!seenKeys.add(key)) continue;
        final site = _findSiteByKey(key);
        if (site != null) {
          found.add(site);
        }
      }
      targetSites = found;
    }

    final total = targetSites.length;
    if (total == 0) {
      Future<void>.microtask(() {
        if (_disposed) return;
        emitEvent('sitesProbeDone', <String, dynamic>{
          'probeId': probeId,
          'total': 0,
          'reachableCount': 0,
          'unreachableCount': 0,
          'elapsedMs': 0,
          'results': const <Map<String, dynamic>>[],
        });
      });
      return <String, dynamic>{
        'probeId': probeId,
        'total': 0,
      };
    }

    final orderByKey = <String, int>{
      for (var i = 0; i < targetSites.length; i++) targetSites[i].key: i,
    };
    final collected = <SiteConnectivityProbeResult>[];
    var completed = 0;
    var reachableCount = 0;
    var unreachableCount = 0;
    final sw = Stopwatch()..start();
    var lastProgressEmitMs = -1000;
    var doneEmitted = false;

    late final StreamSubscription<SiteConnectivityProbeResult> sub;
    final stream = client.probeSitesConnectivity(
      targetSites,
      maxConcurrency: 16,
      perSiteTimeout: Duration(milliseconds: timeoutMs),
    );
    sub = stream.listen(
      (res) {
        if (_disposed || !identical(_activeSiteProbes[probeId], sub)) return;
        collected.add(res);
        completed++;
        if (res.reachable) {
          reachableCount++;
        } else {
          unreachableCount++;
        }
        final elapsedMs = sw.elapsedMilliseconds;
        if (completed == 1 ||
            completed == total ||
            (elapsedMs - lastProgressEmitMs) >= 100) {
          lastProgressEmitMs = elapsedMs;
          emitEvent('sitesProbeProgress', <String, dynamic>{
            'probeId': probeId,
            'completed': completed,
            'total': total,
            'reachableCount': reachableCount,
            'unreachableCount': unreachableCount,
            'elapsedMs': elapsedMs,
            'latest': res.toJson(),
          });
        }
      },
      onError: (Object error) {
        AppLog.instance.logError(
          'probeSitesConnectivity($probeId) error: $error',
          source: 'MacosHeadlessCoreBridge',
        );
      },
      onDone: () {
        final isCurrent = identical(_activeSiteProbes[probeId], sub);
        if (isCurrent) {
          _activeSiteProbes.remove(probeId);
        }
        if (!isCurrent || _disposed || doneEmitted) return;
        doneEmitted = true;
        sw.stop();
        collected.sort((a, b) {
          if (a.reachable != b.reachable) {
            return a.reachable ? 1 : -1; // Unreachable sources first for cleanup.
          }
          final idxA = orderByKey[a.siteKey] ?? 0;
          final idxB = orderByKey[b.siteKey] ?? 0;
          return idxA.compareTo(idxB);
        });
        emitEvent('sitesProbeDone', <String, dynamic>{
          'probeId': probeId,
          'total': total,
          'reachableCount': reachableCount,
          'unreachableCount': unreachableCount,
          'elapsedMs': sw.elapsedMilliseconds,
          'results': [for (final r in collected) r.toJson()],
        });
      },
    );
    _activeSiteProbes[probeId] = sub;

    return <String, dynamic>{
      'probeId': probeId,
      'total': total,
    };
  }

  Future<Map<String, dynamic>> _rpcCancelSitesProbe(
    Map<String, dynamic> args,
  ) async {
    final probeId = _str(args, 'probeId').trim();
    if (probeId.isNotEmpty) {
      final sub = _activeSiteProbes.remove(probeId);
      await sub?.cancel().catchError((_) {});
    }
    return const <String, dynamic>{'success': true};
  }

  Future<Map<String, dynamic>> _rpcRemoveSitesBatch(
    Map<String, dynamic> args,
  ) async {
    final targetKeys = _strList(args, 'siteKeys')
        .map((k) => k.trim())
        .where((k) => k.isNotEmpty)
        .toSet();
    final visibleBefore = _visibleSites();
    final matched = <CmsSite>[
      for (final s in visibleBefore)
        if (targetKeys.contains(s.key)) s,
    ];

    if (matched.isNotEmpty) {
      await storage.removeSitesBatch(matched);
      _reloadConfigFromStorage();
    }

    final remainingVisible = _visibleSites();
    final currentSelected = _privateUnlocked
        ? _selectedPrivateSiteKey
        : storage.selectedSiteKey;
    final matchedKeys = matched.map((s) => s.key).toSet();
    final selectionRemoved = currentSelected.isNotEmpty &&
        (matchedKeys.contains(currentSelected) ||
            !remainingVisible.any((s) => s.key == currentSelected));

    if (selectionRemoved || currentSelected.isEmpty) {
      final nextSelected = _effectiveSelectedSiteKey();
      if (_privateUnlocked) {
        _selectedPrivateSiteKey = nextSelected;
      } else {
        await storage.setSelectedSiteKey(nextSelected);
      }
    }

    final removedEntries =
        storage.getRemovedSiteEntries(privateMode: _privateUnlocked);
    return <String, dynamic>{
      'removedCount': matched.length,
      'selectedSiteKey': _privateUnlocked
          ? _selectedPrivateSiteKey
          : storage.selectedSiteKey,
      'sites': remainingVisible.map(_serializeSite).toList(),
      'removedSiteKeys': [for (final r in removedEntries) r.site.key],
    };
  }

  // ---------------------------------------------------------------------------
  // 4. Catalog, Curated, Detail, Search, Cast, Scrape, Source Captcha
  // ---------------------------------------------------------------------------

  static bool _isMissingOrPlaceholderPoster(String rawPoster) {
    final p = rawPoster.trim().toLowerCase();
    if (p.isEmpty) return true;
    if (!p.startsWith('http://') && !p.startsWith('https://')) return true;
    return p.contains('nopic') ||
        p.contains('no_pic') ||
        p.contains('placeholder') ||
        p.contains('mac_default') ||
        p.contains('default_pic') ||
        p.contains('default.jpg') ||
        p.contains('default.png') ||
        p.endsWith('.gif');
  }

  void _scheduleTmdbEnrichmentForVideos(
    List<CmsVideo> videos, {
    CmsSite? site,
    String? siteKey,
    int maxLookups = 12,
  }) {
    if (_disposed ||
        !TmdbArtworkService.currentConfig.isConfigured ||
        videos.isEmpty ||
        maxLookups <= 0) {
      return;
    }

    final effectiveSiteKey = (siteKey ?? site?.key ?? '').trim();
    final selected = <CmsVideo>[];
    final seen = <String>{};

    void tryAdd(CmsVideo v) {
      if (selected.length >= maxLookups) return;
      final trimmedTitle = v.title.trim();
      if (trimmedTitle.isEmpty) return;
      final dedupKey = '${v.id.trim()}|$trimmedTitle';
      if (seen.add(dedupKey)) {
        selected.add(v);
      }
    }

    // Priority 1: top 6 Hero / showcase items FIRST so Hero #1 paints an HD
    // 16:9 landscape poster immediately without waiting for lower cards.
    for (final v in videos.take(6)) {
      if (selected.length >= maxLookups) break;
      tryAdd(v);
    }
    // Priority 2: videos with empty or placeholder poster.
    for (final v in videos) {
      if (selected.length >= maxLookups) break;
      if (_isMissingOrPlaceholderPoster(v.poster)) {
        tryAdd(v);
      }
    }
    if (selected.isEmpty) return;

    final byKey = <String, CmsVideo>{};
    final queries = <TmdbArtworkQuery>[];
    for (var i = 0; i < selected.length; i++) {
      final v = selected[i];
      final qKey = '$i|${v.id}';
      byKey[qKey] = v;
      queries.add(
        TmdbArtworkQuery(
          key: qKey,
          title: v.title,
          year: v.year,
          preferTv: TmdbArtworkService.inferPreferTv(v.title, v.remarks, v.tag)
              ? true
              : null,
        ),
      );
    }
    final heroFirstKey = queries.first.key;

    unawaited(() async {
      final pendingUpdates = <String, Map<String, dynamic>>{};
      Timer? flushTimer;

      void flushPending() {
        flushTimer?.cancel();
        flushTimer = null;
        if (_disposed || pendingUpdates.isEmpty) return;
        final batch = pendingUpdates.values.toList(growable: false);
        pendingUpdates.clear();
        emitEvent('tmdbPostersUpdated', <String, dynamic>{
          'updates': batch,
        });
      }

      try {
        await TmdbArtworkService.instance.enrichArtworkBatch(
          queries,
          fetchLandscapePoster: true,
          onProgressMatch: (qKey, m) {
            if (_disposed) return;
            final v = byKey[qKey];
            if (v == null) return;
            final effectiveBackdrop = m.effectiveLandscapeUrl;
            if (m.posterUrl.isEmpty && effectiveBackdrop.isEmpty) return;
            pendingUpdates[qKey] = <String, dynamic>{
              'siteKey': effectiveSiteKey,
              'videoId': v.id,
              'title': v.title,
              'poster': m.posterUrl,
              'backdrop': effectiveBackdrop,
              'landscapePoster': m.landscapePosterUrl,
            };
            if (qKey == heroFirstKey) {
              flushPending();
            } else if (flushTimer == null || !flushTimer!.isActive) {
              flushTimer = Timer(
                const Duration(milliseconds: 80),
                flushPending,
              );
            }
          },
        );
        flushPending();
      } catch (_) {
        // Background TMDB enrichment must never block or fail catalog loads.
      } finally {
        flushTimer?.cancel();
        flushTimer = null;
      }
    }());
  }

  void _emitHeroArtworkEvent({
    required String siteKey,
    required String videoId,
    required String title,
    required StylizedHeroArtwork artwork,
  }) {
    if (_disposed) return;
    if (!artwork.hasCleanBackdrop && !artwork.hasClearLogo) return;
    emitEvent('heroArtworkUpdated', <String, dynamic>{
      'siteKey': siteKey,
      'videoId': videoId,
      'title': title,
      'cleanBackdrop': artwork.cleanBackdropUrl,
      'cleanBackdropHeaders': artwork.cleanBackdropHeaders,
      'clearLogoPath': artwork.clearLogoDiskPath,
      'clearLogoUrl': artwork.clearLogoUrl,
      'clearLogoAspect': artwork.clearLogoAspectRatio,
    });
  }

  void _resolveHeroArtworkNonBlocking({
    required String siteKey,
    required String videoId,
    required String title,
    required String year,
    required bool preferTv,
    required bool isPrivate,
  }) {
    if (_disposed || isPrivate) return;
    final cleanTitle = title.trim();
    if (cleanTitle.isEmpty) return;

    var lastSignature = '';
    void emitIfImproved(StylizedHeroArtwork art) {
      if (_disposed) return;
      if (!art.hasCleanBackdrop && !art.hasClearLogo) return;
      final sig =
          '${art.cleanBackdropUrl}|${art.clearLogoDiskPath}|${art.clearLogoUrl}';
      if (sig == lastSignature) return;
      lastSignature = sig;
      _emitHeroArtworkEvent(
        siteKey: siteKey,
        videoId: videoId,
        title: title,
        artwork: art,
      );
    }

    unawaited(() async {
      try {
        final resolved = await StylizedClearLogoService.instance
            .resolveHeroArtwork(
              title: cleanTitle,
              year: year.trim(),
              preferTv: preferTv,
              isPrivate: isPrivate,
              tmdbConfig: TmdbArtworkService.currentConfig,
              onPartialUpdate: emitIfImproved,
            );
        if (resolved != null) {
          emitIfImproved(resolved);
        }
      } catch (_) {}
    }());
  }

  void _scheduleHeroArtworkForVideos(
    List<CmsVideo> videos, {
    CmsSite? site,
    String? siteKey,
    int maxItems = 6,
  }) {
    if (_disposed || videos.isEmpty || maxItems <= 0) return;
    final effectiveSiteKey = (siteKey ?? site?.key ?? '').trim();
    final isPrivate = (site?.isEffectivelyPrivate ?? false) ||
        (effectiveSiteKey.isNotEmpty && _isSitePrivate(effectiveSiteKey));
    if (isPrivate) return;

    final seen = <String>{};
    var count = 0;
    for (final v in videos) {
      if (count >= maxItems) break;
      final cleanTitle = v.title.trim();
      if (cleanTitle.isEmpty) continue;
      final dedup = '${v.id.trim()}|$cleanTitle';
      if (!seen.add(dedup)) continue;
      count++;
      final preferTv = TmdbArtworkService.inferPreferTv(
        v.title,
        v.remarks,
        v.tag,
      );
      _resolveHeroArtworkNonBlocking(
        siteKey: effectiveSiteKey,
        videoId: v.id,
        title: v.title,
        year: v.year,
        preferTv: preferTv,
        isPrivate: false,
      );
    }
  }

  Future<Map<String, dynamic>> _rpcPrefetchHeroArtwork(
    Map<String, dynamic> args,
  ) async {
    final rawItems = args['items'];
    if (rawItems is! List || rawItems.isEmpty) {
      return const <String, dynamic>{'queued': 0, 'activeIndex': 0};
    }
    final activeIndex = _int(args, 'activeIndex', 0);
    final parsed = <({
      String siteKey,
      String videoId,
      String title,
      String year,
      bool preferTv,
      bool isPrivate,
    })>[];
    for (final entry in rawItems) {
      if (entry is! Map) continue;
      final m = _normalizeMap(entry);
      final title = _str(m, 'title').trim();
      if (title.isEmpty) continue;
      final siteKey = _str(m, 'siteKey').trim();
      final videoId = _str(m, 'videoId').trim();
      final year = _str(m, 'year').trim();
      final preferTv = m.containsKey('preferTv') && m['preferTv'] != null
          ? _bool(m, 'preferTv', false)
          : TmdbArtworkService.inferPreferTv(
              title,
              _str(m, 'remarks'),
              _str(m, 'tag'),
            );
      final isPrivate = siteKey.isNotEmpty && _isSitePrivate(siteKey);
      parsed.add((
        siteKey: siteKey,
        videoId: videoId,
        title: title,
        year: year,
        preferTv: preferTv,
        isPrivate: isPrivate,
      ));
    }
    if (parsed.isEmpty) {
      return const <String, dynamic>{'queued': 0, 'activeIndex': 0};
    }
    final safeIndex = activeIndex.clamp(0, parsed.length - 1);

    var queued = 0;
    for (final offset in const <int>[0, 1, 2]) {
      final idx = safeIndex + offset;
      if (idx < 0 || idx >= parsed.length) continue;
      final item = parsed[idx];
      if (item.isPrivate) continue;
      queued++;
      _resolveHeroArtworkNonBlocking(
        siteKey: item.siteKey,
        videoId: item.videoId,
        title: item.title,
        year: item.year,
        preferTv: item.preferTv,
        isPrivate: false,
      );
    }

    final neighborTuples = <({String title, String year, bool preferTv})>[
      for (final item in parsed)
        if (!item.isPrivate)
          (title: item.title, year: item.year, preferTv: item.preferTv),
    ];
    if (neighborTuples.isNotEmpty) {
      final nonPrivateActiveIdx = parsed
              .take(safeIndex + 1)
              .where((e) => !e.isPrivate)
              .length -
          1;
      StylizedClearLogoService.instance.prefetchNeighbors(
        neighborTuples,
        nonPrivateActiveIdx.clamp(0, neighborTuples.length - 1),
        tmdbConfig: TmdbArtworkService.currentConfig,
      );
    }

    return <String, dynamic>{
      'queued': queued,
      'activeIndex': safeIndex,
    };
  }

  Future<Map<String, dynamic>> _rpcFetchHome(Map<String, dynamic> args) async {
    final requestedKey = _str(args, 'siteKey').trim();
    final forceRefresh = _bool(args, 'forceRefresh', false);
    final site = requestedKey.isNotEmpty
        ? _findSiteByKey(requestedKey)
        : _resolveActiveSite();
    if (site == null) {
      return <String, dynamic>{
        'siteKey': '',
        'categories': const <Map<String, dynamic>>[],
        'listing': const <String, dynamic>{
          'page': 1,
          'pageCount': 1,
          'videos': <Map<String, dynamic>>[],
        },
        'fromCache': false,
      };
    }

    if (!forceRefresh) {
      final cached = storage.getCachedSiteHome(site);
      if (cached != null) {
        final payload = <String, dynamic>{
          'siteKey': site.key,
          'categories': cached.categories.map(_serializeCategory).toList(),
          'listing': await _serializeListing(cached.listing, site: site),
          'fromCache': true,
        };
        _scheduleTmdbEnrichmentForVideos(cached.listing.videos, site: site);
        _scheduleHeroArtworkForVideos(
          cached.listing.videos.take(6).toList(growable: false),
          site: site,
        );
        return payload;
      }
    }

    final (categories, listing) = await client.fetchHome(site);
    await storage.saveCachedSiteHome(site, categories, listing);
    final payload = <String, dynamic>{
      'siteKey': site.key,
      'categories': categories.map(_serializeCategory).toList(),
      'listing': await _serializeListing(listing, site: site),
      'fromCache': false,
    };
    _scheduleTmdbEnrichmentForVideos(listing.videos, site: site);
    _scheduleHeroArtworkForVideos(
      listing.videos.take(6).toList(growable: false),
      site: site,
    );
    return payload;
  }

  Future<Map<String, dynamic>> _rpcFetchCategory(
    Map<String, dynamic> args,
  ) async {
    final requestedKey = _str(args, 'siteKey').trim();
    final site = requestedKey.isNotEmpty
        ? _findSiteByKey(requestedKey)
        : _resolveActiveSite();
    if (site == null) {
      throw const _RpcException('not_found', '当前没有可用的片源');
    }
    final categoryId = _str(args, 'categoryId').trim();
    final page = _int(args, 'page', 1).clamp(1, 9999);
    final primaryTab = _str(args, 'primaryTab').trim();
    final genreLabel = _str(args, 'genreLabel').trim();
    final area = _str(args, 'area').trim();
    final year = _str(args, 'year').trim();

    CmsFilter? filter;
    if (primaryTab.isNotEmpty ||
        genreLabel.isNotEmpty ||
        area.isNotEmpty ||
        year.isNotEmpty) {
      filter = CmsFilter(
        primaryTab: primaryTab.isEmpty ? 'recommend' : primaryTab,
        categoryId: categoryId,
        genreLabel: genreLabel,
        area: area,
        year: year,
      );
    }

    final listing = await client.fetchCategory(
      site,
      categoryId,
      page,
      filter: filter,
    );
    final payload = await _serializeListing(listing, site: site);
    _scheduleTmdbEnrichmentForVideos(listing.videos, site: site);
    return payload;
  }

  Future<Map<String, dynamic>> _rpcFetchCuratedModules(
    Map<String, dynamic> args,
  ) async {
    final forceRefresh = _bool(args, 'forceRefresh', false);
    final specs = CuratedDiscoveryService.modules;
    final lists = await Future.wait<List<CmsVideo>>(
      specs.map(
        (spec) => _curatedModuleLoader(spec, forceRefresh: forceRefresh)
            .catchError((Object _) => spec.seedItems),
      ),
    );
    final modules = <Map<String, dynamic>>[];
    final curatedFlat = <CmsVideo>[];
    final curatedLeads = <CmsVideo>[];
    for (var i = 0; i < specs.length; i++) {
      final spec = specs[i];
      if (lists[i].isNotEmpty) {
        curatedLeads.add(lists[i].first);
      }
      final videos = <Map<String, dynamic>>[];
      for (final v in lists[i]) {
        curatedFlat.add(v);
        videos.add(
          await _serializeVideo(
            v,
            siteKey: CuratedDiscoveryService.sentinelSiteKey,
            siteName: '精选发现',
          ),
        );
      }
      modules.add(<String, dynamic>{
        'id': spec.id,
        'title': spec.title,
        'subtitle': spec.subtitle,
        'badgeText': spec.badgeText,
        'videos': videos,
      });
    }
    _scheduleTmdbEnrichmentForVideos(
      curatedFlat,
      siteKey: CuratedDiscoveryService.sentinelSiteKey,
    );
    _scheduleHeroArtworkForVideos(
      curatedLeads,
      siteKey: CuratedDiscoveryService.sentinelSiteKey,
      maxItems: curatedLeads.length,
    );
    return <String, dynamic>{'modules': modules};
  }

  static final RegExp _titleNormStripPattern = RegExp(
    r'[\s·:：,，.。!！?？\-_—()（）\[\]【】《》]+',
  );

  static String _normalizeTitleForMatch(String raw) =>
      raw.trim().toLowerCase().replaceAll(_titleNormStripPattern, '');

  static bool _hasPlayableRoutes(CmsVideo video) {
    return video.lines.any(
      (l) => l.episodes.any(
        (e) => e.isDirectPlayable || e.needsSourceResolution,
      ),
    );
  }

  static CmsVideo _mergeResolvedVideo(CmsVideo video, CmsVideo fallback) {
    return CmsVideo(
      id: video.id,
      title: video.title.isNotEmpty ? video.title : fallback.title,
      poster: video.poster.isNotEmpty ? video.poster : fallback.poster,
      remarks: video.remarks.isNotEmpty ? video.remarks : fallback.remarks,
      year: video.year.isNotEmpty ? video.year : fallback.year,
      area: video.area.isNotEmpty ? video.area : fallback.area,
      actor: video.actor.isNotEmpty ? video.actor : fallback.actor,
      description: video.description.isNotEmpty
          ? video.description
          : fallback.description,
      tag: video.tag.isNotEmpty ? video.tag : fallback.tag,
      doubanScore: video.doubanScore ?? fallback.doubanScore,
      rtScore: video.rtScore ?? fallback.rtScore,
      lines: video.lines,
      sourceWarnings: video.sourceWarnings,
    );
  }

  /// Races candidate sources concurrently and returns immediately on the first
  /// high-confidence (exact or normalized title) match with valid play routes,
  /// canceling all slower stragglers instead of waiting for slow sources to time out.
  Future<(CmsSite, CmsVideo)> _resolvePlayableDetailFast(
    CmsSite source,
    CmsVideo item,
    List<CmsSite> candidates, {
    Duration perSiteTimeout = const Duration(seconds: 6),
    Duration fuzzyGraceWindow = const Duration(milliseconds: 350),
  }) async {
    final isCuratedSource = CuratedDiscoveryService.isCuratedSite(source) ||
        source.api.trim().isEmpty;

    if (!isCuratedSource && !CspBridge.isDoubanSite(source)) {
      return client.playableDetail(source, item, candidates);
    }

    var detail = item;
    if (CspBridge.isDoubanSite(source) && detail.title.trim().isEmpty) {
      try {
        detail = await client.fetchDetail(source, item);
      } catch (_) {}
    }

    final queryTitle = CspBridge.searchTitleForVideo(detail);
    if (queryTitle.isEmpty) {
      return (source, detail);
    }
    final normTitle = _normalizeTitleForMatch(queryTitle);

    final filtered = candidates
        .where(
          (s) =>
              s.key != source.key &&
              (isCuratedSource ||
                  s.isEffectivelyPrivate == source.isEffectivelyPrivate) &&
              s.searchable &&
              s.canBrowse &&
              !CspBridge.isDoubanSite(s) &&
              !CspBridge.isMyDriveSite(s),
        )
        .toList(growable: false);

    int sitePriority(CmsSite s) {
      if (CspBridge.isBiliSite(s) ||
          CspBridge.isFirstAidSite(s) ||
          CspBridge.isTuxiaobeiSite(s)) {
        return 2;
      }
      if (CspBridge.isNetdiskSite(s) || CspBridge.usesWoggNetdiskAdapter(s)) {
        return 1;
      }
      return 0;
    }

    final indexed = filtered.indexed.toList()
      ..sort((a, b) {
        final cmp = sitePriority(a.$2).compareTo(sitePriority(b.$2));
        return cmp != 0 ? cmp : a.$1.compareTo(b.$1);
      });
    final sites = indexed.map((e) => e.$2).take(16).toList(growable: false);
    if (sites.isEmpty) {
      if (isCuratedSource) {
        return (
          source,
          CmsVideo(
            id: detail.id,
            title: detail.title,
            poster: detail.poster,
            remarks: detail.remarks,
            year: detail.year,
            area: detail.area,
            actor: detail.actor,
            description: detail.description,
            tag: detail.tag,
            doubanScore: detail.doubanScore,
            rtScore: detail.rtScore,
            lines: const [],
            sourceWarnings: [
              '当前尚未添加可搜索的片源，无法拉取《${detail.title}》的播放线路；请先点击右上角「+」导入片源或多仓订阅。',
            ],
          ),
        );
      }
      return (source, detail);
    }

    bool yearCompatible(String candYear) =>
        detail.year.isEmpty || candYear.isEmpty || candYear == detail.year;

    bool isHighConfidenceTitle(String candidateTitle) {
      final trimmed = candidateTitle.trim();
      if (trimmed == queryTitle) return true;
      return normTitle.isNotEmpty && _normalizeTitleForMatch(trimmed) == normTitle;
    }

    const maxConcurrency = 8;
    final winner = Completer<(CmsSite, CmsVideo)?>();
    final activeAborts = <Completer<void>>{};
    ({CmsSite site, CmsVideo video, int score})? bestFuzzy;
    Timer? fuzzyTimer;
    var nextIndex = 0;
    var inFlight = 0;

    void cancelAllActive() {
      fuzzyTimer?.cancel();
      fuzzyTimer = null;
      for (final abort in activeAborts.toList()) {
        if (!abort.isCompleted) abort.complete();
        _activePlayableDetailCancels.remove(abort);
      }
      activeAborts.clear();
    }

    void finishWith((CmsSite, CmsVideo)? result) {
      if (!winner.isCompleted) {
        winner.complete(result);
      }
      cancelAllActive();
    }

    void recordFuzzyCandidate(CmsSite site, CmsVideo video, int score) {
      if (winner.isCompleted) return;
      if (bestFuzzy == null || score > bestFuzzy!.score) {
        bestFuzzy = (site: site, video: video, score: score);
      }
      fuzzyTimer ??= Timer(fuzzyGraceWindow, () {
        if (!winner.isCompleted && bestFuzzy != null) {
          finishWith((bestFuzzy!.site, bestFuzzy!.video));
        }
      });
    }

    Future<void> raceSite(CmsSite site, Completer<void> siteAbort) async {
      try {
        await client.runSourceOperation<void>(
          () async {
            if (winner.isCompleted || siteAbort.isCompleted || _disposed) return;
            final listing = await client.fetchSearch(site, queryTitle);
            if (winner.isCompleted || siteAbort.isCompleted || _disposed) return;

            final highCandidates = <CmsVideo>[];
            final fuzzyCandidates = <({CmsVideo video, int score})>[];

            for (final v in listing.videos) {
              if (!yearCompatible(v.year)) continue;
              if (isHighConfidenceTitle(v.title)) {
                highCandidates.add(v);
              } else if (isCuratedSource) {
                final score =
                    CuratedDiscoveryService.titleMatchScore(queryTitle, v.title);
                if (score >= 60) {
                  fuzzyCandidates.add((video: v, score: score));
                }
              }
            }

            // Fast-path: inline playable routes on an exact/normalized search hit.
            for (final found in highCandidates) {
              if (_hasPlayableRoutes(found)) {
                finishWith((site, _mergeResolvedVideo(found, detail)));
                return;
              }
            }

            // Concurrently fetch details for top high-confidence candidates so
            // the first valid playable route wins immediately.
            if (highCandidates.isNotEmpty) {
              final probeDone = Completer<void>();
              var pending = highCandidates.take(3).length;
              for (final found in highCandidates.take(3)) {
                unawaited(
                  client.fetchDetail(site, found).then((video) {
                    if (winner.isCompleted || siteAbort.isCompleted || _disposed) {
                      return;
                    }
                    if (!yearCompatible(video.year)) return;
                    if (isHighConfidenceTitle(video.title) &&
                        _hasPlayableRoutes(video)) {
                      finishWith((site, _mergeResolvedVideo(video, detail)));
                    }
                  }).catchError((Object _) {}).whenComplete(() {
                    pending--;
                    if ((pending <= 0 || winner.isCompleted) &&
                        !probeDone.isCompleted) {
                      probeDone.complete();
                    }
                  }),
                );
              }
              await Future.any<void>([
                probeDone.future,
                winner.future.then((_) {}),
                siteAbort.future,
              ]);
              if (winner.isCompleted || siteAbort.isCompleted || _disposed) {
                return;
              }
            }

            // Fallback fuzzy tier (curated discovery only) — allows exact matches
            // from slightly slower sources a short grace window to overtake.
            if (fuzzyCandidates.isNotEmpty) {
              fuzzyCandidates.sort((a, b) => b.score.compareTo(a.score));
              final topFuzzy = fuzzyCandidates.take(2).toList(growable: false);
              final fuzzyProbeDone = Completer<void>();
              var pending = topFuzzy.length;
              for (final entry in topFuzzy) {
                unawaited(
                  client.fetchDetail(site, entry.video).then((video) {
                    if (winner.isCompleted || siteAbort.isCompleted || _disposed) {
                      return;
                    }
                    if (!yearCompatible(video.year)) return;
                    final score = CuratedDiscoveryService.titleMatchScore(
                      queryTitle,
                      video.title,
                    );
                    if (score >= 60 && _hasPlayableRoutes(video)) {
                      final merged = _mergeResolvedVideo(video, detail);
                      if (isHighConfidenceTitle(video.title)) {
                        finishWith((site, merged));
                      } else {
                        recordFuzzyCandidate(site, merged, score);
                      }
                    }
                  }).catchError((Object _) {}).whenComplete(() {
                    pending--;
                    if ((pending <= 0 || winner.isCompleted) &&
                        !fuzzyProbeDone.isCompleted) {
                      fuzzyProbeDone.complete();
                    }
                  }),
                );
              }
              await Future.any<void>([
                fuzzyProbeDone.future,
                winner.future.then((_) {}),
                siteAbort.future,
              ]);
            }
          },
          cancellation: siteAbort,
        );
      } catch (_) {
        // Individual source failures or aborts must never derail competing sources.
      }
    }

    void pump() {
      if (winner.isCompleted || _disposed) return;
      while (!winner.isCompleted &&
          !_disposed &&
          inFlight < maxConcurrency &&
          nextIndex < sites.length) {
        final candidateSite = sites[nextIndex++];
        inFlight++;
        final siteAbort = Completer<void>();
        activeAborts.add(siteAbort);
        _activePlayableDetailCancels.add(siteAbort);
        unawaited(
          raceSite(candidateSite, siteAbort)
              .timeout(perSiteTimeout, onTimeout: () {
            if (!siteAbort.isCompleted) siteAbort.complete();
          }).catchError((Object _) {}).whenComplete(() {
            if (!siteAbort.isCompleted) siteAbort.complete();
            activeAborts.remove(siteAbort);
            _activePlayableDetailCancels.remove(siteAbort);
            inFlight--;
            if (winner.isCompleted) return;
            if (nextIndex < sites.length && !_disposed) {
              pump();
            } else if (inFlight <= 0 && !winner.isCompleted) {
              if (bestFuzzy != null) {
                finishWith((bestFuzzy!.site, bestFuzzy!.video));
              } else {
                finishWith(null);
              }
            }
          }),
        );
      }
    }

    try {
      pump();
      final matched = await winner.future;
      if (matched != null) return matched;
      if (isCuratedSource) {
        return (
          source,
          CmsVideo(
            id: detail.id,
            title: detail.title,
            poster: detail.poster,
            remarks: detail.remarks,
            year: detail.year,
            area: detail.area,
            actor: detail.actor,
            description: detail.description,
            tag: detail.tag,
            doubanScore: detail.doubanScore,
            rtScore: detail.rtScore,
            lines: const [],
            sourceWarnings: [
              '已在已添加的 ${sites.length} 个片源中搜索，暂未找到《${detail.title}》的可用播放线路；可点击上方「跨源搜索」或切换多仓子仓后重试。',
            ],
          ),
        );
      }
      return (source, detail);
    } finally {
      cancelAllActive();
    }
  }

  Future<void> _enrichDetailInBackground({
    required int generation,
    required CmsSite site,
    required CmsVideo video,
    required List<String> baseBadges,
    bool tmdbOnly = false,
  }) async {
    bool isCancelled() => _disposed || generation != _detailEnrichGeneration;
    if (isCancelled()) return;

    try {
      if (_detailEnricher != null) {
        final custom = await _detailEnricher(
          site: site,
          video: video,
          isCancelled: isCancelled,
        );
        if (isCancelled() || custom == null || custom.isEmpty) return;
        emitEvent('detailEnriched', <String, dynamic>{
          'siteKey': site.key,
          'videoId': video.id,
          'title': video.title,
          ...custom,
        });
        return;
      }

      final scrapeOverride = storage.getSeriesScrapeOverride(
        site.key,
        video.id,
        isPrivate: site.isEffectivelyPrivate,
      );
      final title = (scrapeOverride != null &&
              scrapeOverride.matchedTitle.trim().isNotEmpty)
          ? scrapeOverride.matchedTitle.trim()
          : video.title.trim();
      final year = (scrapeOverride != null &&
              scrapeOverride.matchedYear.trim().isNotEmpty)
          ? scrapeOverride.matchedYear.trim()
          : video.year.trim();
      final actorRaw = video.actor.trim();
      if (title.isEmpty && actorRaw.isEmpty) return;

      final detailSeasonCounts = <int, int>{};
      for (final line in video.lines) {
        final scrapeRes = SeriesScraper.scrapeLineEpisodes(
          line.episodes,
          seriesTitle: title,
          episodeOffset: scrapeOverride?.episodeOffset ?? 0,
          manualOverrides: scrapeOverride?.episodeNumberOverrides ?? const {},
          episodeCalibrations: scrapeOverride?.episodeCalibrations ?? const {},
        );
        for (final info in scrapeRes.byOriginalIndex) {
          final s = info.seasonNumber;
          if (s != null && s > 0) {
            detailSeasonCounts[s] = (detailSeasonCounts[s] ?? 0) + 1;
          }
        }
      }
      int? detectedDetailSeason = scrapeOverride
          ?.episodeCalibrations[_seriesSeasonCalibrationKey]
          ?.seasonNumber;
      if (detectedDetailSeason == null && detailSeasonCounts.isNotEmpty) {
        detectedDetailSeason = detailSeasonCounts.entries
            .reduce((a, b) => a.value >= b.value ? a : b)
            .key;
      }
      detectedDetailSeason ??=
          _extractSeasonHintFromTitle(video.title) ??
              _extractSeasonHintFromTitle(title);
      final heroSeasonTitle = (detectedDetailSeason != null &&
              detectedDetailSeason > 0 &&
              TmdbArtworkService.extractSeasonHint(title) == null)
          ? '$title 第$detectedDetailSeason季'
          : title;

      List<Map<String, dynamic>>? castPayload;
      List<Map<String, dynamic>>? episodesPayload;
      List<String>? stillsPayload;
      TmdbArtworkMatch? tmdbMatch;
      StylizedHeroArtwork? heroArtwork;
      var emittedPreliminary = false;
      var emittedPrelimBackdrop = '';
      var emittedPrelimLandscape = '';
      final extraBadgeSources = <String?>[];

      bool applyTmdbFields(
        TmdbArtworkMatch tm,
        Map<String, dynamic> target, {
        bool allowSeriesBackdrop = true,
      }) {
        var changed = false;
        if (tm.posterUrl.isNotEmpty &&
            (_isMissingOrPlaceholderPoster(video.poster) ||
                video.poster.trim() != tm.posterUrl)) {
          target['poster'] = tm.posterUrl;
          changed = true;
        }
        final effectiveBackdrop = tm.effectiveLandscapeUrl;
        if (allowSeriesBackdrop && effectiveBackdrop.isNotEmpty) {
          target['backdrop'] = effectiveBackdrop;
          changed = true;
        }
        if (allowSeriesBackdrop && tm.landscapePosterUrl.isNotEmpty) {
          target['landscapePoster'] = tm.landscapePosterUrl;
          changed = true;
        }
        if (tm.overview.isNotEmpty && video.description.trim().isEmpty) {
          target['overview'] = tm.overview;
          changed = true;
        }
        if (tm.voteAverage != null && tm.voteAverage! > 0) {
          final rounded = double.parse(tm.voteAverage!.toStringAsFixed(1));
          target['tmdbRating'] = rounded;
          if (video.doubanScore == null) {
            target['doubanScore'] = rounded;
          }
          changed = true;
        }
        return changed;
      }

      final bool isSpecificLaterSeasonHero =
          detectedDetailSeason != null && detectedDetailSeason >= 2;

      await Future.wait<void>([
        if (!site.isEffectivelyPrivate && title.isNotEmpty)
          () async {
            try {
              final preferTv = TmdbArtworkService.inferPreferTv(
                heroSeasonTitle,
                video.remarks,
                video.tag,
              );
              var lastHeroSig = '';
              void emitHeroPartial(StylizedHeroArtwork art) {
                if (isCancelled()) return;
                if (!art.hasCleanBackdrop && !art.hasClearLogo) return;
                heroArtwork = art;
                final sig =
                    '${art.cleanBackdropUrl}|${art.clearLogoDiskPath}|${art.clearLogoUrl}';
                if (sig == lastHeroSig) return;
                lastHeroSig = sig;
                _emitHeroArtworkEvent(
                  siteKey: site.key,
                  videoId: video.id,
                  title: video.title,
                  artwork: art,
                );
              }

              final resolved = await StylizedClearLogoService.instance
                  .resolveHeroArtwork(
                    title: heroSeasonTitle,
                    year: year,
                    preferTv: preferTv || detectedDetailSeason != null,
                    isPrivate: site.isEffectivelyPrivate,
                    tmdbConfig: TmdbArtworkService.currentConfig,
                    onPartialUpdate: emitHeroPartial,
                  )
                  .timeout(const Duration(seconds: 12));
              if (!isCancelled() && resolved != null) {
                heroArtwork = resolved;
                emitHeroPartial(resolved);
              }
            } catch (_) {}
          }(),
        if (title.isNotEmpty && TmdbArtworkService.currentConfig.isConfigured)
          () async {
            try {
              final preferTv = TmdbArtworkService.inferPreferTv(
                heroSeasonTitle,
                video.remarks,
                video.tag,
              )
                  ? true
                  : null;
              final match = await TmdbArtworkService.instance
                  .resolveArtwork(
                    title,
                    year: year,
                    preferTv: preferTv,
                    fetchLandscapePoster: !isSpecificLaterSeasonHero,
                    onPreliminaryMatch: (preliminary) {
                      if (isCancelled()) return;
                      final prelimPayload = <String, dynamic>{
                        'siteKey': site.key,
                        'videoId': video.id,
                        'title': video.title,
                      };
                      if (applyTmdbFields(
                        preliminary,
                        prelimPayload,
                        allowSeriesBackdrop: !isSpecificLaterSeasonHero,
                      )) {
                        emittedPreliminary = true;
                        emittedPrelimBackdrop = isSpecificLaterSeasonHero
                            ? ''
                            : preliminary.effectiveLandscapeUrl;
                        emittedPrelimLandscape = isSpecificLaterSeasonHero
                            ? ''
                            : preliminary.landscapePosterUrl;
                        emitEvent('detailEnriched', prelimPayload);
                      }
                    },
                  )
                  .timeout(const Duration(seconds: 10));
              if (!isCancelled() && match != null) {
                tmdbMatch = match;
              }
            } catch (_) {}
          }(),
        if (!tmdbOnly && actorRaw.isNotEmpty)
          () async {
            try {
              final members = await CastAvatarService.resolveCast(
                title: title,
                actorRaw: actorRaw,
                year: year,
              ).timeout(const Duration(seconds: 10));
              if (!isCancelled() && members.isNotEmpty) {
                castPayload = [
                  for (final m in members)
                    <String, dynamic>{
                      'name': m.name,
                      'role': m.role,
                      'avatarUrl': m.avatarUrl,
                    },
                ];
              }
            } catch (_) {}
          }(),
        if (!tmdbOnly && title.isNotEmpty)
          () async {
            try {
              final override = storage.getSeriesScrapeOverride(
                site.key,
                video.id,
                isPrivate: site.isPrivate,
              );
              var epCount = 0;
              var maxEpNum = 0;
              final seasonCounts = <int, int>{};
              for (final line in video.lines) {
                if (line.episodes.length > epCount) {
                  epCount = line.episodes.length;
                }
                final scrapeRes = SeriesScraper.scrapeLineEpisodes(
                  line.episodes,
                  seriesTitle: title,
                  episodeOffset: override?.episodeOffset ?? 0,
                  manualOverrides: override?.episodeNumberOverrides ?? const {},
                  episodeCalibrations:
                      override?.episodeCalibrations ?? const {},
                );
                if (scrapeRes.maxEpisodeNumber != null &&
                    scrapeRes.maxEpisodeNumber! > maxEpNum) {
                  maxEpNum = scrapeRes.maxEpisodeNumber!;
                }
                for (final info in scrapeRes.byOriginalIndex) {
                  final s = info.seasonNumber;
                  if (s != null && s > 0) {
                    seasonCounts[s] = (seasonCounts[s] ?? 0) + 1;
                  }
                }
              }
              int? detectedSeason = override
                  ?.episodeCalibrations[_seriesSeasonCalibrationKey]
                  ?.seasonNumber;
              if (detectedSeason == null && seasonCounts.isNotEmpty) {
                detectedSeason = seasonCounts.entries
                    .reduce((a, b) => a.value >= b.value ? a : b)
                    .key;
              }
              detectedSeason ??= _extractSeasonHintFromTitle(title);
              final catalog = await _resolveAuthoritativeEpisodeCatalog(
                source: override?.source ?? '',
                subjectId: override?.subjectId ?? '',
                title: title,
                year: year,
                requestedSeason: detectedSeason,
                hintEpisodeCount: epCount,
                maxEpisodeNumber: maxEpNum,
                includeEmptySlots: false,
              ).timeout(const Duration(seconds: 15));
              final eps = (catalog['episodes'] as List?)
                      ?.whereType<Map<String, dynamic>>()
                      .toList() ??
                  const <Map<String, dynamic>>[];
              if (!isCancelled() && eps.isNotEmpty) {
                episodesPayload = eps;
                stillsPayload = const <String>[];
              }
            } catch (_) {}
          }(),
        if (!tmdbOnly && title.isNotEmpty && video.doubanScore == null)
          () async {
            try {
              final candidates = await SeriesScraper.searchCandidates(title)
                  .timeout(const Duration(seconds: 5));
              if (isCancelled() || candidates.isEmpty) return;
              final norm = _normalizeTitleForMatch(title);
              final matched = candidates.firstWhere(
                (c) => _normalizeTitleForMatch(c.title) == norm,
                orElse: () => candidates.first,
              );
              if (matched.subtitle.isNotEmpty) {
                extraBadgeSources.add(matched.subtitle);
              }
              if (matched.mediaBadge.isNotEmpty) {
                extraBadgeSources.add(matched.mediaBadge);
              }
            } catch (_) {}
          }(),
      ]);

      if (isCancelled()) return;

      final payload = <String, dynamic>{
        'siteKey': site.key,
        'videoId': video.id,
        'title': video.title,
      };
      var hasUpdate = false;
      if (tmdbMatch != null) {
        final tm = tmdbMatch!;
        final allowSeriesBackdrop = !isSpecificLaterSeasonHero ||
            heroArtwork == null ||
            !heroArtwork!.hasCleanBackdrop;
        final upgradedLandscape = allowSeriesBackdrop &&
            (tm.effectiveLandscapeUrl != emittedPrelimBackdrop ||
                tm.landscapePosterUrl != emittedPrelimLandscape);
        if (!emittedPreliminary || upgradedLandscape) {
          if (applyTmdbFields(
            tm,
            payload,
            allowSeriesBackdrop: allowSeriesBackdrop,
          )) {
            hasUpdate = true;
          }
        }
      }
      if (heroArtwork != null) {
        final art = heroArtwork!;
        if (art.hasCleanBackdrop) {
          payload['cleanBackdrop'] = art.cleanBackdropUrl;
          if (art.cleanBackdropHeaders.isNotEmpty) {
            payload['cleanBackdropHeaders'] = art.cleanBackdropHeaders;
          }
          if ((payload['backdrop'] ?? '').toString().isEmpty) {
            payload['backdrop'] = art.cleanBackdropUrl;
          }
          hasUpdate = true;
        }
        if (art.clearLogoDiskPath.isNotEmpty) {
          payload['clearLogoPath'] = art.clearLogoDiskPath;
          hasUpdate = true;
        }
        if (art.clearLogoUrl.isNotEmpty) {
          payload['clearLogoUrl'] = art.clearLogoUrl;
          hasUpdate = true;
        }
        if (art.clearLogoAspectRatio > 0) {
          payload['clearLogoAspect'] = art.clearLogoAspectRatio;
        }
      }
      if (castPayload != null && castPayload!.isNotEmpty) {
        payload['cast'] = castPayload;
        hasUpdate = true;
      }
      if (episodesPayload != null && episodesPayload!.isNotEmpty) {
        payload['episodes'] = episodesPayload;
        hasUpdate = true;
      }
      if (stillsPayload != null && stillsPayload!.isNotEmpty) {
        payload['stills'] = stillsPayload;
        hasUpdate = true;
      }
      if (extraBadgeSources.isNotEmpty) {
        final fused = MediaBadges.fuseBadges(
          sources: <String?>[...baseBadges, ...extraBadgeSources],
        ).map((b) => b.label).toList(growable: false);
        if (fused.isNotEmpty) {
          payload['badges'] = fused;
          hasUpdate = true;
        }
      }
      if (hasUpdate) {
        emitEvent('detailEnriched', payload);
      }
    } catch (_) {
      // Background enrichment errors must never break or delay detail display.
    }
  }

  Future<Map<String, dynamic>> _rpcFetchDetail(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final title = _str(args, 'title').trim();
    final poster = _str(args, 'poster').trim();
    final remarks = _str(args, 'remarks').trim();
    final resolveCurated = _bool(args, 'resolveCurated', false) ||
        siteKey == CuratedDiscoveryService.sentinelSiteKey ||
        videoId.startsWith('curated:');

    if (videoId.isEmpty && title.isEmpty) {
      throw const _RpcException('invalid_args', '缺少影片标识或标题');
    }

    final fallback = CmsVideo(
      id: videoId,
      title: title,
      poster: poster,
      remarks: remarks,
    );

    CmsSite resolvedSite;
    CmsVideo detailedVideo;

    final visibleAvailable = storage.prioritizeSites(
      _visibleSites().where((s) => s.supported),
    );

    if (resolveCurated) {
      final (matchedSite, matchedVideo) = await _resolvePlayableDetailFast(
        CuratedDiscoveryService.curatedSiteSentinel,
        fallback,
        visibleAvailable,
      );
      resolvedSite = matchedSite;
      detailedVideo = matchedVideo;
    } else {
      final targetSite = _findSiteByKey(siteKey);
      if (targetSite == null) {
        throw _RpcException('not_found', '找不到片源：$siteKey');
      }
      final shouldUsePlayableDetail = CspBridge.isDoubanSite(targetSite) ||
          CspBridge.isSearchOnlySite(targetSite) ||
          CmsClient.isGenericPlaceholderVodId(videoId);
      if (shouldUsePlayableDetail) {
        final (matchedSite, matchedVideo) = await _resolvePlayableDetailFast(
          targetSite,
          fallback,
          visibleAvailable,
        );
        resolvedSite = matchedSite;
        detailedVideo = matchedVideo;
      } else {
        resolvedSite = targetSite;
        detailedVideo = await client.fetchDetail(targetSite, fallback);
      }
    }

    final isPrivate =
        _privateUnlocked || resolvedSite.isEffectivelyPrivate;
    final isFav = storage.isFavorite(
      resolvedSite.key,
      detailedVideo.id,
      forPrivate: isPrivate,
    );
    if (isFav && !isPrivate) {
      unawaited(() async {
        final marked = await storage.markFavoriteUpdateRead(
          resolvedSite.key,
          detailedVideo.id,
        );
        if (marked && !_disposed) {
          emitEvent('favoriteUpdatesChanged', <String, dynamic>{
            'updates': _serializeFavoriteUpdates(),
          });
        }
      }());
    }
    final skipIntro = storage.getVideoSkipIntroSec(
      resolvedSite.key,
      detailedVideo.id,
      isPrivate: resolvedSite.isEffectivelyPrivate,
    );
    final skipOutro = storage.getVideoSkipOutroSec(
      resolvedSite.key,
      detailedVideo.id,
      isPrivate: resolvedSite.isEffectivelyPrivate,
    );
    final scrapeOverride = storage.getSeriesScrapeOverride(
      resolvedSite.key,
      detailedVideo.id,
      isPrivate: resolvedSite.isEffectivelyPrivate,
    );

    var detailTmdbKey = '';
    var detailDoubanId = '';
    if (scrapeOverride != null) {
      if (scrapeOverride.source == 'tmdb' &&
          scrapeOverride.subjectId.trim().isNotEmpty) {
        final rawSub = scrapeOverride.subjectId.trim().toLowerCase();
        detailTmdbKey = rawSub.contains(':')
            ? WatchHistoryEntry.sanitizeTmdbKey(rawSub)
            : WatchHistoryEntry.sanitizeTmdbKey(
                '${scrapeOverride.isTv ? 'tv' : 'movie'}:$rawSub',
              );
      } else if (scrapeOverride.source == 'douban') {
        detailDoubanId =
            WatchHistoryEntry.sanitizeDoubanId(scrapeOverride.subjectId);
      }
    }
    final scopedDetailHistory = isPrivate
        ? storage
            .getWatchHistory(forPrivate: true)
            .where((h) => _isSitePrivate(h.site))
            .toList(growable: false)
        : storage.getWatchHistory(forPrivate: false);
    final bookmarkMatch = CrossSourceHistoryMerger.findBestBookmarkForVideo(
      scopedDetailHistory,
      siteKey: resolvedSite.key,
      videoId: detailedVideo.id,
      title: detailedVideo.title,
      tmdbKey: detailTmdbKey,
      doubanId: detailDoubanId,
      year: detailedVideo.year,
      mergeAcrossSources: storage.historyCrossSourceMerge,
    );
    final historyItem = bookmarkMatch?.bookmark;
    final crossSourceFromSite =
        (bookmarkMatch != null && bookmarkMatch.fromCrossSource)
            ? bookmarkMatch.bookmark.site
            : '';
    final crossSourceMatchLabel =
        (bookmarkMatch != null && bookmarkMatch.fromCrossSource)
            ? CrossSourceHistoryMerger.matchBadgeLabel(bookmarkMatch.matchKind)
            : '';

    final serializedVideo = await _serializeVideo(
      detailedVideo,
      site: resolvedSite,
      includeLinesAndFusedBadges: true,
      scrapeOverride: scrapeOverride,
    );
    final maxLineIndex =
        detailedVideo.lines.isEmpty ? 0 : detailedVideo.lines.length - 1;
    final recommendedIdx = storage
        .pickRecommendedLineIndex(detailedVideo.lines)
        .clamp(0, maxLineIndex);

    final response = <String, dynamic>{
      'siteKey': resolvedSite.key,
      'siteName': resolvedSite.name,
      'video': serializedVideo,
      'isFavorite': isFav,
      'history': historyItem?.toJson(),
      'crossSourceResumeFromSite': crossSourceFromSite,
      'crossSourceMatchLabel': crossSourceMatchLabel,
      'skipIntroSec': skipIntro,
      'skipOutroSec': skipOutro,
      'scrapeOverride': scrapeOverride != null
          ? _serializeScrapeOverride(scrapeOverride)
          : null,
      'recommendedLineIndex': recommendedIdx,
    };

    // Return source detail immediately; run secondary metadata/rating/cast/TMDB
    // enrichment asynchronously without blocking the initial SwiftUI response.
    final skipBg = _bool(args, 'skipBackgroundEnrich', false);
    final runFullEnrich = _detailEnricher != null ||
        _bool(args, 'backgroundEnrich', false) ||
        (_channelBound && !skipBg);
    final runTmdbOnlyEnrich = !runFullEnrich &&
        !skipBg &&
        TmdbArtworkService.currentConfig.isConfigured;
    if ((runFullEnrich || runTmdbOnlyEnrich) && !_disposed) {
      final gen = ++_detailEnrichGeneration;
      unawaited(
        _enrichDetailInBackground(
          generation: gen,
          site: resolvedSite,
          video: detailedVideo,
          baseBadges: (serializedVideo['badges'] as List?)?.cast<String>() ??
              const <String>[],
          tmdbOnly: runTmdbOnlyEnrich,
        ),
      );
    }

    return response;
  }

  Future<Map<String, dynamic>> _rpcSearchStart(
    Map<String, dynamic> args,
  ) async {
    final searchId = _str(args, 'searchId').trim();
    final keyword = _str(args, 'keyword').trim();
    final forceRefresh = _bool(args, 'forceRefresh', false);
    final requestedSiteKeys = _strList(args, 'siteKeys').toSet();
    if (searchId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少 searchId');
    }
    if (keyword.isEmpty) {
      throw const _RpcException('invalid_args', '搜索关键词不能为空');
    }

    final existing = _activeSearches.remove(searchId);
    await existing?.cancel().catchError((_) {});

    await storage.addSearchKeyword(keyword, forPrivate: _privateUnlocked);

    final visible = storage.prioritizeSites(_visibleSites());
    final targets = requestedSiteKeys.isEmpty
        ? visible
        : visible.where((s) => requestedSiteKeys.contains(s.key)).toList();

    final searchConcurrency =
        targets.length >= 48 ? 20 : (targets.length >= 20 ? 16 : 12);
    final sw = Stopwatch()..start();
    var lastProgressEmitMs = -1000;
    StreamSubscription<(CmsSite, List<CmsVideo>)>? sub;
    final stream = client.searchAcrossSites(
      targets,
      keyword,
      maxConcurrency: searchConcurrency,
      useCache: !forceRefresh,
      onSiteProgress: (completed, total, hitSites, site) {
        if (_disposed ||
            (sub != null && !identical(_activeSearches[searchId], sub))) {
          return;
        }
        final nowMs = sw.elapsedMilliseconds;
        if (completed == total || nowMs - lastProgressEmitMs >= 120) {
          lastProgressEmitMs = nowMs;
          emitEvent('searchProgress', <String, dynamic>{
            'searchId': searchId,
            'completed': completed,
            'total': total,
            'hitSites': hitSites,
            'elapsedMs': nowMs,
          });
        }
      },
    );
    final pendingBatches = <Future<void>>[];
    sub = stream.listen(
      (event) {
        if (_disposed || !identical(_activeSearches[searchId], sub)) return;
        final (site, videos) = event;
        if (videos.isEmpty) return;
        final maybeFuture = _emitSearchBatch(searchId, sub!, site, videos);
        if (maybeFuture != null) {
          pendingBatches.add(maybeFuture.catchError((Object _) {}));
        }
      },
      onError: (_) {},
      onDone: () async {
        if (pendingBatches.isNotEmpty) {
          await Future.wait(List<Future<void>>.of(pendingBatches));
        }
        if (!_disposed && identical(_activeSearches[searchId], sub)) {
          _activeSearches.remove(searchId);
          sw.stop();
          emitEvent('searchDone', <String, dynamic>{
            'searchId': searchId,
            'totalSites': targets.length,
            'elapsedMs': sw.elapsedMilliseconds,
          });
        }
      },
      cancelOnError: false,
    );
    _activeSearches[searchId] = sub;

    return <String, dynamic>{
      'searchId': searchId,
      'totalSites': targets.length,
    };
  }

  Future<void>? _emitSearchBatch(
    String searchId,
    StreamSubscription<(CmsSite, List<CmsVideo>)> sub,
    CmsSite site,
    List<CmsVideo> videos,
  ) {
    if (_disposed || !identical(_activeSearches[searchId], sub)) return null;

    // Fast path: serialize non-Emby videos synchronously in one tight loop
    // (zero per-video microtask stalls).
    final syncHeadersList =
        List<Map<String, String>?>.filled(videos.length, null);
    var needsAsyncHeaders = false;
    for (var i = 0; i < videos.length; i++) {
      final h = _resolvePosterHeadersSyncIfPossible(
        videos[i].poster,
        site: site,
      );
      syncHeadersList[i] = h;
      if (h == null) {
        needsAsyncHeaders = true;
      }
    }

    if (!needsAsyncHeaders) {
      final encodedVideos = <Map<String, dynamic>>[
        for (var i = 0; i < videos.length; i++)
          _serializeVideoSync(
            videos[i],
            posterHeaders: syncHeadersList[i]!,
            site: site,
          ),
      ];
      emitEvent('searchBatch', <String, dynamic>{
        'searchId': searchId,
        'siteKey': site.key,
        'siteName': site.name,
        'videos': encodedVideos,
      });
      return null;
    }

    return () async {
      final resolvedHeaders = await Future.wait<Map<String, String>>([
        for (var i = 0; i < videos.length; i++)
          syncHeadersList[i] != null
              ? Future<Map<String, String>>.value(syncHeadersList[i]!)
              : _resolvePosterHeaders(videos[i].poster, site: site),
      ]);
      if (_disposed || !identical(_activeSearches[searchId], sub)) return;
      final encodedVideos = <Map<String, dynamic>>[
        for (var i = 0; i < videos.length; i++)
          _serializeVideoSync(
            videos[i],
            posterHeaders: resolvedHeaders[i],
            site: site,
          ),
      ];
      emitEvent('searchBatch', <String, dynamic>{
        'searchId': searchId,
        'siteKey': site.key,
        'siteName': site.name,
        'videos': encodedVideos,
      });
    }();
  }

  Future<Map<String, dynamic>> _rpcSearchCancel(
    Map<String, dynamic> args,
  ) async {
    final searchId = _str(args, 'searchId').trim();
    if (searchId.isNotEmpty) {
      final sub = _activeSearches.remove(searchId);
      await sub?.cancel().catchError((_) {});
    }
    return const <String, dynamic>{'success': true};
  }

  Future<Map<String, dynamic>> _rpcClearSearchHistory() async {
    await storage.clearSearchHistory(forPrivate: _privateUnlocked);
    return <String, dynamic>{
      'searchHistory': storage.getSearchHistory(forPrivate: _privateUnlocked),
    };
  }

  Future<Map<String, dynamic>> _rpcRemoveSearchKeyword(
    Map<String, dynamic> args,
  ) async {
    final keyword = _str(args, 'keyword').trim();
    if (keyword.isNotEmpty) {
      await storage.removeSearchKeyword(keyword, forPrivate: _privateUnlocked);
    }
    return <String, dynamic>{
      'searchHistory': storage.getSearchHistory(forPrivate: _privateUnlocked),
    };
  }

  Future<Map<String, dynamic>> _rpcFetchCastAvatars(
    Map<String, dynamic> args,
  ) async {
    final title = _str(args, 'title').trim();
    final actorRaw = _str(args, 'actorRaw').trim();
    final year = _str(args, 'year').trim();
    final members = await CastAvatarService.resolveCast(
      title: title,
      actorRaw: actorRaw,
      year: year,
    );
    return <String, dynamic>{
      'cast': [
        for (final m in members)
          <String, dynamic>{
            'name': m.name,
            'role': m.role,
            'avatarUrl': m.avatarUrl,
          },
      ],
    };
  }

  Future<Directory> _nativePosterCacheDir() async {
    final dir = Directory(
      '${Directory.systemTemp.path}${Platform.pathSeparator}marco_native_poster_v1',
    );
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    return dir;
  }

  Future<File> _writePosterCacheBytes(File target, Uint8List bytes) async {
    final tmp = File(
      '${target.path}.${DateTime.now().microsecondsSinceEpoch}.tmp',
    );
    await tmp.writeAsBytes(bytes, flush: true);
    try {
      await tmp.rename(target.path);
      return target;
    } catch (_) {
      if (await target.exists()) {
        try {
          await tmp.delete();
        } catch (_) {}
        return target;
      }
      return tmp;
    }
  }

  static String rewriteTmdbImageUrlToActiveMirror(
    String rawUrl, {
    bool preferLandscape = false,
  }) {
    final trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return '';
    final tpIdx = trimmed.indexOf('/t/p/');
    if (tpIdx < 0) return trimmed;
    final suffix = trimmed.substring(tpIdx);
    final cfg = TmdbArtworkService.currentConfig;
    final imgBase = cfg.normalizedImageBaseUrl;
    var rewritten =
        imgBase.isNotEmpty ? '$imgBase$suffix' : trimmed;
    final imgHost = Uri.tryParse(rewritten)?.host.toLowerCase() ?? '';
    final isCustomMirror =
        imgHost.isNotEmpty && !TmdbArtworkService.isDirectTmdbHost(imgHost);
    if (isCustomMirror) {
      if (preferLandscape && rewritten.contains('/t/p/original/')) {
        rewritten = rewritten.replaceFirst('/t/p/original/', '/t/p/w1280/');
      } else if (!preferLandscape && rewritten.contains('/t/p/w780/')) {
        rewritten = rewritten.replaceFirst('/t/p/w780/', '/t/p/w500/');
      }
    }
    return rewritten;
  }

  Future<Map<String, dynamic>> _rpcResolvePoster(
    Map<String, dynamic> args,
  ) async {
    final rawUrl = _str(args, 'url').trim();
    final rawTitle = _str(args, 'title').trim();
    final rawYear = _str(args, 'year').trim();
    final videoId = _str(args, 'videoId').trim();
    final siteKey = _str(args, 'siteKey').trim();
    final preferHd = _bool(args, 'preferHd', false);

    SeriesScrapeOverride? ov;
    if (siteKey.isNotEmpty && videoId.isNotEmpty) {
      ov = storage.getSeriesScrapeOverride(
        siteKey,
        videoId,
        isPrivate: _isSitePrivate(siteKey),
      );
    }
    final baseUrl =
        (ov != null && ov.posterUrl.trim().isNotEmpty) ? ov.posterUrl.trim() : rawUrl;
    final effectiveUrl = rewriteTmdbImageUrlToActiveMirror(
      baseUrl,
      preferLandscape: false,
    );
    final effectiveTitle = (ov != null && ov.matchedTitle.trim().isNotEmpty)
        ? ov.matchedTitle.trim()
        : rawTitle;
    final effectiveYear = (ov != null && ov.matchedYear.trim().isNotEmpty)
        ? ov.matchedYear.trim()
        : rawYear;

    if (effectiveUrl.isEmpty && effectiveTitle.isEmpty) {
      return const <String, dynamic>{'filePath': ''};
    }

    final digest = sha256
        .convert(
          utf8.encode(
            'poster_v2|$effectiveUrl|$effectiveTitle|$effectiveYear|$preferHd',
          ),
        )
        .toString()
        .substring(0, 32);
    final cacheDir = await _nativePosterCacheDir();
    final cachedFile = File(
      '${cacheDir.path}${Platform.pathSeparator}$digest.img',
    );
    try {
      if (await cachedFile.exists() && await cachedFile.length() > 256) {
        return <String, dynamic>{'filePath': cachedFile.path};
      }
    } catch (_) {}

    bool hasUsableBytes(Uint8List? data) =>
        PosterLoader.looksLikeValidPosterBytes(data);

    Uint8List? bytes;
    if (_posterBytesResolver != null) {
      bytes = await _posterBytesResolver(
        url: effectiveUrl,
        title: effectiveTitle,
        year: effectiveYear,
        videoId: videoId,
        siteKey: siteKey,
        preferHd: preferHd,
        isLandscape: false,
      );
    } else {
      if (effectiveUrl.isEmpty && effectiveTitle.isNotEmpty) {
        // When the source provides no poster URL (e.g. netdisk search sites),
        // prefer verified official domestic databases first, then configured
        // TMDB (with strict title verification), and only lastly fall back to
        // caption-verified image search.
        try {
          bytes = await PosterLoader.loadVerifiedByTitle(
            effectiveTitle,
            year: effectiveYear,
          );
        } catch (_) {}
        if (!hasUsableBytes(bytes) &&
            TmdbArtworkService.currentConfig.isConfigured) {
          try {
            final preferTv = TmdbArtworkService.inferPreferTv(effectiveTitle);
            final cachedTmdb = TmdbArtworkService.instance.peekCachedArtwork(
              title: effectiveTitle,
              year: effectiveYear,
              preferTv: preferTv,
            );
            final tmdbMatch = cachedTmdb ??
                await TmdbArtworkService.instance
                    .resolveArtwork(
                      effectiveTitle,
                      year: effectiveYear,
                      preferTv: preferTv ? true : null,
                      fetchLandscapePoster: false,
                    )
                    .timeout(const Duration(seconds: 7));
            final tmdbTitleMatches = tmdbMatch != null &&
                (PosterLoader.isSameWorkTitle(tmdbMatch.title, effectiveTitle) ||
                    (tmdbMatch.originalTitle.isNotEmpty &&
                        PosterLoader.isSameWorkTitle(
                          tmdbMatch.originalTitle,
                          effectiveTitle,
                        )));
            final tmdbPosterUrl = tmdbTitleMatches
                ? rewriteTmdbImageUrlToActiveMirror(
                    tmdbMatch.posterUrl,
                    preferLandscape: false,
                  )
                : '';
            if (tmdbPosterUrl.isNotEmpty) {
              bytes = await PosterLoader.load(
                tmdbPosterUrl,
                title: effectiveTitle,
                year: effectiveYear,
              );
            }
          } catch (_) {}
        }
        if (!hasUsableBytes(bytes)) {
          try {
            bytes = await PosterLoader.loadHdByTitle(
              effectiveTitle,
              rawUrl: '',
              year: effectiveYear,
            );
          } catch (_) {}
        }
      } else {
        if (preferHd && effectiveTitle.isNotEmpty) {
          try {
            bytes = await PosterLoader.loadHdByTitle(
              effectiveTitle,
              rawUrl: effectiveUrl,
              year: effectiveYear,
            );
          } catch (_) {}
        }
        if (!hasUsableBytes(bytes)) {
          try {
            bytes = await PosterLoader.load(
              effectiveUrl,
              title: effectiveTitle,
              year: effectiveYear,
            );
          } catch (_) {}
        }
        if (!hasUsableBytes(bytes) && effectiveTitle.isNotEmpty) {
          try {
            bytes = await PosterLoader.loadVerifiedByTitle(
              effectiveTitle,
              year: effectiveYear,
            );
          } catch (_) {}
        }
        if (!hasUsableBytes(bytes) &&
            effectiveTitle.isNotEmpty &&
            TmdbArtworkService.currentConfig.isConfigured) {
          try {
            final preferTv = TmdbArtworkService.inferPreferTv(effectiveTitle);
            final cachedTmdb = TmdbArtworkService.instance.peekCachedArtwork(
              title: effectiveTitle,
              year: effectiveYear,
              preferTv: preferTv,
            );
            final tmdbMatch = cachedTmdb ??
                await TmdbArtworkService.instance
                    .resolveArtwork(
                      effectiveTitle,
                      year: effectiveYear,
                      preferTv: preferTv ? true : null,
                      fetchLandscapePoster: false,
                    )
                    .timeout(const Duration(seconds: 7));
            final tmdbTitleMatches = tmdbMatch != null &&
                (PosterLoader.isSameWorkTitle(tmdbMatch.title, effectiveTitle) ||
                    (tmdbMatch.originalTitle.isNotEmpty &&
                        PosterLoader.isSameWorkTitle(
                          tmdbMatch.originalTitle,
                          effectiveTitle,
                        )));
            final tmdbPosterUrl = tmdbTitleMatches
                ? rewriteTmdbImageUrlToActiveMirror(
                    tmdbMatch.posterUrl,
                    preferLandscape: false,
                  )
                : '';
            if (tmdbPosterUrl.isNotEmpty) {
              bytes = await PosterLoader.load(
                tmdbPosterUrl,
                title: effectiveTitle,
                year: effectiveYear,
              );
            }
          } catch (_) {}
        }
        if (!hasUsableBytes(bytes) && effectiveTitle.isNotEmpty) {
          try {
            // The source URL already failed or returned a placeholder pixel,
            // so pass rawUrl: '' so loadHdByTitle allows full fallback.
            bytes = await PosterLoader.loadHdByTitle(
              effectiveTitle,
              rawUrl: '',
              year: effectiveYear,
            );
          } catch (_) {}
        }
      }
    }

    if (!hasUsableBytes(bytes)) {
      return const <String, dynamic>{'filePath': ''};
    }
    final saved = await _writePosterCacheBytes(cachedFile, bytes!);
    return <String, dynamic>{'filePath': saved.path};
  }

  Future<Map<String, dynamic>> _rpcResolveHeroBackdrop(
    Map<String, dynamic> args,
  ) async {
    final rawUrl = _str(args, 'url').trim();
    final rawTitle = _str(args, 'title').trim();
    final rawYear = _str(args, 'year').trim();
    final videoId = _str(args, 'videoId').trim();
    final siteKey = _str(args, 'siteKey').trim();

    SeriesScrapeOverride? ov;
    if (siteKey.isNotEmpty && videoId.isNotEmpty) {
      ov = storage.getSeriesScrapeOverride(
        siteKey,
        videoId,
        isPrivate: _isSitePrivate(siteKey),
      );
    }
    final effectiveTitle = (ov != null && ov.matchedTitle.trim().isNotEmpty)
        ? ov.matchedTitle.trim()
        : rawTitle;
    final seasonHint =
        ov?.episodeCalibrations[_seriesSeasonCalibrationKey]?.seasonNumber ??
            TmdbArtworkService.extractSeasonHint(rawTitle) ??
            TmdbArtworkService.extractSeasonHint(effectiveTitle);
    final effectiveYear = (ov != null && ov.matchedYear.trim().isNotEmpty)
        ? ov.matchedYear.trim()
        : rawYear;
    final effectivePoster =
        (ov != null && ov.posterUrl.trim().isNotEmpty) ? ov.posterUrl.trim() : rawUrl;
    String preferredBackdrop = ov?.backdropUrl.trim() ?? '';
    if (preferredBackdrop.isEmpty && rawUrl.isNotEmpty) {
      final lowerRaw = rawUrl.toLowerCase();
      final looksLikeDirectBackdrop =
          lowerRaw.contains('image.tmdb.org') ||
              lowerRaw.contains('/t/p/w1280/') ||
              lowerRaw.contains('/t/p/w780/') ||
              lowerRaw.contains('/t/p/w300/') ||
              lowerRaw.contains('/view/photo/l/public/') ||
              lowerRaw.contains('/view/photo/m/public/') ||
              lowerRaw.contains('/view/photo/s/public/') ||
              lowerRaw.contains('/view/photo/sqxs/public/') ||
              lowerRaw.contains('/view/photo/raw/public/') ||
              lowerRaw.contains('backdrop') ||
              lowerRaw.contains('fanart') ||
              lowerRaw.contains('landscape') ||
              lowerRaw.contains('horizontal_cover');
      if (looksLikeDirectBackdrop) {
        preferredBackdrop = PosterLoader.upgradeUrlToHd(rawUrl);
      }
    }
    if (preferredBackdrop.isEmpty && effectiveTitle.isNotEmpty) {
      final cachedStylized = StylizedClearLogoService.instance.peekCached(
        title: rawTitle.isNotEmpty ? rawTitle : effectiveTitle,
        year: effectiveYear,
        seasonHint: seasonHint,
      );
      if (cachedStylized != null &&
          cachedStylized.cleanBackdropUrl.trim().isNotEmpty) {
        preferredBackdrop =
            PosterLoader.upgradeUrlToHd(cachedStylized.cleanBackdropUrl);
      }
    }
    if (preferredBackdrop.isEmpty &&
        effectiveTitle.isNotEmpty &&
        (seasonHint == null || seasonHint <= 1)) {
      final cachedTmdb = TmdbArtworkService.instance.peekCachedArtwork(
        title: effectiveTitle,
        year: effectiveYear,
      );
      final tmdbWide = cachedTmdb?.effectiveLandscapeUrl.trim() ?? '';
      if (tmdbWide.isNotEmpty) {
        preferredBackdrop = PosterLoader.upgradeUrlToHd(tmdbWide);
      }
    }
    if (preferredBackdrop.isEmpty &&
        effectiveTitle.isNotEmpty &&
        TmdbArtworkService.currentConfig.isConfigured &&
        seasonHint != null &&
        seasonHint >= 2) {
      try {
        final tmdbHero = await TmdbArtworkService.instance
            .fetchCleanBackdropAndLogo(
              title: effectiveTitle,
              year: effectiveYear,
              preferTv: true,
              seasonHint: seasonHint,
            );
        if (tmdbHero != null && tmdbHero.hasCleanBackdrop) {
          preferredBackdrop = tmdbHero.cleanBackdropUrl;
        }
      } catch (_) {}
    }
    if (preferredBackdrop.isEmpty && videoId.isNotEmpty) {
      final curatedBackdrop = CuratedDiscoveryService.backdropFor(
        CmsVideo(id: videoId, title: effectiveTitle, poster: ''),
      );
      if (curatedBackdrop.isNotEmpty) {
        preferredBackdrop = PosterLoader.upgradeUrlToHd(curatedBackdrop);
      }
    }
    if (preferredBackdrop.isNotEmpty) {
      preferredBackdrop = rewriteTmdbImageUrlToActiveMirror(
        PosterLoader.upgradeUrlToHd(preferredBackdrop),
        preferLandscape: true,
      );
    }
    final backdropHost =
        Uri.tryParse(preferredBackdrop)?.host.toLowerCase() ?? '';
    final allowOriginalUpgrade =
        backdropHost.isEmpty || TmdbArtworkService.isDirectTmdbHost(backdropHost);
    final preferredOriginalBackdrop =
        (allowOriginalUpgrade && preferredBackdrop.contains('/t/p/w1280/'))
            ? preferredBackdrop.replaceFirst('/t/p/w1280/', '/t/p/original/')
            : preferredBackdrop;
    final preferredDoubanId =
        (ov != null && ov.source == 'douban') ? ov.subjectId.trim() : '';

    if (effectiveTitle.isEmpty &&
        preferredBackdrop.isEmpty &&
        effectivePoster.isEmpty) {
      return const <String, dynamic>{'filePath': ''};
    }

    final seasonToken = seasonHint != null ? 's$seasonHint' : '';
    final digest = sha256
        .convert(
          utf8.encode(
            'hero_hd4|$seasonToken|$preferredOriginalBackdrop|$preferredDoubanId|$effectivePoster|$effectiveTitle|$effectiveYear',
          ),
        )
        .toString()
        .substring(0, 32);
    final cacheDir = await _nativePosterCacheDir();
    final cachedFile = File(
      '${cacheDir.path}${Platform.pathSeparator}hero_hd4_$digest.img',
    );
    try {
      if (await cachedFile.exists() && await cachedFile.length() > 256) {
        return <String, dynamic>{'filePath': cachedFile.path};
      }
    } catch (_) {}

    bool hasUsableBytes(Uint8List? data) =>
        PosterLoader.looksLikeValidPosterBytes(data);

    Uint8List? bytes;
    if (_posterBytesResolver != null) {
      bytes = await _posterBytesResolver(
        url: preferredBackdrop.isNotEmpty ? preferredBackdrop : effectivePoster,
        title: effectiveTitle,
        year: effectiveYear,
        videoId: videoId,
        siteKey: siteKey,
        preferHd: true,
        isLandscape: true,
      );
    } else {
      if (effectiveTitle.isNotEmpty || preferredOriginalBackdrop.isNotEmpty) {
        try {
          bytes = await PosterLoader.loadLandscapeByTitle(
            effectiveTitle,
            year: effectiveYear,
            fallbackUrl: effectivePoster,
            preferredBackdropUrl: preferredOriginalBackdrop,
            preferredDoubanId: preferredDoubanId,
            preferredDoubanIsTv: ov?.isTv ?? true,
          );
        } catch (_) {}
      }
      if (!hasUsableBytes(bytes) && effectiveTitle.isNotEmpty) {
        try {
          bytes = await PosterLoader.loadHdByTitle(
            effectiveTitle,
            rawUrl: effectivePoster,
            year: effectiveYear,
            strictHero: true,
          );
        } catch (_) {}
      }
      if (!hasUsableBytes(bytes) &&
          (effectivePoster.isNotEmpty || effectiveTitle.isNotEmpty)) {
        try {
          bytes = await PosterLoader.load(
            effectivePoster,
            title: effectiveTitle,
            year: effectiveYear,
          );
        } catch (_) {}
      }
    }

    if (!hasUsableBytes(bytes)) {
      return const <String, dynamic>{'filePath': ''};
    }
    final saved = await _writePosterCacheBytes(cachedFile, bytes!);
    return <String, dynamic>{'filePath': saved.path};
  }

  static bool _isBingPollutedImageUrl(String url) {
    final lower = url.trim().toLowerCase();
    return lower.contains('bing.net') || lower.contains('bing.com');
  }

  static int? _extractSeasonHintFromTitle(String title) {
    final trimmed = title.trim();
    if (trimmed.isEmpty) return null;
    final en = RegExp(
      r'(?:^|[\s._\-\[\(【（])(?:Season[\s._\-]*0*(\d{1,2})|[Ss]0*(\d{1,2}))(?=$|[\s._\-\]\)】）])',
      caseSensitive: false,
    ).firstMatch(trimmed);
    if (en != null) {
      final n = int.tryParse(en.group(1) ?? en.group(2) ?? '');
      if (n != null && n > 0 && n <= 30) return n;
    }
    final cn = RegExp(r'第\s*([0-9一二三四五六七八九十两]+)\s*[季部]')
        .firstMatch(trimmed);
    if (cn != null) {
      final raw = cn.group(1)!;
      final direct = int.tryParse(raw);
      if (direct != null && direct > 0 && direct <= 30) return direct;
      const map = <String, int>{
        '一': 1, '二': 2, '两': 2, '三': 3, '四': 4, '五': 5,
        '六': 6, '七': 7, '八': 8, '九': 9, '十': 10,
      };
      if (map.containsKey(raw)) return map[raw];
    }
    return null;
  }

  /// Unified authoritative episode metadata resolver shared by the detail page,
  /// background detail enrichment, and Feiniu-style single-episode scraping.
  ///
  /// Connects directly to TMDB (when configured), Douban, Bangumi (paginated),
  /// Bilibili PGC, and 360 Baike `tvplot` — and NEVER injects random Bing Image
  /// Search thumbnails as fake episode covers.
  Future<Map<String, dynamic>> _resolveAuthoritativeEpisodeCatalog({
    String source = '',
    String subjectId = '',
    required String title,
    String year = '',
    int? requestedSeason,
    int hintEpisodeCount = 0,
    int maxEpisodeNumber = 0,
    bool includeEmptySlots = false,
  }) async {
    final normSource = source.trim().toLowerCase();
    final normSubjectId = subjectId.trim();
    final normTitle = title.trim();
    final normYear = year.trim();
    final targetMaxNeeded = math.max(
      hintEpisodeCount.clamp(0, 600),
      maxEpisodeNumber.clamp(0, 600),
    );

    final merged =
        <int, ({String title, String summary, String coverUrl, String airDate})>{};

    void upsertEpisode(
      int epNum, {
      String title = '',
      String summary = '',
      String coverUrl = '',
      String airDate = '',
      bool preferIncoming = false,
    }) {
      if (epNum <= 0 || epNum > 2000) return;
      final cleanTitle = title.trim();
      final cleanSummary = summary.trim();
      final rawCover = coverUrl.trim();
      final cleanCover = _isBingPollutedImageUrl(rawCover) ? '' : rawCover;
      final cleanAir = airDate.trim();
      final existing = merged[epNum];
      if (existing == null) {
        merged[epNum] = (
          title: cleanTitle,
          summary: cleanSummary,
          coverUrl: cleanCover,
          airDate: cleanAir,
        );
        return;
      }
      final existingTitleGeneric = existing.title.isEmpty ||
          _isGenericEpisodeLabel(existing.title);
      final incomingTitleGeneric =
          cleanTitle.isEmpty || _isGenericEpisodeLabel(cleanTitle);
      String nextTitle;
      if (preferIncoming && !incomingTitleGeneric) {
        nextTitle = cleanTitle;
      } else if (!existingTitleGeneric) {
        nextTitle = existing.title;
      } else if (!incomingTitleGeneric) {
        nextTitle = cleanTitle;
      } else {
        nextTitle = existing.title.isNotEmpty ? existing.title : cleanTitle;
      }
      final nextSummary = (preferIncoming && cleanSummary.isNotEmpty)
          ? cleanSummary
          : (existing.summary.isNotEmpty ? existing.summary : cleanSummary);
      final nextCover = (preferIncoming && cleanCover.isNotEmpty)
          ? cleanCover
          : (existing.coverUrl.isNotEmpty ? existing.coverUrl : cleanCover);
      final nextAir = (preferIncoming && cleanAir.isNotEmpty)
          ? cleanAir
          : (existing.airDate.isNotEmpty ? existing.airDate : cleanAir);
      merged[epNum] = (
        title: nextTitle,
        summary: nextSummary,
        coverUrl: nextCover,
        airDate: nextAir,
      );
    }

    var resolvedSource = normSource;
    var resolvedSubjectId = normSubjectId;
    var resolvedSeriesTitle = normTitle;
    var selectedSeason = (requestedSeason != null && requestedSeason > 0)
        ? requestedSeason
        : 1;
    var seasons = <Map<String, dynamic>>[];
    var remoteEpisodeCount = hintEpisodeCount.clamp(0, 600);
    var tmdbResolved = false;

    // 1 & 2. Run direct TMDB lookup AND direct selected non-TMDB source lookup
    // in parallel so custom reverse proxies (~4s) and Bangumi (~4s) don't stack
    // sequentially and hit timeouts.
    await Future.wait<void>([
      if (TmdbArtworkService.currentConfig.isConfigured)
        () async {
          int tmdbId = 0;
          if (normSource == 'tmdb' && normSubjectId.isNotEmpty) {
            tmdbId = SeriesScraper.parseTmdbNumericId(normSubjectId);
          }
          if (tmdbId <= 0 && normTitle.isNotEmpty) {
            try {
              final matches = await TmdbArtworkService.instance
                  .searchMatches(
                    normTitle,
                    year: normYear,
                    preferTv: true,
                    maxResults: 4,
                  )
                  .timeout(const Duration(seconds: 10));
              final tvMatch =
                  matches.where((m) => m.mediaType == 'tv').firstOrNull;
              if (tvMatch != null && tvMatch.tmdbId > 0) {
                tmdbId = tvMatch.tmdbId;
              }
            } catch (_) {}
          }
          if (tmdbId > 0) {
            try {
              final tmdbRes = await TmdbArtworkService.instance
                  .fetchTvSeasonsAndEpisodes(
                    tmdbId: tmdbId,
                    seasonNumber: requestedSeason,
                  )
                  .timeout(const Duration(seconds: 12));
              if (tmdbRes != null) {
                tmdbResolved = true;
                if (resolvedSource.isEmpty ||
                    normSource == 'tmdb' ||
                    tmdbRes.episodes.isNotEmpty) {
                  resolvedSource = 'tmdb';
                  resolvedSubjectId = 'tv:$tmdbId';
                }
                if (tmdbRes.seriesTitle.isNotEmpty) {
                  resolvedSeriesTitle = tmdbRes.seriesTitle;
                }
                selectedSeason = tmdbRes.selectedSeason;
                seasons = [
                  for (final s in tmdbRes.seasons)
                    <String, dynamic>{
                      'seasonNumber': s.seasonNumber,
                      'name': s.name,
                      'episodeCount': s.episodeCount,
                    },
                ];
                for (final ep in tmdbRes.episodes) {
                  upsertEpisode(
                    ep.episodeNumber,
                    title: ep.title,
                    summary: ep.summary,
                    coverUrl: ep.coverUrl,
                    airDate: ep.airDate,
                    preferIncoming: true,
                  );
                }
                if (tmdbRes.episodes.length > remoteEpisodeCount) {
                  remoteEpisodeCount = tmdbRes.episodes.length;
                }

                // Multi-season cumulative episode pack support: when no explicit
                // season was requested (e.g. files numbered 1..52 across Season 1+2)
                // and Season 1 has fewer episodes than maxEpisodeNumber, fetch
                // subsequent regular seasons in parallel and map cumulatively.
                if (requestedSeason == null &&
                    maxEpisodeNumber > tmdbRes.episodes.length) {
                  final regularSeasons = tmdbRes.seasons
                      .where((s) => s.seasonNumber > tmdbRes.selectedSeason && s.episodeCount > 0)
                      .toList()
                    ..sort((a, b) => a.seasonNumber.compareTo(b.seasonNumber));
                  if (regularSeasons.isNotEmpty) {
                    var cumulativeBase = tmdbRes.episodes.length;
                    final seasonsToFetch = <({int seasonNumber, int offset})>[];
                    for (final s in regularSeasons) {
                      if (cumulativeBase >= maxEpisodeNumber ||
                          seasonsToFetch.length >= 4) {
                        break;
                      }
                      seasonsToFetch.add((
                        seasonNumber: s.seasonNumber,
                        offset: cumulativeBase,
                      ));
                      cumulativeBase += s.episodeCount;
                    }
                    if (seasonsToFetch.isNotEmpty) {
                      final extraResults = await Future.wait(
                        seasonsToFetch.map((req) async {
                          try {
                            final eps = await TmdbArtworkService.instance
                                .fetchTvSeasonEpisodesOnly(
                                  tmdbId: tmdbId,
                                  seasonNumber: req.seasonNumber,
                                )
                                .timeout(const Duration(seconds: 10));
                            return (offset: req.offset, episodes: eps);
                          } catch (_) {
                            return (
                              offset: req.offset,
                              episodes: const <TmdbTvEpisodeDetail>[],
                            );
                          }
                        }),
                      );
                      for (final batch in extraResults) {
                        for (final ep in batch.episodes) {
                          final absNum = batch.offset + ep.episodeNumber;
                          upsertEpisode(
                            absNum,
                            title: ep.title,
                            summary: ep.summary,
                            coverUrl: ep.coverUrl,
                            airDate: ep.airDate,
                            preferIncoming: true,
                          );
                          if (absNum > remoteEpisodeCount) {
                            remoteEpisodeCount = absNum;
                          }
                        }
                      }
                    }
                  }
                }
              }
            } catch (_) {}
          }
        }(),
      if (normSubjectId.isNotEmpty && normSource != 'tmdb')
        () async {
          if (normSource == 'bangumi') {
            try {
              final bgmEps = await SeriesScraper.fetchBangumiSubjectEpisodes(
                normSubjectId,
                maxEpisode: math.max(targetMaxNeeded, 200),
              ).timeout(const Duration(seconds: 11));
              for (final entry in bgmEps.entries) {
                upsertEpisode(
                  entry.key,
                  title: entry.value.title,
                  summary: entry.value.summary,
                  coverUrl: entry.value.coverUrl,
                  airDate: entry.value.airDate,
                  preferIncoming: !tmdbResolved,
                );
              }
              if (bgmEps.isNotEmpty) {
                final maxBgm = bgmEps.keys.reduce(math.max);
                if (maxBgm > remoteEpisodeCount) remoteEpisodeCount = maxBgm;
              }
            } catch (_) {}
          } else if (normSource == 'bilibili') {
            try {
              final biliEps = await SeriesScraper.fetchBilibiliSeasonEpisodes(
                normSubjectId,
              ).timeout(const Duration(seconds: 8));
              for (final entry in biliEps.entries) {
                upsertEpisode(
                  entry.key,
                  title: entry.value.title,
                  summary: entry.value.summary,
                  coverUrl: entry.value.coverUrl,
                  airDate: entry.value.airDate,
                  preferIncoming: !tmdbResolved,
                );
              }
              if (biliEps.isNotEmpty) {
                final maxBili = biliEps.keys.reduce(math.max);
                if (maxBili > remoteEpisodeCount) remoteEpisodeCount = maxBili;
              }
            } catch (_) {}
          } else if (normSource == 'douban') {
            try {
              final dbInfo = await SeriesScraper.fetchDoubanTvOverview(
                normSubjectId,
              ).timeout(const Duration(seconds: 8));
              if (dbInfo != null) {
                if (dbInfo.title.isNotEmpty && resolvedSeriesTitle.isEmpty) {
                  resolvedSeriesTitle = dbInfo.title;
                }
                if (dbInfo.episodeCount > remoteEpisodeCount) {
                  remoteEpisodeCount = dbInfo.episodeCount;
                }
              }
            } catch (_) {}
          }
        }(),
    ]);

    // 3. Authoritative Chinese text/cover enrichment (360 Baike tvplot +
    // Bilibili PGC + paginated Bangumi) when TMDB is unconfigured or leaves
    // Chinese episode titles/summaries blank. NEVER uses Bing image search, and
    // NEVER runs unseasoned Season-1 Baike/Bangumi fallback over Season 2+!
    final isSpecificLaterSeason =
        requestedSeason != null && requestedSeason > 1 && tmdbResolved;
    final needsTextEnrichment = normTitle.isNotEmpty &&
        !isSpecificLaterSeason &&
        (merged.isEmpty ||
            merged.values.any(
              (v) => v.title.isEmpty || v.summary.isEmpty,
            ) ||
            (maxEpisodeNumber > 0 && !merged.containsKey(maxEpisodeNumber)));
    if (needsTextEnrichment) {
      try {
        final fallbackMeta = await PosterLoader.fetchSeriesEpisodeMetadata(
          normTitle,
          year: normYear,
        ).timeout(const Duration(seconds: 7));
        for (final entry in fallbackMeta.entries) {
          upsertEpisode(
            entry.key,
            title: entry.value.title,
            summary: entry.value.summary,
            coverUrl: entry.value.coverUrl,
            preferIncoming: false,
          );
        }
      } catch (_) {}
    }

    final maxMergedKey =
        merged.isEmpty ? 0 : merged.keys.reduce(math.max);
    final effectiveMax = math
        .max(
          math.max(remoteEpisodeCount, maxMergedKey),
          targetMaxNeeded,
        )
        .clamp(0, 600);

    final numbers = <int>{...merged.keys};
    if (includeEmptySlots && effectiveMax > 0) {
      for (var i = 1; i <= effectiveMax; i++) {
        numbers.add(i);
      }
    }
    final sortedNums = numbers.toList()..sort();

    if (seasons.isEmpty) {
      seasons = <Map<String, dynamic>>[
        <String, dynamic>{
          'seasonNumber': selectedSeason,
          'name': '第 $selectedSeason 季',
          'episodeCount': sortedNums.length,
        },
      ];
    }

    return <String, dynamic>{
      'source': resolvedSource.isNotEmpty ? resolvedSource : 'douban',
      'subjectId': resolvedSubjectId,
      'seriesTitle': resolvedSeriesTitle,
      'selectedSeason': selectedSeason,
      'seasons': seasons,
      'episodes': [
        for (final num in sortedNums)
          <String, dynamic>{
            'episodeNumber': num,
            'title': merged[num]?.title ?? '',
            'summary': merged[num]?.summary ?? '',
            'coverUrl': merged[num]?.coverUrl ?? '',
            'airDate': merged[num]?.airDate ?? '',
          },
      ],
      'stills': const <String>[],
    };
  }

  Future<Map<String, dynamic>> _rpcFetchEpisodeMetadata(
    Map<String, dynamic> args,
  ) async {
    final title = _str(args, 'title').trim();
    final year = _str(args, 'year').trim();
    final source = _str(args, 'source').trim();
    final subjectId = _str(args, 'subjectId').trim();
    final seasonNumber =
        _optInt(args, 'seasonNumber') ?? _extractSeasonHintFromTitle(title);
    final episodeCount = _int(args, 'episodeCount', 0).clamp(0, 600);
    final maxEpisodeNumber = _int(args, 'maxEpisodeNumber', 0).clamp(0, 600);
    if (title.isEmpty && subjectId.isEmpty) {
      return const <String, dynamic>{
        'episodes': <Map<String, dynamic>>[],
        'stills': <String>[],
      };
    }

    final catalog = await _resolveAuthoritativeEpisodeCatalog(
      source: source,
      subjectId: subjectId,
      title: title,
      year: year,
      requestedSeason: seasonNumber,
      hintEpisodeCount: episodeCount,
      maxEpisodeNumber: maxEpisodeNumber,
      includeEmptySlots: false,
    );
    return <String, dynamic>{
      'source': catalog['source'] ?? '',
      'episodes': catalog['episodes'] ?? const <Map<String, dynamic>>[],
      'stills': const <String>[],
    };
  }

  Future<Map<String, dynamic>> _rpcSearchScrapeCandidates(
    Map<String, dynamic> args,
  ) async {
    final keyword = _str(args, 'keyword').trim();
    final filter = _str(args, 'filter', 'all').trim();
    final candidates = await SeriesScraper.searchCandidates(
      keyword,
      filter: filter.isEmpty ? 'all' : filter,
    );
    return <String, dynamic>{
      'candidates': [
        for (final c in candidates)
          <String, dynamic>{
            'id': '${c.source}:${c.subjectId}',
            'source': c.source,
            'subjectId': c.subjectId,
            'title': c.title,
            'year': c.year,
            'isTv': c.isTv,
            'episodeCount': c.episodeCount ?? 0,
            'mediaType': c.mediaBadge.isNotEmpty
                ? c.mediaBadge
                : (c.isTv ? '剧集' : '电影'),
            'poster': c.posterUrl,
            'subtitle': c.subtitle,
          },
      ],
    };
  }

  /// Fetches seasons and visual episode metadata for a candidate work so users
  /// can perform Feiniu-style per-episode manual search & binding.
  Future<Map<String, dynamic>> _rpcFetchCandidateEpisodes(
    Map<String, dynamic> args,
  ) async {
    final source = _str(args, 'source').trim().toLowerCase();
    final subjectId = _str(args, 'subjectId').trim();
    final title = _str(args, 'title').trim();
    final year = _str(args, 'year').trim();
    final requestedSeason = _optInt(args, 'seasonNumber');
    final hintEpisodeCount = _int(args, 'episodeCount', 0).clamp(0, 600);
    final maxEpisodeNumber = _int(args, 'maxEpisodeNumber', 0).clamp(0, 600);

    return _resolveAuthoritativeEpisodeCatalog(
      source: source,
      subjectId: subjectId,
      title: title,
      year: year,
      requestedSeason: requestedSeason,
      hintEpisodeCount: hintEpisodeCount,
      maxEpisodeNumber: maxEpisodeNumber,
      includeEmptySlots: true,
    );
  }

  /// Persists or clears a Feiniu-style per-episode manual calibration (with
  /// optional sequential cascade for following uncalibrated files).
  Future<Map<String, dynamic>> _rpcSaveEpisodeCalibration(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final stableKey = _str(args, 'stableKey').trim();
    final rawName = _str(args, 'rawName').trim();
    final clear = _bool(args, 'clear', false);
    if (siteKey.isEmpty || videoId.isEmpty || (stableKey.isEmpty && rawName.isEmpty)) {
      throw const _RpcException('invalid_args', '缺少单集校准标识');
    }

    final isPrivate = _isSitePrivate(siteKey);
    final existing = storage.getSeriesScrapeOverride(
          siteKey,
          videoId,
          isPrivate: isPrivate,
        ) ??
        const SeriesScrapeOverride();
    final nextCalibs = Map<String, EpisodeManualCalibration>.from(
      existing.episodeCalibrations,
    );
    final nextLegacy = Map<String, int>.from(existing.episodeNumberOverrides);
    final nowMs = DateTime.now().millisecondsSinceEpoch;

    void applyOne({
      required String key,
      required String name,
      required bool shouldClear,
      Map<String, dynamic>? payload,
    }) {
      if (shouldClear || payload == null) {
        if (key.isNotEmpty) nextCalibs.remove(key);
        if (name.isNotEmpty) nextLegacy.remove(name);
        return;
      }
      final prev = key.isNotEmpty ? nextCalibs[key] : null;
      final isSpecial = _bool(payload, 'isSpecial', false);
      final season = _optInt(payload, 'seasonNumber');
      final episode = _optInt(payload, 'episodeNumber');
      final workTitle = _str(payload, 'workTitle').trim();
      final workSource = _str(payload, 'workSource').trim();
      final workSubjectId = _str(payload, 'workSubjectId').trim();
      final epTitle = _str(payload, 'episodeTitle').trim();
      final epSummary = _str(payload, 'episodeSummary').trim();
      final epCover = _str(payload, 'episodeCoverUrl').trim();

      final calib = EpisodeManualCalibration(
        seasonNumber: (!isSpecial && season != null && season > 0) ? season : null,
        episodeNumber: (!isSpecial && episode != null && episode > 0) ? episode : null,
        isSpecial: isSpecial,
        workTitle: workTitle,
        workSource: workSource,
        workSubjectId: workSubjectId,
        episodeTitle: epTitle,
        episodeSummary: epSummary,
        episodeCoverUrl: epCover,
        danmuBoundEpisodeId: prev?.danmuBoundEpisodeId ?? '',
        danmuSourceOrigin: prev?.danmuSourceOrigin ?? '',
        danmuAnimeId: prev?.danmuAnimeId ?? '',
        danmuAnimeTitle: prev?.danmuAnimeTitle ?? '',
        danmuEpisodeTitle: prev?.danmuEpisodeTitle ?? '',
        updatedAtMs: nowMs,
      );
      if (calib.isEmpty) {
        if (key.isNotEmpty) nextCalibs.remove(key);
        if (name.isNotEmpty) nextLegacy.remove(name);
      } else {
        final effectiveKey = key.isNotEmpty ? key : name;
        nextCalibs[effectiveKey] = calib;
        if (!isSpecial &&
            calib.seasonNumber == null &&
            calib.episodeNumber != null &&
            calib.episodeNumber! > 0 &&
            name.isNotEmpty) {
          nextLegacy[name] = calib.episodeNumber!;
        } else if (name.isNotEmpty) {
          nextLegacy.remove(name);
        }
      }
    }

    final rawCalib = args['calibration'];
    applyOne(
      key: stableKey,
      name: rawName,
      shouldClear: clear,
      payload: rawCalib is Map ? _normalizeMap(rawCalib) : null,
    );

    final rawCascade = args['cascadeItems'];
    if (!clear && rawCascade is List) {
      for (final item in rawCascade.whereType<Map>()) {
        final map = _normalizeMap(item);
        final cKey = _str(map, 'stableKey').trim();
        final cName = _str(map, 'rawName').trim();
        if (cKey.isEmpty && cName.isEmpty) continue;
        applyOne(
          key: cKey,
          name: cName,
          shouldClear: false,
          payload: map,
        );
      }
    }

    final updated = existing.copyWith(
      episodeCalibrations: nextCalibs,
      episodeNumberOverrides: nextLegacy,
      updatedAtMs: nowMs,
    );
    await storage.saveSeriesScrapeOverride(
      siteKey,
      videoId,
      updated,
      isPrivate: isPrivate,
    );
    return <String, dynamic>{
      'success': true,
      'override': _serializeScrapeOverride(updated),
    };
  }

  Future<Map<String, dynamic>> _rpcSaveScrapeOverride(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final raw = args['override'];
    if (siteKey.isEmpty || videoId.isEmpty || raw is! Map) {
      throw const _RpcException('invalid_args', '缺少刮削校准参数');
    }
    final ovMap = _normalizeMap(raw);
    final isPrivate = _isSitePrivate(siteKey);
    final existing = storage.getSeriesScrapeOverride(
      siteKey,
      videoId,
      isPrivate: isPrivate,
    );

    final String title;
    if (ovMap.containsKey('title')) {
      title = ovMap['title']?.toString().trim() ?? '';
    } else if (ovMap.containsKey('matchedTitle')) {
      title = ovMap['matchedTitle']?.toString().trim() ?? '';
    } else {
      title = existing?.matchedTitle ?? '';
    }
    final rawSeason = ovMap['seasonNumber'];
    final seasonNumber = _optInt(ovMap, 'seasonNumber');
    final episodeOffset =
        _int(ovMap, 'episodeOffset', existing?.episodeOffset ?? 0);
    final hideSpecials =
        _bool(ovMap, 'hideSpecials', existing?.hideSpecials ?? false);
    final danmuAnimeId = ovMap.containsKey('danmuAnimeId')
        ? (ovMap['danmuAnimeId']?.toString().trim() ?? '')
        : (existing?.danmuAnimeId ?? '');
    final String danmuAnimeTitle;
    if (ovMap.containsKey('danmuAnimeTitle')) {
      danmuAnimeTitle = ovMap['danmuAnimeTitle']?.toString().trim() ?? '';
    } else if (ovMap.containsKey('danmuTitleOverride')) {
      danmuAnimeTitle = ovMap['danmuTitleOverride']?.toString().trim() ?? '';
    } else {
      danmuAnimeTitle = existing?.danmuTitleOverride ?? '';
    }

    final calibrations = Map<String, EpisodeManualCalibration>.from(
      existing?.episodeCalibrations ?? const {},
    );
    if (ovMap.containsKey('seasonNumber')) {
      if (rawSeason == null ||
          rawSeason == 0 ||
          seasonNumber == null ||
          seasonNumber <= 0) {
        calibrations.remove(_seriesSeasonCalibrationKey);
      } else {
        calibrations[_seriesSeasonCalibrationKey] = EpisodeManualCalibration(
          seasonNumber: seasonNumber,
          updatedAtMs: DateTime.now().millisecondsSinceEpoch,
        );
      }
    }

    final source = ovMap.containsKey('source')
        ? (ovMap['source']?.toString().trim() ?? '')
        : (existing?.source ?? '');
    final subjectId = ovMap.containsKey('subjectId')
        ? (ovMap['subjectId']?.toString().trim() ?? '')
        : (existing?.subjectId ?? '');

    final next = (existing ?? const SeriesScrapeOverride()).copyWith(
      matchedTitle: title,
      source: source,
      subjectId: subjectId,
      episodeOffset: episodeOffset,
      hideSpecials: hideSpecials,
      danmuAnimeId: danmuAnimeId,
      danmuTitleOverride: danmuAnimeTitle,
      episodeCalibrations: calibrations,
      updatedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    await storage.saveSeriesScrapeOverride(
      siteKey,
      videoId,
      next,
      isPrivate: isPrivate,
    );
    return <String, dynamic>{
      'success': true,
      'override': _serializeScrapeOverride(next),
    };
  }

  Future<Map<String, dynamic>> _rpcClearScrapeOverride(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    if (siteKey.isEmpty || videoId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少片源或影片标识');
    }
    await storage.clearSeriesScrapeOverride(
      siteKey,
      videoId,
      isPrivate: _isSitePrivate(siteKey),
    );
    return const <String, dynamic>{'success': true};
  }

  Future<Map<String, dynamic>> _rpcLoadSourceChallenge(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final site = _findSiteByKey(siteKey);
    if (site == null) {
      throw _RpcException('not_found', '找不到片源：$siteKey');
    }
    final challenge = await client.loadSourceChallenge(site);
    return <String, dynamic>{
      'id': challenge.id,
      'mime': challenge.mime,
      'imageBase64': base64Encode(challenge.bytes),
    };
  }

  Future<Map<String, dynamic>> _rpcSubmitSourceChallenge(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final challengeId = _str(args, 'challengeId').trim();
    final code = _str(args, 'code').trim();
    final site = _findSiteByKey(siteKey);
    if (site == null) {
      throw _RpcException('not_found', '找不到片源：$siteKey');
    }
    final verified = await client.submitSourceChallenge(site, challengeId, code);
    return <String, dynamic>{'verified': verified};
  }

  // ---------------------------------------------------------------------------
  // 5. Live TV
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcFetchLiveGroups(
    Map<String, dynamic> args,
  ) async {
    final requestedId = _str(args, 'sourceId').trim();
    final forceRefresh = _bool(args, 'forceRefresh', false);
    final resolved = _findLiveSource(requestedId);
    if (resolved == null) {
      return const <String, dynamic>{
        'groups': <Map<String, dynamic>>[],
        'sourceId': '',
      };
    }

    final liveSource = resolved.source;
    final standalone = storage.findStandaloneLiveSourceForLive(liveSource);
    final logoTemplate = standalone?.logoTemplate ?? '';
    final autoCategorize =
        standalone?.autoCategorize ?? storage.liveAutoCategorize;

    List<LiveGroup>? groups;
    if (!forceRefresh) {
      groups = storage.loadLiveSnapshot(liveSource);
    }
    if (groups == null || groups.isEmpty) {
      var fetched = await client.fetchLiveGroups(liveSource);
      if (autoCategorize || storage.liveAutoCategorize) {
        fetched = LiveChannelOrganizer.organize(
          fetched,
          autoCategorize: true,
          logoTemplate: logoTemplate,
        );
      }
      groups = fetched;
      await storage.saveLiveSnapshot(liveSource, groups);
    }

    final visibleGroups = _filterLiveGroupsForDisplay(groups);
    return <String, dynamic>{
      'groups': visibleGroups.map(_serializeLiveGroup).toList(),
      'sourceId': resolved.id,
    };
  }

  List<LiveGroup> _filterLiveGroupsForDisplay(List<LiveGroup> groups) {
    if (!storage.liveHideUnreachable) return groups;
    final out = <LiveGroup>[];
    for (final g in groups) {
      if (g.name == LiveChannelOrganizer.failedGroupName) continue;
      final kept = g.channels
          .where((c) => c.health != LiveStreamHealth.unreachable)
          .toList(growable: false);
      if (kept.isNotEmpty) {
        out.add(LiveGroup(name: g.name, channels: kept));
      }
    }
    return out;
  }

  Future<Map<String, dynamic>> _rpcImportStandaloneLive(
    Map<String, dynamic> args,
  ) async {
    final name = _str(args, 'name').trim();
    final url = _str(args, 'url').trim();
    final inlineContent = _str(args, 'inlineContent');
    final userAgent = _str(args, 'userAgent').trim();
    final logoTemplate = _str(args, 'logoTemplate').trim();
    final autoCategorize =
        _bool(args, 'autoCategorize', storage.liveAutoCategorize);

    if (url.isEmpty && inlineContent.trim().isEmpty) {
      throw const _RpcException('invalid_args', '请填写直播源地址或粘贴 M3U/TXT 列表内容');
    }

    await storage.upsertStandaloneLiveSource(
      StandaloneLiveSource(
        id: '',
        name: name.isEmpty ? '自建直播源' : name,
        url: url,
        inlineContent: inlineContent,
        userAgent: userAgent,
        logoTemplate: logoTemplate,
        autoCategorize: autoCategorize,
      ),
    );
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcDeleteStandaloneLive(
    Map<String, dynamic> args,
  ) async {
    var id = _str(args, 'id').trim();
    if (id.startsWith('standalone_live:')) {
      id = id.substring('standalone_live:'.length);
    } else if (id.startsWith('standalone:')) {
      id = id.substring('standalone:'.length);
    }
    if (id.isEmpty) {
      throw const _RpcException('invalid_args', '直播源 ID 不能为空');
    }
    await storage.deleteStandaloneLiveSource(id);
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcProbeLiveChannels(
    Map<String, dynamic> args,
  ) async {
    final probeId = _str(args, 'probeId').trim();
    final sourceId = _str(args, 'sourceId').trim();
    if (probeId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少 probeId');
    }

    final resolved = _findLiveSource(sourceId);
    if (resolved == null) {
      throw const _RpcException('not_found', '找不到直播源');
    }

    final prev = _activeLiveProbes.remove(probeId);
    if (prev != null && !prev.isCompleted) prev.complete();

    final cancel = Completer<void>();
    _activeLiveProbes[probeId] = cancel;

    final liveSource = resolved.source;
    final standalone = storage.findStandaloneLiveSourceForLive(liveSource);
    final logoTemplate = standalone?.logoTemplate ?? '';
    final autoCategorize =
        standalone?.autoCategorize ?? storage.liveAutoCategorize;

    var groups = storage.loadLiveSnapshot(liveSource);
    if (groups == null || groups.isEmpty) {
      groups = await client.fetchLiveGroups(liveSource);
    }

    unawaited(_runLiveProbe(
      probeId: probeId,
      liveSource: liveSource,
      groups: groups,
      autoCategorize: autoCategorize,
      logoTemplate: logoTemplate,
      cancel: cancel,
    ));

    return <String, dynamic>{
      'probeId': probeId,
      'started': true,
    };
  }

  Future<void> _runLiveProbe({
    required String probeId,
    required LiveSource liveSource,
    required List<LiveGroup> groups,
    required bool autoCategorize,
    required String logoTemplate,
    required Completer<void> cancel,
  }) async {
    try {
      final probed = await LiveStreamProber.probeAndOrganize(
        groups,
        autoCategorize: autoCategorize,
        logoTemplate: logoTemplate,
        cancellation: cancel,
        probeStream: _liveProbeStreamFn,
        onProgress: (progress) {
          if (_disposed || cancel.isCompleted) return;
          emitEvent('liveProbeProgress', <String, dynamic>{
            'probeId': probeId,
            'completed': progress.completedChannels,
            'total': progress.totalChannels,
            'reachable': progress.reachableChannels,
            'unreachable': progress.unreachableChannels,
          });
        },
      );
      if (!_disposed && !cancel.isCompleted) {
        await storage.saveLiveSnapshot(liveSource, probed);
        final display = _filterLiveGroupsForDisplay(probed);
        emitEvent('liveProbeDone', <String, dynamic>{
          'probeId': probeId,
          'groups': display.map(_serializeLiveGroup).toList(),
        });
      }
    } catch (e) {
      AppLog.instance.logError(
        'probeLiveChannels failed: $e',
        source: 'MacosHeadlessCoreBridge',
      );
      if (!_disposed && !cancel.isCompleted) {
        emitEvent('liveProbeDone', <String, dynamic>{
          'probeId': probeId,
          'groups': _filterLiveGroupsForDisplay(groups)
              .map(_serializeLiveGroup)
              .toList(),
          'error': CmsClient.cleanErrorMessage(e),
        });
      }
    } finally {
      if (identical(_activeLiveProbes[probeId], cancel)) {
        _activeLiveProbes.remove(probeId);
      }
    }
  }

  Future<Map<String, dynamic>> _rpcCancelLiveProbe(
    Map<String, dynamic> args,
  ) async {
    final probeId = _str(args, 'probeId').trim();
    if (probeId.isNotEmpty) {
      final cancel = _activeLiveProbes.remove(probeId);
      if (cancel != null && !cancel.isCompleted) {
        cancel.complete();
      }
    }
    return const <String, dynamic>{'success': true};
  }

  // ---------------------------------------------------------------------------
  // 6. Playback Resolution, Leases, Progress, Skip & Anime4K
  // ---------------------------------------------------------------------------

  String _prebufferCacheKey(String siteKey, String rawEpisodeUrl) =>
      '${siteKey.trim()}|${rawEpisodeUrl.trim()}';

  void _storePrebufferedEpisode(
    String siteKey,
    String rawEpisodeUrl,
    CmsEpisode resolved,
  ) {
    final url = rawEpisodeUrl.trim();
    if (url.isEmpty) return;
    if (resolved.playbackSession['cloudMediaLease'] is CloudMediaLease) {
      return;
    }
    final now = DateTime.now();
    _prebufferedEpisodeCache.removeWhere(
      (_, v) => v.isExpired(now, ttl: _prebufferedEpisodeTtl),
    );
    while (_prebufferedEpisodeCache.length >= 16) {
      _prebufferedEpisodeCache.remove(_prebufferedEpisodeCache.keys.first);
    }
    _prebufferedEpisodeCache[_prebufferCacheKey(siteKey, url)] =
        _CachedPrebufferedEpisode(episode: resolved, cachedAt: now);
  }

  CmsEpisode? _takePrebufferedEpisode(String siteKey, String rawEpisodeUrl) {
    final url = rawEpisodeUrl.trim();
    if (url.isEmpty) return null;
    final now = DateTime.now();
    _prebufferedEpisodeCache.removeWhere(
      (_, v) => v.isExpired(now, ttl: _prebufferedEpisodeTtl),
    );
    final entry =
        _prebufferedEpisodeCache.remove(_prebufferCacheKey(siteKey, url));
    if (entry == null || entry.isExpired(now, ttl: _prebufferedEpisodeTtl)) {
      return null;
    }
    return entry.episode;
  }

  static final RegExp _directFastMediaPathPattern = RegExp(
    r'\.(?:m3u8|mp4|flv|mkv|ts|webm|mov|m4v|mpd)$',
    caseSensitive: false,
  );

  /// Returns true when [rawUrl] is an explicit direct playable HTTP/RTSP/RTMP
  /// media stream that does not require spider `playerContent` or sniffing.
  static bool isDirectFastMediaUrl(String rawUrl) {
    final trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return false;
    final uri = Uri.tryParse(trimmed);
    if (uri == null) return false;
    final scheme = uri.scheme.toLowerCase();
    if (scheme != 'http' &&
        scheme != 'https' &&
        scheme != 'rtsp' &&
        scheme != 'rtmp') {
      return false;
    }
    if (BlurayIsoProxy.isIsoTarget(trimmed)) return false;
    if (ResilientHttpClient.cloudProviderForShare(trimmed) != null) {
      return false;
    }
    final path = uri.path.trim().toLowerCase();
    if (_directFastMediaPathPattern.hasMatch(path)) {
      return true;
    }
    if (!path.endsWith('.html') &&
        !path.endsWith('.htm') &&
        !path.contains('/share/')) {
      for (final value in uri.queryParameters.values) {
        final vPath = value.trim().toLowerCase().split('?').first;
        if (_directFastMediaPathPattern.hasMatch(vPath)) {
          return true;
        }
      }
    }
    return false;
  }

  static bool _canFastPathDirectEpisode(CmsSite? site, CmsEpisode episode) {
    if (episode.isLocalFile || episode.needsSourceResolution) return false;
    if (episode.cloudProvider != null) return false;
    if (!isDirectFastMediaUrl(episode.url)) return false;
    if (site != null) {
      if (site.isEmby ||
          site.isCatPaw ||
          site.isDrpySource ||
          site.isPythonSource ||
          site.isJavaScriptSource ||
          site.isRemoteScriptSource ||
          site.usesAdapterPack ||
          site.usesSpiderGateway ||
          CspBridge.canHandleSite(site) ||
          CspBridge.isNetdiskSite(site) ||
          CspBridge.usesWoggNetdiskAdapter(site)) {
        return false;
      }
    }
    return true;
  }

  static CmsEpisode _buildFastDirectEpisode(CmsSite? site, CmsEpisode episode) {
    final mergedHeaders = <String, String>{};
    if (site != null && site.headers.isNotEmpty) {
      mergedHeaders.addAll(site.headers);
    }
    if (episode.headers.isNotEmpty) {
      mergedHeaders.addAll(episode.headers);
    }
    return CmsEpisode(
      name: episode.name,
      url: episode.url.trim(),
      headers: mergedHeaders,
      externalAudioUrl: episode.externalAudioUrl,
      sourceSeasonNumber: episode.sourceSeasonNumber,
      sourceEpisodeNumber: episode.sourceEpisodeNumber,
      sourceItemId: episode.sourceItemId,
      originalFileName: episode.originalFileName,
      directoryPath: episode.directoryPath,
    );
  }

  Future<Map<String, dynamic>> _rpcResolvePlayback(
    Map<String, dynamic> args,
  ) async {
    final sessionId = _str(args, 'sessionId').trim();
    if (sessionId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少 sessionId');
    }
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final title = _str(args, 'title').trim();
    final lineName = _str(args, 'lineName').trim();
    final episodeIndex = _int(args, 'episodeIndex', 0);
    final isLive = _bool(args, 'isLive', false);
    final ignoreResume = _bool(args, 'ignoreResume', false);
    final rawEpisode = args['episode'];
    if (rawEpisode is! Map) {
      throw const _RpcException('invalid_args', '缺少剧集信息 episode');
    }
    final episode = _parseEpisode(_normalizeMap(rawEpisode));

    // Mark this session as the sole active session for this video BEFORE any
    // await so stale ticks from a previous episode can never overwrite history
    // under the new episodeIndex while resolving.
    _releasedPlaybackSessions.remove(sessionId);
    if (!isLive && siteKey.isNotEmpty && videoId.isNotEmpty) {
      _latestPlaybackSessionByVideo['$siteKey\n$videoId'] = sessionId;
    }

    // Release any previous lease/Emby session owned by this sessionId first.
    await _releaseSession(sessionId, markReleased: false);

    final resolutionCancel = Completer<void>();
    _inFlightResolutions[sessionId] = resolutionCancel;
    bool isCancelled() =>
        _disposed ||
        resolutionCancel.isCompleted ||
        !identical(_inFlightResolutions[sessionId], resolutionCancel);

    final bundle = _PlaybackLeaseBundle();
    EmbyPlaybackSession? embySession;
    try {
      final config = storage.loadSavedConfig();
      final parses = config?.parses ?? const <CmsParse>[];
      final rules = storage.getSavedSniffRules();
      final ads = storage.getSavedAdRules();

      CmsSite? site = _findSiteByKey(siteKey);
      var resolvedSiteKey = site?.key ?? siteKey;
      var isOffline = episode.isLocalFile;
      var isNetdisk = episode.cloudProvider != null;
      var usedDirectFastPath = false;

      CmsEpisode resolved;
      if (siteKey == '__quark_owned__' ||
          episode.url.startsWith('mmquark://owned/') ||
          episode.url.startsWith('mmquark://owned?')) {
        isNetdisk = true;
        resolved = await client.runSourceOperation(
          () async {
            final ep =
                await _resolveQuarkOwnedEpisode(episode, fallbackFid: videoId);
            if (isCancelled()) {
              final lateLease = ep.playbackSession['cloudMediaLease'];
              if (lateLease is CloudMediaLease) {
                await lateLease.close().catchError((_) {});
              }
            }
            return ep;
          },
          cancellation: resolutionCancel,
        );
      } else if (isOffline) {
        resolved = episode;
      } else if (isLive) {
        final liveSite = site ??
            CmsSite(
              key: siteKey.isEmpty ? 'live' : siteKey,
              name: title.isEmpty ? '直播' : title,
              type: 1,
              api: episode.url,
              headers: episode.headers,
            );
        resolved = client.resolveLiveEpisodeForPlayback(liveSite, episode);
      } else {
        final effectiveSite = site ??
            CmsSite(
              key: siteKey.isEmpty ? 'direct' : siteKey,
              name: siteKey.isEmpty ? '直连' : siteKey,
              type: 1,
              api: episode.url,
              headers: episode.headers,
            );
        final cachedPrebuffer =
            _takePrebufferedEpisode(effectiveSite.key, episode.url) ??
                (siteKey != effectiveSite.key
                    ? _takePrebufferedEpisode(siteKey, episode.url)
                    : null);
        if (cachedPrebuffer != null) {
          resolved = cachedPrebuffer;
        } else if (_canFastPathDirectEpisode(site, episode)) {
          // Fast-path direct playable HTTP media streams (.m3u8/.mp4/.flv/.mkv/.ts)
          // without spider playerContent, sniffing, or serial HEAD/probe roundtrips.
          usedDirectFastPath = true;
          resolved = _buildFastDirectEpisode(site, episode);
        } else {
          resolved = await client.runSourceOperation(
            () async {
              final ep = await client.resolveEpisodeForPlayback(
                effectiveSite,
                episode,
                parses: parses,
                rules: rules,
                ads: ads,
              );
              if (isCancelled()) {
                final lateLease = ep.playbackSession['cloudMediaLease'];
                if (lateLease is CloudMediaLease) {
                  await lateLease.close().catchError((_) {});
                }
              }
              return ep;
            },
            cancellation: resolutionCancel,
          );
        }
      }

      if (resolved.variants.length > 1 &&
          storage.preferredQuality == '4k_netdisk') {
        resolved = _pickPreferredVariant(resolved);
      }

      final cloudLease = resolved.playbackSession['cloudMediaLease'];
      if (cloudLease is CloudMediaLease) {
        bundle.cloudLease = cloudLease;
        isNetdisk = true;
      }

      if (isCancelled()) {
        throw const _RpcException('cancelled', '播放会话已取消');
      }

      if (site != null && site.isEmby && resolved.playbackSession.isNotEmpty) {
        try {
          embySession = (await EmbyLibrary.open(site)).track(resolved);
        } catch (_) {}
      }

      if (isCancelled()) {
        throw const _RpcException('cancelled', '播放会话已取消');
      }

      final rawPlayUrl = resolved.url.trim();
      final headers = Map<String, String>.from(resolved.headers);
      if (!headers.keys.any((k) => k.toLowerCase() == 'user-agent')) {
        headers['User-Agent'] =
            isLive ? LiveStreamProber.defaultLiveUserAgent : _defaultVodUserAgent;
      }

      var chapters = const <BlurayChapter>[];
      final parsedUri = Uri.tryParse(rawPlayUrl);

      if (isOffline && OfflineHlsLease.isLocalM3u8(rawPlayUrl)) {
        bundle.offlineHlsLease = await OfflineHlsLease.open(rawPlayUrl);
      } else if (!isLive &&
          bundle.cloudLease == null &&
          BlurayIsoProxy.isIsoTarget(rawPlayUrl)) {
        bundle.blurayLease = await BlurayIsoProxy.open(
          target: rawPlayUrl,
          headers: headers,
          isCancelled: () => bundle.cancelled || isCancelled(),
        );
        chapters = bundle.blurayLease!.chapters;
      } else if (bundle.cloudLease == null &&
          !isOffline &&
          parsedUri != null &&
          LocalMediaLease.shouldProxy(parsedUri)) {
        final hasNonDefaultHeaders = headers.entries.any(
          (e) => e.key.toLowerCase() != 'user-agent',
        );
        final hasCookieHeader = headers.keys.any(
          (k) => k.toLowerCase() == 'cookie',
        );
        final isM3u8 = parsedUri.path.toLowerCase().endsWith('.m3u8');
        final cacheLimitMb = storage.diskCacheMaxMb;
        final needsHlsAdStrip = !isLive && isM3u8 && storage.hlsAdStripEnabled;
        final needsDiskCache = !isLive && !isM3u8 && cacheLimitMb > 0;
        final needsCompanionAudio = resolved.externalAudioUrl.trim().isNotEmpty;
        final canDirectPassthrough = usedDirectFastPath &&
            !hasCookieHeader &&
            !needsHlsAdStrip &&
            !needsDiskCache &&
            !needsCompanionAudio;
        final shouldOpenLocalProxy =
            (!isLive || hasNonDefaultHeaders) && !canDirectPassthrough;
        if (shouldOpenLocalProxy) {
          if (DiskBlockCache.instance.maxBytes !=
              (cacheLimitMb <= 0 ? 0 : cacheLimitMb * 1024 * 1024)) {
            await DiskBlockCache.instance.setCapacityMb(cacheLimitMb);
          }
          final effectiveAdHosts =
              ads.isNotEmpty ? ads : storage.cachedAdDomains;
          bundle.localLease = await LocalMediaLease.open(
            target: parsedUri,
            headers: headers,
            isLive: isLive,
            removeHlsAds: needsHlsAdStrip,
            adHosts: effectiveAdHosts,
            enableDiskCache: needsDiskCache,
            isCancelled: () => bundle.cancelled || isCancelled(),
          );
        }
      }

      if (isCancelled()) {
        throw const _RpcException('cancelled', '播放会话已取消');
      }

      var audioFileUrl = resolved.externalAudioUrl.trim();
      if (bundle.localLease != null && audioFileUrl.isNotEmpty) {
        final proxiedAudio =
            bundle.localLease!.tryRegisterCompanionMedia(audioFileUrl);
        if (proxiedAudio != null) {
          audioFileUrl = proxiedAudio.toString();
        }
      }

      final hasLocalGateway = bundle.offlineHlsLease != null ||
          bundle.blurayLease != null ||
          bundle.localLease != null;
      final effectivePlayUrl = bundle.offlineHlsLease?.url.toString() ??
          bundle.blurayLease?.url.toString() ??
          bundle.localLease?.url.toString() ??
          rawPlayUrl;
      final effectiveHeaders =
          hasLocalGateway ? const <String, String>{} : headers;

      _activeLeases[sessionId] = bundle;
      _activeSessionHistoryMeta[sessionId] = (
        episodeUrl: episode.url,
        episodeName: episode.name,
        episodeNumber: episode.sourceEpisodeNumber,
        seasonNumber: episode.sourceSeasonNumber,
      );
      if (embySession != null) {
        _activeEmbySessions[sessionId] = embySession;
      }

      final isSitePrivate =
          site?.isEffectivelyPrivate ?? _isSitePrivate(resolvedSiteKey);
      final videoSkipIntro = storage.getVideoSkipIntroSec(
        resolvedSiteKey,
        videoId,
        isPrivate: isSitePrivate,
      );
      final videoSkipOutro = storage.getVideoSkipOutroSec(
        resolvedSiteKey,
        videoId,
        isPrivate: isSitePrivate,
      );
      final skipIntroSec =
          videoSkipIntro > 0 ? videoSkipIntro : storage.skipIntroSec;
      final skipOutroSec =
          videoSkipOutro > 0 ? videoSkipOutro : storage.skipOutroSec;

      var resumePositionMs = 0;
      if (!isLive && !ignoreResume && videoId.isNotEmpty) {
        final ov = storage.getSeriesScrapeOverride(
          resolvedSiteKey,
          videoId,
          isPrivate: isSitePrivate,
        );
        var playTmdbKey = '';
        var playDoubanId = '';
        if (ov != null) {
          if (ov.source == 'tmdb' && ov.subjectId.trim().isNotEmpty) {
            final rawSub = ov.subjectId.trim().toLowerCase();
            playTmdbKey = rawSub.contains(':')
                ? WatchHistoryEntry.sanitizeTmdbKey(rawSub)
                : WatchHistoryEntry.sanitizeTmdbKey(
                    '${ov.isTv ? 'tv' : 'movie'}:$rawSub',
                  );
          } else if (ov.source == 'douban') {
            playDoubanId = WatchHistoryEntry.sanitizeDoubanId(ov.subjectId);
          }
        }
        final scopedPlayHistory = isSitePrivate
            ? storage
                .getWatchHistory(forPrivate: true)
                .where((h) => _isSitePrivate(h.site))
                .toList(growable: false)
            : storage.getWatchHistory(forPrivate: false);
        final epMatch = CrossSourceHistoryMerger.findBestBookmarkForEpisode(
          scopedPlayHistory,
          siteKey: resolvedSiteKey,
          videoId: videoId,
          title: title,
          lineName: lineName,
          episodeName: episode.name,
          episodeUrl: episode.url,
          episodeIndex: episodeIndex,
          episodeNumber: episode.sourceEpisodeNumber,
          seasonNumber: episode.sourceSeasonNumber,
          tmdbKey: playTmdbKey,
          doubanId: playDoubanId,
          year: ov?.matchedYear ?? '',
          mergeAcrossSources: storage.historyCrossSourceMerge,
        );
        if (epMatch != null) {
          resumePositionMs = epMatch.resumePositionMs;
        }
      }

      final specBadges = MediaBadges.fuseBadges(
        sources: <String?>[
          title,
          lineName,
          resolved.name,
          episode.name,
          episode.originalFileName,
          rawPlayUrl,
        ],
      ).map((b) => b.label).toList(growable: false);

      final canDirectFallback = !isOffline &&
          !isNetdisk &&
          hasLocalGateway &&
          rawPlayUrl.isNotEmpty &&
          rawPlayUrl != effectivePlayUrl;

      return <String, dynamic>{
        'sessionId': sessionId,
        'playUrl': effectivePlayUrl,
        'audioFileUrl': audioFileUrl,
        'headers': effectiveHeaders,
        'directPlayUrl': canDirectFallback ? rawPlayUrl : '',
        'directHeaders':
            canDirectFallback ? headers : const <String, String>{},
        'directAudioFileUrl':
            canDirectFallback ? resolved.externalAudioUrl.trim() : '',
        'isLive': isLive,
        'isNetdisk': isNetdisk,
        'isOffline': isOffline,
        'removedAdSegments': bundle.localLease?.removedHlsAdSegments ?? 0,
        'skipIntroSec': skipIntroSec,
        'skipOutroSec': skipOutroSec,
        'resumePositionMs': resumePositionMs,
        'chapters': [
          for (final ch in chapters)
            <String, dynamic>{
              'index': ch.index,
              'title': ch.title,
              'startSec': ch.position.inMilliseconds / 1000.0,
              'durationSec': (ch.duration?.inMilliseconds ?? 0) / 1000.0,
            },
        ],
        'specBadges': specBadges,
        'episodeTitle': (resolved.name.isNotEmpty &&
                !_isGenericEpisodeLabel(resolved.name))
            ? resolved.name
            : episode.name,
        'lineName': lineName,
        'resolvedSiteKey': resolvedSiteKey,
      };
    } catch (_) {
      await bundle.close();
      await embySession?.stop().catchError((_) {});
      rethrow;
    } finally {
      if (identical(_inFlightResolutions[sessionId], resolutionCancel)) {
        _inFlightResolutions.remove(sessionId);
      }
    }
  }

  Future<CmsEpisode> _resolveQuarkOwnedEpisode(
    CmsEpisode episode, {
    String fallbackFid = '',
  }) async {
    final quark = _quarkClient ??= QuarkDriveClient(
      accounts: storage.quarkAccounts,
    );
    var canonicalUrl = episode.url.trim();
    if (!canonicalUrl.startsWith('mmquark://owned?')) {
      String fid = fallbackFid.trim();
      if (canonicalUrl.startsWith('mmquark://owned/')) {
        fid = canonicalUrl.substring('mmquark://owned/'.length).trim();
      } else if (episode.sourceItemId.trim().isNotEmpty) {
        fid = episode.sourceItemId.trim();
      }
      if (fid.startsWith('mmquark://owned?')) {
        canonicalUrl = fid;
      } else {
        final session = await storage.quarkAccounts.requireSession();
        canonicalUrl = Uri(
          scheme: 'mmquark',
          host: 'owned',
          queryParameters: <String, String>{
            'account': session.accountId,
            'fid': fid,
          },
        ).toString();
      }
    }
    return quark.resolve(
      CmsEpisode(
        name: episode.name,
        url: canonicalUrl,
        headers: episode.headers,
        sourceItemId: episode.sourceItemId,
        originalFileName: episode.originalFileName,
      ),
    );
  }

  CmsEpisode _pickPreferredVariant(CmsEpisode base) {
    int rank(CmsEpisode ep) {
      final lower = '${ep.name} ${ep.url}'.toLowerCase();
      if (lower.contains('原画') || lower.contains('4k') || lower.contains('2160')) {
        return 100;
      }
      if (lower.contains('2k') || lower.contains('1440')) return 80;
      if (lower.contains('超清') || lower.contains('1080')) return 60;
      if (lower.contains('高清') || lower.contains('720')) return 40;
      return 20;
    }

    var best = base;
    var bestScore = rank(base);
    for (final v in base.variants) {
      final score = rank(v);
      if (score > bestScore) {
        best = v;
        bestScore = score;
      }
    }
    return best;
  }

  static bool _isGenericEpisodeLabel(String raw) {
    final lower = raw.trim().toLowerCase();
    if (lower.isEmpty) return true;
    return const <String>{
      '正片',
      '全集',
      '高清',
      '超清',
      '蓝光',
      '原画',
      '4k',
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
    }.contains(lower);
  }

  void _recordReleasedSession(String sessionId) {
    if (sessionId.isEmpty) return;
    _releasedPlaybackSessions.add(sessionId);
    while (_releasedPlaybackSessions.length > 64) {
      _releasedPlaybackSessions.remove(_releasedPlaybackSessions.first);
    }
  }

  Future<void> _releaseSession(
    String sessionId, {
    bool markReleased = true,
  }) async {
    if (markReleased) {
      _recordReleasedSession(sessionId);
    }
    _activeSessionHistoryMeta.remove(sessionId);
    final inFlight = _inFlightResolutions.remove(sessionId);
    if (inFlight != null && !inFlight.isCompleted) {
      inFlight.complete();
    }
    if (_activePrebufferCancel != null && !_activePrebufferCancel!.isCompleted) {
      _activePrebufferCancel!.complete();
    }
    _activePrebufferCancel = null;
    final lease = _activeLeases.remove(sessionId);
    if (lease != null) {
      await lease.close().catchError((_) {});
    }
    final emby = _activeEmbySessions.remove(sessionId);
    if (emby != null) {
      await emby.stop().catchError((_) {});
    }
  }

  Future<Map<String, dynamic>> _rpcReleasePlaybackLease(
    Map<String, dynamic> args,
  ) async {
    final sessionId = _str(args, 'sessionId').trim();
    if (sessionId.isNotEmpty) {
      await _releaseSession(sessionId);
    }
    return const <String, dynamic>{'success': true};
  }

  Future<Map<String, dynamic>> _rpcReportPlaybackProgress(
    Map<String, dynamic> args,
  ) async {
    final sessionId = _str(args, 'sessionId').trim();
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final title = _str(args, 'title').trim();
    final poster = _str(args, 'poster').trim();
    final lineName = _str(args, 'lineName').trim();
    final episodeNameArg = _str(args, 'episodeName').trim();
    final episodeUrlArg = _str(args, 'episodeUrl').trim();
    final episodeIndex = _int(args, 'episodeIndex', 0);
    final positionMs = _int(args, 'positionMs', 0);
    final durationMs = _int(args, 'durationMs', 0);
    final paused = _bool(args, 'paused', false);
    final finalReport = _bool(args, 'finalReport', false);
    final sessionMeta = _activeSessionHistoryMeta[sessionId];
    final effectiveEpisodeUrl = episodeUrlArg.isNotEmpty
        ? episodeUrlArg
        : (sessionMeta?.episodeUrl ?? '');
    var episodeName = episodeNameArg;
    if (WatchHistoryEntry.isGenericEpisodeLabel(episodeName)) {
      final sessionRawName = sessionMeta?.episodeName.trim() ?? '';
      if (sessionRawName.isNotEmpty &&
          !WatchHistoryEntry.isGenericEpisodeLabel(sessionRawName)) {
        episodeName = sessionRawName;
      } else if (sessionMeta?.episodeNumber != null &&
          sessionMeta!.episodeNumber! > 0) {
        final s = sessionMeta.seasonNumber;
        final e = sessionMeta.episodeNumber!;
        episodeName = (s != null && s > 0)
            ? 'S${s.toString().padLeft(2, '0')}E${e.toString().padLeft(2, '0')}'
            : '第$e集';
      }
    }

    // Drop stale/racing progress reports from sessions that were already
    // superseded or released (unless explicitly sent as the final synchronous
    // snapshot right before releasing an episode).
    if (!finalReport && sessionId.isNotEmpty) {
      if (_releasedPlaybackSessions.contains(sessionId)) {
        return const <String, dynamic>{'success': true, 'ignored': true};
      }
      if (siteKey.isNotEmpty && videoId.isNotEmpty) {
        final latest = _latestPlaybackSessionByVideo['$siteKey\n$videoId'];
        if (latest != null && latest.isNotEmpty && latest != sessionId) {
          return const <String, dynamic>{'success': true, 'ignored': true};
        }
      }
    }

    final emby = _activeEmbySessions[sessionId];
    if (emby != null) {
      unawaited(emby.update(positionMs, paused).catchError((_) {}));
    }

    final isSyntheticSite = siteKey == '__quark_owned__' ||
        siteKey == '__local_file__' ||
        siteKey == '__offline_download__' ||
        siteKey.startsWith('__');
    final isPrivateSite = _isSitePrivate(siteKey);
    if (siteKey.isNotEmpty &&
        videoId.isNotEmpty &&
        !isSyntheticSite &&
        (!isPrivateSite || _privateUnlocked)) {
      final driveKey =
          WatchHistoryEntry.detectDriveKeyFromUrl(effectiveEpisodeUrl).isNotEmpty
              ? WatchHistoryEntry.detectDriveKeyFromUrl(effectiveEpisodeUrl)
              : WatchHistoryEntry.detectDriveKeyFromLineName(lineName);
      final episodeMediaId =
          WatchHistoryEntry.mediaIdentityForUrl(effectiveEpisodeUrl);
      final episodeKey =
          WatchHistoryEntry.stableEpisodeKey(effectiveEpisodeUrl);
      final shareUrl = WatchHistoryEntry.extractShareUrl(effectiveEpisodeUrl);
      final ov = storage.getSeriesScrapeOverride(
        siteKey,
        videoId,
        isPrivate: isPrivateSite,
      );
      final tmdbKey = (ov != null && ov.source == 'tmdb') ? ov.subjectId : '';
      final doubanId = (ov != null && ov.source == 'douban') ? ov.subjectId : '';
      final mediaYear = ov?.matchedYear ?? '';
      await storage.upsertWatchHistory(
        WatchHistoryEntry(
          site: siteKey,
          id: videoId,
          title: title,
          poster: poster,
          line: lineName,
          driveKey: driveKey,
          episode: episodeName,
          episodeKey: episodeKey,
          episodeMediaId: episodeMediaId,
          shareUrl: shareUrl,
          tmdbKey: tmdbKey,
          doubanId: doubanId,
          mediaYear: mediaYear,
          index: episodeIndex,
          position: positionMs,
          duration: durationMs,
          updated: DateTime.now().millisecondsSinceEpoch,
        ),
        immediate: paused,
        triggerSync: !isPrivateSite,
      );
    }

    return const <String, dynamic>{'success': true};
  }

  Future<Map<String, dynamic>> _rpcPrebufferNextEpisode(
    Map<String, dynamic> args,
  ) async {
    if (!storage.nextEpisodePrebufferEnabled || storage.diskCacheMaxMb <= 0) {
      return const <String, dynamic>{'started': false, 'bytesFetched': 0};
    }
    final siteKey = _str(args, 'siteKey').trim();
    final rawEpisode = args['episode'];
    if (rawEpisode is! Map) {
      return const <String, dynamic>{'started': false, 'bytesFetched': 0};
    }
    final episode = _parseEpisode(_normalizeMap(rawEpisode));
    final rawEpisodeUrl = episode.url.trim();
    if (episode.isLocalFile ||
        rawEpisodeUrl.isEmpty ||
        BlurayIsoProxy.isIsoTarget(rawEpisodeUrl)) {
      return const <String, dynamic>{'started': false, 'bytesFetched': 0};
    }

    if (_activePrebufferCancel != null && !_activePrebufferCancel!.isCompleted) {
      _activePrebufferCancel!.complete();
    }
    final cancel = Completer<void>();
    _activePrebufferCancel = cancel;

    try {
      CmsEpisode targetEpisode = episode;
      if (!episode.isDirectPlayable || episode.needsSourceResolution) {
        final site = _findSiteByKey(siteKey);
        if (site == null || site.isEmby) {
          return const <String, dynamic>{'started': false, 'bytesFetched': 0};
        }
        final config = storage.loadSavedConfig();
        targetEpisode = await client.runSourceOperation(
          () async {
            final ep = await client.resolveEpisodeForPlayback(
              site,
              episode,
              parses: config?.parses ?? const [],
              rules: storage.getSavedSniffRules(),
              ads: storage.getSavedAdRules(),
            );
            if (_disposed || cancel.isCompleted) {
              final lateLease = ep.playbackSession['cloudMediaLease'];
              if (lateLease is CloudMediaLease) {
                await lateLease.close().catchError((_) {});
              }
            }
            return ep;
          },
          cancellation: cancel,
        );
        final cloudLease = targetEpisode.playbackSession['cloudMediaLease'];
        if (cloudLease is CloudMediaLease) {
          await cloudLease.close().catchError((_) {});
          return const <String, dynamic>{'started': false, 'bytesFetched': 0};
        }
        if (_disposed || cancel.isCompleted) {
          return const <String, dynamic>{'started': false, 'bytesFetched': 0};
        }
        if (targetEpisode.variants.length > 1 &&
            storage.preferredQuality == '4k_netdisk') {
          targetEpisode = _pickPreferredVariant(targetEpisode);
        }
        _storePrebufferedEpisode(site.key, rawEpisodeUrl, targetEpisode);
        if (siteKey.isNotEmpty && siteKey != site.key) {
          _storePrebufferedEpisode(siteKey, rawEpisodeUrl, targetEpisode);
        }
      }

      final targetUrl = targetEpisode.url.trim();
      final uri = Uri.tryParse(targetUrl);
      if (uri == null ||
          !LocalMediaLease.shouldProxy(uri) ||
          BlurayIsoProxy.isIsoTarget(targetUrl) ||
          BlurayIsoProxy.isIsoTarget(uri.toString()) ||
          uri.path.toLowerCase().endsWith('.m3u8')) {
        return const <String, dynamic>{'started': false, 'bytesFetched': 0};
      }

      final headers = Map<String, String>.from(targetEpisode.headers);
      if (!headers.keys.any((k) => k.toLowerCase() == 'user-agent')) {
        headers['User-Agent'] = _defaultVodUserAgent;
      }

      final cacheLimitMb = storage.diskCacheMaxMb;
      if (DiskBlockCache.instance.maxBytes !=
          (cacheLimitMb <= 0 ? 0 : cacheLimitMb * 1024 * 1024)) {
        await DiskBlockCache.instance.setCapacityMb(cacheLimitMb);
      }

      final maxBytes = storage.nextEpisodePrebufferMaxMb * 1024 * 1024;
      final httpClient = ResilientHttpClient(autoUncompress: false);
      try {
        final res = await DiskBlockCache.instance.prefetchHead(
          uri: uri,
          headers: headers,
          maxBytes: maxBytes,
          client: httpClient,
          isCancelled: () => _disposed || cancel.isCompleted,
          cancelFuture: cancel.future,
        );
        return <String, dynamic>{
          'started': true,
          'bytesFetched': res.bytesFetched,
          'blocksCached': res.blocksCached,
        };
      } finally {
        httpClient.close();
      }
    } finally {
      if (identical(_activePrebufferCancel, cancel)) {
        _activePrebufferCancel = null;
      }
    }
  }

  Future<Map<String, dynamic>> _rpcSetVideoSkip(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    if (siteKey.isEmpty || videoId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少片源或影片标识');
    }
    final isPrivate = _isSitePrivate(siteKey);
    final introSec = _optInt(args, 'introSec');
    final outroSec = _optInt(args, 'outroSec');
    if (introSec != null) {
      await storage.setVideoSkipIntroSec(
        siteKey,
        videoId,
        introSec,
        isPrivate: isPrivate,
      );
    }
    if (outroSec != null) {
      await storage.setVideoSkipOutroSec(
        siteKey,
        videoId,
        outroSec,
        isPrivate: isPrivate,
      );
    }
    return <String, dynamic>{
      'skipIntroSec': storage.getVideoSkipIntroSec(
        siteKey,
        videoId,
        isPrivate: isPrivate,
      ),
      'skipOutroSec': storage.getVideoSkipOutroSec(
        siteKey,
        videoId,
        isPrivate: isPrivate,
      ),
      'videoSkipRecordCount':
          storage.countVideoSkipRecords(forPrivate: _privateUnlocked),
    };
  }

  Future<Map<String, dynamic>> _rpcClearAllVideoSkips() async {
    await storage.clearVideoSkipRecords(forPrivate: _privateUnlocked);
    return <String, dynamic>{
      'cleared': true,
      'videoSkipRecordCount':
          storage.countVideoSkipRecords(forPrivate: _privateUnlocked),
    };
  }

  Future<Map<String, dynamic>> _rpcGetAnime4kShaders(
    Map<String, dynamic> args,
  ) async {
    final preset = Anime4kPreset.fromId(_str(args, 'preset', 'off'));
    final persist = args['persist'] == true || preset == Anime4kPreset.off;
    if (persist) {
      final prefs = await _ensurePrefs();
      await prefs.setString(Anime4kController.prefKeyPreset, preset.id);
      await prefs.setBool(keyAnime4kDefaultOffMigratedV071, true);
    }
    final paths = await _anime4kController.ensureCachedShaderPaths(preset);
    return <String, dynamic>{
      'preset': preset.id,
      'shaderPaths': paths,
    };
  }

  Future<Map<String, dynamic>> _rpcComputeMpvSubtitlePos(
    Map<String, dynamic> args,
  ) async {
    final viewportW = _double(args, 'viewportW', 1280);
    final viewportH = _double(args, 'viewportH', 720);
    final videoW = _int(args, 'videoW', 1920);
    final videoH = _int(args, 'videoH', 1080);
    final fitRaw = _str(args, 'fit', 'contain').trim().toLowerCase();
    final hudVisible = _bool(args, 'hudVisible', false);
    final bottomBarHeight = _double(args, 'bottomBarHeight', 0);

    final fit = switch (fitRaw) {
      'cover' => BoxFit.cover,
      'fill' => BoxFit.fill,
      _ => BoxFit.contain,
    };

    final subPos = SubtitleLayoutGeometry.computeMpvSubPos(
      viewport: Size(viewportW, viewportH),
      videoWidth: videoW,
      videoHeight: videoH,
      fit: fit,
      hudControlsVisible: hudVisible,
      measuredBottomBarHeight: bottomBarHeight,
    );
    return <String, dynamic>{'subPos': subPos};
  }

  // ---------------------------------------------------------------------------
  // 7. Danmaku
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcDanmuMatchAndOpen(
    Map<String, dynamic> args,
  ) async {
    final prefs = await _ensurePrefs();
    final settings = await DanmuPrefs.load(prefs: prefs);
    final queryTitle = _str(args, 'queryTitle').trim();
    final episodeNumber = _int(args, 'episodeNumber', 1);
    final seasonNumber = _optInt(args, 'seasonNumber');
    final fileName = _str(args, 'fileName').trim();
    final durationSec = _double(args, 'durationSec', 0).round();
    final animeIdOverride = _optStr(args, 'animeIdOverride')?.trim() ?? '';
    final episodeIdOverride = _optStr(args, 'episodeIdOverride')?.trim() ?? '';
    final sourceOrigin = _str(args, 'sourceOrigin').trim();

    final provider = _danmuProviderFactory(settings);
    final blockFilter = settings.buildBlockFilter();
    try {
      final effectiveOriginOverride = sourceOrigin.isNotEmpty
          ? sourceOrigin
          : (animeIdOverride.isNotEmpty && settings.normalizedOrigins.isNotEmpty
              ? settings.normalizedOrigins.first
              : '');
      final query = DanmuMatchQuery(
        title: queryTitle.isNotEmpty ? queryTitle : fileName,
        episodeTitle: fileName,
        episodeIndex: episodeNumber,
        durationSec: durationSec,
        seasonNumber: seasonNumber,
        animeIdOverride: animeIdOverride,
        originOverride: effectiveOriginOverride,
      );

      var candidates = const <DanmuCandidate>[];
      String? targetBoundId;
      String matchedTitle = queryTitle;
      String episodeTitle = '';

      if (episodeIdOverride.isNotEmpty) {
        targetBoundId = _resolveBoundEpisodeId(
          episodeIdOverride,
          sourceOrigin: sourceOrigin,
          settings: settings,
        );
      } else {
        candidates = await provider.matchOrSearch(query);
        for (final c in candidates) {
          _rememberDanmuCandidate(c);
        }
        final auto = DandanplayProvider.selectUniqueAutoBindCandidate(
          candidates,
          query: query,
          preferredOrigins: settings.normalizedOrigins,
        );
        DanmuCandidate? explicitMatch;
        if (auto == null && animeIdOverride.isNotEmpty) {
          for (final c in candidates) {
            if (c.animeId.trim() == animeIdOverride &&
                c.boundEpisodeId.trim().isNotEmpty &&
                c.confidence >= DandanplayProvider.autoBindMinConfidence) {
              explicitMatch = c;
              break;
            }
          }
          explicitMatch ??= candidates.cast<DanmuCandidate?>().firstWhere(
                (c) =>
                    c != null &&
                    c.animeId.trim() == animeIdOverride &&
                    c.boundEpisodeId.trim().isNotEmpty,
                orElse: () => null,
              );
        }
        final picked = auto ?? explicitMatch;
        if (picked != null) {
          targetBoundId = picked.boundEpisodeId;
          matchedTitle = picked.animeTitle;
          episodeTitle = picked.episodeTitle;
        }
      }

      if (targetBoundId == null || targetBoundId.isEmpty) {
        return <String, dynamic>{
          'matched': false,
          'sessionId': '',
          'matchedTitle': matchedTitle,
          'episodeTitle': episodeTitle,
          'totalCount': 0,
          'comments': const <Map<String, dynamic>>[],
          'candidates': candidates.map(_serializeDanmuCandidate).toList(),
        };
      }

      final session = await provider.openSession(targetBoundId);
      final rawComments = await _collectSessionComments(provider, session);
      final filtered = rawComments
          .where((item) => !blockFilter.isBlocked(item.text))
          .toList(growable: false);

      return <String, dynamic>{
        'matched': true,
        'sessionId': session.boundEpisodeId,
        'matchedTitle': matchedTitle,
        'episodeTitle': episodeTitle,
        'totalCount': filtered.length,
        'comments': filtered.map(_serializeDanmuComment).toList(),
        'candidates': candidates.map(_serializeDanmuCandidate).toList(),
      };
    } finally {
      provider.close();
    }
  }

  Future<Map<String, dynamic>> _rpcDanmuSearchCandidates(
    Map<String, dynamic> args,
  ) async {
    final keyword = _str(args, 'keyword').trim();
    if (keyword.isEmpty) {
      return const <String, dynamic>{'candidates': <Map<String, dynamic>>[]};
    }
    final prefs = await _ensurePrefs();
    final settings = await DanmuPrefs.load(prefs: prefs);
    final provider = _danmuProviderFactory(settings);
    try {
      final candidates =
          await provider.matchOrSearch(DanmuMatchQuery(title: keyword));
      for (final c in candidates) {
        _rememberDanmuCandidate(c);
      }
      return <String, dynamic>{
        'candidates': candidates.map(_serializeDanmuCandidate).toList(),
      };
    } finally {
      provider.close();
    }
  }

  Future<Map<String, dynamic>> _rpcDanmuFetchByEpisodeId(
    Map<String, dynamic> args,
  ) async {
    final rawEp = _str(args, 'episodeId').trim();
    final sourceOrigin = _str(args, 'sourceOrigin').trim();
    if (rawEp.isEmpty) {
      throw const _RpcException('invalid_args', '缺少弹幕剧集编号 episodeId');
    }
    final prefs = await _ensurePrefs();
    final settings = await DanmuPrefs.load(prefs: prefs);
    final boundId = _resolveBoundEpisodeId(
      rawEp,
      sourceOrigin: sourceOrigin,
      settings: settings,
    );
    if (boundId.isEmpty) {
      throw const _RpcException('invalid_args', '请先配置弹幕服务器地址');
    }
    final provider = _danmuProviderFactory(settings);
    final blockFilter = settings.buildBlockFilter();
    try {
      final session = await provider.openSession(boundId);
      final rawComments = await _collectSessionComments(provider, session);
      final filtered = rawComments
          .where((item) => !blockFilter.isBlocked(item.text))
          .toList(growable: false);
      return <String, dynamic>{
        'comments': filtered.map(_serializeDanmuComment).toList(),
      };
    } finally {
      provider.close();
    }
  }

  Future<Map<String, dynamic>> _rpcDanmuGetSettings() async {
    final prefs = await _ensurePrefs();
    final settings = await DanmuPrefs.load(prefs: prefs);
    return _serializeDanmuSettings(settings);
  }

  Future<Map<String, dynamic>> _rpcDanmuSaveSettings(
    Map<String, dynamic> args,
  ) async {
    final prefs = await _ensurePrefs();
    final raw = args['settings'];
    final map = raw is Map ? _normalizeMap(raw) : args;
    final current = await DanmuPrefs.load(prefs: prefs);

    final nextServerUrls = _str(map, 'serverUrls', current.serverUrls);
    final next = current.copyWith(
      enabled: _bool(map, 'enabled', current.enabled),
      serverUrls: nextServerUrls,
      appId: _str(map, 'appId', current.appId),
      appSecret: _str(map, 'appSecret', current.appSecret),
      opacity: _double(map, 'opacity', current.opacity),
      displayArea: _double(map, 'displayArea', current.displayArea),
      fontSize: _double(map, 'fontSize', current.fontSize),
      speedMultiplier: _double(map, 'speedMultiplier', current.speedMultiplier),
      timeOffsetMs: _int(map, 'timeOffsetMs', current.timeOffsetMs),
      showScroll: _bool(map, 'showScroll', current.showScroll),
      showTop: _bool(map, 'showTop', current.showTop),
      showBottom: _bool(map, 'showBottom', current.showBottom),
      maxRows: _int(map, 'maxRows', current.maxRows),
      blockRules: map.containsKey('blockRules')
          ? _strList(map, 'blockRules')
          : current.blockRules,
    );

    final sourcesChanged = next.serverUrls != current.serverUrls;
    await DanmuPrefs.save(
      next,
      prefs: prefs,
      markExplicitSourcesEdit: sourcesChanged,
    );
    final reloaded = await DanmuPrefs.load(prefs: prefs);
    return _serializeDanmuSettings(reloaded);
  }

  Future<Map<String, dynamic>> _rpcDanmuValidateBlockRule(
    Map<String, dynamic> args,
  ) async {
    final pattern = _str(args, 'pattern');
    final res = DanmuBlockFilter.validateRule(pattern);
    return <String, dynamic>{
      'valid': res.valid,
      'error': res.error,
    };
  }

  void _rememberDanmuCandidate(DanmuCandidate c) {
    final epNum = _extractDanmuEpisodeId(c.boundEpisodeId);
    if (epNum > 0) {
      _danmuEpisodeIdToBound['${c.sourceOrigin}|$epNum'] = c.boundEpisodeId;
      _danmuEpisodeIdToBound['$epNum'] = c.boundEpisodeId;
    }
    if (_danmuEpisodeIdToBound.length > 512) {
      _danmuEpisodeIdToBound.remove(_danmuEpisodeIdToBound.keys.first);
    }
  }

  String _resolveBoundEpisodeId(
    String rawEpisodeId, {
    required String sourceOrigin,
    required DanmuSettings settings,
  }) {
    if (rawEpisodeId.startsWith(DandanplayProvider.boundUriPrefix)) {
      return rawEpisodeId;
    }
    if (sourceOrigin.isNotEmpty) {
      final cached = _danmuEpisodeIdToBound['$sourceOrigin|$rawEpisodeId'];
      if (cached != null && cached.isNotEmpty) return cached;
      final norm = DandanplayProvider.normalizeOriginOrNull(sourceOrigin);
      if (norm != null) {
        return DandanplayProvider.encodeBoundEpisodeId(norm, rawEpisodeId);
      }
    }
    final cachedAny = _danmuEpisodeIdToBound[rawEpisodeId];
    if (cachedAny != null && cachedAny.isNotEmpty) return cachedAny;
    final origins = settings.normalizedOrigins;
    if (origins.isEmpty) return '';
    return DandanplayProvider.encodeBoundEpisodeId(origins.first, rawEpisodeId);
  }

  Future<List<DanmuItem>> _collectSessionComments(
    DanmuProvider provider,
    DanmuEpisodeSession session,
  ) async {
    if (!session.segmented) {
      return session.preloadComments;
    }
    final windowIndices = <int>{};
    for (final seg in session.segments) {
      final startIdx = (seg.startMs ~/ DandanplayProvider.windowDurationMs)
          .clamp(0, 240);
      final endIdx = ((seg.endMs - 1) ~/ DandanplayProvider.windowDurationMs)
          .clamp(startIdx, 240);
      for (var w = startIdx; w <= endIdx; w++) {
        windowIndices.add(w);
        if (windowIndices.length >= 240) break;
      }
      if (windowIndices.length >= 240) break;
    }
    final sortedWindows = windowIndices.toList()..sort();
    final collected = <DanmuItem>[];
    for (final idx in sortedWindows) {
      try {
        collected.addAll(await provider.fetchWindow(session, idx));
      } catch (_) {}
    }
    return DandanplayProvider.sortDedupAndCap(
      collected,
      DandanplayProvider.maxFullEpisodeItems,
    );
  }

  // ---------------------------------------------------------------------------
  // 8. Favorites, History & Downloads
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcToggleFavorite(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final title = _str(args, 'title').trim();
    final poster = _str(args, 'poster').trim();
    final remarks = _str(args, 'remarks').trim();
    if (siteKey.isEmpty || videoId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少收藏影片标识');
    }
    final site = _findSiteByKey(siteKey) ??
        CmsSite(
          key: siteKey,
          name: siteKey,
          type: 1,
          api: '',
          isPrivate: _privateUnlocked || _isSitePrivate(siteKey),
        );
    final isFav = await storage.toggleFavorite(
      site,
      CmsVideo(
        id: videoId,
        title: title,
        poster: poster,
        remarks: remarks,
      ),
    );
    return <String, dynamic>{
      'isFavorite': isFav,
      'favorites': _serializeFavorites(),
    };
  }

  Future<Map<String, dynamic>> _rpcRemoveHistoryItem(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    if (siteKey.isNotEmpty &&
        videoId.isNotEmpty &&
        _isSitePrivate(siteKey) == _privateUnlocked) {
      final matching = CrossSourceHistoryMerger.matchingEntriesForRemoval(
        _activeSpaceWatchHistory(),
        siteKey: siteKey,
        videoId: videoId,
        mergeAcrossSources: storage.historyCrossSourceMerge,
      );
      if (matching.isNotEmpty) {
        for (final entry in matching) {
          await storage.removeWatchHistoryItem(entry.site, entry.id);
        }
      } else {
        await storage.removeWatchHistoryItem(siteKey, videoId);
      }
    }
    return <String, dynamic>{'history': _serializeHistory()};
  }

  Future<Map<String, dynamic>> _rpcClearHistory() async {
    final targets = _activeSpaceWatchHistory();
    if (!_privateUnlocked) {
      final hasPrivateEntries = storage
          .getWatchHistory(forPrivate: true)
          .any((e) => _isSitePrivate(e.site));
      if (!hasPrivateEntries) {
        await storage.clearWatchHistory();
        return <String, dynamic>{'history': _serializeHistory()};
      }
    }
    for (final entry in targets) {
      await storage.removeWatchHistoryItem(entry.site, entry.id);
    }
    return <String, dynamic>{'history': _serializeHistory()};
  }

  Future<Map<String, dynamic>> _rpcDownloadEnqueue(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    final title = _str(args, 'title').trim();
    final poster = _str(args, 'poster').trim();
    final lineName = _str(args, 'lineName', '默认线路').trim();
    final rawEpisodes = args['episodes'];
    if (rawEpisodes is! List || rawEpisodes.isEmpty) {
      throw const _RpcException('invalid_args', '请选择至少一集进行离线下载');
    }

    if (downloadService.rootPath.isEmpty) {
      try {
        await downloadService.init(client);
      } catch (_) {}
    }

    final pairs = <({int index, CmsEpisode episode})>[];
    var maxIndex = 0;
    for (var i = 0; i < rawEpisodes.length; i++) {
      final item = rawEpisodes[i];
      if (item is! Map) continue;
      final itemMap = _normalizeMap(item);
      final idx = _int(itemMap, 'index', i);
      final safeIdx = idx < 0 ? 0 : idx;
      final epRaw = itemMap['episode'];
      if (epRaw is! Map) continue;
      final ep = _parseEpisode(_normalizeMap(epRaw));
      if (ep.url.trim().isEmpty) continue;
      if (safeIdx > maxIndex) maxIndex = safeIdx;
      pairs.add((index: safeIdx, episode: ep));
    }

    if (pairs.isEmpty) {
      throw const _RpcException('invalid_args', '没有有效的可下载剧集地址');
    }

    // Pad episode list so DownloadService.enqueue preserves exact episodeIndex values.
    final padded = List<CmsEpisode>.filled(
      maxIndex + 1,
      const CmsEpisode(name: '', url: ''),
    );
    final indexes = <int>[];
    for (final p in pairs) {
      padded[p.index] = p.episode;
      indexes.add(p.index);
    }

    final site = _findSiteByKey(siteKey) ??
        CmsSite(
          key: siteKey.isEmpty ? 'direct' : siteKey,
          name: siteKey.isEmpty ? '离线源' : siteKey,
          type: 1,
          api: '',
        );
    final parses = storage.loadSavedConfig()?.parses ?? const <CmsParse>[];

    final added = downloadService.enqueue(
      site: site,
      video: CmsVideo(
        id: videoId,
        title: title,
        poster: poster,
      ),
      line: CmsLine(
        name: lineName.isEmpty ? '默认线路' : lineName,
        episodes: padded,
      ),
      episodeIndexes: indexes,
      parses: parses,
    );

    return <String, dynamic>{
      'addedCount': added,
      'downloads': _serializeDownloads(),
    };
  }

  Future<Map<String, dynamic>> _rpcDownloadPause(
    Map<String, dynamic> args,
  ) async {
    final id = _str(args, 'id').trim();
    if (id.isNotEmpty) {
      downloadService.pause(id);
    }
    return <String, dynamic>{'downloads': _serializeDownloads()};
  }

  Future<Map<String, dynamic>> _rpcDownloadResume(
    Map<String, dynamic> args,
  ) async {
    final id = _str(args, 'id').trim();
    if (id.isNotEmpty) {
      downloadService.resume(id);
    }
    return <String, dynamic>{'downloads': _serializeDownloads()};
  }

  Future<Map<String, dynamic>> _rpcDownloadRemove(
    Map<String, dynamic> args,
  ) async {
    final id = _str(args, 'id').trim();
    if (id.isNotEmpty) {
      await downloadService.remove(id);
    }
    return <String, dynamic>{'downloads': _serializeDownloads()};
  }

  Future<Map<String, dynamic>> _rpcDownloadOpenFolder() async {
    await downloadService.openFolder();
    return const <String, dynamic>{'success': true};
  }

  // ---------------------------------------------------------------------------
  // 9. 4K Netdisk & Quark Owned Drive
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcNetdiskGetStatus() async {
    return <String, dynamic>{
      'netdiskStatus': _serializeNetdiskStatus(),
      'driveOrder': storage.driveOrder,
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskStartQr(
    Map<String, dynamic> args,
  ) async {
    final drive = _str(args, 'drive').trim().toLowerCase();
    if (drive.isEmpty) {
      throw const _RpcException('invalid_args', '缺少网盘类型 drive');
    }
    _activeQrSessions.remove(drive);
    _netdiskService.resetDriveSession(drive);
    final info = NetdiskDriveInfo.byKey(drive);
    final session = await _netdiskService.startQrSession(drive);
    _activeQrSessions[drive] = session;
    final sessionJson = jsonEncode(<String, dynamic>{
      'driveKey': session.driveKey,
      'qrContentUrl': session.qrContentUrl,
      'qrImageUrl': session.qrImageUrl,
      'token': session.token,
      'extra': session.extra,
    });
    return <String, dynamic>{
      'drive': session.driveKey,
      'qrUrl': session.qrContentUrl,
      'qrImageBase64': '',
      'token': session.token,
      'statusText': info.appHint,
      'sessionJson': sessionJson,
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskPollQr(
    Map<String, dynamic> args,
  ) async {
    final drive = _str(args, 'drive').trim().toLowerCase();
    final sessionJson = _str(args, 'sessionJson').trim();
    NetdiskQrSession? session;
    if (sessionJson.isNotEmpty) {
      try {
        final decoded = jsonDecode(sessionJson);
        if (decoded is Map) {
          final m = _normalizeMap(decoded);
          session = NetdiskQrSession(
            driveKey: _str(m, 'driveKey', drive),
            qrContentUrl: _str(m, 'qrContentUrl'),
            qrImageUrl: _str(m, 'qrImageUrl'),
            token: _str(m, 'token'),
            extra: _strMap(m['extra']),
          );
        }
      } catch (_) {}
    }
    session ??= _activeQrSessions[drive];
    if (session == null) {
      throw const _RpcException('invalid_args', '二维码会话不存在或已过期，请重新生成');
    }

    final result = await _netdiskService.pollQrSession(session);
    Map<String, dynamic>? syncResult;
    var effectiveState = result.state;
    var effectiveMessage = result.message;
    var effectiveCredential = result.credential.trim();

    if (effectiveState == NetdiskPollState.confirmed) {
      if (effectiveCredential.isEmpty) {
        effectiveState = NetdiskPollState.error;
        effectiveMessage = '未取得有效登录凭据，请刷新二维码重新扫码';
      } else {
        await storage.setNetdiskCred(session.driveKey, effectiveCredential);
        if (!storage.isNetdiskLoggedIn(session.driveKey)) {
          await storage.setNetdiskCred(session.driveKey, '');
          effectiveState = NetdiskPollState.error;
          effectiveMessage = '扫码凭据校验未通过，请刷新二维码重新扫码';
          effectiveCredential = '';
        } else {
          _activeQrSessions.remove(session.driveKey);
          syncResult = await storage.syncNetdiskCredentialsToAllSources();
          _reloadConfigFromStorage();
        }
      }
    }

    final mappedStatus = switch (effectiveState) {
      NetdiskPollState.waiting => 'pending',
      NetdiskPollState.scanned => 'scanned',
      NetdiskPollState.confirmed => 'confirmed',
      NetdiskPollState.expired => 'expired',
      NetdiskPollState.error => 'error',
    };

    return <String, dynamic>{
      'status': mappedStatus,
      'message': effectiveMessage,
      'credential': effectiveCredential,
      if (effectiveState == NetdiskPollState.confirmed) ...<String, dynamic>{
        'netdiskStatus': _serializeNetdiskStatus(),
        'driveOrder': storage.driveOrder,
        if (syncResult != null) 'syncResult': syncResult,
      },
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskAbortPoll(
    Map<String, dynamic> args,
  ) async {
    final drive = _str(args, 'drive').trim().toLowerCase();
    if (drive.isEmpty || drive == 'baidu') {
      _netdiskService.abortBaiduLongPoll();
    }
    if (drive.isNotEmpty) {
      _activeQrSessions.remove(drive);
    }
    return const <String, dynamic>{'success': true};
  }

  String _normalizeNetdiskCredentialInput(String drive, String raw) {
    var cred = raw.trim();
    if (cred.isEmpty) return '';
    if (drive == 'quark' ||
        drive == 'uc' ||
        drive == 'baidu' ||
        drive == 'pan115' ||
        drive == 'thunder' ||
        drive == 'tianyi' ||
        drive == 'guangya' ||
        drive == 'yidong') {
      return cred
          .replaceFirst(RegExp(r'^cookie\s*:\s*', caseSensitive: false), '')
          .trim();
    }
    if (drive == 'ali') {
      if (cred.startsWith('{')) {
        try {
          return NetdiskSession.aliCredential(cred);
        } catch (_) {}
      }
      final prefixMatch = RegExp(
        r'^(?:ali_token|refresh_token|refreshToken)\s*=\s*(.+)$',
        caseSensitive: false,
      ).firstMatch(cred);
      if (prefixMatch != null) {
        return 'ali_token=${prefixMatch.group(1)!.trim()}';
      }
      if (!cred.contains('=')) {
        try {
          return NetdiskSession.aliCredential(cred);
        } catch (_) {}
        return 'ali_token=$cred';
      }
      return cred;
    }
    return cred;
  }

  Future<Map<String, dynamic>> _rpcNetdiskSaveCredential(
    Map<String, dynamic> args,
  ) async {
    final drive = _str(args, 'drive').trim().toLowerCase();
    final rawCredential = _str(args, 'credential').trim();
    if (drive.isEmpty) {
      throw const _RpcException('invalid_args', '缺少网盘类型 drive');
    }
    if (!StorageService.allNetdiskDriveKeys.contains(drive)) {
      throw _RpcException('invalid_args', '不支持的网盘类型：$drive');
    }
    if (rawCredential.isEmpty) {
      throw const _RpcException('invalid_credential', '网盘凭据不能为空');
    }

    final normalized = _normalizeNetdiskCredentialInput(drive, rawCredential);
    late final String verified;
    try {
      switch (drive) {
        case 'quark':
          if (QuarkAccountSession.tryParseCredential(normalized) != null) {
            verified = normalized;
          } else {
            verified = await _netdiskService.verifyWebAuthCredential(
              'quark',
              normalized,
            );
          }
          if (QuarkAccountSession.tryParseCredential(verified) == null) {
            throw const _RpcException(
              'invalid_credential',
              '夸克网盘凭据无效，请粘贴有效 Cookie 或重新扫码登录',
            );
          }
          break;
        case 'uc':
          verified = await _netdiskService.verifyWebAuthCredential(
            'uc',
            normalized,
          );
          break;
        case 'ali':
          verified = await _netdiskService.verifyWebAuthCredential(
            'ali',
            normalized,
          );
          break;
        case 'baidu':
          if (!NetdiskSession.isUsable('baidu', normalized)) {
            throw const _RpcException(
              'invalid_credential',
              '百度网盘凭据格式无效，需包含有效的 BDUSS Cookie',
            );
          }
          verified = normalized;
          break;
        case 'pan115':
        case 'thunder':
        case 'tianyi':
        case 'guangya':
        case 'yidong':
        case 'pikpak':
          verified = await _netdiskService.verifyWebAuthCredential(
            drive,
            normalized,
          );
          break;
        default:
          throw _RpcException('invalid_args', '不支持的网盘类型：$drive');
      }
    } on _RpcException {
      rethrow;
    } on QuarkAccountException catch (e) {
      throw _RpcException('invalid_credential', e.message);
    } on FormatException catch (e) {
      throw _RpcException(
        'invalid_credential',
        e.message.isNotEmpty ? e.message : '网盘凭据格式无效，请检查后重试',
      );
    }

    await storage.setNetdiskCred(drive, verified);
    if (!storage.isNetdiskLoggedIn(drive)) {
      await storage.setNetdiskCred(drive, '');
      throw const _RpcException(
        'invalid_credential',
        '网盘凭据未能通过有效性校验，请检查后重试',
      );
    }
    final syncResult = await storage.syncNetdiskCredentialsToAllSources();
    _reloadConfigFromStorage();
    return <String, dynamic>{
      'netdiskStatus': _serializeNetdiskStatus(),
      'driveOrder': storage.driveOrder,
      'syncResult': syncResult,
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskClearCredential(
    Map<String, dynamic> args,
  ) async {
    final drive = _str(args, 'drive').trim().toLowerCase();
    if (drive.isEmpty) {
      throw const _RpcException('invalid_args', '缺少网盘类型 drive');
    }
    _activeQrSessions.remove(drive);
    _netdiskService.resetDriveSession(drive);
    await storage.setNetdiskCred(drive, '');
    final syncResult = await storage.syncNetdiskCredentialsToAllSources();
    _reloadConfigFromStorage();
    return <String, dynamic>{
      'netdiskStatus': _serializeNetdiskStatus(),
      'driveOrder': storage.driveOrder,
      'syncResult': syncResult,
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskSetOrder(
    Map<String, dynamic> args,
  ) async {
    final order = _strList(args, 'order');
    if (order.isNotEmpty) {
      await storage.setDriveOrder(order);
    }
    return <String, dynamic>{
      'netdiskStatus': _serializeNetdiskStatus(),
      'driveOrder': storage.driveOrder,
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskSyncToAllSources() async {
    final result = await storage.syncNetdiskCredentialsToAllSources();
    _reloadConfigFromStorage();
    final audit = await storage.auditNetdiskSyncCoverage();
    return <String, dynamic>{
      ...result,
      'audit': audit,
      'netdiskStatus': _serializeNetdiskStatus(),
      'driveOrder': storage.driveOrder,
    };
  }

  Future<Map<String, dynamic>> _rpcNetdiskAuditSync() async {
    return storage.auditNetdiskSyncCoverage();
  }

  Future<Map<String, dynamic>> _rpcQuarkListOwned(
    Map<String, dynamic> args,
  ) async {
    final folderId = _str(args, 'folderId', '0').trim();
    final page = _int(args, 'page', 1).clamp(1, 10000);
    final quark = _quarkClient ??= QuarkDriveClient(
      accounts: storage.quarkAccounts,
    );
    final listing = await quark.listOwned(
      folder: folderId.isEmpty ? '0' : folderId,
      page: page,
    );

    final items = <Map<String, dynamic>>[];
    for (final video in listing.videos) {
      final parsed = Uri.tryParse(video.id);
      final fid = parsed?.queryParameters['fid'] ?? video.id;
      final isFolder = video.tag == 'quark-folder';
      items.add(<String, dynamic>{
        'id': fid,
        'name': video.title,
        'isFolder': isFolder,
        'sizeBytes': isFolder ? 0 : _parseSizeStringBytes(video.remarks),
        'updatedAt': 0,
        'isVideo': !isFolder,
      });
    }
    return <String, dynamic>{
      'items': items,
      'page': listing.page,
      'pageCount': listing.pageCount,
    };
  }

  Future<Map<String, dynamic>> _rpcQuarkResolveOwned(
    Map<String, dynamic> args,
  ) async {
    final fileId = _str(args, 'fileId').trim();
    final fileName = _str(args, 'fileName').trim();
    final sessionId = _str(args, 'sessionId').trim();
    if (fileId.isEmpty) {
      throw const _RpcException('invalid_args', '缺少夸克文件 ID');
    }

    final leaseKey =
        sessionId.isNotEmpty ? sessionId : 'quark_owned:$fileId';
    await _releaseSession(leaseKey);
    final resolutionCancel = Completer<void>();
    _inFlightResolutions[leaseKey] = resolutionCancel;
    bool isCancelled() =>
        _disposed ||
        resolutionCancel.isCompleted ||
        !identical(_inFlightResolutions[leaseKey], resolutionCancel);

    final bundle = _PlaybackLeaseBundle();
    try {
      final resolved = await client.runSourceOperation(
        () async {
          final ep = await _resolveQuarkOwnedEpisode(
            CmsEpisode(
              name: fileName.isEmpty ? fileId : fileName,
              url: fileId.startsWith('mmquark://')
                  ? fileId
                  : 'mmquark://owned/$fileId',
              sourceItemId: fileId,
              originalFileName: fileName,
            ),
            fallbackFid: fileId,
          );
          if (isCancelled()) {
            final lateLease = ep.playbackSession['cloudMediaLease'];
            if (lateLease is CloudMediaLease) {
              await lateLease.close().catchError((_) {});
            }
          }
          return ep;
        },
        cancellation: resolutionCancel,
      );

      final cloudLease = resolved.playbackSession['cloudMediaLease'];
      if (cloudLease is CloudMediaLease) {
        bundle.cloudLease = cloudLease;
      }
      if (isCancelled()) {
        throw const _RpcException('cancelled', '播放会话已取消');
      }
      if (bundle.cloudLease != null) {
        _activeLeases[leaseKey] = bundle;
      }

      return <String, dynamic>{
        'sessionId': leaseKey,
        'url': resolved.url,
        'headers': resolved.headers,
        'variants': [
          for (final v in resolved.variants) _serializeEpisode(v),
        ],
      };
    } catch (_) {
      await bundle.close();
      rethrow;
    } finally {
      if (identical(_inFlightResolutions[leaseKey], resolutionCancel)) {
        _inFlightResolutions.remove(leaseKey);
      }
    }
  }

  // ---------------------------------------------------------------------------
  // 10. Sync & Backup & Spider Extensions
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcSyncSaveWebdav(
    Map<String, dynamic> args,
  ) async {
    final url = _str(args, 'url').trim();
    final user = _str(args, 'user').trim();
    final incomingPass = _optStr(args, 'password');
    final effectivePass = url.isEmpty
        ? ''
        : (incomingPass != null && incomingPass.isNotEmpty
            ? incomingPass
            : storage.webdavPass);
    final autoSync = _bool(args, 'autoSync', storage.webdavAuto);
    final syncSubs = _bool(args, 'syncSubs', storage.webdavSyncSubs);
    final syncHistory = _bool(args, 'syncHistory', storage.webdavSyncHistory);
    final syncDanmu = _bool(args, 'syncDanmu', storage.webdavSyncDanmu);
    final syncTmdbMirrors =
        _bool(args, 'syncTmdbMirrors', storage.webdavSyncTmdbMirrors);
    final syncSkipSettings =
        _bool(args, 'syncSkipSettings', storage.webdavSyncSkipSettings);
    final syncFavoriteCalibrations = _bool(
      args,
      'syncFavoriteCalibrations',
      storage.webdavSyncFavoriteCalibrations,
    );

    await storage.saveWebdavConfig(
      url: url,
      user: user,
      pass: effectivePass,
      auto: autoSync,
      syncSubs: syncSubs,
      syncHistory: syncHistory,
      syncDanmu: syncDanmu,
      syncTmdbMirrors: syncTmdbMirrors,
      syncSkipSettings: syncSkipSettings,
      syncFavoriteCalibrations: syncFavoriteCalibrations,
    );
    return _serializeSyncConfig();
  }

  Future<Map<String, dynamic>> _rpcSyncRunWebdav() async {
    final res = await storage.syncWithWebdav();
    if (res.changed) {
      _syncTmdbRuntimeConfig();
      if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
        await storage.syncNetdiskCredentialsToAllSources();
      }
      _reloadConfigFromStorage();
    }
    return <String, dynamic>{
      'message': storage.syncLastStatus.isNotEmpty
          ? storage.syncLastStatus
          : 'WebDAV 同步完成',
      'changed': res.changed,
      'historyCount': res.historyCount,
      'favoriteCount': res.favoriteCount,
      'subscriptionCount': res.subscriptionCount,
      'snapshot': await _buildAppSnapshot(),
    };
  }

  Future<Map<String, dynamic>> _rpcSyncAuthorizeDanmuOrigin(
    Map<String, dynamic> args,
  ) async {
    final origin = _str(args, 'origin').trim();
    final authorized = _bool(args, 'authorized', false);
    if (origin.isEmpty) {
      throw const _RpcException('invalid_args', '缺少弹幕源地址 origin');
    }
    final prefs = await _ensurePrefs();
    await DanmuPrefs.setOriginCredentialAuthorization(
      origin,
      authorized,
      prefs: prefs,
    );
    return _serializeSyncConfig();
  }

  Future<Map<String, dynamic>> _rpcLanSyncStartServer() async {
    if (_lanSyncServer != null && !_lanSyncServer!.isClosed) {
      await _lanSyncServer!.close(force: true).catchError((_) {});
    }
    final server = await LanSyncServer.start(storage);
    _lanSyncServer = server;
    final addresses = await LanSyncServer.discoverLanAddresses();
    final host = addresses.isNotEmpty ? addresses.first : '127.0.0.1';
    return <String, dynamic>{
      'running': true,
      'url': server.addressForHost(host),
      'qrPayload': server.bindQrUrlForHost(host),
      'addresses': addresses.isNotEmpty ? addresses : <String>['127.0.0.1'],
      'expiresAtMs': server.expiresAt.millisecondsSinceEpoch,
    };
  }

  Future<Map<String, dynamic>> _rpcLanSyncStopServer() async {
    final server = _lanSyncServer;
    _lanSyncServer = null;
    if (server != null && !server.isClosed) {
      await server.close(force: true).catchError((_) {});
    }
    return const <String, dynamic>{
      'running': false,
      'url': '',
      'qrPayload': '',
      'addresses': <String>[],
      'expiresAtMs': 0,
    };
  }

  Future<Map<String, dynamic>> _rpcLanSyncWithPeer(
    Map<String, dynamic> args,
  ) async {
    final urlOrQr = _str(args, 'urlOrQr').trim();
    if (urlOrQr.isEmpty) {
      throw const _RpcException('invalid_args', '请输入对方设备的局域网同步地址或二维码内容');
    }
    final res = await storage.bindOrSyncWithLanQr(urlOrQr);
    if (res.changed) {
      _syncTmdbRuntimeConfig();
      if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
        await storage.syncNetdiskCredentialsToAllSources();
      }
      _reloadConfigFromStorage();
    }
    return <String, dynamic>{
      'message': storage.syncLastStatus.isNotEmpty
          ? storage.syncLastStatus
          : '局域网同步完成',
      'changed': res.changed,
      'boundWebdav': res.boundWebdav,
      'bindStatus': res.bindStatus,
      'snapshot': await _buildAppSnapshot(),
    };
  }

  Future<Map<String, dynamic>> _rpcBackupExportJson() async {
    return <String, dynamic>{
      'json': storage.exportValidatedLocalBackupJson(),
    };
  }

  Future<Map<String, dynamic>> _rpcBackupImportJson(
    Map<String, dynamic> args,
  ) async {
    final rawJson = _str(args, 'json');
    if (rawJson.trim().isEmpty) {
      throw const _RpcException('invalid_args', '备份 JSON 内容不能为空');
    }
    await storage.importValidatedLocalBackupJson(rawJson);
    _syncTmdbRuntimeConfig();
    if (storage.getConfiguredNetdiskCredentials().isNotEmpty) {
      await storage.syncNetdiskCredentialsToAllSources();
    }
    _reloadConfigFromStorage();
    return _buildAppSnapshot();
  }

  Future<Map<String, dynamic>> _rpcSpiderImportPack(
    Map<String, dynamic> args,
  ) async {
    final url = _str(args, 'url').trim();
    final jsonStr = _str(args, 'json').trim();
    if (jsonStr.isNotEmpty) {
      await storage.importSpiderAdapterPackJson(jsonStr, sourceUrl: url);
    } else if (url.isNotEmpty) {
      final pack = await client.fetchSpiderAdapterPack(url);
      await storage.importSpiderAdapterPackJson(
        jsonEncode(pack.toJson()),
        sourceUrl: url,
      );
    } else {
      throw const _RpcException('invalid_args', '请提供扩展插件包 JSON 或地址');
    }
    return _serializeSpiderStatus();
  }

  Future<Map<String, dynamic>> _rpcSpiderTogglePack(
    Map<String, dynamic> args,
  ) async {
    final id = _str(args, 'id').trim();
    final enabled = _bool(args, 'enabled', true);
    if (id.isEmpty) {
      throw const _RpcException('invalid_args', '插件包 ID 不能为空');
    }
    await storage.setSpiderAdapterPackEnabled(id, enabled);
    return _serializeSpiderStatus();
  }

  Future<Map<String, dynamic>> _rpcSpiderRemovePack(
    Map<String, dynamic> args,
  ) async {
    final id = _str(args, 'id').trim();
    if (id.isEmpty) {
      throw const _RpcException('invalid_args', '插件包 ID 不能为空');
    }
    await storage.removeSpiderAdapterPack(id);
    return _serializeSpiderStatus();
  }

  Future<Map<String, dynamic>> _rpcSpiderSaveGateway(
    Map<String, dynamic> args,
  ) async {
    final enabled = _bool(args, 'enabled', false);
    final url = _str(args, 'url').trim();
    final incomingToken = _optStr(args, 'token');
    final existing = storage.spiderGatewayConfig;
    final token = url.isEmpty
        ? ''
        : (incomingToken != null && incomingToken.isNotEmpty
            ? incomingToken
            : existing.token);
    final deviceName = _str(args, 'deviceName', existing.deviceName).trim();

    await storage.saveSpiderGatewayConfig(
      SpiderGatewayConfig(
        enabled: enabled,
        baseUrl: url,
        token: token,
        deviceName: deviceName,
      ),
    );
    return _serializeSpiderStatus();
  }

  Future<Map<String, dynamic>> _rpcSpiderCheckGatewayHealth() async {
    final health = await SpiderGatewayClient.checkHealth(
      storage.spiderGatewayConfig,
    );
    return <String, dynamic>{
      'ok': health.ok,
      'protocol': health.protocol,
      'deviceName': health.deviceName,
      'engine': health.engine,
      'supportsNativeSo': health.supportsNativeSo,
      'latencyMs': health.latencyMs,
      'message': health.message,
    };
  }

  Future<Map<String, dynamic>> _rpcSpiderDiscoverLanGateways() async {
    final found = await SpiderGatewayClient.discoverLanGateways();
    return <String, dynamic>{
      'gateways': [
        for (final g in found)
          <String, dynamic>{
            'baseUrl': g.baseUrl,
            'deviceName': g.deviceName,
            'engine': g.engine,
            'supportsNativeSo': g.supportsNativeSo,
            'requiresToken': g.requiresToken,
          },
      ],
    };
  }

  // ---------------------------------------------------------------------------
  // 11. Settings, Cache, Update & Diagnostics
  // ---------------------------------------------------------------------------

  Future<Map<String, dynamic>> _rpcSettingsUpdate(
    Map<String, dynamic> args,
  ) async {
    final prefs = await _ensurePrefs();
    final rawPatch = args['patch'];
    final patch = rawPatch is Map ? _normalizeMap(rawPatch) : args;

    if (patch.containsKey('appThemeMode')) {
      await storage.setAppThemeMode(_str(patch, 'appThemeMode', 'system'));
    }
    if (patch.containsKey('gridDensity')) {
      await storage.setGridDensity(_str(patch, 'gridDensity', 'standard'));
    }
    if (patch.containsKey('cardSubtitleMode')) {
      await storage.setCardSubtitleMode(
        _str(patch, 'cardSubtitleMode', 'remarks'),
      );
    }
    if (patch.containsKey('showHeroBanner')) {
      await storage.setShowHeroBanner(_bool(patch, 'showHeroBanner', true));
    }
    if (patch.containsKey('showContinueWatching')) {
      await storage.setShowContinueWatching(
        _bool(patch, 'showContinueWatching', true),
      );
    }
    if (patch.containsKey('showCuratedDiscovery')) {
      await storage.setShowCuratedDiscovery(
        _bool(patch, 'showCuratedDiscovery', true),
      );
    }
    if (patch.containsKey('preferredQuality')) {
      await storage.setPreferredQuality(
        _str(patch, 'preferredQuality', '4k_netdisk'),
      );
    }
    if (patch.containsKey('defaultAspectMode')) {
      await storage.setDefaultAspectMode(
        _str(patch, 'defaultAspectMode', 'contain'),
      );
    }
    if (patch.containsKey('playSpeed')) {
      await storage.setPlaySpeed(_double(patch, 'playSpeed', 1.0));
    }
    if (patch.containsKey('episodesDescending')) {
      await storage.setEpisodesDescending(
        _bool(patch, 'episodesDescending', false),
      );
    }
    if (patch.containsKey('autoNext')) {
      await storage.setAutoNext(_bool(patch, 'autoNext', true));
    }
    if (patch.containsKey('repeatMode')) {
      await storage.setRepeatMode(_str(patch, 'repeatMode', 'off'));
    }
    if (patch.containsKey('playerAlwaysShowClock')) {
      await storage.setPlayerAlwaysShowClock(
        _bool(patch, 'playerAlwaysShowClock', false),
      );
    }
    if (patch.containsKey('singleClickPlayPause')) {
      await storage.setSingleClickPlayPause(
        _bool(patch, 'singleClickPlayPause', true),
      );
    }
    if (patch.containsKey('autoMountEmbeddedSubtitles')) {
      await storage.setAutoMountEmbeddedSubtitles(
        _bool(patch, 'autoMountEmbeddedSubtitles', true),
      );
    }
    if (patch.containsKey('favoriteUpdateCheckEnabled')) {
      await storage.setFavoriteUpdateCheckEnabled(
        _bool(patch, 'favoriteUpdateCheckEnabled', true),
      );
    }
    if (patch.containsKey('historyCrossSourceMerge')) {
      await storage.setHistoryCrossSourceMerge(
        _bool(patch, 'historyCrossSourceMerge', true),
      );
      emitEvent('historyChanged', <String, dynamic>{
        'history': _serializeHistory(),
      });
    }
    if (patch.containsKey('nextEpisodePrebufferEnabled')) {
      await storage.setNextEpisodePrebufferEnabled(
        _bool(patch, 'nextEpisodePrebufferEnabled', false),
      );
    }
    if (patch.containsKey('nextEpisodePrebufferTriggerSec')) {
      await storage.setNextEpisodePrebufferTriggerSec(
        _int(patch, 'nextEpisodePrebufferTriggerSec', 45),
      );
    }
    if (patch.containsKey('nextEpisodePrebufferMaxMb')) {
      await storage.setNextEpisodePrebufferMaxMb(
        _int(patch, 'nextEpisodePrebufferMaxMb', 8),
      );
    }
    if (patch.containsKey('skipIntroSec')) {
      await storage.setSkipIntroSec(_int(patch, 'skipIntroSec', 0));
    }
    if (patch.containsKey('skipOutroSec')) {
      await storage.setSkipOutroSec(_int(patch, 'skipOutroSec', 0));
    }
    if (patch.containsKey('hlsAdStripEnabled')) {
      await storage.setHlsAdStripEnabled(
        _bool(patch, 'hlsAdStripEnabled', true),
      );
    }
    if (patch.containsKey('diskCacheMaxMb')) {
      await storage.setDiskCacheMaxMb(_int(patch, 'diskCacheMaxMb', 512));
    }
    if (patch.containsKey('macosVideoSyncMode')) {
      await storage.setMacosVideoSyncMode(
        MacosVideoSyncMode.fromId(_str(patch, 'macosVideoSyncMode', 'auto')),
      );
    }
    if (patch.containsKey('macosVideoSyncTscale')) {
      await storage.setMacosVideoSyncTscale(
        MacosVideoSyncTscale.fromId(
          _str(patch, 'macosVideoSyncTscale', 'oversample'),
        ),
      );
    }
    if (patch.containsKey('anime4kPreset')) {
      final preset = Anime4kPreset.fromId(_str(patch, 'anime4kPreset', 'off'));
      await prefs.setString(Anime4kController.prefKeyPreset, preset.id);
      await prefs.setBool(keyAnime4kDefaultOffMigratedV071, true);
    }
    if (patch.containsKey('liveAutoCategorize')) {
      await storage.setLiveAutoCategorize(
        _bool(patch, 'liveAutoCategorize', true),
      );
    }
    if (patch.containsKey('liveHideUnreachable')) {
      await storage.setLiveHideUnreachable(
        _bool(patch, 'liveHideUnreachable', false),
      );
    }

    return <String, dynamic>{
      'settings': _serializeSettings(prefs),
      'cacheStats': await _serializeCacheStats(),
    };
  }

  Future<Map<String, dynamic>> _rpcTmdbGetConfig() async {
    return _serializeTmdbConfig(includeRawKey: true);
  }

  Future<Map<String, dynamic>> _rpcTmdbSaveConfig(
    Map<String, dynamic> args,
  ) async {
    if (args.containsKey('enabled') && args['enabled'] != null) {
      await storage.setTmdbEnabled(_bool(args, 'enabled', true));
    }
    if (_bool(args, 'clearApiKey', false)) {
      await storage.setTmdbApiKey('');
    } else if (args.containsKey('apiKey') && args['apiKey'] != null) {
      await storage.setTmdbApiKey(_str(args, 'apiKey').trim());
    }
    if (args.containsKey('apiBaseUrl') && args['apiBaseUrl'] != null) {
      await storage.setTmdbApiBaseUrl(_str(args, 'apiBaseUrl').trim());
    }
    if (args.containsKey('imageBaseUrl') && args['imageBaseUrl'] != null) {
      await storage.setTmdbImageBaseUrl(_str(args, 'imageBaseUrl').trim());
    }
    if (args.containsKey('language') && args['language'] != null) {
      await storage.setTmdbLanguage(_str(args, 'language', 'zh-CN').trim());
    }
    _syncTmdbRuntimeConfig();
    final apiHost = Uri.tryParse(TmdbArtworkService.currentConfig.normalizedApiBaseUrl)?.host ?? '';
    final imgHost = Uri.tryParse(TmdbArtworkService.currentConfig.normalizedImageBaseUrl)?.host ?? '';
    TmdbArtworkService.clearHostCircuit(apiHost);
    TmdbArtworkService.clearHostCircuit(imgHost);
    emitEvent('favoritesUpdated', <String, dynamic>{
      'favorites': _serializeFavorites(),
    });
    emitEvent('historyUpdated', <String, dynamic>{
      'history': _serializeHistory(),
    });
    emitEvent('favoriteUpdatesChanged', <String, dynamic>{
      'updates': _serializeFavoriteUpdates(),
    });
    return _serializeTmdbConfig(includeRawKey: true);
  }

  Future<Map<String, dynamic>> _rpcTmdbTestConnection(
    Map<String, dynamic> args,
  ) async {
    final incomingApiKey = _optStr(args, 'apiKey')?.trim();
    final effectiveApiKey = (incomingApiKey != null && incomingApiKey.isNotEmpty)
        ? incomingApiKey
        : storage.tmdbApiKey;
    final incomingApiBase = _optStr(args, 'apiBaseUrl')?.trim();
    final effectiveApiBase =
        (args.containsKey('apiBaseUrl') && incomingApiBase != null)
            ? incomingApiBase
            : storage.tmdbApiBaseUrl;
    final incomingImageBase = _optStr(args, 'imageBaseUrl')?.trim();
    final effectiveImageBase =
        (args.containsKey('imageBaseUrl') && incomingImageBase != null)
            ? incomingImageBase
            : storage.tmdbImageBaseUrl;
    final incomingLang = _optStr(args, 'language')?.trim();
    final effectiveLang = (incomingLang != null && incomingLang.isNotEmpty)
        ? incomingLang
        : storage.tmdbLanguage;

    final cfg = TmdbConfig(
      enabled: true,
      apiKey: effectiveApiKey,
      apiBaseUrl: effectiveApiBase,
      imageBaseUrl: effectiveImageBase,
      language: effectiveLang,
    );
    return TmdbArtworkService.instance.testConnection(cfg);
  }

  Future<Map<String, dynamic>> _rpcTmdbResolvePoster(
    Map<String, dynamic> args,
  ) async {
    final title = _str(args, 'title').trim();
    final year = _str(args, 'year').trim();
    final preferTv = _optBool(args, 'preferTv');
    if (title.isEmpty) {
      return const <String, dynamic>{
        'found': false,
        'posterUrl': '',
        'backdropUrl': '',
        'landscapePosterUrl': '',
        'effectiveLandscapeUrl': '',
        'title': '',
        'year': '',
        'overview': '',
        'rating': null,
        'mediaType': '',
        'tmdbId': 0,
      };
    }
    final match = await TmdbArtworkService.instance.resolveArtwork(
      title,
      year: year,
      preferTv: preferTv,
      fetchLandscapePoster: true,
    );
    if (match == null) {
      return const <String, dynamic>{
        'found': false,
        'posterUrl': '',
        'backdropUrl': '',
        'landscapePosterUrl': '',
        'effectiveLandscapeUrl': '',
        'title': '',
        'year': '',
        'overview': '',
        'rating': null,
        'mediaType': '',
        'tmdbId': 0,
      };
    }
    return <String, dynamic>{
      'found': true,
      'posterUrl': match.posterUrl,
      'backdropUrl': match.backdropUrl,
      'landscapePosterUrl': match.landscapePosterUrl,
      'effectiveLandscapeUrl': match.effectiveLandscapeUrl,
      'title': match.title,
      'year': match.year,
      'overview': match.overview,
      'rating': match.voteAverage,
      'mediaType': match.mediaType,
      'tmdbId': match.tmdbId,
    };
  }

  Future<Map<String, dynamic>> _rpcTmdbClearCache() async {
    await TmdbArtworkService.instance.clearCache();
    return <String, dynamic>{
      'success': true,
      'cacheCount': TmdbArtworkService.instance.cacheEntryCount,
    };
  }

  Future<Map<String, dynamic>> _rpcCacheClear(Map<String, dynamic> args) async {
    final scope = _str(args, 'scope', 'all').trim().toLowerCase();
    if (scope == 'disk' || scope == 'media' || scope == 'all') {
      _prebufferedEpisodeCache.clear();
      try {
        await DiskBlockCache.instance.clear();
      } catch (_) {}
    }
    if (scope == 'detail' || scope == 'all') {
      _prebufferedEpisodeCache.clear();
      client.clearDetailCache();
      await storage.clearCachedSiteHomes();
      _embyHeaderCache.clear();
    }
    if (scope == 'poster' || scope == 'all') {
      try {
        await TmdbArtworkService.instance.clearCache();
      } catch (_) {}
      try {
        await StylizedClearLogoService.instance.clearCache(
          deleteDiskFiles: true,
        );
      } catch (_) {}
      for (final sub in const [
        'marco_native_poster_v1',
        'marco_poster_cache_v7',
        'marco_poster_cache_v6',
      ]) {
        try {
          final d = Directory(
            '${Directory.systemTemp.path}${Platform.pathSeparator}$sub',
          );
          if (await d.exists()) {
            await d.delete(recursive: true);
          }
        } catch (_) {}
      }
    }
    if (scope == 'search' || scope == 'all') {
      await storage.clearSearchHistory(forPrivate: _privateUnlocked);
    }
    return <String, dynamic>{
      'cacheStats': await _serializeCacheStats(),
    };
  }

  Future<Map<String, dynamic>> _rpcUpdateCheck() async {
    final update = await AppUpdate.check(
      platform: 'macos',
      client: _updateHttpClient,
    );
    _lastCheckedUpdate = update;
    final cmp = AppUpdate.compareVersions(update.version, _appVersion);
    return <String, dynamic>{
      'currentVersion': _appVersion,
      'remoteVersion': update.version,
      'hasUpdate': cmp > 0,
      'isLocalNewer': cmp < 0,
      'notes': update.notes,
      'downloadUrl': update.macosUrl?.toString() ?? '',
      'releaseUrl': update.releaseUrl?.toString() ?? '',
      'sizeBytes': update.size ?? 0,
      'checksum': update.checksum ?? '',
      'packageFileName': update.packageFileName ?? '',
    };
  }

  static const String _keyMacosRemoteNoticeCache =
      'macos_remote_notice_cached_blocking_v1';
  static const String _keyMacosRemoteNoticeDismissed =
      'macos_remote_notice_dismissed_ids_v1';
  final RemoteNoticeService _remoteNoticeService = RemoteNoticeService();

  int _parsedBuildNumber() => int.tryParse(_buildNumber.trim()) ?? 0;

  Future<Map<String, dynamic>> _rpcRemoteNoticeCached() async {
    final prefs = await _ensurePrefs();
    final raw = prefs.getString(_keyMacosRemoteNoticeCache);
    if (raw == null || raw.trim().isEmpty) {
      return <String, dynamic>{'hasCache': false, 'blocking': null};
    }
    final resolved = RemoteNoticeService.resolveCachedBlocking(
      rawCachedJson: raw,
      platform: 'macos',
      currentVersion: _appVersion,
      currentBuild: _parsedBuildNumber(),
    );
    if (resolved == null) {
      await prefs.remove(_keyMacosRemoteNoticeCache);
      return <String, dynamic>{'hasCache': true, 'blocking': null};
    }
    return <String, dynamic>{'hasCache': true, 'blocking': resolved.toJson()};
  }

  Future<Map<String, dynamic>> _rpcRemoteNoticeCheck() async {
    final prefs = await _ensurePrefs();
    final dismissed = RemoteNoticeService.decodeDismissedIds(
      prefs.getStringList(_keyMacosRemoteNoticeDismissed),
    );
    final buildNum = _parsedBuildNumber();
    try {
      final eval = await _remoteNoticeService.fetchAndEvaluate(
        platform: 'macos',
        currentVersion: _appVersion,
        currentBuild: buildNum,
        dismissedIds: dismissed,
      );
      if (eval.blockingNotice != null) {
        final blocking = eval.blockingNotice!;
        if (blocking.cacheOffline) {
          final encoded = RemoteNoticeService.encodeCachedBlocking(
            notice: blocking,
            cachedVersion: _appVersion,
            cachedBuild: buildNum,
          );
          await prefs.setString(_keyMacosRemoteNoticeCache, encoded);
        } else {
          await prefs.remove(_keyMacosRemoteNoticeCache);
        }
        return <String, dynamic>{
          'ok': true,
          'blocking': blocking.toJson(),
          'dismissible': null,
          'error': null,
        };
      }
      await prefs.remove(_keyMacosRemoteNoticeCache);
      return <String, dynamic>{
        'ok': true,
        'blocking': null,
        'dismissible': eval.dismissibleNotice?.toJson(),
        'error': null,
      };
    } catch (e) {
      return <String, dynamic>{
        'ok': false,
        'blocking': null,
        'dismissible': null,
        'error': e.toString(),
      };
    }
  }

  Future<Map<String, dynamic>> _rpcRemoteNoticeDismiss(
      Map<String, dynamic> args) async {
    final id = (args['id'] ?? '').toString().trim();
    if (id.isNotEmpty) {
      final prefs = await _ensurePrefs();
      final updated = RemoteNoticeService.appendDismissedId(
        id,
        prefs.getStringList(_keyMacosRemoteNoticeDismissed),
      );
      await prefs.setStringList(_keyMacosRemoteNoticeDismissed, updated);
    }
    return <String, dynamic>{'ok': true};
  }

  Future<Map<String, dynamic>> _rpcUpdateDownload() async {
    final update = _lastCheckedUpdate ??
        await AppUpdate.check(platform: 'macos', client: _updateHttpClient);
    _lastCheckedUpdate = update;
    final dir = await _resolveDownloadsDirectory();
    _activeUpdateCancel?.cancel();
    final cancellation = UpdateCancellation();
    _activeUpdateCancel = cancellation;
    var lastEmitMs = 0;

    try {
      final file = await update.downloadMacos(
        directory: dir,
        cancellation: cancellation,
        client: _updateHttpClient,
        onProgress: (received, total) {
          final now = DateTime.now().millisecondsSinceEpoch;
          if (now - lastEmitMs < 150 && received < total) return;
          lastEmitMs = now;
          final progress = total > 0 ? (received / total).clamp(0.0, 1.0) : 0.0;
          emitEvent('updateDownloadProgress', <String, dynamic>{
            'progress': progress,
            'receivedBytes': received,
            'totalBytes': total,
          });
        },
      );

      final finalBytes = update.size ?? await file.length();
      emitEvent('updateDownloadProgress', <String, dynamic>{
        'progress': 1.0,
        'receivedBytes': finalBytes,
        'totalBytes': finalBytes,
      });

      return <String, dynamic>{'filePath': file.path};
    } finally {
      if (identical(_activeUpdateCancel, cancellation)) {
        _activeUpdateCancel = null;
      }
    }
  }

  Future<Map<String, dynamic>> _rpcDiagnosticsExport() async {
    final bundle = await AppLog.generateDiagnosticsBundle(
      storage: storage,
      currentAppVersion: _appVersion,
    );
    final dir = await _resolveDiagnosticsDirectory();
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    final ts = DateTime.now().millisecondsSinceEpoch;
    final file = File(
      '${dir.path}${Platform.pathSeparator}marco-movie-diagnostics-$ts.txt',
    );
    await file.writeAsString(bundle, flush: true);

    try {
      if (_revealInFinderFn != null) {
        await _revealInFinderFn(file);
      } else if (Platform.isMacOS) {
        await const DefaultMacosWindowPlatformAdapter()
            .revealInFinder(file.path);
      }
    } catch (_) {}

    final preview =
        bundle.length > 2000 ? bundle.substring(0, 2000) : bundle;
    return <String, dynamic>{
      'filePath': file.path,
      'preview': preview,
    };
  }

  Future<Directory> _resolveDownloadsDirectory() async {
    if (_downloadsDirResolver != null) {
      return _downloadsDirResolver();
    }
    try {
      final dl = await getDownloadsDirectory();
      if (dl != null) return dl;
    } catch (_) {}
    final fallback = Directory(
      '${storage.dataDirectory.path}${Platform.pathSeparator}updates',
    );
    if (!await fallback.exists()) {
      await fallback.create(recursive: true);
    }
    return fallback;
  }

  Future<Directory> _resolveDiagnosticsDirectory() async {
    if (_downloadsDirResolver != null) {
      return _downloadsDirResolver();
    }
    try {
      final dl = await getDownloadsDirectory();
      if (dl != null) return dl;
    } catch (_) {}
    final fallback = Directory(
      '${storage.dataDirectory.path}${Platform.pathSeparator}diagnostics',
    );
    if (!await fallback.exists()) {
      await fallback.create(recursive: true);
    }
    return fallback;
  }

  // ---------------------------------------------------------------------------
  // Domain Lookup & Visibility Helpers
  // ---------------------------------------------------------------------------

  List<SubscriptionEntry> _visibleSubscriptions() {
    final all = storage.getSubscriptions();
    if (_privateUnlocked) return all;
    return all.where((s) => !s.isEffectivelyPrivate).toList(growable: false);
  }

  bool _isTvBoxConfigPseudoSite(CmsSite s) => RegExp(
        r'^csp_(?:.*config.*|mypan.*)$',
        caseSensitive: false,
      ).hasMatch(s.api.trim());

  List<CmsSite> _visibleSites() {
    final cfg = storage.loadSavedConfig();
    if (cfg == null) return const <CmsSite>[];
    final raw = _privateUnlocked
        ? cfg.privateSupportedSites
        : cfg.publicSupportedSites;
    final hasNonUtility =
        raw.any((s) => !CspBridge.isPickerHiddenUtilitySite(s));
    if (!hasNonUtility) return raw;
    final currentKey =
        _privateUnlocked ? _selectedPrivateSiteKey : storage.selectedSiteKey;
    return raw
        .where(
          (s) =>
              !CspBridge.isPickerHiddenUtilitySite(s) || s.key == currentKey,
        )
        .toList(growable: false);
  }

  List<LiveSource> _visibleLives() {
    final cfg = storage.loadSavedConfig();
    if (cfg == null) return const <LiveSource>[];
    return _privateUnlocked ? cfg.privateSupportedLives : cfg.publicSupportedLives;
  }

  List<CmsDepot> _visibleDepots() {
    final cfg = storage.loadSavedConfig();
    if (!_privateUnlocked) {
      return cfg?.depots ?? const <CmsDepot>[];
    }
    final out = <CmsDepot>[];
    final seen = <String>{};
    for (final sub in storage.getSubscriptions()) {
      if (!sub.enabled || !sub.isEffectivelyPrivate) continue;
      for (final d in sub.depots) {
        if (seen.add('${sub.id}|${d.url}')) {
          out.add(CmsDepot(name: d.name, url: d.url, subscriptionId: sub.id));
        }
      }
    }
    return out;
  }

  String _effectiveSelectedSiteKey() {
    final visible = _visibleSites();
    if (visible.isEmpty) return '';
    final candidate =
        _privateUnlocked ? _selectedPrivateSiteKey : storage.selectedSiteKey;
    if (candidate.isNotEmpty && visible.any((s) => s.key == candidate)) {
      return candidate;
    }
    final firstSupported = visible.cast<CmsSite?>().firstWhere(
          (s) =>
              s != null &&
              s.supported &&
              !CspBridge.isPickerHiddenUtilitySite(s) &&
              !CspBridge.isMyDriveSite(s) &&
              !_isTvBoxConfigPseudoSite(s),
          orElse: () => visible.cast<CmsSite?>().firstWhere(
                (s) =>
                    s != null &&
                    s.supported &&
                    !CspBridge.isBannerNoticeSite(s),
                orElse: () => visible.cast<CmsSite?>().firstWhere(
                      (s) => s != null && s.supported,
                      orElse: () => visible.first,
                    ),
              ),
        );
    return firstSupported?.key ?? '';
  }

  ({String name, String url}) _effectiveActiveDepotInfo() {
    final subs = _visibleSubscriptions().where((s) => s.enabled).toList();
    final activeSite = _resolveActiveSite();
    if (activeSite != null && activeSite.subscriptionId.isNotEmpty) {
      for (final sub in subs) {
        if (sub.id == activeSite.subscriptionId && sub.depots.isNotEmpty) {
          final name = sub.activeDepotName.trim().isNotEmpty
              ? sub.activeDepotName.trim()
              : (sub.depots
                      .cast<CmsDepot?>()
                      .firstWhere((d) => d?.url == sub.url, orElse: () => null)
                      ?.name ??
                  '');
          return (name: name, url: sub.url);
        }
      }
    }
    for (final sub in subs) {
      if (sub.depots.isNotEmpty) {
        final name = sub.activeDepotName.trim().isNotEmpty
            ? sub.activeDepotName.trim()
            : (sub.depots
                    .cast<CmsDepot?>()
                    .firstWhere((d) => d?.url == sub.url, orElse: () => null)
                    ?.name ??
                '');
        return (name: name, url: sub.url);
      }
    }
    return (name: _privateUnlocked ? '' : storage.activeDepotName, url: '');
  }

  CmsSite? _resolveActiveSite() {
    final key = _effectiveSelectedSiteKey();
    if (key.isEmpty) return null;
    return _findSiteByKey(key);
  }

  CmsSite? _findSiteByKey(String key) {
    if (key.isEmpty) return null;
    final visible = _visibleSites();
    for (final s in visible) {
      if (s.key == key) return s;
    }
    final all = storage.loadSavedConfig()?.sites ?? const <CmsSite>[];
    for (final s in all) {
      if (s.key == key && (_privateUnlocked || !s.isEffectivelyPrivate)) {
        return s;
      }
    }
    return null;
  }

  bool _isSitePrivate(String siteKey) {
    if (siteKey.isEmpty) return false;
    final all = storage.loadSavedConfig()?.sites ?? const <CmsSite>[];
    return all.any((s) => s.key == siteKey && s.isEffectivelyPrivate);
  }

  String _liveSourceId(LiveSource live) {
    const prefix = 'standalone_live:';
    if (live.subscriptionId.startsWith(prefix)) {
      return live.subscriptionId.substring(prefix.length);
    }
    final digest = sha256
        .convert(
          utf8.encode(
            '${live.subscriptionId}|${live.name}|${live.url}|${live.origin}',
          ),
        )
        .toString()
        .substring(0, 16);
    return 'sub_$digest';
  }

  ({String id, LiveSource source})? _findLiveSource(String sourceId) {
    final visible = _visibleLives();
    if (visible.isEmpty) return null;
    if (sourceId.isEmpty) {
      return (id: _liveSourceId(visible.first), source: visible.first);
    }
    final cleanRequested = sourceId.startsWith('standalone_live:')
        ? sourceId.substring('standalone_live:'.length)
        : (sourceId.startsWith('standalone:')
            ? sourceId.substring('standalone:'.length)
            : sourceId);
    for (final live in visible) {
      final id = _liveSourceId(live);
      if (id == sourceId || id == cleanRequested) {
        return (id: id, source: live);
      }
    }
    return null;
  }

  static final RegExp _posterInlineHeaderRe =
      RegExp(r'@(Referer|User-Agent|Cookie)=([^@]+)');

  Map<String, String> _extractSyncPosterHeaders(String poster) {
    String cleanUrl = poster.trim();
    if (cleanUrl.isEmpty) return const <String, String>{};
    Map<String, String>? out;
    if (cleanUrl.contains('@')) {
      for (final marker in const ['@Referer=', '@User-Agent=', '@Cookie=']) {
        final idx = cleanUrl.indexOf(marker);
        if (idx > 0) {
          out ??= <String, String>{};
          final tail = cleanUrl.substring(idx);
          cleanUrl = cleanUrl.substring(0, idx).trim();
          for (final token in _posterInlineHeaderRe.allMatches(tail)) {
            final k = token.group(1)?.trim() ?? '';
            final v = token.group(2)?.trim() ?? '';
            if (k.isNotEmpty && v.isNotEmpty) {
              out[k] = v;
            }
          }
          break;
        }
      }
    }
    final uri = Uri.tryParse(cleanUrl);
    final host = uri?.host.toLowerCase() ?? '';
    if (host.endsWith('doubanio.com') || host.endsWith('douban.com')) {
      out ??= <String, String>{};
      out.putIfAbsent('Referer', () => 'https://movie.douban.com/');
      out.putIfAbsent('Cookie', () => 'bid=MarcoMacOS11');
    } else if (host.endsWith('hdslb.com') ||
        host.endsWith('bilibili.com') ||
        host.endsWith('biliimg.com')) {
      out ??= <String, String>{};
      out.putIfAbsent('Referer', () => 'https://www.bilibili.com/');
    } else if (host.endsWith('sinaimg.cn') || host.endsWith('weibo.cn')) {
      out ??= <String, String>{};
      out.putIfAbsent('Referer', () => 'https://weibo.com/');
    }
    return out ?? const <String, String>{};
  }

  Map<String, String>? _resolvePosterHeadersSyncIfPossible(
    String poster, {
    CmsSite? site,
  }) {
    if (poster.isEmpty) return const <String, String>{};
    if (EmbyLibrary.isImage(poster)) {
      final fragment = Uri.tryParse(poster)?.fragment ?? '';
      final account = fragment.length >= 8 ? fragment.substring(8) : '';
      if (account.isNotEmpty && _embyHeaderCache.containsKey(account)) {
        return _embyHeaderCache[account]!;
      }
      return null;
    }
    if (site != null && site.isEmby) {
      final cacheKey = site.api;
      if (_embyHeaderCache.containsKey(cacheKey)) {
        return _embyHeaderCache[cacheKey]!;
      }
      return null;
    }
    return _extractSyncPosterHeaders(poster);
  }

  Future<Map<String, String>> _resolvePosterHeaders(
    String poster, {
    CmsSite? site,
  }) async {
    final syncHeaders = _resolvePosterHeadersSyncIfPossible(poster, site: site);
    if (syncHeaders != null) return syncHeaders;
    if (EmbyLibrary.isImage(poster)) {
      final fragment = Uri.tryParse(poster)?.fragment ?? '';
      final account = fragment.length >= 8 ? fragment.substring(8) : '';
      try {
        final headers = await EmbyLibrary.imageHeaders(poster);
        if (account.isNotEmpty) {
          _embyHeaderCache[account] = headers;
        }
        return headers;
      } catch (_) {
        return const <String, String>{};
      }
    }
    if (site != null && site.isEmby) {
      final cacheKey = site.api;
      try {
        final lib = await EmbyLibrary.open(site);
        final headers = <String, String>{'X-Emby-Token': lib.token};
        _embyHeaderCache[cacheKey] = headers;
        return headers;
      } catch (_) {
        return const <String, String>{};
      }
    }
    return const <String, String>{};
  }

  CmsEpisode _parseEpisode(Map<String, dynamic> map) {
    return CmsEpisode(
      name: _str(map, 'name'),
      url: _str(map, 'url'),
      headers: _strMap(map['headers']),
      externalAudioUrl: _str(map, 'externalAudioUrl'),
      sourceSeasonNumber: _optInt(map, 'sourceSeasonNumber'),
      sourceEpisodeNumber: _optInt(map, 'sourceEpisodeNumber'),
      sourceItemId: _str(map, 'sourceItemId'),
      originalFileName: _str(map, 'originalFileName'),
      directoryPath: _str(map, 'directoryPath'),
    );
  }

  int _parseSizeStringBytes(String raw) {
    final m = RegExp(
      r'([0-9]+(?:\.[0-9]+)?)\s*(B|KB|MB|GB|TB)',
      caseSensitive: false,
    ).firstMatch(raw.trim());
    if (m == null) return 0;
    final val = double.tryParse(m.group(1)!) ?? 0;
    final unit = m.group(2)!.toUpperCase();
    final factor = switch (unit) {
      'KB' => 1024.0,
      'MB' => 1024.0 * 1024.0,
      'GB' => 1024.0 * 1024.0 * 1024.0,
      'TB' => 1024.0 * 1024.0 * 1024.0 * 1024.0,
      _ => 1.0,
    };
    return (val * factor).round();
  }

  int _extractDanmuEpisodeId(String boundEpisodeId) {
    final uri = Uri.tryParse(boundEpisodeId);
    final ep = uri?.queryParameters['ep'];
    if (ep != null && ep.isNotEmpty) {
      return int.tryParse(ep) ?? 0;
    }
    return int.tryParse(boundEpisodeId) ?? 0;
  }

  // ---------------------------------------------------------------------------
  // DTO Serializers (100% Verbatim Match with MarcoNativeModels.swift)
  // ---------------------------------------------------------------------------

  ({String ackVersion, bool acknowledged}) _readOfficialNoticeState(
    SharedPreferences prefs,
  ) {
    final rawAck = prefs.get(keyOfficialNoticeAckVersion);
    if (rawAck is String) {
      final trimmed = rawAck.trim();
      final acknowledged =
          trimmed == _appVersion || (trimmed.isNotEmpty && trimmed != '0');
      return (ackVersion: trimmed, acknowledged: acknowledged);
    }
    if (rawAck is int && rawAck >= 1) {
      return (ackVersion: _appVersion, acknowledged: true);
    }
    if (rawAck is bool && rawAck) {
      return (ackVersion: _appVersion, acknowledged: true);
    }
    return (ackVersion: '', acknowledged: false);
  }

  Future<Map<String, dynamic>> _buildAppSnapshot() async {
    final prefs = await _ensurePrefs();
    final danmuSettings = await DanmuPrefs.load(prefs: prefs);
    final cacheStats = await _serializeCacheStats();
    final removedEntries =
        storage.getRemovedSiteEntries(privateMode: _privateUnlocked);
    final noticeState = _readOfficialNoticeState(prefs);
    final activeDepot = _effectiveActiveDepotInfo();

    return <String, dynamic>{
      'appVersion': _appVersion,
      'buildNumber': _buildNumber,
      'officialNoticeAckVersion': noticeState.ackVersion,
      'officialNoticeAcknowledged': noticeState.acknowledged,
      'selectedSiteKey': _effectiveSelectedSiteKey(),
      'activeDepotName': activeDepot.name,
      'activeDepotUrl': activeDepot.url,
      'settings': _serializeSettings(prefs),
      'subscriptions':
          _visibleSubscriptions().map(_serializeSubscription).toList(),
      'depots': _visibleDepots().map(_serializeDepot).toList(),
      'sites': _visibleSites().map(_serializeSite).toList(),
      'removedSiteKeys': [for (final r in removedEntries) r.site.key],
      'lives': _visibleLives().map(_serializeLiveSource).toList(),
      'favorites': _serializeFavorites(),
      'favoriteUpdates': _serializeFavoriteUpdates(),
      'history': _serializeHistory(),
      'downloads': _serializeDownloads(),
      'searchHistory': storage.getSearchHistory(forPrivate: _privateUnlocked),
      'netdiskStatus': _serializeNetdiskStatus(),
      'driveOrder': storage.driveOrder,
      'syncConfig': _serializeSyncConfig(),
      'danmuSettings': _serializeDanmuSettings(danmuSettings),
      'spiderStatus': _serializeSpiderStatus(),
      'privacyStatus': <String, dynamic>{
        'hasPin': storage.hasPrivacyPassword,
        'unlocked': _privateUnlocked,
      },
      'cacheStats': cacheStats,
      'tmdbConfig': _serializeTmdbConfig(includeRawKey: false),
    };
  }

  String _maskSecret(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return '';
    if (trimmed.length <= 4) return '••••';
    if (trimmed.length <= 10) {
      return '${trimmed.substring(0, 2)}••••${trimmed.substring(trimmed.length - 2)}';
    }
    return '${trimmed.substring(0, 4)}••••${trimmed.substring(trimmed.length - 4)}';
  }

  // ---------------------------------------------------------------------------
  // 7b. Online Subtitle Search & Download Staging
  // ---------------------------------------------------------------------------

  Map<String, dynamic> _serializeOnlineSubtitleConfig() => <String, dynamic>{
        'hasAssrtToken': storage.assrtToken.isNotEmpty,
        'assrtTokenMasked': _maskSecret(storage.assrtToken),
        'hasOpenSubtitlesKey': storage.openSubtitlesApiKey.isNotEmpty,
        'openSubtitlesKeyMasked': _maskSecret(storage.openSubtitlesApiKey),
      };

  Future<Map<String, dynamic>> _rpcSubtitleOnlineConfigGet() async {
    return _serializeOnlineSubtitleConfig();
  }

  Future<Map<String, dynamic>> _rpcSubtitleOnlineConfigSave(
    Map<String, dynamic> args,
  ) async {
    if (_bool(args, 'clearAssrtToken', false)) {
      await storage.setAssrtToken('');
    } else if (args.containsKey('assrtToken')) {
      final token = _str(args, 'assrtToken').trim();
      if (token.isNotEmpty) {
        await storage.setAssrtToken(token);
      }
    }
    if (_bool(args, 'clearOpenSubtitlesKey', false)) {
      await storage.setOpenSubtitlesApiKey('');
    } else if (args.containsKey('openSubtitlesApiKey')) {
      final key = _str(args, 'openSubtitlesApiKey').trim();
      if (key.isNotEmpty) {
        await storage.setOpenSubtitlesApiKey(key);
      }
    }
    return _serializeOnlineSubtitleConfig();
  }

  Future<Map<String, dynamic>> _rpcSubtitleOnlineSearch(
    Map<String, dynamic> args,
  ) async {
    final query = _str(args, 'query');
    final manualQuery = _bool(args, 'manualQuery', false);
    final res = await OnlineSubtitleService.search(
      query: query,
      manualQuery: manualQuery,
      assrtToken: storage.assrtToken,
      openSubtitlesApiKey: storage.openSubtitlesApiKey,
    );
    return res.toJson();
  }

  Future<Map<String, dynamic>> _rpcSubtitleOnlineDownload(
    Map<String, dynamic> args,
  ) async {
    final provider = _str(args, 'provider').trim();
    final id = _str(args, 'id').trim();
    final title = _str(args, 'title').trim();
    final language = _str(args, 'language').trim();
    final format = _str(args, 'format', 'SRT').trim();
    if (provider.isEmpty || id.isEmpty) {
      throw const _RpcException('invalid_args', '缺少在线字幕候选参数');
    }
    final cacheDir = await getTemporaryDirectory();
    final staged = await OnlineSubtitleService.downloadAndStage(
      candidate: OnlineSubtitleCandidate(
        provider: provider,
        id: id,
        title: title,
        language: language,
        format: format,
      ),
      cacheDir: cacheDir,
      assrtToken: storage.assrtToken,
      openSubtitlesApiKey: storage.openSubtitlesApiKey,
      privateSession: _privateUnlocked,
    );
    return staged.toJson();
  }

  // ---------------------------------------------------------------------------
  // 7c. Multi-Platform Ratings & Weekly Follow Calendar
  // ---------------------------------------------------------------------------

  Map<String, dynamic> _serializeTrackingConfig() => <String, dynamic>{
        'hasMdblistKey': storage.mdblistApiKey.isNotEmpty,
        'mdblistKeyMasked': _maskSecret(storage.mdblistApiKey),
        'bangumiUsername': storage.bangumiUsername,
        'hasBangumiToken': storage.bangumiToken.isNotEmpty,
        'bangumiTokenMasked': _maskSecret(storage.bangumiToken),
        'hasTraktClientId': storage.traktClientId.isNotEmpty,
        'traktClientIdMasked': _maskSecret(storage.traktClientId),
        'hasTraktToken': storage.traktToken.isNotEmpty,
        'traktTokenMasked': _maskSecret(storage.traktToken),
      };

  Future<Map<String, dynamic>> _rpcTrackingConfigGet() async {
    return _serializeTrackingConfig();
  }

  Future<Map<String, dynamic>> _rpcTrackingConfigSave(
    Map<String, dynamic> args,
  ) async {
    if (_bool(args, 'clearMdblistKey', false)) {
      await storage.setMdblistApiKey('');
    } else if (args.containsKey('mdblistApiKey')) {
      final k = _str(args, 'mdblistApiKey').trim();
      if (k.isNotEmpty) await storage.setMdblistApiKey(k);
    }
    if (args.containsKey('bangumiUsername')) {
      await storage.setBangumiUsername(_str(args, 'bangumiUsername'));
    }
    if (_bool(args, 'clearBangumiToken', false)) {
      await storage.setBangumiToken('');
    } else if (args.containsKey('bangumiToken')) {
      final t = _str(args, 'bangumiToken').trim();
      if (t.isNotEmpty) await storage.setBangumiToken(t);
    }
    if (_bool(args, 'clearTrakt', false)) {
      await storage.setTraktClientId('');
      await storage.setTraktToken('');
    } else {
      if (args.containsKey('traktClientId')) {
        final cid = _str(args, 'traktClientId').trim();
        if (cid.isNotEmpty) await storage.setTraktClientId(cid);
      }
      if (args.containsKey('traktToken')) {
        final tok = _str(args, 'traktToken').trim();
        if (tok.isNotEmpty) await storage.setTraktToken(tok);
      }
    }
    return _serializeTrackingConfig();
  }

  Future<Map<String, dynamic>> _rpcTrackingTestMdblist(
    Map<String, dynamic> args,
  ) async {
    final overrideKey = _str(args, 'mdblistApiKey').trim();
    final key = overrideKey.isNotEmpty ? overrideKey : storage.mdblistApiKey;
    final res = await TrackingRatingService.testMdblistConnectivity(key);
    return <String, dynamic>{
      'ok': res.ok,
      'message': res.message,
      'latencyMs': res.latencyMs,
    };
  }

  Future<Map<String, dynamic>> _rpcTrackingClearMdblistCache() async {
    final cacheDir = await getTemporaryDirectory();
    await TrackingRatingService.clearMdblistCache(cacheDir: cacheDir);
    return const <String, dynamic>{'success': true};
  }

  Future<Map<String, dynamic>> _rpcTrackingLookupRatings(
    Map<String, dynamic> args,
  ) async {
    final title = _str(args, 'title').trim();
    final originalTitle = _str(args, 'originalTitle').trim();
    final year = _str(args, 'year').trim();
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    var tmdbId = _int(args, 'tmdbId', 0);
    var isTv = _bool(args, 'isTv', true);
    var knownTmdb = _double(args, 'knownTmdb', 0);
    final knownDouban = _double(args, 'knownDouban', 0);

    // Enrich tmdbId & knownTmdb from saved scrape override or cached TMDB lookup.
    if (siteKey.isNotEmpty && videoId.isNotEmpty) {
      final ov = storage.getSeriesScrapeOverride(
        siteKey,
        videoId,
        isPrivate: _isSitePrivate(siteKey),
      );
      if (ov != null && ov.source == 'tmdb' && tmdbId <= 0) {
        final rawId = ov.subjectId.trim().replaceFirst(RegExp(r'^(?:tv|movie):'), '');
        tmdbId = int.tryParse(rawId) ?? 0;
        isTv = ov.isTv;
      }
    }
    if ((tmdbId <= 0 || knownTmdb <= 0) && title.isNotEmpty) {
      var tmdbMatch = TmdbArtworkService.instance.peekCachedArtwork(
        title: title,
        year: year,
        preferTv: isTv,
      );
      if (tmdbMatch == null && TmdbArtworkService.currentConfig.isConfigured) {
        try {
          tmdbMatch = await TmdbArtworkService.instance
              .resolveArtwork(
                title,
                year: year,
                preferTv: isTv ? true : null,
                fetchLandscapePoster: false,
              )
              .timeout(const Duration(seconds: 4));
        } catch (_) {}
      }
      if (tmdbMatch != null) {
        if (tmdbId <= 0 && tmdbMatch.tmdbId > 0) {
          tmdbId = tmdbMatch.tmdbId;
          isTv = tmdbMatch.mediaType == 'tv';
        }
        final va = tmdbMatch.voteAverage;
        if (knownTmdb <= 0 && va != null && va > 0) {
          knownTmdb = va;
        }
      }
    }

    Directory? cacheDir;
    if (!_privateUnlocked) {
      try {
        cacheDir = await getTemporaryDirectory();
      } catch (_) {}
    }

    final rating = await TrackingRatingService.lookupRatings(
      rawTitle: title,
      originalTitle: originalTitle,
      year: year,
      tmdbId: tmdbId,
      isTv: isTv,
      knownTmdb: knownTmdb,
      knownDouban: knownDouban,
      mdblistApiKey: storage.mdblistApiKey,
      bangumiToken: storage.bangumiToken,
      cacheDir: cacheDir,
    );
    return rating.toJson();
  }

  Future<Map<String, dynamic>> _rpcTrackingFetchCalendar(
    Map<String, dynamic> args,
  ) async {
    final forceRefresh = _bool(args, 'forceRefresh', false);
    final baseEntries = await TrackingRatingService.fetchFollowCalendar(
      bangumiUsername: storage.bangumiUsername,
      bangumiToken: storage.bangumiToken,
      traktClientId: storage.traktClientId,
      traktToken: storage.traktToken,
      forceRefresh: forceRefresh,
    );
    final merged = _privateUnlocked
        ? baseEntries
        : TrackingRatingService.mergeWithFavorites(
            baseEntries: baseEntries,
            favorites: storage.getFavorites(forPrivate: false),
            updateRecords: storage.getFavoriteUpdateRecords(),
          );
    return <String, dynamic>{
      'todayWeekday': DateTime.now().weekday,
      'entries': [
        for (final e in merged)
          <String, dynamic>{
            ...e.toJson(),
            'posterUrl': rewriteTmdbImageUrlToActiveMirror(
              e.posterUrl,
              preferLandscape: false,
            ),
          },
      ],
    };
  }

  Map<String, dynamic> _serializeTmdbConfig({bool includeRawKey = false}) {
    return <String, dynamic>{
      'enabled': storage.tmdbEnabled,
      'apiKey': includeRawKey ? storage.tmdbApiKey : '',
      'apiKeyMasked': _maskSecret(storage.tmdbApiKey),
      'configured': storage.isTmdbConfigured,
      'apiBaseUrl': storage.tmdbApiBaseUrl,
      'imageBaseUrl': storage.tmdbImageBaseUrl,
      'language': storage.tmdbLanguage,
      'cacheCount': TmdbArtworkService.instance.cacheEntryCount,
    };
  }

  Map<String, dynamic> _serializeDepot(CmsDepot d) => <String, dynamic>{
        'name': d.name,
        'url': d.url,
        'subscriptionId': d.subscriptionId,
      };

  Map<String, dynamic> _serializeSubscription(SubscriptionEntry s) =>
      <String, dynamic>{
        'id': s.id,
        'name': s.name,
        'url': s.url,
        'group': s.group,
        'format': s.format,
        'isPrivate': s.isEffectivelyPrivate,
        'enabled': s.enabled,
        'siteCount': s.siteCount,
        'liveCount': s.liveCount,
        'updatedAt': s.updatedAt,
        'warehouseUrl': s.warehouseUrl,
        'activeDepotName': s.activeDepotName,
        'depots': [
          for (final d in s.depots)
            _serializeDepot(
              CmsDepot(name: d.name, url: d.url, subscriptionId: s.id),
            ),
        ],
      };

  Map<String, dynamic> _serializeSite(CmsSite s) => <String, dynamic>{
        'key': s.key,
        'name': s.name,
        'type': s.type,
        'api': s.api,
        'group': s.group,
        'searchable': s.searchable,
        'supported': s.supported,
        'canBrowse': s.canBrowse,
        'isPrivate': s.isEffectivelyPrivate,
        'isEmby': s.isEmby,
        'isCatPaw': s.isCatPaw,
        'isDrpy': s.isDrpySource,
        'isPython': s.isPythonSource,
        'subscriptionId': s.subscriptionId,
        'capabilityStatus': s.capabilityStatus,
        'unsupportedReason': s.unsupportedReason,
        'playbackHint': s.playbackHint,
      };

  Map<String, dynamic> _serializeCategory(CmsCategory c) => <String, dynamic>{
        'id': c.id,
        'name': c.name,
        'parentId': c.parentId,
      };

  Map<String, dynamic> _serializeEpisode(
    CmsEpisode e, {
    ScrapedEpisodeInfo? scraped,
    EpisodeManualCalibration? calibration,
  }) =>
      <String, dynamic>{
        'name': e.name,
        'url': e.url,
        'headers': e.headers,
        'externalAudioUrl': e.externalAudioUrl,
        'sourceSeasonNumber': e.sourceSeasonNumber,
        'sourceEpisodeNumber': e.sourceEpisodeNumber,
        'sourceItemId': e.sourceItemId,
        'originalFileName': e.originalFileName,
        'directoryPath': e.directoryPath,
        'cloudProvider': e.cloudProvider ?? '',
        if (scraped != null) ...<String, dynamic>{
          'stableKey': scraped.stableKey,
          'scrapedSeasonNumber': scraped.seasonNumber,
          'scrapedEpisodeNumber': scraped.resolvedEpisodeNumber,
          'isSpecial': scraped.isSpecial,
          'specialTag': scraped.specialTag,
          'recognitionStatus': scraped.status.name,
          'displayLabel': scraped.displayLabel,
          'formattedSeasonEpisode': scraped.formattedSeasonEpisode,
          'evidenceSource': scraped.evidenceSource,
          'hasManualOverride': scraped.hasManualOverride,
        },
        if (calibration != null) ...<String, dynamic>{
          'calibratedWorkTitle': calibration.workTitle,
          'calibratedEpisodeTitle': calibration.episodeTitle,
          'calibratedEpisodeSummary': calibration.episodeSummary,
          'calibratedEpisodeCoverUrl': calibration.episodeCoverUrl,
        },
      };

  Map<String, dynamic> _serializeLine(
    CmsLine l, {
    String seriesTitle = '',
    SeriesScrapeOverride? scrapeOverride,
  }) {
    if (l.episodes.isEmpty) {
      return <String, dynamic>{
        'name': l.name,
        'episodes': const <Map<String, dynamic>>[],
        'hasMissingNumbers': false,
        'missingEpisodeNumbers': const <int>[],
        'sourceOrderScrambled': false,
      };
    }
    final effectiveTitle = (scrapeOverride != null &&
            scrapeOverride.matchedTitle.trim().isNotEmpty)
        ? scrapeOverride.matchedTitle.trim()
        : seriesTitle;
    final calibs = scrapeOverride?.episodeCalibrations ?? const {};
    final scrape = SeriesScraper.scrapeLineEpisodes(
      l.episodes,
      seriesTitle: effectiveTitle,
      episodeOffset: scrapeOverride?.episodeOffset ?? 0,
      manualOverrides: scrapeOverride?.episodeNumberOverrides ?? const {},
      episodeCalibrations: calibs,
    );
    final missingNums = scrape.missingEpisodeNumbers;
    return <String, dynamic>{
      'name': l.name,
      'hasMissingNumbers': missingNums.isNotEmpty || scrape.hasMissingNumbers,
      'missingEpisodeNumbers': missingNums,
      'sourceOrderScrambled': scrape.sourceOrderScrambled,
      'episodes': [
        for (var i = 0; i < l.episodes.length; i++)
          _serializeEpisode(
            l.episodes[i],
            scraped: scrape.infoForOriginalIndex(i),
            calibration: calibs[scrape.infoForOriginalIndex(i)?.stableKey ?? ''] ??
                calibs[l.episodes[i].name],
          ),
      ],
    };
  }

  Map<String, dynamic> _serializeVideoSync(
    CmsVideo v, {
    required Map<String, String> posterHeaders,
    CmsSite? site,
    String? siteKey,
    String? siteName,
    bool includeLinesAndFusedBadges = false,
    SeriesScrapeOverride? scrapeOverride,
  }) {
    final badgeSources = <String?>[
      v.title,
      v.remarks,
      v.tag,
      if (includeLinesAndFusedBadges) ...[
        for (final line in v.lines) line.name,
        for (final line in v.lines)
          for (final ep in line.episodes.take(3))
            '${ep.name} ${ep.originalFileName} ${ep.url}',
      ],
    ];
    final badges = MediaBadges.fuseBadges(sources: badgeSources)
        .map((b) => b.label)
        .toList(growable: false);

    final isPrivateSite = site?.isEffectivelyPrivate ?? false;
    TmdbArtworkMatch? cachedTmdb;
    if (TmdbArtworkService.currentConfig.isConfigured &&
        v.title.trim().isNotEmpty) {
      cachedTmdb = TmdbArtworkService.instance.peekCachedArtwork(
        title: v.title,
        year: v.year,
        preferTv: TmdbArtworkService.inferPreferTv(v.title, v.remarks, v.tag),
      );
    }
    StylizedHeroArtwork? heroCached;
    if (!isPrivateSite && v.title.trim().isNotEmpty) {
      heroCached = StylizedClearLogoService.instance.peekCached(
        title: v.title,
        year: v.year,
      );
    }
    final effectivePoster = _isMissingOrPlaceholderPoster(v.poster) &&
            cachedTmdb != null &&
            cachedTmdb.posterUrl.isNotEmpty
        ? cachedTmdb.posterUrl
        : v.poster;
    final cleanBackdrop = heroCached?.cleanBackdropUrl ?? '';
    final seasonHintForVideo = TmdbArtworkService.extractSeasonHint(v.title);
    final isSpecificLaterSeason =
        seasonHintForVideo != null && seasonHintForVideo >= 2;
    final tmdbBackdrop = isSpecificLaterSeason
        ? ''
        : (cachedTmdb?.effectiveLandscapeUrl ?? '');
    final effectiveBackdrop = (heroCached != null && heroCached.hasCleanBackdrop)
        ? heroCached.cleanBackdropUrl
        : tmdbBackdrop;

    return <String, dynamic>{
      'id': v.id,
      'siteKey': siteKey ?? site?.key ?? '',
      'siteName': siteName ?? site?.name ?? '',
      'title': v.title,
      'poster': effectivePoster,
      'backdrop': effectiveBackdrop,
      'cleanBackdrop': cleanBackdrop,
      'clearLogoPath': heroCached?.clearLogoDiskPath ?? '',
      'clearLogoUrl': heroCached?.clearLogoUrl ?? '',
      'clearLogoAspect': heroCached?.clearLogoAspectRatio ?? 0.0,
      'posterHeaders': posterHeaders,
      'remarks': v.remarks,
      'year': v.year,
      'area': v.area,
      'actor': v.actor,
      'description': v.description,
      'tag': v.tag,
      'doubanScore': v.doubanScore,
      'rtScore': v.rtScore,
      'lines': [
        for (final l in v.lines)
          _serializeLine(
            l,
            seriesTitle: v.title,
            scrapeOverride: scrapeOverride,
          ),
      ],
      'sourceWarnings': v.sourceWarnings,
      'badges': badges,
    };
  }

  Future<Map<String, dynamic>> _serializeVideo(
    CmsVideo v, {
    CmsSite? site,
    String? siteKey,
    String? siteName,
    bool includeLinesAndFusedBadges = false,
    SeriesScrapeOverride? scrapeOverride,
  }) async {
    final posterHeaders =
        _resolvePosterHeadersSyncIfPossible(v.poster, site: site) ??
            await _resolvePosterHeaders(v.poster, site: site);
    return _serializeVideoSync(
      v,
      posterHeaders: posterHeaders,
      site: site,
      siteKey: siteKey,
      siteName: siteName,
      includeLinesAndFusedBadges: includeLinesAndFusedBadges,
      scrapeOverride: scrapeOverride,
    );
  }

  Future<Map<String, dynamic>> _serializeListing(
    CmsListing listing, {
    CmsSite? site,
  }) async {
    final videos = <Map<String, dynamic>>[];
    for (final v in listing.videos) {
      final syncHeaders =
          _resolvePosterHeadersSyncIfPossible(v.poster, site: site);
      if (syncHeaders != null) {
        videos.add(
          _serializeVideoSync(v, posterHeaders: syncHeaders, site: site),
        );
      } else {
        videos.add(await _serializeVideo(v, site: site));
      }
    }
    return <String, dynamic>{
      'page': listing.page,
      'pageCount': listing.pageCount,
      'videos': videos,
    };
  }

  Map<String, dynamic> _rewritePosterField(Map<String, dynamic> json) {
    final raw = (json['poster'] ?? '').toString().trim();
    if (raw.contains('/t/p/')) {
      final rewritten = rewriteTmdbImageUrlToActiveMirror(
        raw,
        preferLandscape: false,
      );
      if (rewritten != raw) {
        return <String, dynamic>{...json, 'poster': rewritten};
      }
    }
    return json;
  }

  List<Map<String, dynamic>> _serializeFavorites() => storage
      .getFavorites(forPrivate: _privateUnlocked)
      .map((f) => _rewritePosterField(f.toJson()))
      .toList();

  List<Map<String, dynamic>> _serializeFavoriteUpdates() {
    if (_privateUnlocked) return const <Map<String, dynamic>>[];
    return storage
        .getFavoriteUpdateRecords()
        .map((r) => _rewritePosterField(r.toJson()))
        .toList(growable: false);
  }

  Future<Map<String, dynamic>> _rpcCheckFavoriteUpdates(
    Map<String, dynamic> args,
  ) async {
    if (_privateUnlocked) {
      return <String, dynamic>{
        'updates': const <Map<String, dynamic>>[],
        'checkedCount': 0,
        'unreadCount': 0,
      };
    }
    if (_checkingFavoriteUpdates) {
      final existing = storage.getFavoriteUpdateRecords();
      return <String, dynamic>{
        'updates': existing.map((r) => r.toJson()).toList(growable: false),
        'checkedCount': 0,
        'unreadCount': existing.where((r) => r.hasUnreadUpdate).length,
      };
    }
    _checkingFavoriteUpdates = true;
    try {
      final force = _bool(args, 'force', false);
      final favorites = storage.getFavorites(forPrivate: false);
      final existing = storage.getFavoriteUpdateRecords();
      final history = storage.getWatchHistory(forPrivate: false);
      final result = await FavoriteUpdateService.checkFavorites(
        favorites: favorites,
        existingRecords: existing,
        watchHistory: history,
        overrideLookup: (siteKey, videoId) => storage.getSeriesScrapeOverride(
          siteKey,
          videoId,
          isPrivate: false,
        ),
        force: force,
      );
      await storage.saveFavoriteUpdateRecords(result.records);
      final serialized = result.records
          .map((r) => _rewritePosterField(r.toJson()))
          .toList(growable: false);
      emitEvent('favoriteUpdatesChanged', <String, dynamic>{
        'updates': serialized,
      });
      return <String, dynamic>{
        'updates': serialized,
        'checkedCount': result.checkedCount,
        'unreadCount': result.records.where((r) => r.hasUnreadUpdate).length,
      };
    } finally {
      _checkingFavoriteUpdates = false;
    }
  }

  Future<Map<String, dynamic>> _rpcMarkFavoriteUpdateRead(
    Map<String, dynamic> args,
  ) async {
    final siteKey = _str(args, 'siteKey').trim();
    final videoId = _str(args, 'videoId').trim();
    await storage.markFavoriteUpdateRead(siteKey, videoId);
    final serialized = _serializeFavoriteUpdates();
    emitEvent('favoriteUpdatesChanged', <String, dynamic>{
      'updates': serialized,
    });
    return <String, dynamic>{'success': true, 'updates': serialized};
  }

  Future<Map<String, dynamic>> _rpcMarkAllFavoriteUpdatesRead() async {
    await storage.markAllFavoriteUpdatesRead();
    final serialized = _serializeFavoriteUpdates();
    emitEvent('favoriteUpdatesChanged', <String, dynamic>{
      'updates': serialized,
    });
    return <String, dynamic>{'success': true, 'updates': serialized};
  }

  List<WatchHistoryEntry> _activeSpaceWatchHistory() {
    if (!_privateUnlocked) {
      return storage.getWatchHistory(forPrivate: false);
    }
    return storage
        .getWatchHistory(forPrivate: true)
        .where((h) => _isSitePrivate(h.site))
        .toList(growable: false);
  }

  List<Map<String, dynamic>> _serializeHistory() =>
      CrossSourceHistoryMerger.collapseForDisplay(
        _activeSpaceWatchHistory(),
        mergeAcrossSources: storage.historyCrossSourceMerge,
      ).map((h) => _rewritePosterField(h.toJson())).toList();

  List<Map<String, dynamic>> _serializeDownloads() => [
        for (final t in downloadService.tasks)
          <String, dynamic>{
            'id': t.id,
            'siteKey': t.siteKey,
            'siteName': t.siteName,
            'videoId': t.videoId,
            'title': t.title,
            'poster': t.poster,
            'lineName': t.lineName,
            'episodeName': t.episodeName,
            'episodeIndex': t.episodeIndex,
            'status': t.status.name,
            'progress': t.progress,
            'receivedBytes': t.receivedBytes,
            'totalBytes': t.totalBytes,
            'speed': t.speed,
            'filePath': t.filePath,
            'error': t.error,
          },
      ];

  Map<String, dynamic> _serializeLiveSource(LiveSource live) =>
      <String, dynamic>{
        'id': _liveSourceId(live),
        'name': live.name,
        'url': live.url,
        'group': live.group,
        'isPrivate': live.isEffectivelyPrivate,
        'isStandalone': live.subscriptionId.startsWith('standalone_live:'),
      };

  Map<String, dynamic> _serializeLiveGroup(LiveGroup group) =>
      <String, dynamic>{
        'name': group.name,
        'channels': [
          for (final ch in group.channels)
            <String, dynamic>{
              'name': ch.name,
              'group': ch.group,
              'logo': ch.logo,
              'urls': ch.urls,
              'streams': ch.episodes.map(_serializeEpisode).toList(),
              'health': ch.health.name,
              'latencyMs': ch.latencyMs,
              'reachableCount': ch.reachableCount,
            },
        ],
      };

  Map<String, dynamic> _serializeDanmuSettings(DanmuSettings s) =>
      <String, dynamic>{
        'enabled': s.enabled,
        'serverUrls': s.serverUrls,
        'appId': s.appId,
        'appSecret': s.appSecret,
        'opacity': s.opacity,
        'displayArea': s.displayArea,
        'fontSize': s.fontSize,
        'speedMultiplier': s.speedMultiplier,
        'timeOffsetMs': s.timeOffsetMs,
        'showScroll': s.showScroll,
        'showTop': s.showTop,
        'showBottom': s.showBottom,
        'maxRows': s.maxRows,
        'blockRules': s.blockRules,
      };

  Map<String, dynamic> _serializeDanmuComment(DanmuItem item) =>
      <String, dynamic>{
        'id': item.id,
        'timeSec': item.timeMs / 1000.0,
        'text': item.text,
        'mode': item.mode,
        'colorHex': item.rgbColor & 0xFFFFFF,
      };

  Map<String, dynamic> _serializeDanmuCandidate(DanmuCandidate c) =>
      <String, dynamic>{
        'animeId': int.tryParse(c.animeId) ?? 0,
        'animeTitle': c.animeTitle,
        'episodeId': _extractDanmuEpisodeId(c.boundEpisodeId),
        'episodeTitle': c.episodeTitle,
        'typeDescription': c.confidence > 0
            ? '匹配度 ${(c.confidence * 100).round()}%'
            : '',
        'sourceOrigin': c.sourceOrigin,
      };

  Map<String, dynamic> _serializeScrapeOverride(SeriesScrapeOverride ov) =>
      <String, dynamic>{
        'title': ov.matchedTitle,
        'source': ov.source,
        'subjectId': ov.subjectId,
        'seasonNumber':
            ov.episodeCalibrations[_seriesSeasonCalibrationKey]?.seasonNumber,
        'episodeOffset': ov.episodeOffset,
        'hideSpecials': ov.hideSpecials,
        'danmuAnimeId': ov.danmuAnimeId,
        'danmuAnimeTitle': ov.danmuTitleOverride,
      };

  List<Map<String, dynamic>> _serializeNetdiskStatus() {
    final order = storage.driveOrder;
    final infos = <NetdiskDriveInfo>[
      for (final key in order) NetdiskDriveInfo.byKey(key),
    ];
    return [
      for (final info in infos)
        <String, dynamic>{
          'drive': info.key,
          'name': info.providerName,
          'loggedIn': storage.isNetdiskLoggedIn(info.key),
          'hint': NetdiskService.statusLabel(storage, info.key),
        },
    ];
  }

  Map<String, dynamic> _serializeSyncConfig() => <String, dynamic>{
        'webdavUrl': storage.webdavUrl,
        'webdavUser': storage.webdavUser,
        'hasWebdavPassword': storage.webdavPass.isNotEmpty,
        'autoSync': storage.webdavAuto,
        'syncSubs': storage.webdavSyncSubs,
        'syncHistory': storage.webdavSyncHistory,
        'syncDanmu': storage.webdavSyncDanmu,
        'syncTmdbMirrors': storage.webdavSyncTmdbMirrors,
        'syncSkipSettings': storage.webdavSyncSkipSettings,
        'syncFavoriteCalibrations': storage.webdavSyncFavoriteCalibrations,
        'lastStatus': storage.syncLastStatus,
        'lastTimeMs': storage.syncLastTime,
        'danmuPendingAuthOrigins': storage.danmuPendingAuthOrigins,
      };

  Map<String, dynamic> _serializeSpiderStatus() {
    final gw = storage.spiderGatewayConfig;
    return <String, dynamic>{
      'packs': [
        for (final p in storage.spiderAdapterPacks)
          <String, dynamic>{
            'id': p.id,
            'name': p.name,
            'version': p.version,
            'enabled': p.enabled,
            'ruleCount': p.rules.length,
            'sourceUrl': p.sourceUrl,
          },
      ],
      'gatewayEnabled': gw.enabled,
      'gatewayUrl': gw.baseUrl,
      'gatewayDeviceName': gw.deviceName,
      'hasGatewayToken': gw.token.isNotEmpty,
    };
  }

  Map<String, dynamic> _serializeSettings(SharedPreferences prefs) {
    final savedAnime4k = Anime4kPreset.fromId(
      prefs.getString(Anime4kController.prefKeyPreset),
    ).id;
    return <String, dynamic>{
      'appThemeMode': storage.appThemeMode,
      'gridDensity': storage.gridDensity,
      'cardSubtitleMode': storage.cardSubtitleMode,
      'showHeroBanner': storage.showHeroBanner,
      'showContinueWatching': storage.showContinueWatching,
      'showCuratedDiscovery': storage.showCuratedDiscovery,
      'preferredQuality': storage.preferredQuality,
      'defaultAspectMode': storage.defaultAspectMode,
      'playSpeed': storage.playSpeed,
      'episodesDescending': storage.episodesDescending,
      'autoNext': storage.autoNext,
      'repeatMode': storage.repeatMode,
      'playerAlwaysShowClock': storage.playerAlwaysShowClock,
      'singleClickPlayPause': storage.singleClickPlayPause,
      'autoMountEmbeddedSubtitles': storage.autoMountEmbeddedSubtitles,
      'favoriteUpdateCheckEnabled': storage.favoriteUpdateCheckEnabled,
      'historyCrossSourceMerge': storage.historyCrossSourceMerge,
      'nextEpisodePrebufferEnabled': storage.nextEpisodePrebufferEnabled,
      'nextEpisodePrebufferTriggerSec': storage.nextEpisodePrebufferTriggerSec,
      'nextEpisodePrebufferMaxMb': storage.nextEpisodePrebufferMaxMb,
      'skipIntroSec': storage.skipIntroSec,
      'skipOutroSec': storage.skipOutroSec,
      'videoSkipRecordCount':
          storage.countVideoSkipRecords(forPrivate: _privateUnlocked),
      'hlsAdStripEnabled': storage.hlsAdStripEnabled,
      'diskCacheMaxMb': storage.diskCacheMaxMb,
      'macosVideoSyncMode': storage.macosVideoSyncMode.id,
      'macosVideoSyncTscale': storage.macosVideoSyncTscale.id,
      'anime4kPreset': savedAnime4k,
      'liveAutoCategorize': storage.liveAutoCategorize,
      'liveHideUnreachable': storage.liveHideUnreachable,
    };
  }

  Future<Map<String, dynamic>> _serializeCacheStats() async {
    var diskBytes = 0;
    try {
      diskBytes = await DiskBlockCache.instance.currentCacheBytes();
    } catch (_) {
      diskBytes = DiskBlockCache.instance.currentBytes;
    }
    return <String, dynamic>{
      'diskCacheBytes': diskBytes,
      'diskCacheLimitMb': storage.diskCacheMaxMb,
      'searchHistoryCount':
          storage.getSearchHistory(forPrivate: _privateUnlocked).length,
    };
  }
}
