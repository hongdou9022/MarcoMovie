// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if CT144_PORTABLE
@main enum RatingFixtureRunner {
    static func main() async throws {
        try await exerciseRatings()
        print("Swift CT144 OK")
    }
}
#else
import XCTest
@testable import MarcoIOSCore

final class CloudTVRatingTests: XCTestCase {
    func testDeviceRatings() async throws {
        try await exerciseRatings()
    }
}
#endif

private struct RatingFailure: Error {
    let line: UInt
}

private func check(_ success: Bool, line: UInt = #line) throws {
    if !success { throw RatingFailure(line: line) }
}

private actor Responses {
    private(set) var requests = [URLRequest]()
    private let rows: [String: String]
    init(_ rows: [String: String]) { self.rows = rows }
    func send(_ request: URLRequest) async -> Data? {
        requests.append(request)
        await Task.yield()
        let path = request.url!.path
        let key = path + "?" + (param(request, "query") ?? "")
        return (rows[key] ?? rows[path]).map { Data($0.utf8) }
    }
}

private func profile(tmdb: Bool = true, mdb: Bool = true, proxy: String = "",
                     tmdbKey: String = String(repeating: "x", count: 72),
                     showTMDB: Bool = true, showMDB: Bool = true, showRT: Bool = true) throws -> CloudTVMetadata {
    let off = ["mode": "disabled"]
    let settings: [String: Any] = [
        "schemaVersion": 1, "revision": 7,
        "tmdb": tmdb ? ["mode": "enabled", "apiKey": tmdbKey, "language": "zh-CN", "apiProxy": proxy] : off,
        "mdblist": mdb ? ["mode": "enabled", "apiKey": "fixture-mdb"] : off,
        "ratings": ["managed": true, "douban": true, "tmdb": showTMDB, "mdblist": showMDB, "rotten": showRT]
    ]
    return try JSONDecoder().decode(CloudTVMetadata.self, from: JSONSerialization.data(withJSONObject: settings))
}

private func param(_ request: URLRequest, _ name: String) -> String? {
    URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
}

private func exerciseRatings() async throws {
    let scope = CloudTVScope()
    scope.activate("owner1")
    let settings = try profile()
    try check(settings.valid)
    let movie = CloudTVRatingQuery(title: "盗梦空间（2010） 4K", year: "", categories: ["电影"], multipleEpisodes: false)!
    try check(movie.title == "盗梦空间" && movie.year == "2010" && movie.kind == .movie)
    let source = Responses([
        "/3/search/movie": """
        {"results":[{"title":"另一个标题","release_date":"2010-07-16","id":1,"vote_average":3},
        {"title":"盗梦空间","release_date":"2012-07-16","id":2,"vote_average":4},
        {"title":"盗梦空间","release_date":"2010-07-16","id":27205,"vote_count":200,"vote_average":8.372}]}
        """,
        "/tmdb/movie/27205": """
        {"id":777,"title":"Inception","type":"movie","year":2010,"score":86,
        "ratings":[{"source":"tomatoes","value":86,"score":86},{"source":"tmdb","value":83},
                   {"source":"tomatoesaudience","value":91}]}
        """
    ])
    let client = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { await source.send($0) })
    let before = scope.ratingRevision
    try check(await client.ratings(for: movie, revision: before) == nil)
    scope.apply(settings, owner: "owner1")
    let epoch = scope.ratingRevision
    try check(epoch != before)
    scope.apply(settings, owner: "owner1")
    try check(scope.ratingRevision == epoch)
    async let first = client.ratings(for: movie, revision: epoch)
    async let second = client.ratings(for: movie, revision: epoch)
    let (score, coalesced) = await (first, second)
    try check(score == coalesced && score?.tmdb == 8.372 && score?.mdblist == 86 && score?.rotten == 86)
    try check(score?.text == "TMDB 8.4  ·  MDBList 86  ·  烂番茄 86%" && score?.viaMDBList == true)
    try check(await client.ratings(for: movie, revision: epoch) == score)
    let calls = await source.requests
    try check(calls.count == 2)
    try check(calls[0].url?.host == "api.themoviedb.org" && param(calls[0], "query") == "盗梦空间")
    try check(param(calls[0], "primary_release_year") == "2010" && param(calls[0], "language") == "zh-CN")
    try check(calls[0].value(forHTTPHeaderField: "Authorization") == "Bearer " + String(repeating: "x", count: 72))
    try check(param(calls[0], "api_key") == nil && param(calls[0], "apikey") == nil)
    try check(calls[1].url?.host == "api.mdblist.com" && param(calls[1], "apikey") == "fixture-mdb")
    try check(calls[1].value(forHTTPHeaderField: "Authorization") == nil && param(calls[1], "api_key") == nil)
    scope.apply(try profile(showMDB: false), owner: "owner1")
    try check(await client.ratings(for: movie, revision: epoch) == nil)
    let noAggregate = await client.ratings(for: movie, revision: scope.ratingRevision)
    try check(noAggregate?.mdblist == nil && noAggregate?.rotten == 86 && noAggregate?.tmdb == 8.372)
    try check(await source.requests.count == 4)
    scope.apply(try profile(showTMDB: false, showMDB: false, showRT: false), owner: "owner1")
    try check(await client.ratings(for: movie, revision: scope.ratingRevision)?.text == "")
    try check(await source.requests.count == 4)
    scope.activate("owner2")
    scope.apply(settings, owner: "owner1")
    try check(scope.profile == nil)
    scope.apply(settings, owner: "owner2")
    try check(await client.ratings(for: movie, revision: scope.ratingRevision) == score)
    try check(await source.requests.count == 6)
    let old = scope.ratingRevision
    let stale = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { request in
        scope.activate(nil)
        return await source.send(request)
    })
    try check(await stale.ratings(for: movie, revision: old) == nil)
    try check(await source.requests.count == 7) // Logout prevents the dependent MDBList call.

    let legacy = StylizedTitleLogoService.parseMdblistJson(Data("""
    {"title":"Movie","score":76,"ratings":[{"source":"tmdb","value":87},{"source":"imdb","value":9.3},
    {"source":"tomatoes","value":89},{"source":"tomatoesaudience","value":98}]}
    """.utf8))
    try check(legacy?.rtAudienceScore == 98 && legacy?.rtScore == 89 && legacy?.aggregateScore == 76)
    try check(legacy?.imdbScore == 9.3 && legacy?.tmdbScore == 8.7)
    let search = Data("""
    {"search":[{"title":"Other","year":2024,"type":"movie","imdb_id":"tt9234567"},
               {"title":"Movie","year":2024,"type":"movie","ids":{"imdbid":"tt1234567","tmdbid":213}}]}
    """.utf8)
    let exact = StylizedTitleLogoService.pickMdblistSearchTarget(from: search, targetYear: "2024", targetTitle: "Movie")
    try check(exact?.provider == "imdb" && exact?.mediaId == "tt1234567")
    try check(StylizedTitleLogoService.pickMdblistSearchTarget(from: search, targetYear: "2023") == nil)
    try await exerciseSeriesAndIDs()
    try await exerciseFallbackAndAmbiguity()
    try await exerciseLaterSeason()
    try await exerciseCMSFallback()
}

private func exerciseSeriesAndIDs() async throws {
    let series = CloudTVRatingQuery(title: "合成剧 第一季", year: "2024", categories: [], multipleEpisodes: true)!
    try check(series.title == "合成剧" && series.kind == .tv)
    let source = Responses([
        "/mirror/3/search/tv": """
        {"results":[{"name":"合成剧","media_type":"movie","first_air_date":"2024-10-01","id":7,"vote_average":6},
        {"name":"合成剧","first_air_date":"2024-01-01","id":8,"vote_count":0,"vote_average":9.6}]}
        """,
        "/mirror/3/tv/8": #"{"id":8,"vote_count":180,"vote_average":7.46}"#,
        "/tmdb/show/8": """
        {"type":"show","score":"73","ratings":[{"source":"tomatoesaudience","value":98},
        {"source":"tomatoes","value":0},{"source":"tmdb","value":83}]}
        """,
        "/imdb/show/tt1234567": #"{"imdb_id":"tt1234567","score":79}"#
    ])
    let scope = CloudTVScope()
    scope.activate("sample")
    scope.apply(try profile(proxy: "https://proxy.invalid/mirror/3/", tmdbKey: "fixture-v3"), owner: "sample")
    let client = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { await source.send($0) })
    let score = await client.ratings(for: series, revision: scope.ratingRevision)
    try check(score?.text == "TMDB 8.3  ·  MDBList 73  ·  烂番茄 0%")
    let calls = await source.requests
    try check(calls.count == 2 && calls[0].url?.host == "proxy.invalid")
    try check(param(calls[0], "first_air_date_year") == "2024" && param(calls[0], "api_key") == "fixture-v3")
    try check(calls[0].value(forHTTPHeaderField: "Authorization") == nil && calls[1].url?.host == "api.mdblist.com")

    var video = CmsVideo(id: "853", title: series.title)
    video.applyRatingHints(["vod_id": 853, "id": 853])
    try check(video.ratingTMDBID.isEmpty && video.ratingIMDBID.isEmpty)
    video.applyRatingHints(["media_type":"tv", "tmdb_id": 8, "vod_imdb_id":"tt1234567"])
    try check(video.ratingTMDBID == "8" && video.ratingIMDBID == "tt1234567")
    let roundtrip = try JSONDecoder().decode(CmsVideo.self, from: JSONEncoder().encode(video))
    try check(roundtrip.ratingTMDBID.isEmpty && roundtrip.ratingIMDBID.isEmpty)
    let direct = CloudTVRatingQuery(title: video.title, year: "", categories: [video.ratingCategory],
                                    multipleEpisodes: false, tmdbID: video.ratingTMDBID)!
    let known = await client.ratings(for: direct, revision: scope.ratingRevision)
    try check(known?.tmdb == 7.46 && known?.mdblist == 73)
    scope.apply(try profile(tmdb: false, showRT: false), owner: "sample")
    let imdb = CloudTVRatingQuery(title: video.title, year: "", categories: ["剧集"],
                                  multipleEpisodes: false, imdbID: video.ratingIMDBID)!
    try check(await client.ratings(for: imdb, revision: scope.ratingRevision)?.text == "MDBList 79")
    try check(await source.requests.count == 5)
    try check(CloudTVRatingQuery(title: "https://private.invalid/file", year: "", categories: [], multipleEpisodes: false) == nil)
    try check(CloudTVRatingQuery(title: "合成电影2", year: "", categories: ["电影"], multipleEpisodes: true)?.title == "合成电影2")
    try check(try !profile(proxy: "http://plain.invalid/").valid)
}

private func exerciseFallbackAndAmbiguity() async throws {
    let movie = CloudTVRatingQuery(title: "合成电影", year: "2001", categories: [], multipleEpisodes: false)!
    let scope = CloudTVScope()
    scope.activate("test")
    scope.apply(try profile(), owner: "test")
    func resolve(_ fixtures: [String: String]) async throws -> (String?, [String]) {
        let responses = Responses(fixtures)
        let service = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { await responses.send($0) })
        let scores = await service.ratings(for: movie, revision: scope.ratingRevision)
        return (scores?.text, await responses.requests.compactMap { $0.url?.path })
    }
    let (mixed, _) = try await resolve([
        "/3/search/multi": #"{"results":[{"title":"合成电影","media_type":"movie","release_date":"2001","id":21,"vote_average":6.85}]}"#,
        "/tmdb/movie/21": #"{"type":"movie","tmdb_id":99,"score":30}"#
    ])
    try check(mixed?.hasPrefix("TMDB ") == true && mixed?.contains("MDBList") == false)
    let (ambiguous, _) = try await resolve([
        "/3/search/multi": """
        {"results":[{"title":"合成电影","media_type":"movie","release_date":"2001-04-01","id":1,"vote_average":4},
        {"name":"合成电影","media_type":"tv","first_air_date":"2001-01-01","id":2,"vote_average":6}]}
        """
    ])
    try check(ambiguous == "")
    scope.apply(try profile(tmdb: false), owner: "test")
    let (selected, paths) = try await resolve([
        "/search/any": """
        {"search":[{"title":"错误片","year":2001,"type":"movie","ids":{"imdbid":"tt2345678"}},
        {"title":"合成电影","year":2000,"type":"movie","tmdb_id":1},
        {"title":"合成电影","year":"2001","type":"movie","imdb_id":"tt6543210","id":99}]}
        """,
        "/imdb/movie/tt6543210": """
        {"type":"movie","score":88,"ratings":[{"source":"tomatoesaudience","value":97},{"source":"tmdb","score":79}]}
        """
    ])
    try check(selected == "TMDB 7.9  ·  MDBList 88" && paths == ["/search/any", "/imdb/movie/tt6543210"])
    for (ids, path) in [(#""ids":{"tmdbid":44}"#, "/tmdb/movie/44"), (#""id":55"#, "/mdblist/movie/55")] {
        let (text, sent) = try await resolve([
            "/search/any": "{\"search\":[{\"title\":\"合成电影\",\"year\":2001,\"type\":\"movie\",\(ids)}]}",
            path: #"{"score":true,"ratings":[{"source":"tomatoes","value":101},{"source":"tmdb","value":false}]}"#
        ])
        try check(text == "" && sent.last == path)
    }
    let (nonMatch, rejected) = try await resolve([
        "/search/any": #"{"search":[{"title":"相似电影","year":2001,"type":"movie","id":13}]}"#
    ])
    try check(nonMatch == "" && rejected == ["/search/any"])
}

private func exerciseLaterSeason() async throws {
    let scope = CloudTVScope()
    scope.activate("series")
    scope.apply(try profile(mdb: false), owner: "series")
    let source = Responses([
        "/3/search/tv": #"{"results":[{"name":"合成剧","first_air_date":"2020-01-01","id":12,"vote_average":6.7}]}"#,
        "/3/tv/12": #"{"id":12,"vote_average":6.78,"seasons":[{"season_number":2,"air_date":"2025-02-01"}]}"#
    ])
    let client = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { await source.send($0) })
    let second = CloudTVRatingQuery(title: "合成剧 第二季", year: "2025", categories: [], multipleEpisodes: true)!
    let third = CloudTVRatingQuery(title: "合成剧 第三季", year: "2025", categories: [], multipleEpisodes: true)!
    try check(await client.ratings(for: second, revision: scope.ratingRevision)?.tmdb == 6.78)
    try check(await client.ratings(for: third, revision: scope.ratingRevision)?.tmdb == nil)
    let requests = await source.requests
    try check(requests.count == 4 && param(requests[0], "year") == "2025")
}

private func exerciseCMSFallback() async throws {
    let raw = """
    {"list":[{"vod_id":"cms-7","type_name":"电影","vod_class":"动作,科幻","vod_en":"Inception",
              "vod_name":"盗梦空间","vod_year":"2010"}]}
    """
    #if CT144_PORTABLE
    let root = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as! [String: [[String: String]]]
    let fields = root["list"]![0]
    var listing = CmsVideo(id: fields["vod_id"]!, title: fields["vod_name"]!, year: fields["vod_year"]!)
    listing.applyRatingHints(fields)
    #else
    let listing = try XCTUnwrap(CmsParser.parseListing(raw).videos.first)
    #endif
    let client = CmsClient()
    let primary = CmsVideo(id: "cms-7", title: "盗梦空间")
    let detail = client.mergeVideoFallback(primary: primary, fallback: listing)
    try check(detail.ratingOriginalTitle == "Inception" && detail.ratingCategory == "电影" && detail.year == "2010")
    let encoded = try JSONEncoder().encode(detail)
    try check(!String(decoding: encoded, as: UTF8.self).contains("Inception"))
    let wrong = client.mergeVideoFallback(primary: CmsVideo(id: "cms-7", title: "盗梦空间（下篇）"), fallback: listing)
    try check(wrong.ratingOriginalTitle.isEmpty)

    let empty = #"{"search":[],"total":0}"#
    let exact = #"{"title":"Inception","year":2010,"type":"movie","ids":{"tmdbid":27205,"imdbid":"tt1375666"}}"#
    let results = """
    {"total":3,"search":[{"title":"Inception Part II","year":2010,"type":"movie","ids":{"tmdbid":11}},
      \(exact),{"title":"Inception Revisited","year":2010,"type":"movie","ids":{"tmdbid":13}}]}
    """
    let scores = """
    {"title":"Inception","year":2010,"type":"movie","ids":{"tmdb":27205,"imdb":"tt1375666"},
     "score":86,"ratings":[{"source":"tomatoes","value":86},{"source":"tmdb","value":83}]}
    """
    let scope = CloudTVScope()
    scope.activate("sample")
    scope.apply(try profile(), owner: "sample")
    func run(_ video: CmsVideo, chinese: String = empty, english: String = results,
             response: String = scores) async throws -> (String?, [URLRequest]) {
        // No entry for TMDB means the transport is unreachable.
        let source = Responses(["/search/movie?盗梦空间": chinese, "/search/movie?Inception": english,
                                "/tmdb/movie/27205": response])
        let service = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { await source.send($0) })
        let input = CloudTVRatingInput(video: video)
        let value = await service.ratings(for: input, revision: scope.ratingRevision)
        let count = await source.requests.count
        let cached = await service.ratings(for: input, revision: scope.ratingRevision)
        try check(cached == value)
        try check(await source.requests.count == count)
        return (value?.text, await source.requests)
    }
    let (text, requests) = try await run(detail)
    try check(text == "TMDB 8.3  ·  MDBList 86  ·  烂番茄 86%")
    try check(requests.map { $0.url!.path } == ["/3/search/movie", "/search/movie", "/search/movie", "/tmdb/movie/27205"])
    try check(requests.compactMap { param($0, "query") } == ["盗梦空间", "盗梦空间", "Inception"])
    try check(param(requests[2], "year") == "2010")
    try check(requests.dropFirst().allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })

    scope.apply(try profile(tmdb: false, showTMDB: false), owner: "sample")
    try check(try await run(detail).0 == "MDBList 86  ·  烂番茄 86%")
    var known = detail
    known.ratingTMDBID = "27205"
    let direct = client.mergeVideoFallback(primary: primary, fallback: known)
    try check(try await run(direct).1.map { $0.url!.path } == ["/tmdb/movie/27205"])
    let duplicate = """
    {"search":[\(exact),{"title":"Inception","year":2010,"type":"movie","ids":{"tmdbid":55}}],"total":2}
    """
    for other in [duplicate, #"{"search":[{"title":"Inception Part II","year":2010,"type":"movie","id":2}]}"#,
                  #"{"search":[{"title":"Inception","year":2010,"type":"show","id":2}]}"#,
                  #"{"search":[{"title":"Inception","year":2009,"type":"movie","id":2}]}"#,
                  "{\"search\":[\(exact)],\"total\":2}"] {
        let rejected = try await run(detail, english: other)
        try check(rejected.0 == "" && rejected.1.count == 2)
    }
    try check(try await run(detail, response: scores.replacingOccurrences(of: "27205", with: "3")).0 == "")
    try check(try await run(detail, response: scores.replacingOccurrences(of: "Inception", with: "Inception Part II")).0 == "")
    try check(try await run(detail, chinese: #"{"error":"quota"}"#).1.count == 1)
    let ambiguity = duplicate.replacingOccurrences(of: "Inception", with: "盗梦空间")
    try check(try await run(detail, chinese: ambiguity).1.count == 1)

    for unsafe in ["daomengkongjian", "Daomengkongjian", "Dao Meng Kong Jian", "Inception?token=fake",
                   "https://test.invalid/title", "Inception Part Two", "Access Key", "Cookie Header",
                   "Inception/segment", "A-Personal-Token", String(repeating: "x", count: 90)] {
        var item = detail
        item.applyRatingHints(["type_name":"电影", "vod_en":unsafe])
        try check(try await run(item).1.count == 1)
    }
    for title in ["盗梦空间上篇", "盗梦空间（下）", "盗梦空间2"] {
        var cut = detail
        cut.title = title
        try check(CloudTVRatingQuery(CloudTVRatingInput(video: cut))?.original == nil)
    }
    scope.apply(try profile(showTMDB: false, showMDB: false, showRT: false), owner: "sample")
    try check(try await run(detail).1.isEmpty)
}
