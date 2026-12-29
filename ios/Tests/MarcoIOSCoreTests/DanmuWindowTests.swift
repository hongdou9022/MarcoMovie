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
    private(set) var calls = [String]()
    private(set) var completed = 0

    init(a: [Int] = [45, 2], b: [Int] = [0, 80], late: Bool = true, alternate: String = "第1集",
         slowB: Bool = false, masked: Bool = false) {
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
            let rows = extra ? [] : [show("A", "第1集"), show("B", alternate)]
            if !extra && late {
                preview([rows[0]])
                try await Task.sleep(nanoseconds: 165_000_000)
            }
            completed += 1
            return .init(failed: false, shows: rows, full: nil, first: nil, last: nil, rows: nil)
        }
        let index = input.index!
        let source = input.url!
        calls.append("\(source)\(index)")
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
    func testSharedMatrix() async throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        let fixture = root.appendingPathComponent("scripts/fixtures/ct125/reselection.json")
        guard FileManager.default.fileExists(atPath: fixture.path) else {
            throw XCTSkip("Run the repository matrix in the host test target")
        }
        try await DanmuWindowChecks.matrix(at: fixture)
    }
    func testVisibilityAndBindingProtection() async throws { try await DanmuWindowChecks.protection() }
    func testSlowResultAfterSeek() async throws { try await DanmuWindowChecks.lateResult() }
    func testPlayerWindowScheduling() async throws { try await DanmuWindowChecks.scheduler() }
    func testContinuousLateDirectory() async throws { try await DanmuWindowChecks.continuous() }
}
#endif
