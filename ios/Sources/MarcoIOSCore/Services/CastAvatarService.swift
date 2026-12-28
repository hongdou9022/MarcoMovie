// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// A single cast or crew member displayed in the cast avatar carousel on Detail and Player screens.
public struct CastMember: Codable, Hashable, Identifiable, Sendable {
    public var id: String { "\(name)|\(role)" }
    public var name: String
    public var role: String
    public var avatarUrl: String
    public var doubanCelebrityId: String

    private enum CodingKeys: String, CodingKey {
        case name, role, avatarUrl, doubanCelebrityId
    }

    public init(name: String, role: String = "", avatarUrl: String = "", doubanCelebrityId: String = "") {
        self.name = name
        self.role = role
        self.avatarUrl = avatarUrl
        self.doubanCelebrityId = doubanCelebrityId
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.name = (try? c.decode(String.self, forKey: .name)) ?? ""
        self.role = (try? c.decode(String.self, forKey: .role)) ?? ""
        self.avatarUrl = (try? c.decode(String.self, forKey: .avatarUrl)) ?? ""
        self.doubanCelebrityId = (try? c.decodeIfPresent(String.self, forKey: .doubanCelebrityId)) ?? ""
    }
}

/// Resolves real actor/director portraits using cast-verified Douban subject credits,
/// Douban celebrity search (`subject_suggest`), TMDB verified person search, and
/// entertainment-profession-verified Baidu Baike OpenAPI — never matching homonym
/// politicians, officials, professors, or non-entertainment figures — with a hard Privacy Space fuse.
public actor CastAvatarService {
    public static let shared = CastAvatarService()

    private static let mobileUa =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    private static let desktopUa =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private static let maxCastCache = 220
    private static let maxActorPhotoCache = 600
    private static let maxAvatarBytesCache = 240
    private static let maxPortraitBytes = 6 * 1024 * 1024

    private static let actorSplitRe = try! NSRegularExpression(pattern: #"[,，/、;；|]+"#, options: [])
    private static let parenRoleRe = try! NSRegularExpression(pattern: #"\s*[\(（\[【]([^\)）\]】]*)[\)）\]】]"#, options: [])
    private static let trailingEnglishRoleRe = try! NSRegularExpression(pattern: #"\s+[A-Za-z][A-Za-z\s/]+$"#, options: [])
    private static let digitRe = try! NSRegularExpression(pattern: #"\d"#, options: [])
    private static let multiSpaceRe = try! NSRegularExpression(pattern: #"\s+"#, options: [])

    /// Non-entertainment public figure / government / academic / medical titles that MUST be rejected
    /// during homonym portrait lookups (e.g. `王新军` 宁夏水利厅厅长 or `王阳` 同名官员/学者).
    private static let nonEntertainmentDisqualifiers: [String] = [
        "厅长", "局长", "书记", "市长", "县长", "区长", "省长", "州长", "镇长", "乡长",
        "部长", "副部长", "司长", "处长", "科长", "政委", "司令", "参谋长", "派出所", "民警",
        "巡视员", "调研员", "党组", "党委", "人大常委会", "政协主席", "政协副主席",
        "教授", "副教授", "讲师", "博士生导师", "博导", "硕士生导师", "院士", "研究员", "副研究员",
        "校长", "副校长", "院长", "副院长", "系主任", "教研室",
        "主任医师", "副主任医师", "主治医师", "医院", "门诊", "临床",
        "董事长", "总经理", "首席执行官", "党委书记", "高级工程师", "注册会计师", "执业律师",
        "运动员", "足球运动员", "篮球运动员", "乒乓球", "羽毛球", "烈士",
    ]

    private static let positiveEntertainmentCues: [String] = [
        "演员", "导演", "编剧", "制片人", "影视", "歌手", "音乐人", "艺人", "主持人",
        "配音", "相声", "小品", "戏剧", "话剧", "京剧", "昆曲", "曲艺", "舞者",
        "电影学院", "戏剧学院", "传媒大学", "艺术学院", "表演系", "导演系",
    ]

    private let session: URLSession
    private var castCacheOrder: [String] = []
    private var castCacheValues: [String: [CastMember]] = [:]
    private var actorPhotoOrder: [String] = []
    private var actorPhotoValues: [String: (url: String, celebId: String)] = [:]
    private var bytesCacheOrder: [String] = []
    private var bytesCacheValues: [String: Data] = [:]
    private var inflightCast: [String: Task<[CastMember], Never>] = [:]
    private var inflightBytes: [String: Task<Data?, Never>] = [:]

    public init(session: URLSession? = nil) {
        if let custom = session {
            self.session = custom
        } else {
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 5
            cfg.timeoutIntervalForResource = 11
            cfg.httpShouldSetCookies = false
            cfg.httpMaximumConnectionsPerHost = 12
            self.session = URLSession(configuration: cfg)
        }
    }

    // MARK: - Pure Nonisolated Parsers & Validators

    /// Parses raw CMS `vod_actor` / `vod_director` strings (`"张三(饰 李明), 李四 / 王五"`) into immediate
    /// placeholder `CastMember` items: splits on `[,，/、;；|]+`, strips parenthetical roles,
    /// skips `未知`/`内详`, deduplicates, and caps at 16 entries.
    public nonisolated static func parseRawActors(_ raw: String, defaultRole: String = "主演") -> [CastMember] {
        let cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return [] }

        let ns = cleaned as NSString
        let matches = actorSplitRe.matches(in: cleaned, range: NSRange(location: 0, length: ns.length))
        var rawTokens: [String] = []
        var lastLoc = 0
        for m in matches {
            let part = ns.substring(with: NSRange(location: lastLoc, length: m.range.location - lastLoc))
            rawTokens.append(part)
            lastLoc = m.range.location + m.range.length
        }
        rawTokens.append(ns.substring(from: lastLoc))

        var seen = Set<String>()
        var out: [CastMember] = []
        for rawToken in rawTokens {
            let trimmedToken = rawToken.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedToken.isEmpty else { continue }

            var extractedRole = ""
            if let rm = parenRoleRe.firstMatch(in: trimmedToken, range: NSRange(location: 0, length: trimmedToken.utf16.count)),
               let rRange = Range(rm.range(at: 1), in: trimmedToken)
            {
                let inner = String(trimmedToken[rRange]).trimmingCharacters(in: .whitespacesAndNewlines)
                if inner.hasPrefix("饰") || inner.hasPrefix("主演") || inner.hasPrefix("导演") || inner.hasPrefix("配音") {
                    extractedRole = inner
                }
            }
            let strippedName = parenRoleRe.stringByReplacingMatches(
                in: trimmedToken,
                range: NSRange(location: 0, length: trimmedToken.utf16.count),
                withTemplate: ""
            ).trimmingCharacters(in: .whitespacesAndNewlines)

            guard !strippedName.isEmpty,
                  strippedName != "未知",
                  strippedName != "内详",
                  strippedName != "暂无",
                  strippedName != "佚名",
                  strippedName.count <= 28
            else {
                continue
            }
            if seen.insert(strippedName).inserted {
                out.append(
                    CastMember(
                        name: strippedName,
                        role: extractedRole.isEmpty ? defaultRole : extractedRole,
                        avatarUrl: ""
                    )
                )
            }
            if out.count >= 16 { break }
        }
        return out
    }

    public nonisolated static func buildCombinedSeedCast(rawDirector: String, rawActors: String) -> [CastMember] {
        var combined: [CastMember] = []
        var seen = Set<String>()
        for d in parseRawActors(rawDirector, defaultRole: "导演") {
            if seen.insert(d.name).inserted {
                combined.append(CastMember(name: d.name, role: "导演", avatarUrl: d.avatarUrl, doubanCelebrityId: d.doubanCelebrityId))
            }
        }
        for a in parseRawActors(rawActors, defaultRole: "主演") {
            if seen.insert(a.name).inserted {
                combined.append(a)
            }
            if combined.count >= 16 { break }
        }
        return combined
    }

    /// Normalizes a portrait image URL, rejecting Douban generic silhouette placeholders
    /// and rewriting `img9.doubanio.com` -> `img3.doubanio.com` and `.webp` -> `.jpg`.
    public nonisolated static func normalizePortraitUrl(_ raw: String) -> String {
        var u = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !u.isEmpty else { return "" }
        if u.hasPrefix("//") { u = "https:\(u)" }
        let lower = u.lowercased()
        if lower.contains("celebrity-default")
            || lower.contains("personage-default")
            || lower.contains("user_normal.jpg")
            || lower.contains("default_avatar")
            || lower.contains("subject_default")
        {
            return ""
        }
        if lower.contains("doubanio.com") {
            u = u.replacingOccurrences(of: "img9.doubanio.com", with: "img3.doubanio.com")
            if u.hasPrefix("http://") {
                u = "https://" + u.dropFirst(7)
            }
            if u.lowercased().hasSuffix(".webp") {
                u = String(u.dropLast(5)) + ".jpg"
            }
        } else if lower.contains("bcebos.com") {
            if u.hasPrefix("http://") {
                u = "https://" + u.dropFirst(7)
            }
        }
        return u
    }

    /// Cleans Douban `/credits` `character` strings such as `"演员 Actor (饰 徐如林)"` -> `"饰 徐如林"`
    /// and `"总导演 General Director"` -> `"总导演"`.
    public nonisolated static func cleanDoubanCreditRole(_ rawRole: String, defaultRole: String) -> String {
        let trimmed = rawRole.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return defaultRole }

        if let parenMatch = trimmed.range(of: #"[\(（]\s*(?:饰演|饰|配音|配)\s*([^\)）]+)[\)）]"#, options: .regularExpression) {
            let inner = String(trimmed[parenMatch])
                .replacingOccurrences(of: #"^[\(（]\s*"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"[\)）]$"#, with: "", options: .regularExpression)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let sanitized = ActorProfileService.sanitizeChineseWorkRole(inner)
            if sanitized.hasPrefix("饰 ") || sanitized.hasPrefix("配音 ") {
                return sanitized
            }
        }

        var cleaned = trailingEnglishRoleRe.stringByReplacingMatches(
            in: trimmed,
            range: NSRange(location: 0, length: trimmed.utf16.count),
            withTemplate: ""
        )
        cleaned = cleaned
            .replacingOccurrences(of: #"\s+[A-Za-z][A-Za-z\s/&\-]*$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\b(?:Actor|Actress|Director|General Director|Writer|Producer|Voice|Self)\b"#, with: "", options: [.regularExpression, .caseInsensitive])
            .replacingOccurrences(of: #"\s{2,}"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)

        if cleaned.isEmpty { return defaultRole }
        if cleaned == "演员" { return "主演" }
        return cleaned
    }

    /// Parses BOTH current Douban Rexxar `items` format AND legacy grouped `credits` format.
    public nonisolated static func parseDoubanCreditsPayload(_ data: Data) -> [CastMember] {
        guard let decoded = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return []
        }
        var members: [CastMember] = []
        var seen = Set<String>()

        func addRawCeleb(_ raw: [String: Any], defaultRole: String) {
            let name = stringVal(raw["name"])
            guard !name.isEmpty, seen.insert(name).inserted else { return }

            var rawRole = stringVal(raw["character"])
            if rawRole.isEmpty, let roles = raw["roles"] as? [Any], let first = roles.first {
                rawRole = stringVal(first)
            }
            let role = cleanDoubanCreditRole(rawRole, defaultRole: defaultRole)

            var avatarUrl = ""
            if let avatarMap = raw["avatar"] as? [String: Any] {
                let large = stringVal(avatarMap["large"])
                let normal = stringVal(avatarMap["normal"])
                let small = stringVal(avatarMap["small"])
                avatarUrl = !large.isEmpty ? large : (!normal.isEmpty ? normal : small)
            } else {
                avatarUrl = stringVal(raw["cover_url"])
            }
            avatarUrl = normalizePortraitUrl(avatarUrl)
            var celebId = stringVal(raw["id"])
            if celebId.isEmpty, let uri = raw["uri"] as? String {
                if let lastSeg = uri.split(separator: "/").last {
                    let digits = lastSeg.filter(\.isNumber)
                    if !digits.isEmpty { celebId = String(digits) }
                }
            }
            members.append(
                CastMember(
                    name: name,
                    role: role,
                    avatarUrl: avatarUrl,
                    doubanCelebrityId: celebId
                )
            )
        }

        if let flatItems = decoded["items"] as? [[String: Any]] {
            for raw in flatItems {
                addRawCeleb(raw, defaultRole: "主演")
                if members.count >= 16 { break }
            }
        }

        if let grouped = decoded["credits"] as? [[String: Any]], members.count < 16 {
            for section in grouped {
                let sectionTitle = stringVal(section["title"])
                guard let celebs = section["celebrities"] as? [[String: Any]] else { continue }
                for raw in celebs {
                    addRawCeleb(raw, defaultRole: sectionTitle.isEmpty ? "主演" : sectionTitle)
                    if members.count >= 16 { break }
                }
                if members.count >= 16 { break }
            }
        }

        return members
    }

    /// Strict entertainment-industry verification for Baidu Baike `BaikeLemmaCardApi` payloads.
    /// Guarantees homonym government officials (`王新军` 宁夏水利厅厅长), academics, doctors, executives,
    /// athletes, and non-human works (`《吉赛尔》` 芭蕾舞剧) are NEVER accepted as actor/director portraits.
    public nonisolated static func isVerifiedEntertainmentBaikePayload(
        _ decoded: [String: Any],
        expectedName: String
    ) -> Bool {
        let cleanExpected = expectedName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanExpected.isEmpty else { return false }

        let lemmaTitle = ActorProfileService.cleanBaikeHtmlText(stringVal(decoded["title"]))
        guard lemmaTitle == cleanExpected else { return false }

        let desc = ActorProfileService.cleanBaikeHtmlText(stringVal(decoded["desc"]))
        let abstractText = ActorProfileService.cleanBaikeHtmlText(stringVal(decoded["abstract"]))
        let abstractIntro = String(abstractText.prefix(160))

        var occupationValues: [String] = []
        var hasWorksCard = false
        var hasBrokerageOrFilmSchool = false

        if let cards = decoded["card"] as? [[String: Any]] {
            for c in cards {
                let k = ActorProfileService.cleanBaikeHtmlText(stringVal(c["name"]))
                    .replacingOccurrences(of: "　", with: "")
                    .replacingOccurrences(of: " ", with: "")
                let vals = ((c["value"] as? [Any]) ?? [])
                    .map { ActorProfileService.cleanBaikeHtmlText(stringVal($0)) }
                    .filter { !$0.isEmpty }
                let joined = vals.joined(separator: " / ")
                guard !joined.isEmpty else { continue }

                if k.contains("职业") || k.contains("职务") || k.contains("身份") {
                    occupationValues.append(joined)
                }
                if k.contains("代表作品") || k.contains("主要作品") || k.contains("影视作品") {
                    hasWorksCard = true
                }
                if k.contains("经纪公司") {
                    hasBrokerageOrFilmSchool = true
                }
                if k.contains("毕业院校"),
                   ["电影", "戏剧", "艺术", "传媒", "音乐", "表演", "舞蹈"].contains(where: { joined.contains($0) })
                {
                    hasBrokerageOrFilmSchool = true
                }
            }
        }

        let primaryIdentityText = "\(desc) \(occupationValues.joined(separator: " ")) \(String(abstractIntro.prefix(72)))"
        let hasPositiveCueInIdentity = positiveEntertainmentCues.contains { primaryIdentityText.contains($0) }

        // Hard-reject any politician / government official / professor / doctor / corporate executive
        // when their primary identity is non-entertainment.
        for disqualifier in nonEntertainmentDisqualifiers {
            if desc.contains(disqualifier) && !hasPositiveCueInIdentity {
                return false
            }
            if occupationValues.contains(where: { $0.contains(disqualifier) }) && !hasPositiveCueInIdentity {
                return false
            }
            if abstractIntro.contains("现任") && abstractIntro.contains(disqualifier) && !hasPositiveCueInIdentity {
                return false
            }
        }

        // Reject non-person lemmas (e.g. ballet / movie / novel / song sharing a person's name)
        let nonPersonCues = ["芭蕾舞剧", "小说", "歌曲", "专辑", "电视剧", "动画", "漫画", "游戏角色", "虚拟角色"]
        if nonPersonCues.contains(where: { desc.contains($0) }) && !desc.contains("演员") && !desc.contains("导演") && !desc.contains("歌手") {
            return false
        }

        if hasPositiveCueInIdentity || hasBrokerageOrFilmSchool {
            return true
        }
        if hasWorksCard && ["饰演", "参演", "主演", "出演", "执导", "导演", "配音"].contains(where: { abstractText.contains($0) }) {
            return true
        }
        return false
    }

    /// Verifies image magic bytes for JPEG, PNG, WebP (`RIFF....WEBP`), or GIF.
    public nonisolated static func looksLikeImage(_ data: Data) -> Bool {
        guard data.count >= 16 else { return false }
        let b = [UInt8](data.prefix(12))
        if b[0] == 0xFF && b[1] == 0xD8 && b[2] == 0xFF { return true }
        if b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47 { return true }
        if b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46
            && b[8] == 0x57 && b[9] == 0x45 && b[10] == 0x42 && b[11] == 0x50
        {
            return true
        }
        if b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46 { return true }
        return false
    }

    // MARK: - Actor Public API

    /// Resolves cast and crew (directors + actors) with real verified entertainment portrait URLs.
    /// HARD Privacy Space fuse: when `isPrivate == true`, NEVER issues network requests
    /// and returns local parsed cast monograms only.
    public func fetchCast(
        title: String,
        year: String = "",
        rawActors: String = "",
        rawDirector: String = "",
        doubanId: String? = nil,
        tmdbApiKey: String = "",
        storage: IOSStorageManager = .shared,
        isPrivate: Bool = false
    ) async -> [CastMember] {
        let fallback = Self.buildCombinedSeedCast(rawDirector: rawDirector, rawActors: rawActors)
        if isPrivate {
            return fallback
        }

        let cleanTitle = Self.normalizeTitle(title)
        let cleanYear = year.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanDouban = (doubanId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTitle.isEmpty || !fallback.isEmpty || !cleanDouban.isEmpty else {
            return []
        }

        let wantMc = SeriesScraperService.isMotionComicText(title)
        let leadSig = fallback.prefix(5).map(\.name).joined(separator: ",")
        let cacheKey: String
        if !cleanDouban.isEmpty {
            cacheKey = "v2:douban:\(cleanDouban)|\(leadSig)"
        } else if !cleanTitle.isEmpty {
            cacheKey = "v2:\(cleanTitle)|\(cleanYear)|\(wantMc ? "mc" : "std")|\(leadSig)"
        } else {
            cacheKey = "v2:names:\(fallback.map(\.name).joined(separator: ","))"
        }

        if let hit = readCastCache(key: cacheKey),
           !hit.isEmpty,
           hit.contains(where: { !$0.avatarUrl.isEmpty })
        {
            return hit
        }

        if let pending = inflightCast[cacheKey] {
            return await pending.value
        }

        let photoSnapshot = actorPhotoValues
        let activeSession = self.session
        let effectiveTmdbKey = tmdbApiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? storage.tmdbApiKey()
            : tmdbApiKey
        let task = Task<[CastMember], Never> {
            await Self.performCastLookup(
                cleanTitle: cleanTitle,
                year: cleanYear,
                doubanId: cleanDouban,
                wantMotionComic: wantMc,
                fallback: fallback,
                cachedActorPhotos: photoSnapshot,
                tmdbApiKey: effectiveTmdbKey,
                storage: storage,
                session: activeSession
            )
        }
        inflightCast[cacheKey] = task
        let result = await task.value
        inflightCast.removeValue(forKey: cacheKey)

        if !result.isEmpty {
            for member in result where !member.avatarUrl.isEmpty {
                writeActorPhotoCache(name: member.name, url: member.avatarUrl, celebId: member.doubanCelebrityId)
            }
            if result.contains(where: { !$0.avatarUrl.isEmpty }) {
                writeCastCache(key: cacheKey, members: result)
            }
            return result
        }
        return fallback
    }

    /// Downloads and caches portrait bytes with TMDB mirror/DoH routing, Douban Referer + multi-CDN
    /// (`img3`/`img1`/`img2`) & `/l/ -> /m/` retry, and JPEG/PNG/WebP/GIF magic byte validation.
    public func fetchPortraitBytes(url: String) async -> Data? {
        let normalized = Self.normalizePortraitUrl(url)
        guard !normalized.isEmpty else { return nil }

        if let hit = readBytesCache(url: normalized) {
            return hit
        }
        if let pending = inflightBytes[normalized] {
            return await pending.value
        }

        let activeSession = self.session
        let task = Task<Data?, Never> {
            await Self.downloadPortraitBytes(url: normalized, session: activeSession)
        }
        inflightBytes[normalized] = task
        let data = await task.value
        inflightBytes.removeValue(forKey: normalized)

        if let valid = data, valid.count >= 256 {
            writeBytesCache(url: normalized, data: valid)
            return valid
        }
        return nil
    }

    public func clearCache() {
        castCacheOrder.removeAll()
        castCacheValues.removeAll()
        actorPhotoOrder.removeAll()
        actorPhotoValues.removeAll()
        bytesCacheOrder.removeAll()
        bytesCacheValues.removeAll()
    }

    // MARK: - LRU Cache Operations

    private func readCastCache(key: String) -> [CastMember]? {
        guard let v = castCacheValues[key] else { return nil }
        if let idx = castCacheOrder.firstIndex(of: key) {
            castCacheOrder.remove(at: idx)
            castCacheOrder.append(key)
        }
        return v
    }

    private func writeCastCache(key: String, members: [CastMember]) {
        if castCacheValues[key] != nil {
            if let idx = castCacheOrder.firstIndex(of: key) { castCacheOrder.remove(at: idx) }
        } else if castCacheOrder.count >= Self.maxCastCache, let oldest = castCacheOrder.first {
            castCacheOrder.removeFirst()
            castCacheValues.removeValue(forKey: oldest)
        }
        castCacheOrder.append(key)
        castCacheValues[key] = members
    }

    private func writeActorPhotoCache(name: String, url: String, celebId: String) {
        let key = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty, !url.isEmpty else { return }
        if actorPhotoValues[key] != nil {
            if let idx = actorPhotoOrder.firstIndex(of: key) { actorPhotoOrder.remove(at: idx) }
        } else if actorPhotoOrder.count >= Self.maxActorPhotoCache, let oldest = actorPhotoOrder.first {
            actorPhotoOrder.removeFirst()
            actorPhotoValues.removeValue(forKey: oldest)
        }
        actorPhotoOrder.append(key)
        actorPhotoValues[key] = (url: url, celebId: celebId)
    }

    private func readBytesCache(url: String) -> Data? {
        guard let v = bytesCacheValues[url] else { return nil }
        if let idx = bytesCacheOrder.firstIndex(of: url) {
            bytesCacheOrder.remove(at: idx)
            bytesCacheOrder.append(url)
        }
        return v
    }

    private func writeBytesCache(url: String, data: Data) {
        if bytesCacheValues[url] != nil {
            if let idx = bytesCacheOrder.firstIndex(of: url) { bytesCacheOrder.remove(at: idx) }
        } else if bytesCacheOrder.count >= Self.maxAvatarBytesCache, let oldest = bytesCacheOrder.first {
            bytesCacheOrder.removeFirst()
            bytesCacheValues.removeValue(forKey: oldest)
        }
        bytesCacheOrder.append(url)
        bytesCacheValues[url] = data
    }

    // MARK: - Nonisolated Cast & Individual Entertainment Portrait Cascade

    private nonisolated static func performCastLookup(
        cleanTitle: String,
        year: String,
        doubanId: String,
        wantMotionComic: Bool,
        fallback: [CastMember],
        cachedActorPhotos: [String: (url: String, celebId: String)],
        tmdbApiKey: String,
        storage: IOSStorageManager,
        session: URLSession
    ) async -> [CastMember] {
        let expectedPeopleNames = Set(fallback.map { $0.name.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })
        var doubanMembers: [CastMember] = []

        if !doubanId.isEmpty {
            doubanMembers = await fetchDoubanCreditsBothKinds(subjectId: doubanId, preferredKind: "tv", session: session)
        } else if !cleanTitle.isEmpty {
            let candidateSubjects = await lookupDoubanSubjectCandidates(
                title: cleanTitle,
                year: year,
                expectedPeopleNames: expectedPeopleNames,
                wantMotionComic: wantMotionComic,
                session: session
            )
            for candidate in candidateSubjects.prefix(3) {
                let fetched = await fetchDoubanCreditsBothKinds(
                    subjectId: candidate.id,
                    preferredKind: candidate.kind,
                    session: session
                )
                guard !fetched.isEmpty else { continue }
                // Cross-verify credits against CMS cast/director names when CMS supplied >= 2 names
                // so a same-titled foreign movie (e.g. 2011 French `突击` vs 2023 Chinese `突击`) is rejected!
                if expectedPeopleNames.count >= 2 {
                    let overlap = fetched.filter { expectedPeopleNames.contains($0.name) }.count
                    if overlap == 0 {
                        continue
                    }
                }
                doubanMembers = fetched
                break
            }
        }

        // Merge CMS directors/leads & Douban credits preserving verified portrait URLs and celebrity IDs.
        var merged: [CastMember] = []
        var byName: [String: Int] = [:]
        var localPhotos = cachedActorPhotos

        func upsert(_ member: CastMember) {
            let n = member.name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !n.isEmpty else { return }
            let cleanUrl = normalizePortraitUrl(member.avatarUrl)
            if !cleanUrl.isEmpty {
                let existingId = localPhotos[n]?.celebId ?? ""
                localPhotos[n] = (url: cleanUrl, celebId: member.doubanCelebrityId.isEmpty ? existingId : member.doubanCelebrityId)
            }
            if let existingIdx = byName[n] {
                var prev = merged[existingIdx]
                var mutated = false
                if prev.avatarUrl.isEmpty && !cleanUrl.isEmpty {
                    prev.avatarUrl = cleanUrl
                    mutated = true
                }
                if (prev.role == "主演" || prev.role.isEmpty) && !member.role.isEmpty && member.role != "主演" {
                    prev.role = member.role
                    mutated = true
                }
                if prev.doubanCelebrityId.isEmpty && !member.doubanCelebrityId.isEmpty {
                    prev.doubanCelebrityId = member.doubanCelebrityId
                    mutated = true
                }
                if mutated {
                    merged[existingIdx] = prev
                }
                return
            }
            guard merged.count < 16 else { return }
            byName[n] = merged.count
            let cachedEntry = localPhotos[n]
            merged.append(
                CastMember(
                    name: n,
                    role: member.role,
                    avatarUrl: !cleanUrl.isEmpty ? cleanUrl : (cachedEntry?.url ?? ""),
                    doubanCelebrityId: !member.doubanCelebrityId.isEmpty ? member.doubanCelebrityId : (cachedEntry?.celebId ?? "")
                )
            )
        }

        var doubanByName: [String: CastMember] = [:]
        for m in doubanMembers {
            let key = m.name.trimmingCharacters(in: .whitespacesAndNewlines)
            if doubanByName[key] == nil { doubanByName[key] = m }
        }
        // Preserve CMS billing order (directors first, then billed leads) enriched with Douban roles & avatars
        for raw in fallback {
            let key = raw.name.trimmingCharacters(in: .whitespacesAndNewlines)
            if var dbMatch = doubanByName[key] {
                if raw.role == "导演" && (dbMatch.role == "主演" || dbMatch.role.isEmpty) {
                    dbMatch.role = "导演"
                }
                upsert(dbMatch)
            } else {
                upsert(raw)
            }
        }
        for m in doubanMembers {
            upsert(m)
        }

        // Concurrent 3-tier verified entertainment backfill for ALL remaining cast & crew slots (up to 16)
        // missing an avatar:
        //   Tier 1: Douban Celebrity Suggest (`desktopUa` + `X-Requested-With: XMLHttpRequest`)
        //   Tier 2: TMDB Verified Person Search (`/3/search/person` entertainment department check)
        //   Tier 3: Strictly Entertainment-Verified Baidu Baike (`isVerifiedEntertainmentBaikePayload`)
        var missingIndices: [Int] = []
        for (idx, m) in merged.enumerated() where m.avatarUrl.isEmpty {
            missingIndices.append(idx)
            if missingIndices.count >= 16 { break }
        }
        if !missingIndices.isEmpty {
            let pairs = missingIndices.map { ($0, merged[$0].name, merged[$0].doubanCelebrityId) }
            let backfilled: [(Int, String, String)] = await withTaskGroup(of: (Int, String, String)?.self) { group in
                for (idx, personName, knownCelebId) in pairs {
                    group.addTask {
                        if let resolved = await resolveVerifiedEntertainmentPortrait(
                            personName: personName,
                            knownDoubanCelebrityId: knownCelebId,
                            tmdbApiKey: tmdbApiKey,
                            storage: storage,
                            session: session
                        ), !resolved.avatarUrl.isEmpty {
                            return (idx, resolved.avatarUrl, resolved.celebId)
                        }
                        return nil
                    }
                }
                var results: [(Int, String, String)] = []
                for await item in group {
                    if let item { results.append(item) }
                }
                return results
            }
            for (idx, photo, celebId) in backfilled {
                merged[idx].avatarUrl = photo
                if merged[idx].doubanCelebrityId.isEmpty && !celebId.isEmpty {
                    merged[idx].doubanCelebrityId = celebId
                }
            }
        }

        return merged
    }

    private nonisolated static func fetchDoubanCreditsBothKinds(
        subjectId: String,
        preferredKind: String,
        session: URLSession
    ) async -> [CastMember] {
        let primary = await fetchDoubanCredits(subjectId: subjectId, kind: preferredKind, session: session)
        if !primary.isEmpty {
            return primary
        }
        let altKind = (preferredKind == "tv") ? "movie" : "tv"
        return await fetchDoubanCredits(subjectId: subjectId, kind: altKind, session: session)
    }

    private nonisolated static func resolveVerifiedEntertainmentPortrait(
        personName: String,
        knownDoubanCelebrityId: String,
        tmdbApiKey: String,
        storage: IOSStorageManager,
        session: URLSession
    ) async -> (avatarUrl: String, celebId: String)? {
        let clean = personName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }

        // Tier 0: If Douban celebrity ID is already known (e.g. from `/credits` where Douban's list thumbnail
        // was placeholder), check `rexxar/api/v2/celebrity/{id}` cover directly.
        if !knownDoubanCelebrityId.isEmpty,
           let infoUrl = URL(string: "https://m.douban.com/rexxar/api/v2/celebrity/\(knownDoubanCelebrityId)"),
           let data = await getJsonData(url: infoUrl, referer: "https://m.douban.com/", useDesktopUa: false, session: session),
           let info = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        {
            var raw = ""
            if let cover = info["cover"] as? [String: Any], let large = cover["large"] as? [String: Any] {
                raw = stringVal(large["url"])
            }
            if raw.isEmpty, let coverImg = info["cover_img"] as? [String: Any] {
                raw = stringVal(coverImg["url"])
            }
            let norm = normalizePortraitUrl(raw)
            if !norm.isEmpty {
                return (norm, knownDoubanCelebrityId)
            }
        }

        // Tier 1: Douban Celebrity Suggest (`movie.douban.com/j/subject_suggest` with Desktop UA) —
        // 100% film/TV industry professionals, zero politicians/academics, and returns exact celebrity ID!
        if let doubanHit = await lookupDoubanCelebrityPortrait(personName: clean, session: session) {
            if !doubanHit.avatarUrl.isEmpty {
                return doubanHit
            }
        }

        // Tier 2: TMDB Verified Person Search (`/3/search/person` with entertainment department check)
        if let tmdbAvatar = await lookupTmdbPersonPortrait(
            personName: clean,
            apiKey: tmdbApiKey,
            storage: storage,
            session: session
        ), !tmdbAvatar.isEmpty {
            return (tmdbAvatar, knownDoubanCelebrityId)
        }

        // Tier 3: Strictly Entertainment-Verified Baidu Baike (`isVerifiedEntertainmentBaikePayload`)
        if let baikeAvatar = await lookupBaiduBaikePortrait(actorName: clean, session: session),
           !baikeAvatar.isEmpty
        {
            return (baikeAvatar, knownDoubanCelebrityId)
        }

        return nil
    }

    internal nonisolated static func lookupDoubanCelebrityPortrait(
        personName: String,
        session: URLSession
    ) async -> (avatarUrl: String, celebId: String)? {
        let encoded = encodeQueryParam(personName)
        guard let url = URL(string: "https://movie.douban.com/j/subject_suggest?q=\(encoded)"),
              let data = await getJsonData(
                  url: url,
                  referer: "https://movie.douban.com/",
                  useDesktopUa: true,
                  session: session
              ),
              let list = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]]
        else {
            return nil
        }

        for item in list {
            let type = stringVal(item["type"]).lowercased()
            guard type == "celebrity" else { continue }
            let title = stringVal(item["title"])
            guard title == personName else { continue }
            let cid = stringVal(item["id"])
            let img = normalizePortraitUrl(stringVal(item["img"]))
            if !img.isEmpty || !cid.isEmpty {
                return (img, cid)
            }
        }
        return nil
    }

    private nonisolated static func lookupTmdbPersonPortrait(
        personName: String,
        apiKey: String,
        storage: IOSStorageManager,
        session: URLSession
    ) async -> String? {
        let trimmedKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedKey.isEmpty else { return nil }
        let isBearer = trimmedKey.contains(".") && trimmedKey.count > 48
        let bearer: String? = isBearer ? trimmedKey : nil
        let keyQuery = isBearer ? "" : "&api_key=\(encodeQueryParam(trimmedKey))"

        let searchUrl = "https://api.themoviedb.org/3/search/person?query=\(encodeQueryParam(personName))&language=zh-CN&include_adult=false\(keyQuery)"
        guard let data = await TmdbNetworkCoordinator.shared.fetchApiData(
            urlString: searchUrl,
            bearerToken: bearer,
            session: session,
            storage: storage
        ),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let results = obj["results"] as? [[String: Any]]
        else {
            return nil
        }

        let validDepts: Set<String> = ["acting", "directing", "writing", "production", "creator", "sound", "camera", "art"]
        let imgBase = TmdbNetworkCoordinator.shared.effectiveImageBaseUrl(storage: storage)

        guard let matchedId = ActorProfileService.selectMatchingTmdbPersonId(from: results, targetActorName: personName),
              let candidate = results.first(where: { stringVal($0["id"]) == matchedId })
        else {
            return nil
        }
        let dept = stringVal(candidate["known_for_department"]).lowercased()
        if !dept.isEmpty && !validDepts.contains(dept) {
            return nil
        }
        let profilePath = stringVal(candidate["profile_path"])
        guard !profilePath.isEmpty else { return nil }
        return "\(imgBase)/t/p/w500\(profilePath)"
    }

    private nonisolated static func lookupDoubanSubjectCandidates(
        title: String,
        year: String,
        expectedPeopleNames: Set<String>,
        wantMotionComic: Bool,
        session: URLSession
    ) async -> [(id: String, kind: String)] {
        let searchQ = wantMotionComic ? "\(title) 动态漫画" : title
        let encodedQ = encodeQueryParam(searchQ)
        var candidates: [(id: String, kind: String, score: Int)] = []
        var seenIds = Set<String>()

        func addRanked(_ list: [(id: String, kind: String, score: Int)]) {
            for entry in list {
                if seenIds.insert(entry.id).inserted {
                    candidates.append(entry)
                }
            }
        }

        // Query Rexxar subjects search (includes full `card_subtitle` cast/director line!) and desktop
        // `subject_suggest` concurrently for maximum hit rate & cast-overlap disambiguation.
        let subjectsUrl = URL(string: "https://m.douban.com/rexxar/api/v2/search/subjects?type=movie&q=\(encodedQ)")
        let suggestUrl = URL(string: "https://movie.douban.com/j/subject_suggest?q=\(encodedQ)")
        let weixinUrl = URL(string: "https://m.douban.com/rexxar/api/v2/search/weixin?q=\(encodedQ)&count=10")

        async let subjectsDataTask: Data? = subjectsUrl != nil
            ? getJsonData(url: subjectsUrl!, referer: "https://m.douban.com/", useDesktopUa: false, session: session)
            : nil
        async let suggestDataTask: Data? = suggestUrl != nil
            ? getJsonData(url: suggestUrl!, referer: "https://movie.douban.com/", useDesktopUa: true, session: session)
            : nil

        let (subjectsData, suggestData) = await (subjectsDataTask, suggestDataTask)

        if let subjectsData = subjectsData,
           let decoded = try? JSONSerialization.jsonObject(with: subjectsData)
        {
            let items = extractRexxarSearchItems(decoded)
            addRanked(rankRexxarSubjects(
                items: items,
                title: title,
                year: year,
                expectedPeopleNames: expectedPeopleNames,
                wantMotionComic: wantMotionComic
            ))
        }

        if let suggestData = suggestData,
           let list = (try? JSONSerialization.jsonObject(with: suggestData)) as? [[String: Any]]
        {
            let normTarget = SeriesScraperService.normalizeWorkCoreTitle(title)
            for item in list {
                let type = stringVal(item["type"]).lowercased()
                guard type == "movie" || type == "tv" else { continue }
                let sid = stringVal(item["id"])
                let itemTitle = stringVal(item["title"])
                let subTitle = stringVal(item["sub_title"])
                let itemYear = stringVal(item["year"])
                guard !sid.isEmpty, !itemTitle.isEmpty else { continue }
                guard SeriesScraperService.isCompatibleWorkForm(
                    targetIsMotionComic: wantMotionComic,
                    candidateTitle: itemTitle,
                    candidateContext: subTitle
                ) else { continue }

                let normItem = SeriesScraperService.normalizeWorkCoreTitle(itemTitle)
                var score = 0
                if normItem == normTarget {
                    score = 110
                } else if normItem.contains(normTarget) || normTarget.contains(normItem) {
                    score = 70
                } else {
                    continue
                }
                if !year.isEmpty && !itemYear.isEmpty {
                    if itemYear == year {
                        score += 45
                    } else if let yA = Int(year), let yB = Int(itemYear), abs(yA - yB) >= 2 {
                        score -= 40
                    }
                }
                let ep = stringVal(item["episode"])
                let kind = (type == "tv" || !ep.isEmpty) ? "tv" : "movie"
                if seenIds.insert(sid).inserted {
                    candidates.append((sid, kind, score))
                } else if let idx = candidates.firstIndex(where: { $0.id == sid }) {
                    // Merge exact year bonus from `subject_suggest` into Rexxar candidate
                    if !year.isEmpty && itemYear == year {
                        candidates[idx].score += 30
                    }
                    if !ep.isEmpty {
                        candidates[idx].kind = "tv"
                    }
                }
            }
        }

        if candidates.isEmpty, let weixinUrl = weixinUrl,
           let wxData = await getJsonData(url: weixinUrl, referer: "https://m.douban.com/", useDesktopUa: false, session: session),
           let decoded = try? JSONSerialization.jsonObject(with: wxData)
        {
            let items = extractRexxarSearchItems(decoded)
            addRanked(rankRexxarSubjects(
                items: items,
                title: title,
                year: year,
                expectedPeopleNames: expectedPeopleNames,
                wantMotionComic: wantMotionComic
            ))
        }

        candidates.sort { $0.score > $1.score }
        return candidates.map { ($0.id, $0.kind) }
    }

    private nonisolated static func extractRexxarSearchItems(_ decoded: Any) -> [[String: Any]] {
        guard let map = decoded as? [String: Any] else { return [] }
        if let subjects = map["subjects"] as? [String: Any], let items = subjects["items"] as? [[String: Any]] {
            return items
        }
        return (map["items"] as? [[String: Any]]) ?? []
    }

    private nonisolated static func rankRexxarSubjects(
        items: [[String: Any]],
        title: String,
        year: String,
        expectedPeopleNames: Set<String>,
        wantMotionComic: Bool
    ) -> [(id: String, kind: String, score: Int)] {
        let normTarget = SeriesScraperService.normalizeWorkCoreTitle(title)
        guard !normTarget.isEmpty else { return [] }
        let targetYearNum = Int(year)
        var out: [(id: String, kind: String, score: Int)] = []

        for entry in items {
            let layout = stringVal(entry["layout"]).lowercased()
            if layout.contains("doulist") || layout.contains("chart") { continue }
            let target = (entry["target"] as? [String: Any]) ?? entry
            let type = (stringVal(entry["target_type"]).isEmpty ? stringVal(target["type"]) : stringVal(entry["target_type"])).lowercased()
            if !type.isEmpty && type != "movie" && type != "tv" { continue }
            let sid = stringVal(target["id"])
            let itemTitle = stringVal(target["title"])
            let itemYear = stringVal(target["year"])
            let cardSub = stringVal(target["card_subtitle"])
            guard !sid.isEmpty, !itemTitle.isEmpty else { continue }
            guard SeriesScraperService.isCompatibleWorkForm(
                targetIsMotionComic: wantMotionComic,
                candidateTitle: itemTitle,
                candidateContext: cardSub
            ) else { continue }

            let kind = (type == "tv") ? "tv" : "movie"
            let normItem = SeriesScraperService.normalizeWorkCoreTitle(itemTitle)
            guard !normItem.isEmpty else { continue }
            var score = 0
            if normItem == normTarget {
                score = 120
            } else if normItem.contains(normTarget) || normTarget.contains(normItem) {
                let targetHasDigit = digitRe.firstMatch(in: normTarget, range: NSRange(location: 0, length: normTarget.utf16.count)) != nil
                let itemHasDigit = digitRe.firstMatch(in: normItem, range: NSRange(location: 0, length: normItem.utf16.count)) != nil
                if normTarget.count >= 6 && normItem.count <= 4 && targetHasDigit && !itemHasDigit {
                    continue
                }
                score = 75
            } else {
                continue
            }

            if let ty = targetYearNum {
                let parsedItemYear: Int? = Int(itemYear) ?? {
                    if cardSub.count >= 4, let y = Int(cardSub.prefix(4)), (1900...2100).contains(y) {
                        return y
                    }
                    return nil
                }()
                if let iy = parsedItemYear {
                    let diff = abs(iy - ty)
                    if diff == 0 { score += 45 }
                    else if diff == 1 { score += 20 }
                    else { score -= 45 }
                }
            }

            // Score overlap between `card_subtitle` (`"中国大陆 / 剧情 / 王之 / 王阳 孙千"`) and expected CMS cast/directors!
            if !expectedPeopleNames.isEmpty && !cardSub.isEmpty {
                var matchedPeople = 0
                for person in expectedPeopleNames where cardSub.contains(person) {
                    matchedPeople += 1
                }
                if matchedPeople > 0 {
                    score += min(180, matchedPeople * 60)
                }
            }

            out.append((sid, kind, score))
        }
        out.sort { $0.score > $1.score }
        return out
    }

    private nonisolated static func fetchDoubanCredits(
        subjectId: String,
        kind: String,
        session: URLSession
    ) async -> [CastMember] {
        guard let url = URL(string: "https://m.douban.com/rexxar/api/v2/\(kind)/\(subjectId)/credits"),
              let data = await getJsonData(
                  url: url,
                  referer: "https://m.douban.com/movie/subject/\(subjectId)/",
                  useDesktopUa: false,
                  session: session
              )
        else { return [] }
        return parseDoubanCreditsPayload(data)
    }

    internal nonisolated static func lookupBaiduBaikePortrait(
        actorName: String,
        session: URLSession
    ) async -> String? {
        let clean = actorName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        let encodedKey = encodeQueryParam(clean)
        guard let url = URL(string: "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key=\(encodedKey)"),
              let data = await getJsonData(url: url, referer: "https://baike.baidu.com/", useDesktopUa: false, session: session),
              let decoded = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }

        guard isVerifiedEntertainmentBaikePayload(decoded, expectedName: clean) else {
            return nil
        }

        let image = stringVal(decoded["image"])
        guard !image.isEmpty else { return nil }
        let normalized = normalizePortraitUrl(image)
        return normalized.isEmpty ? nil : normalized
    }

    private nonisolated static func getJsonData(
        url: URL,
        referer: String,
        useDesktopUa: Bool,
        session: URLSession
    ) async -> Data? {
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 4.5)
        req.httpMethod = "GET"
        req.setValue(useDesktopUa ? desktopUa : mobileUa, forHTTPHeaderField: "User-Agent")
        req.setValue(referer, forHTTPHeaderField: "Referer")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if useDesktopUa {
            req.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        }
        if let host = url.host?.lowercased(), host.hasSuffix("douban.com") {
            req.setValue("bid=\(randomBid())", forHTTPHeaderField: "Cookie")
        }
        guard let (data, resp) = try? await session.marcoData(for: req),
              let http = resp as? HTTPURLResponse,
              (200...299).contains(http.statusCode)
        else {
            return nil
        }
        return data
    }

    private nonisolated static func downloadPortraitBytes(
        url: String,
        session: URLSession
    ) async -> Data? {
        let lowerUrl = url.lowercased()
        if lowerUrl.contains("image.tmdb.org") || lowerUrl.contains("themoviedb.org") {
            if let (data, resp) = await TmdbNetworkCoordinator.shared.fetchImageData(
                rawUrl: url,
                preferredSize: .card,
                session: session,
                storage: .shared
            ),
               (resp as? HTTPURLResponse).map({ (200...299).contains($0.statusCode) }) ?? true,
               data.count <= maxPortraitBytes,
               looksLikeImage(data)
            {
                return data
            }
            return nil
        }

        guard var comps = URLComponents(string: url),
              let scheme = comps.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              let host = comps.host?.lowercased(),
              !host.isEmpty
        else {
            return nil
        }

        var attempts: [(URL, [String: String])] = []
        if host.hasSuffix("doubanio.com") {
            comps.scheme = "https"
            if host == "img9.doubanio.com" {
                comps.host = "img3.doubanio.com"
            }
            if let primaryUrl = comps.url {
                attempts.append((
                    primaryUrl,
                    [
                        "User-Agent": desktopUa,
                        "Referer": "https://movie.douban.com/",
                        "Cookie": "bid=\(randomBid())",
                        "Accept": "image/webp,image/apng,image/*,*/*;q=0.8",
                    ]
                ))
            }
            for fallbackHost in ["img3.doubanio.com", "img1.doubanio.com", "img2.doubanio.com"] where fallbackHost != comps.host {
                var retryComps = comps
                retryComps.host = fallbackHost
                if let retryUrl = retryComps.url {
                    attempts.append((
                        retryUrl,
                        [
                            "User-Agent": mobileUa,
                            "Referer": "https://m.douban.com/",
                            "Accept": "image/*,*/*;q=0.8",
                        ]
                    ))
                }
            }
        } else if host.hasSuffix("bcebos.com") {
            comps.scheme = "https"
            if let primaryUrl = comps.url {
                attempts.append((
                    primaryUrl,
                    [
                        "User-Agent": mobileUa,
                        "Referer": "https://baike.baidu.com/",
                        "Accept": "image/webp,image/jpeg,image/png,image/*,*/*;q=0.8",
                    ]
                ))
            }
            if comps.query != nil {
                var cleanComps = comps
                cleanComps.query = nil
                if let cleanUrl = cleanComps.url {
                    attempts.append((
                        cleanUrl,
                        [
                            "User-Agent": mobileUa,
                            "Referer": "https://baike.baidu.com/",
                            "Accept": "image/jpeg,image/png,image/*,*/*;q=0.8",
                        ]
                    ))
                }
            }
        } else if let directUrl = comps.url {
            attempts.append((
                directUrl,
                [
                    "User-Agent": mobileUa,
                    "Accept": "image/*,*/*;q=0.8",
                ]
            ))
        }

        for (attemptUrl, headers) in attempts {
            var req = URLRequest(url: attemptUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 5)
            req.httpMethod = "GET"
            for (k, v) in headers {
                req.setValue(v, forHTTPHeaderField: k)
            }
            guard let (data, resp) = try? await session.marcoData(for: req),
                  let http = resp as? HTTPURLResponse,
                  (200...299).contains(http.statusCode),
                  data.count <= maxPortraitBytes,
                  looksLikeImage(data)
            else {
                continue
            }
            return data
        }
        return nil
    }

    // MARK: - Formatting Helpers

    private nonisolated static func normalizeTitle(_ raw: String) -> String {
        let cleaned = SeriesScraperService.cleanSearchTitle(raw)
        if !cleaned.isEmpty { return cleaned }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return multiSpaceRe.stringByReplacingMatches(
            in: trimmed,
            range: NSRange(location: 0, length: trimmed.utf16.count),
            withTemplate: " "
        )
    }

    private nonisolated static func randomBid() -> String {
        let chars = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
        var rng = SystemRandomNumberGenerator()
        var out = ""
        out.reserveCapacity(11)
        for _ in 0..<11 {
            out.append(chars[Int.random(in: 0..<chars.count, using: &rng)])
        }
        return out
    }

    private nonisolated static func encodeQueryParam(_ value: String) -> String {
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&+=?#/")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    private nonisolated static func stringVal(_ raw: Any?) -> String {
        guard let raw = raw, !(raw is NSNull) else { return "" }
        if let s = raw as? String { return s.trimmingCharacters(in: .whitespacesAndNewlines) }
        if let n = raw as? NSNumber { return n.stringValue }
        return ""
    }
}
