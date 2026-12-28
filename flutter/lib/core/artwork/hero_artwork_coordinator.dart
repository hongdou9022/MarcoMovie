// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:collection';
import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'dart:math' as math;

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import 'package:html/parser.dart' as html_parser;
import 'package:http/http.dart' as http;

import '../resilient_http_client.dart';
import '../windows_system_proxy.dart';
import 'canonical_artwork_matcher.dart';

/// User-configured TMDB API & image reverse-proxy settings persisted by
/// [StorageService]. Never ships any bundled API key or proxy domain.
@immutable
class TmdbUserConfig {
  static const String defaultApiBaseUrl = 'https://api.themoviedb.org';
  static const String defaultImageBaseUrl = 'https://image.tmdb.org';
  static const String defaultLanguage = 'zh-CN';

  final bool enabled;
  final String apiKey;
  final String apiBaseUrl;
  final String imageBaseUrl;
  final String language;

  const TmdbUserConfig({
    this.enabled = true,
    this.apiKey = '',
    this.apiBaseUrl = defaultApiBaseUrl,
    this.imageBaseUrl = defaultImageBaseUrl,
    this.language = defaultLanguage,
  });

  static bool isValidHttpUrl(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return false;
    final uri = Uri.tryParse(trimmed);
    if (uri == null) return false;
    final scheme = uri.scheme.toLowerCase();
    return (scheme == 'http' || scheme == 'https') && uri.host.isNotEmpty;
  }

  static String normalizeBaseUrl(String raw, {required String fallback}) {
    var s = raw.trim();
    if (s.isEmpty) return fallback;
    while (s.endsWith('/')) {
      s = s.substring(0, s.length - 1);
    }
    return isValidHttpUrl(s) ? s : fallback;
  }

  String get trimmedApiKey => apiKey.trim();

  String get bearerToken {
    final raw = trimmedApiKey;
    final lower = raw.toLowerCase();
    if (lower == 'bearer') return '';
    if (lower.startsWith('bearer ')) return raw.substring(7).trim();
    return raw;
  }

  bool get isConfigured => enabled && bearerToken.isNotEmpty;

  bool get isBearerToken {
    final raw = trimmedApiKey;
    if (raw.isEmpty) return false;
    final lower = raw.toLowerCase();
    if (lower == 'bearer' || lower.startsWith('bearer ')) return true;
    final segs = raw.split('.');
    if (segs.length == 3 &&
        raw.startsWith('eyJ') &&
        segs.every((s) => s.isNotEmpty)) {
      return true;
    }
    return raw.length > 48;
  }

  String get normalizedApiBaseUrl =>
      normalizeBaseUrl(apiBaseUrl, fallback: defaultApiBaseUrl);

  String get normalizedImageBaseUrl =>
      normalizeBaseUrl(imageBaseUrl, fallback: defaultImageBaseUrl);

  String get normalizedLanguage {
    final l = language.trim();
    return l.isNotEmpty ? l : defaultLanguage;
  }

  TmdbUserConfig copyWith({
    bool? enabled,
    String? apiKey,
    String? apiBaseUrl,
    String? imageBaseUrl,
    String? language,
  }) {
    return TmdbUserConfig(
      enabled: enabled ?? this.enabled,
      apiKey: apiKey ?? this.apiKey,
      apiBaseUrl: apiBaseUrl ?? this.apiBaseUrl,
      imageBaseUrl: imageBaseUrl ?? this.imageBaseUrl,
      language: language ?? this.language,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is TmdbUserConfig &&
          other.enabled == enabled &&
          other.trimmedApiKey == trimmedApiKey &&
          other.normalizedApiBaseUrl == normalizedApiBaseUrl &&
          other.normalizedImageBaseUrl == normalizedImageBaseUrl &&
          other.normalizedLanguage == normalizedLanguage;

  @override
  int get hashCode => Object.hash(
        enabled,
        trimmedApiKey,
        normalizedApiBaseUrl,
        normalizedImageBaseUrl,
        normalizedLanguage,
      );
}

/// Verified single-entity identity locking a hero backdrop and ClearLogo pair
/// to the exact same film/series record.
@immutable
class ResolvedMediaIdentity {
  final String source; // 'tmdb' | 'douban' | 'bilibili'
  final String externalId;
  final String matchedTitle;
  final String matchedYear;
  final bool isTv;

  const ResolvedMediaIdentity({
    required this.source,
    required this.externalId,
    required this.matchedTitle,
    required this.matchedYear,
    required this.isTv,
  });

  Map<String, dynamic> toJson() => <String, dynamic>{
        'source': source,
        'externalId': externalId,
        'matchedTitle': matchedTitle,
        'matchedYear': matchedYear,
        'isTv': isTv,
      };

  static ResolvedMediaIdentity? fromJson(dynamic raw) {
    if (raw is! Map) return null;
    final src = (raw['source'] ?? '').toString().trim();
    final id = (raw['externalId'] ?? '').toString().trim();
    if (src.isEmpty || id.isEmpty) return null;
    return ResolvedMediaIdentity(
      source: src,
      externalId: id,
      matchedTitle: (raw['matchedTitle'] ?? '').toString().trim(),
      matchedYear: (raw['matchedYear'] ?? '').toString().trim(),
      isTv: raw['isTv'] == true,
    );
  }
}

/// Immutable, identity-verified artwork bundle produced by
/// [HeroArtworkCoordinator].
///
/// Guarantees:
/// - `backdropUrl` is ONLY populated when verified as true widescreen (`>= 960px`
///   wide and aspect `>= 1.45`, or TMDB `w1280` textless backdrop) for the exact
///   matched title/year/type.
/// - `clearLogoPngBytes` is ONLY populated from authoritative structured fields
///   (TMDB `logos[]` or exact-matched Bilibili PGC `title_logo`) that pass
///   [StrictClearLogoVerifier]. Never populated via blind image search.
@immutable
class HeroArtworkBundle {
  static const int schemaVersion = 9;

  final String cacheKey;
  final String title;
  final String year;
  final ResolvedMediaIdentity? identity;
  final String backdropUrl;
  final Uint8List? backdropMemoryBytes;
  final Map<String, String> backdropHeaders;
  final String backdropSource;
  final bool backdropIsTextless;
  final String portraitPosterUrl;
  final Uint8List? portraitPosterMemoryBytes;
  final Map<String, String> portraitPosterHeaders;
  final String portraitPosterSource;
  final Uint8List? clearLogoPngBytes;
  final String clearLogoDiskPath;
  final int clearLogoWidth;
  final int clearLogoHeight;
  final bool clearLogoDarkInk;
  final bool clearLogoIsLocalized;
  final String clearLogoSource;
  final DateTime resolvedAt;

  const HeroArtworkBundle({
    required this.cacheKey,
    required this.title,
    required this.year,
    this.identity,
    this.backdropUrl = '',
    this.backdropMemoryBytes,
    this.backdropHeaders = const <String, String>{},
    this.backdropSource = '',
    this.backdropIsTextless = false,
    this.portraitPosterUrl = '',
    this.portraitPosterMemoryBytes,
    this.portraitPosterHeaders = const <String, String>{},
    this.portraitPosterSource = '',
    this.clearLogoPngBytes,
    this.clearLogoDiskPath = '',
    this.clearLogoWidth = 0,
    this.clearLogoHeight = 0,
    this.clearLogoDarkInk = false,
    this.clearLogoIsLocalized = true,
    this.clearLogoSource = '',
    required this.resolvedAt,
  });

  bool get hasVerifiedBackdrop =>
      backdropUrl.trim().isNotEmpty ||
      (backdropMemoryBytes != null && backdropMemoryBytes!.isNotEmpty);

  bool get hasVerifiedPortraitPoster =>
      portraitPosterUrl.trim().isNotEmpty ||
      (portraitPosterMemoryBytes != null &&
          portraitPosterMemoryBytes!.isNotEmpty);

  bool get hasVerifiedClearLogo =>
      (clearLogoPngBytes != null && clearLogoPngBytes!.isNotEmpty) ||
      clearLogoDiskPath.trim().isNotEmpty;

  bool get isEmpty =>
      !hasVerifiedBackdrop && !hasVerifiedPortraitPoster && !hasVerifiedClearLogo;

  HeroArtworkBundle copyWith({
    ResolvedMediaIdentity? identity,
    String? backdropUrl,
    Uint8List? backdropMemoryBytes,
    Map<String, String>? backdropHeaders,
    String? backdropSource,
    bool? backdropIsTextless,
    String? portraitPosterUrl,
    Uint8List? portraitPosterMemoryBytes,
    Map<String, String>? portraitPosterHeaders,
    String? portraitPosterSource,
    Uint8List? clearLogoPngBytes,
    String? clearLogoDiskPath,
    int? clearLogoWidth,
    int? clearLogoHeight,
    bool? clearLogoDarkInk,
    bool? clearLogoIsLocalized,
    String? clearLogoSource,
    DateTime? resolvedAt,
  }) {
    return HeroArtworkBundle(
      cacheKey: cacheKey,
      title: title,
      year: year,
      identity: identity ?? this.identity,
      backdropUrl: backdropUrl ?? this.backdropUrl,
      backdropMemoryBytes: backdropMemoryBytes ?? this.backdropMemoryBytes,
      backdropHeaders: backdropHeaders ?? this.backdropHeaders,
      backdropSource: backdropSource ?? this.backdropSource,
      backdropIsTextless: backdropIsTextless ?? this.backdropIsTextless,
      portraitPosterUrl: portraitPosterUrl ?? this.portraitPosterUrl,
      portraitPosterMemoryBytes:
          portraitPosterMemoryBytes ?? this.portraitPosterMemoryBytes,
      portraitPosterHeaders:
          portraitPosterHeaders ?? this.portraitPosterHeaders,
      portraitPosterSource: portraitPosterSource ?? this.portraitPosterSource,
      clearLogoPngBytes: clearLogoPngBytes ?? this.clearLogoPngBytes,
      clearLogoDiskPath: clearLogoDiskPath ?? this.clearLogoDiskPath,
      clearLogoWidth: clearLogoWidth ?? this.clearLogoWidth,
      clearLogoHeight: clearLogoHeight ?? this.clearLogoHeight,
      clearLogoDarkInk: clearLogoDarkInk ?? this.clearLogoDarkInk,
      clearLogoIsLocalized: clearLogoIsLocalized ?? this.clearLogoIsLocalized,
      clearLogoSource: clearLogoSource ?? this.clearLogoSource,
      resolvedAt: resolvedAt ?? this.resolvedAt,
    );
  }

  Map<String, dynamic> toMetaJson() => <String, dynamic>{
        'schemaVersion': schemaVersion,
        'cacheKey': cacheKey,
        'title': title,
        'year': year,
        if (identity != null) 'identity': identity!.toJson(),
        'backdropUrl': backdropUrl,
        'backdropHeaders': backdropHeaders,
        'backdropSource': backdropSource,
        'backdropIsTextless': backdropIsTextless,
        'portraitPosterUrl': portraitPosterUrl,
        'portraitPosterHeaders': portraitPosterHeaders,
        'portraitPosterSource': portraitPosterSource,
        'clearLogoDiskPath': clearLogoDiskPath,
        'clearLogoWidth': clearLogoWidth,
        'clearLogoHeight': clearLogoHeight,
        'clearLogoDarkInk': clearLogoDarkInk,
        'clearLogoIsLocalized': clearLogoIsLocalized,
        'clearLogoSource': clearLogoSource,
        'resolvedAtMs': resolvedAt.toUtc().millisecondsSinceEpoch,
      };

  static HeroArtworkBundle? fromMetaJson(
    Map<String, dynamic> map, {
    Uint8List? clearLogoPngBytes,
    String clearLogoDiskPath = '',
  }) {
    if (map['schemaVersion'] != schemaVersion) return null;
    final key = (map['cacheKey'] ?? '').toString().trim();
    if (key.isEmpty) return null;
    Map<String, String> parseHeaders(dynamic raw) {
      final out = <String, String>{};
      if (raw is Map) {
        for (final e in raw.entries) {
          final k = e.key.toString().trim();
          final v = e.value?.toString() ?? '';
          if (k.isNotEmpty) out[k] = v;
        }
      }
      return Map<String, String>.unmodifiable(out);
    }

    final tsMs = map['resolvedAtMs'];
    final resolvedAt = tsMs is int
        ? DateTime.fromMillisecondsSinceEpoch(tsMs, isUtc: true)
        : DateTime.now().toUtc();
    return HeroArtworkBundle(
      cacheKey: key,
      title: (map['title'] ?? '').toString(),
      year: (map['year'] ?? '').toString(),
      identity: ResolvedMediaIdentity.fromJson(map['identity']),
      backdropUrl: (map['backdropUrl'] ?? '').toString().trim(),
      backdropHeaders: parseHeaders(map['backdropHeaders']),
      backdropSource: (map['backdropSource'] ?? '').toString().trim(),
      backdropIsTextless: map['backdropIsTextless'] == true,
      portraitPosterUrl: (map['portraitPosterUrl'] ?? '').toString().trim(),
      portraitPosterHeaders: parseHeaders(map['portraitPosterHeaders']),
      portraitPosterSource:
          (map['portraitPosterSource'] ?? '').toString().trim(),
      clearLogoPngBytes: clearLogoPngBytes,
      clearLogoDiskPath: clearLogoDiskPath,
      clearLogoWidth: (map['clearLogoWidth'] as num?)?.toInt() ?? 0,
      clearLogoHeight: (map['clearLogoHeight'] as num?)?.toInt() ?? 0,
      clearLogoDarkInk: map['clearLogoDarkInk'] == true,
      clearLogoIsLocalized: map['clearLogoIsLocalized'] != false,
      clearLogoSource: (map['clearLogoSource'] ?? '').toString().trim(),
      resolvedAt: resolvedAt,
    );
  }
}

/// Single-source-of-truth Hero Backdrop & ClearLogo coordinator for Windows.
///
/// Key guarantees over 0.7.7:
/// 1. **Zero blind Bing image search** — eliminates random mismatched PNGs.
/// 2. **Strict [CanonicalArtworkMatcher]** on TMDB, Douban, and Bilibili —
///    rejects reverse substrings, >=2-year mismatches, season/form collisions.
/// 3. **Single locked entity**: when TMDB is configured, both the 16:9 textless
///    backdrop and official localized ClearLogo are fetched from the exact same
///    `tmdbId`.
/// 4. **Clean `artwork_v2` cache** with automatic purge of poisoned 0.7.7
///    `clearlogo_v1` cache directories.
class HeroArtworkCoordinator {
  static final HeroArtworkCoordinator instance = HeroArtworkCoordinator();

  static const String _diskDirName = 'artwork_v2';
  static const String _legacyPoisonedDirName = 'clearlogo_v1';
  static const int _maxMemoryEntries = 96;
  static const int _maxLogoBytes = 4 * 1024 * 1024;
  static const Duration positiveCacheTtl = Duration(days: 7);
  static const Duration negativeCacheTtl = Duration(minutes: 10);
  static const Duration directTmdbTimeout = Duration(milliseconds: 6500);
  static const Duration domesticTimeout = Duration(milliseconds: 2800);
  static const Duration imageDownloadTimeout = Duration(milliseconds: 6500);
  static const Duration logoDownloadTimeout = Duration(seconds: 10);
  static const Duration circuitCooldown = Duration(minutes: 10);

  static const String _desktopUa =
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
      '(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36';
  static const String _mobileUa =
      'Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 '
      '(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36 '
      'MicroMessenger/8.0.48';

  final http.Client? _injectedClient;
  http.Client? _ownedClient;
  final DateTime Function() _now;

  /// Incremented whenever a new verified bundle enters memory cache.
  final ValueNotifier<int> revision = ValueNotifier<int>(0);

  /// Live TMDB user configuration (synced from [StorageService]).
  final ValueNotifier<TmdbUserConfig> tmdbConfigNotifier =
      ValueNotifier<TmdbUserConfig>(const TmdbUserConfig());

  Directory? _cacheDir;
  final LinkedHashMap<String, HeroArtworkBundle> _memoryCache =
      LinkedHashMap<String, HeroArtworkBundle>();
  final Map<String, DateTime> _negativeCache = <String, DateTime>{};
  final Map<String, Future<HeroArtworkBundle?>> _inFlight =
      <String, Future<HeroArtworkBundle?>>{};
  final Map<String, DateTime> _hostCircuitUntil = <String, DateTime>{};
  String _biliBuvid3 = '';
  Future<String>? _biliBuvidFuture;

  HeroArtworkCoordinator({
    http.Client? httpClient,
    DateTime Function()? now,
  })  : _injectedClient = httpClient,
        _now = now ?? DateTime.now;

  TmdbUserConfig get tmdbConfig => tmdbConfigNotifier.value;

  http.Client get _client {
    if (_injectedClient != null) return _injectedClient;
    return _ownedClient ??= ResilientHttpClient(
      connectionTimeout: const Duration(seconds: 8),
      idleTimeout: const Duration(seconds: 20),
      maxConnectionsPerHost: 8,
    );
  }

  static String _joinChildPath(String basePath, String child) {
    var trimmed = basePath.trim();
    while (trimmed.length > 1 &&
        (trimmed.endsWith('/') || trimmed.endsWith('\\'))) {
      if (Platform.isWindows && trimmed.length == 3 && trimmed[1] == ':') {
        break;
      }
      trimmed = trimmed.substring(0, trimmed.length - 1);
    }
    if (trimmed.endsWith('/') || trimmed.endsWith('\\')) {
      return '$trimmed$child';
    }
    return '$trimmed${Platform.pathSeparator}$child';
  }

  /// Configures the on-disk cache root (`<root>/artwork_v2/`) and purges any
  /// legacy poisoned `clearlogo_v1/` directory left over from 0.7.7.
  ///
  /// When [fallbackRoot] is provided and [cacheRoot] cannot be created (e.g.
  /// an unplugged removable drive), falls back to [fallbackRoot] cleanly.
  Future<void> configureStorage(
    Directory cacheRoot, {
    Directory? fallbackRoot,
  }) async {
    var effectiveRoot = cacheRoot;
    try {
      final candidate = Directory(_joinChildPath(cacheRoot.path, _diskDirName));
      if (!await candidate.exists()) {
        await candidate.create(recursive: true);
      }
      _cacheDir = candidate;
    } catch (_) {
      if (fallbackRoot != null) {
        effectiveRoot = fallbackRoot;
        _cacheDir = Directory(_joinChildPath(fallbackRoot.path, _diskDirName));
      } else {
        _cacheDir = Directory(_joinChildPath(cacheRoot.path, _diskDirName));
      }
    }
    final legacy = Directory(
      _joinChildPath(effectiveRoot.path, _legacyPoisonedDirName),
    );
    try {
      if (await legacy.exists()) {
        await legacy.delete(recursive: true);
      }
    } catch (_) {}
  }

  /// Updates live TMDB configuration from [StorageService] or Settings page.
  /// Clears negative cache & open circuits when credentials or proxy URLs change.
  void updateTmdbConfig(TmdbUserConfig next) {
    if (tmdbConfigNotifier.value == next) return;
    tmdbConfigNotifier.value = next;
    _negativeCache.clear();
    _hostCircuitUntil.clear();
    revision.value += 1;
  }

  /// Seeds an in-memory [HeroArtworkBundle] directly for deterministic widget
  /// tests without hitting external networks.
  @visibleForTesting
  void debugSeedBundleForTest({
    required String title,
    String year = '',
    bool? preferTv,
    required HeroArtworkBundle bundle,
  }) {
    final key = buildCacheKey(title: title, year: year, preferTv: preferTv);
    _negativeCache.remove(key);
    final keyed = bundle.cacheKey == key
        ? bundle
        : HeroArtworkBundle(
            cacheKey: key,
            title: bundle.title,
            year: bundle.year,
            identity: bundle.identity,
            backdropUrl: bundle.backdropUrl,
            backdropMemoryBytes: bundle.backdropMemoryBytes,
            backdropHeaders: bundle.backdropHeaders,
            backdropSource: bundle.backdropSource,
            backdropIsTextless: bundle.backdropIsTextless,
            portraitPosterUrl: bundle.portraitPosterUrl,
            portraitPosterMemoryBytes: bundle.portraitPosterMemoryBytes,
            portraitPosterHeaders: bundle.portraitPosterHeaders,
            portraitPosterSource: bundle.portraitPosterSource,
            clearLogoPngBytes: bundle.clearLogoPngBytes,
            clearLogoDiskPath: bundle.clearLogoDiskPath,
            clearLogoWidth: bundle.clearLogoWidth,
            clearLogoHeight: bundle.clearLogoHeight,
            clearLogoDarkInk: bundle.clearLogoDarkInk,
            clearLogoIsLocalized: bundle.clearLogoIsLocalized,
            clearLogoSource: bundle.clearLogoSource,
            resolvedAt: bundle.resolvedAt,
          );
    _putMemory(keyed);
  }

  static final RegExp _movieMarkerRe = RegExp(
    r'(?:电影|剧场版|大电影|枪版|抢先版|HD中字|BD中字|更新至\s*(?:高清|超清|蓝光|4K|8K|1080P|2160P|HD|BD|TC|TS|抢先版|中字)|\b(?:TC|TS|CAM)\b)',
    caseSensitive: false,
  );
  static final RegExp _tvEpisodeOrSeriesRe = RegExp(
    r'(?:第\s*[0-9一二三四五六七八九十百]+\s*[季部集期话]|更新至\s*(?:第\s*)?\d+|更至\s*(?:第\s*)?\d+|全\s*\d+\s*[集期话]|(?:电视|连续|网|短|韩|日|美|英|泰|港|台|国|国产)剧|剧集|番剧|连载中?|动漫|综艺|\b(?:S0?\d{1,2}|EP?\d{1,3})\b)',
    caseSensitive: false,
  );
  static final RegExp _jpKrScriptRe = RegExp(r'[\u3040-\u30FF\uAC00-\uD7AF]');

  static bool _isTmdbBackdrop(HeroArtworkBundle? b) =>
      b != null &&
      (b.backdropSource == 'tmdb' || b.backdropSource == 'tmdb_public');

  static bool _isChineseOriginalTitle(String orig) {
    final trimmed = orig.trim();
    if (trimmed.isEmpty) return false;
    if (_jpKrScriptRe.hasMatch(trimmed)) return false;
    return CanonicalArtworkMatcher.containsCjk(trimmed);
  }

  /// Shared heuristic inferring TV series vs feature film so Home Hero and
  /// Detail pages compute the exact same [buildCacheKey] and share 100% cache
  /// hits without duplicate network lookups.
  static bool inferPreferTv({
    required String title,
    String remarks = '',
    String tag = '',
  }) {
    final hay = '$remarks $tag $title';
    if (_tvEpisodeOrSeriesRe.hasMatch(hay)) return true;
    if (_movieMarkerRe.hasMatch(hay)) return false;
    return false;
  }

  static String buildCacheKey({
    required String title,
    String year = '',
    String siteName = '',
    bool? preferTv,
  }) {
    final q = CanonicalMediaQuery.parse(
      title: title,
      yearHint: year,
      siteName: siteName,
      preferTv: preferTv,
    );
    final seasonTag = q.seasonNumber != null ? 's${q.seasonNumber}' : '';
    final yearTag = q.year != null ? '${q.year}' : '';
    final formTag = q.isMotionComic ? 'mc' : (q.preferTv ? 'tv' : 'mv');
    return '${q.coreTitle}|$seasonTag|$yearTag|$formTag';
  }

  static String _cacheFileHash(String cacheKey) =>
      sha256.convert(utf8.encode(cacheKey)).toString();

  bool _isHostCircuitOpen(String host) {
    final until = _hostCircuitUntil[host.toLowerCase()];
    if (until == null) return false;
    if (_now().toUtc().isAfter(until)) {
      _hostCircuitUntil.remove(host.toLowerCase());
      return false;
    }
    return true;
  }

  void _tripHostCircuit(String host) {
    if (host.trim().isEmpty) return;
    _hostCircuitUntil[host.toLowerCase()] = _now().toUtc().add(circuitCooldown);
  }

  static bool _isDirectTmdbHost(String host) {
    final h = host.toLowerCase();
    return h == 'api.themoviedb.org' ||
        h == 'image.tmdb.org' ||
        h == 'www.themoviedb.org' ||
        h == 'media.themoviedb.org';
  }

  /// 0ms synchronous memory cache peek.
  HeroArtworkBundle? peekCached({
    required String title,
    String year = '',
    String siteName = '',
    bool? preferTv,
  }) {
    final key = buildCacheKey(
      title: title,
      year: year,
      siteName: siteName,
      preferTv: preferTv,
    );
    final hit = _memoryCache[key];
    if (hit == null) return null;
    if (_now().toUtc().difference(hit.resolvedAt.toUtc()) > positiveCacheTtl) {
      _memoryCache.remove(key);
      return null;
    }
    return hit;
  }

  void _putMemory(HeroArtworkBundle bundle) {
    _memoryCache.remove(bundle.cacheKey);
    _memoryCache[bundle.cacheKey] = bundle;
    while (_memoryCache.length > _maxMemoryEntries) {
      _memoryCache.remove(_memoryCache.keys.first);
    }
    revision.value += 1;
  }

  /// Resolves an identity-verified [HeroArtworkBundle] for `(title, year)`.
  ///
  /// Returns `null` immediately when [isPrivate] is true (zero network).
  Future<HeroArtworkBundle?> resolve({
    required String title,
    String year = '',
    String siteName = '',
    bool? preferTv,
    bool isPrivate = false,
    bool forceRefresh = false,
  }) async {
    if (isPrivate) return null;
    final query = CanonicalMediaQuery.parse(
      title: title,
      yearHint: year,
      siteName: siteName,
      preferTv: preferTv,
    );
    if (query.coreTitle.isEmpty) return null;

    final cacheKey = buildCacheKey(
      title: title,
      year: year,
      siteName: siteName,
      preferTv: preferTv,
    );

    if (!forceRefresh) {
      // Check in-flight first so a progressive backdrop-only publish in Stage 1
      // never short-circuits callers awaiting the full ClearLogo resolution.
      final existing = _inFlight[cacheKey];
      if (existing != null) return existing;

      final mem = peekCached(
        title: title,
        year: year,
        siteName: siteName,
        preferTv: preferTv,
      );
      if (mem != null) return mem;

      final negUntil = _negativeCache[cacheKey];
      if (negUntil != null && _now().toUtc().isBefore(negUntil)) {
        return null;
      }
    }

    // Register the in-flight future synchronously BEFORE any async disk read so
    // concurrent cold-cache callers share a single disk check + network pass.
    late final Future<HeroArtworkBundle?> future;
    future = () async {
      if (!forceRefresh) {
        final disk = await _readFromDisk(cacheKey);
        if (disk != null) {
          _putMemory(disk);
          return disk;
        }
      }
      if (Platform.environment.containsKey('FLUTTER_TEST') &&
          _injectedClient == null) {
        return null;
      }
      final result = await _resolveInternal(cacheKey: cacheKey, query: query);
      if (result != null && !result.isEmpty) {
        _negativeCache.remove(cacheKey);
        final persisted = await _writeToDisk(result);
        _putMemory(persisted);
        return persisted;
      }
      _negativeCache[cacheKey] = _now().toUtc().add(negativeCacheTtl);
      return null;
    }();
    _inFlight[cacheKey] = future;
    try {
      return await future;
    } finally {
      if (identical(_inFlight[cacheKey], future)) {
        _inFlight.remove(cacheKey);
      }
    }
  }

  /// Sanitizes exception messages so TMDB `api_key`, Bearer tokens, or full
  /// query strings are never exposed in user-facing diagnostics.
  @visibleForTesting
  static String sanitizeConnectionErrorForUser(
    Object error, {
    String? secretToRedact,
  }) {
    final raw = error.toString();
    final lower = raw.toLowerCase();
    if (error is TimeoutException ||
        lower.contains('timed out') ||
        lower.contains('timeout') ||
        lower.contains('no reachable address')) {
      return '连接 TMDB 超时（已自动尝试系统代理与 DoH 解析），请确认代理工具已开启，或在上方填写自定义 API 代理地址';
    }
    if (error is HandshakeException ||
        lower.contains('handshake') ||
        lower.contains('certificate') ||
        lower.contains('tls')) {
      return '连接 TMDB 时 TLS 握手失败，建议开启系统代理或配置自定义 API 代理地址';
    }
    if (error is SocketException ||
        lower.contains('socketexception') ||
        lower.contains('failed host lookup') ||
        lower.contains('connection refused') ||
        lower.contains('connection reset')) {
      return '无法直连 TMDB 服务器，建议开启系统代理或填写自定义 API 代理地址';
    }
    var redacted = raw;
    final secret = (secretToRedact ?? '').trim();
    if (secret.length >= 6) {
      redacted = redacted.replaceAll(secret, '***');
    }
    redacted = redacted
        .replaceAll(
          RegExp(r'([?&](?:api_key|token|access_token|key)=)[^&\s,)]+', caseSensitive: false),
          r'$1***',
        )
        .replaceAll(
          RegExp(r'(Bearer\s+)[A-Za-z0-9._-]+', caseSensitive: false),
          r'$1***',
        )
        .replaceAll(
          RegExp(r'eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}'),
          '***',
        )
        .replaceAll(
          RegExp(r'uri=https?://[^\s,)]+', caseSensitive: false),
          'uri=<redacted>',
        )
        .replaceAll(
          RegExp(r'(https?://[^\s,?)]+)\?[^\s,)]+', caseSensitive: false),
          r'$1?<redacted>',
        );
    final compact = redacted.length > 140
        ? '${redacted.substring(0, 140)}…'
        : redacted;
    return '无法连接 TMDB：$compact';
  }

  /// Tests user-supplied TMDB credentials against `/3/configuration` so the
  /// Settings page can display clear live feedback.
  Future<({bool ok, String message})> testTmdbConnection(
    TmdbUserConfig config,
  ) async {
    if (!config.isConfigured) {
      return (ok: false, message: '请先填写 TMDB API Key 或 v4 Bearer Token');
    }
    final base = config.normalizedApiBaseUrl;
    final host = Uri.tryParse(base)?.host.toLowerCase() ?? '';
    if (host.isNotEmpty) {
      _hostCircuitUntil.remove(host);
    }
    WindowsSystemProxy.invalidateCache();
    final owned = _ownedClient;
    if (owned is ResilientHttpClient) {
      owned.resetProxyState();
    }
    final uri = config.isBearerToken
        ? Uri.parse('$base/3/configuration')
        : Uri.parse('$base/3/configuration').replace(
            queryParameters: <String, String>{'api_key': config.bearerToken},
          );
    try {
      final headers = <String, String>{
        'Accept': 'application/json',
        'User-Agent': _desktopUa,
        if (config.isBearerToken)
          'Authorization': 'Bearer ${config.bearerToken}',
      };
      final resp = await _client
          .get(uri, headers: headers)
          .timeout(const Duration(seconds: 10));
      if (resp.statusCode >= 200 && resp.statusCode < 300) {
        final viaProxy = _injectedClient == null &&
            WindowsSystemProxy.hasActiveProxyFor(uri);
        return (
          ok: true,
          message: viaProxy
              ? '连接成功（已自动通过系统代理），TMDB 官方高清横图与艺术字已就绪'
              : '连接成功，TMDB 官方高清横图与艺术字已就绪',
        );
      }
      if (resp.statusCode == 401 || resp.statusCode == 403) {
        return (ok: false, message: '鉴权失败（HTTP ${resp.statusCode}），请检查 API Key / Token');
      }
      return (ok: false, message: '服务返回 HTTP ${resp.statusCode}');
    } catch (e) {
      return (
        ok: false,
        message: sanitizeConnectionErrorForUser(
          e,
          secretToRedact: config.bearerToken,
        ),
      );
    }
  }

  static bool? _inferChineseOriginFromText(String raw) {
    final s = raw.trim().toLowerCase();
    if (s.isEmpty) return null;
    if (s.contains('中国') ||
        s.contains('大陆') ||
        s.contains('内地') ||
        s.contains('香港') ||
        s.contains('台湾') ||
        s.contains('国语') ||
        s.contains('普通话') ||
        s.contains('粤语') ||
        s.contains('华语') ||
        s == 'zh' ||
        s == 'cn' ||
        s == 'yue' ||
        s.startsWith('zh-')) {
      return true;
    }
    const foreignMarkers = <String>[
      '美国',
      '英国',
      '日本',
      '韩国',
      '法国',
      '德国',
      '意大利',
      '西班牙',
      '加拿大',
      '澳大利亚',
      '俄罗斯',
      '印度',
      '泰国',
      '瑞典',
      '丹麦',
      '挪威',
      '墨西哥',
      '巴西',
      '英语',
      '日语',
      '韩语',
      '法语',
      '德语',
      '西班牙语',
      '泰语',
    ];
    for (final m in foreignMarkers) {
      if (s.contains(m)) return false;
    }
    return null;
  }

  static bool? _inferChineseOriginFromTmdbLang(String origLang) {
    final l = origLang.trim().toLowerCase();
    if (l.isEmpty) return null;
    if (l == 'zh' || l == 'cn' || l == 'yue') return true;
    return false;
  }

  Future<HeroArtworkBundle?> _resolveInternal({
    required String cacheKey,
    required CanonicalMediaQuery query,
  }) async {
    // Progressive publisher: pushes verified artwork into memory cache the
    // moment any fast source completes (~300-600ms) so Home & Detail Heroes
    // paint immediately instead of waiting for slower secondary enrichers.
    HeroArtworkBundle? best;
    void publishBest(
      HeroArtworkBundle? incoming, {
      bool preferIncomingBackdrop = false,
      bool preferIncomingLogo = false,
    }) {
      if (incoming == null || incoming.isEmpty) return;
      if (best == null) {
        best = incoming;
      } else {
        best = _mergeBundles(
          primary: best!,
          secondary: incoming,
          preferSecondaryBackdrop: preferIncomingBackdrop,
          preferSecondaryLogo: preferIncomingLogo,
        );
      }
      _negativeCache.remove(cacheKey);
      _putMemory(best!);
    }

    // -------------------------------------------------------------------------
    // Stage 1: Full Parallel Race — TMDB (if configured) + Fast Domestic
    //   - TMDB (when configured): official textless backdrop + Simplified
    //     Chinese ClearLogo (`zh-CN` > `zh` > `zh-TW`)
    //   - Maoyan (zero-ban, ~350ms): official 2.5K poster + HD stills + `enm`
    //     + origin (`src`/`oriLang`)
    //   - iQIYI (~350ms): structured 1920x1080 widescreen stills
    //   - Bilibili PGC (~150ms): exact-match 16:9 cover + Chinese `title_logo`
    //   - Douban (HTTP 403 breaker): Rexxar 1080p stills + `aka` + origin
    // -------------------------------------------------------------------------
    final cfg = tmdbConfig;
    _TmdbResolution? tmdbRes;
    _PublicTmdbGalleryResolution? publicTmdbRes;
    _MaoyanResolution? maoyanRes;
    _DoubanResolution? doubanRes;
    HeroArtworkBundle? iqiyiBundle;
    HeroArtworkBundle? biliBundle;

    await Future.wait<void>(<Future<void>>[
      if (cfg.isConfigured)
        () async {
          tmdbRes = await _resolveViaTmdb(
            cacheKey: cacheKey,
            query: query,
            config: cfg,
          );
          if (tmdbRes != null) {
            // Authoritative TMDB always takes priority for backdrop & Chinese logo
            publishBest(
              tmdbRes!.bundle,
              preferIncomingBackdrop: true,
              preferIncomingLogo: true,
            );
          }
        }()
      else if (cfg.enabled)
        () async {
          // Zero-config TMDB public logo gallery: fetches official zh-CN / zh /
          // en transparent PNG ClearLogos directly from themoviedb.org without
          // requiring a user-supplied TMDB API key!
          publicTmdbRes = await _resolveViaPublicTmdbGallery(
            cacheKey: cacheKey,
            query: query,
            imageBaseUrl: cfg.normalizedImageBaseUrl,
          );
          if (publicTmdbRes?.bundle != null) {
            publishBest(
              publicTmdbRes!.bundle,
              preferIncomingBackdrop: !_isTmdbBackdrop(best),
              preferIncomingLogo: true,
            );
          }
        }(),
      () async {
        maoyanRes = await _resolveViaMaoyan(
          cacheKey: cacheKey,
          query: query,
        );
        if (maoyanRes?.bundle != null) {
          publishBest(
            maoyanRes!.bundle,
            preferIncomingBackdrop: !_isTmdbBackdrop(best),
          );
        }
      }(),
      () async {
        iqiyiBundle = await _resolveViaIqiyi(
          cacheKey: cacheKey,
          query: query,
        );
        if (iqiyiBundle != null) {
          publishBest(
            iqiyiBundle,
            preferIncomingBackdrop: false,
          );
        }
      }(),
      () async {
        biliBundle = await _resolveViaBilibili(
          cacheKey: cacheKey,
          query: query,
        );
        if (biliBundle != null) {
          publishBest(
            biliBundle,
            preferIncomingBackdrop: false,
            preferIncomingLogo: best == null || !best!.clearLogoIsLocalized,
          );
        }
      }(),
      () async {
        doubanRes = await _resolveViaDouban(
          cacheKey: cacheKey,
          query: query,
        );
        if (doubanRes?.bundle != null) {
          publishBest(
            doubanRes!.bundle,
            preferIncomingBackdrop:
                !_isTmdbBackdrop(best) && best?.backdropSource != 'maoyan',
          );
        }
      }(),
    ]);

    // Determine whether this work is Chinese-origin (e.g., domestic mainland
    // drama/anime like 《宝珠》 or 《斗罗大陆2》) vs verified foreign-origin
    // (e.g., UK series 《艺术警探》).
    final bool? chineseOrigin = tmdbRes?.isChineseOrigin ??
        publicTmdbRes?.isChineseOrigin ??
        maoyanRes?.isChineseOrigin ??
        doubanRes?.isChineseOrigin;

    // If Stage 1 public TMDB gallery matched a foreign-origin work whose
    // Chinese logo group was empty, and Stage 1 Maoyan/Douban/TMDB now confirms
    // foreign origin, fetch the English official logo from that exact work ID!
    if ((best == null || !best!.hasVerifiedClearLogo) &&
        publicTmdbRes != null &&
        publicTmdbRes!.tmdbId.isNotEmpty &&
        chineseOrigin == false) {
      final enFallback = await _fetchPublicTmdbEnglishLogoById(
        cacheKey: cacheKey,
        query: query,
        mediaType: publicTmdbRes!.mediaType,
        tmdbId: publicTmdbRes!.tmdbId,
        matchedTitle: publicTmdbRes!.matchedTitle,
        matchedYear: publicTmdbRes!.matchedYear,
        imageBaseUrl: cfg.normalizedImageBaseUrl,
      );
      if (enFallback != null) {
        publishBest(enFallback, preferIncomingLogo: true);
      }
    }
    // Metahub ClearLogos are English-only. Strictly forbid replacing a Chinese
    // drama/film's title with an English Metahub logo! Only allow Metahub's
    // original English logo when the work is explicitly verified as foreign-
    // origin (e.g. UK/US/EU series) AND no Simplified Chinese logo was found.
    final bool allowEnglishMetahubLogo =
        !query.expectsChineseScript || chineseOrigin == false;

    final bool stage1Complete = _isTmdbBackdrop(best) &&
        best!.hasVerifiedBackdrop &&
        (best!.hasVerifiedClearLogo || !allowEnglishMetahubLogo);

    if (!stage1Complete) {
      // -----------------------------------------------------------------------
      // Stage 2: Metahub / Cinemeta / IMDb Textless 1080p Backdrop Enrichment
      //   (and English ClearLogo ONLY for verified foreign-origin works when no
      //   Chinese ClearLogo exists). Never stalls Stage 1's fast paint!
      // -----------------------------------------------------------------------
      final tmdbImdbId = tmdbRes?.imdbId ?? '';
      final latinCandidates = <String>[
        ...?tmdbRes?.latinAliases,
        ...?publicTmdbRes?.latinAliases,
        ...?maoyanRes?.latinAliases,
        ...?doubanRes?.latinAliases,
        if (!query.expectsChineseScript && query.cleanedTitle.trim().isNotEmpty)
          query.cleanedTitle.trim(),
      ];
      final inferredYear =
          query.year ?? maoyanRes?.matchedYear ?? doubanRes?.matchedYear;
      final wantCleanMetahubBackdrop = best == null ||
          !best!.hasVerifiedBackdrop ||
          !_isTmdbBackdrop(best);
      final wantMetahubPortrait =
          best == null || !best!.hasVerifiedPortraitPoster;
      final wantMetahubLogo = allowEnglishMetahubLogo &&
          (best == null || !best!.hasVerifiedClearLogo);

      if (wantCleanMetahubBackdrop || wantMetahubPortrait || wantMetahubLogo) {
        final metaBundle = await _resolveViaCinemetaMetahub(
          cacheKey: cacheKey,
          query: query,
          knownImdbId: tmdbImdbId,
          latinAliases: latinCandidates,
          corroboratedYear: inferredYear,
          allowDirectCjkImdbLookup: true,
          needBackdrop: wantCleanMetahubBackdrop,
          needPortrait: wantMetahubPortrait,
          needLogo: wantMetahubLogo,
          onPartialBundle: (partial) {
            final preferMetaBg =
                !_isTmdbBackdrop(best) && partial.hasVerifiedBackdrop;
            publishBest(
              partial,
              preferIncomingBackdrop: preferMetaBg,
              preferIncomingLogo: false,
            );
          },
        );
        if (metaBundle != null) {
          final preferMetaBg =
              !_isTmdbBackdrop(best) && metaBundle.hasVerifiedBackdrop;
          publishBest(
            metaBundle,
            preferIncomingBackdrop: preferMetaBg,
            preferIncomingLogo: false,
          );
        }
      }
    }

    // Pre-fetch verified TMDB backdrop & portrait bytes through our
    // ResilientHttpClient (inherits WindowsSystemProxy + CmsDohResolver) so
    // Windows Hero/Detail never break on proxy-unaware Image.network.
    // Non-TMDB sources (e.g. HEAD-verified Metahub, domestic Maoyan/iQIYI)
    // keep their lightweight HEAD/URL path without redundant GETs.
    if (best != null && !best!.isEmpty) {
      bool isTmdbAsset(String source, String url) {
        if (source == 'tmdb' || source == 'tmdb_public') return true;
        final host = Uri.tryParse(url)?.host.toLowerCase() ?? '';
        return host == 'image.tmdb.org' ||
            host.endsWith('.tmdb.org') ||
            host == 'media.themoviedb.org';
      }

      final needBgBytes = best!.backdropUrl.trim().isNotEmpty &&
          isTmdbAsset(best!.backdropSource, best!.backdropUrl) &&
          (best!.backdropMemoryBytes == null ||
              best!.backdropMemoryBytes!.isEmpty);
      final needVtBytes = best!.portraitPosterUrl.trim().isNotEmpty &&
          isTmdbAsset(best!.portraitPosterSource, best!.portraitPosterUrl) &&
          (best!.portraitPosterMemoryBytes == null ||
              best!.portraitPosterMemoryBytes!.isEmpty);
      if (needBgBytes || needVtBytes) {
        Uint8List? bgBytes;
        Uint8List? vtBytes;
        await Future.wait<void>(<Future<void>>[
          if (needBgBytes)
            () async {
              bgBytes = await _fetchVerifiedImageBytes(
                url: best!.backdropUrl,
                headers: best!.backdropHeaders,
                timeout: logoDownloadTimeout,
              );
            }(),
          if (needVtBytes)
            () async {
              vtBytes = await _fetchVerifiedImageBytes(
                url: best!.portraitPosterUrl,
                headers: best!.portraitPosterHeaders,
                timeout: logoDownloadTimeout,
              );
            }(),
        ]);
        if (bgBytes != null || vtBytes != null) {
          best = best!.copyWith(
            backdropMemoryBytes: bgBytes ?? best!.backdropMemoryBytes,
            portraitPosterMemoryBytes:
                vtBytes ?? best!.portraitPosterMemoryBytes,
          );
        }
      }
    }
    return best;
  }

  HeroArtworkBundle _mergeBundles({
    required HeroArtworkBundle primary,
    required HeroArtworkBundle secondary,
    required bool preferSecondaryBackdrop,
    bool preferSecondaryLogo = false,
  }) {
    final takeBg = secondary.hasVerifiedBackdrop &&
        (!primary.hasVerifiedBackdrop || preferSecondaryBackdrop);
    final takeVt = !primary.hasVerifiedPortraitPoster &&
        secondary.hasVerifiedPortraitPoster;
    final takeLogo = secondary.hasVerifiedClearLogo &&
        (!primary.hasVerifiedClearLogo ||
            preferSecondaryLogo ||
            (!primary.clearLogoIsLocalized && secondary.clearLogoIsLocalized));
    if (!takeBg && !takeVt && !takeLogo) return primary;
    return primary.copyWith(
      identity: primary.identity ?? secondary.identity,
      backdropUrl: takeBg ? secondary.backdropUrl : null,
      backdropMemoryBytes: takeBg ? secondary.backdropMemoryBytes : null,
      backdropHeaders: takeBg ? secondary.backdropHeaders : null,
      backdropSource: takeBg ? secondary.backdropSource : null,
      backdropIsTextless: takeBg ? secondary.backdropIsTextless : null,
      portraitPosterUrl: takeVt ? secondary.portraitPosterUrl : null,
      portraitPosterMemoryBytes:
          takeVt ? secondary.portraitPosterMemoryBytes : null,
      portraitPosterHeaders: takeVt ? secondary.portraitPosterHeaders : null,
      portraitPosterSource: takeVt ? secondary.portraitPosterSource : null,
      clearLogoPngBytes: takeLogo ? secondary.clearLogoPngBytes : null,
      clearLogoDiskPath: takeLogo ? secondary.clearLogoDiskPath : null,
      clearLogoWidth: takeLogo ? secondary.clearLogoWidth : null,
      clearLogoHeight: takeLogo ? secondary.clearLogoHeight : null,
      clearLogoDarkInk: takeLogo ? secondary.clearLogoDarkInk : null,
      clearLogoIsLocalized: takeLogo ? secondary.clearLogoIsLocalized : null,
      clearLogoSource: takeLogo ? secondary.clearLogoSource : null,
    );
  }

  /// Generates smart deduplicated search query variants for TMDB / Maoyan
  /// (handling Roman numeral sequels like `斗罗大陆2` -> `斗罗大陆II`, colon
  /// subtitles like `斗罗大陆2：绝世唐门` -> `绝世唐门`, and multi-season base
  /// titles like `艺术警探 第二季` -> `艺术警探`).
  static List<String> _buildSearchQueryVariants(CanonicalMediaQuery query) {
    final out = <String>[];
    void add(String s) {
      final t = s.trim();
      if (t.length >= 2 && !out.contains(t)) out.add(t);
    }

    add(query.cleanedTitle);
    final editorial = CanonicalArtworkMatcher.splitEditorialTitle(
      query.cleanedTitle,
    );
    if (editorial.badge.isNotEmpty && editorial.mainTitle.isNotEmpty) {
      add(
        editorial.eyebrow.isNotEmpty
            ? '${editorial.eyebrow} ${editorial.mainTitle}'
            : editorial.mainTitle,
      );
    }
    if (editorial.eyebrow.isNotEmpty && editorial.mainTitle.length >= 3) {
      final romanEyebrow = editorial.eyebrow
          .replaceFirst(RegExp(r'2$'), 'II')
          .replaceFirst(RegExp(r'3$'), 'III');
      if (romanEyebrow != editorial.eyebrow) {
        add('$romanEyebrow${editorial.mainTitle}');
      }
      add(editorial.mainTitle);
    }
    return out;
  }

  // ---------------------------------------------------------------------------
  // Tier 1: TMDB Official Search + /images (Locked by Single tmdbId)
  // ---------------------------------------------------------------------------

  Future<_TmdbResolution?> _resolveViaTmdb({
    required String cacheKey,
    required CanonicalMediaQuery query,
    required TmdbUserConfig config,
  }) async {
    final apiBase = config.normalizedApiBaseUrl;
    final apiHost = Uri.tryParse(apiBase)?.host.toLowerCase() ?? '';
    if (apiHost.isEmpty || _isHostCircuitOpen(apiHost)) return null;

    final timeout = _isDirectTmdbHost(apiHost)
        ? directTmdbTimeout
        : const Duration(seconds: 6);
    final headers = <String, String>{
      'Accept': 'application/json',
      'User-Agent': _desktopUa,
      if (config.isBearerToken)
        'Authorization': 'Bearer ${config.bearerToken}',
    };

    Uri buildApiUri(String path, Map<String, String> params) {
      final merged = <String, String>{
        ...params,
        if (!config.isBearerToken) 'api_key': config.bearerToken,
      };
      return Uri.parse('$apiBase$path').replace(queryParameters: merged);
    }

    final searchTypes = query.preferTv
        ? const <String>['tv', 'movie']
        : const <String>['movie', 'tv'];
    final searchQueries = _buildSearchQueryVariants(query);

    ResolvedMediaIdentity? bestIdentity;
    double bestScore = -1000.0;
    String fallbackBackdropPath = '';
    String fallbackPosterPath = '';
    bool? matchedChineseOrigin;
    final tmdbLatinAliases = <String>{};

    for (final mediaType in searchTypes) {
      for (final sq in searchQueries) {
        final params = <String, String>{
          'query': sq,
          'language': config.normalizedLanguage,
          'include_adult': 'false',
          // Never pass `first_air_date_year` for TV queries: on TMDB that
          // filters by Season 1's premiere year and returns 0 results for
          // Season 2/3/5/11 shows (e.g. Art Detectives S2 2027 vs S1 2025).
          if (mediaType == 'movie' && query.year != null && query.seasonNumber == null)
            'year': '${query.year}',
        };
        try {
          final resp = await _client
              .get(buildApiUri('/3/search/$mediaType', params), headers: headers)
              .timeout(timeout);
          if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
          final decoded = jsonDecode(resp.body);
          final results = decoded is Map ? decoded['results'] : null;
          if (results is! List) continue;
          for (final raw in results.whereType<Map>().take(8)) {
            final id = (raw['id'] as num?)?.toInt() ?? 0;
            if (id <= 0) continue;
            final candTitle =
                (mediaType == 'tv' ? raw['name'] : raw['title'])?.toString() ??
                    '';
            final candOrig = (mediaType == 'tv'
                        ? raw['original_name']
                        : raw['original_title'])
                    ?.toString() ??
                '';
            final dateStr = (mediaType == 'tv'
                        ? raw['first_air_date']
                        : raw['release_date'])
                    ?.toString() ??
                '';
            final candYear = dateStr.length >= 4 ? dateStr.substring(0, 4) : '';
            final overview = (raw['overview'] ?? '').toString();

            final verdict = CanonicalArtworkMatcher.evaluate(
              query: query,
              candidateTitle: candTitle,
              candidateOriginalTitle: candOrig,
              candidateYear: candYear,
              candidateIsTv: mediaType == 'tv',
              candidateExtraContext: overview,
              minScore: 78.0,
              allowSeriesPremiereYear: mediaType == 'tv',
            );
            if (!verdict.accepted) continue;
            if (verdict.score > bestScore) {
              bestScore = verdict.score;
              bestIdentity = ResolvedMediaIdentity(
                source: 'tmdb',
                externalId: '$mediaType:$id',
                matchedTitle: candTitle.trim().isNotEmpty
                    ? candTitle.trim()
                    : candOrig.trim(),
                matchedYear: candYear,
                isTv: mediaType == 'tv',
              );
              fallbackBackdropPath =
                  (raw['backdrop_path'] ?? '').toString().trim();
              fallbackPosterPath =
                  (raw['poster_path'] ?? '').toString().trim();
              matchedChineseOrigin = _inferChineseOriginFromTmdbLang(
                (raw['original_language'] ?? '').toString(),
              );
              if (matchedChineseOrigin == null &&
                  candOrig.trim().isNotEmpty) {
                matchedChineseOrigin =
                    CanonicalArtworkMatcher.containsCjk(candOrig);
              }
              if (_isLatinAlias(candOrig)) {
                final cleaned = _stripSeasonFromLatin(candOrig);
                if (cleaned.isNotEmpty) tmdbLatinAliases.add(cleaned);
              }
            }
          }
        } on TimeoutException {
          if (_isDirectTmdbHost(apiHost)) _tripHostCircuit(apiHost);
          return null;
        } on SocketException {
          if (_isDirectTmdbHost(apiHost)) _tripHostCircuit(apiHost);
          return null;
        } catch (_) {}
        if (bestIdentity != null && bestScore >= 110.0) break;
      }
      if (bestIdentity != null && bestScore >= 110.0) break;
    }

    if (bestIdentity == null) return null;
    final parts = bestIdentity.externalId.split(':');
    final mediaType = parts[0];
    final tmdbId = parts[1];
    final imageBase = config.normalizedImageBaseUrl;

    String bestBackdropPath = '';
    bool isTextless = false;
    String bestPortraitPath = '';
    String bestLogoPath = '';
    bool bestLogoLocalized = true;

    try {
      final imagesResp = await _client
          .get(
            buildApiUri(
              '/3/$mediaType/$tmdbId/images',
              const <String, String>{
                'include_image_language': 'zh-CN,zh-SG,zh,zh-TW,zh-HK,null,en',
              },
            ),
            headers: headers,
          )
          .timeout(timeout);
      if (imagesResp.statusCode >= 200 && imagesResp.statusCode < 300) {
        final decoded = jsonDecode(imagesResp.body);
        if (decoded is Map) {
          // Pick cleanest widescreen textless backdrop (`iso_639_1 == null`).
          final backdrops = decoded['backdrops'];
          if (backdrops is List) {
            double topBackdropScore = -1.0;
            for (final raw in backdrops.whereType<Map>()) {
              final fp = (raw['file_path'] ?? '').toString().trim();
              if (fp.isEmpty) continue;
              final w = (raw['width'] as num?)?.toInt() ?? 0;
              final h = (raw['height'] as num?)?.toInt() ?? 0;
              if (w < 960 || h <= 0 || (w / h) < 1.50) continue;
              final lang = raw['iso_639_1']?.toString().trim();
              final textless = lang == null || lang.isEmpty || lang == 'xx';
              final votes = (raw['vote_average'] as num?)?.toDouble() ?? 0.0;
              final voteCount = (raw['vote_count'] as num?)?.toInt() ?? 0;
              final score = (textless ? 1000.0 : 0.0) +
                  (w >= 3000 ? 90.0 : (w >= 1920 ? 60.0 : 20.0)) +
                  votes * 5.0 +
                  math.min(voteCount, 20);
              if (score > topBackdropScore) {
                topBackdropScore = score;
                bestBackdropPath = fp;
                isTextless = textless;
              }
            }
          }

          // Pick cleanest vertical 2:3 official poster (preferring Chinese/textless).
          final posters = decoded['posters'];
          if (posters is List) {
            double topPosterScore = -1.0;
            for (final raw in posters.whereType<Map>()) {
              final fp = (raw['file_path'] ?? '').toString().trim();
              if (fp.isEmpty) continue;
              final w = (raw['width'] as num?)?.toInt() ?? 0;
              final h = (raw['height'] as num?)?.toInt() ?? 0;
              if (w < 500 || h < 700 || (h / w) < 1.25) continue;
              final lang = (raw['iso_639_1'] ?? '').toString().toLowerCase();
              final langBoost = lang == 'zh'
                  ? 600.0
                  : (lang.isEmpty || lang == 'xx'
                      ? 400.0
                      : (lang == 'en' ? 120.0 : 0.0));
              final votes = (raw['vote_average'] as num?)?.toDouble() ?? 0.0;
              final score = langBoost + votes * 5.0 + math.min(w / 100.0, 20.0);
              if (score > topPosterScore) {
                topPosterScore = score;
                bestPortraitPath = fp;
              }
            }
          }

          // Pick ClearLogo PNG (or SVG auto-rasterized to PNG by TMDB CDN):
          // strictly prefer Chinese (CN/SG > zh > TW/HK) first, then
          // language-neutral, then English as graceful fallback.
          final logos = decoded['logos'];
          if (logos is List) {
            int bestLangRank = 999;
            double bestLogoScore = -1.0;
            for (final raw in logos.whereType<Map>()) {
              final fp = (raw['file_path'] ?? '').toString().trim();
              final lowerFp = fp.toLowerCase();
              if (fp.isEmpty ||
                  (!lowerFp.endsWith('.png') && !lowerFp.endsWith('.svg'))) {
                continue;
              }
              final w = (raw['width'] as num?)?.toInt() ?? 0;
              final h = (raw['height'] as num?)?.toInt() ?? 0;
              if (w < 100 || h < 24) continue;
              final aspect = w / h;
              if (aspect < 0.75 || aspect > 8.0) continue;

              final lang = (raw['iso_639_1'] ?? '').toString().toLowerCase();
              final country =
                  (raw['iso_3166_1'] ?? '').toString().toUpperCase();
              int rank;
              bool localized;
              if (lang == 'zh' && (country == 'CN' || country == 'SG')) {
                rank = 1;
                localized = true;
              } else if (lang == 'zh' && country.isEmpty) {
                rank = 2;
                localized = true;
              } else if (lang == 'zh' &&
                  (country == 'TW' || country == 'HK')) {
                rank = 3;
                localized = true;
              } else if (lang == 'zh') {
                rank = 4;
                localized = true;
              } else if (lang.isEmpty || lang == 'xx' || lang == 'null') {
                rank = 5;
                localized = true;
              } else if (lang == 'en') {
                // Strictly forbid English ClearLogo for Chinese-origin works
                // (e.g. domestic dramas like 《宝珠》). Only allow English logo
                // fallback for explicitly verified foreign-origin works.
                if (query.expectsChineseScript &&
                    matchedChineseOrigin != false) {
                  continue;
                }
                rank = 6;
                localized = !query.expectsChineseScript;
              } else {
                continue;
              }

              final votes = (raw['vote_average'] as num?)?.toDouble() ?? 0.0;
              final score = votes * 10.0 + math.min(w / 100.0, 12.0);
              if (rank < bestLangRank ||
                  (rank == bestLangRank && score > bestLogoScore)) {
                bestLangRank = rank;
                bestLogoScore = score;
                bestLogoPath = fp;
                bestLogoLocalized = localized;
              }
            }
          }
        }
      }
    } catch (_) {}

    // If TMDB had no ClearLogo or no backdrop, fetch `external_ids` so Tier 2C
    // can immediately enrich via Metahub using the exact verified IMDb ID.
    String imdbId = '';
    if (bestLogoPath.isEmpty || bestBackdropPath.isEmpty) {
      try {
        final extResp = await _client
            .get(
              buildApiUri('/3/$mediaType/$tmdbId/external_ids', const {}),
              headers: headers,
            )
            .timeout(timeout);
        if (extResp.statusCode >= 200 && extResp.statusCode < 300) {
          final extDoc = jsonDecode(extResp.body);
          if (extDoc is Map) {
            final rawImdb = (extDoc['imdb_id'] ?? '').toString().trim();
            if (RegExp(r'^tt\d{6,9}$').hasMatch(rawImdb)) {
              imdbId = rawImdb;
            }
          }
        }
      } catch (_) {}
    }

    final finalBackdropPath =
        bestBackdropPath.isNotEmpty ? bestBackdropPath : fallbackBackdropPath;
    // Use native full-resolution `/t/p/original` for desktop full-bleed Hero
    // backdrops & portraits (1920x1080 / 3840x2160 4K) so HiDPI / 2K / 4K
    // monitors never upscale a soft 720p `w1280` JPEG.
    final backdropUrl = finalBackdropPath.isNotEmpty
        ? '$imageBase/t/p/original$finalBackdropPath'
        : '';
    final finalPortraitPath =
        bestPortraitPath.isNotEmpty ? bestPortraitPath : fallbackPosterPath;
    final portraitUrl = finalPortraitPath.isNotEmpty
        ? '$imageBase/t/p/original$finalPortraitPath'
        : '';

    StrictClearLogoResult? verifiedLogo;
    String diskPath = '';
    if (bestLogoPath.isNotEmpty) {
      // TMDB CDN rasterizes `.svg` ClearLogos to transparent PNG when
      // requested as `.png` under `/t/p/w500/`, which is also ~10x faster and
      // safer than 4K `/t/p/original` PNGs.
      final pngLogoPath = bestLogoPath.toLowerCase().endsWith('.svg')
          ? '${bestLogoPath.substring(0, bestLogoPath.length - 4)}.png'
          : bestLogoPath;
      verifiedLogo = await _downloadAndVerifyLogo(
        url: '$imageBase/t/p/w500$pngLogoPath',
        headers: const <String, String>{},
        timeout: logoDownloadTimeout,
        allowCompactTitleLogo: true,
      );
      verifiedLogo ??= await _downloadAndVerifyLogo(
        url: '$imageBase/t/p/original$pngLogoPath',
        headers: const <String, String>{},
        timeout: logoDownloadTimeout,
        allowCompactTitleLogo: true,
      );
      if (verifiedLogo != null) {
        diskPath = await _writePngToDisk(cacheKey, verifiedLogo.pngBytes);
      }
    }

    if (backdropUrl.isEmpty && portraitUrl.isEmpty && verifiedLogo == null) {
      return null;
    }
    final bundle = HeroArtworkBundle(
      cacheKey: cacheKey,
      title: query.cleanedTitle,
      year: query.year?.toString() ?? '',
      identity: bestIdentity,
      backdropUrl: backdropUrl,
      backdropSource: backdropUrl.isNotEmpty ? 'tmdb' : '',
      backdropIsTextless: isTextless,
      portraitPosterUrl: portraitUrl,
      portraitPosterSource: portraitUrl.isNotEmpty ? 'tmdb' : '',
      clearLogoPngBytes: verifiedLogo?.pngBytes,
      clearLogoDiskPath: diskPath,
      clearLogoWidth: verifiedLogo?.width ?? 0,
      clearLogoHeight: verifiedLogo?.height ?? 0,
      clearLogoDarkInk: verifiedLogo?.isDarkInk ?? false,
      clearLogoIsLocalized: bestLogoLocalized,
      clearLogoSource: verifiedLogo != null ? 'tmdb' : '',
      resolvedAt: _now().toUtc(),
    );
    return _TmdbResolution(
      bundle: bundle,
      imdbId: imdbId,
      latinAliases: tmdbLatinAliases.toList(growable: false),
      isChineseOrigin: matchedChineseOrigin,
    );
  }

  // ---------------------------------------------------------------------------
  // Tier 1B: Zero-Config TMDB Public Logo Gallery (www.themoviedb.org)
  //   Fetches official zh-CN / zh-SG / zh / en transparent PNG ClearLogos
  //   directly from TMDB's public gallery pages without requiring an API key.
  // ---------------------------------------------------------------------------

  static final RegExp _publicTmdbTitlePathRe = RegExp(
    r'^(?:https://www\.themoviedb\.org)?/(movie|tv)/([1-9][0-9]{0,9})(?:-[^/?#]+)?(?:\?[^#]*)?$',
    caseSensitive: false,
  );
  static final RegExp _publicTmdbLogoPathRe = RegExp(
    r'^/t/p/(?:original|w\d+(?:_and_h\d+_[a-z0-9_]+)?)/([A-Za-z0-9_-]{1,100}\.(?:png|svg))$',
    caseSensitive: false,
  );

  static final RegExp _publicTmdbImagePathRe = RegExp(
    r'^/t/p/(?:original|w\d+(?:_and_h\d+_[a-z0-9_]+)?)/([A-Za-z0-9_-]{1,100}\.(?:jpg|jpeg|png|webp))$',
    caseSensitive: false,
  );

  static Uri? _resolvePublicTmdbMediaUri(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;
    if (trimmed.startsWith('//')) {
      return Uri.tryParse('https:$trimmed');
    }
    if (trimmed.startsWith('/t/p/')) {
      final rel = Uri.tryParse(trimmed);
      if (rel == null) return null;
      return Uri.https('media.themoviedb.org', rel.path,
          rel.hasQuery ? rel.queryParameters : null);
    }
    return Uri.tryParse(trimmed);
  }

  static String? _extractPublicTmdbLogoFilename(String href) {
    final uri = _resolvePublicTmdbMediaUri(href);
    if (uri == null || uri.scheme.toLowerCase() != 'https') return null;
    final host = uri.host.toLowerCase();
    if (host != 'image.tmdb.org' && host != 'media.themoviedb.org') {
      return null;
    }
    return _publicTmdbLogoPathRe.firstMatch(uri.path)?.group(1);
  }

  static String? _extractPublicTmdbImageFilename(String href) {
    final uri = _resolvePublicTmdbMediaUri(href);
    if (uri == null || uri.scheme.toLowerCase() != 'https') return null;
    final host = uri.host.toLowerCase();
    if (host != 'image.tmdb.org' && host != 'media.themoviedb.org') {
      return null;
    }
    return _publicTmdbImagePathRe.firstMatch(uri.path)?.group(1);
  }

  Future<_PublicTmdbGalleryResolution?> _resolveViaPublicTmdbGallery({
    required String cacheKey,
    required CanonicalMediaQuery query,
    required String imageBaseUrl,
  }) async {
    const webHost = 'www.themoviedb.org';
    if (_isHostCircuitOpen(webHost)) return null;

    final searchTypes = query.preferTv
        ? const <String>['tv', 'movie']
        : const <String>['movie', 'tv'];
    final searchQueries = _buildSearchQueryVariants(query);
    const webHeaders = <String, String>{
      'User-Agent': _desktopUa,
      'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.5',
    };

    String matchedType = '';
    String matchedId = '';
    String matchedTitle = '';
    String matchedOrig = '';
    String matchedYear = '';
    double bestScore = -1000.0;
    final latinAliases = <String>{};

    for (final mediaType in searchTypes) {
      for (final sq in searchQueries.take(3)) {
        try {
          final uri = Uri.https(
            webHost,
            '/search/$mediaType',
            <String, String>{'language': 'zh-CN', 'query': sq},
          );
          final resp = await _client
              .get(uri, headers: webHeaders)
              .timeout(directTmdbTimeout);
          if (resp.statusCode == 403 || resp.statusCode == 429) {
            _tripHostCircuit(webHost);
            return null;
          }
          if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
          if (resp.bodyBytes.length > 1024 * 1024) continue;
          final doc = html_parser.parse(resp.body);
          final results = doc.getElementById('${mediaType}_results') ??
              doc.querySelector('.search_results.$mediaType .results') ??
              doc.querySelector('.results') ??
              doc.body;
          if (results == null) continue;

          for (final heading in results.querySelectorAll('a[data-media-type] > h2, .title a > h2')) {
            final link = heading.parent;
            if (link == null) continue;
            final href = (link.attributes['href'] ?? '').trim();
            final pathMatch = _publicTmdbTitlePathRe.firstMatch(href);
            if (pathMatch == null || pathMatch.group(1) != mediaType) continue;
            final dataMedia = (link.attributes['data-media-type'] ?? '').trim();
            if (dataMedia.isNotEmpty && dataMedia != mediaType) continue;

            // Real TMDB search HTML renders foreign titles as:
            //   <h2>怪奇物语 <span class="title">(Stranger Things)</span></h2>
            // or two <span> children. Inspect heading.nodes directly so the
            // bare localized text node is NEVER discarded!
            final localizedParts = <String>[];
            String origRaw = '';
            for (final node in heading.nodes) {
              if (node.nodeType == 1) {
                final text = (node.text ?? '').trim();
                final isOrigSpan = text.startsWith('(') && text.endsWith(')');
                if (isOrigSpan && origRaw.isEmpty) {
                  origRaw = text;
                } else if (text.isNotEmpty) {
                  localizedParts.add(text);
                }
              } else {
                final text = (node.text ?? '').trim();
                if (text.isNotEmpty) localizedParts.add(text);
              }
            }
            String localized = localizedParts.join(' ').trim();
            if (localized.isEmpty) {
              final spans = heading.querySelectorAll('span');
              if (spans.length >= 2) {
                localized = spans.first.text.trim();
                if (origRaw.isEmpty) origRaw = spans[1].text.trim();
              } else {
                localized = heading.text.trim();
              }
            }
            final original = origRaw.replaceAll(RegExp(r'^\(|\)$'), '').trim();
            final dateNode = link.nextElementSibling;
            final dateText = (dateNode != null &&
                    dateNode.classes.contains('release_date'))
                ? dateNode.text.trim()
                : '';
            final candYear =
                CanonicalArtworkMatcher.extractYear(dateText)?.toString() ?? '';

            final verdict = CanonicalArtworkMatcher.evaluate(
              query: query,
              candidateTitle: localized,
              candidateOriginalTitle: original,
              candidateYear: candYear,
              candidateIsTv: mediaType == 'tv',
              minScore: 82.0,
              allowSeriesPremiereYear: mediaType == 'tv',
            );
            if (!verdict.accepted) continue;
            if (verdict.score > bestScore) {
              bestScore = verdict.score;
              matchedType = mediaType;
              matchedId = pathMatch.group(2)!;
              matchedTitle = localized.isNotEmpty ? localized : original;
              matchedOrig = original;
              matchedYear = candYear;
              if (_isLatinAlias(original)) {
                final cleaned = _stripSeasonFromLatin(original);
                if (cleaned.isNotEmpty) latinAliases.add(cleaned);
              }
            }
          }
        } on TimeoutException {
          _tripHostCircuit(webHost);
          return null;
        } on SocketException {
          _tripHostCircuit(webHost);
          return null;
        } catch (_) {}
        if (matchedId.isNotEmpty && bestScore >= 110.0) break;
      }
      if (matchedId.isNotEmpty && bestScore >= 110.0) break;
    }

    if (matchedId.isEmpty) return null;

    bool? isChineseOrigin;
    if (matchedOrig.isNotEmpty) {
      isChineseOrigin = _isChineseOriginalTitle(matchedOrig);
    }

    // Fetch Chinese ClearLogo, 16:9 widescreen backdrop, and 2:3 official
    // portrait poster in parallel from this exact public TMDB gallery ID!
    ({int rank, List<String> files})? zhPick;
    ({String url, bool isTextless})? backdropPick;
    String portraitUrl = '';
    await Future.wait<void>(<Future<void>>[
      () async {
        zhPick = await _selectPublicTmdbChineseLogo(
          mediaType: matchedType,
          tmdbId: matchedId,
          headers: webHeaders,
          imageBaseUrl: imageBaseUrl,
        );
      }(),
      () async {
        backdropPick = await _selectPublicTmdbGalleryBackdrop(
          mediaType: matchedType,
          tmdbId: matchedId,
          headers: webHeaders,
          imageBaseUrl: imageBaseUrl,
        );
      }(),
      () async {
        portraitUrl = await _selectPublicTmdbGalleryPoster(
              mediaType: matchedType,
              tmdbId: matchedId,
              headers: webHeaders,
              imageBaseUrl: imageBaseUrl,
            ) ??
            '';
      }(),
    ]);

    List<String> chosenFiles = zhPick?.files ?? const <String>[];
    bool isLocalized = true;
    if (chosenFiles.isEmpty &&
        (!query.expectsChineseScript || isChineseOrigin == false)) {
      final enPick = await _selectPublicTmdbGalleryLogo(
        mediaType: matchedType,
        tmdbId: matchedId,
        locale: 'en-US',
        imageLanguage: 'en',
        headers: webHeaders,
        imageBaseUrl: imageBaseUrl,
        englishOnly: true,
      );
      if (enPick != null && enPick.files.isNotEmpty) {
        chosenFiles = enPick.files;
        isLocalized = !query.expectsChineseScript;
      }
    }

    StrictClearLogoResult? verifiedLogo;
    if (chosenFiles.isNotEmpty) {
      verifiedLogo = await _downloadVerifiedPublicTmdbLogo(
        files: chosenFiles,
        imageBaseUrl: imageBaseUrl,
      );
    }

    final backdropUrl = backdropPick?.url ?? '';
    HeroArtworkBundle? bundle;
    if (verifiedLogo != null ||
        backdropUrl.isNotEmpty ||
        portraitUrl.isNotEmpty) {
      bundle = HeroArtworkBundle(
        cacheKey: cacheKey,
        title: query.cleanedTitle,
        year: query.year?.toString() ?? matchedYear,
        identity: ResolvedMediaIdentity(
          source: 'tmdb_public',
          externalId: '$matchedType:$matchedId',
          matchedTitle: matchedTitle,
          matchedYear: matchedYear,
          isTv: matchedType == 'tv',
        ),
        backdropUrl: backdropUrl,
        backdropSource: backdropUrl.isNotEmpty ? 'tmdb_public' : '',
        backdropIsTextless: backdropPick?.isTextless ?? false,
        portraitPosterUrl: portraitUrl,
        portraitPosterSource: portraitUrl.isNotEmpty ? 'tmdb_public' : '',
        clearLogoPngBytes: verifiedLogo?.pngBytes,
        clearLogoDiskPath: '',
        clearLogoWidth: verifiedLogo?.width ?? 0,
        clearLogoHeight: verifiedLogo?.height ?? 0,
        clearLogoDarkInk: verifiedLogo?.isDarkInk ?? false,
        clearLogoIsLocalized: isLocalized,
        clearLogoSource: verifiedLogo != null ? 'tmdb_public' : '',
        resolvedAt: _now().toUtc(),
      );
    }

    return _PublicTmdbGalleryResolution(
      bundle: bundle,
      mediaType: matchedType,
      tmdbId: matchedId,
      matchedTitle: matchedTitle,
      matchedYear: matchedYear,
      latinAliases: latinAliases.toList(growable: false),
      isChineseOrigin: isChineseOrigin,
    );
  }

  Future<StrictClearLogoResult?> _downloadVerifiedPublicTmdbLogo({
    required List<String> files,
    required String imageBaseUrl,
  }) async {
    for (final file in files.take(3)) {
      final w500 = await _downloadAndVerifyLogo(
        url: '$imageBaseUrl/t/p/w500/$file',
        headers: const <String, String>{},
        timeout: logoDownloadTimeout,
        allowCompactTitleLogo: true,
      );
      if (w500 != null) return w500;
      final orig = await _downloadAndVerifyLogo(
        url: '$imageBaseUrl/t/p/original/$file',
        headers: const <String, String>{},
        timeout: logoDownloadTimeout,
        allowCompactTitleLogo: true,
      );
      if (orig != null) return orig;
    }
    return null;
  }

  Future<HeroArtworkBundle?> _fetchPublicTmdbEnglishLogoById({
    required String cacheKey,
    required CanonicalMediaQuery query,
    required String mediaType,
    required String tmdbId,
    required String matchedTitle,
    required String matchedYear,
    required String imageBaseUrl,
  }) async {
    const webHost = 'www.themoviedb.org';
    if (_isHostCircuitOpen(webHost)) return null;
    const webHeaders = <String, String>{
      'User-Agent': _desktopUa,
      'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
      'Accept-Language': 'en-US,en;q=0.9',
    };
    final enPick = await _selectPublicTmdbGalleryLogo(
      mediaType: mediaType,
      tmdbId: tmdbId,
      locale: 'en-US',
      imageLanguage: 'en',
      headers: webHeaders,
      imageBaseUrl: imageBaseUrl,
      englishOnly: true,
    );
    if (enPick == null || enPick.files.isEmpty) return null;
    final verifiedLogo = await _downloadVerifiedPublicTmdbLogo(
      files: enPick.files,
      imageBaseUrl: imageBaseUrl,
    );
    if (verifiedLogo == null) return null;
    return HeroArtworkBundle(
      cacheKey: cacheKey,
      title: query.cleanedTitle,
      year: query.year?.toString() ?? matchedYear,
      identity: ResolvedMediaIdentity(
        source: 'tmdb_public',
        externalId: '$mediaType:$tmdbId',
        matchedTitle: matchedTitle,
        matchedYear: matchedYear,
        isTv: mediaType == 'tv',
      ),
      clearLogoPngBytes: verifiedLogo.pngBytes,
      clearLogoDiskPath: '',
      clearLogoWidth: verifiedLogo.width,
      clearLogoHeight: verifiedLogo.height,
      clearLogoDarkInk: verifiedLogo.isDarkInk,
      clearLogoIsLocalized: !query.expectsChineseScript,
      clearLogoSource: 'tmdb_public',
      resolvedAt: _now().toUtc(),
    );
  }

  Future<({int rank, List<String> files})?> _selectPublicTmdbChineseLogo({
    required String mediaType,
    required String tmdbId,
    required Map<String, String> headers,
    required String imageBaseUrl,
  }) async {
    final first = await _selectPublicTmdbGalleryLogo(
      mediaType: mediaType,
      tmdbId: tmdbId,
      locale: 'zh-CN',
      imageLanguage: 'zh',
      headers: headers,
      imageBaseUrl: imageBaseUrl,
      englishOnly: false,
    );
    if (first != null && first.rank >= 3) {
      return (rank: first.rank, files: first.files);
    }
    // Check CN/SG regional buckets if busy gallery paginated before mainland logos.
    if (first != null && first.hasRegionalLink) {
      for (final region in const <String>['CN', 'SG']) {
        final regional = await _selectPublicTmdbGalleryLogo(
          mediaType: mediaType,
          tmdbId: tmdbId,
          locale: 'zh-CN',
          imageLanguage: 'zh',
          imageRegion: region,
          headers: headers,
          imageBaseUrl: imageBaseUrl,
          englishOnly: false,
        );
        if (regional != null && regional.rank >= 3) {
          return (rank: regional.rank, files: regional.files);
        }
      }
    }
    return first != null ? (rank: first.rank, files: first.files) : null;
  }

  Future<({int rank, List<String> files, bool hasRegionalLink})?>
      _selectPublicTmdbGalleryLogo({
    required String mediaType,
    required String tmdbId,
    required String locale,
    required String imageLanguage,
    String? imageRegion,
    required Map<String, String> headers,
    required String imageBaseUrl,
    required bool englishOnly,
  }) async {
    const webHost = 'www.themoviedb.org';
    try {
      final params = <String, String>{
        'language': locale,
        'image_language': imageLanguage,
        if (imageRegion != null && imageRegion.isNotEmpty)
          'image_region': imageRegion,
      };
      final uri = Uri.https(webHost, '/$mediaType/$tmdbId/images/logos', params);
      final resp = await _client
          .get(uri, headers: headers)
          .timeout(directTmdbTimeout);
      if (resp.statusCode == 403 || resp.statusCode == 429) {
        _tripHostCircuit(webHost);
        return null;
      }
      if (resp.statusCode < 200 || resp.statusCode >= 300) return null;
      if (resp.bodyBytes.length > 1024 * 1024) return null;
      final doc = html_parser.parse(resp.body);
      // Verify TMDB did not silently fall back to another active language tab
      // when the requested language bucket is empty (e.g. zh -> en).
      final activeTabHref = doc
              .querySelector('ul.panel li.active a[href*="image_language="], a.active[href*="image_language="]')
              ?.attributes['href'] ??
          '';
      if (activeTabHref.isNotEmpty) {
        final rawTab = Uri.tryParse(activeTabHref);
        final activeLang =
            rawTab?.queryParameters['image_language']?.toLowerCase();
        if (activeLang != null &&
            activeLang.isNotEmpty &&
            activeLang != imageLanguage.toLowerCase() &&
            !(imageLanguage == 'zh' && activeLang.startsWith('zh'))) {
          return null;
        }
      }
      final hasRegionalLink =
          doc.querySelector('a[href*="image_region=CN"], a[href*="image_region=SG"]') !=
              null;
      final cards = doc.querySelectorAll('ul.images.logos > li');
      final scored = <({int rank, String file})>[];
      final seenFiles = <String>{};
      for (final card in cards) {
        final tag = card.querySelector('input[data-kind="title_logo"][data-language]');
        final source = card.querySelector('.image_content > a.image[href]');
        if (source == null) continue;
        final href = (source.attributes['href'] ?? '').trim();
        final rawFile = _extractPublicTmdbLogoFilename(href);
        if (rawFile == null) continue;
        final pngFile = rawFile.toLowerCase().endsWith('.svg')
            ? '${rawFile.substring(0, rawFile.length - 4)}.png'
            : rawFile;
        if (!seenFiles.add(pngFile)) continue;

        final lang = (tag?.attributes['data-language'] ?? imageLanguage)
            .trim()
            .toLowerCase();
        final region = (tag?.attributes['data-region'] ?? imageRegion ?? '')
            .trim()
            .toUpperCase();
        int rank;
        if (englishOnly) {
          if (lang != 'en' && !lang.startsWith('en-')) continue;
          rank = 1;
        } else {
          if (lang != 'zh' && !lang.startsWith('zh-')) continue;
          if (region == 'CN' || region == 'SG') {
            rank = 3;
          } else if (region == 'TW' || region == 'HK' || region == 'MO') {
            rank = 1;
          } else {
            rank = 2;
          }
        }
        scored.add((rank: rank, file: pngFile));
      }
      if (scored.isEmpty) return null;
      scored.sort((a, b) => b.rank.compareTo(a.rank));
      return (
        rank: scored.first.rank,
        files: scored.take(3).map((e) => e.file).toList(growable: false),
        hasRegionalLink: hasRegionalLink,
      );
    } on TimeoutException {
      _tripHostCircuit(webHost);
      return null;
    } on SocketException {
      _tripHostCircuit(webHost);
      return null;
    } catch (_) {
      return null;
    }
  }

  /// Fetches a verified 16:9 widescreen backdrop from TMDB's public gallery
  /// (`/{type}/{id}/images/backdrops`), preferring textless (`xx` / no language)
  /// stills so wide desktop Hero canvases look cinematic and crisp.
  Future<({String url, bool isTextless})?> _selectPublicTmdbGalleryBackdrop({
    required String mediaType,
    required String tmdbId,
    required Map<String, String> headers,
    required String imageBaseUrl,
  }) async {
    const webHost = 'www.themoviedb.org';
    if (_isHostCircuitOpen(webHost)) return null;
    for (final params in const <Map<String, String>>[
      {'language': 'zh-CN', 'image_language': 'xx'},
      {'language': 'zh-CN'},
    ]) {
      try {
        final uri = Uri.https(
          webHost,
          '/$mediaType/$tmdbId/images/backdrops',
          params,
        );
        final resp = await _client
            .get(uri, headers: headers)
            .timeout(directTmdbTimeout);
        if (resp.statusCode == 403 || resp.statusCode == 429) {
          _tripHostCircuit(webHost);
          return null;
        }
        if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
        if (resp.bodyBytes.length > 1024 * 1024) continue;
        final doc = html_parser.parse(resp.body);
        // Strictly scope to `ul.images.backdrops > li` so unrelated header
        // portrait posters are NEVER picked as widescreen backdrops.
        final cards = doc.querySelectorAll('ul.images.backdrops > li');
        for (final node in cards) {
          final source =
              node.querySelector('.image_content > a.image[href], a.image[href]');
          if (source == null) continue;
          final rawFile = _extractPublicTmdbImageFilename(
            source.attributes['href'] ?? '',
          );
          if (rawFile == null) continue;
          final isTextless = params['image_language'] == 'xx';
          return (
            url: '$imageBaseUrl/t/p/w1280/$rawFile',
            isTextless: isTextless,
          );
        }
      } on TimeoutException {
        _tripHostCircuit(webHost);
        return null;
      } on SocketException {
        _tripHostCircuit(webHost);
        return null;
      } catch (_) {}
    }
    return null;
  }

  /// Fetches a verified 2:3 vertical official poster from TMDB's public gallery
  /// (`/{type}/{id}/images/posters`) for narrow / portrait Windows hero views.
  Future<String?> _selectPublicTmdbGalleryPoster({
    required String mediaType,
    required String tmdbId,
    required Map<String, String> headers,
    required String imageBaseUrl,
  }) async {
    const webHost = 'www.themoviedb.org';
    if (_isHostCircuitOpen(webHost)) return null;
    for (final params in const <Map<String, String>>[
      {'language': 'zh-CN', 'image_language': 'zh'},
      {'language': 'zh-CN'},
    ]) {
      try {
        final uri = Uri.https(
          webHost,
          '/$mediaType/$tmdbId/images/posters',
          params,
        );
        final resp = await _client
            .get(uri, headers: headers)
            .timeout(directTmdbTimeout);
        if (resp.statusCode == 403 || resp.statusCode == 429) {
          _tripHostCircuit(webHost);
          return null;
        }
        if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
        if (resp.bodyBytes.length > 1024 * 1024) continue;
        final doc = html_parser.parse(resp.body);
        final cards = doc.querySelectorAll('ul.images.posters > li');
        for (final node in cards) {
          final source =
              node.querySelector('.image_content > a.image[href], a.image[href]');
          if (source == null) continue;
          final rawFile = _extractPublicTmdbImageFilename(
            source.attributes['href'] ?? '',
          );
          if (rawFile == null) continue;
          return '$imageBaseUrl/t/p/w780/$rawFile';
        }
      } on TimeoutException {
        _tripHostCircuit(webHost);
        return null;
      } on SocketException {
        _tripHostCircuit(webHost);
        return null;
      } catch (_) {}
    }
    return null;
  }

  // ---------------------------------------------------------------------------
  // Tier 2A: Maoyan (Zero-Ban Domestic Structured Poster, Stills & English `enm`)
  // ---------------------------------------------------------------------------

  Future<_MaoyanResolution?> _resolveViaMaoyan({
    required String cacheKey,
    required CanonicalMediaQuery query,
  }) async {
    if (_isHostCircuitOpen('m.maoyan.com')) return null;
    const headers = <String, String>{
      'User-Agent': _mobileUa,
      'Referer': 'https://m.maoyan.com/',
      'Accept': 'application/json, text/plain, */*',
    };

    final queries = _buildSearchQueryVariants(query);
    int? matchedId;
    String matchedName = '';
    String matchedYearStr = '';
    bool matchedIsTv = query.preferTv;
    int? franchiseSiblingId;
    String siblingName = '';
    String siblingYearStr = '';
    bool siblingIsTv = query.preferTv;
    double bestScore = -1000.0;
    final latinAliases = <String>{};

    for (final sq in queries.take(3)) {
      try {
        final uri = Uri.https(
          'm.maoyan.com',
          '/apollo/ajax/search',
          <String, String>{'kw': sq, 'cityId': '1', 'stype': '-1'},
        );
        final resp =
            await _client.get(uri, headers: headers).timeout(domesticTimeout);
        if (resp.statusCode == 403 || resp.statusCode == 429) {
          _tripHostCircuit('m.maoyan.com');
          return null;
        }
        if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
        final decoded = jsonDecode(resp.body);
        final movies = decoded is Map ? decoded['movies'] : null;
        final list = movies is Map ? movies['list'] : null;
        if (list is! List) continue;

        for (final raw in list.whereType<Map>().take(8)) {
          final id = (raw['id'] as num?)?.toInt() ?? 0;
          final nm = (raw['nm'] ?? '').toString().trim();
          if (id <= 0 || nm.isEmpty) continue;
          final enm = (raw['enm'] ?? '').toString().trim();
          final rt = (raw['rt'] ?? raw['pubDesc'] ?? '').toString().trim();
          final candYear = CanonicalArtworkMatcher.extractYear(rt)?.toString() ?? '';
          final cat = (raw['cat'] ?? '').toString();
          final star = (raw['star'] ?? '').toString();
          final showType = (raw['showst'] as num?)?.toInt();
          final candIsTv = query.preferTv
              ? true
              : (cat.contains('剧') || cat.contains('综艺') || showType == 0);

          // Record franchise English aliases & Season-1 sibling ID even across
          // seasons (e.g. Maoyan lists `艺术警探 第一季` with `enm: Art Detectives
          // Season 1` & `src: 英国` when Home shows `艺术警探 第二季`). Fetching
          // sibling detail recovers exact origin (`isChineseOrigin = false`)
          // and a crisp poster fallback without false cross-work matching.
          final candCore = CanonicalArtworkMatcher.normalizeCoreTitle(
            nm,
            stripSeason: true,
          );
          final candMotion = CanonicalArtworkMatcher.isMotionComic(
            '$nm $enm $cat $star',
          );
          if (candCore == query.coreTitle && candMotion == query.isMotionComic) {
            if (_isLatinAlias(enm)) {
              final cleaned = _stripSeasonFromLatin(enm);
              if (cleaned.isNotEmpty) latinAliases.add(cleaned);
            }
            if (franchiseSiblingId == null && query.seasonNumber != null) {
              franchiseSiblingId = id;
              siblingName = nm;
              siblingYearStr = candYear;
              siblingIsTv = candIsTv;
            }
          }

          final verdict = CanonicalArtworkMatcher.evaluate(
            query: query,
            candidateTitle: nm,
            candidateOriginalTitle: enm,
            candidateYear: candYear,
            candidateIsTv: candIsTv,
            candidateExtraContext: '$cat $star',
            minScore: 78.0,
            allowSeriesPremiereYear: true,
          );
          if (!verdict.accepted) continue;
          if (verdict.score > bestScore) {
            bestScore = verdict.score;
            matchedId = id;
            matchedName = nm;
            matchedYearStr = candYear;
            matchedIsTv = candIsTv;
            if (_isLatinAlias(enm)) {
              final cleaned = _stripSeasonFromLatin(enm);
              if (cleaned.isNotEmpty) latinAliases.add(cleaned);
            }
          }
        }
      } catch (_) {}
      if (matchedId != null && bestScore >= 105.0) break;
    }

    final int? detailMovieId = matchedId ?? franchiseSiblingId;
    final String resolvedName =
        matchedId != null ? matchedName : siblingName;
    String resolvedYearStr =
        matchedId != null ? matchedYearStr : siblingYearStr;
    final bool resolvedIsTv =
        matchedId != null ? matchedIsTv : siblingIsTv;

    if (detailMovieId == null && latinAliases.isEmpty) return null;

    String bestBackdropUrl = '';
    Uint8List? bestBackdropBytes;
    String portraitUrl = '';
    bool? maoyanChineseOrigin;

    if (detailMovieId != null) {
      try {
        final detUri = Uri.https(
          'm.maoyan.com',
          '/ajax/detailmovie',
          <String, String>{'movieId': '$detailMovieId'},
        );
        final detResp =
            await _client.get(detUri, headers: headers).timeout(domesticTimeout);
        if (detResp.statusCode >= 200 && detResp.statusCode < 300) {
          final decoded = jsonDecode(detResp.body);
          final dm = decoded is Map ? decoded['detailMovie'] : null;
          if (dm is Map) {
            final srcText = '${dm['src'] ?? ''} ${dm['oriLang'] ?? ''} ${dm['pubDesc'] ?? ''}';
            maoyanChineseOrigin = _inferChineseOriginFromText(srcText);
            final enm = (dm['enm'] ?? '').toString().trim();
            if (_isLatinAlias(enm)) {
              final cleaned = _stripSeasonFromLatin(enm);
              if (cleaned.isNotEmpty) latinAliases.add(cleaned);
            }
            if (resolvedYearStr.isEmpty) {
              resolvedYearStr = CanonicalArtworkMatcher.extractYear(
                    (dm['rt'] ?? dm['pubDesc'] ?? '').toString(),
                  )?.toString() ??
                  '';
            }
            final rawImg = (dm['img'] ?? '').toString().trim();
            final normalizedVt = _normalizeMaoyanUrl(rawImg);
            if (normalizedVt.isNotEmpty) {
              // Maoyan p0.pipi.cn URLs stream directly via Flutter Image.network
              // with zero Referer requirements — avoid blocking here to download
              // full portrait bytes before painting!
              portraitUrl = normalizedVt;
            }

            // Inspect up to 3 candidate stills from `crossPhotoUrls` & `photos`
            // (down from 5 with 8s timeout) so Maoyan completes in < 1.2s.
            final photoUrls = <String>[
              if (dm['crossPhotoUrls'] is List)
                for (final u in (dm['crossPhotoUrls'] as List))
                  _normalizeMaoyanUrl(u.toString()),
              if (dm['photos'] is List)
                for (final u in (dm['photos'] as List).take(3))
                  _normalizeMaoyanUrl(u.toString()),
            ].where((u) => u.isNotEmpty).toSet().take(3).toList(growable: false);

            if (photoUrls.isNotEmpty && _injectedClient == null) {
              final downloads = await Future.wait<({String url, Uint8List? bytes})>(
                photoUrls.map((u) async {
                  final data = await _fetchVerifiedImageBytes(
                    url: u,
                    headers: const <String, String>{},
                    timeout: domesticTimeout,
                  );
                  return (url: u, bytes: data);
                }),
              );
              double bestPhotoScore = -1.0;
              for (final dl in downloads) {
                final data = dl.bytes;
                if (data == null) continue;
                final dims = _inspectImageDimensions(data);
                if (dims == null || dims.width < 960 || dims.height <= 0) {
                  continue;
                }
                final aspect = dims.width / dims.height;
                if (aspect < 1.35 || aspect > 2.60) continue;
                final score = dims.width.toDouble() - (aspect - 1.778).abs() * 400.0;
                if (score > bestPhotoScore) {
                  bestPhotoScore = score;
                  bestBackdropUrl = dl.url;
                  bestBackdropBytes = data;
                }
              }
            } else if (photoUrls.isNotEmpty && _injectedClient != null) {
              bestBackdropUrl = photoUrls.first;
            }
          }
        }
      } catch (_) {}
    }

    final bundle = (bestBackdropUrl.isNotEmpty || portraitUrl.isNotEmpty)
        ? HeroArtworkBundle(
            cacheKey: cacheKey,
            title: query.cleanedTitle,
            year: query.year?.toString() ?? resolvedYearStr,
            identity: detailMovieId != null
                ? ResolvedMediaIdentity(
                    source: 'maoyan',
                    externalId: '$detailMovieId',
                    matchedTitle: resolvedName,
                    matchedYear: resolvedYearStr,
                    isTv: resolvedIsTv,
                  )
                : null,
            backdropUrl: bestBackdropUrl,
            backdropMemoryBytes: bestBackdropBytes,
            backdropSource: bestBackdropUrl.isNotEmpty ? 'maoyan' : '',
            backdropIsTextless: bestBackdropUrl.isNotEmpty,
            portraitPosterUrl: portraitUrl,
            portraitPosterSource: portraitUrl.isNotEmpty ? 'maoyan' : '',
            resolvedAt: _now().toUtc(),
          )
        : null;
    return _MaoyanResolution(
      bundle: bundle,
      latinAliases: latinAliases.toList(growable: false),
      matchedYear: int.tryParse(resolvedYearStr),
      isChineseOrigin: maoyanChineseOrigin,
    );
  }

  static String _normalizeMaoyanUrl(String raw) {
    var u = raw.trim();
    if (u.isEmpty) return '';
    if (u.startsWith('//')) u = 'https:$u';
    if (u.startsWith('http://')) u = u.replaceFirst('http://', 'https://');
    // Keep any signed/imageMogr query string intact (p0.pipi.cn requires it),
    // only removing the placeholder `/w.h/` segment so full resolution loads.
    u = u.replaceFirst('/w.h/', '/');
    return TmdbUserConfig.isValidHttpUrl(u) ? u : '';
  }

  // ---------------------------------------------------------------------------
  // Tier 2A: Douban Mobile HTML Search + Rexxar Official Stills & Poster
  // ---------------------------------------------------------------------------

  static String _stripSeasonFromLatin(String raw) {
    return raw
        .replaceAll(
          RegExp(r'\s*(?:season|series|part)\s*\d+\b', caseSensitive: false),
          '',
        )
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
  }

  static bool _isLatinAlias(String s) {
    final t = s.trim();
    if (t.length < 2 || CanonicalArtworkMatcher.containsCjk(t)) return false;
    return RegExp(r'[A-Za-z]{2,}').hasMatch(t);
  }

  Future<String> _fetchDoubanBestStillUrl({
    required String sid,
    required bool isTv,
    required String bid,
  }) async {
    final kindsToTry =
        isTv ? const <String>['tv', 'movie'] : const <String>['movie', 'tv'];
    final photoHeaders = <String, String>{
      'User-Agent': _mobileUa,
      'Referer': 'https://m.douban.com/movie/subject/$sid/',
      'Cookie': 'bid=$bid',
      'Accept': 'application/json',
    };
    String bestUrl = '';
    double bestPhotoScore = -1.0;
    for (final kind in kindsToTry) {
      try {
        final photosUri = Uri.https(
          'm.douban.com',
          '/rexxar/api/v2/$kind/$sid/photos',
          const <String, String>{'type': 'S', 'start': '0', 'count': '12'},
        );
        final resp = await _client
            .get(photosUri, headers: photoHeaders)
            .timeout(domesticTimeout);
        if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
        final decoded = jsonDecode(resp.body);
        final photos = decoded is Map ? decoded['photos'] : null;
        if (photos is! List || photos.isEmpty) continue;

        for (final raw in photos.whereType<Map>()) {
          final image = raw['image'];
          if (image is! Map) continue;
          final large = image['large'] is Map ? image['large'] as Map : null;
          final normal = image['normal'] is Map ? image['normal'] as Map : null;
          final pick = large ?? normal;
          if (pick == null) continue;
          final w = (pick['width'] as num?)?.toInt() ?? 0;
          final h = (pick['height'] as num?)?.toInt() ?? 0;
          if (w < 960 || h <= 0) continue;
          final aspect = w / h;
          if (aspect < 1.38 || aspect > 2.55) continue;
          final rawUrl =
              _normalizeDoubanStillUrl((pick['url'] ?? '').toString());
          if (rawUrl.isEmpty) continue;
          final aspectDelta = (aspect - 1.778).abs();
          final score = w.toDouble() - aspectDelta * 400.0;
          if (score > bestPhotoScore) {
            bestPhotoScore = score;
            bestUrl = rawUrl;
          }
        }
        if (bestUrl.isNotEmpty) break;
      } catch (_) {}
    }
    return bestUrl;
  }

  Future<_DoubanResolution?> _resolveViaDouban({
    required String cacheKey,
    required CanonicalMediaQuery query,
  }) async {
    if (_isHostCircuitOpen('m.douban.com')) return null;
    final bid = _randomBid();
    final jsonHeaders = <String, String>{
      'User-Agent': _mobileUa,
      'Referer': 'https://m.douban.com/',
      'Cookie': 'bid=$bid',
      'Accept': 'application/json, text/plain, */*',
    };

    ResolvedMediaIdentity? matched;
    double bestScore = -1000.0;
    String matchedPortraitUrl = '';
    bool? doubanChineseOrigin;
    final franchiseSiblingIds = <({String id, bool isTv})>[];
    final latinAliases = <String>{};

    void recordLatinAliases(String origTitle, List<String> akaList) {
      if (_isLatinAlias(origTitle)) {
        final cleaned = _stripSeasonFromLatin(origTitle);
        if (cleaned.isNotEmpty) latinAliases.add(cleaned);
      }
      for (final a in akaList) {
        if (_isLatinAlias(a)) {
          final cleaned = _stripSeasonFromLatin(a);
          if (cleaned.isNotEmpty) latinAliases.add(cleaned);
        }
      }
    }

    String extractDoubanPortrait(Map decoded) {
      final pic = decoded['pic'];
      if (pic is! Map) return '';
      final raw = (pic['large'] ?? pic['normal'] ?? '').toString().trim();
      if (raw.isEmpty) return '';
      final upgraded = raw.replaceFirst('m_ratio_poster', 'l_ratio_poster');
      return _normalizeDoubanStillUrl(upgraded);
    }

    // 1. Primary: Douban mobile web search HTML -> Rexxar subject detail
    try {
      final htmlUri = Uri.https(
        'm.douban.com',
        '/search/',
        <String, String>{'query': query.cleanedTitle, 'type': 'movie'},
      );
      final resp = await _client.get(
        htmlUri,
        headers: <String, String>{
          'User-Agent': _mobileUa,
          'Referer': 'https://m.douban.com/',
          'Cookie': 'bid=$bid',
          'Accept': 'text/html,application/xhtml+xml,*/*;q=0.8',
        },
      ).timeout(domesticTimeout);
      if (resp.statusCode == 403 || resp.statusCode == 418 || resp.statusCode == 429) {
        _tripHostCircuit('m.douban.com');
        return null;
      }
      if (resp.statusCode >= 200 && resp.statusCode < 300) {
        final idMatches = RegExp(r'/(?:movie|tv)/subject/(\d+)/')
            .allMatches(resp.body)
            .map((m) => m.group(1)!)
            .toSet()
            .take(3)
            .toList(growable: false);
        final kindOrder = query.preferTv
            ? const <String>['tv', 'movie']
            : const <String>['movie', 'tv'];
        final detailResults = await Future.wait<({String sid, Map decoded, String kind})?>(
          idMatches.map((sid) async {
            for (final kind in kindOrder) {
              try {
                final detUri = Uri.https(
                  'm.douban.com',
                  '/rexxar/api/v2/$kind/$sid',
                );
                final detResp = await _client.get(
                  detUri,
                  headers: <String, String>{
                    'User-Agent': _mobileUa,
                    'Referer': 'https://m.douban.com/movie/subject/$sid/',
                    'Cookie': 'bid=$bid',
                    'Accept': 'application/json, text/plain, */*',
                  },
                ).timeout(domesticTimeout);
                if (detResp.statusCode < 200 || detResp.statusCode >= 300) {
                  continue;
                }
                final decoded = jsonDecode(detResp.body);
                if (decoded is! Map) continue;
                return (sid: sid, decoded: decoded, kind: kind);
              } catch (_) {}
            }
            return null;
          }),
        );
        for (final item in detailResults) {
          if (item == null) continue;
          final sid = item.sid;
          final decoded = item.decoded;
          final kind = item.kind;
          final title = (decoded['title'] ?? '').toString().trim();
          if (title.isEmpty) continue;
          final origTitle =
              (decoded['original_title'] ?? '').toString().trim();
          final year = (decoded['year'] ?? '').toString().trim();
          final dType = (decoded['type'] ?? kind).toString().toLowerCase();
          final subtitle =
              (decoded['card_subtitle'] ?? '').toString().trim();
          final akaList = decoded['aka'] is List
              ? (decoded['aka'] as List)
                  .map((e) => e.toString().trim())
                  .where((e) => e.isNotEmpty)
                  .toList(growable: false)
              : const <String>[];

          // Track verified same-franchise siblings (e.g. Season 1 when
          // Season 2 has 0 stills yet, or Annual 2 carrying English alias).
          final candCore = CanonicalArtworkMatcher.normalizeCoreTitle(
            title,
            stripSeason: true,
          );
          final candMotion = CanonicalArtworkMatcher.isMotionComic(
            '$title $origTitle ${akaList.join(' ')} $subtitle',
          );
          final isSameFranchise = candMotion == query.isMotionComic &&
              (candCore == query.coreTitle ||
                  akaList.any(
                    (a) =>
                        CanonicalArtworkMatcher.normalizeCoreTitle(
                          a,
                          stripSeason: true,
                        ) ==
                        query.coreTitle,
                  ));
          if (isSameFranchise) {
            recordLatinAliases(origTitle, akaList);
            if (dType == 'tv') {
              franchiseSiblingIds.add((id: sid, isTv: true));
            }
          }

          final verdict = CanonicalArtworkMatcher.evaluate(
            query: query,
            candidateTitle: title,
            candidateOriginalTitle: origTitle,
            candidateAliases: akaList,
            candidateYear: year,
            candidateIsTv: dType == 'tv',
            candidateExtraContext: subtitle,
            minScore: 78.0,
          );
          if (verdict.accepted && verdict.score > bestScore) {
            bestScore = verdict.score;
            matched = ResolvedMediaIdentity(
              source: 'douban',
              externalId: sid,
              matchedTitle: title,
              matchedYear: year,
              isTv: dType == 'tv',
            );
            matchedPortraitUrl = extractDoubanPortrait(decoded);
            doubanChineseOrigin = _inferChineseOriginFromText(subtitle) ??
                (origTitle.isNotEmpty
                    ? _isChineseOriginalTitle(origTitle)
                    : null);
            recordLatinAliases(origTitle, akaList);
          }
        }
      }
    } catch (_) {}

    // 2. Fallback: Rexxar search/weixin (for environments / tests where available)
    if (matched == null) {
      try {
        final searchUri = Uri.https(
          'm.douban.com',
          '/rexxar/api/v2/search/weixin',
          <String, String>{'q': query.cleanedTitle, 'count': '8'},
        );
        final resp = await _client
            .get(searchUri, headers: jsonHeaders)
            .timeout(domesticTimeout);
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
          final decoded = jsonDecode(resp.body);
          final subjects = decoded is Map ? decoded['subjects'] : null;
          final items =
              (subjects is Map ? subjects['items'] : null) ??
                  (decoded is Map ? decoded['items'] : null);
          if (items is List) {
            for (final entry in items.whereType<Map>()) {
              final target = entry['target'] is Map
                  ? Map<String, dynamic>.from(entry['target'] as Map)
                  : Map<String, dynamic>.from(entry);
              final type = (entry['target_type'] ?? target['type'] ?? '')
                  .toString()
                  .toLowerCase();
              if (type != 'movie' && type != 'tv') continue;
              final id = (target['id'] ?? '').toString().trim();
              final title = (target['title'] ?? '').toString().trim();
              if (id.isEmpty || title.isEmpty) continue;
              final year = (target['year'] ?? '').toString().trim();
              final subtitle =
                  (target['card_subtitle'] ?? '').toString().trim();

              final verdict = CanonicalArtworkMatcher.evaluate(
                query: query,
                candidateTitle: title,
                candidateYear: year,
                candidateIsTv: type == 'tv',
                candidateExtraContext: subtitle,
                minScore: 80.0,
              );
              if (!verdict.accepted) continue;
              if (verdict.score > bestScore) {
                bestScore = verdict.score;
                matched = ResolvedMediaIdentity(
                  source: 'douban',
                  externalId: id,
                  matchedTitle: title,
                  matchedYear: year,
                  isTv: type == 'tv',
                );
                matchedPortraitUrl = extractDoubanPortrait(target);
                doubanChineseOrigin ??= _inferChineseOriginFromText(subtitle);
              }
            }
          }
        }
      } catch (_) {}
    }

    if (matched == null) return null;

    // 3. Fetch official horizontal HD stills from Rexxar photos?type=S
    //    If Season N (e.g. brand-new Season 2) has 0 stills yet, fall back to
    //    a verified same-franchise TV sibling (Season 1 / Annual 2).
    String bestUrl = await _fetchDoubanBestStillUrl(
      sid: matched.externalId,
      isTv: matched.isTv,
      bid: bid,
    );
    if (bestUrl.isEmpty && franchiseSiblingIds.isNotEmpty) {
      for (final sib in franchiseSiblingIds) {
        if (sib.id == matched.externalId) continue;
        bestUrl = await _fetchDoubanBestStillUrl(
          sid: sib.id,
          isTv: sib.isTv,
          bid: bid,
        );
        if (bestUrl.isNotEmpty) break;
      }
    }

    if (bestUrl.isEmpty &&
        matchedPortraitUrl.isEmpty &&
        latinAliases.isEmpty) {
      return null;
    }

    // 4. Pre-download & verify actual JPEG/PNG bytes via img3/img1/img2 mirrors
    //    so Flutter never hits img9's 986-byte HTML anti-hotlink trap!
    const imgHeaders = <String, String>{
      'Referer': 'https://m.douban.com/',
      'User-Agent': _mobileUa,
    };
    Uint8List? verifiedBackdropBytes;
    Uint8List? verifiedPortraitBytes;
    if (_injectedClient == null) {
      await Future.wait<void>(<Future<void>>[
        if (bestUrl.isNotEmpty)
          () async {
            verifiedBackdropBytes = await _fetchDoubanVerifiedImageBytes(
              bestUrl,
              headers: imgHeaders,
            );
          }(),
        if (matchedPortraitUrl.isNotEmpty)
          () async {
            verifiedPortraitBytes = await _fetchDoubanVerifiedImageBytes(
              matchedPortraitUrl,
              headers: imgHeaders,
            );
          }(),
      ]);
      if (verifiedBackdropBytes == null) bestUrl = '';
      if (verifiedPortraitBytes == null) matchedPortraitUrl = '';
    }

    final bundle = (bestUrl.isNotEmpty || matchedPortraitUrl.isNotEmpty)
        ? HeroArtworkBundle(
            cacheKey: cacheKey,
            title: query.cleanedTitle,
            year: query.year?.toString() ?? '',
            identity: matched,
            backdropUrl: bestUrl,
            backdropMemoryBytes: verifiedBackdropBytes,
            backdropHeaders: bestUrl.isNotEmpty ? imgHeaders : const {},
            backdropSource: bestUrl.isNotEmpty ? 'douban' : '',
            backdropIsTextless: bestUrl.isNotEmpty,
            portraitPosterUrl: matchedPortraitUrl,
            portraitPosterMemoryBytes: verifiedPortraitBytes,
            portraitPosterHeaders:
                matchedPortraitUrl.isNotEmpty ? imgHeaders : const {},
            portraitPosterSource: matchedPortraitUrl.isNotEmpty ? 'douban' : '',
            resolvedAt: _now().toUtc(),
          )
        : null;
    return _DoubanResolution(
      bundle: bundle,
      latinAliases: latinAliases.toList(growable: false),
      matchedYear: int.tryParse(matched.matchedYear),
      isChineseOrigin: doubanChineseOrigin,
    );
  }

  // ---------------------------------------------------------------------------
  // Tier 2C: Free Zero-TMDB Official ClearLogo & Clean 1080p Art (Cinemeta /
  // IMDb Suggestion + Metahub CDN)
  // ---------------------------------------------------------------------------

  Future<HeroArtworkBundle?> _resolveViaCinemetaMetahub({
    required String cacheKey,
    required CanonicalMediaQuery query,
    String knownImdbId = '',
    required List<String> latinAliases,
    int? corroboratedYear,
    bool allowDirectCjkImdbLookup = true,
    required bool needBackdrop,
    required bool needPortrait,
    required bool needLogo,
    void Function(HeroArtworkBundle bundle)? onPartialBundle,
  }) async {
    if (!needBackdrop && !needPortrait && !needLogo) return null;
    final primaryType = query.preferTv ? 'series' : 'movie';
    final types = <String>[
      primaryType,
      if (primaryType == 'series') 'movie' else 'series',
    ];
    final effectiveYear = query.year ?? corroboratedYear;

    String? matchedImdbId;
    String matchedName = '';
    String matchedYear = '';
    bool matchedIsTv = query.preferTv;

    // Step 0: Use already-verified IMDb ID (e.g. from TMDB external_ids)
    if (RegExp(r'^tt\d{6,9}$').hasMatch(knownImdbId.trim())) {
      matchedImdbId = knownImdbId.trim();
      matchedName = query.cleanedTitle;
      matchedYear = effectiveYear?.toString() ?? '';
    }

    // Step 1: Verified Latin alias lookup via Cinemeta
    if (matchedImdbId == null && latinAliases.isNotEmpty) {
      final seenAliases = <String>{};
      for (final alias in latinAliases) {
        final cleanAlias = _stripSeasonFromLatin(alias);
        if (cleanAlias.length < 2) continue;
        final aliasCore = CanonicalArtworkMatcher.normalizeCoreTitle(
          cleanAlias,
          stripSeason: true,
        );
        if (aliasCore.isEmpty || !seenAliases.add(aliasCore)) continue;
        if (seenAliases.length > 4) break;

        for (final catalogType in types) {
          try {
            final encoded = Uri.encodeComponent(cleanAlias);
            final uri = Uri.parse(
              'https://v3-cinemeta.strem.io/catalog/$catalogType/top/search=$encoded.json',
            );
            final resp = await _client.get(
              uri,
              headers: const <String, String>{
                'User-Agent': _desktopUa,
                'Accept': 'application/json',
              },
            ).timeout(domesticTimeout);
            if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
            final decoded = jsonDecode(resp.body);
            final metas = decoded is Map ? decoded['metas'] : null;
            if (metas is! List) continue;

            for (final raw in metas.whereType<Map>().take(6)) {
              final imdbId =
                  (raw['imdb_id'] ?? raw['id'] ?? '').toString().trim();
              if (!RegExp(r'^tt\d{6,9}$').hasMatch(imdbId)) continue;
              final name = (raw['name'] ?? '').toString().trim();
              if (name.isEmpty) continue;
              final rel = (raw['releaseInfo'] ?? '').toString().trim();
              final candYearInt = CanonicalArtworkMatcher.extractYear(rel);

              if (effectiveYear != null && candYearInt != null) {
                if (catalogType == 'movie') {
                  if ((effectiveYear - candYearInt).abs() > 1) continue;
                } else {
                  if (candYearInt > effectiveYear + 1 ||
                      effectiveYear - candYearInt > 10) {
                    continue;
                  }
                }
              }

              final candCore = CanonicalArtworkMatcher.normalizeCoreTitle(
                name,
                stripSeason: true,
              );
              final exact = candCore == aliasCore;
              final strongPrefix = !exact &&
                  aliasCore.length >= 4 &&
                  (candCore.startsWith(aliasCore) ||
                      aliasCore.startsWith(candCore)) &&
                  (math.min(candCore.length, aliasCore.length) /
                          math.max(candCore.length, aliasCore.length)) >=
                      0.55;
              if (!exact && !strongPrefix) continue;

              matchedImdbId = imdbId;
              matchedName = name;
              matchedYear = candYearInt?.toString() ?? '';
              matchedIsTv = catalogType == 'series';
              break;
            }
            if (matchedImdbId != null) break;
          } catch (_) {}
        }
        if (matchedImdbId != null) break;
      }
    }

    // Step 2: Strict year+type-locked IMDb Suggestion lookup directly from
    // Chinese title (or Latin alias when Cinemeta missed). Requires EXACT year
    // match (diff == 0, or valid multi-season series premiere window) AND
    // matching media type so homonyms & wrong-year films are strictly rejected!
    if (matchedImdbId == null &&
        allowDirectCjkImdbLookup &&
        !_isHostCircuitOpen('v3.sg.media-imdb.com') &&
        (effectiveYear != null || latinAliases.isNotEmpty)) {
      final imdbQueries = <String>[
        for (final a in latinAliases.take(2)) _stripSeasonFromLatin(a),
        ..._buildSearchQueryVariants(query).take(2),
      ].where((s) => s.trim().length >= 2).toSet().toList(growable: false);

      final expectedLatinCores = <String>{
        for (final a in latinAliases)
          CanonicalArtworkMatcher.normalizeCoreTitle(
            _stripSeasonFromLatin(a),
            stripSeason: true,
          ),
      }..removeWhere((s) => s.isEmpty);

      for (final iq in imdbQueries) {
        final isLatinQuery = !_containsCjk(iq);
        try {
          final encoded = Uri.encodeComponent(iq);
          final uri = Uri.parse(
            'https://v3.sg.media-imdb.com/suggestion/x/$encoded.json',
          );
          final resp = await _client.get(
            uri,
            headers: const <String, String>{
              'User-Agent': _desktopUa,
              'Accept': 'application/json',
            },
          ).timeout(domesticTimeout);
          if (resp.statusCode == 403 || resp.statusCode == 429) {
            _tripHostCircuit('v3.sg.media-imdb.com');
            break;
          }
          if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
          final decoded = jsonDecode(resp.body);
          final list = decoded is Map ? decoded['d'] : null;
          if (list is! List) continue;

          for (final raw in list.whereType<Map>().take(6)) {
            final imdbId = (raw['id'] ?? '').toString().trim();
            if (!RegExp(r'^tt\d{6,9}$').hasMatch(imdbId)) continue;
            final label = (raw['l'] ?? '').toString().trim();
            if (label.isEmpty) continue;
            final qid = (raw['qid'] ?? '').toString().toLowerCase();
            final isCandTv = qid == 'tvseries' ||
                qid == 'tvminiseries' ||
                qid == 'tvshort';
            final isCandMovie = qid == 'movie' || qid == 'tvmovie';
            if (!isCandTv && !isCandMovie) continue;
            // Require media type match when Chinese-only lookup (no Latin check)
            if (!isLatinQuery && query.preferTv != isCandTv) continue;

            final candYearInt = (raw['y'] as num?)?.toInt();
            if (isLatinQuery && expectedLatinCores.isNotEmpty) {
              final candCore = CanonicalArtworkMatcher.normalizeCoreTitle(
                label,
                stripSeason: true,
              );
              final latinOk = expectedLatinCores.any((ec) =>
                  candCore == ec ||
                  (ec.length >= 4 &&
                      (candCore.startsWith(ec) || ec.startsWith(candCore)) &&
                      (math.min(candCore.length, ec.length) /
                              math.max(candCore.length, ec.length)) >=
                          0.55));
              if (!latinOk) continue;
              if (effectiveYear != null && candYearInt != null) {
                if (isCandMovie && (effectiveYear - candYearInt).abs() > 1) {
                  continue;
                }
                if (isCandTv &&
                    (candYearInt > effectiveYear + 1 ||
                        effectiveYear - candYearInt > 10)) {
                  continue;
                }
              }
            } else {
              // Chinese-title IMDb Suggestion hit: require EXACT release year
              // match (or multi-season series premiere window for Season 2+).
              if (effectiveYear == null || candYearInt == null) continue;
              final exactYear = candYearInt == effectiveYear;
              final multiSeasonWindow = isCandTv &&
                  query.seasonNumber != null &&
                  query.seasonNumber! >= 2 &&
                  candYearInt <= effectiveYear + 1 &&
                  (effectiveYear - candYearInt) <=
                      (query.seasonNumber! * 2 + 6);
              if (!exactYear && !multiSeasonWindow) continue;
            }

            matchedImdbId = imdbId;
            matchedName = label;
            matchedYear = candYearInt?.toString() ?? '';
            matchedIsTv = isCandTv;
            break;
          }
          if (matchedImdbId != null) break;
        } catch (_) {}
      }
    }

    if (matchedImdbId == null) return null;

    final logoUrl = 'https://images.metahub.space/logo/medium/$matchedImdbId/img';
    final bgLargeUrl =
        'https://images.metahub.space/background/large/$matchedImdbId/img';
    final bgMediumUrl =
        'https://images.metahub.space/background/medium/$matchedImdbId/img';
    final posterLargeUrl =
        'https://images.metahub.space/poster/large/$matchedImdbId/img';
    final posterMediumUrl =
        'https://images.metahub.space/poster/medium/$matchedImdbId/img';

    final identity = ResolvedMediaIdentity(
      source: 'metahub',
      externalId: matchedImdbId,
      matchedTitle: matchedName,
      matchedYear: matchedYear,
      isTv: matchedIsTv,
    );

    StrictClearLogoResult? verifiedLogo;
    String logoDiskPath = '';
    String resolvedBgUrl = '';
    String resolvedPosterUrl = '';

    void emitPreliminary() {
      if (onPartialBundle == null) return;
      if (resolvedBgUrl.isEmpty && resolvedPosterUrl.isEmpty) return;
      onPartialBundle(
        HeroArtworkBundle(
          cacheKey: cacheKey,
          title: query.cleanedTitle,
          year: query.year?.toString() ?? matchedYear,
          identity: identity,
          backdropUrl: resolvedBgUrl,
          backdropSource: resolvedBgUrl.isNotEmpty ? 'metahub' : '',
          backdropIsTextless: resolvedBgUrl.isNotEmpty,
          portraitPosterUrl: resolvedPosterUrl,
          portraitPosterSource: resolvedPosterUrl.isNotEmpty ? 'metahub' : '',
          resolvedAt: _now().toUtc(),
        ),
      );
    }

    await Future.wait<void>(<Future<void>>[
      if (needLogo)
        () async {
          verifiedLogo = await _downloadAndVerifyLogo(
            url: logoUrl,
            headers: const <String, String>{},
            timeout: logoDownloadTimeout,
            allowCompactTitleLogo: true,
          );
          if (verifiedLogo != null) {
            logoDiskPath = await _writePngToDisk(cacheKey, verifiedLogo!.pngBytes);
          }
        }(),
      if (needBackdrop)
        () async {
          // Prefer `background/large` (native 4K 3840x2160 / 1080p) via fast
          // HEAD check, falling back to `background/medium` only if unavailable.
          if (await _verifyRemoteImageUrl(
            url: bgLargeUrl,
            timeout: imageDownloadTimeout,
          )) {
            resolvedBgUrl = bgLargeUrl;
            emitPreliminary();
          } else if (await _verifyRemoteImageUrl(
            url: bgMediumUrl,
            timeout: imageDownloadTimeout,
          )) {
            resolvedBgUrl = bgMediumUrl;
            emitPreliminary();
          }
        }(),
      if (needPortrait)
        () async {
          if (await _verifyRemoteImageUrl(
            url: posterLargeUrl,
            timeout: imageDownloadTimeout,
          )) {
            resolvedPosterUrl = posterLargeUrl;
            emitPreliminary();
          } else if (await _verifyRemoteImageUrl(
            url: posterMediumUrl,
            timeout: imageDownloadTimeout,
          )) {
            resolvedPosterUrl = posterMediumUrl;
            emitPreliminary();
          }
        }(),
    ]);

    if (verifiedLogo == null &&
        resolvedBgUrl.isEmpty &&
        resolvedPosterUrl.isEmpty) {
      return null;
    }
    return HeroArtworkBundle(
      cacheKey: cacheKey,
      title: query.cleanedTitle,
      year: query.year?.toString() ?? matchedYear,
      identity: identity,
      backdropUrl: resolvedBgUrl,
      backdropSource: resolvedBgUrl.isNotEmpty ? 'metahub' : '',
      backdropIsTextless: resolvedBgUrl.isNotEmpty,
      portraitPosterUrl: resolvedPosterUrl,
      portraitPosterSource: resolvedPosterUrl.isNotEmpty ? 'metahub' : '',
      clearLogoPngBytes: verifiedLogo?.pngBytes,
      clearLogoDiskPath: logoDiskPath,
      clearLogoWidth: verifiedLogo?.width ?? 0,
      clearLogoHeight: verifiedLogo?.height ?? 0,
      clearLogoDarkInk: verifiedLogo?.isDarkInk ?? false,
      clearLogoIsLocalized: !query.expectsChineseScript,
      clearLogoSource: verifiedLogo != null ? 'metahub' : '',
      resolvedAt: _now().toUtc(),
    );
  }

  // ---------------------------------------------------------------------------
  // Tier 2B: iQIYI Structured Official 1920x1080 Widescreen HD (Zero-VPN)
  // ---------------------------------------------------------------------------

  static final RegExp _iqiyiNoiseRe = RegExp(
    r'(解读|解说|花絮|预告|剪辑|混剪|盘点|幕后|特辑|精编|速看|reaction|pv|cm)',
    caseSensitive: false,
  );

  Future<HeroArtworkBundle?> _resolveViaIqiyi({
    required String cacheKey,
    required CanonicalMediaQuery query,
  }) async {
    try {
      final uri = Uri.https(
        'search.video.iqiyi.com',
        '/o',
        <String, String>{
          'if': 'html5',
          'key': query.cleanedTitle,
          'pageNum': '1',
          'pageSize': '8',
          'site': 'iqiyi',
        },
      );
      final resp = await _client.get(
        uri,
        headers: const <String, String>{
          'User-Agent': _desktopUa,
          'Accept': 'application/json',
        },
      ).timeout(domesticTimeout);
      if (resp.statusCode < 200 || resp.statusCode >= 300) return null;
      final decoded = jsonDecode(resp.body);
      final data = decoded is Map ? decoded['data'] : null;
      final docs = data is Map ? data['docinfos'] : null;
      if (docs is! List) return null;

      for (final raw in docs.whereType<Map>()) {
        final info = raw['albumDocInfo'];
        if (info is! Map) continue;
        final title = (info['albumTitle'] ?? '').toString().trim();
        if (title.isEmpty) continue;
        if (_iqiyiNoiseRe.hasMatch(title) &&
            !_iqiyiNoiseRe.hasMatch(query.cleanedTitle)) {
          continue;
        }
        final release = (info['releaseDate'] ?? '').toString().trim();
        final candYear = release.length >= 4 ? release.substring(0, 4) : '';
        final channel = (info['channel'] ?? '').toString();
        final isTv = channel.contains('电视剧') ||
            channel.contains('动漫') ||
            channel.contains('综艺');
        final verdict = CanonicalArtworkMatcher.evaluate(
          query: query,
          candidateTitle: title,
          candidateYear: candYear,
          candidateIsTv: isTv,
          candidateExtraContext: channel,
          minScore: 86.0,
        );
        if (!verdict.accepted) continue;

        var hImg = (info['albumHImage'] ?? '').toString().trim();
        if (hImg.isEmpty) continue;
        if (hImg.startsWith('http://')) {
          hImg = hImg.replaceFirst('http://', 'https://');
        }
        if (!TmdbUserConfig.isValidHttpUrl(hImg)) continue;

        final upgraded = hImg.replaceFirst(
          RegExp(r'(?:_\d+_\d+)?\.(jpg|jpeg|webp)$', caseSensitive: false),
          '_1920_1080.jpg',
        );
        Uint8List? bytes;
        String finalUrl = upgraded;
        if (_injectedClient == null) {
          bytes = await _fetchVerifiedImageBytes(
            url: upgraded,
            headers: const <String, String>{},
            timeout: domesticTimeout,
          );
          if (bytes == null && upgraded != hImg) {
            finalUrl = hImg;
            bytes = await _fetchVerifiedImageBytes(
              url: hImg,
              headers: const <String, String>{},
              timeout: domesticTimeout,
            );
          }
          if (bytes == null) continue;
        }

        final albumId = (info['albumId'] ?? '').toString().trim();
        return HeroArtworkBundle(
          cacheKey: cacheKey,
          title: query.cleanedTitle,
          year: query.year?.toString() ?? '',
          identity: ResolvedMediaIdentity(
            source: 'iqiyi',
            externalId: albumId.isNotEmpty ? albumId : title,
            matchedTitle: title,
            matchedYear: candYear,
            isTv: isTv,
          ),
          backdropUrl: finalUrl,
          backdropMemoryBytes: bytes,
          backdropSource: 'iqiyi',
          backdropIsTextless: false,
          resolvedAt: _now().toUtc(),
        );
      }
    } catch (_) {}
    return null;
  }

  Future<Uint8List?> _fetchDoubanVerifiedImageBytes(
    String url, {
    required Map<String, String> headers,
  }) async {
    final candidates = <String>[
      url,
      if (url.contains('img3.doubanio.com'))
        url.replaceFirst('img3.doubanio.com', 'img1.doubanio.com'),
      if (url.contains('img3.doubanio.com'))
        url.replaceFirst('img3.doubanio.com', 'img2.doubanio.com'),
    ];
    for (final c in candidates) {
      final bytes = await _fetchVerifiedImageBytes(
        url: c,
        headers: headers,
        timeout: imageDownloadTimeout,
      );
      if (bytes != null) return bytes;
    }
    return null;
  }

  Future<bool> _verifyRemoteImageUrl({
    required String url,
    required Duration timeout,
  }) async {
    final uri = Uri.tryParse(url.trim());
    if (uri == null ||
        (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.isEmpty) {
      return false;
    }
    try {
      final resp = await _client.head(
        uri,
        headers: const <String, String>{
          'User-Agent': _desktopUa,
          'Accept': 'image/jpeg,image/png,image/webp,image/*;q=0.8',
        },
      ).timeout(timeout);
      if (resp.statusCode >= 200 && resp.statusCode < 300) {
        final ct = (resp.headers['content-type'] ?? '').toLowerCase();
        final cl = int.tryParse(resp.headers['content-length'] ?? '');
        if (ct.isNotEmpty && !ct.startsWith('image/')) return false;
        if (cl != null && cl < 512) return false;
        return true;
      }
      if (resp.statusCode == 405 || resp.statusCode == 501) {
        final bytes = await _fetchVerifiedImageBytes(
          url: url,
          headers: const <String, String>{},
          timeout: timeout,
        );
        return bytes != null;
      }
      return false;
    } catch (_) {
      return false;
    }
  }

  Future<Uint8List?> _fetchVerifiedImageBytes({
    required String url,
    required Map<String, String> headers,
    required Duration timeout,
  }) async {
    final uri = Uri.tryParse(url.trim());
    if (uri == null ||
        (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.isEmpty) {
      return null;
    }
    try {
      final resp = await _client.get(
        uri,
        headers: <String, String>{
          'User-Agent': _desktopUa,
          'Accept': 'image/jpeg,image/png,image/webp,image/*;q=0.8',
          ...headers,
        },
      ).timeout(timeout);
      if (resp.statusCode < 200 || resp.statusCode >= 300) return null;
      final bytes = resp.bodyBytes;
      if (!_looksLikeValidImage(bytes)) return null;
      return bytes;
    } catch (_) {
      return null;
    }
  }

  static bool _looksLikeValidImage(Uint8List bytes) {
    if (bytes.length < 4096 || bytes.length > 10 * 1024 * 1024) return false;
    // JPEG (FF D8 FF)
    if (bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF) return true;
    // PNG (89 50 4E 47)
    if (bytes[0] == 0x89 &&
        bytes[1] == 0x50 &&
        bytes[2] == 0x4E &&
        bytes[3] == 0x47) {
      return true;
    }
    // WebP (RIFF....WEBP)
    if (bytes.length >= 12 &&
        bytes[0] == 0x52 &&
        bytes[1] == 0x49 &&
        bytes[2] == 0x46 &&
        bytes[3] == 0x46 &&
        bytes[8] == 0x57 &&
        bytes[9] == 0x45 &&
        bytes[10] == 0x42 &&
        bytes[11] == 0x50) {
      return true;
    }
    return false;
  }

  static bool _containsCjk(String s) => CanonicalArtworkMatcher.containsCjk(s);

  /// Fast pure-Dart header parser reading exact pixel dimensions of PNG, JPEG,
  /// or WebP images without decoding pixels, so portrait stills or tiny
  /// thumbnails can never slip through as 16:9 widescreen hero backdrops.
  static ({int width, int height})? _inspectImageDimensions(Uint8List bytes) {
    if (bytes.length < 24) return null;
    // PNG: 89 50 4E 47 0D 0A 1A 0A + IHDR width/height at offsets 16..23
    if (bytes[0] == 0x89 &&
        bytes[1] == 0x50 &&
        bytes[2] == 0x4E &&
        bytes[3] == 0x47) {
      final w = (bytes[16] << 24) |
          (bytes[17] << 16) |
          (bytes[18] << 8) |
          bytes[19];
      final h = (bytes[20] << 24) |
          (bytes[21] << 16) |
          (bytes[22] << 8) |
          bytes[23];
      return (w > 0 && h > 0) ? (width: w, height: h) : null;
    }
    // JPEG: scan SOF0/SOF1/SOF2 markers (0xFFC0..0xFFC2)
    if (bytes[0] == 0xFF && bytes[1] == 0xD8) {
      var i = 2;
      while (i + 9 < bytes.length) {
        if (bytes[i] != 0xFF) {
          i++;
          continue;
        }
        while (i < bytes.length && bytes[i] == 0xFF) {
          i++;
        }
        if (i >= bytes.length) break;
        final marker = bytes[i++];
        if (marker == 0xD9 || marker == 0xDA) break;
        if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) continue;
        if (i + 2 > bytes.length) break;
        final segLen = (bytes[i] << 8) | bytes[i + 1];
        if (segLen < 2 || i + segLen > bytes.length) break;
        if ((marker == 0xC0 || marker == 0xC1 || marker == 0xC2) &&
            i + 7 < bytes.length) {
          final h = (bytes[i + 3] << 8) | bytes[i + 4];
          final w = (bytes[i + 5] << 8) | bytes[i + 6];
          return (w > 0 && h > 0) ? (width: w, height: h) : null;
        }
        i += segLen;
      }
      return null;
    }
    // WebP: RIFF....WEBP (VP8 / VP8L / VP8X)
    if (bytes.length >= 30 &&
        bytes[0] == 0x52 &&
        bytes[1] == 0x49 &&
        bytes[2] == 0x46 &&
        bytes[3] == 0x46 &&
        bytes[8] == 0x57 &&
        bytes[9] == 0x45 &&
        bytes[10] == 0x42 &&
        bytes[11] == 0x50) {
      final tag = String.fromCharCodes(bytes.sublist(12, 16));
      if (tag == 'VP8X') {
        final w = 1 + (bytes[24] | (bytes[25] << 8) | (bytes[26] << 16));
        final h = 1 + (bytes[27] | (bytes[28] << 8) | (bytes[29] << 16));
        return (w > 0 && h > 0) ? (width: w, height: h) : null;
      }
      if (tag == 'VP8 ' && bytes.length >= 30) {
        final w = (bytes[26] | (bytes[27] << 8)) & 0x3FFF;
        final h = (bytes[28] | (bytes[29] << 8)) & 0x3FFF;
        return (w > 0 && h > 0) ? (width: w, height: h) : null;
      }
      if (tag == 'VP8L' && bytes.length >= 25) {
        final bits = bytes[21] |
            (bytes[22] << 8) |
            (bytes[23] << 16) |
            (bytes[24] << 24);
        final w = (bits & 0x3FFF) + 1;
        final h = ((bits >> 14) & 0x3FFF) + 1;
        return (w > 0 && h > 0) ? (width: w, height: h) : null;
      }
    }
    return null;
  }

  // ---------------------------------------------------------------------------
  // Tier 2B: Bilibili PGC Structured Exact Match (16:9 Cover + Title Logo PNG)
  // ---------------------------------------------------------------------------

  Future<String> _ensureBiliBuvid3() async {
    if (_biliBuvid3.isNotEmpty) return _biliBuvid3;
    final existing = _biliBuvidFuture;
    if (existing != null) return existing;
    final task = () async {
      try {
        final resp = await _client.get(
          Uri.https('api.bilibili.com', '/x/frontend/finger/spi'),
          headers: const <String, String>{
            'User-Agent': _desktopUa,
            'Referer': 'https://www.bilibili.com/',
            'Accept': 'application/json',
          },
        ).timeout(domesticTimeout);
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
          final doc = jsonDecode(resp.body);
          final b3 = doc is Map && doc['data'] is Map
              ? (doc['data']['b_3'] ?? '').toString().trim()
              : '';
          if (b3.isNotEmpty) {
            _biliBuvid3 = b3;
            return b3;
          }
        }
      } catch (_) {}
      return 'INFOC000-0000-0000-0000-000000000000infoc';
    }();
    _biliBuvidFuture = task;
    try {
      return await task;
    } finally {
      if (identical(_biliBuvidFuture, task)) _biliBuvidFuture = null;
    }
  }

  Future<HeroArtworkBundle?> _resolveViaBilibili({
    required String cacheKey,
    required CanonicalMediaQuery query,
  }) async {
    final searchTypes = query.preferTv
        ? const <String>['media_bangumi', 'media_ft']
        : const <String>['media_ft', 'media_bangumi'];
    final buvid3 = await _ensureBiliBuvid3();
    final headers = <String, String>{
      'User-Agent': _desktopUa,
      'Referer': 'https://search.bilibili.com/',
      'Cookie': 'buvid3=$buvid3; b_nut=${_now().millisecondsSinceEpoch ~/ 1000}',
      'Accept': 'application/json',
    };

    for (final stype in searchTypes) {
      try {
        final uri = Uri.https(
          'api.bilibili.com',
          '/x/web-interface/search/type',
          <String, String>{
            'search_type': stype,
            'keyword': query.cleanedTitle,
          },
        );
        final resp =
            await _client.get(uri, headers: headers).timeout(domesticTimeout);
        if (resp.statusCode < 200 || resp.statusCode >= 300) continue;
        final decoded = jsonDecode(resp.body);
        final list = decoded is Map && decoded['data'] is Map
            ? decoded['data']['result']
            : null;
        if (list is! List) continue;

        for (final item in list.whereType<Map>().take(6)) {
          final candTitle = (item['title'] ?? '')
              .toString()
              .replaceAll(RegExp(r'<[^>]+>'), '')
              .trim();
          final orgTitle = (item['org_title'] ?? '').toString().trim();
          final pubtime = (item['pubtime'] as num?)?.toInt();
          final candYear = pubtime != null && pubtime > 0
              ? DateTime.fromMillisecondsSinceEpoch(pubtime * 1000, isUtc: true)
                  .year
                  .toString()
              : '';
          final desc = (item['desc'] ?? '').toString();
          final isTv = stype == 'media_bangumi' ||
              (item['season_type_name'] ?? '').toString().contains('剧') ||
              (item['season_type_name'] ?? '').toString().contains('番');

          final verdict = CanonicalArtworkMatcher.evaluate(
            query: query,
            candidateTitle: candTitle,
            candidateOriginalTitle: orgTitle,
            candidateYear: candYear,
            candidateIsTv: isTv,
            candidateExtraContext: desc,
            minScore: 85.0,
          );
          if (!verdict.accepted) continue;

          var bgUrl = (item['horizontal_cover_16_9'] ?? '').toString().trim();
          if (bgUrl.startsWith('//')) bgUrl = 'https:$bgUrl';
          if (bgUrl.startsWith('http://')) {
            bgUrl = bgUrl.replaceFirst('http://', 'https://');
          }
          final atIdx = bgUrl.indexOf('@');
          if (atIdx > 0) bgUrl = bgUrl.substring(0, atIdx);
          if (!TmdbUserConfig.isValidHttpUrl(bgUrl)) bgUrl = '';

          var logoUrl =
              (item['title_logo'] ?? item['logo'] ?? '').toString().trim();
          final ssid = (item['season_id'] ?? '').toString().trim();
          if (logoUrl.isEmpty && ssid.isNotEmpty) {
            try {
              final seasonResp = await _client.get(
                Uri.https(
                  'api.bilibili.com',
                  '/pgc/view/web/season',
                  <String, String>{'season_id': ssid},
                ),
                headers: headers,
              ).timeout(domesticTimeout);
              if (seasonResp.statusCode >= 200 && seasonResp.statusCode < 300) {
                final sDoc = jsonDecode(seasonResp.body);
                final sRes = sDoc is Map ? sDoc['result'] : null;
                if (sRes is Map) {
                  logoUrl = (sRes['title_logo'] ?? sRes['logo'] ?? '')
                      .toString()
                      .trim();
                  if (bgUrl.isEmpty) {
                    var hc = (sRes['horizontal_cover_169'] ??
                            sRes['horizontal_cover_16_9'] ??
                            '')
                        .toString()
                        .trim();
                    if (hc.startsWith('//')) hc = 'https:$hc';
                    if (hc.startsWith('http://')) {
                      hc = hc.replaceFirst('http://', 'https://');
                    }
                    final at = hc.indexOf('@');
                    if (at > 0) hc = hc.substring(0, at);
                    if (TmdbUserConfig.isValidHttpUrl(hc)) bgUrl = hc;
                  }
                }
              }
            } catch (_) {}
          }
          if (logoUrl.startsWith('//')) logoUrl = 'https:$logoUrl';
          if (logoUrl.startsWith('http://')) {
            logoUrl = logoUrl.replaceFirst('http://', 'https://');
          }

          StrictClearLogoResult? verifiedLogo;
          String diskPath = '';
          if (TmdbUserConfig.isValidHttpUrl(logoUrl) &&
              Uri.parse(logoUrl).path.toLowerCase().endsWith('.png')) {
            verifiedLogo = await _downloadAndVerifyLogo(
              url: logoUrl,
              headers: const <String, String>{
                'Referer': 'https://www.bilibili.com/',
              },
              timeout: domesticTimeout,
              allowCompactTitleLogo: true,
            );
            if (verifiedLogo != null) {
              diskPath = await _writePngToDisk(cacheKey, verifiedLogo.pngBytes);
            }
          }

          if (bgUrl.isEmpty && verifiedLogo == null) continue;
          final effectiveId =
              ssid.isNotEmpty ? ssid : (item['media_id'] ?? '').toString();
          return HeroArtworkBundle(
            cacheKey: cacheKey,
            title: query.cleanedTitle,
            year: query.year?.toString() ?? '',
            identity: ResolvedMediaIdentity(
              source: 'bilibili',
              externalId: effectiveId.isNotEmpty ? effectiveId : candTitle,
              matchedTitle: candTitle,
              matchedYear: candYear,
              isTv: isTv,
            ),
            backdropUrl: bgUrl,
            backdropHeaders: bgUrl.isNotEmpty
                ? const <String, String>{
                    'Referer': 'https://www.bilibili.com/',
                    'User-Agent': _desktopUa,
                  }
                : const <String, String>{},
            backdropSource: bgUrl.isNotEmpty ? 'bilibili' : '',
            backdropIsTextless: false,
            clearLogoPngBytes: verifiedLogo?.pngBytes,
            clearLogoDiskPath: diskPath,
            clearLogoWidth: verifiedLogo?.width ?? 0,
            clearLogoHeight: verifiedLogo?.height ?? 0,
            clearLogoDarkInk: verifiedLogo?.isDarkInk ?? false,
            clearLogoSource: verifiedLogo != null ? 'bilibili' : '',
            resolvedAt: _now().toUtc(),
          );
        }
      } catch (_) {}
    }
    return null;
  }

  Future<StrictClearLogoResult?> _downloadAndVerifyLogo({
    required String url,
    required Map<String, String> headers,
    required Duration timeout,
    bool allowCompactTitleLogo = false,
  }) async {
    final uri = Uri.tryParse(url.trim());
    if (uri == null ||
        (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.isEmpty) {
      return null;
    }
    try {
      final resp = await _client.get(
        uri,
        headers: <String, String>{
          'User-Agent': _desktopUa,
          'Accept': 'image/png,image/*;q=0.8',
          ...headers,
        },
      ).timeout(timeout);
      if (resp.statusCode < 200 || resp.statusCode >= 300) return null;
      final bytes = resp.bodyBytes;
      if (bytes.length > _maxLogoBytes ||
          !StrictClearLogoVerifier.hasPngSignature(bytes)) {
        return null;
      }
      try {
        return await Isolate.run(
          () => StrictClearLogoVerifier.verifyAndTrim(
            bytes,
            allowCompactTitleLogo: allowCompactTitleLogo,
          ),
        );
      } catch (_) {
        return StrictClearLogoVerifier.verifyAndTrim(
          bytes,
          allowCompactTitleLogo: allowCompactTitleLogo,
        );
      }
    } catch (_) {
      return null;
    }
  }

  static String _normalizeDoubanStillUrl(String raw) {
    var u = raw.trim();
    if (u.isEmpty) return '';
    if (u.startsWith('//')) u = 'https:$u';
    if (u.startsWith('http://') && u.contains('doubanio.com')) {
      u = u.replaceFirst('http://', 'https://');
    }
    if (u.contains('doubanio.com')) {
      u = u.replaceFirst('img9.doubanio.com', 'img3.doubanio.com');
      if (u.endsWith('.webp')) {
        u = '${u.substring(0, u.length - 5)}.jpg';
      }
    }
    return TmdbUserConfig.isValidHttpUrl(u) ? u : '';
  }

  static String _randomBid() {
    const chars =
        'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
    final rng = math.Random();
    return List<String>.generate(11, (_) => chars[rng.nextInt(chars.length)])
        .join();
  }

  // ---------------------------------------------------------------------------
  // Persistent Disk Cache (`artwork_v2/`)
  // ---------------------------------------------------------------------------

  Future<String> _writePngToDisk(String cacheKey, Uint8List pngBytes) async {
    final dir = _cacheDir;
    if (dir == null || pngBytes.isEmpty) return '';
    try {
      if (!await dir.exists()) await dir.create(recursive: true);
      final target =
          '${dir.path}${Platform.pathSeparator}${_cacheFileHash(cacheKey)}.png';
      await _writeAtomically(target, pngBytes);
      return target;
    } catch (_) {
      return '';
    }
  }

  Future<HeroArtworkBundle> _writeToDisk(HeroArtworkBundle bundle) async {
    final dir = _cacheDir;
    if (dir == null) return bundle;
    try {
      if (!await dir.exists()) await dir.create(recursive: true);
      final hash = _cacheFileHash(bundle.cacheKey);
      var persisted = bundle;
      // Persist the winning ClearLogo PNG once here (eliminates parallel
      // resolver disk overwrite races across Stage 1 / Stage 2).
      if (bundle.clearLogoPngBytes != null &&
          bundle.clearLogoPngBytes!.isNotEmpty) {
        final pngPath = await _writePngToDisk(
          bundle.cacheKey,
          bundle.clearLogoPngBytes!,
        );
        if (pngPath.isNotEmpty && pngPath != bundle.clearLogoDiskPath) {
          persisted = persisted.copyWith(clearLogoDiskPath: pngPath);
        }
      }
      if (persisted.backdropMemoryBytes != null &&
          persisted.backdropMemoryBytes!.isNotEmpty) {
        final bgPath = '${dir.path}${Platform.pathSeparator}${hash}_bg.img';
        await _writeAtomically(bgPath, persisted.backdropMemoryBytes!);
      }
      if (persisted.portraitPosterMemoryBytes != null &&
          persisted.portraitPosterMemoryBytes!.isNotEmpty) {
        final vtPath = '${dir.path}${Platform.pathSeparator}${hash}_vt.img';
        await _writeAtomically(vtPath, persisted.portraitPosterMemoryBytes!);
      }
      final target = '${dir.path}${Platform.pathSeparator}$hash.json';
      final bytes =
          Uint8List.fromList(utf8.encode(jsonEncode(persisted.toMetaJson())));
      await _writeAtomically(target, bytes);
      return persisted;
    } catch (_) {
      return bundle;
    }
  }

  Future<void> _writeAtomically(String targetPath, Uint8List bytes) async {
    final tmpPath =
        '$targetPath.tmp.${DateTime.now().microsecondsSinceEpoch}.${math.Random().nextInt(1 << 20)}';
    final tmp = File(tmpPath);
    try {
      await tmp.writeAsBytes(bytes, flush: true);
      await tmp.rename(targetPath);
    } catch (_) {
      try {
        if (await tmp.exists()) await tmp.delete();
      } catch (_) {}
    }
  }

  Future<HeroArtworkBundle?> _readFromDisk(String cacheKey) async {
    final dir = _cacheDir;
    if (dir == null) return null;
    try {
      final hash = _cacheFileHash(cacheKey);
      final metaFile = File(
        '${dir.path}${Platform.pathSeparator}$hash.json',
      );
      if (!await metaFile.exists()) return null;
      final decoded = jsonDecode(await metaFile.readAsString());
      if (decoded is! Map) return null;
      final map = Map<String, dynamic>.from(decoded);
      final pngPath = (map['clearLogoDiskPath'] ?? '').toString().trim();
      Uint8List? pngBytes;
      String effectivePath = '';
      if (pngPath.isNotEmpty) {
        final pngFile = File(pngPath);
        if (await pngFile.exists()) {
          final loaded = await pngFile.readAsBytes();
          if (StrictClearLogoVerifier.hasPngSignature(loaded)) {
            pngBytes = loaded;
            effectivePath = pngPath;
          }
        }
      }
      Uint8List? bgBytes;
      final bgFile = File('${dir.path}${Platform.pathSeparator}${hash}_bg.img');
      if (await bgFile.exists()) {
        final loadedBg = await bgFile.readAsBytes();
        if (_looksLikeValidImage(loadedBg)) {
          bgBytes = loadedBg;
        }
      }
      Uint8List? vtBytes;
      final vtFile = File('${dir.path}${Platform.pathSeparator}${hash}_vt.img');
      if (await vtFile.exists()) {
        final loadedVt = await vtFile.readAsBytes();
        if (_looksLikeValidImage(loadedVt)) {
          vtBytes = loadedVt;
        }
      }
      var parsed = HeroArtworkBundle.fromMetaJson(
        map,
        clearLogoPngBytes: pngBytes,
        clearLogoDiskPath: effectivePath,
      );
      if (parsed != null && (bgBytes != null || vtBytes != null)) {
        parsed = parsed.copyWith(
          backdropMemoryBytes: bgBytes,
          portraitPosterMemoryBytes: vtBytes,
        );
      }
      if (parsed == null || parsed.isEmpty) return null;
      if (_now().toUtc().difference(parsed.resolvedAt.toUtc()) >
          positiveCacheTtl) {
        return null;
      }
      return parsed;
    } catch (_) {
      return null;
    }
  }

  String get cacheDirectoryPath => _cacheDir?.path ?? '';

  Future<int> diskCacheBytes() async {
    final dir = _cacheDir;
    if (dir == null) return 0;
    try {
      if (!await dir.exists()) return 0;
      var total = 0;
      await for (final entity in dir.list(recursive: true, followLinks: false)) {
        if (entity is File) {
          try {
            total += await entity.length();
          } catch (_) {}
        }
      }
      return total;
    } catch (_) {
      return 0;
    }
  }

  /// Clears both memory and on-disk artwork caches (exposed in Settings).
  Future<void> clearCache({bool deleteDiskFiles = true}) async {
    _memoryCache.clear();
    _negativeCache.clear();
    _hostCircuitUntil.clear();
    revision.value += 1;
    if (deleteDiskFiles && _cacheDir != null) {
      try {
        if (await _cacheDir!.exists()) {
          await _cacheDir!.delete(recursive: true);
        }
      } catch (_) {}
    }
  }
}

class _TmdbResolution {
  final HeroArtworkBundle bundle;
  final String imdbId;
  final List<String> latinAliases;
  final bool? isChineseOrigin;

  const _TmdbResolution({
    required this.bundle,
    this.imdbId = '',
    this.latinAliases = const <String>[],
    this.isChineseOrigin,
  });
}

class _PublicTmdbGalleryResolution {
  final HeroArtworkBundle? bundle;
  final String mediaType;
  final String tmdbId;
  final String matchedTitle;
  final String matchedYear;
  final List<String> latinAliases;
  final bool? isChineseOrigin;

  const _PublicTmdbGalleryResolution({
    this.bundle,
    required this.mediaType,
    required this.tmdbId,
    required this.matchedTitle,
    required this.matchedYear,
    this.latinAliases = const <String>[],
    this.isChineseOrigin,
  });
}

class _MaoyanResolution {
  final HeroArtworkBundle? bundle;
  final List<String> latinAliases;
  final int? matchedYear;
  final bool? isChineseOrigin;

  const _MaoyanResolution({
    required this.bundle,
    required this.latinAliases,
    this.matchedYear,
    this.isChineseOrigin,
  });
}

class _DoubanResolution {
  final HeroArtworkBundle? bundle;
  final List<String> latinAliases;
  final int? matchedYear;
  final bool? isChineseOrigin;

  const _DoubanResolution({
    required this.bundle,
    required this.latinAliases,
    this.matchedYear,
    this.isChineseOrigin,
  });
}
