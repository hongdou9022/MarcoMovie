// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CoreFoundation
import Foundation

// MARK: - Smart Subtitle Hunter Models

public struct AiSubtitleHuntQuery: Codable, Equatable, Hashable, Sendable {
    public let canonicalTitle: String
    public let originalTitle: String
    public let year: String
    public let seasonNumber: Int?
    public let episodeIndex: Int?
    public let keywords: [String]

    public init(
        canonicalTitle: String,
        originalTitle: String = "",
        year: String = "",
        seasonNumber: Int? = nil,
        episodeIndex: Int? = nil,
        keywords: [String] = []
    ) {
        self.canonicalTitle = canonicalTitle
        self.originalTitle = originalTitle
        self.year = year
        self.seasonNumber = seasonNumber
        self.episodeIndex = episodeIndex
        self.keywords = keywords
    }
}

public struct AiSubtitleRemoteCandidate: Codable, Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let provider: String
    public let title: String
    public let language: String
    public let format: String
    public let downloadUrl: String
    public let headers: [String: String]
    public let score: Double

    public init(
        id: String,
        provider: String,
        title: String,
        language: String = "",
        format: String = "",
        downloadUrl: String,
        headers: [String: String] = [:],
        score: Double = 0.5
    ) {
        self.id = id
        self.provider = provider
        self.title = title
        self.language = language
        self.format = format
        self.downloadUrl = downloadUrl
        self.headers = headers
        self.score = score
    }
}

public struct AiSubtitleUnpackedDocument: Equatable, Sendable {
    public let fileName: String
    public let format: String
    public let rawText: String
    public let detectedEncoding: String
    public let cues: [SubtitleCueItem]
    public let wasArchiveUnpacked: Bool

    public init(
        fileName: String,
        format: String,
        rawText: String,
        detectedEncoding: String,
        cues: [SubtitleCueItem],
        wasArchiveUnpacked: Bool
    ) {
        self.fileName = fileName
        self.format = format
        self.rawText = rawText
        self.detectedEncoding = detectedEncoding
        self.cues = cues
        self.wasArchiveUnpacked = wasArchiveUnpacked
    }
}

public struct AiSubtitleHuntResult: Equatable, Sendable {
    public let query: AiSubtitleHuntQuery
    public let candidates: [AiSubtitleRemoteCandidate]
    public let selectedCandidate: AiSubtitleRemoteCandidate?
    public let track: ExternalSubtitleTrack
    public let localUtf8FileUrl: URL
    public let cues: [SubtitleCueItem]
    public let detectedEncoding: String
    public let wasArchiveUnpacked: Bool
    public let wasAiRefined: Bool
    public let sourceSummary: String

    public init(
        query: AiSubtitleHuntQuery,
        candidates: [AiSubtitleRemoteCandidate],
        selectedCandidate: AiSubtitleRemoteCandidate?,
        track: ExternalSubtitleTrack,
        localUtf8FileUrl: URL,
        cues: [SubtitleCueItem],
        detectedEncoding: String,
        wasArchiveUnpacked: Bool,
        wasAiRefined: Bool,
        sourceSummary: String
    ) {
        self.query = query
        self.candidates = candidates
        self.selectedCandidate = selectedCandidate
        self.track = track
        self.localUtf8FileUrl = localUtf8FileUrl
        self.cues = cues
        self.detectedEncoding = detectedEncoding
        self.wasArchiveUnpacked = wasArchiveUnpacked
        self.wasAiRefined = wasAiRefined
        self.sourceSummary = sourceSummary
    }
}

// MARK: - AI Smart Subtitle Hunter Service

/// End-to-end AI subtitle discovery, ZIP/GZIP archive unpacking, multi-charset UTF-8 transcoding,
/// optional AI bilingual refinement, and sandbox `ExternalSubtitleTrack` materialization service.
/// Strictly enforces Privacy Space fuse and offline Ed25519 AI Lab passcode verification on all methods.
public final class AiSmartSubtitleHunterService: @unchecked Sendable {
    public typealias HttpFetcher = @Sendable (URLRequest) async throws -> (Data, HTTPURLResponse)
    public typealias CustomSearchProvider = @Sendable (AiSubtitleHuntQuery) async throws -> [AiSubtitleRemoteCandidate]

    public static let maxSubtitleDownloadBytes: Int = 24 * 1024 * 1024

    private static let assrtSearchEndpoint = "https://api.assrt.net/v1/sub/search"
    private static let assrtDetailEndpoint = "https://api.assrt.net/v1/sub/detail"
    private static let openSubtitlesSearchEndpoint = "https://api.opensubtitles.com/api/v1/subtitles"
    private static let openSubtitlesDownloadEndpoint = "https://api.opensubtitles.com/api/v1/download"

    private static let supportedSubtitleExtensions: Set<String> = ["ass", "ssa", "srt", "vtt"]

    private static let sxeRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9])S0?(\d{1,2})\s*[.\-_ ]*E(?:P)?0?(\d{1,4})(?![A-Za-z0-9])"#,
        options: [.caseInsensitive]
    )
    private static let zhEpRegex = try! NSRegularExpression(
        pattern: #"第\s*0?(\d{1,4})\s*[集话話回期]"#,
        options: []
    )
    private static let epTokenRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9])E(?:P)?\s*0?(\d{1,4})(?![A-Za-z0-9])"#,
        options: [.caseInsensitive]
    )
    private static let bracketNumberRegex = try! NSRegularExpression(
        pattern: #"(?:^|[\s._\-\[\(【（])0?(\d{1,3})(?=$|[\s._\-\]\)】）])"#,
        options: []
    )

    private let aiService: AiService
    private let refinementService: AiSubtitleRefinementService
    private let session: URLSession
    private let httpFetcher: HttpFetcher?
    private let customSearchProvider: CustomSearchProvider?
    private let outputDirectory: URL?

    public init(
        aiService: AiService,
        refinementService: AiSubtitleRefinementService? = nil,
        session: URLSession? = nil,
        httpFetcher: HttpFetcher? = nil,
        customSearchProvider: CustomSearchProvider? = nil,
        outputDirectory: URL? = nil
    ) {
        self.aiService = aiService
        self.refinementService = refinementService ?? AiSubtitleRefinementService(aiService: aiService)
        self.httpFetcher = httpFetcher
        self.customSearchProvider = customSearchProvider
        self.outputDirectory = outputDirectory
        if let session = session {
            self.session = session
        } else {
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 12
            cfg.timeoutIntervalForResource = 30
            cfg.httpShouldSetCookies = false
            self.session = URLSession(configuration: cfg)
        }
    }

    // MARK: - Stage 1: Query Construction

    public func buildQuery(
        rawTitle: String,
        year: String = "",
        seasonNumber: Int? = nil,
        episodeIndex: Int? = nil,
        episodeName: String = "",
        isPrivateSpace: Bool = false
    ) async throws -> AiSubtitleHuntQuery {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        let trimmed = rawTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        let parsed = CanonicalTitleCleaner.parse(trimmed, year: year.isEmpty ? nil : year)
        let canonical = parsed.cleanedTitle.isEmpty ? trimmed : parsed.cleanedTitle
        let resolvedYear = !year.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? year.trimmingCharacters(in: .whitespacesAndNewlines)
            : (parsed.extractedYear ?? "")

        let badges = EpisodeScraperService.parseEpisodeBadges(name: episodeName)
        let resolvedSeason = seasonNumber ?? badges.seasonNumber ?? Self.extractSeasonNumber(from: trimmed)
        let resolvedEpisode = episodeIndex ?? badges.episodeNumber ?? Self.extractEpisodeNumber(from: episodeName)

        var originalTitle = ""
        var extraKeywords: [String] = []

        if aiService.storage.aiConfig().enabled && aiService.hasUsableCredentials() && !canonical.isEmpty {
            do {
                let sys = """
                你是影视字幕检索词规划助手。根据中文或混合片名，提供标准译名、原版外文片名与最适合字幕站搜索的关键词。
                仅输出合法 JSON：{"canonicalTitle":"标准片名","originalTitle":"Original Title","keywords":["关键词1","关键词2"]}。严禁输出任何网址。
                """
                let user = "片名：\(trimmed)\n年份：\(resolvedYear.isEmpty ? "未知" : resolvedYear)\n分集：\(episodeName.isEmpty ? "无" : episodeName)"
                let res = try await aiService.complete(
                    systemPrompt: sys,
                    userPrompt: user,
                    preferFastModel: true,
                    isPrivateSpace: isPrivateSpace
                )
                if let slice = AiService.extractJsonObjectSlice(res.text),
                   !AiService.containsForbiddenUrl(slice),
                   let map = (try? JSONSerialization.jsonObject(with: Data(slice.utf8))) as? [String: Any]
                {
                    let orig = Self.cleanText(map["originalTitle"])
                    if !orig.isEmpty && !AiService.containsForbiddenUrl(orig) {
                        originalTitle = orig
                    }
                    if let kws = map["keywords"] as? [Any] {
                        for item in kws {
                            let kw = Self.cleanText(item)
                            if !kw.isEmpty && !AiService.containsForbiddenUrl(kw) {
                                extraKeywords.append(kw)
                            }
                        }
                    }
                }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                // Fall back cleanly to deterministic query keywords
            }
        }

        var keywords: [String] = []
        var seen = Set<String>()
        func addKeyword(_ kw: String) {
            let clean = kw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !clean.isEmpty else { return }
            let key = clean.lowercased()
            if seen.insert(key).inserted {
                keywords.append(clean)
            }
        }

        if let s = resolvedSeason, let e = resolvedEpisode, s > 0, e > 0 {
            let sxe = String(format: "S%02dE%02d", s, e)
            addKeyword("\(canonical) \(sxe)")
            if !originalTitle.isEmpty {
                addKeyword("\(originalTitle) \(sxe)")
            }
        } else if let e = resolvedEpisode, e > 0 {
            addKeyword("\(canonical) E\(String(format: "%02d", e))")
        }
        addKeyword(canonical)
        if !originalTitle.isEmpty {
            addKeyword(originalTitle)
        }
        if !parsed.coreTitle.isEmpty {
            addKeyword(parsed.coreTitle)
        }
        for kw in extraKeywords {
            addKeyword(kw)
        }

        return AiSubtitleHuntQuery(
            canonicalTitle: canonical,
            originalTitle: originalTitle,
            year: resolvedYear,
            seasonNumber: resolvedSeason,
            episodeIndex: resolvedEpisode,
            keywords: Array(keywords.prefix(6))
        )
    }

    // MARK: - Stage 2: Concurrent Public Subtitle Discovery

    public func searchSubtitles(
        query: AiSubtitleHuntQuery,
        assrtToken: String = "",
        openSubtitlesApiKey: String = "",
        customApiUrl: String = "",
        customApiKey: String = "",
        isPrivateSpace: Bool = false
    ) async throws -> [AiSubtitleRemoteCandidate] {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        let searchTerms = query.keywords.isEmpty
            ? [query.canonicalTitle].filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            : query.keywords
        guard !searchTerms.isEmpty else { return [] }

        let customProvider = self.customSearchProvider
        let cleanCustomUrl = customApiUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanCustomKey = customApiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let allowLiveZeroKeyFallback = (self.httpFetcher == nil)

        let collected: [AiSubtitleRemoteCandidate] = await withTaskGroup(of: [AiSubtitleRemoteCandidate].self) { group in
            // 1. ASSRT (`api.assrt.net`)
            group.addTask { [self] in
                await self.searchAssrt(query: query, terms: searchTerms, token: assrtToken)
            }

            // 2. OpenSubtitles (`api.opensubtitles.com`)
            group.addTask { [self] in
                await self.searchOpenSubtitles(query: query, terms: searchTerms, apiKey: openSubtitlesApiKey)
            }

            // 3. User-configured custom subtitle search API (`OnlineSubtitleSearchService`)
            if !cleanCustomUrl.isEmpty {
                group.addTask {
                    await Self.searchConfiguredCustomEndpoint(
                        query: query,
                        customApiUrl: cleanCustomUrl,
                        customApiKey: cleanCustomKey
                    )
                }
            }

            // 4. Zero-Key Public Bilibili CC Subtitle Discovery (`api.bilibili.com` + `hdslb.com`)
            if allowLiveZeroKeyFallback {
                group.addTask { [self] in
                    await self.searchBilibiliPublicCcSubtitles(query: query, terms: searchTerms)
                }
            }

            // 5. Optional injected custom search provider
            if let provider = customProvider {
                group.addTask {
                    (try? await provider(query)) ?? []
                }
            }

            var merged: [AiSubtitleRemoteCandidate] = []
            for await batch in group {
                merged.append(contentsOf: batch)
            }
            return merged
        }

        // Deduplicate by normalized download URL & re-score consistently
        var bestByUrl: [String: AiSubtitleRemoteCandidate] = [:]
        for item in collected {
            let cleanUrl = item.downloadUrl.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let parsed = URL(string: cleanUrl),
                  let scheme = parsed.scheme?.lowercased(),
                  scheme == "http" || scheme == "https" || scheme == "file" || scheme == "opensubtitles-file"
            else { continue }
            let adjustedScore = max(
                item.score,
                scoreRemoteCandidate(
                    title: item.title,
                    language: item.language,
                    format: item.format,
                    query: query
                )
            )
            let scored = AiSubtitleRemoteCandidate(
                id: item.id,
                provider: item.provider,
                title: item.title,
                language: item.language,
                format: item.format,
                downloadUrl: cleanUrl,
                headers: item.headers,
                score: min(max(adjustedScore, 0.0), 1.0)
            )
            let dedupKey = cleanUrl.lowercased()
            if let existing = bestByUrl[dedupKey] {
                if scored.score > existing.score {
                    bestByUrl[dedupKey] = scored
                }
            } else {
                bestByUrl[dedupKey] = scored
            }
        }

        return bestByUrl.values.sorted { lhs, rhs in
            if abs(lhs.score - rhs.score) > 0.0001 {
                return lhs.score > rhs.score
            }
            return lhs.id < rhs.id
        }
    }

    // MARK: - Stage 3: Archive Unpacking & Multi-Charset Decoding

    /// Unpacks `.zip` / `.gz` subtitle payloads (selecting the best subtitle entry by format,
    /// Chinese/bilingual language hints, and target `episodeIndex`), auto-detects legacy charsets
    /// (UTF-8 / UTF-16LE / UTF-16BE / GB18030 / Big5 / Shift-JIS / EUC-KR / ISO-8859-1) as well as
    /// Bilibili CC JSON (`{"body":[{"from":...,"to":...,"content":"..."}]}`), transcodes to UTF-8,
    /// and parses structured `SubtitleCueItem` records.
    public func unpackAndDecodeSubtitlePayload(
        data: Data,
        fileNameHint: String = "",
        episodeIndex: Int? = nil,
        isPrivateSpace: Bool = false
    ) throws -> AiSubtitleUnpackedDocument {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        guard !data.isEmpty else {
            throw MarcoError.invalidFormat("字幕文件内容为空")
        }

        var workingData = data
        var resolvedFileName = fileNameHint.trimmingCharacters(in: .whitespacesAndNewlines)
        var wasArchiveUnpacked = false

        if MarcoZipArchiveReader.isZipData(data) {
            let entries = try MarcoZipArchiveReader.extractAll(from: data)
            let picked = try selectBestSubtitleEntry(from: entries, episodeIndex: episodeIndex)
            workingData = picked.data
            resolvedFileName = picked.name
            wasArchiveUnpacked = true
        }

        // Support standalone `.gz` or nested `.gz` subtitle inside a ZIP
        if Self.isGzipData(workingData) {
            let inflated = ConfigDecoder.gunzipIfNeeded(workingData)
            if inflated != workingData {
                workingData = inflated
                wasArchiveUnpacked = true
                if resolvedFileName.lowercased().hasSuffix(".gz") {
                    resolvedFileName = String(resolvedFileName.dropLast(3))
                }
            }
        }

        guard !workingData.isEmpty else {
            throw MarcoError.invalidFormat("解压后的字幕内容为空")
        }

        // Auto-convert Bilibili / JSON CC subtitle `{ "body": [{ "from": 1.2, "to": 3.4, "content": "..." }] }`
        if let biliSrt = Self.convertBilibiliJsonSubtitleToSrtIfApplicable(workingData) {
            let cues = SubtitleDocumentCodec.parse(biliSrt)
            if !cues.isEmpty {
                let cleanStem = resolvedFileName.isEmpty ? "bilibili_cc.srt" : "\(Self.sanitizeFileStem(resolvedFileName)).srt"
                return AiSubtitleUnpackedDocument(
                    fileName: cleanStem,
                    format: "srt",
                    rawText: biliSrt,
                    detectedEncoding: "UTF-8 (JSON-CC)",
                    cues: cues,
                    wasArchiveUnpacked: wasArchiveUnpacked
                )
            }
        }

        let detectedEncoding = Self.detectEncodingLabel(workingData)
        let decodedText = SubtitleDocumentCodec.decodeSubtitleData(workingData)
        let cues = SubtitleDocumentCodec.parse(decodedText)
        guard !cues.isEmpty else {
            throw MarcoError.invalidFormat("未能从字幕文件中解析出有效时间轴条目")
        }

        let format = Self.inferSubtitleFormat(fileName: resolvedFileName, text: decodedText)
        if resolvedFileName.isEmpty {
            resolvedFileName = "subtitle.\(format)"
        }

        return AiSubtitleUnpackedDocument(
            fileName: resolvedFileName,
            format: format,
            rawText: decodedText,
            detectedEncoding: detectedEncoding,
            cues: cues,
            wasArchiveUnpacked: wasArchiveUnpacked
        )
    }

    public static func convertBilibiliJsonSubtitleToSrtIfApplicable(_ data: Data) -> String? {
        guard let firstNonWs = data.first(where: { $0 != 0x20 && $0 != 0x09 && $0 != 0x0A && $0 != 0x0D }),
              firstNonWs == 0x7B, // '{'
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let body = obj["body"] as? [[String: Any]],
              !body.isEmpty
        else { return nil }

        func formatSrtTime(_ seconds: Double) -> String {
            let totalMs = max(0, Int((seconds * 1000.0).rounded()))
            let h = totalMs / 3_600_000
            let m = (totalMs % 3_600_000) / 60_000
            let s = (totalMs % 60_000) / 1000
            let ms = totalMs % 1000
            return String(format: "%02d:%02d:%02d,%03d", h, m, s, ms)
        }

        var lines: [String] = []
        var idx = 1
        for item in body {
            let content = cleanText(item["content"])
            guard !content.isEmpty else { continue }
            let fromSec = (item["from"] as? NSNumber)?.doubleValue
                ?? Double(cleanText(item["from"]))
                ?? 0
            let toSec = (item["to"] as? NSNumber)?.doubleValue
                ?? Double(cleanText(item["to"]))
                ?? (fromSec + 2.0)
            guard toSec >= fromSec else { continue }
            lines.append("\(idx)\n\(formatSrtTime(fromSec)) --> \(formatSrtTime(max(fromSec + 0.2, toSec)))\n\(content)\n")
            idx += 1
        }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }

    // MARK: - Stage 4: End-to-End Hunt, Decode, Refine & Materialize

    public func huntAndRefineSubtitle(
        rawTitle: String,
        year: String = "",
        seasonNumber: Int? = nil,
        episodeIndex: Int? = nil,
        episodeName: String = "",
        videoDurationMs: Int64 = 0,
        enableBilingualRefinement: Bool = true,
        displayStyle: AiSubtitleDisplayStyle = .bilingualZhTop,
        refinementMode: AiSubtitleRefinementMode = .overwriteIncomplete,
        assrtToken: String = "",
        openSubtitlesApiKey: String = "",
        customApiUrl: String = "",
        customApiKey: String = "",
        isPrivateSpace: Bool = false
    ) async throws -> AiSubtitleHuntResult {
        try enforceAccessGates(isPrivateSpace: isPrivateSpace)

        let query = try await buildQuery(
            rawTitle: rawTitle,
            year: year,
            seasonNumber: seasonNumber,
            episodeIndex: episodeIndex,
            episodeName: episodeName,
            isPrivateSpace: isPrivateSpace
        )
        let candidates = try await searchSubtitles(
            query: query,
            assrtToken: assrtToken,
            openSubtitlesApiKey: openSubtitlesApiKey,
            customApiUrl: customApiUrl,
            customApiKey: customApiKey,
            isPrivateSpace: isPrivateSpace
        )
        guard !candidates.isEmpty else {
            throw MarcoError.networkFailure("未检索到《\(query.canonicalTitle)》的匹配在线字幕")
        }

        var selectedCandidate: AiSubtitleRemoteCandidate?
        var unpackedDoc: AiSubtitleUnpackedDocument?
        var lastError: Error?

        for candidate in candidates.prefix(4) {
            try Task.checkCancellation()
            do {
                let rawBytes = try await downloadCandidateBytes(candidate)
                let unpacked = try unpackAndDecodeSubtitlePayload(
                    data: rawBytes,
                    fileNameHint: candidate.title,
                    episodeIndex: query.episodeIndex,
                    isPrivateSpace: isPrivateSpace
                )
                selectedCandidate = candidate
                unpackedDoc = unpacked
                break
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = error
            }
        }

        guard let picked = selectedCandidate, let unpacked = unpackedDoc else {
            if let err = lastError {
                throw err
            }
            throw MarcoError.networkFailure("在线字幕下载或解包失败")
        }

        let completeness = AiSubtitleRefinementService.analyzeCompleteness(
            cues: unpacked.cues,
            videoDurationMs: videoDurationMs
        )

        var finalCues = unpacked.cues
        var outputFormat = unpacked.format == "vtt" ? "vtt" : "srt"
        var finalSerializedText = outputFormat == "vtt"
            ? SubtitleDocumentCodec.serializeWebVtt(finalCues, style: displayStyle)
            : SubtitleDocumentCodec.serializeSrt(finalCues, style: displayStyle)
        var wasAiRefined = false

        let shouldAttemptAiRefinement = enableBilingualRefinement
            && refinementMode != .off
            && aiService.storage.aiConfig().enabled
            && aiService.hasUsableCredentials()

        if shouldAttemptAiRefinement {
            let effectiveMode: AiSubtitleRefinementMode = {
                if refinementMode == .overwriteIncomplete && !completeness.isIncomplete {
                    return .overwriteIncomplete
                }
                return refinementMode
            }()
            do {
                let normalizedSrtInput = SubtitleDocumentCodec.serializeSrt(unpacked.cues, style: .chineseOnly)
                let refined = try await refinementService.refineSubtitleDocument(
                    rawSubtitle: normalizedSrtInput,
                    workTitle: query.canonicalTitle,
                    episodeName: episodeName,
                    mode: effectiveMode,
                    style: displayStyle,
                    videoDurationMs: videoDurationMs,
                    isPrivateSpace: isPrivateSpace
                )
                if !refined.cues.isEmpty {
                    finalCues = refined.cues
                    outputFormat = "srt"
                    finalSerializedText = refined.srtText
                    wasAiRefined = refined.refinedCount > 0
                }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                // Gracefully fall back to clean decoded UTF-8 cues if AI refinement fails
            }
        }

        let localFileUrl = try writeUtf8SubtitleFile(
            content: finalSerializedText,
            baseName: query.canonicalTitle,
            episodeIndex: query.episodeIndex,
            fileExtension: outputFormat
        )

        let trackTitle: String = {
            let base = picked.title.isEmpty ? unpacked.fileName : picked.title
            if wasAiRefined {
                return "AI 双语精译 · \(base)"
            }
            return "AI 智能字幕 · \(base)"
        }()
        let trackLanguage = wasAiRefined
            ? "zh-CN"
            : (picked.language.isEmpty ? "zh" : picked.language)

        let track = ExternalSubtitleTrack(
            title: trackTitle,
            language: trackLanguage,
            format: outputFormat,
            url: localFileUrl.absoluteString,
            headers: [:],
            isDefault: true,
            allowInvalidCert: false
        )

        var summaryParts: [String] = [
            "来源：\(picked.provider)",
            "\(finalCues.count) 条时间轴",
            "编码 \(unpacked.detectedEncoding) → UTF-8",
        ]
        if unpacked.wasArchiveUnpacked {
            summaryParts.append("已自动解包压缩包")
        }
        if wasAiRefined {
            summaryParts.append("已完成 AI 双语精译")
        } else if completeness.isIncomplete {
            summaryParts.append(completeness.summaryZh)
        }

        return AiSubtitleHuntResult(
            query: query,
            candidates: candidates,
            selectedCandidate: picked,
            track: track,
            localUtf8FileUrl: localFileUrl,
            cues: finalCues,
            detectedEncoding: unpacked.detectedEncoding,
            wasArchiveUnpacked: unpacked.wasArchiveUnpacked,
            wasAiRefined: wasAiRefined,
            sourceSummary: summaryParts.joined(separator: " · ")
        )
    }

    // MARK: - Provider Clients (Allowlisted Hosts Only)

    private static func searchConfiguredCustomEndpoint(
        query: AiSubtitleHuntQuery,
        customApiUrl: String,
        customApiKey: String
    ) async -> [AiSubtitleRemoteCandidate] {
        let onlineService = OnlineSubtitleSearchService()
        let creds = OnlineSubtitleCredentials(customApiUrl: customApiUrl, customApiKey: customApiKey)
        guard let resp = try? await onlineService.searchSubtitles(
            query: query.canonicalTitle,
            year: query.year,
            seasonNumber: query.seasonNumber,
            episodeIndex: query.episodeIndex,
            credentials: creds,
            isPrivateSpace: false
        ) else { return [] }
        return resp.candidates.compactMap { cand in
            guard !cand.downloadUrl.isEmpty else { return nil }
            return AiSubtitleRemoteCandidate(
                id: cand.id,
                provider: "自定义字幕站",
                title: cand.title,
                language: cand.language,
                format: cand.format,
                downloadUrl: cand.downloadUrl,
                headers: cand.headers,
                score: cand.score
            )
        }
    }

    /// Zero-Key public Bilibili CC JSON subtitle discovery (`api.bilibili.com/x/player/v2` -> `hdslb.com`).
    private func searchBilibiliPublicCcSubtitles(
        query: AiSubtitleHuntQuery,
        terms: [String]
    ) async -> [AiSubtitleRemoteCandidate] {
        guard let primaryTerm = terms.first else { return [] }
        let desktopUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        let cookie = "buvid3=MARCO000-0000-4000-8000-000000000000infoc; b_nut=1700000000"
        let epIdx = max(1, query.episodeIndex ?? 1)
        let kw = (query.episodeIndex ?? 0) > 1 ? "\(primaryTerm) 第\(epIdx)集" : primaryTerm
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&+=?#/")
        let encodedKw = kw.addingPercentEncoding(withAllowedCharacters: allowed) ?? kw

        var targets: [(bvid: String, aid: String, cid: String, title: String)] = []

        // 1. Check PGC bangumi/film first
        for sType in ["media_bangumi", "media_ft"] {
            guard targets.isEmpty,
                  let sUrl = URL(string: "https://api.bilibili.com/x/web-interface/search/type?search_type=\(sType)&keyword=\(encodedKw)")
            else { continue }
            var req = URLRequest(url: sUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 7)
            req.setValue(desktopUa, forHTTPHeaderField: "User-Agent")
            req.setValue("https://www.bilibili.com/", forHTTPHeaderField: "Referer")
            req.setValue(cookie, forHTTPHeaderField: "Cookie")
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            guard let (data, resp) = try? await session.marcoData(for: req),
                  let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
                  let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                  let dMap = root["data"] as? [String: Any],
                  let list = dMap["result"] as? [[String: Any]]
            else { continue }
            for item in list.prefix(2) {
                let rawTitle = Self.cleanText(item["title"]).replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
                let eps = (item["eps"] as? [[String: Any]]) ?? []
                if eps.indices.contains(epIdx - 1) {
                    let ep = eps[epIdx - 1]
                    let cid = Self.cleanText(ep["cid"])
                    let aid = Self.cleanText(ep["aid"])
                    let bvid = Self.cleanText(ep["bvid"])
                    if !cid.isEmpty && (!aid.isEmpty || !bvid.isEmpty) {
                        targets.append((bvid, aid, cid, rawTitle))
                    }
                }
            }
        }

        // 2. Fallback to UGC video search
        if targets.isEmpty,
           let vSearchUrl = URL(string: "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=\(encodedKw)")
        {
            var req = URLRequest(url: vSearchUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 7)
            req.setValue(desktopUa, forHTTPHeaderField: "User-Agent")
            req.setValue("https://www.bilibili.com/", forHTTPHeaderField: "Referer")
            req.setValue(cookie, forHTTPHeaderField: "Cookie")
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            if let (data, resp) = try? await session.marcoData(for: req),
               let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
               let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
               let dMap = root["data"] as? [String: Any],
               let list = dMap["result"] as? [[String: Any]]
            {
                for item in list.prefix(2) {
                    let bvid = Self.cleanText(item["bvid"])
                    guard !bvid.isEmpty,
                          let viewUrl = URL(string: "https://api.bilibili.com/x/web-interface/view?bvid=\(bvid)")
                    else { continue }
                    let rawTitle = Self.cleanText(item["title"]).replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
                    var vReq = URLRequest(url: viewUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 7)
                    vReq.setValue(desktopUa, forHTTPHeaderField: "User-Agent")
                    vReq.setValue("https://www.bilibili.com/", forHTTPHeaderField: "Referer")
                    vReq.setValue(cookie, forHTTPHeaderField: "Cookie")
                    if let (vData, vResp) = try? await session.marcoData(for: vReq),
                       let vHttp = vResp as? HTTPURLResponse, (200...299).contains(vHttp.statusCode),
                       let vRoot = (try? JSONSerialization.jsonObject(with: vData)) as? [String: Any],
                       let vMap = vRoot["data"] as? [String: Any]
                    {
                        let aid = Self.cleanText(vMap["aid"])
                        let pages = (vMap["pages"] as? [[String: Any]]) ?? []
                        let cid: String
                        if pages.count > 1 && pages.indices.contains(epIdx - 1) {
                            cid = Self.cleanText(pages[epIdx - 1]["cid"])
                        } else {
                            cid = Self.firstNonEmpty(Self.cleanText(vMap["cid"]), Self.cleanText(pages.first?["cid"]))
                        }
                        if !cid.isEmpty {
                            targets.append((bvid, aid, cid, rawTitle))
                        }
                    }
                }
            }
        }

        var out: [AiSubtitleRemoteCandidate] = []
        for target in targets.prefix(3) {
            let idParam = !target.bvid.isEmpty ? "bvid=\(target.bvid)" : "aid=\(target.aid)"
            guard let playerUrl = URL(string: "https://api.bilibili.com/x/player/v2?cid=\(target.cid)&\(idParam)") else {
                continue
            }
            var pReq = URLRequest(url: playerUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 7)
            pReq.setValue(desktopUa, forHTTPHeaderField: "User-Agent")
            pReq.setValue("https://www.bilibili.com/", forHTTPHeaderField: "Referer")
            pReq.setValue(cookie, forHTTPHeaderField: "Cookie")
            guard let (pData, pResp) = try? await session.marcoData(for: pReq),
                  let pHttp = pResp as? HTTPURLResponse, (200...299).contains(pHttp.statusCode),
                  let pRoot = (try? JSONSerialization.jsonObject(with: pData)) as? [String: Any],
                  let pMap = pRoot["data"] as? [String: Any],
                  let subContainer = pMap["subtitle"] as? [String: Any],
                  let subtitles = subContainer["subtitles"] as? [[String: Any]]
            else { continue }

            for sub in subtitles {
                var subUrl = Self.cleanText(sub["subtitle_url"])
                guard !subUrl.isEmpty else { continue }
                if subUrl.hasPrefix("//") { subUrl = "https:\(subUrl)" }
                else if subUrl.hasPrefix("http://") { subUrl = "https://" + subUrl.dropFirst(7) }
                let lan = Self.cleanText(sub["lan"])
                let lanDoc = Self.cleanText(sub["lan_doc"])
                let displayTitle = "\(target.title) (\(lanDoc.isEmpty ? lan : lanDoc))"
                out.append(
                    AiSubtitleRemoteCandidate(
                        id: "bilibili_cc|\(target.cid)|\(lan)",
                        provider: "哔哩哔哩公开字幕",
                        title: displayTitle,
                        language: lan.isEmpty ? lanDoc : lan,
                        format: "srt",
                        downloadUrl: subUrl,
                        headers: [
                            "User-Agent": desktopUa,
                            "Referer": "https://www.bilibili.com/",
                        ],
                        score: scoreRemoteCandidate(title: displayTitle, language: "\(lan) \(lanDoc)", format: "srt", query: query)
                    )
                )
            }
        }
        return out
    }

    private func searchAssrt(
        query: AiSubtitleHuntQuery,
        terms: [String],
        token: String
    ) async -> [AiSubtitleRemoteCandidate] {
        let cleanToken = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanToken.isEmpty || httpFetcher != nil else {
            return []
        }

        var out: [AiSubtitleRemoteCandidate] = []
        for term in terms.prefix(2) {
            var components = URLComponents(string: Self.assrtSearchEndpoint)
            var items: [URLQueryItem] = [
                URLQueryItem(name: "q", value: term),
                URLQueryItem(name: "cnt", value: "8"),
                URLQueryItem(name: "no_muxer", value: "1"),
            ]
            if !cleanToken.isEmpty {
                items.insert(URLQueryItem(name: "token", value: cleanToken), at: 0)
            }
            components?.queryItems = items
            guard let url = components?.url else { continue }

            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
            req.httpMethod = "GET"
            req.setValue("application/json", forHTTPHeaderField: "Accept")

            guard let (data, http) = try? await performRequest(req),
                  (200...299).contains(http.statusCode),
                  let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                  let subMap = root["sub"] as? [String: Any],
                  let subs = subMap["subs"] as? [[String: Any]]
            else { continue }

            for item in subs.prefix(4) {
                let subId = Self.cleanText(item["id"])
                let nativeName = Self.firstNonEmpty(
                    Self.cleanText(item["native_name"]),
                    Self.cleanText(item["videoname"]),
                    Self.cleanText(item["filename"]),
                    query.canonicalTitle
                )
                let langDesc = Self.extractAssrtLanguage(from: item["lang"])
                let subtype = Self.cleanText(item["subtype"]).lowercased()

                let directUrl = Self.cleanText(item["url"])
                let directExt = Self.fileExtensionLower(from: directUrl)
                // Only use search-level `directUrl` when it is NOT an unpackable `.rar`/`.7z` archive!
                if !directUrl.isEmpty && directExt != "rar" && directExt != "7z" {
                    out.append(
                        AiSubtitleRemoteCandidate(
                            id: "assrt|\(subId.isEmpty ? directUrl : subId)",
                            provider: "ASSRT 射手网",
                            title: nativeName,
                            language: langDesc,
                            format: subtype,
                            downloadUrl: directUrl,
                            headers: [:],
                            score: scoreRemoteCandidate(
                                title: nativeName,
                                language: langDesc,
                                format: subtype,
                                query: query
                            )
                        )
                    )
                    continue
                }

                guard !subId.isEmpty else { continue }
                if let detailed = await fetchAssrtDetail(
                    subId: subId,
                    fallbackTitle: nativeName,
                    fallbackLang: langDesc,
                    token: cleanToken,
                    query: query
                ) {
                    out.append(detailed)
                }
            }

            if !out.isEmpty { break }
        }
        return out
    }

    private func fetchAssrtDetail(
        subId: String,
        fallbackTitle: String,
        fallbackLang: String,
        token: String,
        query: AiSubtitleHuntQuery
    ) async -> AiSubtitleRemoteCandidate? {
        var components = URLComponents(string: Self.assrtDetailEndpoint)
        var items = [URLQueryItem(name: "id", value: subId)]
        if !token.isEmpty {
            items.insert(URLQueryItem(name: "token", value: token), at: 0)
        }
        components?.queryItems = items
        guard let url = components?.url else { return nil }

        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        req.httpMethod = "GET"
        req.setValue("application/json", forHTTPHeaderField: "Accept")

        guard let (data, http) = try? await performRequest(req),
              (200...299).contains(http.statusCode),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let subMap = root["sub"] as? [String: Any],
              let subs = subMap["subs"] as? [[String: Any]],
              let first = subs.first
        else { return nil }

        let fallbackFileName = Self.firstNonEmpty(
            Self.cleanText(first["filename"]),
            Self.cleanText(first["native_name"]),
            fallbackTitle
        )
        let lang = Self.firstNonEmpty(Self.extractAssrtLanguage(from: first["lang"]), fallbackLang)
        let picked = OnlineSubtitleSearchService.selectBestAssrtDownloadEntry(
            from: first,
            fallbackFileName: fallbackFileName,
            episodeIndex: query.episodeIndex
        )
        guard !picked.url.isEmpty else { return nil }

        let ext = Self.fileExtensionLower(from: picked.fileName)
        let format = ext.isEmpty ? Self.cleanText(first["subtype"]).lowercased() : ext
        return AiSubtitleRemoteCandidate(
            id: "assrt|\(subId)",
            provider: "ASSRT 射手网",
            title: picked.fileName,
            language: lang,
            format: format,
            downloadUrl: picked.url,
            headers: [:],
            score: scoreRemoteCandidate(title: picked.fileName, language: lang, format: format, query: query)
        )
    }

    private func searchOpenSubtitles(
        query: AiSubtitleHuntQuery,
        terms: [String],
        apiKey: String
    ) async -> [AiSubtitleRemoteCandidate] {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanKey.isEmpty || httpFetcher != nil else {
            return []
        }

        let primaryTerm = !query.originalTitle.isEmpty ? query.originalTitle : (terms.first ?? query.canonicalTitle)
        var list = await performOpenSubtitlesSearchRequest(
            term: primaryTerm,
            year: query.year,
            seasonNumber: query.seasonNumber,
            episodeIndex: query.episodeIndex,
            apiKey: cleanKey
        )
        // Retry without strict `year` filter when CMS release year differs by ±1 from IMDb/TMDB year
        if list.isEmpty && !query.year.isEmpty {
            list = await performOpenSubtitlesSearchRequest(
                term: primaryTerm,
                year: "",
                seasonNumber: query.seasonNumber,
                episodeIndex: query.episodeIndex,
                apiKey: cleanKey
            )
        }
        guard !list.isEmpty else { return [] }

        var out: [AiSubtitleRemoteCandidate] = []
        for entry in list.prefix(6) {
            let entryId = Self.cleanText(entry["id"])
            let attrs = (entry["attributes"] as? [String: Any]) ?? entry
            let feature = attrs["feature_details"] as? [String: Any]
            let files = (attrs["files"] as? [[String: Any]]) ?? []
            let firstFile = files.first

            let title = Self.firstNonEmpty(
                Self.cleanText(attrs["release"]),
                Self.cleanText(firstFile?["file_name"]),
                Self.cleanText(feature?["title"]),
                query.canonicalTitle
            )
            let lang = Self.cleanText(attrs["language"])
            let format = Self.firstNonEmpty(
                Self.fileExtensionLower(from: Self.cleanText(firstFile?["file_name"])),
                Self.cleanText(attrs["format"]).lowercased(),
                "srt"
            )

            var downloadUrl = Self.firstNonEmpty(
                Self.cleanText(attrs["download_url"]),
                Self.cleanText(firstFile?["url"]),
                Self.cleanText(attrs["url"])
            )
            // Lazily defer `POST /api/v1/download` until `downloadCandidateBytes` so a single search
            // never burns 5 daily OpenSubtitles download quota slots!
            if downloadUrl.isEmpty,
               let fileId = Self.parseIntValue(firstFile?["file_id"]),
               !cleanKey.isEmpty
            {
                downloadUrl = "opensubtitles-file://\(fileId)"
            }
            guard !downloadUrl.isEmpty else { continue }

            var headers: [String: String] = ["User-Agent": "MarcoMovieIOS v1.0"]
            if !cleanKey.isEmpty {
                headers["Api-Key"] = cleanKey
            }
            out.append(
                AiSubtitleRemoteCandidate(
                    id: "opensubtitles|\(entryId.isEmpty ? downloadUrl : entryId)",
                    provider: "OpenSubtitles",
                    title: title,
                    language: lang,
                    format: format,
                    downloadUrl: downloadUrl,
                    headers: headers,
                    score: scoreRemoteCandidate(title: title, language: lang, format: format, query: query)
                )
            )
        }
        return out
    }

    private func performOpenSubtitlesSearchRequest(
        term: String,
        year: String,
        seasonNumber: Int?,
        episodeIndex: Int?,
        apiKey: String
    ) async -> [[String: Any]] {
        var components = URLComponents(string: Self.openSubtitlesSearchEndpoint)
        var queryItems: [URLQueryItem] = [
            URLQueryItem(name: "query", value: term),
            URLQueryItem(name: "languages", value: "zh-cn,zh-tw,en"),
        ]
        if let season = seasonNumber, season > 0 {
            queryItems.append(URLQueryItem(name: "season_number", value: "\(season)"))
        }
        if let ep = episodeIndex, ep > 0 {
            queryItems.append(URLQueryItem(name: "episode_number", value: "\(ep)"))
        }
        if !year.isEmpty {
            queryItems.append(URLQueryItem(name: "year", value: year))
        }
        components?.queryItems = queryItems
        guard let url = components?.url else { return [] }

        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        req.httpMethod = "GET"
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("MarcoMovieIOS v1.0", forHTTPHeaderField: "User-Agent")
        if !apiKey.isEmpty {
            req.setValue(apiKey, forHTTPHeaderField: "Api-Key")
        }

        guard let (data, http) = try? await performRequest(req),
              (200...299).contains(http.statusCode),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let list = root["data"] as? [[String: Any]]
        else { return [] }
        return list
    }

    private func resolveOpenSubtitlesDownloadLink(fileId: Int, apiKey: String) async -> String? {
        guard let url = URL(string: Self.openSubtitlesDownloadEndpoint) else { return nil }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("MarcoMovieIOS v1.0", forHTTPHeaderField: "User-Agent")
        req.setValue(apiKey, forHTTPHeaderField: "Api-Key")
        req.httpBody = try? JSONSerialization.data(withJSONObject: ["file_id": fileId])

        guard let (data, http) = try? await performRequest(req),
              (200...299).contains(http.statusCode),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }
        let link = Self.cleanText(root["link"])
        return link.isEmpty ? nil : link
    }

    // MARK: - Archive Entry Ranking & File Materialization

    private func selectBestSubtitleEntry(
        from entries: [MarcoZipEntry],
        episodeIndex: Int?
    ) throws -> MarcoZipEntry {
        var subtitleEntries: [MarcoZipEntry] = []
        for entry in entries where !entry.data.isEmpty {
            let ext = Self.fileExtensionLower(from: entry.name)
            if Self.supportedSubtitleExtensions.contains(ext) {
                subtitleEntries.append(entry)
            } else if ext == "gz" {
                let innerName = String(entry.name.dropLast(3))
                let innerExt = Self.fileExtensionLower(from: innerName)
                if Self.supportedSubtitleExtensions.contains(innerExt) {
                    subtitleEntries.append(entry)
                }
            }
        }

        guard !subtitleEntries.isEmpty else {
            throw MarcoError.invalidFormat("ZIP 压缩包内未找到支持的字幕文件（.ass/.ssa/.srt/.vtt）")
        }

        let ranked = subtitleEntries.sorted { lhs, rhs in
            let lScore = scoreZipSubtitleEntry(lhs, episodeIndex: episodeIndex)
            let rScore = scoreZipSubtitleEntry(rhs, episodeIndex: episodeIndex)
            if lScore != rScore { return lScore > rScore }
            if lhs.data.count != rhs.data.count { return lhs.data.count > rhs.data.count }
            return lhs.name < rhs.name
        }
        return ranked[0]
    }

    private func scoreZipSubtitleEntry(_ entry: MarcoZipEntry, episodeIndex: Int?) -> Int {
        let lowerName = entry.name.lowercased()
        let effectiveName = lowerName.hasSuffix(".gz") ? String(lowerName.dropLast(3)) : lowerName
        let ext = Self.fileExtensionLower(from: effectiveName)

        var score = 0
        // 1. Format priority: .ass / .ssa > .srt > .vtt
        switch ext {
        case "ass", "ssa": score += 40
        case "srt": score += 30
        case "vtt": score += 20
        default: break
        }

        // 2. Language cues: bilingual/Simplified Chinese > Traditional Chinese > English
        if lowerName.contains("双语") || lowerName.contains("简英") || lowerName.contains("中英")
            || lowerName.contains("bilingual") || lowerName.contains("chs&eng") || lowerName.contains("chs.eng")
            || lowerName.contains("zh-cn") || lowerName.contains("zh_cn")
        {
            score += 36
        } else if lowerName.contains("chs") || lowerName.contains("简体") || lowerName.contains("简中")
            || lowerName.contains(".sc.") || lowerName.contains("_sc.") || lowerName.contains("gb")
            || lowerName.contains("zh")
        {
            score += 28
        } else if lowerName.contains("cht") || lowerName.contains("繁体") || lowerName.contains("繁中")
            || lowerName.contains("zh-tw") || lowerName.contains("zh_tw") || lowerName.contains("big5")
            || lowerName.contains(".tc.") || lowerName.contains("_tc.")
        {
            score += 18
        } else if lowerName.contains("eng") || lowerName.contains(".en.") || lowerName.contains("_en.")
            || lowerName.contains("english")
        {
            score += 10
        }

        // 3. Episode index matching
        if let targetEp = episodeIndex, targetEp > 0 {
            if let entryEp = Self.extractEpisodeNumber(from: effectiveName) {
                if entryEp == targetEp {
                    score += 60
                } else {
                    score -= 40
                }
            }
        }

        // 4. Penalize tiny stub files (e.g., ads or broken headers)
        if entry.data.count < 120 {
            score -= 20
        }

        return score
    }

    private func downloadCandidateBytes(_ candidate: AiSubtitleRemoteCandidate) async throws -> Data {
        var effectiveUrlString = candidate.downloadUrl
        var effectiveHeaders = candidate.headers

        if effectiveUrlString.lowercased().hasPrefix("opensubtitles-file://") {
            let idStr = String(effectiveUrlString.dropFirst("opensubtitles-file://".count))
            guard let fileId = Int(idStr.trimmingCharacters(in: .whitespacesAndNewlines)),
                  let apiKey = effectiveHeaders["Api-Key"], !apiKey.isEmpty,
                  let resolvedLink = await resolveOpenSubtitlesDownloadLink(fileId: fileId, apiKey: apiKey)
            else {
                throw MarcoError.networkFailure("解析 OpenSubtitles 字幕下载直链失败或今日配额已满")
            }
            effectiveUrlString = resolvedLink
            effectiveHeaders.removeValue(forKey: "Api-Key")
        }

        guard let url = URL(string: effectiveUrlString) else {
            throw MarcoError.invalidFormat("字幕下载地址无效")
        }
        if url.isFileURL {
            let localData = try Data(contentsOf: url)
            guard localData.count <= Self.maxSubtitleDownloadBytes else {
                throw MarcoError.invalidFormat("字幕文件超过 24 MB 大小上限")
            }
            return localData
        }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 20)
        req.httpMethod = "GET"
        for (k, v) in effectiveHeaders {
            req.setValue(v, forHTTPHeaderField: k)
        }
        let (data, http) = try await performRequest(req)
        guard (200...299).contains(http.statusCode) else {
            throw MarcoError.networkFailure("字幕下载失败（HTTP \(http.statusCode)）")
        }
        guard data.count <= Self.maxSubtitleDownloadBytes else {
            throw MarcoError.invalidFormat("字幕文件超过 24 MB 大小上限")
        }
        return data
    }

    private func writeUtf8SubtitleFile(
        content: String,
        baseName: String,
        episodeIndex: Int?,
        fileExtension: String
    ) throws -> URL {
        let dir = outputDirectory
            ?? FileManager.default.temporaryDirectory.appendingPathComponent("marco_ai_subtitles", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        let slug = Self.sanitizeFileStem(baseName)
        let epPart = episodeIndex.map { $0 > 0 ? "_e\(String(format: "%02d", $0))" : "" } ?? ""
        let token = UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(8).lowercased()
        let ext = fileExtension.lowercased() == "vtt" ? "vtt" : "srt"
        let fileName = "\(slug)\(epPart)_\(token).\(ext)"
        let fileUrl = dir.appendingPathComponent(fileName, isDirectory: false)
        try Data(content.utf8).write(to: fileUrl, options: [.atomic])
        return fileUrl
    }

    // MARK: - Security, Charset & Utility Helpers

    private func enforceAccessGates(isPrivateSpace: Bool) throws {
        guard !isPrivateSpace else {
            throw MarcoError.unsupported("隐私空间安全熔断：已禁止外部 AI 智能字幕检索与精译")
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
            throw MarcoError.networkFailure("字幕接口未返回有效的 HTTP 响应")
        }
        return (data, http)
    }

    private func scoreRemoteCandidate(
        title: String,
        language: String,
        format: String,
        query: AiSubtitleHuntQuery
    ) -> Double {
        var score = 0.25
        let combined = "\(title) \(language)".lowercased()
        if combined.contains("双语") || combined.contains("简英") || combined.contains("中英")
            || combined.contains("bilingual") || combined.contains("zh-cn") || combined.contains("chs")
            || combined.contains("简体")
        {
            score += 0.35
        } else if combined.contains("cht") || combined.contains("繁体") || combined.contains("zh-tw") {
            score += 0.28
        } else if combined.contains("zh") || combined.contains("中") {
            score += 0.24
        } else if combined.contains("en") {
            score += 0.14
        }

        switch format.lowercased() {
        case "ass", "ssa": score += 0.15
        case "srt": score += 0.12
        case "vtt": score += 0.10
        case "zip": score += 0.08
        default: break
        }

        let targetKey = CanonicalTitleCleaner.normalizeIdentityKey(query.canonicalTitle)
        let titleKey = CanonicalTitleCleaner.normalizeIdentityKey(title)
        if !targetKey.isEmpty && !titleKey.isEmpty && (titleKey.contains(targetKey) || targetKey.contains(titleKey)) {
            score += 0.15
        }
        if let targetEp = query.episodeIndex, targetEp > 0,
           let candEp = Self.extractEpisodeNumber(from: title),
           candEp == targetEp
        {
            score += 0.10
        }
        return min(max(score, 0.0), 1.0)
    }

    private static func isGzipData(_ data: Data) -> Bool {
        guard data.count >= 3 else { return false }
        let start = data.startIndex
        return data[start] == 0x1F
            && data[data.index(start, offsetBy: 1)] == 0x8B
            && data[data.index(start, offsetBy: 2)] == 0x08
    }

    private static func detectEncodingLabel(_ data: Data) -> String {
        let bytes = [UInt8](data)
        if bytes.count >= 3 && bytes[0] == 0xEF && bytes[1] == 0xBB && bytes[2] == 0xBF {
            return "UTF-8-BOM"
        }
        if bytes.count >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
            return "UTF-16LE"
        }
        if bytes.count >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
            return "UTF-16BE"
        }

        let sampleLen = min(bytes.count, 512)
        if sampleLen >= 4 {
            var evenZeros = 0
            var oddZeros = 0
            for idx in 0..<sampleLen {
                if bytes[idx] == 0 {
                    if (idx & 1) == 0 { evenZeros += 1 } else { oddZeros += 1 }
                }
            }
            let half = max(1, sampleLen / 2)
            if Double(oddZeros) / Double(half) > 0.25 && Double(evenZeros) / Double(half) < 0.05 {
                return "UTF-16LE"
            }
            if Double(evenZeros) / Double(half) > 0.25 && Double(oddZeros) / Double(half) < 0.05 {
                return "UTF-16BE"
            }
        }

        if let strictUtf8 = String(data: data, encoding: .utf8), !strictUtf8.contains("\u{FFFD}") {
            return "UTF-8"
        }

        let gb18030 = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
            )
        )
        let big5Hkscs = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.big5_HKSCS_1999.rawValue)
            )
        )
        let big5Classic = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.big5.rawValue)
            )
        )
        let eucKr = String.Encoding(
            rawValue: CFStringConvertEncodingToNSStringEncoding(
                CFStringEncoding(CFStringEncodings.EUC_KR.rawValue)
            )
        )

        let decodedByCodec = SubtitleDocumentCodec.decodeSubtitleData(data)
        let probes: [(String, String.Encoding)] = [
            ("GB18030", gb18030),
            ("Big5", big5Hkscs),
            ("Big5", big5Classic),
            ("Shift-JIS", .shiftJIS),
            ("EUC-KR", eucKr),
            ("Windows-1252", .windowsCP1252),
            ("ISO-8859-1", .isoLatin1),
        ]
        for (label, enc) in probes {
            if let s = String(data: data, encoding: enc),
               !s.contains("\u{FFFD}"),
               s == decodedByCodec || "\u{FEFF}" + decodedByCodec == s
            {
                return label
            }
        }
        return "UTF-8"
    }

    private static func inferSubtitleFormat(fileName: String, text: String) -> String {
        let ext = fileExtensionLower(from: fileName)
        if supportedSubtitleExtensions.contains(ext) {
            return ext
        }
        if text.contains("[Script Info]") || text.contains("[Events]") || text.contains("Dialogue:") {
            return "ass"
        }
        if text.trimmingCharacters(in: .whitespacesAndNewlines).uppercased().hasPrefix("WEBVTT") {
            return "vtt"
        }
        return "srt"
    }

    private static func extractAssrtLanguage(from raw: Any?) -> String {
        if let dict = raw as? [String: Any] {
            let desc = cleanText(dict["desc"])
            if !desc.isEmpty { return desc }
        }
        return cleanText(raw)
    }

    private static func extractSeasonNumber(from text: String) -> Int? {
        guard !text.isEmpty else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        if let m = sxeRegex.firstMatch(in: text, range: range),
           let r = Range(m.range(at: 1), in: text)
        {
            return Int(text[r])
        }
        return nil
    }

    private static func extractEpisodeNumber(from text: String) -> Int? {
        guard !text.isEmpty else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        if let m = sxeRegex.firstMatch(in: text, range: range),
           let r = Range(m.range(at: 2), in: text)
        {
            return Int(text[r])
        }
        if let m = zhEpRegex.firstMatch(in: text, range: range),
           let r = Range(m.range(at: 1), in: text)
        {
            return Int(text[r])
        }
        if let m = epTokenRegex.firstMatch(in: text, range: range),
           let r = Range(m.range(at: 1), in: text)
        {
            return Int(text[r])
        }
        let matches = bracketNumberRegex.matches(in: text, range: range)
        for m in matches {
            if let r = Range(m.range(at: 1), in: text), let num = Int(text[r]) {
                // Skip common video resolution / year / codec numbers
                if num >= 1 && num <= 999 && num != 264 && num != 265 && num != 480 && num != 720 {
                    return num
                }
            }
        }
        return nil
    }

    private static func fileExtensionLower(from name: String) -> String {
        let clean = name.components(separatedBy: "?").first ?? name
        let last = (clean as NSString).lastPathComponent
        guard let dot = last.lastIndex(of: "."), dot < last.index(before: last.endIndex) else {
            return ""
        }
        return String(last[last.index(after: dot)...]).lowercased()
    }

    private static func sanitizeFileStem(_ raw: String) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "_-"))
        var out = ""
        for scalar in raw.unicodeScalars {
            if allowed.contains(scalar) {
                out.unicodeScalars.append(scalar)
            } else if scalar.value >= 0x4E00 && scalar.value <= 0x9FFF {
                out.unicodeScalars.append(scalar)
            } else {
                out.append("_")
            }
            if out.count >= 40 { break }
        }
        let trimmed = out.trimmingCharacters(in: CharacterSet(charactersIn: "_"))
        return trimmed.isEmpty ? "marco_sub" : trimmed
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
