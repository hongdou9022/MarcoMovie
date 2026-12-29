// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import MarcoIOSCore

extension CinemaPlayerLaunchContext {
    func allowsDanmuSearch(for episode: CmsEpisode) -> Bool {
        guard let site, !isPrivate, !site.isEffectivelyPrivate, !isLive, !demoPreviewMode,
              !site.isExternalLibrarySite, !site.isNetdiskSite, !site.isNetdiskSearchSource,
              !episode.isNetdiskUrl, !episode.isExternalLibraryUrl, episode.directoryPath.isEmpty,
              !episode.url.lowercased().hasPrefix("file:"), !episode.url.hasPrefix("/") else { return false }
        return true
    }

    func danmuMetadata(for episode: CmsEpisode, lines: [CmsLine], current: Int) async
        -> (season: Int?, movie: Bool, hints: [String]) {
        let identity = WorkAggregationService.extractIdentity(from: video)
        return (identity.seasonNumber, identity.workType == .movie, danmuHints(for: episode, lines: lines, current: current))
    }

    // Only short, actual sibling labels reach local identity resolution. Never infer an issue by position.
    func danmuHints(for episode: CmsEpisode, lines: [CmsLine], current: Int) -> [String] {
        guard allowsDanmuSearch(for: episode), !episode.nameIsGenerated,
              DanmuEpisodeLabel.hasDate(episode.name) else { return [] }
        var labels = [String]()
        var seen = Set<String>()
        for (index, line) in lines.enumerated() where index != current && !line.isNetdiskLine {
            if Task.isCancelled { return [] }
            if DanmuEpisodeLabel.isPersonalLabel(line.name) { continue }
            for item in line.episodes where !item.nameIsGenerated && DanmuEpisodeLabel.isHint(item.name) {
                guard allowsDanmuSearch(for: item), seen.insert(item.name).inserted else { continue }
                labels.append(item.name)
                if labels.count > DanmuEpisodeLabel.hintLimit { return [] }
            }
        }
        return labels
    }
}

/// Driven by playback ticks. No timer runs while buffering, paused or off-screen.
final class DanmuWindowPrefetch {
    private var pending: (Int, DanmuMatchCandidate, String)?
    private var job: Task<Void, Never>?

    func prepare(_ track: DanmuTrack, subscription: String) {
        cancel()
        if track.needsFollowingWindow, let window = track.window, let source = track.source, source.isPortable {
            pending = (window, source, subscription)
        }
    }

    func advance(position: Int64, playing: Bool, settings: DanmuSettings, service: DanmuService) {
        guard let (window, source, subscription) = pending else { return }
        guard let next = DanmuTrack.prefetchPosition(after: window, position: position, playing: playing, settings: settings) else {
            job?.cancel()
            job = nil
            return
        }
        guard job == nil else { return }
        job = Task {
            _ = try? await service.selectedTrack(source, settings: settings, subscription: subscription,
                                                 positionMs: next, isPrivate: false)
        }
    }

    func cancel() {
        job?.cancel()
        job = nil
        pending = nil
    }
    deinit { job?.cancel() }
}
