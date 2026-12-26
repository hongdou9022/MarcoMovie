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
