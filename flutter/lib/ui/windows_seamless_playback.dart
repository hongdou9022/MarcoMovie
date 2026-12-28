// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
part of 'player_screen.dart';

@visibleForTesting
bool windowsShouldPrepareEpisode(
    Duration position, Duration duration, int outroSeconds) {
  if (position.inSeconds < 5 || duration <= Duration.zero) return false;
  final outro = outroSeconds > 0 && duration.inSeconds > outroSeconds + 30
      ? outroSeconds
      : 0;
  return duration - position <= Duration(seconds: 35 + outro);
}

/// Owns its cancellation token and proxies until the foreground open adopts
/// them. A speculative load must never stop or release the playing session.
class _WindowsNext {
  _WindowsNext(this.session, this.line, this.episode, this.index);
  final int session, index;
  final CmsLine line;
  final CmsEpisode episode;
  final abort = Completer<void>();
  final age = Stopwatch()..start();
  CmsEpisode? resolved;
  LocalMediaLease? local;
  Media? queued;
  bool ready = false;
  bool adopted = false;

  Future<void> release(PlayerCloudMediaSession cloud) async {
    if (adopted) return;
    if (!abort.isCompleted) abort.complete();
    final pending = resolved;
    resolved = null;
    final proxy = local;
    local = null;
    await proxy?.close();
    if (pending != null) {
      await cloud.discard(PlayerCloudMediaSession.of(pending));
    }
  }
}

extension _WindowsSeamlessPlayback on _PlayerScreenState {
  bool get _windowsCanQueue =>
      _isWindowsPlayerPlatform &&
      _autoNext &&
      _repeatMode != 'one' &&
      !_isLiveStream &&
      !_castController.isCasting &&
      _sleepTimer.mode != SleepTimerMode.endOfEpisode &&
      widget.storage.windowsSeamlessEpisodes;

  void _discardWindowsNext({bool remove = false}) {
    final next = _windowsNext;
    _windowsNext = null;
    if (next == null) return;
    if (next.ready) _windowsPlannedSession = -1;
    if (remove && next.queued != null) {
      unawaited(_changeMedia(next.session, () async {
        final list = _player.state.playlist;
        if (list.index == 0 &&
            list.medias.length == 2 &&
            list.medias.last.uri == next.queued!.uri) {
          await _player.remove(1);
        }
      }).catchError((_) {}));
    }
    unawaited(next.release(_cloudMedia));
  }

  void _planWindowsNext(Duration pos) {
    if (!_windowsCanQueue) {
      _discardWindowsNext(remove: true);
      return;
    }
    if (!_playing || _buffering || _isDraggingSeek || _isSliderDragging) return;
    if (!windowsShouldPrepareEpisode(pos, _duration, _skipOutroSec)) {
      _discardWindowsNext(remove: true);
      return;
    }
    final old = _windowsNext;
    if (old != null) {
      if (old.age.elapsed < const Duration(minutes: 3)) return;
      _discardWindowsNext(remove: true);
    }
    if (_windowsPlannedSession == _playSession && old == null) return;
    _windowsPlannedSession = _playSession;
    if (_isMultiVersionMovie) return;
    final idx = _adjacentVisibleEpisodeIndex(1);
    if (idx == null) return;
    final episode = _currentLine.episodes[idx];
    // No speculative share transfers, disk images or extra SMB connections.
    if (episode.url.startsWith('mmsmb:') ||
        episode.url.startsWith('mmshare:') ||
        episode.url.startsWith('push:') ||
        BlurayIsoProxy.isIsoTarget(episode.url)) {
      return;
    }
    final next = _WindowsNext(_playSession, _currentLine, episode, idx);
    _windowsNext = next;
    unawaited(_prepareWindowsNext(next));
  }

  Future<void> _prepareWindowsNext(_WindowsNext next) async {
    final site = _activeSite;
    final config = widget.storage.loadSavedConfig();
    bool valid() =>
        mounted &&
        identical(_windowsNext, next) &&
        _playSession == next.session &&
        !next.abort.isCompleted &&
        _windowsCanQueue;
    try {
      final episode = next.episode;
      final resolved = episode.isLocalFile
          ? episode
          : await _client.runSourceOperation<CmsEpisode>(() async {
              final result = await _client.resolveEpisodeForPlayback(
                  site, episode,
                  parses: config?.parses ?? const [],
                  rules: config?.rules ?? const [],
                  ads: config?.ads ?? const []);
              if (!valid()) {
                await _cloudMedia.discard(PlayerCloudMediaSession.of(result));
                throw StateError('已取消预加载');
              }
              return result;
            }, cancellation: next.abort).timeout(const Duration(seconds: 20));
      next.resolved = resolved;
      if (!valid()) return;
      final chosen = resolved.variants.length > 1
          ? _selectBestQualityVariant(resolved)
          : resolved;
      final url = _PlayerScreenState._normalizePlayStreamUrl(chosen.url);
      if (BlurayIsoProxy.isIsoTarget(url) ||
          chosen.externalAudioUrl.isNotEmpty ||
          (episode.isLocalFile && OfflineHlsLease.isLocalM3u8(url))) {
        return;
      }
      final uri = Uri.tryParse(url);
      final headers = Map<String, String>.of(
          widget.mediaForPlayback(chosen).httpHeaders ?? const {});
      if (!headers.keys.any((k) => k.toLowerCase() == 'user-agent')) {
        headers['User-Agent'] = _PlayerScreenState._windowsVodAgent;
      }
      if (uri != null &&
          LocalMediaLease.shouldProxy(uri) &&
          (PlayerCloudMediaSession.of(resolved) == null ||
              uri.scheme == 'https')) {
        final cancel = next.abort;
        next.local = await LocalMediaLease.open(
            target: uri,
            headers: headers,
            isCancelled: () => cancel.isCompleted,
            enableDiskCache: _effectiveDiskCacheLimitMb > 0 &&
                !uri.path.toLowerCase().endsWith('.m3u8'),
            removeHlsAds: widget.storage.hlsAdRemovalEnabled,
            adHosts: config?.ads.isNotEmpty == true
                ? config!.ads
                : widget.storage.cachedAdDomains);
      }
      if (!valid()) return;
      final platform = _player.platform;
      if (platform is NativePlayer &&
          _player.state.playlist.medias.length == 1 &&
          (next.local != null ||
              episode.isLocalFile ||
              (uri != null && LocalMediaLease.isLoopbackHost(uri.host)))) {
        await _changeMedia(next.session, () async {
          if (!valid()) return;
          // keep-open=always lets our existing history, outro and sleep-timer
          // policy own the boundary even with a second mpv item present.
          await platform.setProperty('keep-open', 'always');
          if (await platform.getProperty('keep-open') != 'always') return;
          await platform.setProperty('prefetch-playlist', 'yes');
          if (!valid()) return;
          final media = Media(next.local?.url.toString() ?? url,
              httpHeaders: next.local == null ? chosen.headers : const {});
          next.queued = media;
          await _player.add(media);
        });
      }
      next.ready = valid();
    } catch (_) {
      // An ordinary foreground open will retry resolution at the boundary.
    } finally {
      if (!next.ready) {
        if (identical(_windowsNext, next)) {
          _discardWindowsNext(remove: true);
        } else {
          await next.release(_cloudMedia);
        }
      }
    }
  }

  _WindowsNext? _takeWindowsNext(int index) {
    final item = _windowsNext;
    if (item == null ||
        !item.ready ||
        !_windowsCanQueue ||
        item.session != _playSession ||
        item.index != index ||
        !identical(item.line, _currentLine) ||
        !identical(item.episode, _currentLine.episodes[index]) ||
        item.age.elapsed >= const Duration(minutes: 3)) {
      return null;
    }
    _windowsNext = null;
    return item;
  }

  Future<bool> _advanceWindowsQueue(_WindowsNext item, String url) async {
    final player = _player;
    final native = player.platform;
    final list = player.state.playlist;
    if (native is! NativePlayer ||
        item.queued?.uri != Media(url).uri ||
        list.medias.length != 2 ||
        list.index != 0 ||
        list.medias.last.uri != item.queued?.uri) {
      return false;
    }
    try {
      // Player.jump() calls play() first, which reopens item 0 after EOF.
      await native.setProperty('playlist-pos', '1');
      await native.setProperty('pause', 'no');
      if (player.state.playlist.index != 1) {
        await player.stream.playlist
            .firstWhere((p) => p.index == 1)
            .timeout(const Duration(seconds: 2));
      }
      await player.remove(0);
      return true;
    } catch (_) {
      return false;
    }
  }
}
