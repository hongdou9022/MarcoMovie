// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import MarcoIOSCore
import UIKit

/// Owned by the playback session, so switching presentation never starts a second clock.
@MainActor
final class ViewingTracker {
    weak var castView: CastAvatarSectionView?
    private var clock = ViewingClock()
    private var pending = 0
    private var lastActivity = Date.distantPast
    private var video: CmsVideo?
    private var credits: ViewingCredits?
    private var resolvedCast: [CastMember] = []
    private var item: WatchHistoryItem?
    private weak var storage: IOSStorageManager?

    func interrupt() {
        clock.interrupt()
        flush()
    }

    func finish() {
        interrupt()
        video = nil
        credits = nil
        resolvedCast = []
        item = nil
        storage = nil
    }

    func sample(_ session: MarcoSharedPlaybackSession, storage: IOSStorageManager, isSeeking: Bool) {
        let context = session.currentContext
        let app = AppStateStore.shared
        guard !context.isPrivate, !context.isLive, !context.demoPreviewMode,
              let site = context.site, !site.isEffectivelyPrivate, !site.isLiveRoomSource,
              !app.isPrivacySpaceUnlocked, !app.isSimulatorDemoMode else {
            pending = 0
            finish()
            return
        }
        guard session.isStreamLoaded, session.loadedStreamKey != nil, !isSeeking,
              session.isPlaying, !session.isBuffering, session.currentDurationMs >= 30_000,
              UIApplication.shared.applicationState == .active || session.isAnyPipActive else {
            if pending > 0 { interrupt() } else { clock.interrupt() }
            return
        }
        let delta = clock.sample(position: session.currentPositionMs, time: CACurrentMediaTime(),
                                 speed: Double(session.currentPlaybackRate), playing: true)
        guard delta > 0 else { return }
        if item == nil {
            let video = context.video
            self.video = video
            item = WatchHistoryItem(site: site.key, id: video.id, title: video.title, subscriptionId: site.subscriptionId)
            self.storage = storage
        }
        pending += delta
        lastActivity = Date()
        if pending >= 10_000 { flush() }
    }

    private func makeCredits(_ video: CmsVideo, cast: [CastMember]) -> ViewingCredits {
        let name = video.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let work = (name.isEmpty ? video.id : name) + "\n" + video.year
        let actors = CastAvatarService.parseRawActors(video.actor).map(\.name)
        let directors = CastAvatarService.parseRawActors(video.director, defaultRole: "导演").map(\.name)
        return ViewingCredits(
            workID: Data(SHA256.hash(data: Data(work.utf8))).base64EncodedString(),
            genres: HeroEditorialMetadataResolver.resolve(video: video).genres,
            actors: actors + cast.filter { !$0.role.contains("导演") && !$0.role.contains("编剧") }.map(\.name),
            directors: directors + cast.filter { $0.role.contains("导演") }.map(\.name)
        )
    }

    private func flush() {
        defer { pending = 0 }
        guard pending > 0, let storage, let item, let video,
              !AppStateStore.shared.isPrivacySpaceUnlocked else { return }
        // The detail page may finish loading its cast after playback starts.
        let cast = castView?.publicCredits(for: video) ?? []
        if credits == nil || (!cast.isEmpty && cast != resolvedCast) {
            resolvedCast = cast
            credits = makeCredits(video, cast: cast)
        }
        guard let credits else { return }
        storage.recordViewing(item, credits: credits, milliseconds: pending, ending: lastActivity,
                              config: AppStateStore.shared.config)
    }
}
