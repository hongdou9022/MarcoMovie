import Foundation

/// Only public line and VOD identifiers can cross the account boundary.
public enum CloudTVEpisode {
    private static let patterns: [NSRegularExpression] = [
        try! NSRegularExpression(pattern:#"^(?:s|第\s*)([0-9]{1,3})(?:[ ._-]*e|季\s*第?)([0-9]{1,7})[集话]?$"#),
        try! NSRegularExpression(pattern:#"^(?:d|第\s*)?(20[0-9]{2})[-./年]?([0-9]{2})[-./月]?([0-9]{2})(?:日|期)?\s*-?(上集|下集|上|下|加更|纯享|完整版|整期|full|a|b|extra|pure)?$"#),
        try! NSRegularExpression(pattern:#"^(sp|ova|oad|特别篇|预告|访谈|总集篇|trailer|interview|recap)\s*[-_#]?\s*([0-9]{1,3})$"#),
        try! NSRegularExpression(pattern:#"^(?:第|r)?([0-9]{1,5})\s*[-~至]\s*([0-9]{1,5})[集话]?$"#),
        try! NSRegularExpression(pattern:#"^(?:第|e)?([0-9]{1,4})[.-]([0-9]{1,2})[集话]?$"#),
        try! NSRegularExpression(pattern:#"^(?:第|e|ep-?|episode\s*)?([0-9]{1,7})[集话話期]?$"#),
    ]

    public static func key(_ raw: String) -> String? {
        let name = raw.precomposedStringWithCompatibilityMapping.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if name == "正片" || name == "feature" { return "feature" }
        func fields(_ index: Int) -> [String]? {
            let ns = name as NSString
            guard let match = patterns[index].firstMatch(in:name,range:NSRange(location:0,length:ns.length)),
                  match.range.length == ns.length else { return nil }
            return (1..<match.numberOfRanges).map { i in
                let range = match.range(at:i)
                return range.location == NSNotFound ? "" : ns.substring(with:range)
            }
        }
        guard name.utf8.count <= 128 else { return nil }
        if let se = fields(0),
           let season = Int(se[0]), let n = Int(se[1]), season > 0, (1...1_000_000).contains(n) {
            return String(format:"s%02d-e%03d",season,n)
        }
        if let date = fields(1) {
            let components = DateComponents(year:Int(date[0]),month:Int(date[1]),day:Int(date[2]))
            var calendar = Calendar(identifier:.gregorian)
            calendar.timeZone = TimeZone(secondsFromGMT:0)!
            guard components.isValidDate(in:calendar) else { return nil }
            let parts = ["上集":"a","上":"a","下集":"b","下":"b","加更":"extra","纯享":"pure","完整版":"full","整期":"full"]
            let suffix = parts[date[3]] ?? date[3]
            return "d" + date[0] + date[1] + date[2] + (suffix.isEmpty ? "" : "-" + suffix)
        }
        if let special = fields(2),
           let n = Int(special[1]) {
            let kinds = ["特别篇":"sp","预告":"trailer","访谈":"interview","总集篇":"recap"]
            return (kinds[special[0]] ?? special[0]) + String(format:"-%03d",n)
        }
        if let span = fields(3),
           let lo = Int(span[0]), let hi = Int(span[1]), lo > 0, hi > lo {
            return String(format:"r%03d-%03d",lo,hi)
        }
        if let part = fields(4),
           let n = Int(part[0]), name.contains(".") || name.hasPrefix("e") {
            return String(format:"e%03d-",n) + part[1]
        }
        if let ordinal = fields(5),
           let number = Int(ordinal[0]), number <= 1_000_000 { return "ep-\(number)" }
        return nil
    }

    public static func index(_ name: String, in episodes: [CmsEpisode]) -> Int? {
        guard let key = Self.key(name) else { return nil }
        let matches = episodes.indices.filter { !episodes[$0].nameIsGenerated && Self.key(episodes[$0].name) == key }
        return matches.count == 1 ? matches.first : nil
    }

    /// A refreshed playlist may reorder rows or rotate signed URLs. An ordinal
    /// from the old list alone is never enough to start another episode.
    public static func remap(_ playing: CmsEpisode, in episodes: [CmsEpisode]) -> Int? {
        let name = playing.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let url = playing.url.trimmingCharacters(in: .whitespacesAndNewlines)
        let urls = episodes.indices.filter {
            !url.isEmpty && episodes[$0].url.trimmingCharacters(in: .whitespacesAndNewlines) == url
        }
        let names = episodes.indices.filter {
            !name.isEmpty && episodes[$0].name.trimmingCharacters(in: .whitespacesAndNewlines) == name
        }
        let exact = Set(urls).intersection(names)
        if exact.count == 1 { return exact.first }
        if !urls.isEmpty { return urls.count == 1 && names.isEmpty ? urls.first : nil }
        guard !playing.nameIsGenerated, names.count == 1, let index = names.first,
              !episodes[index].nameIsGenerated else { return nil }
        return index
    }

    static func safe(_ value: String, limit: Int) -> Bool {
        !value.isEmpty && value.utf8.count <= limit && value == value.trimmingCharacters(in: .whitespacesAndNewlines)
            && value.range(of: #"[\x00-\x1F\x7F\\/?#&=:@|]"#, options: .regularExpression) == nil
    }
}

struct CloudTVEdit: Codable, Sendable {
    enum Kind: String, Codable { case play, add, remove, hide, manage }
    var id = UUID().uuidString.lowercased()
    var kind: Kind
    var line: String
    var vod: String
    var title: String
    var episode = ""
    var position = 0
    var duration = 0
    var observed: Int = 0
    var conflict: String?
    var management: Data?
    var target: String { kind == .manage ? id : line + "\n" + vod }
    var slot: String {
        switch kind {
        case .manage: return id
        case .play: return target + "\n" + episode
        case .hide: return target + "\nhide"
        case .add, .remove: return target + "\nfavorite"
        }
    }

    static func make(_ kind: Kind, site: String, vod: String, title: String, owner: String,
                     item: WatchHistoryItem? = nil) -> CloudTVEdit? {
        guard let ref = CmsSite.parseScopedKey(site), ref.subscriptionId == CloudTVScope.prefix + owner,
              ref.rawKey.hasPrefix("ct_"), CloudTVEpisode.safe(vod, limit: 256) else { return nil }
        let line = String(ref.rawKey.dropFirst(3))
        guard CloudTVEpisode.safe(line, limit: 128), !title.contains("://"), title.utf16.count <= 160,
              title.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        var edit = CloudTVEdit(kind: kind, line: line, vod: vod, title: title)
        if kind == .play {
            guard let item, item.position > 0, item.position <= 604800000,
                  let key = CloudTVEpisode.key(item.episode) else { return nil }
            edit.episode = key
            edit.duration = (1...604800000).contains(item.duration) ? item.duration : 0
            edit.position = edit.duration > 0 ? min(item.position, edit.duration) : item.position
        }
        return edit
    }
}

struct CloudTVEntity: Codable, Sendable {
    struct Value: Codable, Sendable {
        struct Profile: Codable, Sendable {
            struct Edition: Codable, Sendable { var editionId: String; var kind: String }
            struct Origin: Codable, Sendable { var type: String }
            var editions: [Edition]?
            var idProvenance: [String:Origin]?
        }
        var mediaId: String?
        var profile: Profile?
        var mediaType: String?
        var externalIds: [String:String]?
        var season: Int?
        var title: String?
        var lineId: String?
        var vodId: String?
        var matchType: String?
        var status: String?
        var reasonCode: String?
        var pinnedRank: Int?
        var sourceId: String?
        var scope: CloudTVRange?
        var mapping: CloudTVMapping?
        var editionId: String?
        var episodeId: String?
        var hidden: Bool?
        var watchedAt: Int64?
        var addedAt: Int64?
        var positionMs: Int?
        var durationMs: Int?
        var completed: Bool?
        var playSessionId: String?
        var sessionSeq: Int?
    }
    let kind: String
    let key: String
    let revision: Int
    let deleted: Bool
    let value: Value?
    var identity: String { kind + ":" + key }
}

struct CloudTVBatch: Codable {
    let editID: String
    let batchID: String
    let deviceSeq: Int
    let data: Data
    let session: String?
    let takeover: Bool
    var created = Date()
    init(editID: String, batchID: String, deviceSeq: Int, data: Data, session: String?, takeover: Bool) {
        self.editID = editID
        self.batchID = batchID
        self.deviceSeq = deviceSeq
        self.data = data
        self.session = session
        self.takeover = takeover
    }
}

struct CloudTVLedger: Codable {
    var cursor: Int?
    var schema: Int?
    var archivedV1: CloudTVBatch?

    mutating func upgrade() {
        guard schema != 2 else { return }
        if let pending = frozen {
            archivedV1 = pending
            frozen = nil
        }
        for i in queue.indices {
            queue[i].conflict = "观影库已升级，请核对旧记录后再提交。"
        }
        cursor = nil
        schema = 2
        sessions.removeAll()
    }
    var entities = [String:CloudTVEntity]()
    var queue = [CloudTVEdit]()
    var frozen: CloudTVBatch?
    var sessions = [String:String]()
    var projected = Set<String>()
    var schedule = CloudTVSchedule()

    mutating func enqueue(_ value: CloudTVEdit) {
        var edit = value
        edit.observed = cursor ?? 0
        if let index = queue.lastIndex(where: { $0.slot == value.slot && $0.id != frozen?.editID }) {
            guard queue[index].conflict == nil else { return }
            edit.observed = queue[index].observed
            queue.remove(at: index)
        }
        queue.append(edit)
    }

    func sources(_ edit: CloudTVEdit) -> [CloudTVEntity] {
        entities.values.filter {
            $0.kind == "source" && $0.value?.lineId == edit.line && $0.value?.vodId == edit.vod
                && $0.value?.editionId != nil && !$0.deleted
        }
    }

    func binding(_ edit: CloudTVEdit) -> CloudTVEntity? {
        let rows = sources(edit).filter {
            $0.value?.activeBinding == true && (edit.kind != .play || $0.value?.canonical(edit.episode) != nil)
        }
        return rows.count == 1 ? rows.first : nil
    }

    func progress(_ media: String, _ episode: String, edition: String = "main") -> CloudTVEntity? {
        entities.values.first {
            $0.kind == "progress" && $0.value?.mediaId == media && $0.value?.episodeId == episode
                && $0.value?.editionId == edition && !$0.deleted
        }
    }

    /// No title-only associations. On an old baseline a changed target needs an explicit decision.
    func batch(for edit: CloudTVEdit, seq: Int) throws -> CloudTVBatch? {
        guard let cursor else { throw CloudTVError.invalid }
        if edit.kind == .manage {
            guard edit.observed == cursor, let raw = edit.management,
                  let ops = try JSONSerialization.jsonObject(with: raw) as? [[String:Any]],
                  (1...8).contains(ops.count), ops.allSatisfy({ $0["observedRevision"] as? Int == cursor })
            else { throw CloudTVError.status(409) }
            let id = UUID().uuidString.lowercased()
            let body: [String:Any] = ["schemaVersion":schema ?? 1, "cursor":cursor, "batchId":id, "deviceSeq":seq, "operations":ops]
            return CloudTVBatch(editID:edit.id, batchID:id, deviceSeq:seq,
                                data:try JSONSerialization.data(withJSONObject:body, options:.sortedKeys), session:nil, takeover:false)
        }
        let source = binding(edit)
        if source == nil && !sources(edit).isEmpty { throw CloudTVError.status(409) }
        if schema == 2, let source, source.revision > edit.observed { throw CloudTVError.status(409) }
        let canonical = source?.value?.canonical(edit.episode) ?? edit.episode
        let media = source?.value?.mediaId ?? UUID().uuidString.lowercased()
        let history = entities["history:" + media]
        let favorite = entities["favorite:" + media]
        let edition = source?.value?.editionId ?? "main"
        // Older devices used unpadded season keys. Continue the existing server coordinate only
        // if it is unambiguous and round-trips through this binding, including explicit exceptions.
        var episode = canonical
        if edit.kind == .play, let value = source?.value, CloudTVEpisode.key(canonical) != nil {
            var existing = Set<String>()
            for entity in entities.values where entity.kind == "progress" && !entity.deleted {
                guard let data = entity.value, data.mediaId == media, data.editionId == edition,
                      let id = data.episodeId, CloudTVEpisode.key(id) == CloudTVEpisode.key(canonical),
                      value.local(id) == CloudTVEpisode.key(edit.episode) else { continue }
                existing.insert(id)
            }
            guard existing.count < 2 else { throw CloudTVError.status(409) }
            episode = existing.first ?? canonical
        }
        let prior = progress(media, episode, edition: edition)
        let targets = edit.kind == .play ? [history, prior] : [edit.kind == .hide ? history : favorite]
        if targets.contains(where: { ($0?.revision ?? 0) > edit.observed }) {
            throw CloudTVError.status(409)
        }
        var ops = [[String:Any]]()
        func op(_ type: String, _ base: Int, _ fields: [String:Any] = [:]) -> [String:Any] {
            var result = fields
            result["type"] = type
            result["mediaId"] = media
            result["baseRevision"] = base
            result["observedRevision"] = max(base, min(cursor,edit.observed))
            return result
        }
        if source == nil {
            guard edit.kind == .play || edit.kind == .add else { return nil }
            guard !edit.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw CloudTVError.invalid }
            ops.append(op("media.upsert", 0, ["title":edit.title, "mediaType":"other", "season":NSNull(),
                                              "year":NSNull(), "externalIds":[String:String]()]))
            ops.append(op("source.bind", 0, ["lineId":edit.line, "vodId":edit.vod, "editionId":"main", "matchType":"confirmed"]))
        }
        var session: String?
        var takeover = false
        switch edit.kind {
        case .manage: throw CloudTVError.invalid
        case .add, .remove:
            guard (favorite?.value != nil) != (edit.kind == .add) else { return nil }
            ops.append(op(edit.kind == .add ? "favorite.add" : "favorite.remove", favorite?.revision ?? 0))
        case .hide:
            guard history?.value != nil else { return nil }
            ops.append(op("history.remove", history?.revision ?? 0, ["clearProgress":false]))
        case .play:
            let previous = prior?.value
            let same = previous?.playSessionId != nil && previous?.playSessionId == sessions[edit.slot]
            let complete = edit.duration > 0 && edit.position >= edit.duration - min(5000,edit.duration / 20)
            if previous?.completed == true && complete { return nil }
            let restart = previous?.completed == true
            takeover = previous != nil && (!same || restart)
            let sid = (same && !restart ? previous?.playSessionId : nil) ?? UUID().uuidString.lowercased()
            session = sid
            let oldPosition = previous?.positionMs ?? 0
            // A no-op tick advances the server's hidden sequence without changing the visible row.
            // Suppress it so the next real tick never reuses that sequence.
            if same && !restart && !complete && edit.position == oldPosition &&
                (edit.duration == 0 || edit.duration == previous?.durationMs) &&
                history?.value?.editionId == edition && history?.value?.episodeId == episode && history?.value?.lineId == edit.line &&
                history?.value?.hidden != true { return nil }
            let pos = restart ? 0 : (takeover ? oldPosition : edit.position)
            let duration = takeover ? (previous?.durationMs ?? 0) : edit.duration
            var fields: [String:Any] = ["editionId":edition, "episodeId":episode, "positionMs":pos,
                                        "playSessionId":sid, "sessionSeq":takeover ? 1 : (previous?.sessionSeq ?? 0) + 1]
            fields["durationMs"] = duration > 0 ? duration as Any : NSNull()
            let type = restart ? "progress.restart" : (complete && !takeover ? "progress.complete" : "progress.update")
            if type == "progress.update" {
                fields["intent"] = takeover ? "takeover" : (pos < oldPosition ? "seek" : "tick")
            }
            if !takeover && (history?.value?.editionId != edition || history?.value?.episodeId != episode || history?.value?.lineId != edit.line
                             || history?.value?.hidden == true || previous?.positionMs != pos) {
                ops.append(op("history.update", history?.revision ?? 0, ["lineId":edit.line,"editionId":edition,"episodeId":episode]))
            }
            ops.append(op(type, prior?.revision ?? 0, fields))
        }
        if schema == 2 {
            var bound: Int?
            for index in ops.indices {
                guard let type = ops[index]["type"] as? String else { throw CloudTVError.invalid }
                if type == "source.bind" {
                    ops[index]["mediaRevision"] = 0
                    ops[index]["matchType"] = "verified"
                    ops[index]["scope"] = ["kind":"whole"]
                    let identity: [String:Any] = ["formatVersion":1,"mode":"identity","segments":[],"exceptions":[]]
                    ops[index]["mapping"] = identity
                    ops[index]["evidence"] = ["verified_catalog"]
                    ops[index]["ruleVersion"] = 1
                    bound = index
                }
                if type.hasPrefix("progress.") || type == "history.update" {
                    if let source {
                        guard let sid = source.value?.sourceId, UUID(uuidString:sid) != nil else { throw CloudTVError.invalid }
                        ops[index]["sourceId"] = sid
                        ops[index]["sourceRevision"] = source.revision
                    } else if let bound { ops[index]["sourceOpIndex"] = bound }
                    else { throw CloudTVError.invalid }
                }
            }
        }
        let id = UUID().uuidString.lowercased()
        let data = try JSONSerialization.data(withJSONObject: ["schemaVersion":schema ?? 1, "cursor":cursor, "batchId":id,
                                                               "deviceSeq":seq, "operations":ops], options:.sortedKeys)
        return CloudTVBatch(editID: edit.id, batchID: id, deviceSeq: seq, data: data, session: session, takeover: takeover)
    }
}

public struct CloudTVSeries: Codable, Equatable, Sendable {
    public let title: String
    public var days: Int
    public var year: String?
    public var site: String?
    public var vod: String?

    public init(title: String, days: Int) {
        self.title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        self.days = days
    }

    public init(title: String, siteKey: String, video: String, owner: String, year: String = "") {
        self.init(title:title,days:0)
        if let key = CmsSite.parseScopedKey(siteKey), key.subscriptionId == CloudTVScope.prefix + owner,
           key.rawKey.range(of:"^ct_[A-Za-z0-9_-]{1,100}$",options:.regularExpression) != nil,
           video.range(of:"^[A-Za-z0-9._-]{1,128}$",options:.regularExpression) != nil {
            site = key.rawKey
            vod = video
        }
        if year.range(of:"^[0-9]{4}$",options:.regularExpression) != nil { self.year = year }
    }

    var valid: Bool {
        guard (site == nil && vod == nil) || (site?.range(of:"^ct_[A-Za-z0-9_-]{1,100}$",options:.regularExpression) != nil
            && vod?.range(of:"^[A-Za-z0-9._-]{1,128}$",options:.regularExpression) != nil),
              year == nil || year?.range(of:"^[0-9]{4}$",options:.regularExpression) != nil else { return false }
        return !title.isEmpty && title.utf16.count <= 100 && !title.contains("://")
            && title.rangeOfCharacter(from: .controlCharacters) == nil && (0...127).contains(days)
    }
}

public struct CloudTVSeriesObservation: Codable, Sendable {
    let site: String
    let vod: String
    let year: String?
    public let count: Int
    public let seen: Int
    public let checked: Date

    public var unread: Int { max(0, count - seen) }

    func matches(_ item: CloudTVSeries) -> Bool {
        site == item.site && vod == item.vod && year == item.year
    }
}

struct CloudTVSchedule: Codable {
    // Local observations never enter the schedule PATCH (which contains items only).
    private(set) var observations: [String: CloudTVSeriesObservation]?

    private mutating func prune() {
        observations = observations?.filter { name, value in
            items.contains { $0.title == name && value.matches($0) }
        }
    }

    @discardableResult
    mutating func observe(_ item: CloudTVSeries, video: CmsVideo, opened: Bool, now: Date) -> Int? {
        guard let site = item.site, let vod = item.vod, items.contains(item),
              video.id == vod, video.title.trimmingCharacters(in: .whitespacesAndNewlines) == item.title,
              item.year == nil || video.year.isEmpty || item.year == video.year,
              let count = video.lines.map(\.episodes.count).max(), count > 0 else { return nil }
        let previous = observations?[item.title]
        guard previous.map({ $0.checked <= now }) ?? true else { return nil }
        let seen = opened ? count : (previous?.seen ?? count)
        let current = CloudTVSeriesObservation(site: site, vod: vod, year: item.year, count: count, seen: seen, checked: now)
        if observations == nil { observations = [:] }
        observations?[item.title] = current
        return max(0, current.unread - (previous?.unread ?? 0))
    }

    var revision = 0
    var items = [CloudTVSeries]()
    var dirty = Set<String>()
    mutating func change(_ item: CloudTVSeries, remove: Bool) throws {
        guard item.valid else { throw CloudTVError.invalid }
        var next = items.filter { $0.title != item.title }
        if !remove { next.append(item) }
        guard next.count <= 200 else { throw CloudTVError.status(413) }
        items = next
        prune()
        dirty.insert(item.title)
    }
    mutating func merge(_ remote: [CloudTVSeries], revision: Int) throws {
        let result = remote.filter { !dirty.contains($0.title) } + items.filter { dirty.contains($0.title) }
        guard result.count <= 200, result.allSatisfy(\.valid), Set(result.map(\.title)).count == result.count else {
            throw CloudTVError.status(413)
        }
        items = result
        prune()
        self.revision = revision
    }
}
