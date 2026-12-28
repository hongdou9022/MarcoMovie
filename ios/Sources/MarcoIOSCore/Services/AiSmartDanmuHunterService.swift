// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import Foundation

// MARK: - Smart Danmu Hunter Models

public struct AiDanmuHuntQueryPlan: Codable, Equatable, Hashable, Sendable {
    public let canonicalTitle: String
    public let seasonNumber: Int?
    public let episodeIndex: Int
    public let aliases: [String]
    public let searchKeywords: [String]
    public let usedAiNormalization: Bool

    public init(
        canonicalTitle: String,
        seasonNumber: Int? = nil,
        episodeIndex: Int = 1,
        aliases: [String] = [],
        searchKeywords: [String] = [],
        usedAiNormalization: Bool = false
    ) {
        self.canonicalTitle = canonicalTitle
        self.seasonNumber = seasonNumber
        self.episodeIndex = max(1, episodeIndex)
        self.aliases = aliases
        self.searchKeywords = searchKeywords
        self.usedAiNormalization = usedAiNormalization
    }
}

public enum AiDanmuHuntSourceKind: String, Codable, Equatable, Hashable, Sendable {
    case configuredDandan = "configured_dandan"
    case publicDandan = "public_dandan"
    case bilibiliPgc = "bilibili_pgc"

    public var labelZh: String {
        switch self {
        case .configuredDandan: return "自定弹幕源"
        case .publicDandan: return "弹弹Play 公开库"
        case .bilibiliPgc: return "哔哩哔哩番剧/影视"
        }
    }
}

public struct AiDanmuHuntCandidate: Codable, Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let sourceKind: AiDanmuHuntSourceKind
    public let origin: String
    public let episodeId: String
    public let cid: String
    public let animeTitle: String
    public let episodeTitle: String
    public let score: Double
    public let estimatedCount: Int

    public init(
        id: String,
        sourceKind: AiDanmuHuntSourceKind,
        origin: String,
        episodeId: String = "",
        cid: String = "",
        animeTitle: String,
        episodeTitle: String,
        score: Double,
        estimatedCount: Int = 0
    ) {
        self.id = id
        self.sourceKind = sourceKind
        self.origin = origin
        self.episodeId = episodeId
        self.cid = cid
        self.animeTitle = animeTitle
        self.episodeTitle = episodeTitle
        self.score = score
        self.estimatedCount = max(0, estimatedCount)
    }
}

public struct AiDanmuHuntResult: Codable, Equatable, Sendable {
    public let plan: AiDanmuHuntQueryPlan
    public let candidates: [AiDanmuHuntCandidate]
    public let selectedCandidate: AiDanmuHuntCandidate?
    public let comments: [DanmuComment]
    public let sourceSummary: String

    public init(
        plan: AiDanmuHuntQueryPlan,
        candidates: [AiDanmuHuntCandidate],
        selectedCandidate: AiDanmuHuntCandidate?,
        comments: [DanmuComment],
        sourceSummary: String
    ) {
        self.plan = plan
        self.candidates = candidates
        self.selectedCandidate = selectedCandidate
        self.comments = comments
        self.sourceSummary = sourceSummary
    }
}

// MARK: - AI Smart Danmu Hunter Service

/// Multi-source AI-assisted danmaku hunter supporting:
/// - Deterministic + AI-assisted title / season / episode / multilingual alias normalization
/// - Concurrent discovery across user-configured DandanPlay origins, public DandanPlay Open API v2
///   (strictly credential-free), and Bilibili PGC (`search/type` + `pgc/view/web/season` CID lookup)
/// - Raw DEFLATE / GZIP / XML / JSON comment decoding with `DanmuBlockFilter` enforcement
/// - Hard Privacy Space fuse & offline Ed25519 AI Lab passcode gates on every entry point.
public final class AiSmartDanmuHunterService: @unchecked Sendable {
    public typealias HttpFetcher = @Sendable (URLRequest) async throws -> (Data, HTTPURLResponse)

    private static let publicDandanOrigin = "https://api.dandanplay.net"
    private static let bilibiliApiOrigin = "https://api.bilibili.com"
    private static let bilibiliReferer = "https://www.bilibili.com/"
    private static let bilibiliDesktopUa =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private static let buvidLock = NSLock()
    private static var cachedBilibiliBuvid3: String = ""

    private static let sxeRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9])S0?(\d{1,2})\s*[.\-_ ]*E(?:P)?0?(\d{1,4})(?![A-Za-z0-9])"#,
        options: [.caseInsensitive]
    )
    private static let seasonRegex = try! NSRegularExpression(
        pattern: #"(?:第\s*([一二三四五六七八九十百零〇两兩\d]+)\s*[季部辑]|(?<![A-Za-z0-9])(?:Season\s*|S)0?(\d{1,2})(?![A-Za-z0-9]))"#,
        options: [.caseInsensitive]
    )
    private static let zhEpisodeRegex = try! NSRegularExpression(
        pattern: #"第\s*0?(\d{1,4})\s*[集话話回期]"#,
        options: []
    )
    private static let epTokenRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9])E(?:P)?\s*0?(\d{1,4})(?![A-Za-z0-9])"#,
        options: [.caseInsensitive]
    )
    private static let standaloneNumberRegex = try! NSRegularExpression(
        pattern: #"^\s*0?(\d{1,4})\s*$"#,
        options: []
    )
    private static let htmlTagRegex = try! NSRegularExpression(
        pattern: #"<[^>]+>"#,
        options: []
    )

    private let aiService: AiService
    private let danmuService: DanmuService
    private let session: URLSession
    private let httpFetcher: HttpFetcher?

    public init(
        aiService: AiService,
        danmuService: DanmuService = DanmuService(),
        session: URLSession? = nil,
        httpFetcher: HttpFetcher? = nil
    ) {
        self.aiService = aiService
        self.danmuService = danmuService
        self.httpFetcher = httpFetcher
        if let session = session {
            self.session = session
        } else {
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 10
            cfg.timeoutIntervalForResource = 20
            cfg.httpShouldSetCookies = false
            self.session = URLSession(configuration: cfg)
        }
    }

    // MARK: - Stage 1: Query Normalization

    public func normalizeQuery(
        rawTitle: String,
        episodeIndex: Int = 1,
        episodeName: String = "",
        year: String = "",
        isPrivateSpace: Bool = false
    ) async throws -> AiDanmuHuntQueryPlan {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        let trimmedRaw = rawTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        let parsedTitle = CanonicalTitleCleaner.parse(trimmedRaw, year: year.isEmpty ? nil : year)
        let cleaned = CanonicalTitleCleaner.clean(trimmedRaw)
        let baselineTitle = cleaned.isEmpty ? trimmedRaw : cleaned

        let localMeta = parseSeasonAndEpisode(
            rawTitle: trimmedRaw,
            episodeName: episodeName,
            fallbackEpisodeIndex: episodeIndex
        )
        let localKeywords = buildSearchKeywords(
            canonicalTitle: baselineTitle,
            coreTitle: parsedTitle.coreTitle,
            aliases: [],
            seasonNumber: localMeta.season
        )

        let aiCfg = aiService.storage.aiConfig()
        guard aiCfg.enabled && aiService.hasUsableCredentials() && !baselineTitle.isEmpty else {
            return AiDanmuHuntQueryPlan(
                canonicalTitle: baselineTitle,
                seasonNumber: localMeta.season,
                episodeIndex: localMeta.episode,
                aliases: [],
                searchKeywords: localKeywords,
                usedAiNormalization: false
            )
        }

        do {
            let sysPrompt = """
            你是影视与动漫弹幕匹配专家。根据原始片名与分集信息，规范化主片名、季数、集号并提供中/英/日常见别名。
            严格仅输出合法 JSON 对象，禁止输出 Markdown 代码块或任何网址：
            {"canonicalTitle":"标准中文主片名","seasonNumber":null,"episodeIndex":1,"aliases":["中文别名","English Title","日本語タイトル"]}
            """
            let userPrompt = """
            原始片名：\(trimmedRaw)
            清洗片名：\(baselineTitle)
            分集名称：\(episodeName.isEmpty ? "无" : episodeName)
            当前集号：\(localMeta.episode)
            年份：\(year.isEmpty ? (parsedTitle.extractedYear ?? "未知") : year)
            """
            let completion = try await aiService.complete(
                systemPrompt: sysPrompt,
                userPrompt: userPrompt,
                preferFastModel: true,
                isPrivateSpace: isPrivateSpace
            )
            if let slice = AiService.extractJsonObjectSlice(completion.text),
               !AiService.containsForbiddenUrl(slice),
               let obj = (try? JSONSerialization.jsonObject(with: Data(slice.utf8))) as? [String: Any]
            {
                let aiCanonical = Self.cleanText(obj["canonicalTitle"] ?? obj["title"])
                let effectiveCanonical = (!aiCanonical.isEmpty && !AiService.containsForbiddenUrl(aiCanonical))
                    ? aiCanonical
                    : baselineTitle

                let rawSeason = Self.parseIntValue(obj["seasonNumber"] ?? obj["season"])
                let effectiveSeason: Int? = {
                    if let s = rawSeason, s >= 1, s <= 99 { return s }
                    return localMeta.season
                }()

                let rawEpisode = Self.parseIntValue(obj["episodeIndex"] ?? obj["episode"])
                let effectiveEpisode: Int = {
                    if episodeIndex > 1 { return episodeIndex }
                    if let e = rawEpisode, e >= 1, e <= 9999 { return e }
                    return localMeta.episode
                }()

                let rawAliases = (obj["aliases"] as? [Any]) ?? (obj["alt_titles"] as? [Any]) ?? []
                var aliases: [String] = []
                var seenAlias = Set<String>([CanonicalTitleCleaner.normalizeIdentityKey(effectiveCanonical)])
                for item in rawAliases {
                    let candidate = Self.cleanText(item)
                    guard !candidate.isEmpty,
                          !AiService.containsForbiddenUrl(candidate)
                    else { continue }
                    let key = CanonicalTitleCleaner.normalizeIdentityKey(candidate)
                    if !key.isEmpty && seenAlias.insert(key).inserted {
                        aliases.append(candidate)
                    }
                    if aliases.count >= 6 { break }
                }

                let mergedKeywords = buildSearchKeywords(
                    canonicalTitle: effectiveCanonical,
                    coreTitle: parsedTitle.coreTitle,
                    aliases: [baselineTitle] + aliases,
                    seasonNumber: effectiveSeason
                )
                return AiDanmuHuntQueryPlan(
                    canonicalTitle: effectiveCanonical,
                    seasonNumber: effectiveSeason,
                    episodeIndex: effectiveEpisode,
                    aliases: aliases,
                    searchKeywords: mergedKeywords,
                    usedAiNormalization: true
                )
            }
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            // Gracefully fall back to deterministic local plan when AI is unavailable or returns malformed text
        }

        return AiDanmuHuntQueryPlan(
            canonicalTitle: baselineTitle,
            seasonNumber: localMeta.season,
            episodeIndex: localMeta.episode,
            aliases: [],
            searchKeywords: localKeywords,
            usedAiNormalization: false
        )
    }

    // MARK: - Stage 2: Concurrent Multi-Source Candidate Hunting

    public func huntCandidates(
        plan: AiDanmuHuntQueryPlan,
        settings: DanmuSettings = DanmuSettings(),
        includePublicFallback: Bool = true,
        isPrivateSpace: Bool = false
    ) async throws -> [AiDanmuHuntCandidate] {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        let keywords = plan.searchKeywords.isEmpty
            ? [plan.canonicalTitle].filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            : plan.searchKeywords
        guard !keywords.isEmpty else { return [] }

        let gathered: [AiDanmuHuntCandidate] = await withTaskGroup(of: [AiDanmuHuntCandidate].self) { group in
            // (a) User-configured DandanPlay origins
            group.addTask { [self] in
                await self.searchConfiguredDandanOrigins(plan: plan, keywords: keywords, settings: settings)
            }

            // (b) Public DandanPlay Open API v2 fallback (STRICTLY credential-free)
            if includePublicFallback {
                group.addTask { [self] in
                    await self.searchPublicDandanPlay(plan: plan, keywords: keywords)
                }
            }

            // (c) Public Bilibili PGC (`search/type` + `pgc/view/web/season`)
            group.addTask { [self] in
                await self.searchBilibiliPgc(plan: plan, keywords: keywords)
            }

            var all: [AiDanmuHuntCandidate] = []
            for await batch in group {
                all.append(contentsOf: batch)
            }
            return all
        }

        // Deduplicate & keep highest-ranked entry per unique media target
        var bestByDedupKey: [String: AiDanmuHuntCandidate] = [:]
        for candidate in gathered {
            let dedupKey: String
            switch candidate.sourceKind {
            case .bilibiliPgc:
                dedupKey = "bilibili|\(candidate.cid)"
            case .configuredDandan, .publicDandan:
                let normOrigin = (DanmuService.normalizeOrigin(candidate.origin) ?? candidate.origin).lowercased()
                dedupKey = "dandan|\(normOrigin)|\(candidate.episodeId)"
            }
            if let existing = bestByDedupKey[dedupKey] {
                let preferNew: Bool
                if candidate.sourceKind == .configuredDandan && existing.sourceKind == .publicDandan {
                    preferNew = true
                } else if existing.sourceKind == .configuredDandan && candidate.sourceKind == .publicDandan {
                    preferNew = false
                } else {
                    preferNew = candidate.score > existing.score
                }
                if preferNew {
                    bestByDedupKey[dedupKey] = candidate
                }
            } else {
                bestByDedupKey[dedupKey] = candidate
            }
        }

        return bestByDedupKey.values.sorted { lhs, rhs in
            if abs(lhs.score - rhs.score) > 0.0001 {
                return lhs.score > rhs.score
            }
            if lhs.estimatedCount != rhs.estimatedCount {
                return lhs.estimatedCount > rhs.estimatedCount
            }
            return lhs.id < rhs.id
        }
    }

    // MARK: - Stage 3: Comment Fetching & Filtering

    public func fetchComments(
        for candidate: AiDanmuHuntCandidate,
        settings: DanmuSettings = DanmuSettings(),
        isPrivateSpace: Bool = false
    ) async throws -> [DanmuComment] {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        switch candidate.sourceKind {
        case .bilibiliPgc:
            let cleanCid = candidate.cid.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !cleanCid.isEmpty else { return [] }
            let encodedCid = Self.encodeQueryValue(cleanCid)
            guard let url = URL(string: "\(Self.bilibiliApiOrigin)/x/v1/dm/list.so?oid=\(encodedCid)") else {
                return []
            }
            await ensureBilibiliBuvidCookieIfNeeded()
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
            req.httpMethod = "GET"
            prepareBilibiliRequest(&req, acceptJson: false)
            // Bilibili `/x/v1/dm/list.so` serves raw RFC 1951 deflate without zlib headers;
            // setting `Accept-Encoding: identity` prevents URLSession `-1015` decode crashes while
            // `AiDanmuMatcher.decodeBilibiliDanmuXml` handles both plain XML and raw deflate bytes!
            req.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            let (data, http) = try await performRequest(req)
            guard (200...299).contains(http.statusCode) else {
                throw MarcoError.networkFailure("哔哩哔哩弹幕拉取失败（HTTP \(http.statusCode)）")
            }
            let xmlText = AiDanmuMatcher.decodeBilibiliDanmuXml(data)
            let parsed = try DanmuService.parseCommentsPayload(Data(xmlText.utf8), settings: settings)
            return Self.applyBlockFilter(parsed, settings: settings)

        case .configuredDandan:
            if candidate.episodeId == "__fongmi_direct__", !candidate.cid.isEmpty {
                let fongmiCand = DanmuFongmiCandidate(
                    name: candidate.episodeTitle,
                    platformTag: candidate.animeTitle,
                    commentUrl: candidate.cid
                )
                if httpFetcher == nil {
                    let fetched = try await danmuService.fetchCommentsFromFongmiCandidate(fongmiCand, settings: settings)
                    return Self.applyBlockFilter(fetched, settings: settings)
                }
                guard let directUrl = URL(string: candidate.cid) else { return [] }
                var req = URLRequest(url: directUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
                req.httpMethod = "GET"
                req.setValue("application/json, application/xml, text/xml", forHTTPHeaderField: "Accept")
                let (data, http) = try await performRequest(req)
                guard (200...299).contains(http.statusCode) else {
                    throw MarcoError.networkFailure("聚合弹幕拉取返回 HTTP \(http.statusCode)")
                }
                let parsed = try DanmuService.parseCommentsPayload(data, settings: settings)
                return Self.applyBlockFilter(parsed, settings: settings)
            }

            guard !candidate.episodeId.isEmpty else { return [] }
            if httpFetcher == nil {
                let fetched = try await danmuService.fetchComments(
                    origin: candidate.origin,
                    episodeId: candidate.episodeId,
                    settings: settings
                )
                return Self.applyBlockFilter(fetched, settings: settings)
            }
            guard let normOrigin = DanmuService.normalizeOrigin(candidate.origin) else { return [] }
            let encodedEp = Self.encodePathSegment(candidate.episodeId)
            let apiPath = "/api/v2/comment/\(encodedEp)"
            guard let url = URL(string: "\(normOrigin)\(apiPath)?withRelated=true&chConvert=1") else {
                return []
            }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
            req.httpMethod = "GET"
            req.setValue("application/json, application/xml, text/xml", forHTTPHeaderField: "Accept")
            applySignatureIfAuthorized(request: &req, origin: normOrigin, apiPath: apiPath, settings: settings)
            let (data, http) = try await performRequest(req)
            guard (200...299).contains(http.statusCode) else {
                throw MarcoError.networkFailure("弹幕接口返回 HTTP \(http.statusCode)")
            }
            let parsed = try DanmuService.parseCommentsPayload(data, settings: settings)
            return Self.applyBlockFilter(parsed, settings: settings)

        case .publicDandan:
            // Public DandanPlay endpoint: NEVER attach user appId/appSecret credentials.
            guard !candidate.episodeId.isEmpty,
                  let normOrigin = DanmuService.normalizeOrigin(candidate.origin)
            else { return [] }
            let encodedEp = Self.encodePathSegment(candidate.episodeId)
            let apiPath = "/api/v2/comment/\(encodedEp)"
            guard let url = URL(string: "\(normOrigin)\(apiPath)?withRelated=true&chConvert=1") else {
                return []
            }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
            req.httpMethod = "GET"
            req.setValue("application/json, application/xml, text/xml", forHTTPHeaderField: "Accept")
            let (data, http) = try await performRequest(req)
            guard (200...299).contains(http.statusCode) else {
                throw MarcoError.networkFailure("弹弹Play 公开弹幕拉取失败（HTTP \(http.statusCode)）")
            }
            let parsed = try DanmuService.parseCommentsPayload(data, settings: settings)
            return Self.applyBlockFilter(parsed, settings: settings)
        }
    }

    // MARK: - Stage 4: End-to-End One-Shot Hunt & Mount

    public func huntAndMountComments(
        rawTitle: String,
        episodeIndex: Int = 1,
        episodeName: String = "",
        year: String = "",
        settings: DanmuSettings = DanmuSettings(),
        includePublicFallback: Bool = true,
        isPrivateSpace: Bool = false
    ) async throws -> AiDanmuHuntResult {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        let plan = try await normalizeQuery(
            rawTitle: rawTitle,
            episodeIndex: episodeIndex,
            episodeName: episodeName,
            year: year,
            isPrivateSpace: isPrivateSpace
        )
        let candidates = try await huntCandidates(
            plan: plan,
            settings: settings,
            includePublicFallback: includePublicFallback,
            isPrivateSpace: isPrivateSpace
        )

        var selected: AiDanmuHuntCandidate?
        var mountedComments: [DanmuComment] = []

        for candidate in candidates.prefix(4) {
            try Task.checkCancellation()
            if let fetched = try? await fetchComments(
                for: candidate,
                settings: settings,
                isPrivateSpace: isPrivateSpace
            ), !fetched.isEmpty {
                selected = candidate
                mountedComments = fetched
                break
            }
        }

        let summary: String
        if let picked = selected, !mountedComments.isEmpty {
            let epPart = picked.episodeTitle.isEmpty ? "第 \(plan.episodeIndex) 集" : picked.episodeTitle
            summary = "已从\(picked.sourceKind.labelZh)挂载 \(mountedComments.count) 条弹幕（\(picked.animeTitle) · \(epPart)）"
        } else if !candidates.isEmpty {
            summary = "已发现 \(candidates.count) 个弹幕候选，但均未返回有效弹幕内容"
        } else {
            summary = "未检索到《\(plan.canonicalTitle)》第 \(plan.episodeIndex) 集的匹配弹幕"
        }

        return AiDanmuHuntResult(
            plan: plan,
            candidates: candidates,
            selectedCandidate: selected,
            comments: mountedComments,
            sourceSummary: summary
        )
    }

    // MARK: - Provider Implementations

    private func searchConfiguredDandanOrigins(
        plan: AiDanmuHuntQueryPlan,
        keywords: [String],
        settings: DanmuSettings
    ) async -> [AiDanmuHuntCandidate] {
        let origins = DanmuService.effectiveConfiguredOrigins(from: settings)
        guard !origins.isEmpty else { return [] }

        var results: [AiDanmuHuntCandidate] = []
        let seasonNum = max(1, plan.seasonNumber ?? 1)
        if httpFetcher == nil {
            for keyword in keywords.prefix(2) {
                let matchQuery = String(format: "%@ S%02dE%02d", keyword, seasonNum, plan.episodeIndex)
                if let directMatches = try? await danmuService.matchEpisode(
                    fileName: matchQuery,
                    settings: settings
                ), !directMatches.isEmpty {
                    for (idx, match) in directMatches.enumerated() {
                        let score = max(
                            0.88,
                            scoreCandidate(
                                animeTitle: match.animeTitle,
                                episodeTitle: match.episodeTitle,
                                episodePosition: plan.episodeIndex,
                                plan: plan,
                                sourceKind: .configuredDandan
                            ) - Double(idx) * 0.02
                        )
                        results.append(
                            AiDanmuHuntCandidate(
                                id: "configured|\(match.sourceOrigin)|\(match.episodeId)",
                                sourceKind: .configuredDandan,
                                origin: match.sourceOrigin,
                                episodeId: match.episodeId,
                                cid: "",
                                animeTitle: match.animeTitle,
                                episodeTitle: match.episodeTitle,
                                score: score,
                                estimatedCount: 0
                            )
                        )
                    }
                    break
                }

                if let matches = try? await danmuService.searchEpisodes(
                    title: keyword,
                    episodeIndex: plan.episodeIndex,
                    settings: settings
                ), !matches.isEmpty {
                    for (idx, match) in matches.enumerated() {
                        let score = scoreCandidate(
                            animeTitle: match.animeTitle,
                            episodeTitle: match.episodeTitle,
                            episodePosition: idx + 1,
                            plan: plan,
                            sourceKind: .configuredDandan
                        )
                        results.append(
                            AiDanmuHuntCandidate(
                                id: "configured|\(match.sourceOrigin)|\(match.episodeId)",
                                sourceKind: .configuredDandan,
                                origin: match.sourceOrigin,
                                episodeId: match.episodeId,
                                cid: "",
                                animeTitle: match.animeTitle,
                                episodeTitle: match.episodeTitle,
                                score: score,
                                estimatedCount: 0
                            )
                        )
                    }
                    break
                }
            }

            // Fallback to `danmu_api` FongMi multi-platform search (`/danmaku?name=...&episode=...`)
            if results.isEmpty, let primaryOrigin = origins.first, let kw = keywords.first {
                if let fongmiList = try? await danmuService.fetchFongmiDanmakuCandidates(
                    origin: primaryOrigin,
                    title: kw,
                    episodeIndex: plan.episodeIndex,
                    settings: settings
                ), !fongmiList.isEmpty {
                    for (idx, item) in fongmiList.prefix(6).enumerated() {
                        results.append(
                            AiDanmuHuntCandidate(
                                id: "configured_fongmi|\(item.commentUrl)",
                                sourceKind: .configuredDandan,
                                origin: primaryOrigin,
                                episodeId: "__fongmi_direct__",
                                cid: item.commentUrl,
                                animeTitle: item.platformTag,
                                episodeTitle: item.name,
                                score: max(0.75, 0.94 - Double(idx) * 0.03),
                                estimatedCount: 0
                            )
                        )
                    }
                }
            }
            return results
        }

        for origin in origins {
            for keyword in keywords.prefix(2) {
                // 1. Try `POST /api/v2/match` (`huangxd-/danmu_api` & DandanPlay v2)
                let matchPath = "/api/v2/match"
                let matchFileName = String(format: "%@ S%02dE%02d", keyword, seasonNum, plan.episodeIndex)
                if let matchUrl = URL(string: "\(origin)\(matchPath)"),
                   let matchBody = try? JSONSerialization.data(withJSONObject: [
                       "fileName": matchFileName,
                       "matchMode": "fileNameOnly",
                   ])
                {
                    var mReq = URLRequest(url: matchUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
                    mReq.httpMethod = "POST"
                    mReq.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
                    mReq.setValue("application/json", forHTTPHeaderField: "Accept")
                    mReq.httpBody = matchBody
                    applySignatureIfAuthorized(request: &mReq, origin: origin, apiPath: matchPath, settings: settings)
                    if let (mData, mHttp) = try? await performRequest(mReq),
                       (200...299).contains(mHttp.statusCode),
                       let mObj = (try? JSONSerialization.jsonObject(with: mData)) as? [String: Any],
                       let matches = mObj["matches"] as? [[String: Any]],
                       !matches.isEmpty
                    {
                        for (idx, m) in matches.prefix(6).enumerated() {
                            let epId = Self.cleanText(m["episodeId"])
                            guard !epId.isEmpty else { continue }
                            let animeTitle = Self.cleanText(m["animeTitle"])
                            let epTitle = Self.cleanText(m["episodeTitle"])
                            results.append(
                                AiDanmuHuntCandidate(
                                    id: "configured|\(origin)|\(epId)",
                                    sourceKind: .configuredDandan,
                                    origin: origin,
                                    episodeId: epId,
                                    cid: "",
                                    animeTitle: animeTitle.isEmpty ? keyword : animeTitle,
                                    episodeTitle: epTitle,
                                    score: max(0.85, 0.96 - Double(idx) * 0.02),
                                    estimatedCount: 0
                                )
                            )
                        }
                        if !results.isEmpty { break }
                    }
                }

                // 2. Try `GET /api/v2/search/episodes`
                let apiPath = "/api/v2/search/episodes"
                let encoded = Self.encodeQueryValue(keyword)
                guard let url = URL(string: "\(origin)\(apiPath)?anime=\(encoded)&episode=\(plan.episodeIndex)") else { continue }
                var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
                req.httpMethod = "GET"
                req.setValue("application/json", forHTTPHeaderField: "Accept")
                applySignatureIfAuthorized(request: &req, origin: origin, apiPath: apiPath, settings: settings)
                guard let (data, http) = try? await performRequest(req),
                      (200...299).contains(http.statusCode)
                else { continue }
                let parsed = parseDandanSearchPayload(
                    data: data,
                    origin: origin,
                    sourceKind: .configuredDandan,
                    plan: plan
                )
                if !parsed.isEmpty {
                    results.append(contentsOf: parsed)
                    break
                }
            }

            // 3. Fallback: FongMi `/danmaku?name=...&episode=...`
            if results.isEmpty, let kw = keywords.first {
                let encName = Self.encodeQueryValue(kw)
                if let fmUrl = URL(string: "\(origin)/danmaku?name=\(encName)&episode=\(plan.episodeIndex)") {
                    var fmReq = URLRequest(url: fmUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
                    fmReq.httpMethod = "GET"
                    fmReq.setValue("application/json", forHTTPHeaderField: "Accept")
                    if let (fmData, fmHttp) = try? await performRequest(fmReq),
                       (200...299).contains(fmHttp.statusCode)
                    {
                        let parsedFm = DanmuService.parseFongmiCandidatesPayload(fmData, baseOrigin: origin)
                        for (idx, item) in parsedFm.prefix(6).enumerated() {
                            results.append(
                                AiDanmuHuntCandidate(
                                    id: "configured_fongmi|\(item.commentUrl)",
                                    sourceKind: .configuredDandan,
                                    origin: origin,
                                    episodeId: "__fongmi_direct__",
                                    cid: item.commentUrl,
                                    animeTitle: item.platformTag,
                                    episodeTitle: item.name,
                                    score: max(0.75, 0.94 - Double(idx) * 0.03),
                                    estimatedCount: 0
                                )
                            )
                        }
                    }
                }
            }
        }
        return results
    }

    private func searchPublicDandanPlay(
        plan: AiDanmuHuntQueryPlan,
        keywords: [String]
    ) async -> [AiDanmuHuntCandidate] {
        var results: [AiDanmuHuntCandidate] = []
        for keyword in keywords.prefix(2) {
            let encoded = Self.encodeQueryValue(keyword)
            guard let url = URL(string: "\(Self.publicDandanOrigin)/api/v2/search/episodes?anime=\(encoded)") else {
                continue
            }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
            req.httpMethod = "GET"
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            // Explicitly NEVER attach X-AppId / X-Signature to public fallback endpoint.
            guard let (data, http) = try? await performRequest(req),
                  (200...299).contains(http.statusCode)
            else { continue }
            let parsed = parseDandanSearchPayload(
                data: data,
                origin: Self.publicDandanOrigin,
                sourceKind: .publicDandan,
                plan: plan
            )
            if !parsed.isEmpty {
                results.append(contentsOf: parsed)
                break
            }
        }
        return results
    }

    private func parseDandanSearchPayload(
        data: Data,
        origin: String,
        sourceKind: AiDanmuHuntSourceKind,
        plan: AiDanmuHuntQueryPlan
    ) -> [AiDanmuHuntCandidate] {
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let animes = obj["animes"] as? [[String: Any]]
        else { return [] }

        var out: [AiDanmuHuntCandidate] = []
        for anime in animes.prefix(10) {
            let animeTitle = Self.cleanText(anime["animeTitle"])
            let episodes = (anime["episodes"] as? [[String: Any]]) ?? []
            for (idx, ep) in episodes.enumerated() {
                let epId = Self.cleanText(ep["episodeId"])
                guard !epId.isEmpty else { continue }
                let epTitle = Self.cleanText(ep["episodeTitle"])
                let estCount = Self.parseIntValue(ep["commentCount"] ?? ep["count"]) ?? 0
                let score = scoreCandidate(
                    animeTitle: animeTitle,
                    episodeTitle: epTitle,
                    episodePosition: idx + 1,
                    plan: plan,
                    sourceKind: sourceKind
                )
                out.append(
                    AiDanmuHuntCandidate(
                        id: "\(sourceKind.rawValue)|\(origin)|\(epId)",
                        sourceKind: sourceKind,
                        origin: origin,
                        episodeId: epId,
                        cid: "",
                        animeTitle: animeTitle,
                        episodeTitle: epTitle,
                        score: score,
                        estimatedCount: estCount
                    )
                )
            }
        }
        return out
    }

    private func ensureBilibiliBuvidCookieIfNeeded() async {
        guard httpFetcher == nil else { return }
        Self.buvidLock.lock()
        let existing = Self.cachedBilibiliBuvid3
        Self.buvidLock.unlock()
        guard existing.isEmpty else { return }

        var resolvedBuvid = "\(UUID().uuidString.uppercased())infoc"
        if let spiUrl = URL(string: "\(Self.bilibiliApiOrigin)/x/frontend/finger/spi") {
            var req = URLRequest(url: spiUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 4)
            req.httpMethod = "GET"
            req.setValue(Self.bilibiliDesktopUa, forHTTPHeaderField: "User-Agent")
            req.setValue(Self.bilibiliReferer, forHTTPHeaderField: "Referer")
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            if let (data, resp) = try? await session.marcoData(for: req),
               let http = resp as? HTTPURLResponse,
               (200...299).contains(http.statusCode),
               let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
               let dataMap = obj["data"] as? [String: Any]
            {
                let b3 = Self.cleanText(dataMap["b_3"])
                if !b3.isEmpty {
                    resolvedBuvid = b3
                }
            }
        }
        Self.buvidLock.lock()
        if Self.cachedBilibiliBuvid3.isEmpty {
            Self.cachedBilibiliBuvid3 = resolvedBuvid
        }
        Self.buvidLock.unlock()
    }

    private func prepareBilibiliRequest(_ req: inout URLRequest, acceptJson: Bool) {
        req.setValue(Self.bilibiliDesktopUa, forHTTPHeaderField: "User-Agent")
        req.setValue(Self.bilibiliReferer, forHTTPHeaderField: "Referer")
        if acceptJson {
            req.setValue("application/json", forHTTPHeaderField: "Accept")
        } else {
            req.setValue("text/xml, application/xml, */*", forHTTPHeaderField: "Accept")
        }
        Self.buvidLock.lock()
        let buvid = Self.cachedBilibiliBuvid3
        Self.buvidLock.unlock()
        let effectiveBuvid = buvid.isEmpty ? "MARCO000-0000-4000-8000-000000000000infoc" : buvid
        req.setValue("buvid3=\(effectiveBuvid); b_nut=1700000000", forHTTPHeaderField: "Cookie")
    }

    private func searchBilibiliPgc(
        plan: AiDanmuHuntQueryPlan,
        keywords: [String]
    ) async -> [AiDanmuHuntCandidate] {
        await ensureBilibiliBuvidCookieIfNeeded()
        var results: [AiDanmuHuntCandidate] = []
        var fetchedSeasons = Set<String>()

        for keyword in keywords.prefix(2) {
            let encodedKeyword = Self.encodeQueryValue(keyword)
            for searchType in ["media_bangumi", "media_ft"] {
                guard let url = URL(
                    string: "\(Self.bilibiliApiOrigin)/x/web-interface/search/type?search_type=\(searchType)&keyword=\(encodedKeyword)"
                ) else { continue }
                var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
                req.httpMethod = "GET"
                prepareBilibiliRequest(&req, acceptJson: true)

                guard let (data, http) = try? await performRequest(req),
                      (200...299).contains(http.statusCode),
                      let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                      let dataMap = root["data"] as? [String: Any],
                      let list = dataMap["result"] as? [[String: Any]]
                else { continue }

                for item in list.prefix(4) {
                    let rawItemTitle = Self.cleanText(item["title"])
                    let animeTitle = Self.stripHtmlTags(rawItemTitle)
                    let seasonId = Self.cleanText(item["season_id"])
                    let embeddedEps = (item["eps"] as? [[String: Any]]) ?? []

                    var matchedFromEmbedded = false
                    for (idx, ep) in embeddedEps.enumerated() {
                        let cid = Self.cleanText(ep["cid"])
                        guard !cid.isEmpty else { continue }
                        let epTitle = Self.firstNonEmpty(
                            Self.cleanText(ep["long_title"]),
                            Self.cleanText(ep["title"]),
                            "第 \(idx + 1) 集"
                        )
                        let score = scoreCandidate(
                            animeTitle: animeTitle,
                            episodeTitle: epTitle,
                            episodePosition: idx + 1,
                            plan: plan,
                            sourceKind: .bilibiliPgc
                        )
                        let epNum = Self.extractEpisodeNumber(from: epTitle) ?? (idx + 1)
                        if epNum == plan.episodeIndex {
                            matchedFromEmbedded = true
                        }
                        results.append(
                            AiDanmuHuntCandidate(
                                id: "bilibili_pgc|\(cid)",
                                sourceKind: .bilibiliPgc,
                                origin: Self.bilibiliApiOrigin,
                                episodeId: Self.cleanText(ep["id"]),
                                cid: cid,
                                animeTitle: animeTitle,
                                episodeTitle: epTitle,
                                score: score,
                                estimatedCount: Self.parseIntValue(ep["dm"] ?? item["danmaku"]) ?? 0
                            )
                        )
                    }

                    // Resolve full episode list + CID via `pgc/view/web/season` when embedded `eps` lacks target episode
                    if !seasonId.isEmpty && !matchedFromEmbedded && fetchedSeasons.insert(seasonId).inserted {
                        let seasonCandidates = await fetchBilibiliSeasonEpisodes(
                            seasonId: seasonId,
                            fallbackTitle: animeTitle,
                            plan: plan
                        )
                        results.append(contentsOf: seasonCandidates)
                    }
                }
            }
            if !results.isEmpty { break }
        }

        // Fallback to Bilibili UGC video search (`search_type=video` -> `/x/web-interface/view?bvid=...`)
        // when PGC bangumi/film search yields 0 candidates!
        if results.isEmpty {
            let ugcResults = await searchBilibiliUgcVideos(plan: plan, keywords: keywords)
            results.append(contentsOf: ugcResults)
        }
        return results
    }

    private func searchBilibiliUgcVideos(
        plan: AiDanmuHuntQueryPlan,
        keywords: [String]
    ) async -> [AiDanmuHuntCandidate] {
        var out: [AiDanmuHuntCandidate] = []
        guard let primaryKw = keywords.first else { return [] }
        let searchQuery = plan.episodeIndex > 1 ? "\(primaryKw) 第\(plan.episodeIndex)集" : primaryKw
        let encoded = Self.encodeQueryValue(searchQuery)
        guard let searchUrl = URL(
            string: "\(Self.bilibiliApiOrigin)/x/web-interface/search/type?search_type=video&keyword=\(encoded)"
        ) else { return [] }

        var req = URLRequest(url: searchUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
        req.httpMethod = "GET"
        prepareBilibiliRequest(&req, acceptJson: true)

        guard let (data, http) = try? await performRequest(req),
              (200...299).contains(http.statusCode),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let dataMap = root["data"] as? [String: Any],
              let list = dataMap["result"] as? [[String: Any]]
        else { return [] }

        for item in list.prefix(3) {
            let bvid = Self.cleanText(item["bvid"])
            guard !bvid.isEmpty else { continue }
            let videoTitle = Self.stripHtmlTags(Self.cleanText(item["title"]))
            let dmCount = Self.parseIntValue(item["danmaku"] ?? item["video_review"]) ?? 0

            guard let viewUrl = URL(string: "\(Self.bilibiliApiOrigin)/x/web-interface/view?bvid=\(Self.encodeQueryValue(bvid))") else {
                continue
            }
            var vReq = URLRequest(url: viewUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
            vReq.httpMethod = "GET"
            prepareBilibiliRequest(&vReq, acceptJson: true)
            guard let (vData, vHttp) = try? await performRequest(vReq),
                  (200...299).contains(vHttp.statusCode),
                  let vRoot = (try? JSONSerialization.jsonObject(with: vData)) as? [String: Any],
                  let vMap = vRoot["data"] as? [String: Any]
            else { continue }

            let pages = (vMap["pages"] as? [[String: Any]]) ?? []
            if pages.count > 1 {
                for (idx, page) in pages.enumerated() {
                    let cid = Self.cleanText(page["cid"])
                    guard !cid.isEmpty else { continue }
                    let partTitle = Self.firstNonEmpty(Self.cleanText(page["part"]), "P\(idx + 1)")
                    let score = scoreCandidate(
                        animeTitle: videoTitle,
                        episodeTitle: partTitle,
                        episodePosition: idx + 1,
                        plan: plan,
                        sourceKind: .bilibiliPgc
                    )
                    out.append(
                        AiDanmuHuntCandidate(
                            id: "bilibili_pgc|\(cid)",
                            sourceKind: .bilibiliPgc,
                            origin: Self.bilibiliApiOrigin,
                            episodeId: bvid,
                            cid: cid,
                            animeTitle: videoTitle,
                            episodeTitle: partTitle,
                            score: score,
                            estimatedCount: dmCount / max(1, pages.count)
                        )
                    )
                }
            } else {
                let cid = Self.firstNonEmpty(Self.cleanText(vMap["cid"]), Self.cleanText(pages.first?["cid"]))
                guard !cid.isEmpty else { continue }
                let score = scoreCandidate(
                    animeTitle: videoTitle,
                    episodeTitle: videoTitle,
                    episodePosition: plan.episodeIndex,
                    plan: plan,
                    sourceKind: .bilibiliPgc
                )
                out.append(
                    AiDanmuHuntCandidate(
                        id: "bilibili_pgc|\(cid)",
                        sourceKind: .bilibiliPgc,
                        origin: Self.bilibiliApiOrigin,
                        episodeId: bvid,
                        cid: cid,
                        animeTitle: videoTitle,
                        episodeTitle: "正片",
                        score: score,
                        estimatedCount: dmCount
                    )
                )
            }
        }
        return out
    }

    private func fetchBilibiliSeasonEpisodes(
        seasonId: String,
        fallbackTitle: String,
        plan: AiDanmuHuntQueryPlan
    ) async -> [AiDanmuHuntCandidate] {
        let encodedId = Self.encodeQueryValue(seasonId)
        guard let url = URL(string: "\(Self.bilibiliApiOrigin)/pgc/view/web/season?season_id=\(encodedId)") else {
            return []
        }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
        req.httpMethod = "GET"
        prepareBilibiliRequest(&req, acceptJson: true)

        guard let (data, http) = try? await performRequest(req),
              (200...299).contains(http.statusCode),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let result = root["result"] as? [String: Any],
              let episodes = result["episodes"] as? [[String: Any]]
        else { return [] }

        let seasonTitle = Self.firstNonEmpty(Self.cleanText(result["title"]), fallbackTitle)
        let statMap = result["stat"] as? [String: Any]
        let totalDanmakus = Self.parseIntValue(statMap?["danmakus"]) ?? 0
        let avgDanmaku = episodes.isEmpty ? 0 : (totalDanmakus / max(1, episodes.count))

        var out: [AiDanmuHuntCandidate] = []
        for (idx, ep) in episodes.enumerated() {
            let cid = Self.cleanText(ep["cid"])
            guard !cid.isEmpty else { continue }
            let epId = Self.cleanText(ep["id"])
            let shortTitle = Self.cleanText(ep["title"])
            let longTitle = Self.cleanText(ep["long_title"])
            let combinedTitle: String
            if !shortTitle.isEmpty && !longTitle.isEmpty && shortTitle != longTitle {
                combinedTitle = "\(shortTitle) \(longTitle)"
            } else {
                combinedTitle = Self.firstNonEmpty(longTitle, shortTitle, "第 \(idx + 1) 集")
            }
            let score = scoreCandidate(
                animeTitle: seasonTitle,
                episodeTitle: combinedTitle,
                episodePosition: idx + 1,
                plan: plan,
                sourceKind: .bilibiliPgc
            )
            out.append(
                AiDanmuHuntCandidate(
                    id: "bilibili_pgc|\(cid)",
                    sourceKind: .bilibiliPgc,
                    origin: Self.bilibiliApiOrigin,
                    episodeId: epId,
                    cid: cid,
                    animeTitle: seasonTitle,
                    episodeTitle: combinedTitle,
                    score: score,
                    estimatedCount: avgDanmaku
                )
            )
        }
        return out
    }

    // MARK: - Security, Scoring & Parsing Helpers

    private func enforceAccessGates(isPrivateSpace: Bool) throws {
        guard !isPrivateSpace else {
            throw MarcoError.unsupported("隐私空间安全熔断：已禁止外部 AI 智能弹幕检索")
        }
        guard aiService.isLabUnlocked() else {
            throw MarcoError.unsupported("需先通过 Ed25519 实验室通行证验证")
        }
    }

    private func performRequest(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        if let fetcher = httpFetcher {
            return try await fetcher(request)
        }
        let (data, response) = try await session.marcoData(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw MarcoError.networkFailure("弹幕接口未返回有效的 HTTP 响应")
        }
        return (data, http)
    }

    private func applySignatureIfAuthorized(
        request: inout URLRequest,
        origin: String,
        apiPath: String,
        settings: DanmuSettings
    ) {
        guard DanmuService.shouldSendCredentials(toOrigin: origin, settings: settings) else { return }
        let ts = Int64(Date().timeIntervalSince1970)
        let signatureInput = "\(settings.appId)\(ts)\(apiPath)\(settings.appSecret)"
        let digest = Data(SHA256.hash(data: Data(signatureInput.utf8))).base64EncodedString()
        request.setValue(settings.appId, forHTTPHeaderField: "X-AppId")
        request.setValue("\(ts)", forHTTPHeaderField: "X-Timestamp")
        request.setValue(digest, forHTTPHeaderField: "X-Signature")
    }

    private static func applyBlockFilter(_ comments: [DanmuComment], settings: DanmuSettings) -> [DanmuComment] {
        let filter = DanmuBlockFilter(rules: settings.blockRules)
        guard !filter.isEmpty else { return comments }
        return comments.filter { !filter.shouldBlock($0.text) }
    }

    private func parseSeasonAndEpisode(
        rawTitle: String,
        episodeName: String,
        fallbackEpisodeIndex: Int
    ) -> (season: Int?, episode: Int) {
        let badges = EpisodeScraperService.parseEpisodeBadges(name: episodeName)
        var detectedSeason = badges.seasonNumber
        var detectedEpisode = badges.episodeNumber

        for sample in [episodeName, rawTitle] where !sample.isEmpty {
            let range = NSRange(sample.startIndex..., in: sample)
            if let match = Self.sxeRegex.firstMatch(in: sample, range: range),
               let sr = Range(match.range(at: 1), in: sample),
               let er = Range(match.range(at: 2), in: sample)
            {
                if detectedSeason == nil { detectedSeason = Int(sample[sr]) }
                if detectedEpisode == nil { detectedEpisode = Int(sample[er]) }
            }
            if detectedSeason == nil, let seasonNum = Self.extractSeasonNumber(from: sample) {
                detectedSeason = seasonNum
            }
            if detectedEpisode == nil, let epNum = Self.extractEpisodeNumber(from: sample) {
                detectedEpisode = epNum
            }
        }

        let finalEpisode: Int
        if fallbackEpisodeIndex > 1 {
            finalEpisode = fallbackEpisodeIndex
        } else if let parsedEp = detectedEpisode, parsedEp >= 1 {
            finalEpisode = parsedEp
        } else {
            finalEpisode = max(1, fallbackEpisodeIndex)
        }
        return (detectedSeason, finalEpisode)
    }

    private func buildSearchKeywords(
        canonicalTitle: String,
        coreTitle: String,
        aliases: [String],
        seasonNumber: Int?
    ) -> [String] {
        var out: [String] = []
        var seen = Set<String>()
        func add(_ raw: String) {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            let key = CanonicalTitleCleaner.normalizeIdentityKey(trimmed)
            if !key.isEmpty && seen.insert(key).inserted {
                out.append(trimmed)
            }
        }

        add(canonicalTitle)
        if let season = seasonNumber, season > 1, !canonicalTitle.contains("\(season)") {
            add("\(canonicalTitle) 第\(season)季")
        }
        add(coreTitle)
        for alias in aliases {
            add(alias)
        }
        return Array(out.prefix(6))
    }

    private func scoreCandidate(
        animeTitle: String,
        episodeTitle: String,
        episodePosition: Int,
        plan: AiDanmuHuntQueryPlan,
        sourceKind: AiDanmuHuntSourceKind
    ) -> Double {
        let targetKeys = ([plan.canonicalTitle] + plan.aliases)
            .map { CanonicalTitleCleaner.normalizeIdentityKey($0) }
            .filter { !$0.isEmpty }
        let candidateKey = CanonicalTitleCleaner.normalizeIdentityKey(animeTitle)

        var bestTitleSim = 0.0
        for target in targetKeys {
            let sim = Self.identitySimilarity(target, candidateKey)
            if sim > bestTitleSim { bestTitleSim = sim }
        }
        var score = bestTitleSim * 0.55

        if let expectedSeason = plan.seasonNumber {
            let candSeason = Self.extractSeasonNumber(from: animeTitle)
            if candSeason == expectedSeason {
                score += 0.10
            } else if let candSeason = candSeason, candSeason != expectedSeason {
                score -= 0.10
            } else if expectedSeason == 1 {
                score += 0.05
            }
        }

        let explicitEp = Self.extractEpisodeNumber(from: episodeTitle)
        if let epNum = explicitEp {
            if epNum == plan.episodeIndex {
                score += 0.35
            } else if abs(epNum - plan.episodeIndex) == 1 {
                score += 0.08
            }
        } else if episodePosition == plan.episodeIndex {
            score += 0.30
        }

        if sourceKind == .configuredDandan {
            score += 0.03
        }
        return min(max(score, 0.0), 1.0)
    }

    private static func identitySimilarity(_ a: String, _ b: String) -> Double {
        guard !a.isEmpty, !b.isEmpty else { return 0.0 }
        if a == b { return 1.0 }
        if a.contains(b) || b.contains(a) {
            let ratio = Double(min(a.count, b.count)) / Double(max(a.count, b.count))
            return 0.65 + (0.30 * ratio)
        }
        let setA = Set(a)
        let setB = Set(b)
        let intersection = setA.intersection(setB).count
        guard intersection > 0 else { return 0.0 }
        return (2.0 * Double(intersection)) / Double(setA.count + setB.count)
    }

    private static func extractSeasonNumber(from text: String) -> Int? {
        guard !text.isEmpty else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        guard let match = seasonRegex.firstMatch(in: text, range: range) else { return nil }
        if match.range(at: 1).location != NSNotFound, let r = Range(match.range(at: 1), in: text) {
            return parseChineseOrArabicNumber(String(text[r]))
        }
        if match.range(at: 2).location != NSNotFound, let r = Range(match.range(at: 2), in: text) {
            return Int(text[r])
        }
        return nil
    }

    private static func extractEpisodeNumber(from text: String) -> Int? {
        guard !text.isEmpty else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        if let match = sxeRegex.firstMatch(in: text, range: range),
           let r = Range(match.range(at: 2), in: text)
        {
            return Int(text[r])
        }
        if let match = zhEpisodeRegex.firstMatch(in: text, range: range),
           let r = Range(match.range(at: 1), in: text)
        {
            return Int(text[r])
        }
        if let match = epTokenRegex.firstMatch(in: text, range: range),
           let r = Range(match.range(at: 1), in: text)
        {
            return Int(text[r])
        }
        if let match = standaloneNumberRegex.firstMatch(in: text, range: range),
           let r = Range(match.range(at: 1), in: text)
        {
            return Int(text[r])
        }
        return nil
    }

    private static func parseChineseOrArabicNumber(_ raw: String) -> Int? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if let direct = Int(trimmed) { return direct }
        let digitMap: [Character: Int] = [
            "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "兩": 2, "三": 3,
            "四": 4, "五": 5, "六": 6, "七": 7, "八": 8, "九": 9,
        ]
        var total = 0
        var current = 0
        var sawAny = false
        for ch in trimmed {
            if let v = digitMap[ch] {
                current = v
                sawAny = true
            } else if ch == "十" {
                total += (current == 0 ? 1 : current) * 10
                current = 0
                sawAny = true
            } else if ch == "百" {
                total += (current == 0 ? 1 : current) * 100
                current = 0
                sawAny = true
            }
        }
        total += current
        return (sawAny && total > 0) ? total : nil
    }

    private static func stripHtmlTags(_ text: String) -> String {
        let range = NSRange(text.startIndex..., in: text)
        return htmlTagRegex
            .stringByReplacingMatches(in: text, range: range, withTemplate: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func encodeQueryValue(_ value: String) -> String {
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&+=?#/")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    private static func encodePathSegment(_ value: String) -> String {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/?#&+")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    private static func cleanText(_ any: Any?) -> String {
        guard let any = any, !(any is NSNull) else { return "" }
        if let s = any as? String { return s.trimmingCharacters(in: .whitespacesAndNewlines) }
        if let n = any as? NSNumber { return n.stringValue }
        return ""
    }

    private static func parseIntValue(_ any: Any?) -> Int? {
        guard let any = any, !(any is NSNull) else { return nil }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String { return Int(s.trimmingCharacters(in: .whitespacesAndNewlines)) }
        return nil
    }

    private static func firstNonEmpty(_ values: String...) -> String {
        for v in values {
            let trimmed = v.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty { return trimmed }
        }
        return ""
    }
}
