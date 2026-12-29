// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import Foundation
#if !CT124_PORTABLE
import XCTest
@testable import MarcoIOSCore
#endif

/// No network. The first directory preview contains A, then B arrives after A's
/// first window. Only the final result establishes directory completeness.
private actor WindowFixture: PortableDanmuEngine {
    let counts: [[Int]]
    let late: Bool
    let alternate: String
    let slowB: Bool
    let masked: Bool
    let directory: [PortableDanmuShow]?
    let early: [PortableDanmuShow]?
    let backup: [PortableDanmuShow]
    private(set) var calls = [String]()
    private(set) var completed = 0

    init(a: [Int] = [45, 2], b: [Int] = [0, 80], late: Bool = true, alternate: String = "第1集",
         slowB: Bool = false, masked: Bool = false, directory: [PortableDanmuShow]? = nil,
         early: [PortableDanmuShow]? = nil, backup: [PortableDanmuShow] = []) {
        self.directory = directory
        self.early = early
        self.backup = backup
        counts = [a, b]
        self.late = late
        self.alternate = alternate
        self.slowB = slowB
        self.masked = masked
    }

    func run(_ input: PortableDanmuQuery,
             preview: @escaping @Sendable ([PortableDanmuShow]) -> Void) async throws -> PortableDanmuResult {
        if input.method == "search" {
            let extra = input.supplement == true
            calls.append(extra ? "extra" : "first")
            func show(_ source: String, _ label: String) -> PortableDanmuShow {
                .init(source: source, title: "节目", year: 2026,
                      episodes: [.init(title: label, url: source, tvId: nil)], auto: 0)
            }
            let rows = extra ? backup : directory ?? [show("A", "第1集"), show("B", alternate)]
            if !extra && (late || early != nil) {
                preview(early ?? [rows[0]])
                if late { try await Task.sleep(nanoseconds: 165_000_000) }
            }
            completed += 1
            return .init(failed: false, shows: rows, full: nil, first: nil, last: nil, rows: nil)
        }
        let index = input.index!
        let source = input.url!
        calls.append("\(source)\(index)")
        if early != nil && !late && source == "A" && index == 0 {
            // Allow the final directory to retract a preview while its first page is loading.
            try await Task.sleep(nanoseconds: 25_000_000)
        }
        if slowB && source == "B" {
            // Simulate a non-cooperative host that responds even after cancellation.
            try? await Task.sleep(nanoseconds: 160_000_000)
        }
        var rows = [[Any]]()
        if masked && index == 1 {
            for i in 0..<32 {
                rows.append([30_000 + i, 5, 0xffffff, "固定"])
                rows.append([31_000 + i, 1, 0xffffff, "广告"])
            }
            rows.sort { ($0[0] as! Int) < ($1[0] as! Int) }
        }
        for i in 0..<counts[source == "A" ? 0 : 1][index] {
            rows.append([index * 30_000 + 28_000 + i, 1, 0xffffff, "可见\(i)"])
        }
        return try JSONDecoder().decode(PortableDanmuResult.self, from: JSONSerialization.data(
            withJSONObject: ["full": false, "first": index, "last": index, "rows": rows]))
    }
}

private actor VisibleWindow {
    var source: String?
    var choices = [DanmuMatchCandidate]()
    func append(_ rows: [DanmuMatchCandidate]) { choices.append(contentsOf: rows) }
    func record(_ track: DanmuTrack) { source = track.source?.episodeId }
}

enum DanmuWindowChecks {
    struct Failure: Error { let details: String }
    static func check(_ condition: Bool, _ detail: String = "", line: Int = #line) throws {
        guard condition else { throw Failure(details: "Line \(line) \(detail)") }
    }
    static let request = PortableDanmuQuery.search(title:"节目",episode:"第1集",year:"2026",
        season:nil,movie:false,generated:false,supplement:false)!
    static let scope = PortableDanmuCatalog.Scope(subscription:"window-fixture",session:1)
    static let enabled = DanmuSettings(enabled:true)

    static func catalogReplay(at path: URL) async throws {
        struct Case: Decodable {
            let title: String
            let episode: String
            let hints: [String]
            let labels: [String]
            let expected: Int?
            let packet: PortableDanmuPacket
        }
        let cases = try JSONDecoder().decode([Case].self, from: Data(contentsOf: path))
        try check(cases.count == 70)
        for (i, item) in cases.enumerated() {
            let query = PortableDanmuQuery.search(title: item.title, episode: item.episode, year: "2026",
                season: nil, movie: false, generated: false, supplement: false, hints: item.hints)!
            guard let shows = item.packet.result?.shows, let early = item.packet.groups.first else {
                throw Failure(details: "missing directory \(i)")
            }
            let expected = item.expected.map { item.labels[$0] }
            let engine = WindowFixture(b: [45, 2], late: false, directory: shows, early: early)
            let catalog = PortableDanmuCatalog(engine: engine)
            let selected = try await catalog.automatic(query, scope: scope, index: 0, settings: enabled)
            try check(selected?.source?.episodeTitle == expected, "case \(i) \(item.episode) \(item.labels)")
            let pages = await engine.calls.filter { $0 != "first" && $0 != "extra" }
            try check(pages.count == (expected == nil ? 0 : 1), "unexpected preview fetch \(i)")
            let manual = VisibleWindow()
            try await catalog.manual(query) { await manual.append($0) }
            let rows = await manual.choices
            try check(rows.map(\.episodeTitle) == item.labels, "manual list changed \(i)")
            let picked = rows.last!
            let track = try await catalog.track(picked, scope: scope, index: 1)
            try check(track.source == picked, "manual selection changed \(i)")
        }
    }

    static func clock() throws {
        var clock = DanmuPresentationClock()
        clock.setRunning(true, at: 0)
        // Two hours of wall time with 60 Hz frames and a player update every 250 ms.
        for speed in [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0] {
            clock.setRate(speed, at: 0)
            var worst: Int64 = 0
            for frame in 0...432_000 {
                let time = Double(frame) / 60
                let expected = Int64((Double(frame) * speed * 1_000 / 60).rounded())
                if frame % 15 == 0 { _ = clock.submit(expected, at: time) }
                worst = max(worst, abs(clock.position(at: time) - expected))
            }
            try check(worst <= 1, "rate \(speed), drift \(worst)")
        }
        clock.setRate(1.5, at: 0)
        try check(clock.submit(0, at: 0, seek: true))
        try check(clock.position(at: 0.289) < 434 && clock.position(at: 0.300) == 450)
        clock.setRate(0.5, at: 0.300)
        try check(clock.position(at: 0.400) == 500)
        for i in 1...40 { clock.setRate(i.isMultiple(of: 2) ? 1.5 : 2, at: Double(i) + 1) }
        try check(clock.position(at: 43) == 1_500, "rate changes bypassed stall limit")
        try check(clock.submit(37_000, at: 44))
        try check(!clock.submit(37_100, at: 44.1))
        try check(clock.submit(37_050, at: 44.2, seek: true))
        try check(clock.position(at: 44.2) == 37_050)
        try check(clock.submit(19_000, at: 45))
        try check(clock.position(at: 45) == 19_000)
        clock.setRunning(false, at: 45.1)
        try check(clock.position(at: 47) == 19_000)
        _ = clock.submit(0, at: 48, seek: true)
        clock.setRunning(true, at: 50)
        try check(clock.position(at: 50) == 0 && clock.position(at: 50.3) == 450)
        clock.clear()
        try check(clock.position(at: 52) == 0)
        try check(clock.submit(0, at: 52) && clock.position(at: 52) == 0)
    }

    static func matrix(at url: URL) async throws {
        struct Sample: Decodable {
            let current: Int
            let alternative: Int
            let replace: Bool
        }
        let samples = try JSONDecoder().decode([Sample].self, from: Data(contentsOf: url))
        try check(samples.count == 11)
        for row in samples {
            let server = WindowFixture(a: [45,row.current], b: [0,row.alternative], late:false)
            let catalog = PortableDanmuCatalog(engine: server)
            _ = try await catalog.automatic(request, scope: scope, index: 0, settings: enabled)
            let next = try await catalog.automatic(request, scope: scope, index: 1, settings: enabled)
            let calls = await server.calls
            try check(next?.source?.episodeId == (row.replace ? "B" : "A"), "\(row) \(calls)")
            try check(calls.filter { $0 == "first" }.count == 1, "complete directory repeated")
            if row.current >= 30 { try check(calls == ["first","A0","A1"], "dense window fetched a backup") }
            _ = try await catalog.automatic(request, scope: scope, index: 1, settings: enabled)
            try check(await server.calls == calls, "same filter and window triggered another comparison")
        }
    }

    // Inject the extra fields into real protocol episode rows, including absent keys.
    private static func show(_ page: String, _ fields: [String: Any] = [:], year: Int? = 2026,
                             title: String = "节目", auto: Int? = 0) throws -> PortableDanmuShow {
        var episode: [String: Any] = ["title": "第1集", "url": page]
        episode.merge(fields) { _, new in new }
        var show: [String: Any] = ["source": page, "title": title, "episodes": [episode]]
        show["year"] = year
        show["auto"] = auto
        let data = try JSONSerialization.data(withJSONObject: ["shows": [show]])
        return try JSONDecoder().decode(PortableDanmuResult.self, from: data).shows![0]
    }

    private static func compare(_ rows: [PortableDanmuShow], replace: Bool, detail: String,
                                early: [PortableDanmuShow]? = nil, late: Bool = false,
                                backup: [PortableDanmuShow] = [], query: PortableDanmuQuery = request) async throws {
        let server = WindowFixture(late: late, directory: rows, early: early, backup: backup)
        let catalog = PortableDanmuCatalog(engine: server)
        let first = try await catalog.automatic(query, scope: scope, index: 0, settings: enabled)
        try check(first?.source?.episodeId == "A" && first?.comments.count == 45, detail)
        if late { try check(await server.completed == 0, "waited for completion \(detail)") }
        let next = try await catalog.automatic(query, scope: scope, index: 1, settings: enabled)
        let calls = await server.calls
        let count = DanmuWindowScore(index: 1, settings: enabled).count(next?.comments ?? [])
        try check(next?.source?.episodeId == (replace ? "B" : "A") && count == (replace ? 80 : 2),
                  "\(detail) \(calls)")
        try check(calls.contains("B1") == replace, "unconfirmed page fetched \(detail)")
        _ = try await catalog.automatic(query, scope: scope, index: 1, settings: enabled)
        try check(await server.calls == calls, "repeated review \(detail)")
    }

    static func timeline(at url: URL) async throws {
        let data = try Data(contentsOf: url)
        guard let rows = try JSONSerialization.jsonObject(with: data) as? [[String: Any]], rows.count == 16
        else { throw Failure(details: "invalid timeline matrix") }
        for (index, row) in rows.enumerated() {
            guard let a = row["current"] as? [String: Any], let b = row["alternative"] as? [String: Any],
                  let compatible = row["compatible"] as? Bool else { throw Failure(details: "row \(index)") }
            try await compare([show("A", a), show("B", b)], replace: compatible, detail: "timeline \(index + 1)")
        }
    }

    static func confirmation() async throws {
        let a = try show("A"), b = try show("B")
        let preview = [a, b]
        try await compare(preview, replace: true, detail: "both confirmed", early: preview, late: true)
        let revoked = try show("B", auto: nil)
        let revisedA = try show("A", ["introMs": 900])
        let revisedB = try show("B", ["introMs": 900])
        for (reason, final) in [
            ("removed alternative", [a]), ("ambiguous alternative", [a, revoked]),
            ("changed alternative", [a, revisedB]), ("removed current", [b]),
            ("ambiguous current", [try show("A", auto: nil), b]), ("changed current", [revisedA, b]),
            ("changed both", [revisedA, revisedB]), ("contradictory page", [a, b, revisedB])
        ] {
            try await compare(final, replace: false, detail: reason, early: preview, late: true)
        }
        try await compare([b], replace: false, detail: "denied before A0", early: [a])
        try await compare([a, b], replace: false, detail: "preview changed timing", early: [a, revisedB], late: true)
        try await compare([a, b], replace: false, detail: "preview changed page",
                          early: [a, show("B", ["tvId": "123"])], late: true)
        try await compare([revisedA], replace: false, detail: "denied across phases", early: [a],
                          late: true, backup: [b])
        try await compare([a], replace: true, detail: "confirmed across phases", early: [a],
                          late: true, backup: [b])
    }

    static func replay() async throws {
        // Start on the supplement, then compare the cached primary, then seek back.
        let server = WindowFixture(a: [4, 80, 2], b: [45, 2, 80], late: false,
                                   directory: [try show("A")], backup: [try show("B")])
        let catalog = PortableDanmuCatalog(engine: server)
        for (index, expected) in [(0, "B"), (1, "A"), (2, "B"), (1, "A")] {
            let page = try await catalog.automatic(request, scope: scope, index: index, settings: enabled)
            try check(page?.source?.episodeId == expected, "replay \(index)")
        }
        try check(await server.calls == ["first", "A0", "extra", "B0", "B1", "A1", "A2", "B2"])
    }

    static func identity() async throws {
        var unknown = request
        unknown.year = nil
        try await compare([show("A", year: nil), show("B", year: 0)],
                          replace: false, detail: "no year anywhere", query: unknown)
        try await compare([show("A"), show("B")], replace: true, detail: "known catalogue years", query: unknown)
        var film = request
        film.episode = "正片"
        film.movie = true
        try await compare([show("A", ["title": "正片"]), show("B", ["title": "正片"])],
                          replace: false, detail: "same film title alone", query: film)
        for year in [nil, 0, -1, 2025] as [Int?] {
            try await compare([show("A", year: year), show("B", year: year)], replace: false,
                              detail: "missing or conflicting year \(String(describing: year))")
        }
        try await compare([show("A"), show("B", year: nil)], replace: false, detail: "missing B year")
        try await compare([show("A", title: "同名"), show("B", title: "同名")],
                          replace: false, detail: "wrong programme")
        for label in ["正片", "未标集号", "第0集", "1-2集", "第1集 untrusted cut", "20260231", "第2集", "第1集（下）"] {
            let field = ["title": label]
            try await compare([show("A", field), show("B", field)], replace: false, detail: label)
        }
        let ambiguous: [[String: Any]] = [
            ["edition": "untrusted cut"], ["timelineId": ""], ["version": NSNull()],
            ["durationMs": 0], ["offsetMs": false], ["introMs": ["invalid"]]
        ]
        for fields in ambiguous {
            try await compare([show("A", fields), show("B", fields)], replace: false, detail: "ambiguous \(fields)")
        }
        try await compare([show("A", ["timelineId": "ABC"]), show("B", ["timelineId": "abc"])],
                          replace: false, detail: "case sensitive ID")
        try await compare([show("A", ["cut": "cinema"]), show("B", ["cut": "extended"])],
                          replace: false, detail: "different cuts")
        try await compare([show("A", ["title": "EP01"]), show("B", ["title": "第１集"])],
                          replace: true, detail: "equivalent episode")
        for label in ["第1期（下）", "20261022上", "20261022第1期（下）"] {
            var query = request
            query.episode = label
            let field = ["title": label]
            try await compare([show("A", field), show("B", field)], replace: true, detail: label, query: query)
        }
        var dated = request
        dated.episode = "20261022"
        dated.hints = ["20261022第1期"]
        try await compare([show("A", ["title": "【A】2026-10-22 第1期:首播"], title: "节目(2026)【综艺】from A"),
                           show("B", ["title": "20261022第1期"], title: "节目(2026)【综艺】from B")],
                          replace: true, detail: "date resolved by local hint", query: dated)
        dated.hints.append("20261022第2期")
        try await compare([show("A", ["title": "第1期"]), show("B", ["title": "第1期"])],
                          replace: false, detail: "conflicting hints", query: dated)
        // Old comments for the same opaque page on another timeline must not be reused.
        let timed = try [show("A", ["timelineId": "v2"]), show("B", ["timelineId": "v2"])]
        let server = WindowFixture(late: false, directory: timed)
        let bank = PortableDanmuCatalog(engine: server)
        var stale = DanmuMatchCandidate(sourceOrigin: "builtin:B", animeId: "B", animeTitle: "节目",
                                        episodeId: "B", episodeTitle: "第1集")
        stale.portableTimeline = try show("B", ["timelineId": "v1"]).episodes[0].timeline
        _ = try await bank.track(stale, scope: scope, index: 1)
        _ = try await bank.automatic(request, scope: scope, index: 0, settings: enabled)
        let fresh = try await bank.automatic(request, scope: scope, index: 1, settings: enabled)
        try check(fresh?.source?.episodeId == "B")
        try check(await server.calls == ["B1", "first", "A0", "A1", "B1"])

        let edition = try [show("A", ["version": "v1"]), show("B", ["version": "v2"])]
        let initial = WindowFixture(a: [29], b: [30], late: false, directory: edition)
        let catalog = PortableDanmuCatalog(engine: initial)
        let selected = try await catalog.automatic(request, scope: scope, index: 0, settings: enabled)
        try check(selected?.source?.episodeId == "B", "initial choice was restricted")
        let picked = VisibleWindow()
        let manual = PortableDanmuCatalog(engine: WindowFixture(late: false, directory: edition))
        _ = try await manual.automatic(request, scope: scope, index: 0, settings: enabled)
        try await manual.manual(request) { rows in
            if let page = rows.last, let track = try? await manual.track(page, scope: scope, index: 0) {
                await picked.record(track)
            }
        }
        try check(await picked.source == "B", "manual choice was restricted")
    }

    static func protection() async throws {
        let server = WindowFixture(late:false, masked:true)
        let catalog = PortableDanmuCatalog(engine:server)
        let first = try await catalog.automatic(request,scope:scope,index:0,settings:enabled)!
        let current = try await catalog.track(first.source!,scope:scope,index:1)
        try check(current.source == first.source && current.comments.count > 80)
        try check(await server.calls == ["first","A0","A1"], "manual selection searched other sources")
        var hidden = enabled
        hidden.showBottom = false
        hidden.showTop = false
        hidden.showScroll = false
        let off = try await catalog.automatic(request,scope:scope,index:1,settings:hidden)
        let paused = try await catalog.automatic(request,scope:scope,index:1,settings:enabled,playing:false)
        var custom = enabled
        custom.serverUrls = "https://fixture.invalid"
        let configured = try await catalog.automatic(request,scope:scope,index:1,settings:custom)
        try check(off == nil && paused == nil && configured == nil)
        try check(DanmuTrack.prefetchPosition(after:0,position:24_000,playing:true,settings:hidden) == nil)
        try check(await server.calls == ["first","A0","A1"])
        hidden.showScroll = true
        let dense = try await catalog.automatic(request,scope:scope,index:1,settings:hidden)
        try check(dense?.source == current.source, "unblocked window was already dense")
        hidden.blockRules = ["广告"]
        let visible = DanmuWindowScore(index:1,settings:hidden)
        try check(visible.count(current.comments) == 2)
        let filtered = try await catalog.automatic(request,scope:scope,index:1,settings:hidden)
        try check(filtered?.source?.episodeId == "B" && visible.count(filtered?.comments ?? []) == 80)
        try check(await server.calls == ["first","A0","A1","B1"])

        for label in ["第1集 精剪版","第1集 下","第2集","预告"] {
            let mismatch = WindowFixture(late:false, alternate:label)
            let other = PortableDanmuCatalog(engine:mismatch)
            _ = try await other.automatic(request,scope:scope,index:0,settings:enabled)
            let kept = try await other.automatic(request,scope:scope,index:1,settings:enabled)
            try check(kept?.source?.episodeId == "A",label)
            try check(await !mismatch.calls.contains("B1"), "incompatible window loaded")
        }
        // An initial search is free to pick the first dense candidate.
        let initial = WindowFixture(a:[29],b:[30],late:false)
        let initialPage = try await PortableDanmuCatalog(engine:initial)
            .automatic(request,scope:scope,index:0,settings:enabled)
        try check(initialPage?.source?.episodeId == "B")

        var gate = DanmuWindowState()
        let firstTicket = gate.begin(position:0,playing:true,settings:enabled)!
        try check(gate.advance(position:33_000,playing:true,settings:enabled,displayed:nil) == .load)
        let seek = gate.begin(position:33_000,playing:true,settings:enabled)!
        gate.finish(firstTicket)
        try check(!gate.accepts(firstTicket,position:0,settings:enabled))
        try check(gate.accepts(seek,position:33_000,settings:enabled))
        try check(gate.advance(position:33_000,playing:false,settings:enabled,displayed:0) == .cancel)
        try check(!gate.accepts(seek,position:33_000,settings:enabled))
        hidden.showScroll = false
        try check(gate.begin(position:33_000,playing:true,settings:hidden) == nil)
        try check(gate.advance(position:90_000,playing:true,settings:hidden,displayed:0) == .none)
        hidden.showBottom = true
        try check(gate.advance(position:90_000,playing:true,settings:hidden,displayed:0) == .load)
        let resumed = gate.begin(position:90_000,playing:true,settings:hidden)!
        try check(gate.advance(position:90_001,playing:true,settings:hidden,displayed:0) == .none)
        gate.reset()
        try check(!gate.accepts(resumed,position:90_001,settings:hidden))
    }

    static func lateResult() async throws {
        let server = WindowFixture(a:[45,2,42], b:[0,80,0], late:false, slowB:true)
        let catalog = PortableDanmuCatalog(engine:server)
        let visible = VisibleWindow()
        _ = try await catalog.automatic(request,scope:scope,index:0,settings:enabled)
        let old = Task {
            try await catalog.automatic(request,scope:scope,index:1,settings:enabled) { current in
                await visible.record(current)
            }
        }
        for _ in 0..<100 {
            if await server.calls.contains("B1") { break }
            try await Task.sleep(nanoseconds: 2_000_000)
        }
        try check(await visible.source == "A", "current sparse comments withheld during review")
        let sought = try await catalog.automatic(request,scope:scope,index:2,settings:enabled)
        try check(sought?.source?.episodeId == "A")
        do { _ = try await old.value; throw Failure(details:"late request was accepted") } catch is CancellationError {}
        let replay = try await catalog.automatic(request,scope:scope,index:2,settings:enabled)
        try check(replay?.source?.episodeId == "A")
        try check(await server.calls == ["first","A0","A1","B1","A2"])
    }

    @MainActor
    static func manualDuringReview() async throws {
        let pages = try [show("A"), show("B"), show("C", ["title": "第1集 剪辑版"], auto: nil)]
        let server = WindowFixture(late: false, slowB: true, directory: pages)
        let catalog = PortableDanmuCatalog(engine: server)
        let playback = DanmuWindowPlayback()
        let picker = VisibleWindow()
        try await catalog.manual(request) { await picker.append($0) }
        let selected = await picker.choices.last!
        try check(selected.episodeId == "C")
        _ = try await catalog.automatic(request, scope: scope, index: 0, settings: enabled)
        var displayed: DanmuMatchCandidate?
        var reviewEnded = false
        playback.submit(position: 37_000, playing: true, settings: enabled) { ticket in
            defer { reviewEnded = true }
            let track = try? await catalog.automatic(request, scope: scope, index: 1, settings: enabled)
            if playback.accepts(ticket, position: 37_000, settings: enabled) {
                displayed = track?.source
            }
        }
        for _ in 0..<100 where await !server.calls.contains("B1") {
            try await Task.sleep(nanoseconds: 1_000_000)
        }
        try check(await server.calls.contains("B1") && !reviewEnded, "review did not overlap the pick")
        playback.submit(position: 37_000, playing: true, settings: enabled) { ticket in
            let track = try? await catalog.track(selected, scope: scope, index: 1)
            if playback.accepts(ticket, position: 37_000, settings: enabled) {
                displayed = track?.source
            }
        }
        for _ in 0..<200 where playback.isPending || !reviewEnded {
            try await Task.sleep(nanoseconds: 1_000_000)
        }
        try check(reviewEnded && displayed == selected, "automatic result replaced the manual cut")
        try check(await server.calls.last == "C1")
    }

    @MainActor
    static func scheduler() async throws {
        let playback = DanmuWindowPlayback()
        let server = WindowFixture(late:false)
        let catalog = PortableDanmuCatalog(engine:server)
        let current = try await catalog.automatic(request,scope:scope,index:0,settings:enabled)!
        let hidden = DanmuSettings(enabled:true,showScroll:false,showTop:false,showBottom:false)
        func clock(_ position: Int64, _ settings: DanmuSettings, playing: Bool = true) -> Bool {
            playback.advance(position:position,playing:playing,settings:settings,displayed:0) { page, _, next in
                _ = try? await catalog.track(page, scope:scope, index:DanmuTrack.window(next,settings))
            }
        }
        var lateAccepted = false
        var began = false
        playback.submit(position:19_000,playing:true,settings:enabled) { ticket in
            playback.prepare(current,subscription:scope.subscription)
            began = true
            try? await Task.sleep(nanoseconds:2_000_000_000)
            lateAccepted = playback.accepts(ticket,position:19_000,settings:enabled)
        }
        for _ in 0..<100 where !began { await Task.yield() }
        try check(began && playback.isPending)
        try check(!clock(20_000,enabled))
        try check(!clock(20_000,hidden))
        try check(!playback.isPending)
        try check(!clock(20_000,enabled,playing:false))
        try check(await server.calls == ["first","A0"], "prefetch raced current window")
        try check(clock(20_000,enabled))
        playback.submit(position:20_000,playing:true,settings:enabled) { ticket in
            if playback.accepts(ticket,position:20_000,settings:enabled) {
                playback.prepare(current,subscription:scope.subscription)
            }
        }
        for _ in 0..<100 where playback.isPending { await Task.yield() }
        try check(!lateAccepted && !playback.isPending)
        try check(!clock(20_000,enabled) && !clock(20_001,enabled))
        for _ in 0..<100 {
            if await server.calls.count == 3 { break }
            try await Task.sleep(nanoseconds:1_000_000)
        }
        try check(await server.calls == ["first","A0","A1"])
        playback.cancel()
        try check(!clock(20_002,enabled))
    }

    static func continuous() async throws {
        let server = WindowFixture()
        let catalog = PortableDanmuCatalog(engine: server)
        let first = try await catalog.automatic(request, scope: scope, index: 0, settings: enabled)
        try check(first?.source?.episodeId == "A" && first?.comments.count == 45)
        try check(await server.completed == 0, "first window waited for the late candidate")
        let next = try await catalog.automatic(request, scope: scope, index: 1, settings: enabled)
        let calls = await server.calls
        let visible = DanmuWindowScore(index: 1, settings: enabled).count(next?.comments ?? [])
        try check(next?.source?.episodeId == "B" && visible == 80, "A45 -> \(visible), \(calls)")
        try check(calls == ["first","A0","A1","first","B1"], "\(calls)")
    }
}

#if !CT124_PORTABLE
final class DanmuWindowTests: XCTestCase {
    func testLongPlaybackAndResume() throws { try DanmuWindowChecks.clock() }
    func testSharedMatrix() async throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        let fixture = root.appendingPathComponent("scripts/fixtures/ct125/reselection.json")
        guard FileManager.default.fileExists(atPath: fixture.path) else {
            throw XCTSkip("Run the repository matrix in the host test target")
        }
        try await DanmuWindowChecks.matrix(at: fixture)
        try await DanmuWindowChecks.timeline(at: root.appendingPathComponent("scripts/fixtures/ct125/timeline.json"))
    }
    func testDirectoryConfirmation() async throws { try await DanmuWindowChecks.confirmation() }
    func testReplayingConfirmedSources() async throws { try await DanmuWindowChecks.replay() }
    func testTrustedEpisodeAndTiming() async throws { try await DanmuWindowChecks.identity() }
    func testVisibilityAndBindingProtection() async throws { try await DanmuWindowChecks.protection() }
    func testSlowResultAfterSeek() async throws { try await DanmuWindowChecks.lateResult() }
    func testManualCutDuringReview() async throws { try await DanmuWindowChecks.manualDuringReview() }
    func testPlayerWindowScheduling() async throws { try await DanmuWindowChecks.scheduler() }
    func testContinuousLateDirectory() async throws { try await DanmuWindowChecks.continuous() }
}
#endif
