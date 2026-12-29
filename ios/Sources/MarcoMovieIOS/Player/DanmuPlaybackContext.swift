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

    /// Direct source resolution is specific to each player surface. Once it is
    /// exhausted, both surfaces must honor the same explicit or custom binding.
    func matchedDanmu(for episode: CmsEpisode, lines: [CmsLine], current: Int, pinned: DanmuMatchCandidate?,
                      settings: DanmuSettings, subscriptionURLs: [String], position: Int64, service: DanmuService,
                      onCurrent: @escaping @MainActor @Sendable (DanmuTrack) -> Void) async throws -> DanmuTrack? {
        try Task.checkCancellation()
        guard settings.hasVisibleDanmu, allowsDanmuSearch(for: episode), let site else { return nil }
        let effective = settings.includingDanmuServers(subscriptionURLs)
        if let pinned {
            return try await service.selectedTrack(pinned, settings: effective, subscription: site.subscriptionId,
                                                   positionMs: position, isPrivate: isPrivate)
        }
        let identity = WorkAggregationService.extractIdentity(from: video)
        let hints = danmuHints(for: episode, lines: lines, current: current)
        try Task.checkCancellation()
        return try await service.automaticTrack(title: video.title, year: video.year, episode: episode,
            settings: effective, subscription: site.subscriptionId, positionMs: position, isPrivate: isPrivate,
            season: identity.seasonNumber, movie: identity.workType == .movie, hints: hints, onCurrent: onCurrent)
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

extension DanmuSettings {
    func includingDanmuServers(_ urls: [String]) -> DanmuSettings {
        var result = self
        var origins = DanmuService.parseConfiguredOrigins(serverUrls)
        for origin in DanmuService.extractSubscriptionDanmuServerOrigins(from: urls) where !origins.contains(origin) {
            origins.append(origin)
        }
        // Keep a non-empty invalid configuration out of the implicit built-in path.
        if !origins.isEmpty { result.serverUrls = origins.joined(separator: "\n") }
        return result
    }
}

extension DanmuWindowPlayback {
    func needsWindow(position: Int64, playing: Bool, settings: DanmuSettings, displayed: Int?, service: DanmuService) -> Bool {
        advance(position: position, playing: playing, settings: settings, displayed: displayed) { source, subscription, next in
            _ = try? await service.selectedTrack(source, settings: settings, subscription: subscription,
                                                 positionMs: next, isPrivate: false)
        }
    }
}
