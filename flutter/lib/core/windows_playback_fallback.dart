import 'dart:async';

import 'cms_client.dart';
import 'csp_bridge.dart';
import 'models.dart';
import 'windows_library.dart';
import 'windows_routes.dart';

typedef WindowsReplacement = ({
  CmsSite site,
  CmsVideo video,
  WatchHistoryEntry? bookmark
});

/// Only for a managed line that cannot run on this machine. Capability checks
/// already include local adapters and the user's explicitly paired gateway.
class WindowsPlaybackFallback {
  WindowsPlaybackFallback(this.library, this.client);
  final WindowsLibrary library;
  final CmsClient client;
  final _stop = Completer<void>();
  void cancel() {
    if (!_stop.isCompleted) _stop.complete();
  }

  bool _public(CmsSite site) =>
      library.owns(site.key) &&
      site.subscriptionId == library.catalog.subscription &&
      !site.isEffectivelyPrivate &&
      !site.isExternalMediaLibrary &&
      !site.isEmby &&
      !CspBridge.isMyDriveSite(site) &&
      !CspBridge.isPanOrNetdiskSite(site) &&
      !CspBridge.isBannerNoticeSite(site);

  bool accepts(CmsSite site, CmsVideo video) =>
      site.isAndroidNativeRuntimeLimited &&
      _public(site) &&
      video.id.isNotEmpty &&
      !video.id.contains('://') &&
      !video.id.startsWith('netdisk_qr:') &&
      video.title.trim().isNotEmpty &&
      video.title.length <= 160 &&
      !RegExp(r'[\r\n]|://|(?:token|password|apikey)=', caseSensitive: false)
          .hasMatch(video.title);

  Future<WindowsReplacement?> find(
      CmsSite origin, CmsVideo video, List<CmsSite> visible,
      {WatchHistoryEntry? history, String? media}) async {
    if (!accepts(origin, video) || _stop.isCompleted) return null;
    final profile = library.catalog;
    final snapshot = profile.body;
    final h = history ??
        (media == null
            ? library.history
                .where((e) => e.site == origin.key && e.id == video.id)
                .singleOrNull
            : library.resumeCard(origin.key, video.id, media));
    final selected = media ?? (h == null ? null : library.cardMedia(h));
    if (h != null &&
        (h.id != video.id || h.site != origin.key || library.disputed(h))) {
      return null;
    }
    final expectedYear = selected == null
        ? null
        : library.rows['media:$selected']?['value']?['year'];
    final expected = expectedYear == null
        ? video
        : CmsVideo(
            id: video.id,
            title: video.title,
            year: '$expectedYear',
            remarks: video.remarks,
            tag: video.tag);
    if (h != null && !library.matchesVideo(h, expected)) return null;
    bool same(CmsVideo v) =>
        WindowsEpisodes.sameVideo(expected, v) &&
        (expected.year.isEmpty || expected.year == v.year);
    bool valid() =>
        !_stop.isCompleted &&
        library.active &&
        snapshot == profile.body &&
        (h == null || !library.disputed(h));
    final bindings = selected == null
        ? <Json>[]
        : library.sourceChoices.where((s) => s['mediaId'] == selected).toList();
    final sites = visible
        .where((s) =>
            s.key != origin.key &&
            s.supported &&
            _public(s) &&
            profile.config.sites.any((c) => c.key == s.key))
        .toList();
    final result = Completer<WindowsReplacement?>();
    Future<WindowsReplacement?> probe(CmsSite site, CmsVideo candidate) async {
      if (!valid() ||
          candidate.id.contains('://') ||
          candidate.id.startsWith('netdisk_qr:')) {
        return null;
      }
      final v = await client.fetchDetail(site, candidate);
      if (!valid() || !same(v) || v.id != candidate.id || !site.supported) {
        return null;
      }
      final bound = library.filmsFor(site.key, v.id);
      if (bound.isNotEmpty &&
          (selected == null ||
              bound.length != 1 ||
              bound.single['id'] != selected ||
              !library.hasWholeFilm(site.key, v.id, selected))) {
        return null;
      }
      final existing =
          library.history.where((e) => e.site == site.key && e.id == v.id);
      if (existing.any(library.disputed)) return null;
      if (h == null) {
        if (!v.lines.any((l) => l.episodes.any((e) => e.url.trim().isNotEmpty))) {
          return null;
        }
        // There is no confirmed starting episode. Offer the detail picker.
        return (site: site, video: v, bookmark: null);
      }
      final match = WindowsEpisodes.resume(v.lines, h, 0);
      if (match == null) return null;
      final line = v.lines[match.$1];
      final ep = line.episodes[match.$2];
      final coordinate = WindowsEpisodes.coordinate(ep.name);
      if (ep.nameIsGenerated ||
          coordinate == null ||
          WindowsEpisodes.find(line, ep.name) != match.$2 ||
          WindowsEpisodes.edition(h.episode) !=
              WindowsEpisodes.edition(ep.name)) {
        return null;
      }
      if (existing.any((e) =>
          WindowsEpisodes.coordinate(e.episode) != coordinate ||
          e.position != h.position)) {
        return null;
      }
      final bookmark = WatchHistoryEntry(
          site: site.key,
          id: v.id,
          title: v.title,
          poster: v.poster,
          line: line.name,
          lineId: line.id,
          episode: ep.name,
          index: match.$2,
          position: h.position,
          duration: h.duration,
          updated: h.updated);
      if (!library.matchesVideo(bookmark, v) || library.disputed(bookmark)) {
        return null;
      }
      return (site: site, video: v, bookmark: bookmark);
    }

    // First try known VOD bindings, then one unambiguous public match per
    // searchable site. End the other requests when a safe target wins.
    Future<void> phase(List<(CmsSite, CmsVideo?)> work) async {
      int next = 0;
      Future<void> worker() async {
        while (valid() && !result.isCompleted && next < work.length) {
          final (site, known) = work[next++];
          final abort = Completer<void>();
          void stop() {
            if (!abort.isCompleted) abort.complete();
          }

          unawaited(_stop.future.then((_) => stop()));
          try {
            final found =
                await client.runSourceOperation<WindowsReplacement?>(() async {
              var hit = known;
              if (hit == null) {
                final list =
                    await client.fetchSearch(site, expected.title.trim());
                if (!valid() || abort.isCompleted) return null;
                hit = list.videos.where(same).singleOrNull;
              }
              return hit == null ? null : probe(site, hit);
            }, cancellation: abort).timeout(const Duration(seconds: 5));
            if (found != null && valid() && !result.isCompleted) {
              result.complete(found);
            }
          } catch (_) {
            // A bad line must not suppress another valid result.
          } finally {
            stop();
          }
        }
      }

      await Future.wait(
          List.generate(work.length.clamp(0, 3), (_) => worker()));
    }

    Future<void> search() async {
      await phase([
        for (final site in sites)
          for (final b in bindings)
            if (b['site'] == site.key)
              (
                site,
                CmsVideo(
                    id: b['vodId'], title: expected.title, year: expected.year)
              )
      ]);
      await phase([
        for (final s in sites)
          if (s.searchable) (s, null)
      ]);
      if (!result.isCompleted) result.complete(null);
    }

    unawaited(search().catchError((Object _) {
      if (!result.isCompleted) result.complete(null);
    }));
    try {
      return await Future.any<WindowsReplacement?>(
              [result.future, _stop.future.then((_) => null)])
          .timeout(const Duration(seconds: 15), onTimeout: () => null);
    } finally {
      cancel();
    }
  }
}
