// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:collection';
import 'dart:io' show Platform;
import 'dart:math' as math;

import 'package:flutter/foundation.dart';

import '../ohos_runtime.dart';
import 'block_filter.dart';
import 'provider.dart';
import 'windows_danmu_provider.dart';

class _RefreshFlight {
  final int fromEpoch;
  final Completer<DanmuEpisodeSession?> completer =
      Completer<DanmuEpisodeSession?>();

  _RefreshFlight(this.fromEpoch);
}

/// Windowed 30-second danmu cache with signed effective-clock snapshots, 3-window LRU pinning
/// (`{w-1, w, w+1}`), 60% prefetch, HTTP 410 singleflight epoch refresh, and 180ms seek debounce.
///
/// Automatically disabled when [OhosRuntime.isOhos] is true.
class DanmuSegmentCache extends ChangeNotifier {
  static const int windowDurationMs = 30000;
  static const int maxCommentLifetimeMs = 12000;
  static int get visibleLifetimeMs=>Platform.isWindows?15200:maxCommentLifetimeMs;
  int? _lastRawMs;
  static const int prefetchOffsetMs = 18000;
  static const int maxCachedWindows = 24;
  static const int maxWindowItems = 1500;
  static const int maxTotalItems = 18000;
  static const int maxSession410Refreshes = 3;
  static const int seekDebounceMs = 180;

  final DanmuProvider provider;
  final ValueChanged<DanmuCandidate>? onTrackChanged;
  bool _playing = false;
  int? _reviewedWindow;
  DanmuCancelToken? _reviewToken;
  bool get _hidden => Platform.isWindows && !_scroll && !_top && !_bottom;

  void _cancelReview() {
    _reviewToken?.cancel();
    _reviewToken = null;
    _reviewedWindow = null;
  }

  /// Review only the visible, settled window. An in-flight prefetch can
  /// become current without another read, so check both ticks and completions.
  void _reviewCurrent() {
    final native = provider;
    final session = _activeSession;
    final index = _currentPinnedWindow;
    if (native is! WindowsDanmuProvider || _disposed || _hidden ||
        !_playing || _seeking || session == null || !session.segmented ||
        _reviewedWindow == index) {
      return;
    }
    final rows = _windowCache[index];
    final token = DanmuCancelToken();
    final review = native.reviewWindow(session, index, rows,
        WindowsDanmuVisibility(_scroll, _top, _bottom, _blockFilter), token);
    if (rows != null || review != null) _reviewedWindow = index;
    if (review == null) return;

    _reviewToken = token;
    _beginTask();
    () async {
      try {
        final result = await review;
        if (result == null || token.isCancelled || _disposed || _seeking ||
            !_playing || _hidden || !identical(_activeSession, session) ||
            _currentPinnedWindow != index) {
          return;
        }
        // Commit the source, session, rows and label together. Discard old
        // neighbouring windows and lanes, even if the two sources reuse IDs.
        _reviewToken = null;
        _cancelInFlight(cancelOpen: true);
        _bindGeneration++;
        _layoutEpoch++;
        _activeSession = native.adopt(result);
        _boundEpisodeId = result.candidate.boundEpisodeId;
        _windowCache.clear();
        _totalCachedItems = 0;
        _retryIndex = null;
        _reviewedWindow = index;
        _putWindow(index, result.items);
        onTrackChanged?.call(result.candidate);
        notifyListeners();
      } on DanmuCancelledException {
        // The new position, filter or session owns the next review.
      } on FormatException {
        // A malformed alternative must leave the displayed track alone.
      } finally {
        if (_reviewToken == token) _reviewToken = null;
        _endTask();
      }
    }();
  }

  final int _seekDebounceMs;

  // Access-order LRU via LinkedHashMap (remove + re-insert on touch)
  final LinkedHashMap<int, List<DanmuItem>> _windowCache =
      LinkedHashMap<int, List<DanmuItem>>();
  final Map<int, DanmuCancelToken> _inFlightWindows = <int, DanmuCancelToken>{};
  final Set<int> _retried410Windows = <int>{};

  String _boundEpisodeId = '';
  DanmuEpisodeSession? _activeSession;
  DanmuCancelToken? _openToken;
  int _bindGeneration = 0;
  int _sessionEpoch = 0;
  int _session410RefreshCount = 0;
  _RefreshFlight? _activeRefreshFlight;
  int? _activePrefetchWindow;
  int? _pendingWindowAfterOpen;

  int _timeOffsetMs = 0;
  int _currentPinnedWindow = 0;
  int _totalCachedItems = 0;
  bool _seeking = false;
  Timer? _seekTimer;
  DanmuBlockFilter _blockFilter = DanmuBlockFilter.empty;
  bool _disposed = false;
  int _activeTaskCount = 0;
  Completer<void>? _idleCompleter;
  int _snapshotDataVersion = 0;
  int? _cachedPairWindow;
  int _cachedPairVersion = -1;
  List<DanmuItem> _cachedPairItems = const <DanmuItem>[];
  // Only colliding cross-window IDs need an expiry check on a new slice.
  final _previousTimes = <DanmuItem,int>{};
  int _cachedSliceStart = -1;
  int _cachedSliceEnd = -1;
  List<DanmuItem> _cachedSliceItems = const <DanmuItem>[];

  DanmuSegmentCache({
    required this.provider,
    this.onTrackChanged,
    int seekDebounceMs = DanmuSegmentCache.seekDebounceMs,
  }) : _seekDebounceMs = math.max(0, seekDebounceMs);

  static int computeEffectiveMs(int rawPositionMs, int timeOffsetMs) =>
      rawPositionMs + timeOffsetMs;

  static int computeFetchWindowIndex(int effectiveMs) =>
      effectiveMs < 0 ? 0 : effectiveMs ~/ windowDurationMs;

  int? _retryIndex;
  DateTime? _retryAfter;
  int _layoutEpoch = 0;
  bool _scroll = true, _top = true, _bottom = true;
  void setVisibleModes({required bool scroll, required bool top, required bool bottom}) {
    if (!Platform.isWindows || (_scroll == scroll && _top == top && _bottom == bottom)) return;
    _scroll = scroll;
    _top = top;
    _bottom = bottom;
    _cancelReview();
    if (_hidden) {
      _layoutEpoch++;
      _pendingWindowAfterOpen = null;
      cancelPendingRequests();
    }
    _invalidateSnapshotCache();
    if (!_disposed) notifyListeners();
  }
  bool _allowed(DanmuItem item) =>
      (item.mode == 1 ? _scroll : item.mode == 4 ? _bottom : _top) &&
      (_blockFilter.isEmpty || !_blockFilter.isBlocked(item.text));

  int get layoutEpoch => _layoutEpoch;
  int get timeOffsetMs => _timeOffsetMs;
  int get sessionEpoch => _sessionEpoch;
  int get session410RefreshCount => _session410RefreshCount;
  int get cachedWindowCount => _windowCache.length;
  int get totalCachedItemCount => _totalCachedItems;
  bool get isDisposed => _disposed;
  DanmuEpisodeSession? get currentSession => _activeSession;
  bool isWindowCached(int windowIndex) => _windowCache.containsKey(windowIndex);

  /// Cancels any armed seek debounce timer and in-flight window fetches without
  /// closing the bound episode session (e.g. when danmu is toggled off).
  void cancelPendingRequests() {
    if (_disposed) return;
    _cancelInFlight(cancelOpen: false);
    _seeking = false;
    _checkIdle();
  }

  void _invalidateSnapshotCache() {
    _snapshotDataVersion++;
    _cachedPairWindow = null;
    _previousTimes.clear();
    _cachedPairVersion = -1;
    _cachedPairItems = const <DanmuItem>[];
    _cachedSliceStart = -1;
    _cachedSliceEnd = -1;
    _cachedSliceItems = const <DanmuItem>[];
  }

  void setBlockFilter(DanmuBlockFilter filter) {
    if (provider is WindowsDanmuProvider && _blockFilter.ruleKey != filter.ruleKey) {
      _cancelReview();
    }
    _blockFilter = filter;
    _invalidateSnapshotCache();
    if (!_disposed) notifyListeners();
  }

  void setTimeOffsetMs(int offsetMs) {
    final previous=_timeOffsetMs;
    _timeOffsetMs = offsetMs.clamp(-30000, 30000);
    if(Platform.isWindows&&previous!=_timeOffsetMs&&_lastRawMs!=null){
      _cancelReview();
      onPlaybackTick(_lastRawMs!,playing:false);
    }
    _invalidateSnapshotCache();
    if (!_disposed) notifyListeners();
  }

  /// Binds preloaded [items] (e.g. from AI online danmu search) directly into
  /// memory without going through [DanmuProvider.openSession], populates the
  /// active playback window immediately, and enables normal seek/offset/filter
  /// rendering across all player kernels.
  void bindPreloadedItems(
    List<DanmuItem> items, {
    required String sessionId,
    int initialPositionMs = 0,
    bool playing = false,
  }) {
    if (_disposed || OhosRuntime.isOhos) return;
    _cancelInFlight(cancelOpen: true);
    _bindGeneration++;
    _layoutEpoch++;

    final cleanId = sessionId.trim().isEmpty ? 'ai_online_danmu' : sessionId.trim();
    final dedup = <String, DanmuItem>{};
    final sortedInput = List<DanmuItem>.from(items)..sort(DanmuItem.compareOrder);
    for (final item in sortedInput) {
      if (item.timeMs < 0 || item.text.trim().isEmpty) continue;
      dedup.putIfAbsent(item.id, () => item);
      if (dedup.length >= maxTotalItems) break;
    }
    final normalized = List<DanmuItem>.unmodifiable(dedup.values);

    _boundEpisodeId = cleanId;
    _activeSession = DanmuEpisodeSession(
      boundEpisodeId: cleanId,
      segmented: false,
      preloadComments: normalized,
    );
    _sessionEpoch = 0;
    _session410RefreshCount = 0;
    _activeRefreshFlight = null;
    _retried410Windows.clear();
    _windowCache.clear();
    _totalCachedItems = 0;
    _pendingWindowAfterOpen = null;
    _seeking = false;
    _invalidateSnapshotCache();

    final effectiveMs = computeEffectiveMs(initialPositionMs, _timeOffsetMs);
    final w = computeFetchWindowIndex(effectiveMs);
    _currentPinnedWindow = w;
    if (normalized.isNotEmpty) {
      _putWindow(w, _slicePreloadedWindow(normalized, w));
      final nextW = w + 1;
      if (playing &&
          effectiveMs >= (w * windowDurationMs) + prefetchOffsetMs &&
          !_windowCache.containsKey(nextW)) {
        _putWindow(nextW, _slicePreloadedWindow(normalized, nextW));
      }
    }
    if (!_disposed) notifyListeners();
  }

  static List<DanmuItem> _slicePreloadedWindow(
    List<DanmuItem> sorted,
    int windowIndex,
  ) {
    if (sorted.isEmpty || windowIndex < 0) return const <DanmuItem>[];
    final startMs = windowIndex * windowDurationMs;
    final endMs = startMs + windowDurationMs;
    var lo = 0;
    var hi = sorted.length;
    while (lo < hi) {
      final mid = (lo + hi) >>> 1;
      if (sorted[mid].timeMs < startMs) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    final out = <DanmuItem>[];
    for (var i = lo; i < sorted.length && (Platform.isWindows || out.length < maxWindowItems); i++) {
      final item = sorted[i];
      if (item.timeMs >= endMs) break;
      if (item.timeMs >= startMs) {
        out.add(item);
      }
    }
    return Platform.isWindows?spreadDanmu(out,maxWindowItems):out;
  }

  Future<void> bindSession(String boundEpisodeId) async {
    if (_disposed || OhosRuntime.isOhos) return;
    _cancelInFlight(cancelOpen: true);
    _bindGeneration++;
    _layoutEpoch++;
    final gen = _bindGeneration;

    _retryIndex = null;
    _retryAfter = null;
    _boundEpisodeId = boundEpisodeId.trim();
    _lastRawMs=null;
    _activeSession = null;
    _sessionEpoch = 0;
    _session410RefreshCount = 0;
    _activeRefreshFlight = null;
    _retried410Windows.clear();
    _windowCache.clear();
    _totalCachedItems = 0;
    _currentPinnedWindow = 0;
    _pendingWindowAfterOpen = null;
    _seeking = false;
    _invalidateSnapshotCache();

    if (_boundEpisodeId.isEmpty) {
      if (!_disposed) notifyListeners();
      return;
    }

    final token = DanmuCancelToken();
    _openToken = token;
    _beginTask();
    try {
      final session = await provider.openSession(
        _boundEpisodeId,
        cancelToken: token,
      );
      if (_disposed || gen != _bindGeneration || token.isCancelled) return;
      _activeSession = session;
      _openToken = null;
      final pendingW = _pendingWindowAfterOpen;
      _pendingWindowAfterOpen = null;
      if (!_seeking && pendingW != null && pendingW >= 0) {
        _startWindowFetch(pendingW, isPrefetch: false, gen: gen);
      }
      if (!_disposed) notifyListeners();
    } catch (_) {
      if (gen == _bindGeneration) {
        _openToken = null;
      }
    } finally {
      _endTask();
    }
  }

  void onPlaybackTick(int rawPositionMs, {required bool playing}) {
    if (_disposed || OhosRuntime.isOhos || _boundEpisodeId.isEmpty) return;
    _lastRawMs=rawPositionMs;
    _playing = playing;
    if (_hidden) return;
    final effectiveMs = computeEffectiveMs(rawPositionMs, _timeOffsetMs);
    final w = computeFetchWindowIndex(effectiveMs);
    if (provider is WindowsDanmuProvider && (w != _currentPinnedWindow || !playing)) {
      _cancelReview();
      final next = _activePrefetchWindow;
      if (!playing && next != null && next != w) {
        _inFlightWindows.remove(next)?.cancel();
        _activePrefetchWindow = null;
      }
    }
    _currentPinnedWindow = w;
    _evictIfNeeded();
    if (_seeking) return;

    if (_activeSession == null) {
      _pendingWindowAfterOpen = w;
      return;
    }

    if (!_windowCache.containsKey(w) && !_inFlightWindows.containsKey(w)) {
      _startWindowFetch(w, isPrefetch: false, gen: _bindGeneration);
    }

    // A native read may cover several adjacent windows. Let the current
    // operation populate its coverage before deciding to start another one.
    if (provider is SerialDanmuProvider && !_windowCache.containsKey(w)) return;
    _reviewCurrent();
    if (_reviewToken != null) return;
    final windowStartMs = w * windowDurationMs;
    if (playing && effectiveMs >= windowStartMs + prefetchOffsetMs) {
      final nextW = w + 1;
      if (_activePrefetchWindow == null &&
          !_windowCache.containsKey(nextW) &&
          !_inFlightWindows.containsKey(nextW)) {
        _startWindowFetch(nextW, isPrefetch: true, gen: _bindGeneration);
      }
    }
  }

  void onSeekChanged(int targetRawPositionMs) {
    if (_disposed || OhosRuntime.isOhos) return;
    _lastRawMs=targetRawPositionMs;
    if (_hidden) return;
    _seeking = true;
    _cancelInFlight(cancelOpen: false);
    if (Platform.isWindows) {
      _layoutEpoch++;
      notifyListeners();
    }
    final gen = _bindGeneration;

    void settle() {
      if (_disposed || gen != _bindGeneration) return;
      _seeking = false;
      _seekTimer = null;
      final effectiveMs = computeEffectiveMs(targetRawPositionMs, _timeOffsetMs);
      final targetW = computeFetchWindowIndex(effectiveMs);
      _currentPinnedWindow = targetW;
      _evictIfNeeded();
      if (_activeSession == null) {
        _pendingWindowAfterOpen = targetW;
        return;
      }
      if (!_windowCache.containsKey(targetW) &&
          !_inFlightWindows.containsKey(targetW)) {
        _startWindowFetch(targetW, isPrefetch: false, gen: gen);
      }
      _reviewCurrent();
      _checkIdle();
    }

    if (_seekDebounceMs == 0) {
      settle();
    } else {
      _seekTimer = Timer(Duration(milliseconds: _seekDebounceMs), settle);
    }
  }

  List<DanmuItem> snapshotForPosition(int rawPositionMs) {
    if (_disposed || OhosRuntime.isOhos) return const <DanmuItem>[];
    final effectiveMs = computeEffectiveMs(rawPositionMs, _timeOffsetMs);
    // Signed effective clock: negative effectiveMs returns empty list so 0.0s danmu never freeze!
    if (effectiveMs < 0) return const <DanmuItem>[];

    final w = effectiveMs ~/ windowDurationMs;
    if (_cachedPairWindow != w || _cachedPairVersion != _snapshotDataVersion) {
      _rebuildWindowPairCache(w);
    }
    final pairItems = _cachedPairItems;
    if (pairItems.isEmpty) return const <DanmuItem>[];

    final minTimeMs = effectiveMs - visibleLifetimeMs;
    var lo = 0;
    var hi = pairItems.length;
    while (lo < hi) {
      final mid = (lo + hi) >>> 1;
      if (pairItems[mid].timeMs < minTimeMs) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    final start = lo;

    lo = start;
    hi = pairItems.length;
    while (lo < hi) {
      final mid = (lo + hi) >>> 1;
      if (pairItems[mid].timeMs <= effectiveMs) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    final end = lo;

    if (start >= end) {
      _cachedSliceStart = start;
      _cachedSliceEnd = start;
      _cachedSliceItems = const <DanmuItem>[];
      return const <DanmuItem>[];
    }
    if (start == _cachedSliceStart && end == _cachedSliceEnd) {
      return _cachedSliceItems;
    }
    _cachedSliceStart = start;
    _cachedSliceEnd = end;
    _cachedSliceItems = List<DanmuItem>.unmodifiable(
      _previousTimes.isEmpty ? pairItems.getRange(start,end) :
        pairItems.getRange(start,end).where((item) {
          final earlier = _previousTimes[item];
          return earlier == null || earlier < minTimeMs;
        }),
    );
    return _cachedSliceItems;
  }

  void _rebuildWindowPairCache(int windowIndex) {
    final prevItems = windowIndex > 0 ? _touchWindow(windowIndex - 1) : null;
    final currItems = _touchWindow(windowIndex);
    _cachedPairWindow = windowIndex;
    _previousTimes.clear();
    _cachedPairVersion = _snapshotDataVersion;
    _cachedSliceStart = -1;
    _cachedSliceEnd = -1;
    _cachedSliceItems = const <DanmuItem>[];

    if ((prevItems == null || prevItems.isEmpty) &&
        (currItems == null || currItems.isEmpty)) {
      _cachedPairItems = const <DanmuItem>[];
      return;
    }

    if (!Platform.isWindows) {
      final merged = <String, DanmuItem>{};
      final hasFilter = !_blockFilter.isEmpty;
      void addAll(List<DanmuItem>? source) {
        if (source == null || source.isEmpty) return;
        for (var i = 0; i < source.length; i++) {
          final item = source[i];
          if (hasFilter && _blockFilter.isBlocked(item.text)) continue;
          merged.putIfAbsent(item.id, () => item);
        }
      }

      addAll(prevItems);
      addAll(currItems);
      if (merged.isEmpty) {
        _cachedPairItems = const <DanmuItem>[];
        return;
      }
      final sorted = merged.values.toList(growable: false);
      sorted.sort(DanmuItem.compareOrder);
      _cachedPairItems = sorted;
      return;
    }
    final previous = <String,DanmuItem>{};
    final boundary = windowIndex * windowDurationMs - visibleLifetimeMs;
    if (prevItems != null) {
      for (final item in prevItems) {
        if (item.timeMs < boundary || !_allowed(item)) continue;
        previous.putIfAbsent(item.id, () => item);
      }
    }
    final sorted = previous.values.toList();
    if (currItems != null) {
      final seen = <String>{};
      for (final item in currItems) {
        if (!_allowed(item) || !seen.add(item.id)) continue;
        final older = previous[item.id];
        if (older != null && older.timeMs == item.timeMs) continue;
        if (older != null) _previousTimes[item] = older.timeMs;
        sorted.add(item);
      }
    }
    sorted.sort(DanmuItem.compareOrder);
    _cachedPairItems = sorted;
  }

  List<DanmuItem>? _touchWindow(int windowIndex) {
    final existing = _windowCache.remove(windowIndex);
    if (existing != null) {
      _windowCache[windowIndex] = existing;
    }
    return existing;
  }

  void _startWindowFetch(
    int windowIndex, {
    required bool isPrefetch,
    required int gen,
  }) {
    final sessionSnapshot = _activeSession;
    if (_hidden || sessionSnapshot == null || windowIndex < 0) return;
    if (_windowCache.containsKey(windowIndex) ||
        _inFlightWindows.containsKey(windowIndex)) {
      return;
    }
    if (provider is WindowsDanmuProvider && !isPrefetch) {
      // On a seek, restore a known winner directly instead of first fetching
      // the same time span from the source used just before the seek.
      _reviewCurrent();
      if (_reviewToken != null) return;
    }
    if (_retryIndex == windowIndex && _retryAfter?.isAfter(DateTime.now()) == true) {
      return;
    }
    final epochSnapshot = _sessionEpoch;
    final token = DanmuCancelToken();
    _inFlightWindows[windowIndex] = token;
    if (isPrefetch) {
      _activePrefetchWindow = windowIndex;
    }
    _beginTask();

    () async {
      try {
        final items = await _fetchWith410Handling(
          sessionSnapshot,
          epochSnapshot,
          windowIndex,
          gen,
          token,
        );
        if (items != null &&
            !_disposed &&
            gen == _bindGeneration &&
            !token.isCancelled) {
          _putWindow(windowIndex, items);
          notifyListeners();
          if (windowIndex == _currentPinnedWindow) _reviewCurrent();
        }
      } catch (_) {
        // A confirmed empty window is cached. A failed native request is
        // retryable, but must not spawn another process on every frame.
        if (provider is SerialDanmuProvider && !token.isCancelled &&
            !_disposed && gen == _bindGeneration) {
          _retryIndex = windowIndex;
          _retryAfter = DateTime.now().add(const Duration(seconds: 5));
        }
      } finally {
        if (_inFlightWindows[windowIndex] == token) {
          _inFlightWindows.remove(windowIndex);
          if (isPrefetch && _activePrefetchWindow == windowIndex) {
            _activePrefetchWindow = null;
          }
        }
        _endTask();
      }
    }();
  }

  Future<List<DanmuItem>?> _fetchWith410Handling(
    DanmuEpisodeSession sessionSnapshot,
    int usedEpoch,
    int windowIndex,
    int gen,
    DanmuCancelToken token,
  ) async {
    if (!sessionSnapshot.segmented &&
        sessionSnapshot.preloadComments.isNotEmpty) {
      return _slicePreloadedWindow(sessionSnapshot.preloadComments, windowIndex);
    }
    final native = provider;
    if (native is WindowsDanmuProvider) {
      return native.readTrack(sessionSnapshot, windowIndex, cancelToken: token);
    }
    try {
      return await provider.fetchWindow(
        sessionSnapshot,
        windowIndex,
        cancelToken: token,
      );
    } on DanmuHttpException catch (ex) {
      if (ex.statusCode != 410) rethrow;
      final retrySession = await _resolveSingleflight410Refresh(
        usedEpoch,
        windowIndex,
        gen,
        token,
      );
      if (retrySession == null) return const <DanmuItem>[];
      try {
        return await provider.fetchWindow(
          retrySession,
          windowIndex,
          cancelToken: token,
        );
      } on DanmuHttpException catch (retryErr) {
        if (retryErr.statusCode == 410) {
          return const <DanmuItem>[];
        }
        rethrow;
      }
    }
  }

  Future<DanmuEpisodeSession?> _resolveSingleflight410Refresh(
    int usedEpoch,
    int windowIndex,
    int gen,
    DanmuCancelToken token,
  ) async {
    if (_disposed || gen != _bindGeneration || token.isCancelled) return null;
    if (_retried410Windows.contains(windowIndex)) {
      return null;
    }
    _retried410Windows.add(windowIndex);

    // Already refreshed to newer epoch by another concurrent caller
    if (_sessionEpoch > usedEpoch && _activeSession != null) {
      return _activeSession;
    }

    // Join in-flight singleflight refresh for the same epoch
    final existingFlight = _activeRefreshFlight;
    if (existingFlight != null && existingFlight.fromEpoch == usedEpoch) {
      return existingFlight.completer.future;
    }

    if (_session410RefreshCount >= maxSession410Refreshes) {
      return null;
    }
    _session410RefreshCount++;
    final flight = _RefreshFlight(usedEpoch);
    _activeRefreshFlight = flight;

    try {
      final refreshed = await provider.openSession(
        _boundEpisodeId,
        cancelToken: token,
      );
      if (!_disposed && gen == _bindGeneration) {
        _activeSession = refreshed;
        _sessionEpoch++;
        if (_activeRefreshFlight == flight) _activeRefreshFlight = null;
        if (!flight.completer.isCompleted) {
          flight.completer.complete(refreshed);
        }
        return refreshed;
      }
      if (_activeRefreshFlight == flight) _activeRefreshFlight = null;
      if (!flight.completer.isCompleted) flight.completer.complete(null);
      return null;
    } catch (_) {
      if (_activeRefreshFlight == flight) _activeRefreshFlight = null;
      if (!flight.completer.isCompleted) flight.completer.complete(null);
      return null;
    }
  }

  void _putWindow(int windowIndex, List<DanmuItem> items) {
    final bounded = Platform.isWindows&&items.length>maxWindowItems
        ? List<DanmuItem>.unmodifiable(spreadDanmu(List.of(items)..sort(DanmuItem.compareOrder),maxWindowItems))
        : items.length > maxWindowItems
        ? List<DanmuItem>.unmodifiable(items.subListSafe(0, maxWindowItems))
        : List<DanmuItem>.unmodifiable(items);
    final prev = _windowCache.remove(windowIndex);
    if (prev != null) {
      _totalCachedItems -= prev.length;
    }
    _windowCache[windowIndex] = bounded;
    _totalCachedItems += bounded.length;
    _invalidateSnapshotCache();
    _evictIfNeeded();
  }

  bool _isPinned(int windowIndex) {
    final prev = math.max(0, _currentPinnedWindow - 1);
    return windowIndex == prev ||
        windowIndex == _currentPinnedWindow ||
        windowIndex == _currentPinnedWindow + 1;
  }

  void _evictIfNeeded() {
    var evicted = false;
    while (_windowCache.length > maxCachedWindows ||
        _totalCachedItems > maxTotalItems) {
      int? victim;
      for (final key in _windowCache.keys) {
        if (!_isPinned(key)) {
          victim = key;
          break;
        }
      }
      if (victim == null) break;
      final removed = _windowCache.remove(victim);
      if (removed != null) {
        _totalCachedItems -= removed.length;
        evicted = true;
      }
    }
    if (evicted) {
      _invalidateSnapshotCache();
    }
  }

  void _cancelInFlight({required bool cancelOpen}) {
    _cancelReview();
    _seekTimer?.cancel();
    _seekTimer = null;
    for (final token in _inFlightWindows.values) {
      token.cancel();
    }
    _inFlightWindows.clear();
    _activePrefetchWindow = null;
    if (cancelOpen) {
      _openToken?.cancel();
      _openToken = null;
    }
  }

  void _beginTask() {
    _activeTaskCount++;
  }

  void _endTask() {
    _activeTaskCount = math.max(0, _activeTaskCount - 1);
    _checkIdle();
  }

  void _checkIdle() {
    if (_activeTaskCount == 0 && _seekTimer == null) {
      final c = _idleCompleter;
      _idleCompleter = null;
      if (c != null && !c.isCompleted) {
        c.complete();
      }
    }
  }

  Future<void> waitUntilIdle({
    Duration timeout = const Duration(seconds: 5),
  }) async {
    if (_activeTaskCount == 0 && _seekTimer == null) return;
    _idleCompleter ??= Completer<void>();
    await _idleCompleter!.future.timeout(timeout);
  }

  @override
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    _cancelInFlight(cancelOpen: true);
    _windowCache.clear();
    _totalCachedItems = 0;
    _invalidateSnapshotCache();
    final c = _idleCompleter;
    _idleCompleter = null;
    if (c != null && !c.isCompleted) c.complete();
    super.dispose();
  }
}

extension _SafeSublist on List<DanmuItem> {
  List<DanmuItem> subListSafe(int start, int end) =>
      sublist(start, math.min(end, length));
}
