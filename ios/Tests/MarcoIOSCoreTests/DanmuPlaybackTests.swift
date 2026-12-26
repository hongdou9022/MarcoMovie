import XCTest
@testable import MarcoIOSCore

final class DanmuPlaybackTests: XCTestCase {
    func testYearSeasonAndOrdinalAreIndependentOfResponseOrder() {
        XCTAssertEqual(DanmuIdentity.year("　２０２５-02-04",fallback:"2024"),"2025")
        XCTAssertEqual(DanmuIdentity.year("未知",fallback:"２０２４年"),"2024")
        func score(_ name: String, _ year: String, _ episode: String, _ number: String = "") -> Double {
            DanmuIdentity.score(title:"例剧 第二季",year:"2025",episode:"第4集",
                candidate:name,release:year,label:episode,declared:number)
        }
        XCTAssertEqual(score("例剧第二季 (2025)","","第０４集 片名"),1)
        XCTAssertEqual(score("例剧第二季","2024","第4集"),0)
        XCTAssertEqual(score("例剧第一季","2025","第4集"),0)
        XCTAssertEqual(score("例剧第二季","2025","第5集","4"),0)
        XCTAssertEqual(score("例剧第二季","2025","预告","4"),0)
        XCTAssertEqual(score("例剧第二季","2025","第4集 番外"),0)
        XCTAssertEqual(score("例剧第二季","2025","第4集","3"),0)
        XCTAssertEqual(score("例剧第二季","2025","","4"),1)
    }

    func testDenseWindowsCoverTailAndSeekAfterOffset() throws {
        let items = (0...19_000).map { DanmuComment(id:"\($0)",timeMs:$0,text:"开场") }
        let last = DanmuComment(id:"tail",timeMs:59000,text:"片尾")
        let middle = DanmuComment(id:"middle",timeMs:29900,text:"跨窗")
        let input = [last,middle] + Array(items.reversed()) + [last]
        let sampled = DanmuSegmentCache.normalized(input)
        XCTAssertEqual(sampled.count,18_000)
        XCTAssertEqual(sampled.first?.timeMs,0)
        XCTAssertEqual(sampled.last?.timeMs,59000)
        XCTAssertTrue(sampled.contains(middle))
        let cache = DanmuSegmentCache()
        cache.bindPreloadedItems(input,sessionId:"fixture")
        XCTAssertTrue(cache.comments(atMs:30001).contains(middle))
        XCTAssertTrue(cache.comments(atMs:60000).contains(last))
        var settings = DanmuSettings()
        settings.timeOffsetMs = 2000
        XCTAssertEqual(DanmuTrack.window(29000,settings),1)
        settings.timeOffsetMs = -2000
        XCTAssertEqual(DanmuTrack.window(100,settings),0)
        XCTAssertEqual(DanmuTrack.window(31000,settings),0)
    }

    func testParserSamplesAfterSortingBothDirections() throws {
        for times in [Array(0...109),Array((0...109).reversed())] {
            let body = times.map { "<d p=\"\($0),1,25,16777215\">文字\($0)</d>" }.joined()
            let result = try DanmuService.parseCommentsPayload(Data(("<i>" + body + "</i>").utf8),maxItems:9)
            XCTAssertEqual(result.count,9)
            XCTAssertEqual(result.first?.timeMs,0)
            XCTAssertEqual(result.last?.timeMs,109000)
        }
    }

    func testUnsortedAndUnequalSegmentsUseDeclaredCoverage() {
        let manifest: [[String:Any]] = [
            ["startMs":360_000,"endMs":420_000], ["startMs":0,"durationMs":360_000],
            ["startMs":420_000,"endMs":430_000], ["startMs":-1]
        ]
        let seconds: [[String:Any]] = [["segment_start":0.0,"segment_end":60.125],
                                       ["segment_start":60.125,"segment_end":120.0]]
        XCTAssertEqual(DanmuSegmentPlan.select(seconds,window:2).map(\.start),[0,60_125])
        XCTAssertEqual(DanmuSegmentPlan.select(seconds,window:0).first?.windows,Set([0,1]))
        let earlier = DanmuSegmentPlan.select(manifest,window:7)
        XCTAssertEqual(earlier.map(\.index),[1,0])
        XCTAssertEqual(earlier.first?.windows,Set(0..<12))
        XCTAssertEqual(DanmuSegmentPlan.select(manifest,window:12).map(\.index),[0,2,1])
        XCTAssertTrue(DanmuSegmentPlan.select(manifest,window:16).isEmpty)
        XCTAssertTrue(DanmuSegmentPlan.select(manifest,window:Int.max).isEmpty)
    }

    func testVendorPayloadUsesMillisecondsAndOptionalStyles() throws {
        let rows = Data(##"{"barrage_list":[{"time_offset":4321,"content":"甲","content_style":{"position":2,"gradient_colors":["#FF123456"]}},{"time_offset":"5010","content":"乙","content_style":"bad"}]}"##.utf8)
        let parsed = try DanmuService.parseCommentsPayload(rows)
        XCTAssertEqual(parsed.map(\.timeMs), [4321,5010])
        XCTAssertEqual(parsed.first?.mode,.bottom)
        XCTAssertEqual(parsed.first?.colorRgb,0x123456)
        let nested = Data(#"{"data":{"elems":[{"progress":7777,"content":"丙"}]}}"#.utf8)
        XCTAssertEqual(try DanmuService.parseCommentsPayload(nested).first?.timeMs,7777)
    }

    func testMemoryHitRequiresSameAccountOriginAndWindow() async {
        let cache = DanmuHotTracks()
        let row = DanmuComment(id:"a",timeMs:32000,text:"示例")
        let first = DanmuHotTracks.Key(subscription:"one",origin:"https://fixture.invalid",episode:"1",settings:.init())
        let second = DanmuHotTracks.Key(subscription:"two",origin:first.origin,episode:"1",settings:first.settings)
        await cache.save(DanmuTrack(comments:[row],window:1),key:first)
        let hit = await cache.find(first,window:1)
        let miss = await cache.find(first,window:2)
        let other = await cache.find(second,window:1)
        XCTAssertEqual(hit?.comments,[row])
        XCTAssertNil(miss)
        XCTAssertNil(other)
    }
}
