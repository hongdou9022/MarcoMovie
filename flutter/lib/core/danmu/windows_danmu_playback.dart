// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';

import 'package:flutter/foundation.dart';

import 'danmu_prefs.dart';
import 'provider.dart';
import 'segment_cache.dart';
import 'windows_danmu_provider.dart';

/// Lifetime of the Windows built-in service within a player. Does not own the
/// provider/cache: the video surface can retain that cache for one more frame.
class WindowsDanmuPlayback {
  final WindowsDanmuProvider provider;
  final DanmuSegmentCache cache;
  final int Function() position;
  final bool Function() playing;
  final bool Function() available;
  final ValueChanged<DanmuCandidate?> onMatched;

  DanmuCancelToken? _match;
  DanmuCancelToken? _manual;

  WindowsDanmuPlayback({
    required this.provider,
    required this.cache,
    required this.position,
    required this.playing,
    required this.available,
    required this.onMatched,
  });

  void cancel({bool includeManual = true}) {
    _match?.cancel();
    _match = null;
    if (includeManual) {
      _manual?.cancel();
      _manual = null;
    }
  }

  void pin() {
    cancel();
    provider.pinTrack();
  }

  Future<void> bind(DanmuMatchQuery query, DanmuSettings settings,
      {required String savedId}) async {
    cancel(includeManual: false);
    if (!available() || !settings.hasVisibleMode) return;
    final token = _match = DanmuCancelToken();
    bool valid() => !token.isCancelled && available();

    var active = '';
    Future<void> display(DanmuCandidate candidate) async {
      final id = candidate.boundEpisodeId;
      if (!valid() || id == active) return;
      active = id;
      await cache.bindSession(id);
      if (!valid() || id != active) return;
      onMatched(candidate);
      cache.onPlaybackTick(position(), playing: playing());
    }

    try {
      final winner = await provider.select(query, settings, position,
          savedId: savedId,
          cancelToken: token,
          mayExpand: playing,
          preview: (c) => unawaited(display(c)));
      if (!valid()) return;
      if (winner != null) {
        await display(winner);
      } else if (active.isEmpty) {
        onMatched(null);
        await cache.bindSession('');
      }
    } on DanmuCancelledException {
      // A newer selection owns the playback surface.
    } on Exception {
      // A failed native read must not interrupt the video.
    }
  }

  Stream<List<DanmuCandidate>> search(DanmuMatchQuery current, String title,
      int? number, DanmuCancelToken token) async* {
    if (token.isCancelled || !available()) return;
    _manual?.cancel();
    _manual = token;
    final query = DanmuMatchQuery(
        title: title,
        episodeTitle: number != null ? '第$number集' : current.episodeTitle,
        episodeIndex: number ?? current.episodeIndex,
        seasonNumber: current.seasonNumber,
        year: current.year,
        generated: number == null && current.generated,
        isMovie: current.isMovie,
        hints: title == current.title ? current.hints : const []);
    try {
      yield* provider.searchGroups(query, cancelToken: token);
    } finally {
      if (identical(token, _manual)) _manual = null;
    }
  }

  /// Closing the service clears the binding. Hiding all modes only suspends
  /// reads; an explicitly requested manual search may continue.
  void settingsChanged(
    DanmuSettings previous,
    DanmuSettings next, {
    required bool bound,
    required bool serverChanged,
    required VoidCallback rebind,
  }) {
    if (!next.effectiveEnabled) {
      cancel();
      onMatched(null);
      unawaited(cache.bindSession(''));
      return;
    }
    if (!next.hasVisibleMode) {
      cancel(includeManual: false);
      cache.cancelPendingRequests();
      return;
    }
    if (!bound || serverChanged) {
      final displayOnly = previous.effectiveEnabled &&
          !serverChanged &&
          previous.showScroll == next.showScroll &&
          previous.showTop == next.showTop &&
          previous.showBottom == next.showBottom &&
          listEquals(previous.blockRules, next.blockRules);
      if (!displayOnly) rebind();
      return;
    }
    cache.onPlaybackTick(position(), playing: playing());
  }
}
