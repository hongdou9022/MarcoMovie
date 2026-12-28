// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class WorkMetadataTests: XCTestCase {
    func testSwitchingPlaybackResourcesNeverChangesEditorialFields() {
        let home = CmsVideo(
            id: "catalogue", title: "人生来点甜", poster: "poster", remarks: "首页推荐",
            year: "2026", area: "美国", actor: "演员", director: "导演", description: "首页的中文剧情简介",
            tag: "剧情", doubanScore: 8.1, tmdbScore: 7.7, rtScore: 90, mediaCategory: "电影",
            backdropUrl: "backdrop", logoUrl: "logo", rtAudienceScore: 85, imdbScore: 7.0,
            metacriticScore: 70, traktScore: 8.1, letterboxdScore: 4
        )
        var display = home
        for index in 0..<50 {
            let source = CmsVideo(
                id: "drive-\(index)", title: "4K.WEB-DL.mkv", poster: "ad", year: "1900",
                area: "未知", description: "[发布者]Basedonthetruestory", tag: "网盘", tmdbScore: 1,
                lines: [CmsLine(name: "线路\(index)", episodes: [CmsEpisode(name: "正片", url: "demo://\(index)")])],
                sourceWarnings: ["warning-\(index)"]
            )
            display = display.withPlaybackResources(from: source)
            var expected = home
            expected.id = source.id
            expected.lines = source.lines
            expected.sourceWarnings = source.sourceWarnings
            XCTAssertEqual(display, expected)
        }
    }

    func testPlaceholderDoesNotBlockIndependentCatalogueLookup() {
        let card = CmsVideo(id: "home", title: "测试影片", area: " 未知 ", description: "暂无简介")
        let source = CmsVideo(id: "file", title: "正片", area: "错误地区", description: "[网盘广告]")
        let projected = card.withPlaybackResources(from: source)
        let tmdb = TmdbNetworkCoordinator.TmdbFastMetadataResult(
            tmdbId: 1, mediaType: "movie", year: "2026", area: "美国", genres: "剧情"
        )
        let resolved = HeroEditorialMetadataResolver.resolve(video: projected, tmdbMeta: tmdb)
        XCTAssertEqual(resolved.countryArea, "美国")
        XCTAssertEqual(resolved.year, "2026")
        XCTAssertTrue(resolved.genres.contains("剧情"))
        XCTAssertEqual(HeroEditorialMetadataResolver.meaningfulText(projected.description), "")
        XCTAssertEqual(HeroEditorialMetadataResolver.meaningfulText("未知的旅途"), "未知的旅途")
    }
}
