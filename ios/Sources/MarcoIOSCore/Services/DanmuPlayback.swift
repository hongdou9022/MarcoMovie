import Foundation

extension DanmuSegmentCache {
    // Partition the entire time axis before filling spare slots. A burst at the opening
    // must not evict a sparse last scene or an intervening segment.
    static func sample(_ sorted: [DanmuComment], limit: Int) -> [DanmuComment] {
        guard limit > 0 else { return [] }
        guard sorted.count > limit, let first = sorted.first, let last = sorted.last else { return sorted }
        guard limit > 1 else { return [first] }
        let span = Double(max(1, last.timeMs - first.timeMs))
        var picks = [0], previous = 0
        for i in 1..<(sorted.count - 1) {
            let bucket = min(limit - 2,Int(Double(sorted[i].timeMs - first.timeMs) / span * Double(limit - 1)))
            if bucket > previous { picks.append(i); previous = bucket }
        }
        picks.append(sorted.count - 1)
        if picks.count < limit {
            let remaining = limit - picks.count
            let used = Set(picks)
            let free = sorted.count - picks.count
            var seen = 0, next = 0
            for i in sorted.indices where !used.contains(i) {
                if next < remaining && seen == (2 * next + 1) * free / (2 * remaining) {
                    picks.append(i)
                    next += 1
                }
                seen += 1
            }
            picks.sort()
        }
        return picks.map { sorted[$0] }
    }

    public static func normalized(_ items: [DanmuComment], limit: Int = maxTotalItems) -> [DanmuComment] {
        var seen = Set<String>()
        let sorted = items.filter {
            !$0.text.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty && seen.insert($0.id).inserted
        }.sorted { $0.timeMs != $1.timeMs ? $0.timeMs < $1.timeMs : $0.id < $1.id }
        return sample(sorted,limit:limit)
    }
}

enum DanmuIdentity {
    static func clean(_ input: String) -> String {
        guard input.utf16.count <= 512 else { return "" }
        return input.precomposedStringWithCompatibilityMapping.trimmingCharacters(in:.whitespacesAndNewlines).lowercased()
    }
    static func year(_ date: String, fallback: String = "") -> String {
        for raw in [date,fallback] {
            let value = clean(raw)
            if value.range(of:#"^(19|20)[0-9]{2}($|[-./年])"#,options:.regularExpression) != nil {
                return String(value.prefix(4))
            }
        }
        return ""
    }
    static func title(_ raw: String, year: String) -> (String,String)? {
        var name = clean(raw)
        var date = self.year(year)
        guard !name.contains("://"), !name.contains("\\") else { return nil }
        while let suffix = name.range(of:#"[\[【(]\s*((19|20)\d{2}|hd|bd|高清|蓝光|完结|[248]k|1080p|720p|2160p)\s*[\]】)]$"#,options:.regularExpression) {
            let digits = String(name[suffix].filter(\.isNumber))
            let y = self.year(digits)
            if !y.isEmpty {
                guard date.isEmpty || date == y else { return nil }
                date = y
            }
            name = String(name[..<suffix.lowerBound]).trimmingCharacters(in:.whitespaces)
        }
        guard !name.isEmpty else { return nil }
        return (name,date)
    }

    static func episode(_ raw: String) -> String? {
        let label = clean(raw)
        if let key = CloudTVEpisode.key(label) { return key }
        guard label.range(of:#"预告|合集|花絮|番外|加更|彩蛋|剪辑|特辑|特别篇|[集期话\d]\s*[-~./至、]\s*(第|ep)?\d|[集期话]\s*[(]?[上中下]"#,options:.regularExpression) == nil,
              let part = label.range(of:#"^(?:第\s*\d{1,5}\s*[集期话]|ep-?\d{1,5}|s\d{1,3}e\d{1,5}|\d{1,5})(?=$|[\s:、])"#,options:.regularExpression) else { return nil }
        return CloudTVEpisode.key(String(label[part]).replacingOccurrences(of:" ",with:""))
    }

    static func score(title: String, year: String, episode: String, candidate: String,
                      release: String, label: String, declared: String) -> Double {
        guard let target = self.title(title,year:year), let item = self.title(candidate,year:release),
              let key = self.episode(episode) else { return 0 }
        func compact(_ value: String) -> String { value.filter { !$0.isWhitespace && !$0.isPunctuation } }
        let name = compact(target.0)
        guard !name.isEmpty, name == compact(item.0),
              target.1.isEmpty || item.1.isEmpty || target.1 == item.1 else { return 0 }
        let visible = self.episode(label)
        let field = self.episode(declared)
        guard visible == key || (clean(label).isEmpty && field == key) else { return 0 }
        if key.hasPrefix("ep-"), let field, field != key { return 0 }
        return !target.1.isEmpty && target.1 == item.1 ? 1 : 0.95
    }
}

struct DanmuSegmentPlan {
    struct Part {
        let index: Int
        let start: Int
        let end: Int
        let relative: Bool
        var windows: Set<Int> {
            let width = DanmuSegmentCache.windowDurationMs
            guard end > start, end - start <= 360_000 else { return [] }
            let lo = (start + width - 1) / width, hi = end / width
            return lo < hi ? Set(lo..<hi) : []
        }
    }

    static func select(_ segments: [[String:Any]], window: Int?) -> [Part] {
        func milliseconds(_ raw: Any?) -> Int? {
            guard let value = raw as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID(),
                  let ms = Int(value.stringValue), (0...86_400_000).contains(ms) else { return nil }
            return ms
        }
        func seconds(_ raw: Any?) -> Int? {
            guard let n = raw as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
                  n.doubleValue.isFinite, (0...86_400).contains(n.doubleValue) else { return nil }
            return Int((n.doubleValue * 1000).rounded())
        }
        let width = DanmuSegmentCache.windowDurationMs
        let offsets = segments.indices.prefix(4096).compactMap { i -> (index:Int, start:Int)? in
            let row = segments[i]
            if let raw = row["startMs"] ?? row["rangeStartMs"] {
                guard let start = milliseconds(raw) else { return nil }
                return (i,start)
            }
            if let raw = row["segment_start"] {
                guard let start = seconds(raw) else { return nil }
                return (i,start)
            }
            return i < 2880 ? (i,i * width) : nil
        }.sorted { a,b in a.start == b.start ? a.index < b.index : a.start < b.start }
        var parts = [Part]()
        for (i, offset) in offsets.enumerated() {
            let row = segments[offset.index]
            let next = offsets.indices.contains(i+1) ? offsets[i+1].start : offset.start + width
            let explicit = milliseconds(row["endMs"] ?? row["rangeEndMs"]) ?? seconds(row["segment_end"])
            if (row["endMs"] != nil || row["rangeEndMs"] != nil || row["segment_end"] != nil), explicit == nil { continue }
            let duration = milliseconds(row["durationMs"]).map { offset.start + $0 }
            let end = explicit ?? duration ?? next
            guard end > offset.start, end <= 86_400_000 else { continue }
            parts.append(Part(index:offset.index, start:offset.start, end:end, relative:row["relative"] as? Bool == true))
        }
        guard let window else { return Array(parts.prefix(DanmuSegmentCache.maxCachedWindows)) }
        guard (0..<2880).contains(window) else { return [] }
        let start = window * width
        let hits = parts.indices.filter { parts[$0].start < start + width && parts[$0].end > start }
        guard let first = hits.first, let last = hits.last else { return [] }
        return (hits + [last+1,first-1]).filter { parts.indices.contains($0) }.prefix(8).map { parts[$0] }
    }
}

public struct DanmuTrack: Sendable {
    public let comments: [DanmuComment]
    public let window: Int?
    var covered = Set<Int>()
    public init(comments:[DanmuComment], window:Int? = nil) {
        self.comments = comments
        self.window = window
    }
    public static func window(_ ms: Int64, _ settings: DanmuSettings) -> Int {
        DanmuSegmentCache.computeWindowIndex(effectiveMs:DanmuSegmentCache.computeEffectiveMs(
            rawPositionMs:Int(ms),timeOffsetMs:settings.timeOffsetMs))
    }
}

/// Keep only exact, in-memory matches in this service instance. No credentials are written to disk.
actor DanmuHotTracks {
    struct Key: Hashable {
        let subscription: String
        let origin: String
        let episode: String
        let settings: DanmuSettings
    }
    struct Search: Hashable {
        let subscription: String
        let settings: DanmuSettings
        let title: String
        let year: String
        let episode: String
    }
    private var choices = [(Search,[DanmuMatchCandidate],Date)]()
    func lookup(_ query: Search) -> [DanmuMatchCandidate]? {
        choices.removeAll { Date().timeIntervalSince($0.2) > 900 }
        return choices.last { $0.0 == query }?.1
    }
    func remember(_ matches: [DanmuMatchCandidate], for query: Search) {
        guard !matches.isEmpty, matches.count <= 100 else { return }
        choices.removeAll { $0.0 == query }
        choices.append((query,matches,Date()))
        if choices.count > 12 { choices.removeFirst() }
    }
    private var rows = [(Key,DanmuTrack,Date)]()

    func find(_ key: Key, window: Int) -> DanmuTrack? {
        let now = Date()
        rows.removeAll { now.timeIntervalSince($0.2) > 900 }
        guard let hit = rows.last(where: { $0.0 == key && ($0.1.window == nil || $0.1.window == window ||
            $0.1.covered.contains(window)) })?.1 else { return nil }
        if hit.window == nil || hit.window == window { return hit }
        var reused = DanmuTrack(comments:hit.comments, window:window)
        reused.covered = hit.covered
        return reused
    }

    func save(_ track: DanmuTrack, key: Key) {
        guard !track.comments.isEmpty else { return }
        rows.removeAll { $0.0 == key && $0.1.window == track.window }
        rows.append((key,track,Date()))
        while rows.count > 6 { rows.removeFirst() }
    }
}

extension DanmuService {
    public func selectedTrack(_ candidate: DanmuMatchCandidate, settings: DanmuSettings, subscription: String,
                              positionMs: Int64, isPrivate: Bool) async throws -> DanmuTrack? {
        guard Self.parseConfiguredOrigins(settings.serverUrls).contains(candidate.sourceOrigin),
              CloudTVScope.shared.accepts(subscription) else { return nil }
        let key = DanmuHotTracks.Key(subscription:subscription,origin:candidate.sourceOrigin,
                                     episode:candidate.episodeId,settings:settings)
        let window = DanmuTrack.window(positionMs,settings)
        if !isPrivate, let hit = await hotTracks.find(key,window:window) { return hit }
        let loaded = try await fetchTrack(origin:key.origin,episodeId:key.episode,settings:settings,window:window)
        try Task.checkCancellation()
        guard CloudTVScope.shared.accepts(subscription), loaded.window != nil || !loaded.comments.isEmpty else { return nil }
        if !isPrivate { await hotTracks.save(loaded,key:key) }
        return loaded
    }

    public func automaticTrack(title: String, year: String, episode: CmsEpisode, settings: DanmuSettings,
                               subscription: String, positionMs: Int64, isPrivate: Bool) async throws -> DanmuTrack? {
        guard !episode.nameIsGenerated, DanmuIdentity.episode(episode.name) != nil,
              CloudTVScope.shared.accepts(subscription) else { return nil }
        let query = DanmuHotTracks.Search(subscription:subscription,settings:settings,title:title,year:year,episode:episode.name)
        let matches: [DanmuMatchCandidate]
        if !isPrivate, let previous = await hotTracks.lookup(query) { matches = previous }
        else {
            matches = try await searchEpisodes(title:title,settings:settings,year:year,episodeName:episode.name)
            try Task.checkCancellation()
            guard CloudTVScope.shared.accepts(subscription) else { return nil }
            if !isPrivate { await hotTracks.remember(matches,for:query) }
        }
        let window = DanmuTrack.window(positionMs,settings)
        var choices = [(DanmuHotTracks.Key,DanmuTrack?)]()
        var seen = Set<String>()
        for candidate in matches where candidate.confidence >= 0.95 && seen.insert(candidate.sourceOrigin).inserted {
            let tied = matches.filter { $0.sourceOrigin == candidate.sourceOrigin && $0.confidence == candidate.confidence }
            guard Set(tied.map(\.id)).count == 1 else { continue }
            let key = DanmuHotTracks.Key(subscription:subscription,origin:candidate.sourceOrigin,
                                          episode:candidate.episodeId,settings:settings)
            let hit = isPrivate ? nil : await hotTracks.find(key,window:window)
            if let hit, hit.comments.lazy.filter({ $0.timeMs / 30_000 == window }).prefix(30).count >= 30 { return hit }
            choices.append((key,hit))
        }
        var sparse: DanmuTrack?
        for (key,hit) in choices.prefix(3) {
            try Task.checkCancellation()
            let loaded: DanmuTrack
            if let hit { loaded = hit }
            else {
                guard let track = try? await fetchTrack(origin:key.origin,episodeId:key.episode,settings:settings,window:window),
                      track.window != nil || !track.comments.isEmpty else { continue }
                try Task.checkCancellation()
                guard CloudTVScope.shared.accepts(subscription) else { return nil }
                if !isPrivate { await hotTracks.save(track,key:key) }
                loaded = track
            }
            if loaded.window == nil || loaded.comments.contains(where: { $0.timeMs / DanmuSegmentCache.windowDurationMs == window }) {
                return loaded
            }
            if sparse == nil { sparse = loaded }
        }
        return sparse
    }
}
