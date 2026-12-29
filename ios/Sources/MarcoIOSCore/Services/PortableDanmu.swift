// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// The only data allowed to cross from playback into the isolated catalog.
struct PortableDanmuQuery: Encodable, Sendable {
    let method: String
    var title: String?
    var episode: String?
    var year: Int?
    var season: Int?
    var movie: Bool?
    var generated: Bool?
    var supplement: Bool?
    var url: String?
    var index: Int?
    var tvId: String?
    var hints: [String] = []
    var paused: [String] = []

    static func search(title: String, episode: String, year: String, season: Int?, movie: Bool,
                       generated: Bool, supplement: Bool, hints: [String] = []) -> Self? {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.utf16.count <= 120, episode.utf16.count <= 512,
              [name, episode].allSatisfy({ raw in
                  raw.range(of: #"(?i)[\x00-\x1f\x7f\\?&]|://|(?:file|content|magnet|data):|(?:token|cookie|password|secret|authorization|密码|提取码)\s*[:=：]|bearer\s+\S+"#,
                            options: .regularExpression) == nil
              }), !name.contains("/") else { return nil }
        let y = Int(year.prefix(4)) ?? 0
        // Truncating a list could hide a contradictory issue on the last line.
        let limit = DanmuEpisodeLabel.hintLimit
        let safeHints = Array(hints.lazy.filter(DanmuEpisodeLabel.isHint).prefix(limit + 1))
        return Self(method: "search", title: name, episode: episode,
                    year: (1900...2099).contains(y) ? y : nil, season: season, movie: movie,
                    generated: generated, supplement: supplement,
                    hints: safeHints.count <= limit ? safeHints : [])
    }

    static func window(_ page: String, index: Int, tvId: String?) -> Self {
        Self(method: "window", url: page, index: index, tvId: tvId)
    }
}

struct PortableDanmuShow: Decodable, Sendable {
    struct Episode: Decodable, Sendable {
        let title: String
        let url: String
        let tvId: String?
        var timeline = PortableDanmuTimeline()
    }
    let source: String
    let title: String
    let year: Int?
    let episodes: [Episode]
    let auto: Int?
    var exact: Episode? {
        guard let auto, episodes.indices.contains(auto) else { return nil }
        return episodes[auto]
    }
}

/// Local evidence only. Preserve the field (including its unit), type and value.
/// Malformed evidence vetoes a switch without dropping a playable or manual row.
struct PortableDanmuTimeline: Hashable, Sendable {
    private enum Field: String, CodingKey {
        case duration, durationMs, durationSec, durationSeconds
        case edition, editionId, version, versionId, cut, cutId, timeline, timelineId
        case offset, offsetMs, offsetSec, timeOffsetMs, intro, introMs, introSec, startMs
    }
    private enum Value: Hashable, Sendable {
        case number(Decimal)
        case text(String)
    }
    private var values = [Field: Value]()
    private(set) var trusted = true

    init() {}

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: Field.self)
        for key in fields.allKeys {
            switch key {
            case .edition, .editionId, .version, .versionId, .cut, .cutId, .timeline, .timelineId:
                if let text = try? fields.decode(String.self, forKey: key),
                   text.utf16.count <= 128, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                   text.range(of: #"(?i)://|[\x00-\x1f]|untrusted|unknown|未标|未知|^n/a$"#,
                              options: .regularExpression) == nil {
                    values[key] = .text(text)
                } else if let id = try? fields.decode(Int64.self, forKey: key), id > 0 {
                    values[key] = .number(Decimal(id))
                } else { trusted = false }
            default:
                guard let number = try? fields.decode(Decimal.self, forKey: key), number.isFinite else {
                    trusted = false
                    continue
                }
                switch key {
                case .duration, .durationMs, .durationSec, .durationSeconds:
                    if number <= 0 { trusted = false }
                case .intro, .introMs, .introSec, .startMs:
                    if number < 0 { trusted = false }
                default: break
                }
                values[key] = .number(number)
            }
        }
    }
}

extension PortableDanmuShow.Episode {
    private enum Keys: String, CodingKey { case title, url, tvId }
    init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: Keys.self)
        title = try row.decode(String.self, forKey: .title)
        url = try row.decode(String.self, forKey: .url)
        tvId = try row.decodeIfPresent(String.self, forKey: .tvId)
        timeline = try PortableDanmuTimeline(from: decoder)
    }
}

struct PortableDanmuRow: Decodable, Sendable {
    let ms: Int
    let mode: Int
    let rgb: UInt32
    let text: String
    init(from decoder: Decoder) throws {
        var values = try decoder.unkeyedContainer()
        ms = try values.decode(Int.self)
        mode = try values.decode(Int.self)
        rgb = try values.decode(UInt32.self)
        text = try values.decode(String.self)
        guard values.isAtEnd, (0..<86_400_000).contains(ms), [1,4,5].contains(mode),
              rgb <= 0xffffff, !text.isEmpty, text.utf16.count <= 500 else { throw PortableDanmuError.invalid }
    }
}

enum PortableDanmuError: Error { case invalid, deadline, unavailable }

struct PortableDanmuResult: Decodable, Sendable {
    let failed: Bool?
    let shows: [PortableDanmuShow]?
    let full: Bool?
    let first: Int?
    let last: Int?
    let rows: [PortableDanmuRow]?

    func coverage(at window: Int) throws -> ClosedRange<Int> {
        guard let first, let last, first >= 0, first <= window, window <= last,
              last < 2880, last - first < 12, let full, let rows,
              rows.allSatisfy({ full || (first...last).contains($0.ms / 30_000) }) else {
            throw PortableDanmuError.invalid
        }
        return full ? 0...2879 : first...last
    }
}

struct PortableDanmuRequest: Decodable, Sendable {
    let id: Int
    let url: String
    let method: String
    let body: String
    let headers: [String: String]
    let timeout: Int
    let binary: Bool
    let cool: String

    // The pinned JS further restricts paths, request phases and host-specific fields.
    private static let hosts: Set<String> = [
        "api.so.360kan.com", "api.web.360kan.com", "pbaccess.video.qq.com", "v.qq.com",
        "vv.video.qq.com", "dm.video.qq.com", "www.iqiyi.com", "pcw-api.iq.com", "pcw-api.iqiyi.com",
        "mesh.if.iqiyi.com", "cmts.iqiyi.com", "www.bilibili.com", "api.bilibili.com", "app.bilibili.com",
        "www.youku.com", "openapi.youku.com", "search.youku.com", "v.youku.com", "acs.youku.com",
        "m.douban.com", "m.so.tv.sohu.com", "so.le.com", "jadeite.migu.cn", "api.pleasfun.com",
        "hxqapi.hiyun.tv", "api.xiawen.tv", "rankv21.tripdata.app", "api.tripdata.app", "webapi.miguvideo.com",
        "api.rrmj.plus", "mobileso.bz.mgtv.com", "pcweb.api.mgtv.com", "pl.hd.sohu.com", "d-api-m.le.com",
        "galaxy.bz.mgtv.com", "api.danmu.tv.sohu.com", "hd-my.le.com", "v3-sc.miguvideo.com", "static-dm.qwdjapp.com"
    ]

    func endpoint() throws -> URL {
        guard url.utf8.count <= 16_384, let dest = URL(string: url),
              dest.scheme == "https", let host = dest.host, Self.hosts.contains(host),
              url.hasPrefix("https://" + host + "/"), dest.user == nil, dest.password == nil,
              dest.port == nil, dest.fragment == nil, !url.contains("\\"),
              method == "GET" || method == "POST", (1...8000).contains(timeout),
              body.utf8.count <= 524_288, method == "POST" || body.isEmpty else { throw PortableDanmuError.invalid }
        for (key, value) in headers {
            let field = key.lowercased()
            guard !["host","authorization","proxy-authorization","content-length","transfer-encoding"].contains(field),
                  !value.contains("\r"), !value.contains("\n"), !value.contains("\0"),
                  field != "cookie" || (host == "acs.youku.com" &&
                    value.range(of: #"^_m_h5_tk=[A-Za-z0-9_.%-]+;_m_h5_tk_enc=[A-Za-z0-9_.%-]+;$"#,
                                options: .regularExpression) != nil) else { throw PortableDanmuError.invalid }
        }
        return dest
    }
}

struct PortableDanmuPacket: Decodable, Sendable {
    let work: [PortableDanmuRequest]
    let abort: [Int]
    let groups: [[PortableDanmuShow]]
    let result: PortableDanmuResult?
    let pauses: [String: Int]
    let wait: Int
}

struct DanmuCooldowns {
    private var until: [String: TimeInterval] = [:]
    mutating func pause(_ values: [String:Int], now: TimeInterval) {
        for (name, delay) in values where !name.isEmpty {
            until[name] = max(until[name] ?? 0, now + TimeInterval(min(86400, max(60, delay))))
        }
    }
    mutating func active(now: TimeInterval) -> [String] {
        until = until.filter { $0.value > now }
        return Array(until.keys)
    }
}

/// Compare a half-open playback window after applying the user's visible modes and rules.
struct DanmuWindowScore {
    static let threshold = 30
    let index: Int
    let settings: DanmuSettings
    let filter: DanmuBlockFilter

    init(index: Int, settings: DanmuSettings) {
        self.index = index
        self.settings = settings
        self.filter = DanmuBlockFilter(rules: settings.blockRules)
    }

    func count(_ comments: [DanmuComment]) -> Int {
        var count = 0
        for item in comments where item.timeMs / 30_000 == index {
            guard settings.allows(item.mode), !filter.shouldBlock(item.text) else { continue }
            count += 1
        }
        return count
    }
}

public extension DanmuSettings {
    var hasVisibleDanmu: Bool { enabled && (showScroll || showTop || showBottom) }

    func allows(_ mode: DanmuMode) -> Bool {
        switch mode {
        case .scroll: return showScroll
        case .top: return showTop
        case .bottom: return showBottom
        }
    }
    mutating func applyClassicStyle() {
        opacity = 0.9
        fontSize = 11.2
        speedMultiplier = 1.5
        displayArea = 1
        maxRows = 14
    }
}

public enum DanmuEpisodeLabel {
    public static let hintLimit = 32
    private static let variety = try! NSRegularExpression(
        pattern: #"[零〇一二三四五六七八九十百两\d]+\s*期|沉浸版|加更|纯享|抢先|抢鲜|先导|特别篇|会员版|超前点播|[集话期]\s*[(（【]?[上中下]"#)
    // Require both separators or a complete compact date. A film named
    // "2023.2160p" must not be displayed or matched as a variety programme.
    private static let date = try! NSRegularExpression(
        pattern: #"(?<!\d)(?:(?:19|20)\d{2}[-./年 ](?:0?[1-9]|1[0-2])[-./月 ](?:0?[1-9]|[12]\d|3[01])|(?:19|20)?\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01]))(?!\d)"#)
    private static let issue = try! NSRegularExpression(pattern: #"(?:第\s*)?[零〇一二三四五六七八九十百两\d]{1,4}\s*期"#)
    private static let personal = try! NSRegularExpression(
        pattern: #"密码|密钥|授权|凭证|提取码|访问码|口令|令牌|私密|私有|私人|隐私|账号|私藏"#)

    private static func matches(_ expression: NSRegularExpression, _ text: String) -> Bool {
        expression.firstMatch(in: text, range: NSRange(location: 0, length: text.utf16.count)) != nil
    }

    public static func hasDate(_ name: String) -> Bool {
        matches(date, name.precomposedStringWithCompatibilityMapping)
    }

    public static func isPersonalLabel(_ name: String) -> Bool {
        matches(personal, name)
    }

    public static func isHint(_ name: String) -> Bool {
        guard name.utf16.count <= 96, name.contains("期"), !isPersonalLabel(name) else { return false }
        let text = name.precomposedStringWithCompatibilityMapping
        guard text.range(of: #"[^0-9\p{Han} ()【】\[\]·:._,、-]"#, options: .regularExpression) == nil else { return false }
        return matches(date, text) && matches(issue, text)
    }

    public static func keep(_ name: String) -> Bool {
        let text = name.precomposedStringWithCompatibilityMapping
        return matches(variety, text) || matches(date, text)
    }
}

/// Pending whole-second collisions are bounded by the current row count.
/// Only the playback clock ages them. Active pins and fresh scrolls always go first.
public struct DanmuCollisionQueue {
    private var waiting: [DanmuComment] = []
    public init() {}
    public mutating func clear() { waiting.removeAll(keepingCapacity: true) }
    public mutating func offer(_ item: DanmuComment, now: Int64, rows: Int) {
        guard item.mode == .scroll, item.timeMs % 1000 == 0,
              (0...100).contains(now - Int64(item.timeMs)), waiting.count < rows else { return }
        waiting.append(item)
    }
    public mutating func retry(now: Int64, rows: Int, hasPin: Bool, attempt: (DanmuComment) -> Bool) {
        if waiting.count > rows { waiting.removeLast(waiting.count - rows) }
        waiting.removeAll { item in
            let age = now - Int64(item.timeMs)
            return age < 0 || age > 600 || (!hasPin && attempt(item))
        }
    }
}

protocol PortableDanmuEngine: Sendable {
    func run(_ input: PortableDanmuQuery,
             preview: @escaping @Sendable ([PortableDanmuShow]) -> Void) async throws -> PortableDanmuResult
}
