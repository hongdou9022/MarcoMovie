// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import MarcoIOSCore

/// One catalogue entry per work. The detail page can finish enrichment after
/// the mini player has been pushed. Neither page writes source payloads here.
@MainActor
final class DetailWorkMetadata {
    var video: CmsVideo
    let artworkHeaders: [String: String]
    var seriesOverride: SeriesScrapeOverride?
    var loadedSeriesOverride = false
    var onEnriched: (() -> Void)?

    init(video: CmsVideo, site: CmsSite) {
        self.video = video
        self.video.lines = []
        self.video.sourceWarnings = []
        self.video.description = HeroEditorialMetadataResolver.meaningfulText(video.description)
        self.video.area = HeroEditorialMetadataResolver.meaningfulText(video.area)
        self.video.year = HeroEditorialMetadataResolver.meaningfulText(video.year)
        self.video.tag = HeroEditorialMetadataResolver.meaningfulText(video.tag)
        self.artworkHeaders = site.headers
    }

    func displayVideo(for source: CmsVideo) -> CmsVideo {
        catalogueVideo.withPlaybackResources(from: source)
    }

    /// Artwork, credits and episode lookups must also use the catalogue ID.
    var catalogueVideo: CmsVideo {
        var v = video
        if let ov = seriesOverride {
            if !ov.matchedTitle.isEmpty { v.title = ov.matchedTitle }
            if !ov.matchedYear.isEmpty { v.year = ov.matchedYear }
            if !ov.posterUrl.isEmpty { v.poster = ov.posterUrl }
            if !ov.backdropUrl.isEmpty { v.backdropUrl = ov.backdropUrl }
            if !ov.logoUrl.isEmpty { v.logoUrl = ov.logoUrl }
            if !ov.synopsis.isEmpty { v.description = ov.synopsis }
            if let ds = ov.doubanScore, ds > 0 { v.doubanScore = ds }
        }
        return v
    }
}
