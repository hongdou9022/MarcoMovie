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
    }
    private struct Entry {
        let page: Page
        let range: ClosedRange<Int>
        let comments: [DanmuComment]
        let stored: TimeInterval
    }
    private let engine: any PortableDanmuEngine
    private var searches: [(Search, [DanmuMatchCandidate], TimeInterval)] = []
    private var segments: [Entry] = []
    private var whole: Entry?
    private var preferred: (Search, DanmuMatchCandidate)?
    private enum Event: Sendable {
        case choices([DanmuMatchCandidate])
        case finished
        case response(DanmuTrack?)
        case deadline
    }
    private var now: TimeInterval { ProcessInfo.processInfo.systemUptime }

    init(engine: any PortableDanmuEngine) { self.engine = engine }

    private static func choices(_ shows: [PortableDanmuShow], manual: Bool) -> [DanmuMatchCandidate] {
        var output = [DanmuMatchCandidate]()
        for show in shows {
            let episodes = manual ? show.episodes : show.exact.map { [$0] } ?? []
            for item in episodes {
                var candidate = DanmuMatchCandidate(sourceOrigin: "builtin:" + show.source, animeId: show.source,
                    animeTitle: show.title.contains("://") ? "未标片名" : show.title, episodeId: item.url,
                    episodeTitle: item.title.isEmpty || item.title.contains("://") ? "未标集号" : item.title)
                candidate.portableTVId = item.tvId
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
                    output.yield(.choices(Self.choices(shows, manual: true)))
                }
                if !Task.isCancelled, let shows = result?.shows {
                    output.yield(.choices(Self.choices(shows, manual: true)))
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
        let page = Page(scope: scope, url: candidate.episodeId, tvId: candidate.portableTVId)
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

    // Process exact groups as they arrive. A dense first window cancels both
    // unfinished directory work and any outstanding network requests in that VM.
    func automatic(_ query: PortableDanmuQuery, scope: Scope, index: Int,
                   settings: DanmuSettings) async throws -> DanmuTrack? {
        guard settings.enabled, settings.showScroll || settings.showBottom || settings.showTop,
              let title = query.title, let episode = query.episode, query.generated != true,
              (0..<2880).contains(index) else { return nil }
        let score = DanmuWindowScore(index: index, settings: settings)
        var best: DanmuTrack?
        var highest = -1
        var tried = Set<String>()
        let primary = Search(scope: scope, title: title, year: query.year, episode: episode,
                             season: query.season, hints: query.hints, movie: query.movie == true, supplement: false)
        // Reuse the last winning window first. A whole file stays usable after directory expiry.
        if let (identity, choice) = preferred, identity == primary,
           cached(Page(scope: scope, url: choice.episodeId, tvId: choice.portableTVId), index: index) != nil,
           let ready = try? await track(choice, scope: scope, index: index) {
            tried.insert(choice.episodeId)
            best = ready
            highest = score.count(ready.comments)
            if highest >= DanmuWindowScore.threshold { return ready }
        }
        for supplement in [false, true] {
            try Task.checkCancellation()
            let key = Search(scope: scope, title: title, year: query.year, episode: episode,
                             season: query.season, hints: query.hints, movie: query.movie == true, supplement: supplement)
            let cutoff = now
            searches.removeAll { $0.2 <= cutoff }
            let hit = searches.last { $0.0 == key }?.1
            let (stream, output) = AsyncStream<Event>.makeStream()
            let request: PortableDanmuQuery = {
                var copy = query
                copy.supplement = supplement
                return copy
            }()
            let worker = Task { [engine] in
                defer { output.yield(.finished) }
                if let hit { output.yield(.choices(hit)); return }
                let result = try? await engine.run(request) { group in
                    output.yield(.choices(Self.choices(group, manual: false)))
                }
                if !Task.isCancelled, let shows = result?.shows {
                    output.yield(.choices(Self.choices(shows, manual: false)))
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
            var finished = false
            var inFlight = 0
            var expanded = false
            phase: for await event in stream {
                try Task.checkCancellation()
                switch event {
                case .choices(let group):
                    for candidate in group where !found.contains(where: { $0.episodeId == candidate.episodeId }) {
                        found.append(candidate)
                        if !tried.contains(candidate.episodeId) { queued.append(candidate) }
                    }
                case .finished:
                    finished = true
                case .response(let loaded):
                    inFlight -= 1
                    expanded = true
                    if let loaded {
                        let visible = score.count(loaded.comments)
                        if visible > highest { best = loaded; highest = visible }
                        if visible >= DanmuWindowScore.threshold { break phase }
                    }
                case .deadline:
                    break phase
                }
                // Start with a single exact match. Only a sparse/failed first fetch
                // unlocks two parallel alternatives, bounded by one deadline per phase.
                while jobs.count < 3, inFlight < (expanded ? 2 : 1), !queued.isEmpty {
                    let candidate = queued.removeFirst()
                    guard tried.insert(candidate.episodeId).inserted else { continue }
                    inFlight += 1
                    jobs.append(Task {
                        let result = try? await self.track(candidate, scope: scope, index: index)
                        output.yield(.response(result))
                    })
                }
                if inFlight == 0 && (finished || jobs.count >= 3) { break }
            }
            try Task.checkCancellation()
            if hit == nil {
                searches.append((key, found, now + (found.isEmpty ? 30 : 300)))
                if searches.count > 24 { searches.removeFirst() }
            }
            if highest >= DanmuWindowScore.threshold { break }
        }
        if let source = best?.source { preferred = (primary, source) }
        return best
    }
}
