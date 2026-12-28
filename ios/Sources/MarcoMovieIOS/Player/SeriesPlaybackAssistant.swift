// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import MarcoIOSCore
import UIKit

@MainActor
final class SeriesPlaybackAssistant {
    private struct Profile: Codable {
        var learning = SeriesSkipLearning()
        var language: String?
    }

    private var profile = Profile()
    private var scope: String?
    private var episode: Int?
    private static let key = "marco.ios.seriesProfiles.v1"
    private struct Entry: Codable {
        let id: String
        let profile: Profile
    }
    private static var entries: [Entry] = {
        guard let data = UserDefaults.standard.data(forKey: key), data.count <= 512 * 1024 else { return [] }
        return (try? JSONDecoder().decode([Entry].self, from: data)) ?? []
    }()

    func configure(site: CmsSite?, video: CmsVideo, line: CmsLine?, index: Int, excluded: Bool) {
        scope = nil
        episode = nil
        profile = Profile()
        guard !excluded, let site, !site.isEffectivelyPrivate, !site.isLiveRoomSource,
              !AppStateStore.shared.isPrivacySpaceUnlocked, !AppStateStore.shared.isSimulatorDemoMode,
              !video.id.isEmpty, let line, line.episodes.indices.contains(index) else { return }
        let info = SeriesScraperService.scrapeEpisode(line.episodes[index], originalIndex: index, seriesTitle: video.title)
        let season = info.seasonNumber ?? SeriesScraperService.extractSeasonNumber(video.title) ?? 1
        let fields = [site.subscriptionId, site.key, site.sourceApi, video.id, String(season)]
        let identity = fields.map { "\($0.utf8.count):\($0)" }.joined()
        let id = Data(SHA256.hash(data: Data(identity.utf8))).base64EncodedString()
        scope = id
        profile = Self.entries.first { $0.id == id }?.profile ?? Profile()
        if line.episodes.count > 1, !info.isSpecial, !info.hasConflict, info.endEpisodeNumber == nil {
            episode = info.effectiveEpisodeNumber ?? (index + 1)
        }
    }

    private func save() {
        guard let scope, !AppStateStore.shared.isPrivacySpaceUnlocked else { return }
        Self.entries.removeAll { $0.id == scope }
        Self.entries.insert(Entry(id: scope, profile: profile), at: 0)
        Self.entries = Array(Self.entries.prefix(128))
        if let data = try? JSONEncoder().encode(Self.entries) { UserDefaults.standard.set(data, forKey: Self.key) }
    }

    var canLearn: Bool { episode != nil && !AppStateStore.shared.isPrivacySpaceUnlocked }

    func observe(position: Int64, duration: Int64, seek: Int64? = nil) {
        guard canLearn, let episode else { return }
        if profile.learning.observe(episode: episode, duration: duration, position: position, seekTarget: seek) { save() }
    }

    func learned(_ boundary: SeriesSkipLearning.Boundary, duration: Int64) -> Int {
        guard canLearn else { return 0 }
        return profile.learning.prediction(boundary, duration: duration) ?? 0
    }

    func forget(_ boundary: SeriesSkipLearning.Boundary? = nil) {
        if let boundary { profile.learning.clear(boundary) }
        else { profile.learning = SeriesSkipLearning() }
        save()
    }

    var language: String? { AppStateStore.shared.isPrivacySpaceUnlocked ? nil : profile.language }
    func remember(language: String?) {
        guard scope != nil, profile.language != language else { return }
        profile.language = language
        save()
    }

    func prefers(_ track: ExternalSubtitleTrack) -> Bool {
        guard let language else { return false }
        return SubtitleLanguage.tag(track.language, title: track.title) == language
    }
}

extension MarcoSharedPlaybackSession {
    static func historyItem(site: CmsSite, video: CmsVideo, line: CmsLine?, ep: CmsEpisode?,
                            currentEpisodeIndex: Int, currentPositionMs: Int64, currentDurationMs: Int64) -> WatchHistoryItem {
        return WatchHistoryItem(
            site: site.key,
            id: video.id,
            title: video.title,
            poster: video.poster,
            line: line?.name ?? "",
            lineId: line?.id ?? "",
            episode: ep?.name ?? "",
            episodeMediaId: WatchHistoryItem.mediaIdentityForUrl(ep?.url ?? ""),
            subscriptionId: site.subscriptionId,
            sourceKey: site.sourceKey,
            sourceApi: site.sourceApi,
            index: currentEpisodeIndex,
            position: Int(min(currentPositionMs, Int64(Int.max))),
            duration: Int(min(currentDurationMs, Int64(Int.max))),
            updated: Int64(Date().timeIntervalSince1970 * 1000)
        )
    }

    struct SkipUndo {
        let episode: Int
        let position: Int64
        let previous: Bool
    }

    func registerSkip(previous: Bool, position: Int64) {
        // An immediate opening skip must not hide the way back to the previous episode.
        if !previous && skipUndo?.previous == true { return }
        clearSkipUndo()
        skipUndo = SkipUndo(episode: currentEpisodeIndex, position: max(0, position), previous: previous)
    }

    func clearSkipUndo() {
        skipUndo = nil
        undoButton?.removeFromSuperview()
        undoButton = nil
    }

    func showSkipUndo(in host: UIView, action: @escaping (SkipUndo) -> Void) {
        guard let skipUndo, isStreamLoaded, host.window != nil else { return }
        if let button = undoButton, button.superview === host { return }
        undoButton?.removeFromSuperview()
        let button = UIButton(type: .system)
        button.setTitle(skipUndo.previous ? "撤销跳过片尾" : "撤销跳过片头", for: .normal)
        button.setTitleColor(.white, for: .normal)
        button.backgroundColor = UIColor.black.withAlphaComponent(0.74)
        button.layer.cornerRadius = 20
        button.titleLabel?.font = .systemFont(ofSize: 14, weight: .semibold)
        button.translatesAutoresizingMaskIntoConstraints = false
        host.addSubview(button)
        let safe = host.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            button.trailingAnchor.constraint(equalTo: safe.trailingAnchor, constant: -18),
            button.centerYAnchor.constraint(equalTo: safe.centerYAnchor, constant: -44),
            button.heightAnchor.constraint(equalToConstant: 40),
            button.widthAnchor.constraint(equalToConstant: 128)
        ])
        undoButton = button
        button.addAction(UIAction { [weak self, weak button] _ in
            guard let self, let button, self.undoButton === button else { return }
            self.clearSkipUndo()
            self.seriesAssistant.forget(skipUndo.previous ? .credits : .opening)
            action(skipUndo)
        }, for: .touchUpInside)
        DispatchQueue.main.asyncAfter(deadline: .now() + 9) { [weak self, weak button] in
            guard let self, let button, self.undoButton === button else { return }
            self.clearSkipUndo()
        }
    }

    func preferredEmbedded(in tracks: [MarcoMediaTrack]) -> MarcoMediaTrack? {
        guard case .automatic = subtitleChoice, let language = seriesAssistant.language else { return nil }
        return tracks.first { SubtitleLanguage.tag($0.language, title: $0.title) == language }
    }

    func noteEmbeddedText(_ text: String) {
        guard isStreamLoaded, !text.isEmpty else { return }
        switch subtitleChoice {
        case .automatic, .embedded: subtitleReference.note(text, at: currentPositionMs)
        default: break
        }
    }
}
