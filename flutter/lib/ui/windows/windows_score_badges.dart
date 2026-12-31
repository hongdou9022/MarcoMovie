import 'package:flutter/material.dart';

import '../../core/artwork/hero_artwork_coordinator.dart';
import '../../core/csp_bridge.dart';
import '../../core/models.dart';
import '../../core/storage_service.dart';
import '../../core/windows_ratings.dart';

/// A managed direct-play route can open before the account settings arrive.
class WindowsScoreBadges extends StatelessWidget {
  const WindowsScoreBadges(
      {super.key,
      required this.storage,
      required this.site,
      required this.video,
      this.artwork,
      this.showTomatoes = true});
  final StorageService storage;
  final CmsSite site;
  final CmsVideo video;
  final ResolvedMediaIdentity? artwork;
  final bool showTomatoes;

  @override
  Widget build(BuildContext context) {
    if (site.isEffectivelyPrivate ||
        site.isExternalMediaLibrary ||
        site.isEmby ||
        CspBridge.isMyDriveSite(site) ||
        video.id.contains('://')) {
      return const SizedBox.shrink();
    }
    return ValueListenableBuilder<int>(
      valueListenable: storage.windowsAccountChanged,
      builder: (context, _, __) {
        final profile = storage.windowsCatalog;
        if (profile == null ||
            site.subscriptionId != profile.subscription ||
            !site.key.startsWith(profile.prefix)) {
          return const SizedBox.shrink();
        }
        return ValueListenableBuilder<WindowsRatings?>(
          valueListenable: profile.ratingProvider,
          builder: (context, scores, _) {
            if (scores == null) return const SizedBox.shrink();
            return FutureBuilder<Map<String, String>>(
              key: ValueKey((
                scores,
                site.key,
                video.id,
                video.title,
                video.year,
                artwork?.externalId
              )),
              future: scores.forVideo(video, artwork: artwork),
              builder: (context, snapshot) {
                final data = snapshot.data;
                if (data == null ||
                    data.isEmpty ||
                    storage.windowsCatalog?.scores != scores) {
                  return const SizedBox.shrink();
                }
                return Wrap(spacing: 10, runSpacing: 3, children: [
                  for (final name in [
                    'TMDB',
                    'MDBList',
                    if (showTomatoes) '烂番茄'
                  ])
                    if (data[name] != null)
                      Text('$name ${data[name]}',
                          style: const TextStyle(
                              color: Color(0xFFE0ECFB),
                              fontSize: 12,
                              fontWeight: FontWeight.w600)),
                ]);
              },
            );
          },
        );
      },
    );
  }
}
