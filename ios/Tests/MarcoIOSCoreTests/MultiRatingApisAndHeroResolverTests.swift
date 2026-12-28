// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS Core — Multi-Rating APIs (MDBList / OMDb / Trakt) & 8-Metric Hero Resolver Tests

import Foundation
import XCTest
@testable import MarcoIOSCore

final class MultiRatingApisAndHeroResolverTests: XCTestCase {
    func testMdblistExpandedParserAndCustomMirrorUrlBuilder() throws {
        let json = """
        {
          "title": "Dune: Part Two",
          "year": 2024,
          "ids": { "imdb": "tt15239678", "tmdb": 693134 },
          "ratings": [
            { "source": "tomatoes", "value": 92 },
            { "source": "popcorn", "value": 95 },
            { "source": "imdb", "value": 8.5 },
            { "source": "metacritic", "value": 79 },
            { "source": "trakt", "value": 85 },
            { "source": "letterboxd", "value": 4.4 }
          ]
        }
        """
        let parsed = try XCTUnwrap(StylizedTitleLogoService.parseMdblistJson(Data(json.utf8)))
        XCTAssertEqual(parsed.rtScore, 92)
        XCTAssertEqual(parsed.rtAudienceScore, 95)
        XCTAssertEqual(parsed.imdbScore ?? 0, 8.5, accuracy: 0.01)
        XCTAssertEqual(parsed.metacriticScore, 79)
        XCTAssertEqual(parsed.traktScore ?? 0, 8.5, accuracy: 0.01)
        XCTAssertEqual(parsed.letterboxdScore ?? 0, 4.4, accuracy: 0.01)
        XCTAssertEqual(parsed.imdbId, "tt15239678")

        let officialUrl = try XCTUnwrap(
            StylizedTitleLogoService.buildMdblistMediaInfoUrl(
                provider: "tmdb",
                mediaType: "movie",
                mediaId: "693134",
                apiKey: "demo-key"
            )
        )
        XCTAssertEqual(officialUrl.host, "api.mdblist.com")

        let mirroredUrl = try XCTUnwrap(
            StylizedTitleLogoService.buildMdblistMediaInfoUrl(
                provider: "tmdb",
                mediaType: "movie",
                mediaId: "693134",
                apiKey: "demo-key",
                mirrorBaseUrl: "https://mdblist-proxy.example/v2"
            )
        )
        XCTAssertEqual(mirroredUrl.host, "mdblist-proxy.example")
        XCTAssertTrue(mirroredUrl.path.hasPrefix("/v2/tmdb/movie/693134"))
    }

    func testOmdbParserAndCustomMirrorUrlBuilder() throws {
        let json = """
        {
          "Title": "Interstellar",
          "Year": "2014",
          "imdbID": "tt0816692",
          "imdbRating": "8.7",
          "Metascore": "74",
          "Ratings": [
            { "Source": "Internet Movie Database", "Value": "8.7/10" },
            { "Source": "Rotten Tomatoes", "Value": "73%" },
            { "Source": "Metacritic", "Value": "74/100" }
          ],
          "Response": "True"
        }
        """
        let parsed = try XCTUnwrap(StylizedTitleLogoService.parseOmdbJson(Data(json.utf8)))
        XCTAssertEqual(parsed.imdbScore ?? 0, 8.7, accuracy: 0.01)
        XCTAssertEqual(parsed.rtScore, 73)
        XCTAssertEqual(parsed.metacriticScore, 74)
        XCTAssertEqual(parsed.imdbId, "tt0816692")

        let officialUrl = try XCTUnwrap(
            StylizedTitleLogoService.buildOmdbUrl(imdbId: "tt0816692", apiKey: "omdb-key")
        )
        XCTAssertEqual(officialUrl.host, "www.omdbapi.com")

        let mirroredUrl = try XCTUnwrap(
            StylizedTitleLogoService.buildOmdbUrl(
                imdbId: "tt0816692",
                apiKey: "omdb-key",
                mirrorBaseUrl: "omdb-mirror.example"
            )
        )
        XCTAssertEqual(mirroredUrl.host, "omdb-mirror.example")
        XCTAssertTrue(mirroredUrl.absoluteString.contains("i=tt0816692"))
    }

    func testTraktParserAndCustomMirrorUrlBuilder() throws {
        let json = """
        [
          {
            "type": "movie",
            "movie": {
              "title": "The Shawshank Redemption",
              "year": 1994,
              "rating": 8.742,
              "votes": 48120,
              "ids": { "trakt": 193, "imdb": "tt0111161", "tmdb": 278 }
            }
          }
        ]
        """
        let parsed = try XCTUnwrap(StylizedTitleLogoService.parseTraktSearchJson(Data(json.utf8), targetYear: "1994"))
        XCTAssertEqual(parsed.traktScore ?? 0, 8.7, accuracy: 0.1)
        XCTAssertEqual(parsed.imdbId, "tt0111161")

        let mirroredUrl = try XCTUnwrap(
            StylizedTitleLogoService.buildTraktLookupUrl(
                tmdbId: 278,
                mediaType: "movie",
                mirrorBaseUrl: "https://trakt-mirror.example"
            )
        )
        XCTAssertEqual(mirroredUrl.host, "trakt-mirror.example")
        XCTAssertTrue(mirroredUrl.path.contains("/search/tmdb/278"))
    }

    func testHeroEditorialMetadataResolverSupportsAllEightRatings() {
        let video = CmsVideo(
            id: "v1",
            title: "沙丘2",
            remarks: "豆瓣 8.3",
            year: "2024",
            area: "美国",
            tag: "科幻",
            doubanScore: 8.3,
            tmdbScore: 8.2,
            mediaCategory: "电影"
        )
        let extra = HeroExtraRatings(
            rtScore: 92,
            rtAudienceScore: 95,
            imdbScore: 8.5,
            metacriticScore: 79,
            traktScore: 8.5,
            letterboxdScore: 4.4
        )
        let resolved = HeroEditorialMetadataResolver.resolve(video: video, extraRatings: extra)
        XCTAssertEqual(resolved.doubanScore ?? 0, 8.3, accuracy: 0.01)
        XCTAssertEqual(resolved.tmdbScore ?? 0, 8.2, accuracy: 0.01)
        XCTAssertEqual(resolved.rtScore, 92)
        XCTAssertEqual(resolved.rtAudienceScore, 95)
        XCTAssertEqual(resolved.imdbScore ?? 0, 8.5, accuracy: 0.01)
        XCTAssertEqual(resolved.metacriticScore, 79)
        XCTAssertEqual(resolved.traktScore ?? 0, 8.5, accuracy: 0.01)
        XCTAssertEqual(resolved.letterboxdScore ?? 0, 4.4, accuracy: 0.01)

        var prefs = PlaybackPreferences()
        XCTAssertTrue(prefs.heroMetadataDisplayOptions.anyExternalApiRatingEnabled)
        prefs.heroShowRottenTomatoesRating = false
        prefs.heroShowRtAudienceRating = false
        prefs.heroShowImdbRating = false
        prefs.heroShowMetacriticRating = false
        prefs.heroShowTraktRating = false
        prefs.heroShowLetterboxdRating = false
        XCTAssertFalse(prefs.heroMetadataDisplayOptions.anyExternalApiRatingEnabled)
    }
}
