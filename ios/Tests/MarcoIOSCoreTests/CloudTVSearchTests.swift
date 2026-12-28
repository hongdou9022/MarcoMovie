// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class CloudTVSearchTests: XCTestCase {
    private var site: CmsSite {
        CmsSite(key: "sub::cloudtv-managed:a::ct_1", name: "示例", type: 1,
                api: "https://fixture.invalid/api", subscriptionId: CloudTVScope.prefix + "a")
    }

    func testFailureAndVerificationWithRowsAreNotCacheableHits() throws {
        let item = #"{"vod_id":"1","vod_name":"示例"}"#
        XCTAssertEqual(try CmsClient.checkedSearchListing("{\"code\":1,\"list\":[\(item)]}", site: site).count, 1)
        XCTAssertTrue(try CmsClient.checkedSearchListing(#"{"data":{"list":[]}}"#, site: site).isEmpty)
        for raw in [#"{"code":200}"#, #"{"code":403,"list":[]}"#, #"{"success":false,"list":[]}"#,
                    "{\"msg\":\"失败\",\"list\":[\(item)]}", "not json"] {
            XCTAssertThrowsError(try CmsClient.checkedSearchListing(raw, site: site))
        }
        XCTAssertThrowsError(try CmsClient.checkedSearchListing(#"{"msg":"需要验证码","list":[]}"#, site: site)) {
            XCTAssertTrue($0 is SourceVerificationError)
        }
    }

    func testCacheExpiryAndAccountChanges() {
        let scope = CloudTVScope.shared
        let previous = scope.owner
        defer { scope.activate(previous) }
        scope.activate("a")
        let context = CloudTVSearchContext()
        var cache = CloudTVSearchCache()
        let videos = [CmsVideo(id: "1", title: "标题")]
        cache.store([], site: site, query: "标题", delay: 2, in: context, now: 10)
        cache.store(videos, site: site, query: "标题", delay: -1, in: context, now: 10)
        XCTAssertNil(cache.result(site, query: "标题", in: context, now: 11))
        cache.store(videos, site: site, query: "标题", delay: 0, in: context, now: 10)
        XCTAssertNil(cache.result(site, query: "不同", in: context, now: 11))
        var changed = site
        changed.api = "https://fixture.invalid/changed"
        XCTAssertNil(cache.result(changed, query: "标题", in: context, now: 11))
        XCTAssertEqual(cache.result(site, query: "标题", in: context, now: 189), videos)
        XCTAssertNil(cache.result(site, query: "标题", in: context, now: 190))
        cache.store(videos, site: site, query: "标题", delay: 1, in: context, now: 191)
        scope.activate("b")
        scope.activate("a")
        XCTAssertNil(cache.result(site, query: "标题", in: context, now: 192))
        XCTAssertNil(cache.result(site, query: "标题", in: CloudTVSearchContext(), now: 192))
    }

    func testCountersOnlyAverageSuccessfulResponses() {
        var counts = CloudTVSearchStats.Counts()
        counts.add(.failure, delay: 900)
        counts.add(.timeout, delay: 2000)
        XCTAssertNil(counts.meanMs)
        counts.add(.hit, delay: 0)
        counts.add(.empty, delay: 204)
        XCTAssertEqual(counts.total, 4)
        XCTAssertEqual(counts.successful, 2)
        XCTAssertEqual(counts.hits, 1)
        XCTAssertEqual(counts.meanMs, 102)
    }

    func testResetChecksRevisionAndCannotClearNewSamples() async throws {
        let scope = CloudTVScope.shared
        let previous = scope.owner
        scope.activate("a")
        let coordinator = NetworkPathTransitionCoordinator.shared
        coordinator.resetForTesting(initialSnapshot: .init(isSatisfied: true, primaryInterfaceNames: ["fixture"]))
        let name = UUID().uuidString
        defer {
            UserDefaults(suiteName: name)?.removePersistentDomain(forName: name)
            coordinator.restoreLiveSamplingForTesting()
            scope.activate(previous)
        }
        let stats = CloudTVSearchStats(suite: name)
        let context = CloudTVSearchContext()
        await stats.record(.empty, delay: 1, site: site, context: context)
        let initial = await stats.rows([site], context: context)
        let first = try XCTUnwrap(initial.first)
        await stats.record(.timeout, delay: 0, site: site, context: context)
        let rejected = await stats.reset(first)
        XCTAssertFalse(rejected)
        let next = await stats.rows([site], context: context)
        let current = try XCTUnwrap(next.first)
        XCTAssertEqual(current.counts?.total, 2)
        let accepted = await stats.reset(current)
        XCTAssertTrue(accepted)
        let last = await stats.rows([site], context: context)
        XCTAssertNil(last.first?.counts)
    }

    func testLiveEmptyStateKeepsPrivateSpaceIndependent() {
        func resolve(_ owner: String? = nil, expired: Bool = false, privacy: Bool = false,
                     sources: Bool = false, loading: Bool = false, failed: Bool = false) -> CloudTVLiveEmpty {
            .resolve(privateSpace: privacy, owner: owner, expired: expired, sources: sources,
                     loading: loading, failed: failed)
        }
        XCTAssertEqual(resolve(), .guest)
        XCTAssertEqual(resolve("a"), .member)
        XCTAssertEqual(resolve(expired: true), .expired)
        XCTAssertEqual(resolve("a", expired: true, privacy: true), .manual)
        XCTAssertEqual(resolve(sources: true), .filtered)
        XCTAssertEqual(resolve(sources: true, failed: true), .failed)
        XCTAssertNil(resolve(sources: true, loading: true).action)
    }

    func testDriveSignalsUseLinksBeforeLabelsAndRetainDirectSources() throws {
        let share = CmsEpisode(name: "正片", url: "https://pan.quark.cn/s/fixture")
        let direct = CmsEpisode(name: "正片", url: "https://fixture.invalid/movie.m3u8?test=1")
        var item = CmsVideo(id: "1", title: "故事【阿里】", remarks: "百度",
                            lines: [CmsLine(name: "阿里", episodes: [share])])
        func visible(_ drives: [String]) -> Bool {
            !CloudTVDriveFilter.filter([item], site: site, available: drives).isEmpty
        }
        XCTAssertTrue(visible(["quark"]))
        XCTAssertFalse(visible(["ali", "baidu"]))
        item.lines.append(CmsLine(name: "百度", episodes: [CmsEpisode(name: "正片", url: "push://baidu/1")]))
        XCTAssertTrue(visible(["baidu"]))
        XCTAssertFalse(visible([]))
        item.lines[0].episodes.append(direct)
        XCTAssertTrue(visible([]))
        item.lines = []
        XCTAssertTrue(visible(["baidu"]))
        item.remarks = "更新至115集"
        XCTAssertFalse(visible(["115"]))
        item.title = "阿里巴巴"
        XCTAssertTrue(visible([]))
        item.title = "故事【115】"
        XCTAssertTrue(visible(["115"]))
        XCTAssertFalse(visible([]))
        item.id = direct.url
        XCTAssertTrue(visible([]))
    }

    func testDriveLabelsWithoutPlaybackURLsAndExternalLibraries() throws {
        let raw = #"{"list":[{"vod_id":"1","vod_name":"故事","vod_play_from":"夸克$$$189"}]}"#
        let items = try CmsParser.parseListing(raw).videos
        XCTAssertEqual(items.first?.searchPlayFrom, "夸克$$$189")
        XCTAssertEqual(CloudTVDriveFilter.filter(items, site: site, available: ["tianyi"]).count, 1)
        XCTAssertTrue(CloudTVDriveFilter.filter(items, site: site, available: ["uc"]).isEmpty)
        var source = site
        source.name = "玩偶盘搜"
        let ordinary = [CmsVideo(id: "42", title: "故事")]
        XCTAssertTrue(CloudTVDriveFilter.filter(ordinary, site: source, available: []).isEmpty)
        XCTAssertEqual(CloudTVDriveFilter.filter(ordinary, site: source, available: ["pikpak"]), ordinary)
        for api in ["alist://account/demo", "emby://account/demo", "csp_AListGuard"] {
            source.api = api
            XCTAssertEqual(CloudTVDriveFilter.filter(items, site: source, available: []), items)
        }
        for provider in NetdiskProvider.allCases {
            var video = ordinary[0]
            video.searchPlayFrom = CloudTVDrives.names[provider.rawValue] ?? provider.rawValue
            XCTAssertTrue(CloudTVDriveFilter.filter([video], site: site, available: []).isEmpty)
            XCTAssertEqual(CloudTVDriveFilter.filter([video], site: site, available: [provider.rawValue]), [video])
        }
    }

    func testOfflineTitlesMatchInitialsFullPinyinMixedAndAliases() async {
        for (query, title) in [("LL  DQ", "流浪地球"), ("zl2", "战狼2"), ("liulangdiqiu", "流浪地球"), ("lldiqiu", "流浪地球"), ("xpq", "流浪地球"),
                               ("ttnkh", "泰坦尼克号"), ("tdnh", "泰坦尼克号"), ("zhz", "甄嬛传"),
                               ("qingyn", "庆余年"), ("guanghuan", "光环"), ("nezha", "哪吒之魔童降世"),
                               ("cj1995", "肖申克的救赎"), ("fl4", "复仇者联盟4：终局之战")] {
            let values = await CloudTVTitleIndex.shared.suggestions(query)
            XCTAssertEqual(values.first, title, query)
            XCTAssertEqual(Set(values).count, values.count)
            XCTAssertLessThanOrEqual(values.count, 6)
        }
        for query in [" ", "x", String(repeating: "a", count: 193)] {
            let values = await CloudTVTitleIndex.shared.suggestions(query)
            XCTAssertTrue(values.isEmpty)
        }
    }

    #if DEBUG
    private actor Gate {
        private(set) var calls = 0
        var ready = false
        func release() { ready = true }
        func run() async throws -> CloudTVDetailFlight.Output {
            calls += 1
            while !ready { try await Task.sleep(nanoseconds: 1_000_000) }
            return (CmsVideo(id: "42", title: "示例"), false)
        }
    }

    func testDetailLeaderCancellationLeavesOtherPageRunning() async throws {
        let flights = CloudTVDetailFlight()
        let gate = Gate()
        let key = CloudTVDetailFlight.Key(site: site, video: CmsVideo(id: "42", title: "示例"),
                                          context: CloudTVSearchContext(), storage: nil)
        func waitFor(_ count: Int) async throws {
            for _ in 0..<500 {
                if await flights.waiterCount(key) == count { return }
                try await Task.sleep(nanoseconds: 2_000_000)
            }
            throw CancellationError()
        }
        let leader = Task { try await flights.fetch(key) { try await gate.run() } }
        defer { leader.cancel() }
        try await waitFor(1)
        let follower = Task { try await flights.fetch(key) { try await gate.run() } }
        defer { follower.cancel() }
        try await waitFor(2)
        leader.cancel()
        try await waitFor(1)
        await gate.release()
        do { _ = try await leader.value; XCTFail("Cancelled caller received a detail") }
        catch is CancellationError {}
        let result = try await follower.value
        XCTAssertEqual(result.video.id, "42")
        let calls = await gate.calls
        XCTAssertEqual(calls, 1)
        try await waitFor(0)
    }
    #endif
}
