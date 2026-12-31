// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import UIKit
import MarcoIOSCore

/// Website ratings are a presentation overlay. Never write them into CmsVideo, favorites or history.
final class CloudTVRatingStrip: UIButton {
    private struct Input: Equatable {
        let owner: String?
        let site: String
        let id: String
        let title: String
        let year: String
        let categories: [String]
        let multiple: Bool
        let tmdbID: String
        let imdbID: String
        let fallback: CloudTVRatings
    }

    private var input: Input?
    private var revision: UInt64?
    private var work: Task<Void, Never>?
    var onChange: ((CloudTVRatings?) -> Void)?
    var useHeroEmblems = false
    private(set) var managedRatings: CloudTVRatings?
    var hasManagedRatings: Bool { managedRatings != nil }

    private let scope: CloudTVScope
    private let service: CloudTVRatingService
    private let privateSpaceActive: () -> Bool

    init(scope: CloudTVScope = .shared, service: CloudTVRatingService = .shared,
         privateSpaceActive: @escaping () -> Bool = { IOSStorageManager.shared.isPrivateSpaceActive }) {
        self.scope = scope
        self.service = service
        self.privateSpaceActive = privateSpaceActive
        super.init(frame: .zero)
        isHidden = true
        accessibilityIdentifier = "marco.cloudtv.ratings"
        titleLabel?.font = .systemFont(ofSize: 13, weight: .semibold)
        titleLabel?.adjustsFontSizeToFitWidth = true
        titleLabel?.minimumScaleFactor = 0.75
        setTitleColor(.white, for: .normal)
        addTarget(self, action: #selector(openAttribution), for: .touchUpInside)
        for name in [Notification.Name.cloudTVRatingsChanged, .marcoPrivacyDidChange] {
            NotificationCenter.default.addObserver(self, selector: #selector(settingsChanged), name: name, object: nil)
        }
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    deinit { work?.cancel() }

    @objc private func openAttribution() {
        if isUserInteractionEnabled, let url = URL(string: "https://api.mdblist.com/docs/") { UIApplication.shared.open(url) }
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        settingsChanged()
    }

    func reset() {
        input = nil
        work?.cancel()
        work = nil
        revision = nil
        show(nil)
    }

    func bind(video: CmsVideo, site: CmsSite?, excluded: Bool, override: SeriesScrapeOverride? = nil) {
        guard !excluded, !video.isDirectoryItem, site?.isEffectivelyPrivate != true, site?.isExternalLibrarySite != true,
              CloudTVDriveAccess.provider(for: site?.key ?? "") == nil,
              !privateSpaceActive() else {
            if input != nil { reset() }
            return
        }
        let key = site?.key ?? ""
        guard scope.acceptsSite(key), scope.accepts(site?.subscriptionId ?? "") else { reset(); return }
        let firstURL = video.lines.first?.episodes.first?.url.prefix(20).lowercased() ?? ""
        guard !["file:", "mmcloudlib:", "mmlocal:", "content:", "/", "smb:", "webdav:"].contains(where: firstURL.hasPrefix)
        else { reset(); return }
        var video = video
        if let match = override, !match.matchedTitle.isEmpty {
            video.title = match.matchedTitle
            if !match.matchedYear.isEmpty { video.year = match.matchedYear }
            video.ratingCategory = match.isTv ? "tv" : "movie"
            video.ratingTMDBID = match.source.lowercased() == "tmdb" ? match.subjectId : ""
            video.ratingIMDBID = ""
        }
        let meta = "\(video.remarks) \(video.description)"
        let next = Input(owner: scope.owner, site: key, id: video.id, title: video.title, year: video.year,
                         categories: [video.ratingCategory, video.mediaCategory, video.tag],
                         multiple: video.lines.contains { $0.episodes.count > 1 },
                         tmdbID: video.ratingTMDBID, imdbID: video.ratingIMDBID,
                         fallback: CloudTVRatings(tmdb: video.tmdbScore ?? MediaBadges.extractTmdbScore(from: meta),
                                                  rotten: video.rtScore ?? MediaBadges.extractRtScore(from: meta)))
        if input == next, revision == scope.ratingRevision { return }
        input = next
        settingsChanged()
    }

    @objc private func settingsChanged() {
        work?.cancel()
        work = nil
        let epoch = scope.ratingRevision
        revision = epoch
        guard let input, !privateSpaceActive(), scope.acceptsSite(input.site),
              input.owner == nil || input.owner == scope.owner, let profile = scope.profile else {
            show(nil)
            return
        }
        var fallback = input.fallback
        if profile.ratings?["tmdb"] == false { fallback.tmdb = nil }
        if profile.ratings?["rotten"] == false { fallback.rotten = nil }
        show(fallback)
        guard window != nil,
              let query = CloudTVRatingQuery(title: input.title, year: input.year, categories: input.categories,
                                             multipleEpisodes: input.multiple, tmdbID: input.tmdbID,
                                             imdbID: input.imdbID) else { return }
        let original = fallback
        work = Task { [weak self, service] in
            guard var scores = await service.ratings(for: query, revision: epoch),
                  !Task.isCancelled, let self, self.input == input, self.window != nil,
                  self.scope.ratingRevision == epoch, !self.privateSpaceActive() else { return }
            scores.tmdb = scores.tmdb ?? original.tmdb
            scores.rotten = scores.rotten ?? original.rotten
            self.show(scores)
        }
    }

    private func show(_ ratings: CloudTVRatings?) {
        managedRatings = ratings
        var strip = ratings
        if useHeroEmblems {
            strip?.tmdb = nil
            strip?.rotten = nil
        }
        let title = strip?.text ?? ""
        isHidden = title.isEmpty
        isUserInteractionEnabled = ratings?.viaMDBList == true
        accessibilityTraits = isUserInteractionEnabled ? .link : .staticText
        accessibilityLabel = isUserInteractionEnabled ? title + "，Data via MDBList" : title
        accessibilityHint = isUserInteractionEnabled ? "打开 MDBList 接口说明" : nil
        setTitle(title, for: .normal)
        invalidateIntrinsicContentSize()
        onChange?(ratings)
    }
}
