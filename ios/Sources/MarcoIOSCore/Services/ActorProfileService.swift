// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Actor Profile Library Service (Official HD Portraits, Chinese Pinyin/Role Sanitizer & Rich Bio)

import Foundation

public enum ActorWorksSortOrder: String, CaseIterable, Sendable {
    case releaseDate = "date"
    case popularity = "hot"
    case rating = "rating"

    public var title: String {
        switch self {
        case .releaseDate: return "时间"
        case .popularity: return "热度"
        case .rating: return "评分"
        }
    }
}

public struct ActorHeroPhoto: Equatable, Hashable, Identifiable, Sendable {
    public var id: String { url }
    public let url: String
    public let width: Int
    public let height: Int
    public let source: String
    public let qualityRankBonus: Double

    public init(
        url: String,
        width: Int = 0,
        height: Int = 0,
        source: String = "portrait",
        qualityRankBonus: Double = 0
    ) {
        self.url = url
        self.width = max(0, width)
        self.height = max(0, height)
        self.source = source
        self.qualityRankBonus = qualityRankBonus
    }

    public var isOfficialStudio: Bool {
        source == "tmdb-profile"
            || source == "douban-official"
            || source == "douban-avatar"
            || source == "baike-official"
            || source == "baike"
    }

    public var aspectRatio: Double {
        guard width > 0, height > 0 else {
            return source.contains("tagged") || source.contains("still") ? 1.778 : 0.667
        }
        return Double(width) / Double(height)
    }

    public var pixelCount: Int {
        width * height
    }

    public var isLandscape: Bool {
        aspectRatio >= 1.08
    }
}

public enum ActorWorkCategory: String, Codable, CaseIterable, Sendable {
    case movie = "movie"
    case series = "series"
    case variety = "variety"

    public var displayTitle: String {
        switch self {
        case .movie: return "电影"
        case .series: return "剧集"
        case .variety: return "综艺"
        }
    }
}

public struct ActorFilmographyItem: Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let title: String
    public let subtitleRole: String
    public let posterUrl: String
    public let year: String
    public let releaseDate: String
    public let popularity: Double
    public let rating: Double
    public let mediaType: String
    public let workCategory: ActorWorkCategory
    public let countryArea: String
    public let matchedLocalVideo: CmsVideo?

    public init(
        id: String,
        title: String,
        subtitleRole: String = "",
        posterUrl: String = "",
        year: String = "",
        releaseDate: String = "",
        popularity: Double = 0,
        rating: Double = 0,
        mediaType: String = "movie",
        workCategory: ActorWorkCategory? = nil,
        countryArea: String = "",
        matchedLocalVideo: CmsVideo? = nil
    ) {
        self.id = id
        self.title = title
        self.subtitleRole = subtitleRole
        self.posterUrl = posterUrl
        self.year = year
        self.releaseDate = releaseDate
        self.popularity = popularity
        self.rating = rating
        self.mediaType = mediaType
        self.workCategory = workCategory ?? ActorProfileService.inferWorkCategory(
            mediaType: mediaType,
            title: title,
            rawRole: subtitleRole
        )
        self.countryArea = countryArea
        self.matchedLocalVideo = matchedLocalVideo
    }

    public var formattedCardSubtitle: String {
        ActorProfileService.formatWorkCardSubtitle(
            category: workCategory,
            rawRole: subtitleRole
        )
    }
}

public struct ActorProfileDetail: Equatable, Sendable {
    public let actorName: String
    public let foreignName: String
    public let profession: String
    public let birthday: String
    public let birthplace: String
    public let constellation: String
    public let height: String
    public let weight: String
    public let measurements: String
    public let bloodType: String
    public let mbti: String
    public let almaMater: String
    public let biography: String
    public let avatarUrl: String
    public let heroPhotos: [ActorHeroPhoto]
    public let works: [ActorFilmographyItem]

    public init(
        actorName: String,
        foreignName: String = "",
        profession: String = "",
        birthday: String = "",
        birthplace: String = "",
        constellation: String = "",
        height: String = "",
        weight: String = "",
        measurements: String = "",
        bloodType: String = "",
        mbti: String = "",
        almaMater: String = "",
        biography: String = "",
        avatarUrl: String = "",
        heroPhotos: [ActorHeroPhoto] = [],
        works: [ActorFilmographyItem] = []
    ) {
        self.actorName = actorName
        self.foreignName = foreignName
        self.profession = profession
        self.birthday = birthday
        self.birthplace = birthplace
        self.constellation = constellation.isEmpty
            ? ActorProfileService.inferConstellation(fromBirthday: birthday)
            : constellation
        self.height = height
        self.weight = weight
        self.measurements = measurements
        self.bloodType = bloodType
        self.mbti = mbti
        self.almaMater = almaMater
        self.biography = biography
        self.avatarUrl = avatarUrl
        self.heroPhotos = heroPhotos
        self.works = works
    }
}

/// Aggregates official HD actor studio portraits, widescreen character stills, rich personal attributes
/// (height, weight, measurements, blood type, constellation, MBTI, alma mater), full Chinese biography,
/// and Chinese-character-role filmography across Douban Rexxar + Elessar, TMDB (`find/{imdb}` + `person`),
/// Baidu Baike OpenAPI, 360 Baike, and local active catalogs — with a strict Privacy Space fuse.
public actor ActorProfileService {
    public static let shared = ActorProfileService()

    private static let mobileUa =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    private static let desktopUa =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private static let maxProfileCache = 80
    private static let maxHeroImageBytes = 14 * 1024 * 1024

    private static let compoundChineseSurnames: [String: String] = [
        "欧阳": "Ouyang", "太史": "Taishi", "端木": "Duanmu", "上官": "Shangguan",
        "司马": "Sima", "东方": "Dongfang", "独孤": "Dugu", "南宫": "Nangong",
        "万俟": "Moqi", "闻人": "Wenren", "夏侯": "Xiahou", "诸葛": "Zhuge",
        "尉迟": "Yuchi", "公羊": "Gongyang", "赫连": "Helian", "澹台": "Tantai",
        "皇甫": "Huangfu", "宗政": "Zongzheng", "濮阳": "Puyang", "公冶": "Gongye",
        "太叔": "Taishu", "申屠": "Shentu", "公孙": "Gongsun", "慕容": "Murong",
        "仲孙": "Zhongsun", "钟离": "Zhongli", "长孙": "Zhangsun", "宇文": "Yuwen",
        "司徒": "Situ", "鲜于": "Xianyu", "司空": "Sikong", "闾丘": "Lvqiu",
        "轩辕": "Xuanyuan", "令狐": "Linghu", "百里": "Baili", "呼延": "Huyan",
        "东郭": "Dongguo", "西门": "Ximen", "拓跋": "Tuoba", "南荣": "Nanrong",
    ]

    private static let polyphonicChineseSurnames: [Character: String] = [
        "单": "Shan", "仇": "Qiu", "区": "Ou", "查": "Zha", "解": "Xie",
        "朴": "Piao", "曾": "Zeng", "任": "Ren", "沈": "Shen", "华": "Hua",
        "乐": "Yue", "盖": "Ge", "纪": "Ji", "折": "She", "佘": "She",
        "阚": "Kan", "翟": "Zhai", "覃": "Qin", "员": "Yun", "种": "Chong",
        "繁": "Po", "秘": "Bi", "燕": "Yan", "尉": "Yu", "柏": "Bai",
        "宿": "Su", "缪": "Miao", "那": "Na", "隗": "Kui", "晁": "Chao",
    ]

    private static let mainlandLocationKeywords: [String] = [
        "中国大陆", "中国内地", "内地", "大陆", "汉族",
        "北京", "上海", "天津", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江",
        "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南",
        "广东", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海",
        "内蒙古", "广西", "西藏", "宁夏", "新疆",
        "沈阳", "大连", "长春", "哈尔滨", "南京", "苏州", "无锡", "杭州", "宁波",
        "温州", "合肥", "福州", "厦门", "南昌", "济南", "青岛", "烟台", "郑州",
        "武汉", "长沙", "广州", "深圳", "珠海", "成都", "绵阳", "贵阳", "昆明",
        "西安", "兰州", "西宁", "银川", "乌鲁木齐",
    ]

    private static let nonMainlandLocationKeywords: [String] = [
        "香港", "澳门", "台湾", "台北", "高雄", "新北", "台中", "台南", "基隆", "新竹",
        "韩国", "首尔", "汉城", "釜山", "仁川", "大邱", "京畿道", "忠清",
        "日本", "东京", "大阪", "京都", "北海道", "冲绳", "神奈川", "福冈",
        "美国", "英国", "法国", "德国", "加拿大", "澳大利亚", "俄罗斯", "意大利",
        "西班牙", "泰国", "曼谷", "新加坡", "马来西亚", "印度", "越南", "菲律宾",
        "瑞典", "挪威", "丹麦", "荷兰", "比利时", "瑞士", "奥地利", "爱尔兰",
        "新西兰", "巴西", "墨西哥", "阿根廷", "以色列", "土耳其", "伊朗",
    ]

    private let session: URLSession
    private var profileCacheOrder: [String] = []
    private var profileCacheValues: [String: ActorProfileDetail] = [:]
    private var lastShownHeroByActor: [String: String] = [:]
    private var shownHeroHistoryByActor: [String: [String]] = [:]
    private var heroBytesCacheOrder: [String] = []
    private var heroBytesCacheValues: [String: Data] = [:]

    public init(session: URLSession? = nil) {
        if let custom = session {
            self.session = custom
        } else {
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 6
            cfg.timeoutIntervalForResource = 14
            cfg.httpShouldSetCookies = false
            cfg.httpMaximumConnectionsPerHost = 10
            self.session = URLSession(configuration: cfg)
        }
    }

    // MARK: - 1. Mainland Chinese Name Pinyin & Subtitle Formatter

    /// Converts a Chinese personal name into standard Chinese-order Hanyu Pinyin (`Surname Givenname`,
    /// e.g. `"杨昆"` -> `"Yang Kun"`, `"张云龙"` -> `"Zhang Yunlong"`, `"欧阳娜娜"` -> `"Ouyang Nana"`),
    /// never Western inverted English order (`"Kun Yang"`).
    public nonisolated static func chineseNameToStandardPinyin(
        _ chineseName: String,
        hintForeignName: String = ""
    ) -> String {
        let clean = chineseName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isPureChinesePersonalName(clean) else { return clean }

        let chars = Array(clean)
        guard chars.count >= 2 else {
            return transliterateSingleCharacter(chars.first ?? " ")
        }

        let surnameCharCount: Int
        let computedSurname: String
        let prefix2 = String(chars.prefix(2))
        if chars.count >= 3, let comp = compoundChineseSurnames[prefix2] {
            surnameCharCount = 2
            computedSurname = comp
        } else {
            surnameCharCount = 1
            if let poly = polyphonicChineseSurnames[chars[0]] {
                computedSurname = poly
            } else {
                computedSurname = capitalizeAsciiWord(transliterateSingleCharacter(chars[0]))
            }
        }

        let givenChars = Array(chars.dropFirst(surnameCharCount))
        let computedGivenSyllables = givenChars.map { transliterateSingleCharacter($0).lowercased() }.filter { !$0.isEmpty }
        let computedGiven = capitalizeAsciiWord(computedGivenSyllables.joined())
        guard !computedSurname.isEmpty, !computedGiven.isEmpty else {
            return clean
        }

        // If `hintForeignName` is a pure inverted pinyin of the exact same syllables (e.g. `"Kun Yang"`,
        // `"Shu Pu"`, `"Yunlong Zhang"`, `"Yun Long Zhang"`), flip to `Surname Given` so any special
        // polyphonic syllable spelling is preserved while enforcing Chinese character order!
        let defaultIcuSurname = surnameCharCount == 1
            ? capitalizeAsciiWord(transliterateSingleCharacter(chars[0]))
            : computedSurname
        let hintTokens = extractPureAsciiWords(from: firstPrimaryAliasSegment(hintForeignName))
        if hintTokens.count >= 2 {
            let lastTok = capitalizeAsciiWord(hintTokens.last!)
            let firstTok = capitalizeAsciiWord(hintTokens.first!)
            let matchesSurnameAtEnd = lastTok.caseInsensitiveCompare(computedSurname) == .orderedSame
                || lastTok.caseInsensitiveCompare(defaultIcuSurname) == .orderedSame
            let matchesSurnameAtStart = firstTok.caseInsensitiveCompare(computedSurname) == .orderedSame
                || firstTok.caseInsensitiveCompare(defaultIcuSurname) == .orderedSame

            if matchesSurnameAtEnd && !matchesSurnameAtStart {
                let rawGivenJoined = hintTokens.dropLast().map { $0.lowercased() }.joined()
                if isPlausiblePinyinWord(rawGivenJoined, expectedCharacterCount: givenChars.count) {
                    return "\(lastTok) \(capitalizeAsciiWord(rawGivenJoined))"
                }
            } else if matchesSurnameAtStart {
                let rawGivenJoined = hintTokens.dropFirst().map { $0.lowercased() }.joined()
                if rawGivenJoined.caseInsensitiveCompare(computedGiven) == .orderedSame {
                    return "\(computedSurname) \(computedGiven)"
                }
            }
        }

        return "\(computedSurname) \(computedGiven)"
    }

    /// Determines whether an actor is from Mainland China so their Latin subtitle uses Chinese-order
    /// Hanyu Pinyin (`Yang Kun` / `Zhang Yunlong`) rather than Western inverted order (`Kun Yang`).
    public nonisolated static func isMainlandChineseActor(
        actorName: String,
        rawForeignName: String = "",
        nationality: String = "",
        birthplace: String = "",
        biography: String = ""
    ) -> Bool {
        let cleanName = actorName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isPureChinesePersonalName(cleanName), cleanName.count >= 2, cleanName.count <= 5 else {
            return false
        }

        let originMeta = "\(nationality) \(birthplace)"
        for marker in nonMainlandLocationKeywords {
            if originMeta.contains(marker) {
                return false
            }
        }

        let bioIntro = String(biography.prefix(64))
        for marker in nonMainlandLocationKeywords {
            if bioIntro.contains("\(marker)女")
                || bioIntro.contains("\(marker)男")
                || bioIntro.contains("\(marker)演员")
                || bioIntro.contains("\(marker)歌手")
                || bioIntro.contains("出生于\(marker)")
                || bioIntro.contains("生于\(marker)")
                || bioIntro.contains("中国\(marker)")
            {
                return false
            }
        }

        for marker in mainlandLocationKeywords {
            if originMeta.contains(marker) || bioIntro.contains(marker) {
                return true
            }
        }
        if originMeta.contains("中国") {
            return true
        }

        // If origin metadata is absent, check whether rawForeignName has Hangul/Kana (non-Mainland)
        // or is an inverted Chinese pinyin permutation (Mainland default).
        if containsHangulOrKana(rawForeignName) {
            return false
        }
        if originMeta.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            let tokens = extractPureAsciiWords(from: firstPrimaryAliasSegment(rawForeignName))
            if tokens.isEmpty {
                return true
            }
            let expectedPinyin = chineseNameToStandardPinyin(cleanName)
            let expectedParts = expectedPinyin.lowercased().split(separator: " ").map(String.init)
            let joinedTokens = Set(tokens.map { $0.lowercased() })
            if expectedParts.count == 2 && joinedTokens == Set(expectedParts) {
                return true
            }
        }
        return false
    }

    /// Formats the subtitle line shown directly beneath the actor's large Chinese name in the Hero header:
    /// - Mainland Chinese actors: always Chinese-order Hanyu Pinyin (`"Yang Kun"`, `"Zhang Yunlong"`).
    /// - Non-Mainland / international actors: cleans Douban `(本名)` / `(昵称)` noise into concise primary aliases.
    public nonisolated static func formatActorSubtitleName(
        actorName: String,
        rawForeignName: String,
        nationality: String = "",
        birthplace: String = "",
        biography: String = ""
    ) -> String {
        if isMainlandChineseActor(
            actorName: actorName,
            rawForeignName: rawForeignName,
            nationality: nationality,
            birthplace: birthplace,
            biography: biography
        ) {
            return chineseNameToStandardPinyin(actorName, hintForeignName: rawForeignName)
        }

        let cleaned = cleanNonMainlandAliasList(rawForeignName, actorName: actorName)
        if !cleaned.isEmpty {
            return cleaned
        }
        if isPureChinesePersonalName(actorName), rawForeignName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
           nationality.isEmpty, birthplace.isEmpty
        {
            return chineseNameToStandardPinyin(actorName)
        }
        return rawForeignName.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public nonisolated static func displaySubtitle(for detail: ActorProfileDetail) -> String {
        formatActorSubtitleName(
            actorName: detail.actorName,
            rawForeignName: detail.foreignName,
            birthplace: detail.birthplace,
            biography: detail.biography
        )
    }

    // MARK: - 2. Pure-Chinese Filmography Character Role Sanitizer

    /// Sanitizes any work credit role/character string so `饰 xxx` ONLY displays Chinese character names
    /// (e.g. `"演员 (饰 汪可)"` -> `"饰 汪可"`, `"饰 孙悟空 / Monkey King"` -> `"饰 孙悟空"`),
    /// and NEVER displays Romanized Pinyin (`"饰 Wang Xudong"`), English, Korean Hangul, or Japanese Kana.
    public nonisolated static func sanitizeChineseWorkRole(
        _ rawRole: String,
        isCrew: Bool = false
    ) -> String {
        let trimmed = rawRole.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return isCrew ? "主创" : "主演"
        }

        let lower = trimmed.lowercased()
        if isCrew {
            if lower == "director" || trimmed.contains("导演") { return "导演" }
            if lower == "writer" || lower == "screenplay" || trimmed.contains("编剧") { return "编剧" }
            if lower == "producer" || trimmed.contains("制片") { return "制片人" }
        }

        // Self / reality-show guest appearances
        if trimmed.contains("- 自己")
            || trimmed == "自己"
            || trimmed == "本人"
            || lower == "self"
            || lower.hasPrefix("self ")
            || lower.hasPrefix("self-")
            || lower.contains("himself")
            || lower.contains("herself")
        {
            return "本人"
        }

        // Extract inner role from Douban's `"演员 (饰 汪可)"` / `"配音 (配 哪吒)"`
        var working = trimmed
        var isVoice = trimmed.contains("配音") || lower.contains("(voice)") || lower.contains("（voice）")

        if let parenMatch = working.range(of: #"[\(（]\s*(?:饰演|饰|配音|配)\s*([^\)）]+)[\)）]"#, options: .regularExpression) {
            let innerSlice = String(working[parenMatch])
            if innerSlice.contains("配") && !innerSlice.contains("饰") {
                isVoice = true
            }
            working = innerSlice
                .replacingOccurrences(of: #"^[\(（]\s*(?:饰演|饰|配音|配)\s*"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"[\)）]$"#, with: "", options: .regularExpression)
                .trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            if working == "演员" || working == "主演" || working == "参演作品" {
                return "主演"
            }
            if working == "导演" { return "导演" }
            if working == "编剧" { return "编剧" }
            if working == "制片人" || working == "制片" { return "制片人" }
            if working == "配音" { return "配音" }

            working = working
                .replacingOccurrences(of: #"^(?:演员|主演)?\s*(?:饰演|饰|扮演)\s*"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"^配音\s*"#, with: "", options: .regularExpression)
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }

        // Strip parenthetical annotations that lack Chinese Han characters (e.g. `(voice)`, `(Cheng Dieyi)`, `(uncredited)`)
        working = stripNonChineseParentheticals(working)

        // Split multi-role strings (`/` or `,`) and retain ONLY valid Chinese character names
        let rawSegments = working
            .components(separatedBy: CharacterSet(charactersIn: "/,，、;；"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        var validChineseNames: [String] = []
        var seenNames = Set<String>()
        for seg in rawSegments {
            // Reject any segment containing Korean Hangul or Japanese Kana
            guard !containsHangulOrKana(seg) else { continue }
            // Strip multi-letter Latin words (Pinyin / English), leftover empty brackets, and narrative rank prefixes (`演女主角`, `男一号`, etc.)
            var cleanedSeg = seg
                .replacingOccurrences(of: #"[A-Za-z]{2,}(?:['\-][A-Za-z]+)*"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"[\(（\[【]\s*[\)）\]】]"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"\s{2,}"#, with: " ", options: .regularExpression)
                .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "-·:：\"'“”‘’")))
            cleanedSeg = stripRoleDescriptorPrefixes(cleanedSeg)

            guard containsCjk(cleanedSeg), !containsForeignNonCjkAlphabet(cleanedSeg) else {
                continue
            }
            if cleanedSeg == "自己" || cleanedSeg == "本人" {
                return "本人"
            }
            if [
                "演员", "主演", "配角", "客串", "友情客串", "特别客串", "特别出演", "友情出演",
                "群演", "男主角", "女主角", "主角", "男一号", "女一号", "男二号", "女二号",
                "男主", "女主", "未知", "待定", "暂无",
            ].contains(cleanedSeg) {
                continue
            }
            if !cleanedSeg.isEmpty, cleanedSeg.count <= 16, seenNames.insert(cleanedSeg).inserted {
                validChineseNames.append(cleanedSeg)
            }
            if validChineseNames.count >= 2 { break }
        }

        guard !validChineseNames.isEmpty else {
            return isVoice ? "配音" : "主演"
        }
        let joined = validChineseNames.joined(separator: " / ")
        return isVoice ? "配音 \(joined)" : "饰 \(joined)"
    }

    private static let roleRankAndNarrativePrefixes: [String] = [
        "在剧中饰演", "在片中饰演", "在剧中扮演", "在片中扮演", "剧中饰演", "片中饰演", "剧中扮演", "片中扮演",
        "中饰演", "中扮演", "饰演", "扮演",
        "演第一女主角", "演第一男主角", "演女主角", "演男主角", "演女一号", "演男一号", "演女二号", "演男二号",
        "演女主人公", "演男主人公", "演主人公", "演女主", "演男主",
        "第一女主角", "第一男主角", "女一号", "男一号", "女二号", "男二号",
        "女主角", "男主角", "女主人公", "男主人公", "主人公", "女主", "男主",
        "领衔主演", "特别出演", "友情出演", "特邀出演", "反派角色", "重要角色", "主要角色", "灵魂人物", "核心人物",
    ]

    /// Strips narrative verb/rank prefixes (`"演女主角窦缕美"` -> `"窦缕美"`, `"饰演男一号池翔一角"` -> `"池翔"`, `"女主角“窦缕美”"` -> `"窦缕美"`).
    internal nonisolated static func stripRoleDescriptorPrefixes(_ raw: String) -> String {
        var s = raw.trimmingCharacters(
            in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "-·:：\"'“”‘’"))
        )
        guard !s.isEmpty else { return "" }
        if s.hasSuffix("一角") && s.count > 2 {
            s = String(s.dropLast(2)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if let qMatch = s.range(of: #"[“"「]([\u4e00-\u9fff·]{2,8})[”"」]"#, options: .regularExpression) {
            let inner = String(s[qMatch]).trimmingCharacters(in: CharacterSet(charactersIn: "“”\"「」"))
            if inner.count >= 2 {
                return inner
            }
        }
        var changed = true
        while changed {
            changed = false
            for prefix in roleRankAndNarrativePrefixes {
                if s.hasPrefix(prefix) && s.count > prefix.count + 1 {
                    s = String(s.dropFirst(prefix.count)).trimmingCharacters(
                        in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "-·:：\"'“”‘’"))
                    )
                    changed = true
                    break
                }
            }
        }
        if (s.hasPrefix("演") || s.hasPrefix("饰")) && s.count >= 4 {
            let tail = String(s.dropFirst())
            for prefix in ["女主角", "男主角", "女一号", "男一号", "女主", "男主"]
            where tail.hasPrefix(prefix) && tail.count > prefix.count + 1 {
                return String(tail.dropFirst(prefix.count))
            }
        }
        return s
    }

    private static let unambiguousGalaAndCeremonyTitleKeywords: [String] = [
        "春节联欢晚会", "我要上春晚", "直通春晚", "央视春晚", "卫视春晚", "网络春晚", "喜剧春晚",
        "少儿春晚", "戏曲春晚", "元宵晚会", "元宵喜乐会", "中秋晚会",
        "跨年晚会", "跨年演唱会", "跨年盛典", "百花迎春", "毕业歌会", "网络视听盛典",
        "微博之夜", "微博视界大会", "微博电影之夜", "尖叫之夜", "星光大赏",
        "品质盛典", "国剧盛典", "影视盛典", "颁奖典礼", "颁奖盛典", "颁奖晚会", "红毯盛典",
        "演技大赏", "演艺大赏", "歌谣大战", "歌谣大祝祭", "歌谣大祭典",
        "百想艺术大赏", "青龙电影奖", "大钟奖",
    ]

    private static let varietyCategoryKeywords: [String] = [
        "真人秀", "脱口秀", "选秀", "综艺", "访谈", "歌舞晚会", "游戏秀", "reality", "variety", "talk show",
    ]

    /// Classifies an actor's work into `.movie` (`电影`), `.series` (`剧集`), or `.variety` (`综艺`).
    public nonisolated static func inferWorkCategory(
        mediaType: String,
        title: String = "",
        rawRole: String = "",
        genres: [String] = [],
        tmdbGenreIds: [Int] = [],
        cardSubtitle: String = "",
        typeName: String = ""
    ) -> ActorWorkCategory {
        let lowerMedia = mediaType.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let combinedMeta = "\(genres.joined(separator: " ")) \(cardSubtitle) \(typeName)".lowercased()
        let isDocumentary = combinedMeta.contains("纪录")
            || combinedMeta.contains("documentary")
            || tmdbGenreIds.contains(99)

        if tmdbGenreIds.contains(10764) || tmdbGenreIds.contains(10767) {
            return .variety
        }
        if varietyCategoryKeywords.contains(where: { combinedMeta.contains($0) }) {
            return .variety
        }

        let cleanRole = sanitizeChineseWorkRole(rawRole)
        if (lowerMedia == "tv" || lowerMedia == "series" || lowerMedia == "variety") && !isDocumentary {
            if cleanRole == "本人" || rawRole.contains("嘉宾") || rawRole.contains("主持") {
                return .variety
            }
        }
        if lowerMedia == "variety" {
            return .variety
        }

        let cleanType = typeName.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleanType.contains("综艺") || cleanType.contains("真人秀") {
            return .variety
        }
        if cleanType.contains("剧") || cleanType.contains("动漫") || cleanType.contains("番") {
            return .series
        }
        if cleanType.contains("电影") || cleanType.contains("影片") {
            return .movie
        }
        if lowerMedia == "tv" || lowerMedia == "series" {
            return .series
        }
        return .movie
    }

    /// Formats the subtitle under each work poster card strictly as:
    /// - Variety (`综艺`): ALWAYS `"综艺 · 本人"`
    /// - Movie (`电影`) / Series (`剧集`): `"电影 · 饰 xxx"` / `"剧集 · 饰 xxx"` (or `"电影 · 主演"` / `"剧集 · 导演"`).
    public nonisolated static func formatWorkCardSubtitle(
        category: ActorWorkCategory,
        rawRole: String,
        isCrew: Bool = false
    ) -> String {
        if category == .variety {
            return "综艺 · 本人"
        }
        var stripped = rawRole.trimmingCharacters(in: .whitespacesAndNewlines)
        for prefix in ["电影 · ", "剧集 · ", "综艺 · ", "电影·", "剧集·", "综艺·"] {
            if stripped.hasPrefix(prefix) {
                stripped = String(stripped.dropFirst(prefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
                break
            }
        }
        let cleanRole = sanitizeChineseWorkRole(stripped, isCrew: isCrew)
        return "\(category.displayTitle) · \(cleanRole)"
    }

    /// Filters out unrelated annual TV galas (`我要上春晚`, `春节联欢晚会`), award broadcasts,
    /// 1–2 episode promotional variety/talk cameos (`种地吧` 1期飞行嘉宾), pre-childhood omnibus TV entries,
    /// and homonym domestic reality shows mislinked onto non-Chinese foreign actors (`李智雅`).
    public nonisolated static func shouldExcludeSpuriousActorWork(
        title: String,
        category: ActorWorkCategory,
        mediaType: String = "",
        rawRole: String = "",
        year: String = "",
        countryArea: String = "",
        cardSubtitle: String = "",
        tmdbGenreIds: [Int] = [],
        episodeCount: Int = 0,
        actorName: String = "",
        actorBirthYear: Int? = nil,
        actorNationality: String = "",
        actorBirthplace: String = ""
    ) -> Bool {
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTitle.isEmpty else { return true }

        // 1. Annual TV galas, evening parties & award ceremonies
        if unambiguousGalaAndCeremonyTitleKeywords.contains(where: { cleanTitle.contains($0) }) {
            return true
        }
        let cleanRole = sanitizeChineseWorkRole(rawRole)
        if (cleanTitle.contains("春晚") || cleanTitle.contains("联欢晚会"))
            && (category == .variety || cleanRole == "本人" || cardSubtitle.contains("歌舞") || cardSubtitle.contains("晚会"))
        {
            return true
        }

        // 2. TMDB 1–2 episode promotional guest cameos on variety / talk / news broadcasts
        let lowerMedia = mediaType.lowercased()
        if (lowerMedia == "tv" || category == .variety),
           (category == .variety || tmdbGenreIds.contains(10763) || tmdbGenreIds.contains(10764) || tmdbGenreIds.contains(10767)),
           episodeCount > 0 && episodeCount <= 2
        {
            return true
        }

        // 3. Multi-decade omnibus TV entries predating the actor's birth / early childhood (e.g. `1983 春晚` for actor born 1978)
        if let birthY = actorBirthYear, (1900...2025).contains(birthY),
           year.count >= 4, let workY = Int(year.prefix(4)), (1900...2100).contains(workY)
        {
            if workY < birthY {
                return true
            }
            if category == .variety && workY < birthY + 5 {
                return true
            }
        }

        // 4. Homonym Chinese Mainland variety / `"本人"` entries mislinked onto non-Chinese foreign actors
        let actorOrigin = "\(actorNationality) \(actorBirthplace)"
        let foreignMarkers = ["韩国", "首尔", "汉城", "釜山", "日本", "东京", "大阪", "美国", "英国", "法国", "德国", "泰国", "印度", "俄罗斯"]
        let chineseMarkers = ["中国", "内地", "大陆", "香港", "台湾", "澳门", "北京", "上海"]
        let isConfirmedForeignActor = foreignMarkers.contains(where: { actorOrigin.contains($0) })
            && !chineseMarkers.contains(where: { actorOrigin.contains($0) })
        let workAreaText = "\(countryArea) \(cardSubtitle)"
        let isMainlandChineseWork = workAreaText.contains("中国大陆") || workAreaText.contains("中国内地")
        if isConfirmedForeignActor && isMainlandChineseWork && (category == .variety || cleanRole == "本人") {
            let subParts = cardSubtitle.components(separatedBy: "/").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            if subParts.count >= 4 {
                let billedLine = subParts.dropFirst(3).joined(separator: " ")
                if !actorName.isEmpty && !billedLine.isEmpty && !billedLine.contains(actorName) {
                    return true
                }
            } else {
                return true
            }
        }

        return false
    }

    internal nonisolated static func extractCountryAreaFromDoubanSubtitle(_ cardSubtitle: String) -> String {
        let parts = cardSubtitle
            .components(separatedBy: "/")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !parts.isEmpty else { return "" }
        let knownRegions = [
            "中国大陆", "中国香港", "中国台湾", "中国澳门", "中国",
            "韩国", "日本", "美国", "英国", "法国", "德国", "加拿大", "澳大利亚",
            "泰国", "新加坡", "马来西亚", "印度", "俄罗斯", "意大利", "西班牙",
        ]
        for seg in parts.prefix(3) {
            if knownRegions.contains(where: { seg.contains($0) }) {
                return seg
            }
        }
        return ""
    }

    internal nonisolated static func mapTmdbIsoCountriesToChineseArea(_ raw: Any?) -> String {
        guard let list = raw as? [Any], !list.isEmpty else { return "" }
        let map: [String: String] = [
            "CN": "中国大陆", "HK": "中国香港", "TW": "中国台湾", "MO": "中国澳门",
            "KR": "韩国", "JP": "日本", "US": "美国", "GB": "英国", "UK": "英国",
            "FR": "法国", "DE": "德国", "CA": "加拿大", "AU": "澳大利亚",
            "TH": "泰国", "SG": "新加坡", "MY": "马来西亚", "IN": "印度",
            "RU": "俄罗斯", "IT": "意大利", "ES": "西班牙",
        ]
        var mapped: [String] = []
        for item in list {
            let code = stringVal(item).uppercased()
            guard !code.isEmpty else { continue }
            mapped.append(map[code] ?? code)
        }
        return mapped.joined(separator: " ")
    }

    // MARK: - 3. Pure Static HD Upgrade, Adaptive Viewport Selector & 3-Way Sort

    /// Upgrades known TMDB / Douban (`photo`, `celebrity`, `personage`) / Baidu Baike portrait URLs to
    /// high-definition studio variants while rejecting generic silhouette placeholders.
    public nonisolated static func upgradeToHdPhotoUrl(_ raw: String, forHero: Bool = true) -> String {
        let base = CastAvatarService.normalizePortraitUrl(raw)
        guard !base.isEmpty else { return "" }
        var u = base
        let lower = u.lowercased()

        if lower.contains("image.tmdb.org/t/p/") || lower.contains("/t/p/w") || lower.contains("/t/p/h") {
            let targetTier = forHero ? "/t/p/original/" : "/t/p/w500/"
            for token in ["/t/p/w92/", "/t/p/w154/", "/t/p/w185/", "/t/p/w300/", "/t/p/w342/", "/t/p/w500/", "/t/p/w780/", "/t/p/h632/"] {
                if u.contains(token) {
                    u = u.replacingOccurrences(of: token, with: targetTier)
                    break
                }
            }
            return u
        }

        if lower.contains("doubanio.com") && forHero {
            for (smallSeg, hdSeg) in [
                ("/view/personage/s/public/", "/view/personage/raw/public/"),
                ("/view/personage/m/public/", "/view/personage/raw/public/"),
                ("/view/personage/l/public/", "/view/personage/raw/public/"),
                ("/view/personage/small/public/", "/view/personage/raw/public/"),
                ("/view/personage/medium/public/", "/view/personage/raw/public/"),
                ("/view/personage/s_ratio_celebrity/public/", "/view/personage/raw/public/"),
                ("/view/photo/s/public/", "/view/photo/l/public/"),
                ("/view/photo/m/public/", "/view/photo/l/public/"),
                ("/view/photo/photo/public/", "/view/photo/l/public/"),
                ("/view/photo/sqxs/public/", "/view/photo/l/public/"),
                ("/view/photo/thumb/public/", "/view/photo/l/public/"),
                ("/view/celebrity/s/public/", "/view/celebrity/l/public/"),
                ("/view/celebrity/m/public/", "/view/celebrity/l/public/"),
                ("/view/celebrity/small/public/", "/view/celebrity/l/public/"),
                ("/view/celebrity/s_ratio_celebrity/public/", "/view/celebrity/l/public/"),
                ("/view/celebrity/medium/public/", "/view/celebrity/l/public/"),
            ] {
                if u.contains(smallSeg) {
                    u = u.replacingOccurrences(of: smallSeg, with: hdSeg)
                    break
                }
            }
            return u
        }

        // Baidu Baike (`bkimg.cdn.bcebos.com/pic/<hash>?x-bce-process=...`): strip resize query to get 2MB+ master
        if lower.contains("bcebos.com/pic/") && forHero {
            if let qIdx = u.firstIndex(of: "?") {
                u = String(u[..<qIdx])
            }
            return u
        }

        return u
    }

    /// Selects an HD hero photo tailored to the current device's hero display viewport aspect ratio
    /// (`viewportWidth / viewportHeight`), prioritizing official high-res studio portraits while rotating
    /// through a broad non-repeating deck across visits and manual shuffles.
    public nonisolated static func selectAdaptiveHeroPhoto(
        from photos: [ActorHeroPhoto],
        viewportAspectRatio: Double,
        previousUrl: String? = nil,
        excludedUrls: Set<String> = [],
        randomIndexSelector: ((Int) -> Int)? = nil
    ) -> ActorHeroPhoto? {
        var deduped: [ActorHeroPhoto] = []
        var seen = Set<String>()
        for p in photos {
            let clean = p.url.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !clean.isEmpty, seen.insert(clean).inserted else { continue }
            deduped.append(p)
        }
        guard !deduped.isEmpty else { return nil }
        if deduped.count == 1 { return deduped[0] }

        // Strictly filter out low-res thumbnails (< 640px max edge, fallback >= 360px) when true HD candidates exist.
        let strictHd = deduped.filter { photo in
            if photo.width == 0 || photo.height == 0 { return photo.isOfficialStudio }
            return max(photo.width, photo.height) >= 640
        }
        let mediumHd = deduped.filter { photo in
            if photo.width == 0 || photo.height == 0 { return true }
            return max(photo.width, photo.height) >= 360
        }
        let workingPool = !strictHd.isEmpty ? strictHd : (!mediumHd.isEmpty ? mediumHd : deduped)

        let clampedViewport = max(0.45, min(3.2, viewportAspectRatio))
        let wantsLandscape = clampedViewport >= 1.08

        let orientationMatched = workingPool.filter { photo in
            wantsLandscape ? (photo.aspectRatio >= 1.05) : (photo.aspectRatio <= 1.08)
        }
        let candidatePool = orientationMatched.isEmpty ? workingPool : orientationMatched

        let scored: [(photo: ActorHeroPhoto, score: Double)] = candidatePool.map { photo in
            let ratioDist = abs(log(max(0.30, photo.aspectRatio) / clampedViewport))
            let aspectScore = 1.0 / (1.0 + ratioDist * 1.35)
            let maxEdge = max(photo.width, photo.height)
            let resScore: Double = maxEdge > 0 ? min(1.0, Double(maxEdge) / 1400.0) : (photo.isOfficialStudio ? 0.90 : 0.70)
            let officialBonus: Double = photo.isOfficialStudio ? 0.22 : min(0.10, max(0.0, photo.qualityRankBonus))
            return (photo, aspectScore * 0.54 + resScore * 0.28 + officialBonus)
        }.sorted { $0.score > $1.score }

        let topScore = scored[0].score
        var rotationDeck = scored
            .filter { $0.score >= topScore * 0.62 }
            .prefix(28)
            .map(\.photo)
        if rotationDeck.count < 2 && scored.count >= 2 {
            rotationDeck = Array(scored.prefix(min(12, scored.count)).map(\.photo))
        }

        var blocked = excludedUrls
        if let prev = previousUrl, !prev.isEmpty {
            blocked.insert(prev)
        }

        if !blocked.isEmpty && rotationDeck.count > 1 {
            let unseen = rotationDeck.filter { !blocked.contains($0.url) }
            if !unseen.isEmpty {
                rotationDeck = unseen
            } else if let prev = previousUrl, !prev.isEmpty {
                let withoutImmediatePrev = rotationDeck.filter { $0.url != prev }
                if !withoutImmediatePrev.isEmpty {
                    rotationDeck = withoutImmediatePrev
                }
            }
        } else if let prev = previousUrl, !prev.isEmpty, candidatePool.count > 1,
                  rotationDeck.count == 1, rotationDeck[0].url == prev
        {
            if let firstAlt = scored.map(\.photo).first(where: { $0.url != prev }) {
                rotationDeck = [firstAlt]
            }
        }

        let pickIdx: Int
        if let customSelector = randomIndexSelector {
            pickIdx = max(0, min(rotationDeck.count - 1, customSelector(rotationDeck.count)))
        } else {
            // Bias slightly toward higher-ranked official studio portraits while keeping full variety across the unseen deck
            let window = min(rotationDeck.count, max(3, min(10, rotationDeck.count)))
            pickIdx = Int.random(in: 0..<window)
        }
        return rotationDeck[pickIdx]
    }

    /// Deterministically sorts an actor's works by release time (`时间`), popularity (`热度`), or rating (`评分`).
    public nonisolated static func sortWorks(
        _ works: [ActorFilmographyItem],
        by order: ActorWorksSortOrder
    ) -> [ActorFilmographyItem] {
        switch order {
        case .releaseDate:
            return works.sorted { a, b in
                let ya = parseYearInt(a.year, fallbackDate: a.releaseDate)
                let yb = parseYearInt(b.year, fallbackDate: b.releaseDate)
                if ya != yb { return ya > yb }
                if a.releaseDate != b.releaseDate { return a.releaseDate > b.releaseDate }
                if a.popularity != b.popularity { return a.popularity > b.popularity }
                return a.title < b.title
            }
        case .popularity:
            return works.sorted { a, b in
                if abs(a.popularity - b.popularity) > 0.0001 { return a.popularity > b.popularity }
                if abs(a.rating - b.rating) > 0.0001 { return a.rating > b.rating }
                let ya = parseYearInt(a.year, fallbackDate: a.releaseDate)
                let yb = parseYearInt(b.year, fallbackDate: b.releaseDate)
                if ya != yb { return ya > yb }
                return a.title < b.title
            }
        case .rating:
            return works.sorted { a, b in
                let ra = a.rating > 0 ? a.rating : -1.0
                let rb = b.rating > 0 ? b.rating : -1.0
                if abs(ra - rb) > 0.0001 { return ra > rb }
                if abs(a.popularity - b.popularity) > 0.0001 { return a.popularity > b.popularity }
                let ya = parseYearInt(a.year, fallbackDate: a.releaseDate)
                let yb = parseYearInt(b.year, fallbackDate: b.releaseDate)
                if ya != yb { return ya > yb }
                return a.title < b.title
            }
        }
    }

    /// Infers Western zodiac constellation in Chinese (e.g. `"双鱼座"`) from `"1988-03-02"` or `"1988年3月2日"`.
    public nonisolated static func inferConstellation(fromBirthday birthday: String) -> String {
        let trimmed = birthday.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        let nums = trimmed
            .components(separatedBy: CharacterSet.decimalDigits.inverted)
            .compactMap { Int($0) }
        let month: Int
        let day: Int
        if nums.count >= 3, nums[0] >= 1850 {
            month = nums[1]
            day = nums[2]
        } else if nums.count == 2, (1...12).contains(nums[0]), (1...31).contains(nums[1]) {
            month = nums[0]
            day = nums[1]
        } else {
            return ""
        }
        guard (1...12).contains(month), (1...31).contains(day) else { return "" }
        let md = month * 100 + day
        switch md {
        case 120...218: return "水瓶座"
        case 219...320: return "双鱼座"
        case 321...419: return "白羊座"
        case 420...520: return "金牛座"
        case 521...621: return "双子座"
        case 622...722: return "巨蟹座"
        case 723...822: return "狮子座"
        case 823...922: return "处女座"
        case 923...1023: return "天秤座"
        case 1024...1122: return "天蝎座"
        case 1123...1221: return "射手座"
        default: return "摩羯座"
        }
    }

    private nonisolated static func parseYearInt(_ year: String, fallbackDate: String) -> Int {
        let trimmed = year.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.count >= 4, let y = Int(trimmed.prefix(4)), y >= 1880 && y <= 2100 {
            return y
        }
        let fTrim = fallbackDate.trimmingCharacters(in: .whitespacesAndNewlines)
        if fTrim.count >= 4, let y = Int(fTrim.prefix(4)), y >= 1880 && y <= 2100 {
            return y
        }
        return 0
    }

    // MARK: - 4. Stateful Non-Repeating Hero Deck Rotation & HD Image Bytes Loader

    public func pickNextAdaptiveHeroPhoto(
        forActorKey actorKey: String,
        from photos: [ActorHeroPhoto],
        viewportAspectRatio: Double
    ) -> ActorHeroPhoto? {
        let prev = lastShownHeroByActor[actorKey]
        var history = shownHeroHistoryByActor[actorKey] ?? []
        let allUrls = Set(photos.map(\.url))
        history = history.filter { allUrls.contains($0) }

        // Reset cycle once all eligible URLs in the pool have been visited, keeping `prev` excluded
        // so wrap-around never displays the exact same photo twice in a row.
        if history.count >= max(1, allUrls.count - 1) && allUrls.count > 1 {
            if history.count >= allUrls.count {
                history = prev.map { [$0] } ?? []
            }
        }

        guard let picked = Self.selectAdaptiveHeroPhoto(
            from: photos,
            viewportAspectRatio: viewportAspectRatio,
            previousUrl: prev,
            excludedUrls: Set(history)
        ) else {
            return nil
        }
        lastShownHeroByActor[actorKey] = picked.url
        if !history.contains(picked.url) {
            history.append(picked.url)
        }
        shownHeroHistoryByActor[actorKey] = history
        return picked
    }

    public func lastShownHeroUrl(forActorKey actorKey: String) -> String? {
        lastShownHeroByActor[actorKey]
    }

    /// Downloads HD hero portrait/still bytes with automatic TMDB mirror/DoH routing and Douban `/raw/` -> `/l/` -> `/m/` fallback.
    public func fetchHdHeroImageBytes(
        url rawUrl: String,
        storage: IOSStorageManager = .shared
    ) async -> Data? {
        let clean = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        if let cached = heroBytesCacheValues[clean] {
            return cached
        }

        let lower = clean.lowercased()
        if lower.contains("image.tmdb.org") || lower.contains("themoviedb.org") {
            if let (data, resp) = await TmdbNetworkCoordinator.shared.fetchImageData(
                rawUrl: clean,
                preferredSize: .heroOriginal,
                session: session,
                storage: storage
            ),
               (resp as? HTTPURLResponse).map({ (200...299).contains($0.statusCode) }) ?? true,
               data.count <= Self.maxHeroImageBytes,
               CastAvatarService.looksLikeImage(data)
            {
                cacheHeroBytes(url: clean, data: data)
                return data
            }
            if let (fallbackData, resp) = await TmdbNetworkCoordinator.shared.fetchImageData(
                rawUrl: clean,
                preferredSize: .hero,
                session: session,
                storage: storage
            ),
               (resp as? HTTPURLResponse).map({ (200...299).contains($0.statusCode) }) ?? true,
               fallbackData.count <= Self.maxHeroImageBytes,
               CastAvatarService.looksLikeImage(fallbackData)
            {
                cacheHeroBytes(url: clean, data: fallbackData)
                return fallbackData
            }
            return nil
        }

        var candidateUrls: [String] = []
        if lower.contains("doubanio.com") {
            // Try uncompressed `/raw/public/` master first, then `/l/public/`, then `/m/public/`
            if clean.contains("/l/public/") {
                candidateUrls.append(clean.replacingOccurrences(of: "/l/public/", with: "/raw/public/"))
                candidateUrls.append(clean)
                candidateUrls.append(clean.replacingOccurrences(of: "/l/public/", with: "/m/public/"))
            } else if clean.contains("/raw/public/") {
                candidateUrls.append(clean)
                candidateUrls.append(clean.replacingOccurrences(of: "/raw/public/", with: "/l/public/"))
                candidateUrls.append(clean.replacingOccurrences(of: "/raw/public/", with: "/m/public/"))
            } else {
                candidateUrls.append(clean)
            }
        } else {
            candidateUrls.append(clean)
        }

        for candidate in candidateUrls {
            if let data = await downloadDirectImageBytes(urlString: candidate) {
                cacheHeroBytes(url: clean, data: data)
                return data
            }
        }
        return nil
    }

    private func cacheHeroBytes(url: String, data: Data) {
        guard data.count <= Self.maxHeroImageBytes else { return }
        if let idx = heroBytesCacheOrder.firstIndex(of: url) {
            heroBytesCacheOrder.remove(at: idx)
        } else if heroBytesCacheOrder.count >= 56, let oldest = heroBytesCacheOrder.first {
            heroBytesCacheOrder.removeFirst()
            heroBytesCacheValues.removeValue(forKey: oldest)
        }
        heroBytesCacheOrder.append(url)
        heroBytesCacheValues[url] = data
    }

    private nonisolated func downloadDirectImageBytes(urlString: String) async -> Data? {
        guard var comps = URLComponents(string: urlString),
              let scheme = comps.scheme?.lowercased(), (scheme == "http" || scheme == "https"),
              let host = comps.host?.lowercased(), !host.isEmpty
        else { return nil }

        var attempts: [(URL, [String: String])] = []
        if host.hasSuffix("doubanio.com") {
            comps.scheme = "https"
            if host == "img9.doubanio.com" { comps.host = "img3.doubanio.com" }
            if let u1 = comps.url {
                attempts.append((u1, [
                    "User-Agent": Self.desktopUa,
                    "Referer": "https://movie.douban.com/",
                    "Accept": "image/webp,image/jpeg,image/png,image/*,*/*;q=0.8",
                ]))
            }
            var alt = comps
            alt.host = "img1.doubanio.com"
            if let u2 = alt.url {
                attempts.append((u2, [
                    "User-Agent": Self.mobileUa,
                    "Referer": "https://m.douban.com/",
                    "Accept": "image/*,*/*;q=0.8",
                ]))
            }
        } else if host.hasSuffix("bcebos.com") {
            comps.scheme = "https"
            if let u1 = comps.url {
                attempts.append((u1, [
                    "User-Agent": Self.desktopUa,
                    "Referer": "https://baike.baidu.com/",
                    "Accept": "image/*,*/*;q=0.8",
                ]))
            }
        } else if let direct = comps.url {
            attempts.append((direct, [
                "User-Agent": Self.mobileUa,
                "Accept": "image/*,*/*;q=0.8",
            ]))
        }

        for (targetUrl, headers) in attempts {
            var req = URLRequest(url: targetUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
            req.httpMethod = "GET"
            for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
            if let (data, resp) = try? await session.marcoData(for: req),
               let http = resp as? HTTPURLResponse,
               (200...299).contains(http.statusCode),
               data.count <= Self.maxHeroImageBytes,
               CastAvatarService.looksLikeImage(data)
            {
                return data
            }
        }
        return nil
    }

    // MARK: - 5. Main Multi-Channel Profile Aggregation Entry Point

    /// Loads rich actor profile details, official multi-aspect HD hero portraits, and Chinese-role filmography works.
    /// HARD Privacy Space fuse: when `isPrivate == true`, performs ZERO network calls and builds
    /// purely from `member` and `localCatalogVideos`.
    public func fetchActorProfile(
        member: CastMember,
        tmdbApiKey: String = "",
        storage: IOSStorageManager = .shared,
        localCatalogVideos: [CmsVideo] = [],
        isPrivate: Bool = false
    ) async -> ActorProfileDetail {
        let cleanName = member.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanName.isEmpty else {
            return ActorProfileDetail(actorName: "演职员")
        }

        let localMatchedWorks = Self.extractLocalCatalogWorks(forActorName: cleanName, from: localCatalogVideos)
        if isPrivate {
            return ActorProfileDetail(
                actorName: cleanName,
                profession: member.role.isEmpty ? "演职员" : Self.sanitizeChineseWorkRole(member.role),
                biography: "隐私空间已锁定外部元数据网络请求，仅展示当前片库内关联作品。",
                heroPhotos: [],
                works: localMatchedWorks
            )
        }

        let trimmedKey = tmdbApiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let cacheKey = "v4|\(cleanName)|\(member.doubanCelebrityId)|\(trimmedKey.isEmpty ? "nokey" : "tmdb")"
        if let cached = profileCacheValues[cacheKey] {
            return Self.relinkLocalCatalog(into: cached, localCatalogVideos: localCatalogVideos)
        }

        let sessionRef = self.session
        // Always fetch Douban (Rexxar + Elessar + 2-page HD gallery + 2-page Chinese-role works),
        // Baidu Baike (official 2MB+ studio portrait + structured card metrics), and 360 Baike in parallel!
        async let doubanPartialTask = Self.fetchDoubanActorBundle(
            actorName: cleanName,
            knownCelebrityId: member.doubanCelebrityId,
            session: sessionRef
        )
        async let baikePartialTask = Self.fetchBaiduBaikeActorBundle(
            actorName: cleanName,
            session: sessionRef
        )
        async let soBaikePartialTask = Self.fetchSoBaikeActorBundle(
            actorName: cleanName,
            session: sessionRef
        )

        let doubanPartial = await doubanPartialTask
        let confirmedBirthday = doubanPartial?.birthday ?? ""
        async let tmdbPartialTask = Self.fetchTmdbActorBundle(
            actorName: cleanName,
            knownImdbId: doubanPartial?.imdbId ?? "",
            knownBirthday: confirmedBirthday,
            apiKey: trimmedKey,
            storage: storage,
            session: sessionRef
        )

        let (rawBaikePartial, rawSoBaikePartial, tmdbPartial) = await (baikePartialTask, soBaikePartialTask, tmdbPartialTask)
        // Guard against homonym entertainers of a different birth year (e.g. 1987 singer HaNa 李智雅 vs 1978 actress Lee Ji-ah)
        let baikePartial = Self.isBirthYearCompatible(rawBaikePartial?.birthday ?? "", with: confirmedBirthday) ? rawBaikePartial : nil
        let soBaikePartial = Self.isBirthYearCompatible(rawSoBaikePartial?.birthday ?? "", with: confirmedBirthday) ? rawSoBaikePartial : nil

        let initialMerged = Self.mergeActorBundles(
            member: member,
            tmdb: tmdbPartial,
            douban: doubanPartial,
            baike: baikePartial,
            soBaike: soBaikePartial,
            localCatalogVideos: localCatalogVideos,
            localMatchedWorks: localMatchedWorks
        )

        let merged = await Self.backfillMissingWorkRolesFromWorkSynopses(
            into: initialMerged,
            soBaikeEntries: soBaikePartial?.tableRoleEntries ?? [],
            session: sessionRef
        )

        if !merged.heroPhotos.isEmpty || !merged.works.isEmpty || !merged.biography.isEmpty {
            if let idx = profileCacheOrder.firstIndex(of: cacheKey) {
                profileCacheOrder.remove(at: idx)
            } else if profileCacheOrder.count >= Self.maxProfileCache, let oldest = profileCacheOrder.first {
                profileCacheOrder.removeFirst()
                profileCacheValues.removeValue(forKey: oldest)
            }
            profileCacheOrder.append(cacheKey)
            profileCacheValues[cacheKey] = merged
        }
        return merged
    }

    internal nonisolated static func isBirthYearCompatible(_ candidateBirthday: String, with knownBirthday: String) -> Bool {
        guard let ky = extractFirstFourDigitYear(from: knownBirthday),
              let cy = extractFirstFourDigitYear(from: candidateBirthday)
        else {
            return true
        }
        return abs(ky - cy) < 3
    }

    private nonisolated static func extractFirstFourDigitYear(from raw: String) -> Int? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 4,
              let regex = try? NSRegularExpression(pattern: #"(19\d{2}|20\d{2})"#),
              let match = regex.firstMatch(in: trimmed, range: NSRange(trimmed.startIndex..., in: trimmed)),
              let r = Range(match.range(at: 1), in: trimmed),
              let y = Int(trimmed[r]),
              (1900...2025).contains(y)
        else {
            return nil
        }
        return y
    }

    // MARK: - 6. Partial Bundle Fetchers (Douban Rexxar + Elessar, TMDB Exact Match, Baidu Baike, 360 Baike)

    internal struct StructuredTableRoleEntry: Equatable, Sendable {
        var rawTitle: String
        var normTitle: String
        var year: String
        var directors: [String]
        var role: String
    }

    internal struct PartialActorBundle: Sendable {
        var foreignName: String = ""
        var nationality: String = ""
        var profession: String = ""
        var birthday: String = ""
        var birthplace: String = ""
        var constellation: String = ""
        var height: String = ""
        var weight: String = ""
        var measurements: String = ""
        var bloodType: String = ""
        var mbti: String = ""
        var almaMater: String = ""
        var imdbId: String = ""
        var biography: String = ""
        var avatarUrl: String = ""
        var heroPhotos: [ActorHeroPhoto] = []
        var works: [ActorFilmographyItem] = []
        var workRoleOverrides: [String: String] = [:]
        var tableRoleEntries: [StructuredTableRoleEntry] = []
        var doubanWorkSubtitlesById: [String: String] = [:]
    }

    /// Converts Traditional Chinese character names (e.g. from TMDB `zh-TW` / `zh-HK`) to Simplified Chinese (`韓在熙` -> `韩在熙`).
    public nonisolated static func convertTraditionalToSimplifiedChinese(_ text: String) -> String {
        guard !text.isEmpty, containsCjk(text) else { return text }
        return text.applyingTransform(StringTransform("Traditional-Simplified"), reverse: false) ?? text
    }

    internal nonisolated static func applyTmdbTraditionalChineseCreditFallback(
        into bundle: inout PartialActorBundle,
        zhTwCreditsData: Data
    ) {
        guard let obj = (try? JSONSerialization.jsonObject(with: zhTwCreditsData)) as? [String: Any],
              let castList = obj["cast"] as? [[String: Any]]
        else { return }

        var roleByTmdbKey: [String: String] = [:]
        for raw in castList {
            let wid = stringVal(raw["id"])
            let mediaType = stringVal(raw["media_type"]).isEmpty ? "movie" : stringVal(raw["media_type"])
            guard !wid.isEmpty else { continue }
            let rawChar = stringVal(raw["character"])
            guard !rawChar.isEmpty, containsCjk(rawChar), !containsHangulOrKana(rawChar) else { continue }
            let simplifiedChar = convertTraditionalToSimplifiedChinese(rawChar)
            let cleanRole = sanitizeChineseWorkRole(simplifiedChar, isCrew: false)
            guard cleanRole.hasPrefix("饰 ") || cleanRole.hasPrefix("配音 ") else { continue }

            let tmdbId = "tmdb-\(mediaType):\(wid)"
            roleByTmdbKey[tmdbId] = cleanRole

            let rawTitle = !stringVal(raw["title"]).isEmpty ? stringVal(raw["title"]) : stringVal(raw["name"])
            let simplifiedTitle = convertTraditionalToSimplifiedChinese(rawTitle)
            let normTitle = SeriesScraperService.normalizeWorkCoreTitle(simplifiedTitle)
            if !normTitle.isEmpty && bundle.workRoleOverrides[normTitle] == nil {
                bundle.workRoleOverrides[normTitle] = cleanRole
            }
        }

        guard !roleByTmdbKey.isEmpty else { return }
        bundle.works = bundle.works.map { item in
            guard item.workCategory != .variety,
                  item.subtitleRole == "主演" || item.subtitleRole.isEmpty,
                  let rescuedRole = roleByTmdbKey[item.id]
            else {
                return item
            }
            let norm = SeriesScraperService.normalizeWorkCoreTitle(item.title)
            if !norm.isEmpty && bundle.workRoleOverrides[norm] == nil {
                bundle.workRoleOverrides[norm] = rescuedRole
            }
            return ActorFilmographyItem(
                id: item.id,
                title: item.title,
                subtitleRole: rescuedRole,
                posterUrl: item.posterUrl,
                year: item.year,
                releaseDate: item.releaseDate,
                popularity: item.popularity,
                rating: item.rating,
                mediaType: item.mediaType,
                workCategory: item.workCategory,
                countryArea: item.countryArea,
                matchedLocalVideo: item.matchedLocalVideo
            )
        }
    }

    private nonisolated static func fetchTmdbActorBundle(
        actorName: String,
        knownImdbId: String = "",
        knownBirthday: String = "",
        apiKey: String,
        storage: IOSStorageManager,
        session: URLSession
    ) async -> PartialActorBundle? {
        let trimmedKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedKey.isEmpty else { return nil }
        let isBearer = trimmedKey.contains(".") && trimmedKey.count > 48
        let bearer: String? = isBearer ? trimmedKey : nil
        let keyQuery = isBearer ? "" : "&api_key=\(encodeQuery(trimmedKey))"

        var resolvedPersonId = ""

        // 1. Exact IMDb ID resolution (`/3/find/{imdb_id}?external_source=imdb_id`) prevents homonym/fuzzy mismatch
        //    (e.g. searching `"柳真"` on TMDB fuzzy-returning `"柳海真"`!).
        let cleanImdb = knownImdbId.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleanImdb.hasPrefix("nm") {
            let findUrl = "https://api.themoviedb.org/3/find/\(encodeQuery(cleanImdb))?external_source=imdb_id&language=zh-CN\(keyQuery)"
            if let findData = await TmdbNetworkCoordinator.shared.fetchApiData(
                urlString: findUrl,
                bearerToken: bearer,
                session: session,
                storage: storage
            ),
               let findObj = (try? JSONSerialization.jsonObject(with: findData)) as? [String: Any],
               let personResults = findObj["person_results"] as? [[String: Any]],
               let exactPerson = personResults.first
            {
                resolvedPersonId = stringVal(exactPerson["id"])
            }
        }

        // 2. Validated `/3/search/person` fallback — strictly verify name/alias matches `actorName`!
        if resolvedPersonId.isEmpty {
            let encName = encodeQuery(actorName)
            let searchUrl = "https://api.themoviedb.org/3/search/person?query=\(encName)&language=zh-CN&include_adult=false\(keyQuery)"
            if let searchData = await TmdbNetworkCoordinator.shared.fetchApiData(
                urlString: searchUrl,
                bearerToken: bearer,
                session: session,
                storage: storage
            ),
               let searchObj = (try? JSONSerialization.jsonObject(with: searchData)) as? [String: Any],
               let results = searchObj["results"] as? [[String: Any]]
            {
                resolvedPersonId = selectMatchingTmdbPersonId(from: results, targetActorName: actorName) ?? ""
            }
        }
        guard !resolvedPersonId.isEmpty else { return nil }

        let detailUrl = "https://api.themoviedb.org/3/person/\(resolvedPersonId)?append_to_response=images,tagged_images,combined_credits&language=zh-CN&include_image_language=zh,en,null\(keyQuery)"
        guard let detailData = await TmdbNetworkCoordinator.shared.fetchApiData(
            urlString: detailUrl,
            bearerToken: bearer,
            session: session,
            storage: storage
        ) else {
            return nil
        }
        guard var parsed = parseTmdbPersonDetailPayload(detailData, expectedActorName: actorName, knownBirthday: knownBirthday, storage: storage) else {
            return nil
        }

        // Extract Chinese role overrides from TMDB Chinese biography as well (now cleaned via `cleanProseExtractedCharacterName`)
        for (k, v) in extractWorkRoleMapFromChineseText(parsed.biography) where parsed.workRoleOverrides[k] == nil {
            parsed.workRoleOverrides[k] = v
        }

        // Rescue missing Chinese character names via TMDB `language=zh-TW` -> Simplified Chinese (`韓在熙` -> `韩在熙`, `金莎拉` -> `金莎拉`)
        if parsed.works.contains(where: { $0.workCategory != .variety && ($0.subtitleRole == "主演" || $0.subtitleRole.isEmpty) }) {
            let zhTwUrl = "https://api.themoviedb.org/3/person/\(resolvedPersonId)/combined_credits?language=zh-TW\(keyQuery)"
            if let zhTwData = await TmdbNetworkCoordinator.shared.fetchApiData(
                urlString: zhTwUrl,
                bearerToken: bearer,
                session: session,
                storage: storage
            ) {
                applyTmdbTraditionalChineseCreditFallback(into: &parsed, zhTwCreditsData: zhTwData)
            }
        }

        // Fallback to English biography only if zh-CN biography on TMDB is blank
        if parsed.biography.isEmpty {
            let enUrl = "https://api.themoviedb.org/3/person/\(resolvedPersonId)?language=en-US\(keyQuery)"
            if let enData = await TmdbNetworkCoordinator.shared.fetchApiData(
                urlString: enUrl,
                bearerToken: bearer,
                session: session,
                storage: storage
            ),
               let enObj = (try? JSONSerialization.jsonObject(with: enData)) as? [String: Any]
            {
                let enBio = stringVal(enObj["biography"])
                if !enBio.isEmpty {
                    parsed.biography = enBio
                }
            }
        }
        return parsed
    }

    internal nonisolated static func selectMatchingTmdbPersonId(
        from results: [[String: Any]],
        targetActorName: String
    ) -> String? {
        let target = targetActorName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !target.isEmpty, !results.isEmpty else { return nil }
        let targetPinyin = isPureChinesePersonalName(target)
            ? chineseNameToStandardPinyin(target).lowercased()
            : ""
        let targetPinyinTokens = Set(targetPinyin.split(separator: " ").map(String.init))

        var bestId: String?
        var bestScore = -1
        for candidate in results {
            let pid = stringVal(candidate["id"])
            guard !pid.isEmpty else { continue }
            let name = stringVal(candidate["name"])
            let origName = stringVal(candidate["original_name"])

            var score = 0
            if name == target || origName == target {
                score = 100
            } else if !targetPinyinTokens.isEmpty {
                let candTokens = Set(extractPureAsciiWords(from: "\(name) \(origName)").map { $0.lowercased() })
                if candTokens == targetPinyinTokens {
                    score = 85
                }
            }

            // Reject another CJK person whose Chinese name is clearly a different name (e.g. `"柳海真"` vs `"柳真"`!)
            if score == 0 {
                if isPureChinesePersonalName(name), name != target {
                    continue
                }
                if isPureChinesePersonalName(origName), origName != target {
                    continue
                }
                if name.caseInsensitiveCompare(target) == .orderedSame
                    || origName.caseInsensitiveCompare(target) == .orderedSame
                {
                    score = 95
                }
            }

            if score > bestScore {
                bestScore = score
                bestId = pid
            }
        }
        return bestScore >= 80 ? bestId : nil
    }

    internal nonisolated static func parseTmdbPersonDetailPayload(
        _ data: Data,
        expectedActorName: String = "",
        knownBirthday: String = "",
        storage: IOSStorageManager = .shared
    ) -> PartialActorBundle? {
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }

        // Cross-check birth year if Douban already confirmed birthday so a homonym actor never pollutes profile
        let tmdbBday = stringVal(obj["birthday"])
        if knownBirthday.count >= 4, tmdbBday.count >= 4,
           let ky = Int(knownBirthday.prefix(4)), let ty = Int(tmdbBday.prefix(4)),
           abs(ky - ty) >= 3
        {
            return nil
        }

        var out = PartialActorBundle()
        let primaryName = stringVal(obj["name"])
        if !expectedActorName.isEmpty, let akaList = obj["also_known_as"] as? [Any] {
            let akaStrings = akaList.map { stringVal($0) }.filter { !$0.isEmpty }
            if isPureChinesePersonalName(primaryName),
               isPureChinesePersonalName(expectedActorName),
               primaryName != expectedActorName,
               !akaStrings.contains(expectedActorName)
            {
                return nil
            }
            for alias in akaStrings where alias != primaryName && alias != expectedActorName {
                let hasLatin = alias.unicodeScalars.contains { ($0.value >= 65 && $0.value <= 90) || ($0.value >= 97 && $0.value <= 122) }
                if hasLatin {
                    out.foreignName = alias
                    break
                }
            }
        } else if let akaList = obj["also_known_as"] as? [Any] {
            for raw in akaList {
                let alias = stringVal(raw)
                guard !alias.isEmpty, alias != primaryName else { continue }
                let hasLatin = alias.unicodeScalars.contains { ($0.value >= 65 && $0.value <= 90) || ($0.value >= 97 && $0.value <= 122) }
                if hasLatin {
                    out.foreignName = alias
                    break
                }
            }
        }
        if out.foreignName.isEmpty {
            let hasLatinPrimary = primaryName.unicodeScalars.contains { ($0.value >= 65 && $0.value <= 90) || ($0.value >= 97 && $0.value <= 122) }
            if hasLatinPrimary {
                out.foreignName = primaryName
            }
        }

        let dept = stringVal(obj["known_for_department"]).lowercased()
        switch dept {
        case "acting": out.profession = "演员"
        case "directing": out.profession = "导演"
        case "writing": out.profession = "编剧"
        case "production": out.profession = "制片人"
        default: out.profession = stringVal(obj["known_for_department"])
        }
        out.birthday = tmdbBday
        out.birthplace = stringVal(obj["place_of_birth"])
        out.biography = stringVal(obj["biography"])
        out.imdbId = stringVal(obj["imdb_id"])

        let effectiveBirthYear: Int? = {
            let bStr = !knownBirthday.isEmpty ? knownBirthday : tmdbBday
            if bStr.count >= 4, let y = Int(bStr.prefix(4)), (1900...2025).contains(y) {
                return y
            }
            return nil
        }()

        let imgBase = TmdbNetworkCoordinator.shared.effectiveImageBaseUrl(storage: storage)
        let primaryProfilePath = stringVal(obj["profile_path"])
        if !primaryProfilePath.isEmpty {
            out.avatarUrl = "\(imgBase)/t/p/w500\(primaryProfilePath)"
        }

        // 1. Official Studio Portrait Profiles (`images.profiles`, sorted by quality & resolution, up to 36!)
        if let images = obj["images"] as? [String: Any],
           let profiles = images["profiles"] as? [[String: Any]]
        {
            let sortedProfiles = profiles.sorted { a, b in
                let va = doubleVal(a["vote_average"])
                let vb = doubleVal(b["vote_average"])
                if abs(va - vb) > 0.15 { return va > vb }
                return (intVal(a["width"]) * intVal(a["height"])) > (intVal(b["width"]) * intVal(b["height"]))
            }
            for p in sortedProfiles.prefix(36) {
                let path = stringVal(p["file_path"])
                guard !path.isEmpty else { continue }
                let w = intVal(p["width"])
                let h = intVal(p["height"])
                out.heroPhotos.append(
                    ActorHeroPhoto(
                        url: "\(imgBase)/t/p/original\(path)",
                        width: w,
                        height: h,
                        source: "tmdb-profile",
                        qualityRankBonus: min(0.10, doubleVal(p["vote_average"]) * 0.01)
                    )
                )
            }
        }
        if out.heroPhotos.isEmpty && !primaryProfilePath.isEmpty {
            out.heroPhotos.append(
                ActorHeroPhoto(
                    url: "\(imgBase)/t/p/original\(primaryProfilePath)",
                    width: 1000,
                    height: 1500,
                    source: "tmdb-profile"
                )
            )
        }

        // 2. Widescreen HD character stills (`tagged_images.results`) for landscape / iPad viewports
        if let tagged = obj["tagged_images"] as? [String: Any],
           let results = tagged["results"] as? [[String: Any]]
        {
            for t in results.prefix(24) {
                let path = stringVal(t["file_path"])
                guard !path.isEmpty else { continue }
                let w = intVal(t["width"])
                let h = intVal(t["height"])
                guard w == 0 || max(w, h) >= 900 else { continue }
                out.heroPhotos.append(
                    ActorHeroPhoto(
                        url: "\(imgBase)/t/p/original\(path)",
                        width: w,
                        height: h,
                        source: "tmdb-tagged"
                    )
                )
            }
        }

        // 3. Filmography (`combined_credits.cast` + key directing/writing `crew`) — strictly Chinese character roles!
        var seenWorks = Set<String>()
        if let credits = obj["combined_credits"] as? [String: Any] {
            let castList = (credits["cast"] as? [[String: Any]]) ?? []
            let crewList = (credits["crew"] as? [[String: Any]]) ?? []

            func appendTmdbWork(_ raw: [String: Any], isCrew: Bool) {
                let wid = stringVal(raw["id"])
                let mediaType = stringVal(raw["media_type"]).isEmpty ? "movie" : stringVal(raw["media_type"])
                let title = !stringVal(raw["title"]).isEmpty ? stringVal(raw["title"]) : stringVal(raw["name"])
                guard !wid.isEmpty, !title.isEmpty else { return }
                let dedupKey = "\(mediaType):\(wid)"
                guard seenWorks.insert(dedupKey).inserted else { return }

                let releaseDate = !stringVal(raw["release_date"]).isEmpty
                    ? stringVal(raw["release_date"])
                    : stringVal(raw["first_air_date"])
                let year = releaseDate.count >= 4 ? String(releaseDate.prefix(4)) : ""
                let posterPath = stringVal(raw["poster_path"])
                let posterUrl = posterPath.isEmpty ? "" : "\(imgBase)/t/p/w500\(posterPath)"
                let character = stringVal(raw["character"])
                let job = stringVal(raw["job"])
                let genreIds = ((raw["genre_ids"] as? [Any]) ?? []).map { intVal($0) }.filter { $0 > 0 }
                let episodeCount = intVal(raw["episode_count"])
                let countryArea = mapTmdbIsoCountriesToChineseArea(raw["origin_country"])

                let roleText: String
                if isCrew {
                    let jl = job.lowercased()
                    guard jl == "director" || jl == "writer" || jl == "screenplay" else { return }
                    roleText = sanitizeChineseWorkRole(job, isCrew: true)
                } else {
                    roleText = sanitizeChineseWorkRole(character, isCrew: false)
                }
                let category = inferWorkCategory(
                    mediaType: mediaType,
                    title: title,
                    rawRole: isCrew ? roleText : character,
                    tmdbGenreIds: genreIds
                )
                if shouldExcludeSpuriousActorWork(
                    title: title,
                    category: category,
                    mediaType: mediaType,
                    rawRole: isCrew ? roleText : character,
                    year: year,
                    countryArea: countryArea,
                    tmdbGenreIds: genreIds,
                    episodeCount: episodeCount,
                    actorName: !expectedActorName.isEmpty ? expectedActorName : primaryName,
                    actorBirthYear: effectiveBirthYear,
                    actorBirthplace: out.birthplace
                ) {
                    return
                }
                let pop = doubleVal(raw["popularity"])
                let voteCount = doubleVal(raw["vote_count"])
                let voteAvg = doubleVal(raw["vote_average"])
                if mediaType == "tv", (roleText == "本人" || category == .variety), posterUrl.isEmpty {
                    return
                }
                out.works.append(
                    ActorFilmographyItem(
                        id: "tmdb-\(dedupKey)",
                        title: title,
                        subtitleRole: category == .variety ? "本人" : roleText,
                        posterUrl: posterUrl,
                        year: year,
                        releaseDate: releaseDate,
                        popularity: pop + min(80.0, voteCount * 0.02),
                        rating: voteAvg,
                        mediaType: mediaType,
                        workCategory: category,
                        countryArea: countryArea
                    )
                )
            }

            for item in castList { appendTmdbWork(item, isCrew: false) }
            for item in crewList { appendTmdbWork(item, isCrew: true) }
        }

        return out
    }

    private nonisolated static func fetchDoubanActorBundle(
        actorName: String,
        knownCelebrityId: String,
        session: URLSession
    ) async -> PartialActorBundle? {
        var celebId = knownCelebrityId.trimmingCharacters(in: .whitespacesAndNewlines)
        if celebId.isEmpty {
            celebId = await lookupDoubanCelebrityId(actorName: actorName, session: session) ?? ""
        }
        guard !celebId.isEmpty else { return nil }

        let referer = "https://m.douban.com/movie/celebrity/\(celebId)/"
        let infoUrl = URL(string: "https://m.douban.com/rexxar/api/v2/celebrity/\(celebId)")
        let photosPage1Url = URL(string: "https://m.douban.com/rexxar/api/v2/celebrity/\(celebId)/photos?start=0&count=50&sortby=size")
        let photosPage2Url = URL(string: "https://m.douban.com/rexxar/api/v2/celebrity/\(celebId)/photos?start=50&count=45&sortby=size")
        let worksPage1Url = URL(string: "https://m.douban.com/rexxar/api/v2/celebrity/\(celebId)/works?start=0&count=50&sortby=hot")
        let worksPage2Url = URL(string: "https://m.douban.com/rexxar/api/v2/celebrity/\(celebId)/works?start=50&count=50&sortby=hot")

        async let infoDataTask: Data? = infoUrl != nil ? getDoubanJson(url: infoUrl!, referer: referer, session: session) : nil
        async let photos1Task: Data? = photosPage1Url != nil ? getDoubanJson(url: photosPage1Url!, referer: referer, session: session) : nil
        async let photos2Task: Data? = photosPage2Url != nil ? getDoubanJson(url: photosPage2Url!, referer: referer, session: session) : nil
        async let works1Task: Data? = worksPage1Url != nil ? getDoubanJson(url: worksPage1Url!, referer: referer, session: session) : nil
        async let works2Task: Data? = worksPage2Url != nil ? getDoubanJson(url: worksPage2Url!, referer: referer, session: session) : nil

        let infoData = await infoDataTask
        var elessarData: Data? = nil
        if let infoData = infoData,
           let infoObj = (try? JSONSerialization.jsonObject(with: infoData)) as? [String: Any]
        {
            let personageId = stringVal(infoObj["id"])
            if !personageId.isEmpty,
               let elessarUrl = URL(string: "https://m.douban.com/rexxar/api/v2/elessar/subject/\(personageId)")
            {
                elessarData = await getDoubanJson(url: elessarUrl, referer: referer, session: session)
            }
        }

        let (photos1, photos2, works1, works2) = await (photos1Task, photos2Task, works1Task, works2Task)
        if infoData == nil && elessarData == nil && photos1 == nil && works1 == nil {
            return nil
        }
        return parseDoubanCelebrityBundlePayloads(
            infoData: infoData,
            elessarData: elessarData,
            photosDataPages: [photos1, photos2].compactMap { $0 },
            worksDataPages: [works1, works2].compactMap { $0 },
            actorName: actorName
        )
    }

    internal nonisolated static func parseDoubanCelebrityBundlePayloads(
        infoData: Data?,
        elessarData: Data? = nil,
        photosData: Data? = nil,
        worksData: Data? = nil,
        photosDataPages: [Data] = [],
        worksDataPages: [Data] = [],
        actorName: String = ""
    ) -> PartialActorBundle {
        var out = PartialActorBundle()

        func ingestInfoObject(_ info: [String: Any]) {
            let latin = firstNonEmpty(
                stringVal(info["latin_title"]),
                stringVal(info["latin_name"]),
                stringVal(info["en_name"])
            )
            if out.foreignName.isEmpty && !latin.isEmpty {
                out.foreignName = latin
            }
            if let profs = info["professions"] as? [Any] {
                let joined = profs.map { stringVal($0) }.filter { !$0.isEmpty }.joined(separator: " / ")
                if !joined.isEmpty && out.profession.isEmpty { out.profession = joined }
            }
            if out.birthday.isEmpty { out.birthday = stringVal(info["birthday"]) }
            if out.birthplace.isEmpty {
                out.birthplace = firstNonEmpty(stringVal(info["born_place"]), stringVal(info["birthplace"]))
            }
            if out.constellation.isEmpty { out.constellation = stringVal(info["constellation"]) }

            for bioKey in ["intro", "desc", "summary", "abstract"] {
                let rawBio = cleanBaikeHtmlText(stringVal(info[bioKey]))
                if rawBio.count > out.biography.count {
                    out.biography = rawBio
                }
            }

            if let extra = info["extra"] as? [String: Any] {
                if out.profession.isEmpty {
                    let shortInfo = stringVal(extra["short_info"])
                    if let slashPiece = shortInfo.components(separatedBy: "/").first {
                        let cleanProf = slashPiece.trimmingCharacters(in: .whitespacesAndNewlines)
                            .replacingOccurrences(of: " ", with: " / ")
                        if !cleanProf.isEmpty { out.profession = cleanProf }
                    }
                }
                if let pairs = extra["info"] as? [[Any]] {
                    for pair in pairs where pair.count >= 2 {
                        let k = stringVal(pair[0])
                        let v = cleanBaikeHtmlText(stringVal(pair[1]))
                        guard !v.isEmpty else { continue }
                        ingestMetadataKeyValue(key: k, value: v, into: &out)
                    }
                }
            }

            // Official primary HD cover / avatar (`/view/personage/raw/public/` or `/view/celebrity/l/public/`)
            var avatarRaw = ""
            if let coverMap = info["cover"] as? [String: Any],
               let largeMap = coverMap["large"] as? [String: Any]
            {
                avatarRaw = stringVal(largeMap["url"])
            }
            if avatarRaw.isEmpty, let coverImg = info["cover_img"] as? [String: Any] {
                avatarRaw = stringVal(coverImg["url"])
            }
            if avatarRaw.isEmpty, let avatarMap = info["avatar"] as? [String: Any] {
                avatarRaw = firstNonEmpty(stringVal(avatarMap["large"]), stringVal(avatarMap["normal"]))
            }
            if avatarRaw.isEmpty {
                avatarRaw = stringVal(info["cover_url"])
            }
            let normalizedSmallAvatar = CastAvatarService.normalizePortraitUrl(avatarRaw)
            if out.avatarUrl.isEmpty && !normalizedSmallAvatar.isEmpty {
                out.avatarUrl = normalizedSmallAvatar
            }
            let hdAvatar = upgradeToHdPhotoUrl(avatarRaw, forHero: true)
            if !hdAvatar.isEmpty && !out.heroPhotos.contains(where: { $0.url == hdAvatar }) {
                out.heroPhotos.append(
                    ActorHeroPhoto(
                        url: hdAvatar,
                        width: 1400,
                        height: 2000,
                        source: "douban-official",
                        qualityRankBonus: 0.20
                    )
                )
            }
        }

        if let infoData = infoData,
           let info = (try? JSONSerialization.jsonObject(with: infoData)) as? [String: Any]
        {
            ingestInfoObject(info)
        }
        if let elessarData = elessarData,
           let elessar = (try? JSONSerialization.jsonObject(with: elessarData)) as? [String: Any]
        {
            ingestInfoObject(elessar)
            // Extract Chinese roles from Elessar `work_collections` modules as well
            if let modules = elessar["modules"] as? [[String: Any]] {
                for mod in modules where stringVal(mod["type"]) == "work_collections" {
                    if let payload = mod["payload"] as? [String: Any],
                       let colls = payload["collections"] as? [[String: Any]]
                    {
                        for coll in colls {
                            for entry in (coll["works"] as? [[String: Any]]) ?? [] {
                                let subj = (entry["work"] as? [String: Any]) ?? (entry["subject"] as? [String: Any]) ?? entry
                                let title = stringVal(subj["title"])
                                guard !title.isEmpty, let roles = entry["roles"] as? [Any] else { continue }
                                let rawRole = roles.map { stringVal($0) }.filter { !$0.isEmpty }.joined(separator: " / ")
                                let cleanRole = sanitizeChineseWorkRole(rawRole)
                                if cleanRole.hasPrefix("饰 ") || cleanRole.hasPrefix("配音 ") {
                                    let norm = SeriesScraperService.normalizeWorkCoreTitle(title)
                                    if !norm.isEmpty { out.workRoleOverrides[norm] = cleanRole }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Parse multi-page high-res gallery (`celebrity/{id}/photos`), filtering out low-res / meme ratios
        // and ranking clean high-res solo studio portraits ahead of comment-heavy fan snapshots!
        let allPhotoPayloads = photosDataPages + (photosData.map { [$0] } ?? [])
        var scoredDoubanPhotos: [(photo: ActorHeroPhoto, quality: Double)] = []
        var seenPhotoUrls = Set(out.heroPhotos.map(\.url))

        for pData in allPhotoPayloads {
            guard let pObj = (try? JSONSerialization.jsonObject(with: pData)) as? [String: Any] else { continue }
            let list = (pObj["photos"] as? [[String: Any]]) ?? (pObj["items"] as? [[String: Any]]) ?? []
            for p in list {
                var rawUrl = ""
                var w = 0
                var h = 0
                if let imgMap = p["image"] as? [String: Any] {
                    if let rawImg = imgMap["raw"] as? [String: Any], !stringVal(rawImg["url"]).isEmpty {
                        rawUrl = stringVal(rawImg["url"])
                        w = intVal(rawImg["width"])
                        h = intVal(rawImg["height"])
                    } else if let large = imgMap["large"] as? [String: Any] {
                        rawUrl = stringVal(large["url"])
                        w = intVal(large["width"])
                        h = intVal(large["height"])
                    } else if let normal = imgMap["normal"] as? [String: Any] {
                        rawUrl = stringVal(normal["url"])
                        w = intVal(normal["width"])
                        h = intVal(normal["height"])
                    }
                }
                if rawUrl.isEmpty {
                    rawUrl = firstNonEmpty(stringVal(p["large"]), stringVal(p["image"]))
                }
                // Filter out low-resolution (< 720px) and extreme banner/comic strip aspect ratios
                if w > 0 && h > 0 {
                    let maxEdge = max(w, h)
                    let ratio = Double(w) / Double(h)
                    if maxEdge < 720 || ratio < 0.48 || ratio > 2.40 {
                        continue
                    }
                }
                let hdUrl = upgradeToHdPhotoUrl(rawUrl, forHero: true)
                guard !hdUrl.isEmpty, seenPhotoUrls.insert(hdUrl).inserted else { continue }

                let collections = doubleVal(p["collections_count"])
                let likers = doubleVal(p["likers_count"])
                let comments = doubleVal(p["comments_count"])
                let isEditorialPortraitAspect = (w > 0 && h > 0)
                    ? ((0.60...0.80).contains(Double(w) / Double(h)))
                    : false
                // Studio shoots get bookmarked (`collections_count` + `likers_count`) whereas gossip selfies get `comments`
                let curationRatio = (collections * 2.5 + likers) / max(1.0, comments + 10.0)
                let bonus = min(0.09, curationRatio * 0.015) + (isEditorialPortraitAspect ? 0.04 : 0.0)
                let quality = Double(max(w, h)) + curationRatio * 140.0 + (isEditorialPortraitAspect ? 240.0 : 0.0)

                scoredDoubanPhotos.append((
                    ActorHeroPhoto(
                        url: hdUrl,
                        width: w,
                        height: h,
                        source: (w > h && h > 0) ? "douban-still" : "douban-photo",
                        qualityRankBonus: bonus
                    ),
                    quality
                ))
            }
        }
        scoredDoubanPhotos.sort { $0.quality > $1.quality }
        out.heroPhotos.append(contentsOf: scoredDoubanPhotos.prefix(36).map(\.photo))

        // Parse multi-page filmography works (`celebrity/{id}/works`) — supporting `entry["work"]`!
        let allWorkPayloads = worksDataPages + (worksData.map { [$0] } ?? [])
        var seenIds = Set<String>()
        var globalRank = 0

        for wData in allWorkPayloads {
            guard let wObj = (try? JSONSerialization.jsonObject(with: wData)) as? [String: Any] else { continue }
            let rawWorks = (wObj["works"] as? [[String: Any]]) ?? (wObj["items"] as? [[String: Any]]) ?? []
            for entry in rawWorks {
                defer { globalRank += 1 }
                let subj = (entry["work"] as? [String: Any])
                    ?? (entry["subject"] as? [String: Any])
                    ?? (entry["target"] as? [String: Any])
                    ?? entry
                let sid = stringVal(subj["id"])
                let title = stringVal(subj["title"])
                guard !title.isEmpty else { continue }
                let dedupId = sid.isEmpty ? title : sid
                guard seenIds.insert(dedupId).inserted else { continue }

                var poster = ""
                if let pic = subj["pic"] as? [String: Any] {
                    poster = firstNonEmpty(stringVal(pic["large"]), stringVal(pic["normal"]))
                }
                if poster.isEmpty, let coverMap = subj["cover"] as? [String: Any],
                   let largeCover = coverMap["large"] as? [String: Any]
                {
                    poster = stringVal(largeCover["url"])
                }
                if poster.isEmpty {
                    poster = firstNonEmpty(
                        stringVal(subj["cover_url"]),
                        stringVal((subj["images"] as? [String: Any])?["large"])
                    )
                }
                poster = CastAvatarService.normalizePortraitUrl(poster)

                var year = stringVal(subj["year"])
                var releaseDate = stringVal(subj["release_date"])
                if releaseDate.isEmpty, let pubdates = subj["pubdates"] as? [Any], let firstPub = pubdates.first {
                    let pubStr = stringVal(firstPub)
                    if let parenIdx = pubStr.firstIndex(of: "(") {
                        releaseDate = String(pubStr[..<parenIdx])
                    } else {
                        releaseDate = pubStr
                    }
                }
                if releaseDate.isEmpty, let pubdates = subj["pubdate"] as? [Any], let firstPub = pubdates.first {
                    let pubStr = stringVal(firstPub)
                    if let parenIdx = pubStr.firstIndex(of: "(") {
                        releaseDate = String(pubStr[..<parenIdx])
                    } else {
                        releaseDate = pubStr
                    }
                }
                if year.isEmpty && releaseDate.count >= 4 {
                    year = String(releaseDate.prefix(4))
                }
                if year.isEmpty {
                    let subText = stringVal(subj["card_subtitle"])
                    if subText.count >= 4, let y = Int(subText.prefix(4)), y >= 1900 && y <= 2100 {
                        year = "\(y)"
                    }
                }
                if releaseDate.isEmpty { releaseDate = year }

                var ratingVal: Double = 0
                var ratingCount: Double = 0
                if let ratingMap = subj["rating"] as? [String: Any] {
                    ratingVal = doubleVal(ratingMap["value"])
                    ratingCount = doubleVal(ratingMap["count"])
                }

                var rawRoleLabel = ""
                if let roles = entry["roles"] as? [Any] {
                    rawRoleLabel = roles.map { stringVal($0) }.filter { !$0.isEmpty }.joined(separator: " / ")
                } else if let roles = subj["roles"] as? [Any] {
                    rawRoleLabel = roles.map { stringVal($0) }.filter { !$0.isEmpty }.joined(separator: " / ")
                }
                let sanitizedRole = sanitizeChineseWorkRole(rawRoleLabel)
                let subtype = stringVal(subj["subtype"]).lowercased()
                let mediaType = (subtype == "tv" || stringVal(subj["type"]).lowercased() == "tv") ? "tv" : "movie"
                let cardSub = stringVal(subj["card_subtitle"])
                let genres = ((subj["genres"] as? [Any]) ?? []).map { stringVal($0) }.filter { !$0.isEmpty }
                let countryArea = extractCountryAreaFromDoubanSubtitle(cardSub)
                let category = inferWorkCategory(
                    mediaType: mediaType,
                    title: title,
                    rawRole: rawRoleLabel.isEmpty ? sanitizedRole : rawRoleLabel,
                    genres: genres,
                    cardSubtitle: cardSub
                )
                let doubanBirthYear: Int? = {
                    if out.birthday.count >= 4, let y = Int(out.birthday.prefix(4)), (1900...2025).contains(y) {
                        return y
                    }
                    return nil
                }()
                if shouldExcludeSpuriousActorWork(
                    title: title,
                    category: category,
                    mediaType: mediaType,
                    rawRole: rawRoleLabel.isEmpty ? sanitizedRole : rawRoleLabel,
                    year: year,
                    countryArea: countryArea,
                    cardSubtitle: cardSub,
                    actorName: actorName,
                    actorBirthYear: doubanBirthYear,
                    actorNationality: out.nationality,
                    actorBirthplace: out.birthplace
                ) {
                    continue
                }
                let popularityScore = max(1.0, Double(max(0, 100 - globalRank))) + log10(max(1.0, ratingCount + 1.0)) * 22.0

                let workId = "douban-\(dedupId)"
                if !cardSub.isEmpty {
                    out.doubanWorkSubtitlesById[workId] = cardSub
                }

                out.works.append(
                    ActorFilmographyItem(
                        id: workId,
                        title: title,
                        subtitleRole: category == .variety ? "本人" : sanitizedRole,
                        posterUrl: poster,
                        year: year,
                        releaseDate: releaseDate,
                        popularity: popularityScore,
                        rating: ratingVal,
                        mediaType: mediaType,
                        workCategory: category,
                        countryArea: countryArea
                    )
                )
            }
        }

        for (k, v) in extractWorkRoleMapFromChineseText(out.biography) where out.workRoleOverrides[k] == nil {
            out.workRoleOverrides[k] = v
        }
        return out
    }

    private nonisolated static func lookupDoubanCelebrityId(
        actorName: String,
        session: URLSession
    ) async -> String? {
        let enc = encodeQuery(actorName)
        if let suggestUrl = URL(string: "https://movie.douban.com/j/subject_suggest?q=\(enc)"),
           let data = await getDoubanJson(url: suggestUrl, referer: "https://movie.douban.com/", session: session),
           let list = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]]
        {
            // First pass: exact name match
            for item in list {
                let type = stringVal(item["type"]).lowercased()
                let title = stringVal(item["title"])
                let cid = stringVal(item["id"])
                if type == "celebrity", !cid.isEmpty, title == actorName {
                    return cid
                }
            }
            // Second pass: prefix/alias match (only when lengths are compatible so 2-char names don't match 3-char strangers)
            for item in list {
                let type = stringVal(item["type"]).lowercased()
                let title = stringVal(item["title"])
                let cid = stringVal(item["id"])
                if type == "celebrity", !cid.isEmpty,
                   (title.hasPrefix("\(actorName)·") || title.hasPrefix("\(actorName) "))
                {
                    return cid
                }
            }
        }

        if let wxUrl = URL(string: "https://m.douban.com/rexxar/api/v2/search/weixin?q=\(enc)&count=8"),
           let data = await getDoubanJson(url: wxUrl, referer: "https://m.douban.com/", session: session),
           let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        {
            let items = (obj["items"] as? [[String: Any]]) ?? []
            for entry in items {
                let tType = stringVal(entry["target_type"]).lowercased()
                let target = (entry["target"] as? [String: Any]) ?? entry
                let name = firstNonEmpty(stringVal(target["name"]), stringVal(target["title"]))
                let cid = stringVal(target["id"])
                if (tType == "celebrity" || stringVal(entry["layout"]).lowercased().contains("celebrity")),
                   !cid.isEmpty,
                   name == actorName
                {
                    return cid
                }
            }
        }
        return nil
    }

    private nonisolated static func fetchBaiduBaikeActorBundle(
        actorName: String,
        session: URLSession
    ) async -> PartialActorBundle? {
        let enc = encodeQuery(actorName)
        guard let url = URL(string: "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key=\(enc)"),
              let data = await getDoubanJson(url: url, referer: "https://baike.baidu.com/", session: session),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }

        // Strictly reject homonym politicians/officials (`王新军` 水利厅厅长), professors, executives, and non-human lemmas!
        guard CastAvatarService.isVerifiedEntertainmentBaikePayload(obj, expectedName: actorName) else {
            return nil
        }

        var out = PartialActorBundle()
        let rawAbstract = cleanBaikeHtmlText(stringVal(obj["abstract"]))
        if !rawAbstract.isEmpty {
            out.biography = rawAbstract
            out.workRoleOverrides = extractWorkRoleMapFromChineseText(rawAbstract)
        }

        let rawImgUrl = stringVal(obj["image"])
        let smallAvatar = CastAvatarService.normalizePortraitUrl(rawImgUrl)
        if !smallAvatar.isEmpty {
            out.avatarUrl = smallAvatar
        }
        let img = upgradeToHdPhotoUrl(rawImgUrl, forHero: true)
        if !img.isEmpty {
            let w = max(900, intVal(obj["imageWidth"]))
            let h = max(1200, intVal(obj["imageHeight"]))
            out.heroPhotos.append(
                ActorHeroPhoto(
                    url: img,
                    width: w,
                    height: h,
                    source: "baike-official",
                    qualityRankBonus: 0.22
                )
            )
        }

        if let cards = obj["card"] as? [[String: Any]] {
            for c in cards {
                let k = cleanBaikeHtmlText(stringVal(c["name"]))
                let rawVals = (c["value"] as? [Any]) ?? []
                let val = rawVals
                    .map { cleanBaikeHtmlText(stringVal($0)) }
                    .filter { !$0.isEmpty }
                    .joined(separator: " / ")
                guard !val.isEmpty else { continue }
                ingestMetadataKeyValue(key: k, value: val, into: &out)
            }
        }

        return out
    }

    /// Parses 360 Baike (`baike.so.com`) structured actor infobox attributes (`身高`, `体重`, `三围`, `血型`, `星座`,
    /// `MBTI`, `毕业院校`) — especially valuable for Korean/Japanese/HK/TW actors whose 2-character Chinese names
    /// disambiguate cleanly on 360 Baike (e.g. `柳真(韩国女歌手、演员)`).
    private nonisolated static func fetchSoBaikeActorBundle(
        actorName: String,
        session: URLSession
    ) async -> PartialActorBundle? {
        let enc = encodeQuery(actorName)
        guard let url = URL(string: "https://baike.so.com/doc/search?word=\(enc)") else { return nil }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 5)
        req.httpMethod = "GET"
        req.setValue(desktopUa, forHTTPHeaderField: "User-Agent")
        req.setValue("https://baike.so.com/", forHTTPHeaderField: "Referer")
        guard let (data, resp) = try? await session.marcoData(for: req),
              let http = resp as? HTTPURLResponse,
              (200...299).contains(http.statusCode),
              data.count <= 900_000,
              let html = String(data: data, encoding: .utf8)
        else { return nil }

        // Verify page `<title>` belongs to the requested actor
        if let titleRange = html.range(of: #"<title>([^<]+)</title>"#, options: .regularExpression) {
            let pageTitle = cleanBaikeHtmlText(String(html[titleRange]))
            guard pageTitle.hasPrefix(actorName) else { return nil }
            let actorCues = ["演员", "歌手", "导演", "编剧", "艺人", "模特", "配音"]
            if pageTitle.contains("(") && !actorCues.contains(where: { pageTitle.contains($0) }) {
                if !html.contains("影视作品") && !html.contains("代表作品") && !html.contains("参演电视") {
                    return nil
                }
            }
        } else {
            return nil
        }

        var out = PartialActorBundle()
        if let pairRegex = try? NSRegularExpression(
            pattern: #"class="[^"]*cardlist-name[^"]*"[^>]*>([\s\S]{1,40}?)</p>\s*<p[^>]*class="[^"]*cardlist-value[^"]*"[^>]*>([\s\S]{1,260}?)</p>"#,
            options: []
        ) {
            let ns = html as NSString
            let matches = pairRegex.matches(in: html, range: NSRange(location: 0, length: ns.length))
            for m in matches.prefix(28) where m.numberOfRanges >= 3 {
                let k = cleanBaikeHtmlText(ns.substring(with: m.range(at: 1)))
                let v = cleanBaikeHtmlText(ns.substring(with: m.range(at: 2)))
                guard !k.isEmpty, !v.isEmpty else { continue }
                ingestMetadataKeyValue(key: k, value: v, into: &out)
            }
        }

        // Extract structured filmography tables (`首播时间/上映时间 | 剧名/片名 | 扮演角色 | 导演`) after stripping
        // hidden CSS anti-scrape noise leaf tags (`<strong class="a8fej8j23ru">...</strong>`).
        let parsedTables = parseSoBaikeFilmographyTables(html)
        out.workRoleOverrides = parsedTables.byTitle
        out.tableRoleEntries = parsedTables.entries
        return out
    }

    /// Strips `<script>` blocks, identifies CSS classes marked invisible (`display:none`, `visibility:hidden`,
    /// `font-size:0`, `width:.1px` / `height:.1px`) inside `<style>` blocks, removes ONLY leaf elements bearing
    /// those hidden classes so container `<div>`s are never touched, and then strips `<style>` blocks.
    internal nonisolated static func stripSoBaikeHiddenNoiseElements(_ rawHtml: String) -> String {
        guard !rawHtml.isEmpty else { return "" }
        // 1. Strip `<script>` BEFORE `<style>` so `"<style"` substrings inside inline JS never swallow body HTML.
        var html = rawHtml.replacingOccurrences(
            of: #"(?i)<script\b[^>]*>[\s\S]*?</script>"#,
            with: "",
            options: .regularExpression
        )

        // 2. Collect hidden CSS class names from `<style>` blocks.
        var hiddenClasses = Set<String>()
        if let styleRegex = try? NSRegularExpression(pattern: #"(?i)<style\b[^>]*>([\s\S]*?)</style>"#),
           let ruleRegex = try? NSRegularExpression(pattern: #"([^{}]+)\{([^{}]*)\}"#),
           let hideBodyRegex = try? NSRegularExpression(
               pattern: #"(?i)(?:display\s*:\s*none|visibility\s*:\s*hidden|font-size\s*:\s*0(?:\b|px)|width\s*:\s*0?\.?1px|height\s*:\s*0?\.?1px)"#
           ),
           let classTokenRegex = try? NSRegularExpression(pattern: #"\.([A-Za-z_][A-Za-z0-9_\-]*)"#)
        {
            let nsHtml = html as NSString
            for sm in styleRegex.matches(in: html, range: NSRange(location: 0, length: nsHtml.length)) where sm.numberOfRanges >= 2 {
                let css = nsHtml.substring(with: sm.range(at: 1))
                let nsCss = css as NSString
                for rm in ruleRegex.matches(in: css, range: NSRange(location: 0, length: nsCss.length)) where rm.numberOfRanges >= 3 {
                    let selectors = nsCss.substring(with: rm.range(at: 1))
                    let body = nsCss.substring(with: rm.range(at: 2))
                    let nsBody = body as NSString
                    guard hideBodyRegex.firstMatch(in: body, range: NSRange(location: 0, length: nsBody.length)) != nil else {
                        continue
                    }
                    let nsSel = selectors as NSString
                    for cm in classTokenRegex.matches(in: selectors, range: NSRange(location: 0, length: nsSel.length)) where cm.numberOfRanges >= 2 {
                        let cls = nsSel.substring(with: cm.range(at: 1))
                        if !cls.isEmpty {
                            hiddenClasses.insert(cls)
                        }
                    }
                }
            }
        }

        // 3. Remove leaf-only (`[^<]*`) tags carrying any hidden noise class (2 passes for adjacent/single-nested spans).
        if !hiddenClasses.isEmpty {
            let escaped = hiddenClasses.sorted().map { NSRegularExpression.escapedPattern(for: $0) }.joined(separator: "|")
            let leafPattern = #"(?i)<([A-Za-z0-9]+)\b[^>]*\bclass\s*=\s*["']?[^"'>]*\b(?:"# + escaped + #")\b[^"'>]*["']?[^>]*>[^<]*</\1>"#
            for _ in 0..<2 {
                let next = html.replacingOccurrences(of: leafPattern, with: "", options: .regularExpression)
                if next == html { break }
                html = next
            }
        }

        // 4. Strip `<style>` blocks.
        html = html.replacingOccurrences(
            of: #"(?i)<style\b[^>]*>[\s\S]*?</style>"#,
            with: "",
            options: .regularExpression
        )
        return html
    }

    /// Parses structured filmography `<table>`s (`参演电视剧` / `参演电影`) from 360 Baike HTML into clean
    /// Chinese character roles (`饰 xxx`) keyed by normalized title plus structured year+director entries.
    internal nonisolated static func parseSoBaikeFilmographyTables(
        _ rawHtml: String
    ) -> (byTitle: [String: String], entries: [StructuredTableRoleEntry]) {
        let html = stripSoBaikeHiddenNoiseElements(rawHtml)
        guard !html.isEmpty,
              let tableRegex = try? NSRegularExpression(pattern: #"(?i)<table\b[^>]*>([\s\S]*?)</table>"#),
              let trRegex = try? NSRegularExpression(pattern: #"(?i)<tr\b[^>]*>([\s\S]*?)</tr>"#),
              let cellRegex = try? NSRegularExpression(pattern: #"(?i)<t[dh]\b[^>]*>([\s\S]*?)</t[dh]>"#)
        else {
            return ([:], [])
        }

        var byTitle: [String: String] = [:]
        var entries: [StructuredTableRoleEntry] = []

        let nsHtml = html as NSString
        for tm in tableRegex.matches(in: html, range: NSRange(location: 0, length: nsHtml.length)) where tm.numberOfRanges >= 2 {
            let tableBody = nsHtml.substring(with: tm.range(at: 1))
            let nsTable = tableBody as NSString
            var rows: [[String]] = []
            for rm in trRegex.matches(in: tableBody, range: NSRange(location: 0, length: nsTable.length)) where rm.numberOfRanges >= 2 {
                let rowBody = nsTable.substring(with: rm.range(at: 1))
                let nsRow = rowBody as NSString
                var cells: [String] = []
                for cm in cellRegex.matches(in: rowBody, range: NSRange(location: 0, length: nsRow.length)) where cm.numberOfRanges >= 2 {
                    let cellText = cleanBaikeHtmlText(nsRow.substring(with: cm.range(at: 1)))
                        .replacingOccurrences(of: "\n", with: " ")
                        .replacingOccurrences(of: #"\[\d+\]"#, with: "", options: .regularExpression)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    cells.append(cellText)
                }
                if !cells.isEmpty {
                    rows.append(cells)
                }
            }

            guard rows.count >= 2 else { continue }
            let headers = rows[0].map {
                $0.replacingOccurrences(of: " ", with: "").replacingOccurrences(of: "　", with: "")
            }
            let blockedHeaders = ["歌曲", "单曲", "专辑", "获奖", "奖项", "演唱会", "杂志"]
            if headers.contains(where: { h in blockedHeaders.contains(where: { h.contains($0) }) }) {
                continue
            }

            var titleIdx: Int?
            var roleIdx: Int?
            var yearIdx: Int?
            var directorIdx: Int?
            for (idx, h) in headers.enumerated() {
                if roleIdx == nil && (h.contains("扮演角色") || h.contains("饰演角色") || h == "角色" || h.contains("角色") || h == "饰演" || h == "扮演") {
                    roleIdx = idx
                } else if titleIdx == nil && (h.contains("剧名") || h.contains("片名") || h.contains("电影") || h.contains("电视") || h.contains("作品")) {
                    titleIdx = idx
                } else if yearIdx == nil && (h.contains("时间") || h.contains("年份") || h.contains("年代")) {
                    yearIdx = idx
                } else if directorIdx == nil && h.contains("导演") {
                    directorIdx = idx
                }
            }
            guard let tIdx = titleIdx, let rIdx = roleIdx, tIdx != rIdx else { continue }

            let skipPlaceholders: Set<String> = [
                "", "-", "--", "---", "—", "——", "未知", "待定", "暂无", "不详",
                "客串", "友情客串", "特别客串", "特别出演", "友情出演",
            ]
            for row in rows.dropFirst() {
                guard tIdx < row.count, rIdx < row.count else { continue }
                let rawTitleCell = row[tIdx]
                    .replacingOccurrences(of: "《", with: "")
                    .replacingOccurrences(of: "》", with: "")
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                let rawRoleCell = row[rIdx].trimmingCharacters(in: .whitespacesAndNewlines)
                guard !skipPlaceholders.contains(rawTitleCell), !skipPlaceholders.contains(rawRoleCell) else {
                    continue
                }

                let sanitizedRole = sanitizeChineseWorkRole(convertTraditionalToSimplifiedChinese(rawRoleCell), isCrew: false)
                guard sanitizedRole.hasPrefix("饰 ") || sanitizedRole.hasPrefix("配音 ") else {
                    continue
                }

                let yearStr: String = {
                    guard let yIdx = yearIdx, yIdx < row.count, let y = extractFirstFourDigitYear(from: row[yIdx]) else {
                        return ""
                    }
                    return String(y)
                }()
                let directors: [String] = {
                    guard let dIdx = directorIdx, dIdx < row.count else { return [] }
                    return row[dIdx]
                        .components(separatedBy: CharacterSet(charactersIn: "/,，、;； "))
                        .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                        .filter { $0.count >= 2 && !skipPlaceholders.contains($0) }
                }()

                let simplifiedTitle = convertTraditionalToSimplifiedChinese(rawTitleCell)
                let norm = SeriesScraperService.normalizeWorkCoreTitle(simplifiedTitle)
                guard !norm.isEmpty else { continue }
                if byTitle[norm] == nil {
                    byTitle[norm] = sanitizedRole
                }
                entries.append(
                    StructuredTableRoleEntry(
                        rawTitle: simplifiedTitle,
                        normTitle: norm,
                        year: yearStr,
                        directors: directors,
                        role: sanitizedRole
                    )
                )
            }
        }

        return (byTitle, entries)
    }

    internal nonisolated static func ingestMetadataKeyValue(
        key rawKey: String,
        value rawVal: String,
        into out: inout PartialActorBundle
    ) {
        let k = rawKey
            .replacingOccurrences(of: "　", with: "")
            .replacingOccurrences(of: " ", with: "")
            .replacingOccurrences(of: "：", with: "")
            .replacingOccurrences(of: ":", with: "")
        let v = rawVal.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !k.isEmpty, !v.isEmpty else { return }

        let kUpper = k.uppercased()
        if (k.contains("外文") || k.contains("英文")) && out.foreignName.isEmpty {
            out.foreignName = v
        } else if k.contains("国籍") && out.nationality.isEmpty {
            out.nationality = v
        } else if k.contains("职业") && out.profession.isEmpty {
            out.profession = v
        } else if (k.contains("出生日期") || k == "出生" || k == "生日") && out.birthday.isEmpty {
            out.birthday = v
        } else if (k.contains("出生地") || k.contains("籍贯")) && out.birthplace.isEmpty {
            out.birthplace = v
        } else if k.contains("星座") && out.constellation.isEmpty {
            out.constellation = v
        } else if k.contains("身高") && out.height.isEmpty {
            out.height = normalizeMetricUnit(v, defaultUnit: "cm")
        } else if k.contains("体重") && out.weight.isEmpty {
            out.weight = normalizeMetricUnit(v, defaultUnit: "kg")
        } else if (k.contains("三围") || k.contains("胸围")) && out.measurements.isEmpty {
            out.measurements = v
        } else if k.contains("血型") && out.bloodType.isEmpty {
            out.bloodType = v.hasSuffix("型") ? v : (v.count <= 3 ? "\(v.uppercased())型" : v)
        } else if (kUpper.contains("MBTI") || kUpper.contains("IMBT") || k.contains("人格类型") || k.contains("性格类型")) && out.mbti.isEmpty {
            out.mbti = extractValidMbtiCode(from: v) ?? v.uppercased()
        } else if (k.contains("毕业院校") || k.contains("毕业学校") || k == "院校" || k == "母校") && out.almaMater.isEmpty {
            out.almaMater = v
        } else if kUpper.contains("IMDB") && out.imdbId.isEmpty {
            out.imdbId = v
        }
    }

    // MARK: - 7. Bundle Merging & Local Catalog Cross-Linking

    internal nonisolated static func mergeActorBundles(
        member: CastMember,
        tmdb: PartialActorBundle?,
        douban: PartialActorBundle?,
        baike: PartialActorBundle?,
        soBaike: PartialActorBundle? = nil,
        localCatalogVideos: [CmsVideo],
        localMatchedWorks: [ActorFilmographyItem]
    ) -> ActorProfileDetail {
        let cleanActorName = member.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let rawForeignName = firstNonEmpty(douban?.foreignName, soBaike?.foreignName, baike?.foreignName, tmdb?.foreignName)
        let nationality = firstNonEmpty(baike?.nationality, soBaike?.nationality, douban?.nationality)
        let profession = firstNonEmpty(
            baike?.profession,
            douban?.profession,
            soBaike?.profession,
            tmdb?.profession,
            member.role.isEmpty ? "演员" : sanitizeChineseWorkRole(member.role)
        )
        let birthday = firstNonEmpty(douban?.birthday, baike?.birthday, soBaike?.birthday, tmdb?.birthday)
        let birthplace = firstNonEmpty(douban?.birthplace, baike?.birthplace, soBaike?.birthplace, tmdb?.birthplace)
        let constellation = firstNonEmpty(
            baike?.constellation,
            soBaike?.constellation,
            douban?.constellation,
            inferConstellation(fromBirthday: birthday)
        )
        let height = firstNonEmpty(baike?.height, soBaike?.height, douban?.height)
        let weight = firstNonEmpty(baike?.weight, soBaike?.weight, douban?.weight)
        let measurements = firstNonEmpty(baike?.measurements, soBaike?.measurements, douban?.measurements)
        let bloodType = firstNonEmpty(baike?.bloodType, soBaike?.bloodType, douban?.bloodType)

        // Choose the most complete untruncated Chinese biography first
        let biography: String = {
            let candidates = [
                douban?.biography ?? "",
                tmdb?.biography ?? "",
                baike?.biography ?? "",
                soBaike?.biography ?? "",
            ]
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

            let chineseBios = candidates.filter { containsCjk($0) && $0.count >= 24 }
            if !chineseBios.isEmpty {
                // Prefer full untruncated biography (not ending with `...` truncation) with richest detail
                let nonTruncated = chineseBios.filter { !$0.hasSuffix("...") && !$0.hasSuffix("…") }
                if let bestFull = nonTruncated.max(by: { $0.count < $1.count }), bestFull.count >= 60 {
                    return bestFull
                }
                return chineseBios.max(by: { $0.count < $1.count }) ?? chineseBios[0]
            }
            return candidates.first ?? ""
        }()

        let almaMater = firstNonEmpty(
            baike?.almaMater,
            soBaike?.almaMater,
            douban?.almaMater,
            extractAlmaMater(fromBiography: biography)
        )
        let mbti = firstNonEmpty(
            baike?.mbti,
            soBaike?.mbti,
            douban?.mbti,
            extractValidMbtiCode(from: biography)
        )

        let formattedSubtitleName = formatActorSubtitleName(
            actorName: cleanActorName,
            rawForeignName: rawForeignName,
            nationality: nationality,
            birthplace: birthplace,
            biography: biography
        )

        // Merge official studio portraits FIRST (`tmdb-profile`, `baike-official`, `douban-official`),
        // followed by curated high-res gallery portraits & widescreen character stills!
        var mergedPhotos: [ActorHeroPhoto] = []
        var seenPhotoUrls = Set<String>()
        func appendPhoto(_ p: ActorHeroPhoto) {
            let clean = p.url.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !clean.isEmpty, seenPhotoUrls.insert(clean).inserted else { return }
            mergedPhotos.append(p)
        }

        for p in (tmdb?.heroPhotos ?? []) where p.isOfficialStudio { appendPhoto(p) }
        for p in (baike?.heroPhotos ?? []) where p.isOfficialStudio { appendPhoto(p) }
        for p in (douban?.heroPhotos ?? []) where p.isOfficialStudio { appendPhoto(p) }
        for p in (tmdb?.heroPhotos ?? []) where !p.isOfficialStudio { appendPhoto(p) }
        for p in (douban?.heroPhotos ?? []) where !p.isOfficialStudio { appendPhoto(p) }
        for p in (baike?.heroPhotos ?? []) where !p.isOfficialStudio { appendPhoto(p) }

        let upgradedSeed = upgradeToHdPhotoUrl(member.avatarUrl, forHero: true)
        let isUnverifiedBaikeSeed = (baike == nil && upgradedSeed.lowercased().contains("bcebos.com") && !mergedPhotos.isEmpty)
        if !upgradedSeed.isEmpty && !isUnverifiedBaikeSeed {
            appendPhoto(ActorHeroPhoto(url: upgradedSeed, width: 720, height: 1020, source: "seed-avatar"))
        }

        // Prioritize verified entertainment portraits (`douban`, `tmdb`, verified `baike`) ahead of `member.avatarUrl`
        // so any stale unverified seed avatar cannot pollute the floating actor badge!
        let safeSeedAvatar = isUnverifiedBaikeSeed ? "" : CastAvatarService.normalizePortraitUrl(member.avatarUrl)
        let resolvedAvatarUrl = firstNonEmpty(
            douban?.avatarUrl,
            tmdb?.avatarUrl,
            baike?.avatarUrl,
            safeSeedAvatar,
            mergedPhotos.first(where: { !$0.isLandscape })?.url,
            mergedPhotos.first?.url
        )

        // Combine Chinese character role overrides across 360 Baike structured tables, Baidu Baike, Douban Elessar, and TMDB zh-TW
        var roleOverrides: [String: String] = [:]
        for src in [soBaike?.workRoleOverrides, baike?.workRoleOverrides, douban?.workRoleOverrides, tmdb?.workRoleOverrides] {
            guard let src else { continue }
            for (k, v) in src where roleOverrides[k] == nil {
                roleOverrides[k] = v
            }
        }
        for (k, v) in extractWorkRoleMapFromChineseText(biography) where roleOverrides[k] == nil {
            roleOverrides[k] = v
        }

        var localCandidatesByNormTitle: [String: [CmsVideo]] = [:]
        for v in localCatalogVideos {
            let norm = SeriesScraperService.normalizeWorkCoreTitle(v.title)
            if !norm.isEmpty {
                localCandidatesByNormTitle[norm, default: []].append(v)
            }
        }

        let mergedBirthYear: Int? = {
            if birthday.count >= 4, let y = Int(birthday.prefix(4)), (1900...2025).contains(y) {
                return y
            }
            return nil
        }()

        // Merge works across Douban + TMDB + Local Catalog, strictly preferring specific Chinese `饰 xxx` roles!
        var mergedWorks: [ActorFilmographyItem] = []
        var indexByNormTitle: [String: Int] = [:]

        func isGenericRole(_ role: String) -> Bool {
            role.isEmpty || role == "主演" || role == "演员" || role == "参演作品"
        }

        func upsertWork(_ item: ActorFilmographyItem) {
            if shouldExcludeSpuriousActorWork(
                title: item.title,
                category: item.workCategory,
                mediaType: item.mediaType,
                rawRole: item.subtitleRole,
                year: item.year,
                countryArea: item.countryArea,
                actorName: cleanActorName,
                actorBirthYear: mergedBirthYear,
                actorNationality: nationality,
                actorBirthplace: birthplace
            ) {
                return
            }

            let norm = SeriesScraperService.normalizeWorkCoreTitle(item.title)
            let key = norm.isEmpty ? item.title.lowercased() : norm
            let matchedLocal = item.matchedLocalVideo ?? findCompatibleLocalCatalogVideo(
                for: item,
                actorName: cleanActorName,
                candidates: localCandidatesByNormTitle[norm] ?? []
            )
            var incomingRole = sanitizeChineseWorkRole(item.subtitleRole)
            if item.workCategory == .variety {
                incomingRole = "本人"
            } else if isGenericRole(incomingRole) {
                if let overrideRole = roleOverrides[norm] {
                    incomingRole = overrideRole
                } else if let entries = soBaike?.tableRoleEntries, !entries.isEmpty, item.year.count >= 4 {
                    // Cross-language title rescue (e.g. 360 Baike `Style` 2009 dir. `吴钟禄` <-> Douban `风格` 2009 dir. `吴钟禄` -> `饰 李徐晶`)
                    let itemYear = String(item.year.prefix(4))
                    let cardSub = douban?.doubanWorkSubtitlesById[item.id] ?? ""
                    if !cardSub.isEmpty,
                       let matched = entries.first(where: { entry in
                           entry.year == itemYear
                               && !entry.directors.isEmpty
                               && entry.directors.contains(where: { cardSub.contains($0) })
                       })
                    {
                        incomingRole = matched.role
                    }
                }
            }

            if let idx = indexByNormTitle[key] {
                let prev = mergedWorks[idx]
                let mergedPoster = !prev.posterUrl.isEmpty ? prev.posterUrl : (!item.posterUrl.isEmpty ? item.posterUrl : (matchedLocal?.poster ?? ""))
                let mergedYear = !prev.year.isEmpty ? prev.year : (!item.year.isEmpty ? item.year : (matchedLocal?.year ?? ""))
                let mergedDate = prev.releaseDate.count >= item.releaseDate.count ? prev.releaseDate : item.releaseDate
                let mergedPop = max(prev.popularity, item.popularity)
                let mergedRating = max(prev.rating, item.rating)
                let mergedCategory: ActorWorkCategory = (prev.workCategory == .variety || item.workCategory == .variety)
                    ? .variety
                    : prev.workCategory
                let mergedArea = !prev.countryArea.isEmpty ? prev.countryArea : (!item.countryArea.isEmpty ? item.countryArea : (matchedLocal?.area ?? ""))
                let mergedRole: String
                if mergedCategory == .variety {
                    mergedRole = "本人"
                } else {
                    mergedRole = (isGenericRole(prev.subtitleRole) && !isGenericRole(incomingRole))
                        ? incomingRole
                        : prev.subtitleRole
                }
                mergedWorks[idx] = ActorFilmographyItem(
                    id: prev.id,
                    title: prev.title,
                    subtitleRole: mergedRole,
                    posterUrl: mergedPoster,
                    year: mergedYear,
                    releaseDate: mergedDate,
                    popularity: mergedPop,
                    rating: mergedRating,
                    mediaType: prev.mediaType,
                    workCategory: mergedCategory,
                    countryArea: mergedArea,
                    matchedLocalVideo: prev.matchedLocalVideo ?? matchedLocal
                )
            } else {
                indexByNormTitle[key] = mergedWorks.count
                mergedWorks.append(
                    ActorFilmographyItem(
                        id: item.id,
                        title: item.title,
                        subtitleRole: incomingRole,
                        posterUrl: !item.posterUrl.isEmpty ? item.posterUrl : (matchedLocal?.poster ?? ""),
                        year: !item.year.isEmpty ? item.year : (matchedLocal?.year ?? ""),
                        releaseDate: item.releaseDate,
                        popularity: item.popularity,
                        rating: item.rating,
                        mediaType: item.mediaType,
                        workCategory: item.workCategory,
                        countryArea: !item.countryArea.isEmpty ? item.countryArea : (matchedLocal?.area ?? ""),
                        matchedLocalVideo: matchedLocal
                    )
                )
            }
        }

        for w in douban?.works ?? [] { upsertWork(w) }
        for w in tmdb?.works ?? [] { upsertWork(w) }
        for w in localMatchedWorks { upsertWork(w) }

        mergedWorks = inheritFranchiseRoles(on: mergedWorks)

        return ActorProfileDetail(
            actorName: cleanActorName,
            foreignName: formattedSubtitleName,
            profession: profession,
            birthday: birthday,
            birthplace: birthplace,
            constellation: constellation,
            height: height,
            weight: weight,
            measurements: measurements,
            bloodType: bloodType,
            mbti: mbti,
            almaMater: almaMater,
            biography: biography,
            avatarUrl: resolvedAvatarUrl,
            heroPhotos: mergedPhotos,
            works: mergedWorks
        )
    }

    /// Propagates an actor's unambiguous character role across sibling seasons (`顶楼 第一季` -> `顶楼 第三季`: `饰 沈秀莲`)
    /// and 3+ CJK colon-prefixed spin-off movies/series (`雅典娜：战争女神` -> `雅典娜：无间谍局`: `饰 韩在熙`).
    internal nonisolated static func inheritFranchiseRoles(on works: [ActorFilmographyItem]) -> [ActorFilmographyItem] {
        guard works.count >= 2 else { return works }

        func isSpecificCharacterRole(_ role: String) -> Bool {
            role.hasPrefix("饰 ") || role.hasPrefix("配音 ")
        }

        func seasonStrippedStem(_ title: String) -> String {
            let stripped = title.replacingOccurrences(
                of: #"(?i)[\s·:：\-]*(?:第[一二三四五六七八九十百0-9]+\s*[季部篇辑]|Season\s*\d+|S\d+|Part\s*\d+|[ⅠⅡⅢⅣⅤⅥ]+)$"#,
                with: "",
                options: .regularExpression
            )
            let norm = SeriesScraperService.normalizeWorkCoreTitle(stripped).replacingOccurrences(
                of: #"(?:第\d+[季部篇辑]|\d+)$"#,
                with: "",
                options: .regularExpression
            )
            return norm.count >= 2 ? norm : ""
        }

        func colonPrefixStem(_ title: String) -> String {
            let parts = title.components(separatedBy: CharacterSet(charactersIn: "：:"))
            guard parts.count >= 2 else { return "" }
            let head = parts[0].trimmingCharacters(in: .whitespacesAndNewlines)
            let norm = SeriesScraperService.normalizeWorkCoreTitle(head)
            return (norm.count >= 3 && containsCjk(norm)) ? norm : ""
        }

        var seasonRoleSets: [String: Set<String>] = [:]
        var colonRoleSets: [String: Set<String>] = [:]
        for w in works where w.workCategory != .variety && isSpecificCharacterRole(w.subtitleRole) {
            let sStem = seasonStrippedStem(w.title)
            if !sStem.isEmpty {
                seasonRoleSets[sStem, default: []].insert(w.subtitleRole)
            }
            let cStem = colonPrefixStem(w.title)
            if !cStem.isEmpty {
                colonRoleSets[cStem, default: []].insert(w.subtitleRole)
            }
        }

        return works.map { w in
            guard w.workCategory != .variety,
                  w.subtitleRole == "主演" || w.subtitleRole.isEmpty
            else {
                return w
            }
            let sStem = seasonStrippedStem(w.title)
            if !sStem.isEmpty, let roles = seasonRoleSets[sStem], roles.count == 1, let consensus = roles.first {
                return ActorFilmographyItem(
                    id: w.id,
                    title: w.title,
                    subtitleRole: consensus,
                    posterUrl: w.posterUrl,
                    year: w.year,
                    releaseDate: w.releaseDate,
                    popularity: w.popularity,
                    rating: w.rating,
                    mediaType: w.mediaType,
                    workCategory: w.workCategory,
                    countryArea: w.countryArea,
                    matchedLocalVideo: w.matchedLocalVideo
                )
            }
            let cStem = colonPrefixStem(w.title)
            if !cStem.isEmpty, let roles = colonRoleSets[cStem], roles.count == 1, let consensus = roles.first {
                return ActorFilmographyItem(
                    id: w.id,
                    title: w.title,
                    subtitleRole: consensus,
                    posterUrl: w.posterUrl,
                    year: w.year,
                    releaseDate: w.releaseDate,
                    popularity: w.popularity,
                    rating: w.rating,
                    mediaType: w.mediaType,
                    workCategory: w.workCategory,
                    countryArea: w.countryArea,
                    matchedLocalVideo: w.matchedLocalVideo
                )
            }
            return w
        }
    }

    /// Resolves remaining `"主演"` works (up to top 10 by popularity) in parallel by inspecting:
    /// 1. Douban subject detail (`m.douban.com/rexxar/api/v2/{tv|movie}/{id}`) `original_title` / `aka` against 360 Baike
    ///    table entries and `intro` synopsis (`女巡警车奉善（李智雅 饰）`, `李书晶（李智雅 饰）`);
    /// 2. Baidu Baike work `BaikeLemmaCardApi` `abstract` (`围绕失忆女性洪泰拉（李智雅饰）展开`, `以沈秀莲（李智雅）为核心`).
    internal nonisolated static func backfillMissingWorkRolesFromWorkSynopses(
        into detail: ActorProfileDetail,
        soBaikeEntries: [StructuredTableRoleEntry],
        session: URLSession
    ) async -> ActorProfileDetail {
        let candidates = detail.works.enumerated()
            .filter { _, item in
                item.workCategory != .variety && (item.subtitleRole == "主演" || item.subtitleRole.isEmpty)
            }
            .sorted { $0.element.popularity > $1.element.popularity }
            .prefix(10)

        guard !candidates.isEmpty else { return detail }
        let actorName = detail.actorName

        var rescuedByIndex: [Int: String] = [:]
        await withTaskGroup(of: (Int, String?).self) { group in
            for (idx, item) in candidates {
                group.addTask {
                    // Path A: Douban subject detail (`original_title`/`aka` -> 360 Baike table + `intro` synopsis)
                    if item.id.hasPrefix("douban-") {
                        let sid = String(item.id.dropFirst("douban-".count))
                        if !sid.isEmpty && sid.allSatisfy(\.isNumber) {
                            let kind = (item.mediaType.lowercased() == "tv") ? "tv" : "movie"
                            if let dUrl = URL(string: "https://m.douban.com/rexxar/api/v2/\(kind)/\(sid)"),
                               let dData = await getDoubanJson(url: dUrl, referer: "https://m.douban.com/movie/subject/\(sid)/", session: session),
                               let sj = (try? JSONSerialization.jsonObject(with: dData)) as? [String: Any]
                            {
                                let origTitle = stringVal(sj["original_title"])
                                let akaList = ((sj["aka"] as? [Any]) ?? []).map { stringVal($0) }
                                if !soBaikeEntries.isEmpty {
                                    let itemYear = item.year.count >= 4 ? String(item.year.prefix(4)) : ""
                                    for alt in ([origTitle] + akaList) where !alt.isEmpty {
                                        let altNorm = SeriesScraperService.normalizeWorkCoreTitle(convertTraditionalToSimplifiedChinese(alt))
                                        if !altNorm.isEmpty,
                                           let matchedEntry = soBaikeEntries.first(where: { entry in
                                               entry.normTitle == altNorm
                                                   && (entry.year.isEmpty || itemYear.isEmpty || entry.year == itemYear)
                                           })
                                        {
                                            return (idx, matchedEntry.role)
                                        }
                                    }
                                }
                                let intro = cleanBaikeHtmlText(stringVal(sj["intro"]))
                                if let role = extractActorRoleFromWorkSynopsis(intro, actorName: actorName) {
                                    return (idx, role)
                                }
                            }
                        }
                    }

                    // Path B: Baidu Baike work `BaikeLemmaCardApi` `abstract`
                    var queryTitles: [String] = [item.title]
                    let compactTitle = item.title.replacingOccurrences(of: " ", with: "")
                    if compactTitle != item.title && !compactTitle.isEmpty {
                        queryTitles.append(compactTitle)
                    }
                    for qTitle in queryTitles.prefix(2) {
                        let enc = encodeQuery(qTitle)
                        if let bUrl = URL(string: "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key=\(enc)"),
                           let bData = await getDoubanJson(url: bUrl, referer: "https://baike.baidu.com/", session: session),
                           let bObj = (try? JSONSerialization.jsonObject(with: bData)) as? [String: Any]
                        {
                            let abstract = cleanBaikeHtmlText(stringVal(bObj["abstract"]))
                            if let role = extractActorRoleFromWorkSynopsis(abstract, actorName: actorName) {
                                return (idx, role)
                            }
                        }
                    }

                    return (idx, nil)
                }
            }
            for await (idx, role) in group {
                if let role, !role.isEmpty {
                    rescuedByIndex[idx] = role
                }
            }
        }

        guard !rescuedByIndex.isEmpty else { return detail }
        var updatedWorks = detail.works
        for (idx, rescuedRole) in rescuedByIndex where idx >= 0 && idx < updatedWorks.count {
            let prev = updatedWorks[idx]
            updatedWorks[idx] = ActorFilmographyItem(
                id: prev.id,
                title: prev.title,
                subtitleRole: rescuedRole,
                posterUrl: prev.posterUrl,
                year: prev.year,
                releaseDate: prev.releaseDate,
                popularity: prev.popularity,
                rating: prev.rating,
                mediaType: prev.mediaType,
                workCategory: prev.workCategory,
                countryArea: prev.countryArea,
                matchedLocalVideo: prev.matchedLocalVideo
            )
        }
        updatedWorks = inheritFranchiseRoles(on: updatedWorks)

        return ActorProfileDetail(
            actorName: detail.actorName,
            foreignName: detail.foreignName,
            profession: detail.profession,
            birthday: detail.birthday,
            birthplace: detail.birthplace,
            constellation: detail.constellation,
            height: detail.height,
            weight: detail.weight,
            measurements: detail.measurements,
            bloodType: detail.bloodType,
            mbti: detail.mbti,
            almaMater: detail.almaMater,
            biography: detail.biography,
            avatarUrl: detail.avatarUrl,
            heroPhotos: detail.heroPhotos,
            works: updatedWorks
        )
    }

    private nonisolated static func findCompatibleLocalCatalogVideo(
        for item: ActorFilmographyItem,
        actorName: String,
        candidates: [CmsVideo]
    ) -> CmsVideo? {
        guard !candidates.isEmpty else { return nil }
        for candidate in candidates {
            // 1. Year check (`abs(y1 - y2) <= 1`)
            if item.year.count >= 4, candidate.year.count >= 4,
               let y1 = Int(item.year.prefix(4)), let y2 = Int(candidate.year.prefix(4)),
               (1900...2100).contains(y1), (1900...2100).contains(y2),
               abs(y1 - y2) > 1
            {
                continue
            }
            // 2. Cast/director check when local CMS video carries cast metadata
            let candCast = "\(candidate.actor) \(candidate.director)".trimmingCharacters(in: .whitespacesAndNewlines)
            if !actorName.isEmpty && candCast.count >= 2 && !candCast.contains("未知") && !candCast.contains("内详") {
                if !candCast.contains(actorName) {
                    continue
                }
            }
            // 3. Country/region bucket conflict check (e.g. `韩国` vs `中国`)
            if !item.countryArea.isEmpty && !candidate.area.isEmpty {
                let targetStub = CmsVideo(id: "curated_\(item.id)", title: item.title, year: item.year, area: item.countryArea, actor: actorName)
                if !CmsClient.isCompatibleCrossSiteCandidate(target: targetStub, candidate: candidate, titleScore: 100) {
                    continue
                }
            }
            return candidate
        }
        return nil
    }

    private nonisolated static func relinkLocalCatalog(
        into detail: ActorProfileDetail,
        localCatalogVideos: [CmsVideo]
    ) -> ActorProfileDetail {
        guard !localCatalogVideos.isEmpty else { return detail }
        var localCandidatesByNormTitle: [String: [CmsVideo]] = [:]
        for v in localCatalogVideos {
            let norm = SeriesScraperService.normalizeWorkCoreTitle(v.title)
            if !norm.isEmpty {
                localCandidatesByNormTitle[norm, default: []].append(v)
            }
        }
        let relinked = detail.works.map { item -> ActorFilmographyItem in
            if item.matchedLocalVideo != nil { return item }
            let norm = SeriesScraperService.normalizeWorkCoreTitle(item.title)
            guard let local = findCompatibleLocalCatalogVideo(
                for: item,
                actorName: detail.actorName,
                candidates: localCandidatesByNormTitle[norm] ?? []
            ) else {
                return item
            }
            return ActorFilmographyItem(
                id: item.id,
                title: item.title,
                subtitleRole: item.subtitleRole,
                posterUrl: item.posterUrl.isEmpty ? local.poster : item.posterUrl,
                year: item.year.isEmpty ? local.year : item.year,
                releaseDate: item.releaseDate,
                popularity: item.popularity,
                rating: item.rating,
                mediaType: item.mediaType,
                workCategory: item.workCategory,
                countryArea: item.countryArea.isEmpty ? local.area : item.countryArea,
                matchedLocalVideo: local
            )
        }
        return ActorProfileDetail(
            actorName: detail.actorName,
            foreignName: detail.foreignName,
            profession: detail.profession,
            birthday: detail.birthday,
            birthplace: detail.birthplace,
            constellation: detail.constellation,
            height: detail.height,
            weight: detail.weight,
            measurements: detail.measurements,
            bloodType: detail.bloodType,
            mbti: detail.mbti,
            almaMater: detail.almaMater,
            biography: detail.biography,
            avatarUrl: detail.avatarUrl,
            heroPhotos: detail.heroPhotos,
            works: relinked
        )
    }

    public nonisolated static func extractLocalCatalogWorks(
        forActorName actorName: String,
        from videos: [CmsVideo]
    ) -> [ActorFilmographyItem] {
        let target = actorName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !target.isEmpty, !videos.isEmpty else { return [] }
        var out: [ActorFilmographyItem] = []
        var seen = Set<String>()
        for (idx, v) in videos.enumerated() {
            let inActor = v.actor.contains(target)
            let inDirector = v.director.contains(target)
            guard inActor || inDirector else { continue }
            let norm = SeriesScraperService.normalizeWorkCoreTitle(v.title)
            let key = norm.isEmpty ? v.id : norm
            guard seen.insert(key).inserted else { continue }
            let localTypeLabel = "\(v.tag) \(v.mediaCategory)"
            let category = inferWorkCategory(
                mediaType: (localTypeLabel.contains("剧") || v.mediaCategory.lowercased() == "tv") ? "tv" : "movie",
                title: v.title,
                rawRole: inDirector ? "导演" : "主演",
                typeName: localTypeLabel
            )
            if shouldExcludeSpuriousActorWork(
                title: v.title,
                category: category,
                rawRole: inDirector ? "导演" : "主演",
                year: v.year,
                countryArea: v.area,
                actorName: target
            ) {
                continue
            }
            let parsedRating = Double(v.remarks.filter { $0.isNumber || $0 == "." }) ?? 0
            out.append(
                ActorFilmographyItem(
                    id: "local-\(v.id)",
                    title: v.title,
                    subtitleRole: category == .variety ? "本人" : (inDirector ? "导演" : "主演"),
                    posterUrl: v.poster,
                    year: v.year,
                    releaseDate: v.year,
                    popularity: Double(max(1, 50 - idx)),
                    rating: (parsedRating > 0 && parsedRating <= 10.0) ? parsedRating : 0,
                    mediaType: category == .movie ? "movie" : "tv",
                    workCategory: category,
                    countryArea: v.area,
                    matchedLocalVideo: v
                )
            )
        }
        return out
    }

    // MARK: - 8. Pure String, HTML, Pinyin & Attribute Extraction Helpers

    internal nonisolated static func cleanBaikeHtmlText(_ raw: String) -> String {
        guard !raw.isEmpty else { return "" }
        var s = raw
        // Strip `<style>`, `<script>`, and footnote `<sup>...</sup>` / `<a name="ref_...">` BEFORE stripping tags!
        s = s.replacingOccurrences(of: #"<style[\s\S]*?</style>"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"<script[\s\S]*?</script>"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"<sup[^>]*>[\s\S]*?</sup>"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"<a\s+name="ref_[^"]*"[^>]*>[\s\S]*?</a>"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"\[\d+(?:[-,，]\d+)*\]"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"</p>"#, with: "\n", options: [.regularExpression, .caseInsensitive])
        s = s.replacingOccurrences(of: #"<br\s*/?>"#, with: "\n", options: [.regularExpression, .caseInsensitive])
        s = s.replacingOccurrences(of: #"<[^>]+>"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: "&nbsp;", with: " ")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&apos;", with: "'")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&amp;", with: "&")
        let lines = s
            .components(separatedBy: .newlines)
            .map { $0.replacingOccurrences(of: #"[ \t]{2,}"#, with: " ", options: .regularExpression).trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        return lines.joined(separator: "\n")
    }

    private static let commonPersonalNameSurnames: Set<Character> = Set(
        "李王张刘陈杨赵黄周吴徐孙胡朱高林何郭马罗梁宋郑谢韩唐冯于董萧程曹袁邓许傅沈曾彭吕苏卢蒋蔡贾丁魏薛叶阎余潘杜戴夏钟汪田任姜范方石姚谭廖邹熊金陆郝孔白崔康毛邱秦江史顾侯邵孟龙万段雷钱汤尹黎易常武乔贺赖龚文朴申权安柳全洪裴河成车禹具辛闵严元千奉池边廉秋都鲁慎宣奇表明滕肖楚窦霍纪季莫慕宁齐曲商盛施时陶温卫席向闫颜晏殷尤游虞岳詹章庄卓"
    )

    private static let occupationAndModifierPrefixes: [String] = [
        "失忆女性", "失忆女子", "离婚解决师", "建筑设计师", "外科医生", "女检察官", "男检察官",
        "解决师", "女巡警", "男巡警", "女警察", "男警察", "女特工", "男特工", "女律师", "男律师",
        "女医生", "男医生", "女记者", "男记者", "设计师", "检察官", "董事长", "大将军", "算呆子",
        "巡警", "刑警", "警察", "女警", "特工", "律师", "医生", "护士", "记者", "主播",
        "总裁", "社长", "会长", "院长", "局长", "队长", "组长", "科长", "部长", "厅长",
        "教授", "老师", "教师", "学生", "少女", "少年", "青年", "女子", "男子", "女性", "男性",
        "女孩", "男孩", "女人", "男人", "歌手", "演员", "作家", "画家", "厨师", "杀手", "间谍",
        "卧底", "皇帝", "皇后", "公主", "王子", "世子", "将军", "大侠", "捕快", "书生", "状元", "讼师",
    ]

    /// Cleans a prose-extracted Chinese character candidate, stripping narrative rank prefixes (`演女主角窦缕美` -> `窦缕美`),
    /// clause particles (`其貌不扬的李书晶` -> `李书晶`, `以沈秀莲` -> `沈秀莲`), and occupation modifiers (`失忆女性洪泰拉` -> `洪泰拉`),
    /// while rejecting generic nouns or descriptive non-name clauses.
    internal nonisolated static func cleanProseExtractedCharacterName(_ raw: String) -> String? {
        var s = stripRoleDescriptorPrefixes(raw)
        guard !s.isEmpty else { return nil }

        // 1. Split clause particles & narrative starters (`该剧围绕失忆女性洪泰拉` -> `失忆女性洪泰拉`, `...的李书晶` -> `李书晶`, `以沈秀莲` -> `沈秀莲`)
        let clauseSeparators = [
            "围绕", "讲述", "聚焦", "刻画", "描写", "名为", "叫做", "饰演", "扮演",
            "该剧", "本片", "剧中", "片中",
            "的", "之", "以", "由", "与", "和", "及", "为", "是", "叫",
        ]
        for sep in clauseSeparators {
            if let range = s.range(of: sep, options: .backwards) {
                let tail = String(s[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
                if tail.count >= 2 {
                    s = tail
                } else if sep == "的" {
                    return nil
                }
            }
        }

        s = stripRoleDescriptorPrefixes(s)

        // 2. Strip leading indefinite quantifiers (`一位失忆女性洪泰拉` -> `失忆女性洪泰拉`) only when characters remain;
        //    bare occupation nouns (`一位女警察` -> `女警察`) are blocked below by `genericBlocked`.
        for quant in ["了一位", "了一个", "了一名", "一位", "一个", "一名"] {
            if s.hasPrefix(quant) && s.count >= quant.count + 2 {
                s = String(s.dropFirst(quant.count)).trimmingCharacters(in: .whitespacesAndNewlines)
                break
            }
        }

        // 3. Reject leftover non-name descriptive prefixes
        for badPrefix in ["了一", "一个", "一位", "一名", "该剧", "本片", "剧中", "片中", "同名", "小角色", "大反派"] {
            if s.hasPrefix(badPrefix) { return nil }
        }

        for occ in occupationAndModifierPrefixes {
            if s.hasPrefix(occ) && s.count >= occ.count + 2 {
                s = String(s.dropFirst(occ.count))
                break
            }
        }

        // If still >= 5 CJK chars (e.g. `<未知职业修饰><3字姓名>` like `财阀千金韩宥拉`), check if trailing 3 chars start with a common surname
        let chars = Array(s)
        if chars.count >= 5 && chars.count <= 8 {
            let tail3 = Array(chars.suffix(3))
            if commonPersonalNameSurnames.contains(tail3[0]) {
                s = String(tail3)
            }
        }

        var genericBlocked: Set<String> = [
            "男主角", "女主角", "主角", "男一号", "女一号", "男二号", "女二号", "男主", "女主",
            "重要角色", "主要角色", "小角色", "反派", "大反派", "自己", "本人", "演员", "主演", "客串", "配角",
            "电影", "电视剧", "作品", "故事", "角色", "人物",
        ]
        genericBlocked.formUnion(occupationAndModifierPrefixes)

        guard s.count >= 2, s.count <= 8, !genericBlocked.contains(s), containsCjk(s), !containsHangulOrKana(s) else {
            return nil
        }
        return s
    }

    internal nonisolated static func extractWorkRoleMapFromChineseText(_ text: String) -> [String: String] {
        guard !text.isEmpty else { return [:] }
        var out: [String: String] = [:]
        let ns = text as NSString
        let fullRange = NSRange(location: 0, length: ns.length)

        // Pattern 1: `《作品名》...(中饰演|中扮演|饰演|扮演|中饰(?![演])) 角色名`
        // Note: `中饰演` MUST precede `饰演`, and `中饰(?![演])` MUST NOT match `中饰` inside `中饰演`!
        if let regex1 = try? NSRegularExpression(
            pattern: #"《([^》]{1,26})》[^《》。；\n]{0,20}?(?:中饰演|中扮演|饰演|扮演|中饰(?![演]))\s*([\u4e00-\u9fff·“”"'「」]{2,14}?)(?:一角|[，。；、\s]|$)"#,
            options: []
        ) {
            for m in regex1.matches(in: text, range: fullRange) where m.numberOfRanges >= 3 {
                let workTitle = ns.substring(with: m.range(at: 1)).trimmingCharacters(in: .whitespacesAndNewlines)
                let rawRole = ns.substring(with: m.range(at: 2))
                let norm = SeriesScraperService.normalizeWorkCoreTitle(workTitle)
                if !norm.isEmpty, let cleanRole = cleanProseExtractedCharacterName(rawRole) {
                    out[norm] = "饰 \(cleanRole)"
                }
            }
        }

        // Pattern 2: `《作品名》（饰 角色名）` / `《作品名》(饰演 角色名)`
        if let regex2 = try? NSRegularExpression(
            pattern: #"《([^》]{1,26})》\s*[\(（]\s*(?:饰演|饰|扮演)\s*([\u4e00-\u9fff·]{2,8})\s*[\)）]"#,
            options: []
        ) {
            for m in regex2.matches(in: text, range: fullRange) where m.numberOfRanges >= 3 {
                let workTitle = ns.substring(with: m.range(at: 1)).trimmingCharacters(in: .whitespacesAndNewlines)
                let rawRole = ns.substring(with: m.range(at: 2))
                let norm = SeriesScraperService.normalizeWorkCoreTitle(workTitle)
                if !norm.isEmpty, out[norm] == nil, let cleanRole = cleanProseExtractedCharacterName(rawRole) {
                    out[norm] = "饰 \(cleanRole)"
                }
            }
        }

        return out
    }

    /// Extracts an actor's Chinese character role from a specific work's own synopsis/abstract
    /// (e.g. `"女巡警车奉善（李智雅 饰）"`, `"围绕失忆女性洪泰拉（李智雅饰）"`, `"以沈秀莲（李智雅）为核心"`,
    /// `"李智雅在剧中扮演离婚解决师金莎拉一角"`).
    public nonisolated static func extractActorRoleFromWorkSynopsis(
        _ synopsis: String,
        actorName: String
    ) -> String? {
        let cleanActor = actorName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !synopsis.isEmpty, !cleanActor.isEmpty, synopsis.contains(cleanActor) else {
            return nil
        }
        let escapedActor = NSRegularExpression.escapedPattern(for: cleanActor)
        let ns = synopsis as NSString
        let fullRange = NSRange(location: 0, length: ns.length)

        // 1. `角色名（演员名 饰）` / `角色名(演员名饰演)` / `角色名（演员名）`
        if let parenRegex = try? NSRegularExpression(
            pattern: #"([\u4e00-\u9fff·]{2,12})\s*[\(（]\s*"# + escapedActor + #"\s*(?:饰演|饰|扮演|配音|配)?\s*[\)）]"#,
            options: []
        ) {
            for m in parenRegex.matches(in: synopsis, range: fullRange) where m.numberOfRanges >= 2 {
                let rawBefore = ns.substring(with: m.range(at: 1))
                let fullMatch = ns.substring(with: m.range)
                let isVoice = fullMatch.contains("配") && !fullMatch.contains("饰")
                if let cleanRole = cleanProseExtractedCharacterName(rawBefore), cleanRole != cleanActor {
                    return isVoice ? "配音 \(cleanRole)" : "饰 \(cleanRole)"
                }
            }
        }

        // 2. `演员名...(在剧中|剧中)?(饰演|扮演) 角色名`
        if let forwardRegex = try? NSRegularExpression(
            pattern: escapedActor + #"[^，。；\n\(（\)）]{0,12}?(?:在剧中|在片中|剧中|片中)?(?:饰演|扮演)\s*([\u4e00-\u9fff·“”"'「」]{2,14}?)(?:一角|[，。；、\s]|$)"#,
            options: []
        ) {
            for m in forwardRegex.matches(in: synopsis, range: fullRange) where m.numberOfRanges >= 2 {
                let rawAfter = ns.substring(with: m.range(at: 1))
                if let cleanRole = cleanProseExtractedCharacterName(rawAfter), cleanRole != cleanActor {
                    return "饰 \(cleanRole)"
                }
            }
        }

        // 3. `演员名 饰 角色名`
        if let shortRegex = try? NSRegularExpression(
            pattern: escapedActor + #"\s+饰\s+([\u4e00-\u9fff·]{2,6})"#,
            options: []
        ) {
            if let m = shortRegex.firstMatch(in: synopsis, range: fullRange), m.numberOfRanges >= 2 {
                let rawAfter = ns.substring(with: m.range(at: 1))
                if let cleanRole = cleanProseExtractedCharacterName(rawAfter), cleanRole != cleanActor {
                    return "饰 \(cleanRole)"
                }
            }
        }

        return nil
    }

    private nonisolated static func extractAlmaMater(fromBiography bio: String) -> String {
        guard !bio.isEmpty,
              let regex = try? NSRegularExpression(
                  pattern: #"毕业于([^，。；\n（(]{2,22}?(?:大学|学院|艺术学校|戏剧系|表演系|电影系|音乐系))"#,
                  options: []
              )
        else { return "" }
        let ns = bio as NSString
        guard let m = regex.firstMatch(in: bio, range: NSRange(location: 0, length: ns.length)),
              m.numberOfRanges >= 2
        else { return "" }
        return ns.substring(with: m.range(at: 1)).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    internal nonisolated static func extractValidMbtiCode(from text: String) -> String? {
        guard !text.isEmpty,
              let regex = try? NSRegularExpression(
                  pattern: #"\b([EIei][NSns][FTft][JPjp](?:-[ATat])?)\b"#,
                  options: []
              )
        else { return nil }
        let ns = text as NSString
        guard let m = regex.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)),
              m.numberOfRanges >= 2
        else { return nil }
        return ns.substring(with: m.range(at: 1)).uppercased()
    }

    private nonisolated static func normalizeMetricUnit(_ raw: String, defaultUnit: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        let lower = trimmed.lowercased()
        if lower.contains("cm") || lower.contains("kg") || trimmed.contains("厘米") || trimmed.contains("公斤") || trimmed.contains("米") {
            return trimmed
        }
        if Double(trimmed) != nil {
            return "\(trimmed) \(defaultUnit)"
        }
        return trimmed
    }

    private nonisolated static func isPureChinesePersonalName(_ text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        return trimmed.unicodeScalars.allSatisfy {
            ($0.value >= 0x4E00 && $0.value <= 0x9FFF) || ($0.value >= 0x3400 && $0.value <= 0x4DBF)
        }
    }

    private nonisolated static func transliterateSingleCharacter(_ ch: Character) -> String {
        let s = String(ch)
        guard var latin = s.applyingTransform(.toLatin, reverse: false) else { return "" }
        for (umlaut, rep) in [("ǖ", "v"), ("ǘ", "v"), ("ǚ", "v"), ("ǜ", "v"), ("ü", "v")] {
            latin = latin.replacingOccurrences(of: umlaut, with: rep)
        }
        let stripped = latin.applyingTransform(.stripCombiningMarks, reverse: false) ?? latin
        let lettersOnly = stripped.unicodeScalars.filter {
            ($0.value >= 65 && $0.value <= 90) || ($0.value >= 97 && $0.value <= 122)
        }
        return String(String.UnicodeScalarView(lettersOnly)).lowercased()
    }

    private nonisolated static func capitalizeAsciiWord(_ word: String) -> String {
        guard let first = word.first else { return "" }
        return String(first).uppercased() + word.dropFirst().lowercased()
    }

    private nonisolated static func firstPrimaryAliasSegment(_ raw: String) -> String {
        let firstSeg = raw.components(separatedBy: CharacterSet(charactersIn: "/、;；|")).first ?? raw
        return firstSeg
            .replacingOccurrences(of: #"[\(（][^\)）]*[\)）]"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static let asciiLettersSet = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")

    private nonisolated static func extractPureAsciiWords(from raw: String) -> [String] {
        raw.components(separatedBy: asciiLettersSet.inverted).filter { !$0.isEmpty }
    }

    private nonisolated static func isPlausiblePinyinWord(_ word: String, expectedCharacterCount: Int) -> Bool {
        let w = word.lowercased()
        guard !w.isEmpty, w.count >= expectedCharacterCount, w.count <= expectedCharacterCount * 6 else {
            return false
        }
        guard let last = w.last else { return false }
        let validEndings: Set<Character> = ["a", "e", "i", "o", "u", "v", "n", "g", "r"]
        return validEndings.contains(last)
    }

    private nonisolated static func cleanNonMainlandAliasList(_ raw: String, actorName: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        let parts = trimmed
            .components(separatedBy: CharacterSet(charactersIn: "/、;；|"))
            .map {
                $0.replacingOccurrences(of: #"\s*[\(（][^\)）]*[\)）]"#, with: "", options: .regularExpression)
                    .trimmingCharacters(in: .whitespacesAndNewlines)
            }
            .filter { !$0.isEmpty && $0 != actorName }

        var chosen: [String] = []
        var seen = Set<String>()
        for p in parts {
            let key = p.lowercased()
            if seen.insert(key).inserted {
                chosen.append(p)
            }
            if chosen.count >= 2 { break }
        }
        return chosen.joined(separator: " · ")
    }

    private nonisolated static func stripNonChineseParentheticals(_ raw: String) -> String {
        guard let regex = try? NSRegularExpression(pattern: #"[\(（]([^\)）]*)[\)）]"#, options: []) else {
            return raw
        }
        let ns = raw as NSString
        var result = raw
        let matches = regex.matches(in: raw, range: NSRange(location: 0, length: ns.length)).reversed()
        for m in matches where m.numberOfRanges >= 2 {
            let inner = ns.substring(with: m.range(at: 1))
            if !containsCjk(inner) || containsHangulOrKana(inner) {
                if let swiftRange = Range(m.range, in: result) {
                    result.replaceSubrange(swiftRange, with: "")
                }
            }
        }
        return result.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private nonisolated static func containsHangulOrKana(_ text: String) -> Bool {
        text.unicodeScalars.contains { s in
            (s.value >= 0xAC00 && s.value <= 0xD7AF)
                || (s.value >= 0x1100 && s.value <= 0x11FF)
                || (s.value >= 0x3130 && s.value <= 0x318F)
                || (s.value >= 0x3040 && s.value <= 0x30FF)
        }
    }

    private nonisolated static func containsForeignNonCjkAlphabet(_ text: String) -> Bool {
        text.unicodeScalars.contains { s in
            (s.value >= 0x0400 && s.value <= 0x04FF) // Cyrillic
                || (s.value >= 0x0E00 && s.value <= 0x0E7F) // Thai
                || (s.value >= 0x0600 && s.value <= 0x06FF) // Arabic
                || (s.value >= 0x0370 && s.value <= 0x03FF) // Greek
        }
    }

    private nonisolated static func getDoubanJson(
        url: URL,
        referer: String,
        session: URLSession
    ) async -> Data? {
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 6)
        req.httpMethod = "GET"
        let isDesktopDoubanHost = (url.host?.lowercased() == "movie.douban.com")
        req.setValue(isDesktopDoubanHost ? desktopUa : mobileUa, forHTTPHeaderField: "User-Agent")
        req.setValue(referer, forHTTPHeaderField: "Referer")
        req.setValue("application/json, text/javascript, */*; q=0.01", forHTTPHeaderField: "Accept")
        if isDesktopDoubanHost {
            req.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        }
        if let host = url.host?.lowercased(), host.hasSuffix("douban.com") {
            req.setValue("bid=\(randomBid())", forHTTPHeaderField: "Cookie")
        }
        guard let (data, resp) = try? await session.marcoData(for: req),
              let http = resp as? HTTPURLResponse,
              (200...299).contains(http.statusCode)
        else { return nil }
        return data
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

    private nonisolated static func encodeQuery(_ value: String) -> String {
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&+=?#/")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    private nonisolated static func firstNonEmpty(_ values: String?...) -> String {
        for raw in values {
            if let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty {
                return trimmed
            }
        }
        return ""
    }

    private nonisolated static func containsCjk(_ text: String) -> Bool {
        text.unicodeScalars.contains { ($0.value >= 0x4E00 && $0.value <= 0x9FFF) || ($0.value >= 0x3400 && $0.value <= 0x4DBF) }
    }

    private nonisolated static func stringVal(_ any: Any?) -> String {
        guard let any, !(any is NSNull) else { return "" }
        if let s = any as? String { return s.trimmingCharacters(in: .whitespacesAndNewlines) }
        if let n = any as? NSNumber { return n.stringValue }
        return ""
    }

    private nonisolated static func intVal(_ any: Any?) -> Int {
        guard let any, !(any is NSNull) else { return 0 }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String, let parsed = Int(s.trimmingCharacters(in: .whitespacesAndNewlines)) { return parsed }
        return 0
    }

    private nonisolated static func doubleVal(_ any: Any?) -> Double {
        guard let any, !(any is NSNull) else { return 0 }
        if let n = any as? NSNumber { return n.doubleValue }
        if let s = any as? String, let parsed = Double(s.trimmingCharacters(in: .whitespacesAndNewlines)) { return parsed }
        return 0
    }
}
