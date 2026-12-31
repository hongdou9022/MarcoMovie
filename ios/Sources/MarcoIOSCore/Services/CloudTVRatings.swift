// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Small, transient snapshot. Title normalization and transliteration run on the rating actor.
public struct CloudTVRatingInput: Equatable, Sendable {
    let title: String
    let year: String
    let categories: [String]
    let multiple: Bool
    let tmdbID: String
    let imdbID: String
    let original: String

    public init(video: CmsVideo) {
        title = video.title
        year = video.year
        categories = [video.ratingCategory, video.mediaCategory, video.tag]
        multiple = video.lines.contains { $0.episodes.count > 1 }
        tmdbID = video.ratingTMDBID
        imdbID = video.ratingIMDBID
        original = video.ratingOriginalTitle
    }

    // Some sources use vod_en for slugs, paths or credentials. Do not truncate or decode it.
    static func titleHint(_ raw: String) -> String? {
        guard (2...80).contains(raw.utf8.count),
              raw.range(of: #"^[A-Z][a-z]{1,23}(?:[ '-][A-Za-z][a-z]{0,23}){0,10}\z"#,
                        options: .regularExpression) != nil,
              raw.range(of: #"(?i)token|cookie|secret|passw|passwd|auth|bearer|api.?key|session|private|https?|www|signature|access.?key"#,
                        options: .regularExpression) == nil else { return nil }
        return raw
    }
}

/// The CMS namespace (vod_id) is unrelated to either provider's namespace.
public struct CloudTVRatingQuery: Hashable, Sendable {
    enum Kind: String, Sendable {
        case movie, tv
        var mdb: String { self == .tv ? "show" : "movie" }
        init?(_ value: String) {
            switch value.lowercased() {
            case "movie", "film", "电影", "动作片", "爱情片", "剧情片", "科幻片", "恐怖片", "喜剧片", "动画电影": self = .movie
            case "tv", "series", "show", "电视剧", "剧集", "综艺", "连续剧", "美剧", "韩剧", "日剧", "国产剧": self = .tv
            default: return nil
            }
        }
    }

    let title: String
    let year: String?
    let seasonNumber: Int?
    let kind: Kind?
    let tmdbID: String?
    let imdbID: String?
    private(set) var original: String?

    init?(_ input: CloudTVRatingInput) {
        self.init(title: input.title, year: input.year, categories: input.categories, multipleEpisodes: input.multiple,
                  tmdbID: input.tmdbID, imdbID: input.imdbID)
        guard year != nil, kind != nil, seasonNumber == nil, tmdbID == nil, imdbID == nil,
              let hint = CloudTVRatingInput.titleHint(input.original),
              title.range(of: #"\p{Han}"#, options: .regularExpression) != nil,
              input.title.range(of: #"(?i)[上下中前后後终終][篇部集卷章段季话話]|[（(【\[]\s*[上下中]\s*[）)】\]]|[上下中]$|第[一二三四五六七八九十0-9]+[部季章篇]|part\s|续集|續集"#,
                                options: .regularExpression) == nil,
              title.rangeOfCharacter(from: .decimalDigits) == nil,
              hint.range(of: #"(?i)\b(?:part|chapter|volume|vol|ii|iii|iv|sequel|season|episode)\b"#,
                         options: .regularExpression) == nil,
              let latin = title.applyingTransform(.toLatin, reverse: false) else { return }
        let words = latin.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .split { !$0.isLetter && !$0.isNumber }
        let alias = hint.lowercased().filter(\.isLetter)
        guard !words.isEmpty, alias != words.joined(), alias != String(words.compactMap(\.first)) else { return }
        original = hint
    }

    public init?(title: String, year: String, categories: [String], multipleEpisodes: Bool,
                 tmdbID: String = "", imdbID: String = "") {
        guard !title.isEmpty, title.count <= 180,
              title.range(of: #"(?i)://|[/\\]|[?&=]|[\x00-\x1f]|(?:token|cookie|password)\s*:"#,
                          options: .regularExpression) == nil else { return nil }
        let clean = CanonicalTitleCleaner.parse(title, year: year)
        let category = categories.lazy.compactMap { Kind($0.trimmingCharacters(in: .whitespaces)) }.first
        var name = clean.cleanedTitle
        // Seasons are grouped under a single TV identity. Never trim a movie sequel numeral.
        let season = name.range(of: #"(?i)\s*(?:第\s*[一二三四五六七八九十百零〇两兩\d]+\s*季|\bseason\s*\d+|\bs\d{1,2}(?:e\d+)?)\s*$"#,
                                options: .regularExpression)
        if category != .movie, let season,
           let digits = name[season].range(of: #"[一二三四五六七八九十百零〇两兩0-9]+"#, options: .regularExpression) {
            seasonNumber = SeriesScraperService.parseChineseInt(String(name[digits]))
            name.removeSubrange(season)
        } else {
            seasonNumber = nil
        }
        guard name.rangeOfCharacter(from: .alphanumerics) != nil else { return nil }
        self.title = name
        self.year = clean.extractedYear
        self.kind = category ?? (season != nil || multipleEpisodes ? .tv : nil)
        self.tmdbID = Self.id(tmdbID)
        self.imdbID = Self.id(imdbID, imdb: true)
    }

    static func id(_ value: String, imdb: Bool = false) -> String? {
        let text = value.trimmingCharacters(in: .whitespacesAndNewlines)
        let pattern = imdb ? #"^tt[0-9]{5,12}$"# : #"^[1-9][0-9]{0,11}$"#
        return text.range(of: pattern, options: .regularExpression) == nil ? nil : text
    }
}

public struct CloudTVRatings: Equatable, Sendable {
    public var tmdb: Double?
    public var mdblist: Int?
    public var rotten: Int?
    public private(set) var viaMDBList = false

    public init(tmdb: Double? = nil, mdblist: Int? = nil, rotten: Int? = nil) {
        self.tmdb = tmdb.flatMap { $0 > 0 && $0 <= 10 ? $0 : nil }
        self.mdblist = mdblist.flatMap { (0...100).contains($0) ? $0 : nil }
        self.rotten = rotten.flatMap { (0...100).contains($0) ? $0 : nil }
    }

    public var text: String {
        var parts = [String]()
        if let tmdb { parts.append(String(format: "TMDB %.1f", locale: Locale(identifier: "en_US_POSIX"), tmdb)) }
        if let mdblist { parts.append("MDBList \(mdblist)") }
        if let rotten { parts.append("烂番茄 \(rotten)%") }
        return parts.joined(separator: "  ·  ")
    }

    fileprivate mutating func merge(_ data: RatingJSON, policy: RatingPolicy) {
        let original = tmdb
        let scores = MDBListScores(data)
        if policy.mdb { mdblist = scores.aggregate }
        if policy.rt { rotten = scores.critic }
        if policy.tmdb && tmdb == nil { tmdb = scores.tmdb }
        viaMDBList = mdblist != nil || rotten != nil || tmdb != original
    }
}

/// Shared with the local key connectivity check and legacy logo metadata pipeline.
struct MDBListScores {
    let aggregate: Int?
    private(set) var critic: Int?
    private(set) var audience: Int?
    private(set) var tmdb: Double?
    private(set) var imdb: Double?

    init(_ data: [String: Any]) {
        aggregate = percent(data["score"])
        for row in data["ratings"] as? [RatingJSON] ?? [] {
            switch string(row["source"]).lowercased() {
            case "tomatoes", "rottentomatoes", "rotten_tomatoes":
                critic = percent(row["value"]) ?? percent(row["score"])
            case "tomatoesaudience", "popcornmeter":
                audience = percent(row["value"]) ?? percent(row["score"])
            case "tmdb": tmdb = Self.outOfTen(row)
            case "imdb": imdb = Self.outOfTen(row)
            default: break
            }
        }
    }

    // MDBList normalizes score to 100. Some feeds also normalize value.
    private static func outOfTen(_ row: RatingJSON) -> Double? {
        if let value = number(row["value"]), value > 0, value <= 100 {
            return value <= 10 ? value : value / 10
        }
        if let score = number(row["score"]), score > 0, score <= 100 { return score / 10 }
        return nil
    }

    static func providerID(_ row: [String: Any], provider: String) -> String? {
        let ids = row["ids"] as? RatingJSON
        let values = [ids?[provider], ids?[provider + "_id"], ids?[provider + "id"],
                      row[provider + "_id"], row[provider + "id"], row[provider]]
        for value in values {
            if let id = CloudTVRatingQuery.id(string(value), imdb: provider == "imdb") { return id }
        }
        if provider == "imdb" { return CloudTVRatingQuery.id(string(row["id"]), imdb: true) }
        return provider == "mdblist" ? CloudTVRatingQuery.id(string(row["id"])) : nil
    }
}

private typealias RatingJSON = [String: Any]

private func string(_ raw: Any?) -> String {
    if let value = raw as? String { return value.trimmingCharacters(in: .whitespacesAndNewlines) }
    if let value = raw as? NSNumber, String(cString: value.objCType) != "c" { return value.stringValue }
    return ""
}

private func number(_ value: Any?) -> Double? {
    guard let n = Double(string(value)), n.isFinite else { return nil }
    return n
}

private func percent(_ raw: Any?) -> Int? {
    guard let n = number(raw), (0...100).contains(n) else { return nil }
    return Int(n.rounded())
}

private struct RatingPolicy {
    let tmdb: Bool
    let mdb: Bool
    let rt: Bool
    init(_ profile: CloudTVMetadata) {
        tmdb = profile.ratings?["tmdb"] != false
        mdb = profile.ratings?["mdblist"] != false
        rt = profile.ratings?["rotten"] != false
    }
}

private struct RatingLookup {
    typealias Kind = CloudTVRatingQuery.Kind
    struct Target: Hashable {
        let provider: String
        let kind: Kind
        let id: String
        var original: String? = nil
    }
    let query: CloudTVRatingQuery
    let profile: CloudTVMetadata
    let load: @Sendable (URLRequest) async -> Data?
    let isCurrent: @Sendable () -> Bool

    func resolve() async -> CloudTVRatings {
        let policy = RatingPolicy(profile)
        var result = CloudTVRatings()
        var target: Target?
        if let kind = query.kind, let id = query.tmdbID {
            target = Target(provider: "tmdb", kind: kind, id: id)
        }
        let useMDB = profile.mdblist?.mode == "enabled" && (policy.mdb || policy.rt || policy.tmdb)
        if profile.tmdb.mode == "enabled", policy.tmdb || (useMDB && target == nil && query.imdbID == nil) {
            if let match = await tmdb(target) {
                target = match.0
                if policy.tmdb { result.tmdb = match.1 }
            }
        }
        guard useMDB, policy.rt || policy.mdb || (policy.tmdb && result.tmdb == nil) else { return result }
        if target == nil, let id = query.imdbID, let kind = query.kind {
            target = Target(provider: "imdb", kind: kind, id: id)
        }
        if target == nil { target = await searchMDB() }
        if let target, let row = await fetch("/\(target.provider)/\(target.kind.mdb)/\(target.id)", mdb: true),
           confirms(row, target: target) {
            result.merge(row, policy: policy)
        }
        return result
    }

    private func fetch(_ path: String, mdb: Bool = false, params: [String:String] = [:]) async -> RatingJSON? {
        let provider = mdb ? profile.mdblist : profile.tmdb
        guard let key = provider?.apiKey?.trimmingCharacters(in: .whitespacesAndNewlines), !key.isEmpty,
              !key.contains("\r"), !key.contains("\n"), !Task.isCancelled, isCurrent() else { return nil }
        var root = "https://api.mdblist.com"
        var queryItems = params
        var authorization: String?
        if mdb {
            queryItems["apikey"] = key
        } else {
            root = profile.tmdb.apiProxy ?? ""
            if root.isEmpty { root = "https://api.themoviedb.org" }
            while root.hasSuffix("/") { root.removeLast() }
            if !root.hasSuffix("/3") { root += "/3" }
            queryItems["language"] = profile.tmdb.language ?? "zh-CN"
            if key.lowercased().hasPrefix("bearer ") { authorization = key }
            else if key.count >= 64 { authorization = "Bearer " + key }
            else { queryItems["api_key"] = key }
        }
        guard var url = URLComponents(string: root + path), url.scheme == "https" else { return nil }
        url.queryItems = queryItems.map { URLQueryItem(name: $0.key, value: $0.value) }
        url.percentEncodedQuery = url.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let endpoint = url.url else { return nil }
        var request = URLRequest(url: endpoint, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 6)
        request.setValue(authorization, forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        guard let data = await load(request), data.count <= 2_097_152, !Task.isCancelled, isCurrent(),
              let row = try? JSONSerialization.jsonObject(with: data) as? RatingJSON,
              row["response"] as? Bool != false, row["success"] as? Bool != false,
              string(row["error"]).isEmpty else { return nil }
        return row
    }

    private func matches(_ row: RatingJSON, kind: Kind, mdb: Bool) -> Bool {
        guard query.kind == nil || query.kind == kind else { return false }
        let date = mdb ? "year" : (kind == .movie ? "release_date" : "first_air_date")
        if let year = query.year, string(row[date]).prefix(4) != year {
            // A later season's release year is not necessarily the show's first year.
            guard !mdb, kind == .tv, (query.seasonNumber ?? 0) > 1,
                  let first = Int(string(row[date]).prefix(4)), first < (Int(year) ?? 0) else { return false }
        }
        let wanted = CanonicalTitleCleaner.normalizeIdentityKey(query.title)
        return ["title", "name", "original_title", "original_name"].contains {
            let value = string(row[$0])
            return !value.isEmpty && CanonicalTitleCleaner.normalizeIdentityKey(value) == wanted
        }
    }

    private func tmdb(_ target: Target?) async -> (Target, Double?)? {
        func vote(_ row: RatingJSON) -> Double? {
            guard number(row["vote_count"]) != 0, let score = number(row["vote_average"]),
                  score > 0, score <= 10 else { return nil }
            return score
        }
        if let target {
            guard let row = await fetch("/\(target.kind.rawValue)/\(target.id)"),
                  string(row["id"]) == target.id else { return nil }
            return (target, vote(row))
        }
        var params = ["query": query.title, "include_adult": "false"]
        if let year = query.year, let kind = query.kind {
            let tvYear = (query.seasonNumber ?? 0) > 1 ? "year" : "first_air_date_year"
            params[kind == .movie ? "primary_release_year" : tvYear] = year
        }
        let path = "/search/" + (query.kind?.rawValue ?? "multi")
        guard let response = await fetch(path, params: params),
              let rows = response["results"] as? [RatingJSON] else { return nil }
        var found: (Target, Double?)?
        var verifySeason = false
        for row in rows {
            let type = string(row["media_type"])
            guard let kind = type.isEmpty ? query.kind : Kind(type),
                  let id = CloudTVRatingQuery.id(string(row["id"])),
                  query.tmdbID == nil || query.tmdbID == id, matches(row, kind: kind, mdb: false) else { continue }
            let match = Target(provider: "tmdb", kind: kind, id: id)
            if let found, found.0 != match { return nil }
            found = (match, vote(row))
            verifySeason = kind == .tv && query.year.map { string(row["first_air_date"]).prefix(4) != $0 } == true
        }
        if verifySeason, let found, let season = query.seasonNumber, let year = query.year {
            guard let detail = await fetch("/tv/\(found.0.id)"), string(detail["id"]) == found.0.id,
                  let seasons = detail["seasons"] as? [RatingJSON],
                  seasons.contains(where: { string($0["season_number"]) == String(season)
                      && string($0["air_date"]).prefix(4) == year }) else { return nil }
            return (found.0, vote(detail) ?? found.1)
        }
        return found
    }

    private func searchMDB() async -> Target? {
        var params = ["query": query.title, "limit": "20"]
        params["year"] = query.year
        let path = "/search/" + (query.kind?.mdb ?? "any")
        guard let response = await fetch(path, mdb: true, params: params),
              let rows = response["search"] as? [RatingJSON] else { return nil }
        // One extra search only after an explicit empty response. Never retry errors or ambiguity.
        if rows.isEmpty, response["total"] == nil || number(response["total"]) == 0,
           let original = query.original, let kind = query.kind, let year = query.year {
            params["query"] = original
            guard let retry = await fetch(path, mdb: true, params: params),
                  let choices = retry["search"] as? [RatingJSON],
                  retry["total"] == nil || number(retry["total"]) == Double(choices.count) else { return nil }
            let matches = choices.filter {
                Kind(string($0["type"] ?? $0["media_type"])) == kind && string($0["year"]) == year
                    && string($0["title"] ?? $0["name"]).caseInsensitiveCompare(original) == .orderedSame
            }
            guard matches.count == 1, let row = matches.first else { return nil }
            return target(for: row, kind: kind, original: original)
        }
        var candidates = Set<Target>()
        for row in rows {
            let type = string(row["type"] ?? row["mediatype"] ?? row["media_type"])
            guard let kind = type.isEmpty ? query.kind : Kind(type), matches(row, kind: kind, mdb: true),
                  query.tmdbID == nil || MDBListScores.providerID(row, provider: "tmdb") == query.tmdbID,
                  query.imdbID == nil || MDBListScores.providerID(row, provider: "imdb") == query.imdbID else { continue }
            if let match = target(for: row, kind: kind) { candidates.insert(match) }
        }
        return candidates.count == 1 ? candidates.first : nil
    }

    private func target(for row: RatingJSON, kind: Kind, original: String? = nil) -> Target? {
        for provider in ["tmdb", "imdb", "mdblist"] {
            if let id = MDBListScores.providerID(row, provider: provider) {
                return Target(provider: provider, kind: kind, id: id, original: original)
            }
        }
        return nil
    }

    /// A detail response can use a translated title. Check typed IDs, not translated labels.
    private func confirms(_ row: RatingJSON, target: Target) -> Bool {
        let type = string(row["type"] ?? row["mediatype"] ?? row["media_type"])
        if !type.isEmpty, Kind(type) != target.kind { return false }
        if let original = target.original {
            let name = string(row["title"] ?? row["name"])
            if !name.isEmpty, name != query.title, name.caseInsensitiveCompare(original) != .orderedSame { return false }
            if row["year"] != nil, string(row["year"]) != query.year { return false }
        }
        if let id = MDBListScores.providerID(row, provider: target.provider), id != target.id { return false }
        if let imdb = query.imdbID, let id = MDBListScores.providerID(row, provider: "imdb"), id != imdb { return false }
        return true
    }
}

/// In-memory only. Coalesce the same title in the visible hero, detail and playback surfaces.
/// A generation change invalidates pending results even when two owners share a revision number.
public actor CloudTVRatingService {
    typealias Snapshot = @Sendable () -> (UInt64, CloudTVMetadata?)
    typealias Transport = @Sendable (URLRequest) async -> Data?
    private let snapshot: Snapshot
    private let load: Transport
    private var generation: UInt64?
    private var pending = [CloudTVRatingQuery: Task<CloudTVRatings, Never>]()
    private var cache = [CloudTVRatingQuery: (expires: Date, value: CloudTVRatings)]()

    init(snapshot: @escaping Snapshot, load: @escaping Transport) {
        self.snapshot = snapshot
        self.load = load
    }

    public func ratings(for input: CloudTVRatingInput, revision: UInt64) async -> CloudTVRatings? {
        guard !Task.isCancelled, snapshot().0 == revision, let query = CloudTVRatingQuery(input) else { return nil }
        return await ratings(for: query, revision: revision)
    }

    public func ratings(for query: CloudTVRatingQuery, revision: UInt64) async -> CloudTVRatings? {
        let (current, metadata) = snapshot()
        guard current == revision, !Task.isCancelled else { return nil }
        if generation != current {
            pending.values.forEach { $0.cancel() }
            pending.removeAll()
            cache.removeAll()
            generation = current
        }
        guard let profile = metadata, profile.valid else { return nil }
        if let hit = cache[query], hit.expires > Date() { return hit.value }
        let task: Task<CloudTVRatings, Never>
        let started = pending[query] == nil
        if let existing = pending[query] {
            task = existing
        } else {
            let lookup = RatingLookup(query: query, profile: profile, load: load, isCurrent: { [snapshot] in
                let (epoch, value) = snapshot()
                return epoch == revision && value != nil
            })
            task = Task { await lookup.resolve() }
            pending[query] = task
        }
        let scores = await task.value
        guard generation == revision else { return nil }
        if started { pending[query] = nil }
        let (epoch, active) = snapshot()
        guard epoch == revision, active != nil else { return nil }
        if started {
            if cache.count >= 128, let first = cache.min(by: { $0.value.expires < $1.value.expires }) {
                cache[first.key] = nil
            }
            let policy = RatingPolicy(profile)
            let missing = (policy.tmdb && scores.tmdb == nil) || (policy.mdb && scores.mdblist == nil)
                || (policy.rt && scores.rotten == nil)
            cache[query] = (Date().addingTimeInterval(missing ? 60 : 1800), scores)
        }
        return Task.isCancelled ? nil : scores
    }
}
