// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if !CT124_PORTABLE
import XCTest
@testable import MarcoIOSCore
#endif

private actor CatalogFixture: PortableDanmuEngine {
    enum Behavior { case normal, failed, ambiguous, delayed, streaming }
    private let behavior: Behavior
    private(set) var calls = [String]()
    init(_ behavior: Behavior = .normal) { self.behavior = behavior }

    func run(_ input: PortableDanmuQuery,
             preview: @escaping @Sendable ([PortableDanmuShow]) -> Void) async throws -> PortableDanmuResult {
        let payload: [String: Any]
        if input.method == "search" {
            let extra = input.supplement == true
            calls.append(extra ? "extra" : "first")
            if behavior == .delayed { try await Task.sleep(nanoseconds: 5_000_000_000) }
            let episodes = [["title":"第2期","url":"unused"],["title":"第1期","url":extra ? "whole" : "pair","tvId":"112"]]
            var show: [String:Any] = ["source":extra ? "renren" : "imgo","title":"后会友期","year":2026,"episodes":episodes]
            if behavior != .ambiguous { show["auto"] = 1 }
            payload = ["shows":[show]]
        } else {
            let full = input.url == "whole"
            calls.append(input.url ?? "?")
            if !full && behavior == .failed { throw PortableDanmuError.unavailable }
            let from = full ? 0 : (input.index ?? 0) / 2 * 2
            let count = full ? 60 : 29
            var rows = [[Any]]()
            for window in from...(from + (full ? 3 : 1)) {
                let start = window * 30_000
                for i in 0..<count { rows.append([start + i * (full ? 500 : 1_000),1,0xffffff,"可见"]) }
                rows.append([start + 29_999,4,0xffffff,"屏蔽"])
                rows.append([start + 29_999,5,0xffffff,"固定"])
            }
            payload = ["full":full, "first":from, "last":from + 1, "rows":rows]
        }
        let result = try JSONDecoder().decode(PortableDanmuResult.self,
                                               from: JSONSerialization.data(withJSONObject: payload))
        if let shows = result.shows {
            preview(shows)
            if behavior == .streaming { try await Task.sleep(nanoseconds: 5_000_000_000) }
        }
        return result
    }
}

private actor Batches {
    private(set) var rows = [[DanmuMatchCandidate]]()
    func add(_ batch: [DanmuMatchCandidate]) { rows.append(batch) }
}

private enum PortableChecks {
    struct Failure: Error { let line: Int }
    static func check(_ condition: Bool, line: Int = #line) throws {
        guard condition else { throw Failure(line: line) }
    }

    static func matching() async throws {
        let request = PortableDanmuQuery.search(title: "后会友期", episode: "20261022", year: "2026", season: nil,
            movie: false, generated: false, supplement: false,
            hints: ["20261022第1期", "20261022第1期?token=x", "20261022第1期 密码", "第1期", "20261022第2期（下）"])!
        try check(request.hints == ["20261022第1期","20261022第2期（下）"])
        try check(DanmuEpisodeLabel.hasDate("２０２６年１０月２２日") && DanmuEpisodeLabel.hasDate("261029下"))
        try check(DanmuEpisodeLabel.isHint("２０２６１０２２ 第２期（下）"))
        try check(!DanmuEpisodeLabel.isHint("20261022第2期 私藏") && DanmuEpisodeLabel.isPersonalLabel("私人线路"))
        try check(!DanmuEpisodeLabel.keep("电影.2023.2160p") && !DanmuEpisodeLabel.keep("2023 1080p"))
        try check(!DanmuEpisodeLabel.hasDate("编号20261332") && DanmuEpisodeLabel.keep("2026-1-9"))
        let limit = DanmuEpisodeLabel.hintLimit
        let labels = (1...limit).map { "20261022第1期（\($0)）" }
        func dateHints(_ values: [String]) -> [String]? {
            PortableDanmuQuery.search(title: "后会友期", episode: "20261022", year: "2026", season: nil,
                movie: false, generated: false, supplement: false, hints: values)?.hints
        }
        try check(dateHints(labels) == labels)
        try check(dateHints(labels + ["20261022第2期"]) == [])
        try check(PortableDanmuQuery.search(title: "file:///demo", episode: "", year: "", season: nil,
            movie: false, generated: false, supplement: false) == nil)
        try check(PortableDanmuQuery.search(title: "token=fixture", episode: "", year: "", season: nil,
            movie: false, generated: false, supplement: false) == nil)
        let scope = PortableDanmuCatalog.Scope(subscription: "fixture", session: 1)
        let server = CatalogFixture()
        let catalog = PortableDanmuCatalog(engine: server)
        var settings = DanmuSettings()
        let off = try await catalog.automatic(request, scope: scope, index: 0, settings: settings)
        try check(off == nil)
        settings.enabled = true
        settings.showTop = false
        settings.appSecret = "fixture-only"
        var synthetic = request
        synthetic.generated = true
        _ = try await catalog.automatic(synthetic, scope: scope, index: 0, settings: settings)
        try check(await server.calls.isEmpty)
        let first = try await catalog.automatic(request, scope: scope, index: 0, settings: settings)!
        try check(first.source?.episodeId == "pair" && first.source?.portableTVId == "112")
        try check(DanmuWindowScore(index: 0, settings: settings).count(first.comments) == 30)
        try check(!first.needsFollowingWindow)
        let second = try await catalog.automatic(request, scope: scope, index: 1, settings: settings)!
        try check(second.needsFollowingWindow && second.comments.first!.timeMs < 30_000)
        try check(await server.calls == ["first","pair"])
        settings.blockRules = ["屏蔽"]
        let score = DanmuWindowScore(index: 1, settings: settings)
        try check(score.count(second.comments) == 29)
        let upgraded = try await catalog.automatic(request, scope: scope, index: 1, settings: settings)!
        try check(upgraded.source?.episodeId == "whole" && score.count(upgraded.comments) == 60)
        let seek = try await catalog.automatic(request, scope: scope, index: 3, settings: settings)!
        try check(seek.window == 3 && !seek.needsFollowingWindow)
        let chosen = try await catalog.track(first.source!, scope: scope, index: 1)
        try check(chosen.source == first.source && score.count(chosen.comments) == 29)
        try check(await server.calls == ["first","pair","extra","whole"])
        _ = try await catalog.track(first.source!, scope: .init(subscription:"fixture",session:2), index: 1)
        try check(await server.calls.count == 5)
        let ambiguous = CatalogFixture(.ambiguous)
        let fallback = PortableDanmuCatalog(engine: ambiguous)
        let none = try await fallback.automatic(request, scope: scope, index: 0, settings: settings)
        try check(none == nil)
        try check(await ambiguous.calls == ["first","extra"])
        let batches = Batches()
        try await fallback.manual(request) { rows in await batches.add(rows) }
        let manual = await batches.rows
        try check(manual.count == 2 && manual.allSatisfy { $0.count == 2 && $0[1].episodeTitle == "第1期" })
        let early = Batches()
        let streaming = Task {
            try await PortableDanmuCatalog(engine: CatalogFixture(.streaming)).manual(request) {
                await early.add($0)
            }
        }
        for _ in 0..<100 where await early.rows.isEmpty { try await Task.sleep(nanoseconds: 10_000_000) }
        let previews = await early.rows
        streaming.cancel()
        do { _ = try await streaming.value; throw Failure(line: #line) } catch is CancellationError {}
        try check(!previews.isEmpty)
        let recovered = try await PortableDanmuCatalog(engine: CatalogFixture(.failed))
            .automatic(request, scope: scope, index: 0, settings: settings)
        try check(recovered?.source?.episodeId == "whole")
        let slow = CatalogFixture(.delayed)
        let waiting = Task {
            try await PortableDanmuCatalog(engine: slow).automatic(request, scope: scope, index: 0, settings: settings)
        }
        while await slow.calls.isEmpty { await Task.yield() }
        waiting.cancel()
        do { _ = try await waiting.value; throw Failure(line: #line) } catch is CancellationError {}
        try check(await slow.calls == ["first"])
    }

    static func rendering() throws {
        var settings = DanmuSettings(enabled: true, showBottom: false, blockRules: ["屏蔽"])
        try check(settings.fontSize == 20)
        settings.timeOffsetMs = 1_000
        try check(DanmuTrack.prefetchPosition(after: 2, position: 76_999, playing: true, settings: settings) == nil)
        try check(DanmuTrack.prefetchPosition(after: 2, position: 77_000, playing: false, settings: settings) == nil)
        try check(DanmuTrack.prefetchPosition(after: 2, position: 77_000, playing: true, settings: settings) == 89_000)
        try check(DanmuTrack.prefetchPosition(after: 2, position: 89_000, playing: true, settings: settings) == nil)
        settings.applyClassicStyle()
        let result = try JSONDecoder().decode(DanmuSettings.self, from: JSONEncoder().encode(settings))
        try check(result.fontSize == 11.2 && result.opacity == 0.9 && result.maxRows == 14)
        try check(result.displayArea == 1 && result.speedMultiplier == 1.5 && !result.showBottom)
        try check(result.blockRules == ["屏蔽"] && result.enabled)
        try check(DanmuEpisodeLabel.keep("20261022 第1期 沉浸版") && DanmuEpisodeLabel.keep("第３期（下）"))
        try check(!DanmuEpisodeLabel.keep("第25集"))
        let cache = DanmuSegmentCache()
        cache.setBlockFilter(DanmuBlockFilter(rules: ["屏蔽"]))
        let rows = [
            DanmuComment(id:"a",timeMs:10_000,text:"过期"),
            DanmuComment(id:"b",timeMs:26_000,mode:.top,text:"固定过期"),
            DanmuComment(id:"c",timeMs:29_999,text:"屏蔽"),
            DanmuComment(id:"a",timeMs:30_000,text:"一"),
            DanmuComment(id:"b",timeMs:30_001,text:"二"),
            DanmuComment(id:"c",timeMs:30_002,text:"三")
        ]
        cache.bindPreloadedItems(rows, sessionId:"fixture")
        try check(cache.comments(atMs:30_003).map(\.text) == ["一","二","三"])
        var queue = DanmuCollisionQueue()
        let item = rows[3]
        queue.offer(rows[4], now:30_001, rows:2)
        queue.offer(rows[1], now:26_000, rows:2)
        queue.offer(item, now:30_101, rows:2)
        queue.offer(item, now:30_100, rows:1)
        queue.offer(item, now:30_100, rows:1)
        var attempts = 0
        queue.retry(now:30_450, rows:1, hasPin:true) { _ in attempts += 1; return true }
        try check(attempts == 0)
        queue.retry(now:30_600, rows:1, hasPin:false) { _ in attempts += 1; return false }
        queue.retry(now:30_601, rows:1, hasPin:false) { _ in attempts += 1; return true }
        try check(attempts == 1)
        queue.offer(item, now:30_000, rows:2)
        queue.clear()
        queue.retry(now:30_001, rows:1, hasPin:false) { _ in attempts += 1; return true }
        try check(attempts == 1)
    }

    static func transport() throws {
        var pauses = DanmuCooldowns()
        pauses.pause(["a":1,"b":999999],now:0)
        try check(pauses.active(now:59).count == 2)
        try check(pauses.active(now:60) == ["b"] && pauses.active(now:86400).isEmpty)
        try check(PortableDanmuHTTP.retrySeconds("999999") == 86400)
        try check(PortableDanmuHTTP.retrySeconds("Thu, 01 Jan 1970 00:01:10 GMT",now:Date(timeIntervalSince1970:0)) == 70)
        func accepts(_ raw: String, _ headers: [String:String] = [:]) -> Bool {
            (try? PortableDanmuRequest(id:1,url:raw,method:"GET",body:"",headers:headers,
                                       timeout:3000,binary:false,cool:"").endpoint()) != nil
        }
        let safe = "https://api.bilibili.com/x/v2/dm/web/seg.so"
        try check(accepts(safe))
        try check(!accepts("http://api.bilibili.com/a") && !accepts("https://dm.video.qq.com.attacker.invalid/a"))
        var userInfo = URLComponents(string: safe)!
        userInfo.user = "fixture"
        try check(!accepts(userInfo.string!) && !accepts("https://api.bilibili.com:443/a"))
        try check(!accepts(safe,["Cookie":"test"]) && !accepts(safe,["Authorization":"fake"]))
        let response = HTTPURLResponse(url:URL(string:safe)!,statusCode:200,httpVersion:nil,headerFields:["Set-Cookie":"test"])!
        let empty = PortableDanmuHTTP.response(response, data:Data(), binary:false)
        try check(!empty.contains("test"))
        let large = Data(count:PortableDanmuHTTP.limit + 1)
        try check(PortableDanmuHTTP.response(response,data:large,binary:false) == PortableDanmuHTTP.failure)
        let redirect = HTTPURLResponse(url:URL(string:safe)!,statusCode:302,httpVersion:nil,headerFields:nil)!
        try check(PortableDanmuHTTP.response(redirect,data:Data(),binary:false) == PortableDanmuHTTP.failure)
    }
}

#if CT124_PORTABLE
@main enum PortableMain {
    static func main() async throws {
        if CommandLine.arguments.count == 2 {
            try await DanmuWindowChecks.catalogReplay(at: URL(fileURLWithPath: CommandLine.arguments[1]))
            print("Swift CT139 OK")
            return
        }
        try PortableChecks.rendering()
        try PortableChecks.transport()
        try DanmuWindowChecks.clock()
        try await DanmuWindowChecks.continuous()
        try await DanmuWindowChecks.protection()
        try await DanmuWindowChecks.lateResult()
        try await DanmuWindowChecks.scheduler()
        try await DanmuWindowChecks.manualDuringReview()
        try await DanmuWindowChecks.matrix(at: URL(fileURLWithPath: CommandLine.arguments[1]))
        try await DanmuWindowChecks.confirmation()
        try await DanmuWindowChecks.identity()
        try await DanmuWindowChecks.replay()
        try await DanmuWindowChecks.timeline(at: URL(fileURLWithPath: CommandLine.arguments[2]))
        try await PortableChecks.matching()
        print("Swift CT124 OK")
    }
}
#else
final class PortableDanmuTests: XCTestCase {
    func testVisibilityAndCollisions() throws { try PortableChecks.rendering() }
    func testTransportBoundaries() throws { try PortableChecks.transport() }
    func testAutomaticSelectionAndCache() async throws { try await PortableChecks.matching() }

    func testIsolatedVM() async throws {
        let vm = try QuickJSBridge(isPrivate: true, danmuOnly: true)
        defer { vm.close() }
        let globals = try await vm.evaluateAsync("""
            [typeof __hostRequest,typeof __hostStorage,typeof marco_http_req,typeof fetch,
             __ctRandom(3).length,__ctDecode('5aW9','utf8')].join(',')
            """)
        XCTAssertEqual(globals,"undefined,undefined,undefined,undefined,4,好")
    }

    func testRealScriptsWithInjectedTencentResponses() async throws {
        var runner = PortableDanmuRunner()
        runner.transport = { request in
            guard let url = try? request.endpoint(), url.host == "dm.video.qq.com" else { return PortableDanmuHTTP.failure }
            let text = url.path.contains("/base/")
                ? #"{"segment_index":{"0":{"segment_name":"fixture","segment_start":0,"segment_end":30000}}}"#
                : #"{"barrage_list":[{"time_offset":1222,"content":"测试"},{"time_offset":30000,"content":"下一窗"}]}"#
            return String(decoding: try! JSONSerialization.data(withJSONObject: ["status":200,"bodyText":text]), as: UTF8.self)
        }
        let result = try await runner.run(.window("https://v.qq.com/x/page/abcdefghijk.html",index:0,tvId:nil))
        XCTAssertEqual(result.rows?.map(\.ms),[1222])
        XCTAssertEqual(result.rows?.first?.text,"测试")
    }
}
#endif
