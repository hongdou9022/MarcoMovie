// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Per-service memory only. A page URL is an opaque key for the reviewed engine;
/// it is never converted to a native request or resolved as a custom server.
actor PortableDanmuCatalog {
    struct Scope: Hashable, Sendable {
        let subscription: String
        let session: UInt64
    }
    private struct Search: Hashable {
        let scope: Scope
        let title: String
        let year: Int?
        let episode: String
        let season: Int?
        let hints: [String]
        let movie: Bool
        let supplement: Bool
    }
    private struct Page: Hashable {
        let scope: Scope
        let url: String
        let tvId: String?
        let timeline: PortableDanmuTimeline
    }
    private struct Entry {
        let page: Page
        let range: ClosedRange<Int>
        let comments: [DanmuComment]
        let stored: TimeInterval
    }
    private let engine: any PortableDanmuEngine
    private struct Directory {
        let matches: [DanmuMatchCandidate]
        let complete: Bool
        let retryAfter: TimeInterval
        let expires: TimeInterval

        func confirms(_ page: DanmuMatchCandidate) -> Bool {
            complete && matches.contains(page)
        }

        // A source may nominate one auto row. A URL whose identity changed
        // between a preview and completion must not reuse cached comments.
        static func verified(_ rows: [DanmuMatchCandidate],
                             previews: [DanmuMatchCandidate]) -> [DanmuMatchCandidate] {
            let seen = Set(previews + rows)
            let pages = Dictionary(grouping: seen, by: \.episodeId)
            let sources = Dictionary(grouping: seen, by: \.sourceOrigin)
            return rows.filter { pages[$0.episodeId]?.count == 1 && sources[$0.sourceOrigin]?.count == 1 }
        }
    }
    // Only visibility affects density. Never retain credentials or style in a review key.
    private struct Review: Hashable {
        let search: Search
        let index: Int
        let modes: [Bool]
        let rules: [String]
    }
    private var searches: [Search: Directory] = [:]
    private var reviews: [(Review, DanmuMatchCandidate?, TimeInterval)] = []
    private var generation: UInt64 = 0
    private var segments: [Entry] = []
    private var whole: Entry?
    private var preferred: (Search, DanmuMatchCandidate)?
    private enum Event: Sendable {
        case choices([DanmuMatchCandidate])
        case directory([DanmuMatchCandidate])
        case finished
        case response(DanmuTrack?)
        case deadline
    }
    private var now: TimeInterval { ProcessInfo.processInfo.systemUptime }

    init(engine: any PortableDanmuEngine) { self.engine = engine }

    private static func label(_ raw: String) -> String {
        raw.precomposedStringWithCompatibilityMapping.lowercased()
            .replacingOccurrences(of: #"【[^【】]{0,48}】\s*from\s+[\w.&+ -]+$"#, with:"",options:.regularExpression)
            .replacingOccurrences(of: #"^【[a-z0-9]+】"#, with:"", options:.regularExpression)
            .filter { !$0.isWhitespace }
    }

    // A bare date may be the only row without a caption. It cannot identify
    // one of several ordinary issues on that day. Never promote a different row
    // here; the protocol remains the authority for an exact episode.
    private static func automaticEpisode(_ show: PortableDanmuShow, query: PortableDanmuQuery,
                                         preview: Bool) -> PortableDanmuShow.Episode? {
        guard let selected = show.exact else { return nil }
        guard DanmuEpisodeLabel.hasDate(selected.title) else { return selected }
        let title = label(query.title ?? "")
        let year = query.year ?? show.year ?? 0
        func key(_ item: PortableDanmuShow.Episode) -> EpisodeKey? {
            let text = label(item.title)
                .replacingOccurrences(of: #"(?<=[年./月-])([0-9])(?![0-9])"#, with: "0$1", options: .regularExpression)
                .replacingOccurrences(of: #"\((第?[0-9零〇一二两三四五六七八九十百千]+期[上中下]?)\)"#,
                                      with: "$1", options: .regularExpression)
            return EpisodeKey(text, title: title, year: year)
        }
        guard let pick = key(selected), let date = pick.date, pick.ordinal.isEmpty else { return selected }
        // A later batch may still add the other issue. Numbered rows retain their fast path.
        guard !preview else { return nil }
        for row in show.episodes where row.url != selected.url {
            if let other = key(row), other.date == date, other.part == pick.part { return nil }
        }
        return selected
    }

    private static func choices(_ shows: [PortableDanmuShow], query: PortableDanmuQuery? = nil,
                                preview: Bool = false) -> [DanmuMatchCandidate] {
        var output = [DanmuMatchCandidate]()
        for show in shows {
            let episodes: [PortableDanmuShow.Episode]
            if let query {
                guard let item = automaticEpisode(show, query: query, preview: preview) else { continue }
                episodes = [item]
            } else { episodes = show.episodes }
            for item in episodes {
                var candidate = DanmuMatchCandidate(sourceOrigin: "builtin:" + show.source, animeId: show.source,
                    animeTitle: show.title.contains("://") ? "未标片名" : show.title, episodeId: item.url,
                    episodeTitle: item.title.isEmpty || item.title.contains("://") ? "未标集号" : item.title)
                candidate.portableTVId = item.tvId
                candidate.portableYear = show.year.flatMap { (1900...2099).contains($0) ? $0 : nil }
                if let query {
                    candidate.portableTimeline = item.timeline
                    candidate.portableSupplement = query.supplement == true
                }
                output.append(candidate)
            }
        }
        return output
    }

    /// A user-requested list includes both catalogs. Preserve arrival order so
    /// the picker can insert at its tail without disturbing filtering or scroll.
    func manual(_ query: PortableDanmuQuery,
                emit: @escaping @Sendable ([DanmuMatchCandidate]) async -> Void) async throws {
        try Task.checkCancellation()
        let (stream, output) = AsyncStream<Event>.makeStream()
        let workers = [false, true].map { supplement in
            Task { [engine] in
                defer { output.yield(.finished) }
                var request = query
                request.supplement = supplement
                let result = try? await engine.run(request) { shows in
                    output.yield(.choices(Self.choices(shows)))
                }
                if !Task.isCancelled, let shows = result?.shows {
                    output.yield(.choices(Self.choices(shows)))
                }
            }
        }
        defer {
            workers.forEach { $0.cancel() }
            output.finish()
        }
        var seen = Set<String>()
        var remaining = workers.count
        for await event in stream {
            try Task.checkCancellation()
            switch event {
            case .finished:
                remaining -= 1
            case .choices(let rows):
                let fresh = rows.filter { seen.insert($0.id + "\n" + $0.episodeTitle).inserted }
                if !fresh.isEmpty { await emit(fresh) }
            default:
                break
            }
            if remaining == 0 { break }
        }
        try Task.checkCancellation()
    }

    private func cached(_ page: Page, index: Int) -> Entry? {
        if let whole, whole.page == page { return whole }
        let cutoff = now - 900
        segments.removeAll { $0.stored < cutoff }
        return segments.last { $0.page == page && $0.range.contains(index) }
    }

    private func slice(_ entry: Entry, index: Int) -> [DanmuComment] {
        let rows = entry.comments
        func bound(_ time: Int) -> Int {
            var lo = 0, hi = rows.count
            while lo < hi {
                let mid = (lo + hi) / 2
                if rows[mid].timeMs < time { lo = mid + 1 } else { hi = mid }
            }
            return lo
        }
        return Array(rows[bound(index * 30_000)..<bound((index + 1) * 30_000)])
    }

    func track(_ candidate: DanmuMatchCandidate, scope: Scope, index: Int) async throws -> DanmuTrack {
        try Task.checkCancellation()
        guard candidate.isPortable, (0..<2880).contains(index) else { throw PortableDanmuError.invalid }
        let page = Page(scope: scope, url: candidate.episodeId, tvId: candidate.portableTVId,
                        timeline: candidate.portableTimeline)
        let entry: Entry
        if let hit = cached(page, index: index) { entry = hit }
        else {
            let data = try await engine.run(.window(page.url, index: index, tvId: page.tvId), preview: { _ in })
            try Task.checkCancellation()
            let range = try data.coverage(at: index)
            let rows = (data.rows ?? []).enumerated().compactMap { offset, row -> DanmuComment? in
                guard let mode = DanmuMode(rawValue: row.mode) else { return nil }
                return DanmuComment(id: "\(row.ms):\(offset)", timeMs: row.ms, mode: mode, colorRgb: row.rgb, text: row.text)
            }
            let full = data.full == true
            let capped = DanmuSegmentCache.sample(rows, limit: full ? 12_000 : 18_000)
            entry = Entry(page: page, range: range, comments: capped, stored: now)
            if full { whole = entry }
            else {
                segments.append(entry)
                while segments.count > 24 || segments.reduce(0, { $0 + $1.comments.count }) > 18_000 {
                    segments.removeFirst()
                }
            }
        }
        var comments = [DanmuComment]()
        if index > 0, let prior = cached(page, index: index - 1) {
            comments = slice(prior, index: index - 1).filter { $0.timeMs >= index * 30_000 - 12_000 }
        }
        comments += slice(entry, index: index)
        var track = DanmuTrack(comments: comments, window: index)
        if entry.range.contains(index + 1) { track.covered.insert(index + 1) }
        track.source = candidate
        return track
    }

    private func checkCurrent(_ operation: UInt64) throws {
        try Task.checkCancellation()
        guard generation == operation else { throw CancellationError() }
    }

    // The protocol's unique auto index is necessary but a film label such as
    // “正片” is not an episode identity. Keep this narrower than initial search.
    private struct EpisodeKey: Equatable {
        let date: Int?
        let ordinal: String
        let part: String

        private static let pattern = try! NSRegularExpression(pattern:
            #"^(?:(?:第|ep?)?((?:19|20)[0-9]{2}|[0-9]{2})(?:[-./年]?)([0-9]{2})[-./月]?([0-9]{2})日?期?)?"# +
            #"(?:(?:第|episode|ep|e|#)?(0*[1-9][0-9]{0,4}|[一二两三四五六七八九十百千零〇]{1,6})([集话話期])?)?([上中下]?)$"#)

        init?(_ label: String, title: String, year: Int) {
            let value = label.hasPrefix(title) ? String(label.dropFirst(title.count)) : label
            let text = value.replacingOccurrences(of: #"[\(【\[]([上中下])[\)】\]]"#, with: "$1",
                                                  options: .regularExpression)
                .replacingOccurrences(of: #"(?<=[期上中下]):[^:]+$"#, with: "", options: .regularExpression)
            guard let match = Self.pattern.firstMatch(in: text, range: NSRange(text.startIndex..., in: text))
            else { return nil }
            func field(_ i: Int) -> String {
                Range(match.range(at: i), in: text).map { String(text[$0]) } ?? ""
            }
            if let y = Int(field(1)), let m = Int(field(2)), let d = Int(field(3)) {
                let full = field(1).count == 2 ? 2000 + y : y
                guard (field(1).count == 4 || full == year),
                      DateComponents(calendar: Calendar(identifier: .gregorian), year: full, month: m, day: d)
                        .isValidDate else { return nil }
                date = full * 10_000 + m * 100 + d
            } else { date = nil }
            let number = field(4)
            guard date != nil || !number.isEmpty else { return nil }
            if number.isEmpty { ordinal = "" }
            else {
                guard number != "零", number != "〇", !field(5).isEmpty || Int(number) != nil,
                      !(number == text && number.count > 3) else { return nil }
                ordinal = (field(5) == "期" ? "issue" : "episode") + (Int(number).map(String.init) ?? number)
            }
            part = field(6)
        }
    }

    private static func compatible(_ a: DanmuMatchCandidate, _ b: DanmuMatchCandidate,
                                   _ query: PortableDanmuQuery) -> Bool {
        guard let year = a.portableYear, year == b.portableYear, query.year == nil || query.year == year,
              a.portableTimeline.trusted, a.portableTimeline == b.portableTimeline else { return false }
        func name(_ raw: String) -> String {
            let title = label(raw)
            return title.hasSuffix("(\(year))") ? String(title.dropLast(6)) : title
        }
        let title = name(a.animeTitle)
        guard !title.isEmpty, title != "未标片名", title == name(b.animeTitle), title == name(query.title ?? ""),
              [a.animeTitle, b.animeTitle, a.episodeTitle, b.episodeTitle, query.episode ?? ""].allSatisfy({
                  $0.range(of: #"(?i)剪辑|删减|加长|重制|导演版|抢先|抢鲜|预告|花絮|片头|时间轴|精简|精剪|加更|沉浸|纯享|cut|trailer|preview"#,
                           options: .regularExpression) == nil
              }) else { return false }
        func key(_ text: String) -> EpisodeKey? { EpisodeKey(label(text), title: title, year: year) }
        guard let current = key(a.episodeTitle), current == key(b.episodeTitle),
              let wanted = key(query.episode ?? ""), wanted.part == current.part else { return false }
        if current == wanted { return true }
        // A date-only request can refer to an issue number via a local hint.
        // Both candidate rows still have to agree on the exact same segment.
        guard let date = wanted.date, current.date == nil || current.date == date,
              current.ordinal.hasPrefix("issue") else { return false }
        if !wanted.ordinal.isEmpty { return wanted.ordinal == current.ordinal }
        let hints = query.hints.compactMap(key).filter { $0.part == current.part }
        return hints.contains { $0.date == date && $0.ordinal == current.ordinal }
            && !hints.contains { ($0.date == date) != ($0.ordinal == current.ordinal) }
    }

    func automatic(_ query: PortableDanmuQuery, scope: Scope, index: Int,
                   settings: DanmuSettings, playing: Bool = true,
                   onCurrent: (@Sendable (DanmuTrack) async -> Void)? = nil) async throws -> DanmuTrack? {
        try Task.checkCancellation()
        generation &+= 1
        let operation = generation
        guard playing, settings.hasVisibleDanmu,
              settings.serverUrls.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let title = query.title, let episode = query.episode, query.generated != true,
              (0..<2880).contains(index) else { return nil }

        func search(_ supplement: Bool) -> Search {
            Search(scope: scope, title: title, year: query.year, episode: episode, season: query.season,
                   hints: query.hints, movie: query.movie == true, supplement: supplement)
        }
        let primary = search(false)
        let review = Review(search: primary, index: index,
                            modes: [settings.showScroll, settings.showTop, settings.showBottom], rules: settings.blockRules)
        let score = DanmuWindowScore(index: index, settings: settings)
        let cutoff = now
        searches = searches.filter { $0.value.expires > cutoff }
        reviews.removeAll { $0.2 <= cutoff }

        let bound = preferred.flatMap { $0.0 == primary ? $0.1 : nil }
        let decision = reviews.last { $0.0 == review }
        var best: DanmuTrack?
        var highest = -1
        var tried = Set<String>()
        if let current = bound {
            // Always read the actual bound page first, even on a segment cache miss.
            tried.insert(current.episodeId)
            best = try? await track(current, scope: scope, index: index)
            try checkCurrent(operation)
            highest = best.map { score.count($0.comments) } ?? 0
            guard highest < DanmuWindowScore.threshold, Self.compatible(current, current, query) else { return best }
        }
        let required = max(DanmuWindowScore.threshold, highest * 2)
        func confirmed(_ page: DanmuMatchCandidate) -> Bool {
            searches[search(page.portableSupplement)]?.confirms(page) == true
        }
        if let decision {
            // Replaying a previously compared window can reuse its winning page. A
            // failed comparison must not start a fresh search on each clock tick.
            if let winner = decision.1, !tried.contains(winner.episodeId),
               bound.map({ confirmed($0) && confirmed(winner) && Self.compatible($0, winner, query) }) ?? true,
               let ready = try? await track(winner, scope: scope, index: index) {
                try checkCurrent(operation)
                let count = score.count(ready.comments)
                if count >= required || (highest <= 0 && count > 0) {
                    preferred = (primary, winner)
                    return ready
                }
            }
            try checkCurrent(operation)
            return best
        }
        let originalCount = highest
        if let best, highest > 0 {
            await onCurrent?(best)
            try checkCurrent(operation)
        }

        // A preview is good enough to start playback. Before replacing a bound
        // page, finish its own catalog first, even if the other one is cached.
        let owner = bound?.portableSupplement ?? false
        let phases: [(supplement: Bool, refresh: Bool)] = bound == nil
            ? [(false,false), (false,true), (true,false), (true,true)]
            : [owner, !owner].map { ($0, searches[search($0)]?.complete != true) }
        var remaining = [false: 3, true: 3]
        for (supplement, refresh) in phases {
            try checkCurrent(operation)
            let key = search(supplement)
            let hit = searches[key]
            // Only the owner's final response may establish a missing confirmation.
            if let bound, supplement != owner || !refresh, !confirmed(bound) { break }
            guard remaining[supplement, default: 0] > 0,
                  refresh ? (hit?.complete != true && (hit?.retryAfter ?? 0) <= now)
                          : hit?.matches.isEmpty == false else { continue }
            let (stream, output) = AsyncStream<Event>.makeStream()
            let worker = Task { [engine] in
                defer { output.yield(.finished) }
                guard refresh else { output.yield(.choices(hit?.matches ?? [])); return }
                var request = query
                request.supplement = supplement
                let result = try? await engine.run(request) { [request] group in
                    output.yield(.choices(Self.choices(group, query: request, preview: true)))
                }
                if !Task.isCancelled, let shows = result?.shows, result?.failed != true {
                    output.yield(.directory(Self.choices(shows, query: request)))
                }
            }
            let timeout = Task {
                do { try await Task.sleep(nanoseconds: 10_000_000_000) } catch { return }
                output.yield(.deadline)
            }
            var jobs = [Task<Void, Never>]()
            defer {
                worker.cancel()
                timeout.cancel()
                jobs.forEach { $0.cancel() }
                output.finish()
            }
            var found = [DanmuMatchCandidate]()
            var queued = [DanmuMatchCandidate]()
            var previews = hit?.matches ?? []
            var finalRows: [DanmuMatchCandidate]?
            var finished = false
            var inFlight = 0
            var expanded = false
            phase: for await event in stream {
                try checkCurrent(operation)
                switch event {
                case .choices(let group), .directory(let group):
                    var candidates = group
                    if case .choices = event, refresh {
                        previews += group
                        if bound != nil { continue phase }
                    }
                    if case .directory = event {
                        let verified = Directory.verified(group, previews: previews)
                        finalRows = verified
                        found.removeAll()
                        queued.removeAll()
                        if let bound {
                            if supplement == owner && !verified.contains(bound) { break phase }
                            candidates = verified
                        }
                    }
                    for candidate in candidates where !found.contains(where: { $0.episodeId == candidate.episodeId }) {
                        found.append(candidate)
                        guard !tried.contains(candidate.episodeId) else { continue }
                        if let bound, !Self.compatible(bound, candidate, query) { continue }
                        queued.append(candidate)
                    }
                case .finished:
                    finished = true
                case .response(let loaded):
                    inFlight -= 1
                    expanded = true
                    if let loaded {
                        let visible = score.count(loaded.comments)
                        if visible > highest && (originalCount <= 0 || visible >= required) {
                            best = loaded
                            highest = visible
                        }
                        if highest >= required { break phase }
                    }
                case .deadline:
                    break phase
                }
                while remaining[supplement, default: 0] > 0, inFlight < (expanded ? 2 : 1), !queued.isEmpty {
                    let candidate = queued.removeFirst()
                    guard tried.insert(candidate.episodeId).inserted else { continue }
                    remaining[supplement, default: 0] -= 1
                    inFlight += 1
                    jobs.append(Task {
                        let result = try? await self.track(candidate, scope: scope, index: index)
                        output.yield(.response(result))
                    })
                }
                if inFlight == 0 && (finished || remaining[supplement] == 0) { break }
            }
            try checkCurrent(operation)
            if refresh {
                let complete = finalRows != nil
                if let finalRows { found = finalRows }
                else if let hit { found += hit.matches.filter { !found.contains($0) } }
                // Empty failures retain the existing short backoff. Only the final
                // successful directory may suppress a later completion for five minutes.
                searches[key] = Directory(matches: found, complete: complete,
                                          retryAfter: finished && !complete ? now + 30 : now,
                                          expires: now + (found.isEmpty ? 30 : 300))
                if searches.count > 24, let oldest = searches.min(by: { $0.value.expires < $1.value.expires }) {
                    searches[oldest.key] = nil
                }
            }
            if highest >= required { break }
        }
        try checkCurrent(operation)
        if let source = best?.source { preferred = (primary, source) }
        if bound != nil || highest < DanmuWindowScore.threshold {
            reviews.append((review, best?.source, now + (best == nil ? 30 : 300)))
            if reviews.count > 64 { reviews.removeFirst() }
        }
        return best
    }
}
