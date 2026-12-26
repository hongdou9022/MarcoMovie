import XCTest
@testable import MarcoIOSCore

final class CloudTVLibraryTests: XCTestCase {
    private let site = "sub::cloudtv-managed:a::ct_one"
    private func play(_ episode: String = "第02集", _ position: Int = 18000) throws -> CloudTVEdit {
        let item = WatchHistoryItem(site:site, id:"42", title:"示例", episode:episode,
                                    position:position, duration:100000)
        return try XCTUnwrap(CloudTVEdit.make(.play, site:site, vod:"42", title:item.title, owner:"a", item:item))
    }

    func testCoordinatesNeverBorrowAnIndex() {
        let episodes = ["第3集","第1集","第2集"].map { CmsEpisode(name:$0, url:"") }
        XCTAssertEqual(CloudTVEpisode.index("EP02", in: episodes), 2)
        XCTAssertNil(CloudTVEpisode.index("S02E02", in: episodes))
        XCTAssertNil(CloudTVEpisode.index("第2集", in: episodes + [episodes[2]]))
        XCTAssertNil(CloudTVEpisode.key("预告片"))
        XCTAssertNil(CloudTVEdit.make(.add, site:site, vod:"42", title:"片", owner:"b"))
        XCTAssertNil(CloudTVEdit.make(.add, site:site, vod:"https://private.example", title:"片", owner:"a"))
        XCTAssertThrowsError(try play("正片",0))
    }

    func testFrozenEnvelopeSurvivesRestartAndCoalescing() throws {
        var book = CloudTVLedger()
        book.cursor = 3
        book.enqueue(try play())
        book.enqueue(try play("EP02",20000))
        XCTAssertEqual(book.queue.count, 1)
        let batch = try XCTUnwrap(book.batch(for: book.queue[0], seq: 8))
        book.frozen = batch
        book.enqueue(try play("EP02",25000))
        book.enqueue(try play("EP03",5000))
        let restored = try JSONDecoder().decode(CloudTVLedger.self, from: JSONEncoder().encode(book))
        XCTAssertEqual(restored.queue.count, 3)
        XCTAssertEqual(restored.frozen?.data, batch.data)
        let raw = try XCTUnwrap(JSONSerialization.jsonObject(with:batch.data) as? [String:Any])
        let ops = try XCTUnwrap(raw["operations"] as? [[String:Any]])
        XCTAssertEqual(ops.compactMap { $0["type"] as? String },
                       ["media.upsert","source.bind","history.update","progress.update"])
        XCTAssertEqual(ops[1]["lineId"] as? String, "one")
        XCTAssertEqual(ops[3]["positionMs"] as? Int, 20000)
        XCTAssertEqual(ops[3]["episodeId"] as? String, "ep-2")
        XCTAssertFalse(String(decoding:batch.data, as:UTF8.self).contains("cloudtv-managed"))
    }

    func testNewerCheckpointRequiresChoiceThenTakeoverAtRemotePosition() throws {
        var book = CloudTVLedger()
        book.cursor = 5
        book.enqueue(try play())
        let media = UUID().uuidString.lowercased()
        let source = CloudTVEntity(kind:"source",key:"s",revision:2,deleted:false,
            value:.init(mediaId:media,lineId:"one",vodId:"42",editionId:"main"))
        let point = CloudTVEntity(kind:"progress",key:"p",revision:6,deleted:false,
            value:.init(mediaId:media,editionId:"main",episodeId:"ep-2",positionMs:13000,durationMs:100000,
                        playSessionId:UUID().uuidString.lowercased(),sessionSeq:4))
        book.entities = [source.identity:source,point.identity:point]
        book.cursor = 6
        XCTAssertThrowsError(try book.batch(for:book.queue[0], seq:1))
        book.queue[0].observed = 6
        let batch = try XCTUnwrap(book.batch(for:book.queue[0], seq:1))
        XCTAssertTrue(batch.takeover)
        let raw = try XCTUnwrap(JSONSerialization.jsonObject(with:batch.data) as? [String:Any])
        let ops = try XCTUnwrap(raw["operations"] as? [[String:Any]])
        XCTAssertEqual(ops.count,1)
        XCTAssertEqual(ops[0]["positionMs"] as? Int,13000)
        XCTAssertEqual(ops[0]["sessionSeq"] as? Int,1)
        XCTAssertEqual(ops[0]["intent"] as? String,"takeover")
    }

    func testScheduleHintsArePublicIdentifiersOnly() {
        let hint = CloudTVSeries(title:"剧",siteKey:site,video:"vod_42",owner:"a",year:"2025")
        XCTAssertEqual(hint.site,"ct_one")
        XCTAssertEqual(hint.vod,"vod_42")
        XCTAssertEqual(hint.year,"2025")
        let foreign = CloudTVSeries(title:"剧",siteKey:site,video:"vod_42",owner:"b")
        XCTAssertNil(foreign.site)
        XCTAssertNil(foreign.vod)
        let unsafe = CloudTVSeries(title:"剧",siteKey:site,video:"https://private.invalid",owner:"a")
        XCTAssertNil(unsafe.site)
        XCTAssertNil(unsafe.vod)
    }

    func testScheduleMergeOnlyReplaysDirtyTitles() throws {
        var schedule = CloudTVSchedule()
        try schedule.change(.init(title:"甲",days:65),remove:false)
        try schedule.change(.init(title:"乙",days:0),remove:true)
        try schedule.merge([.init(title:"甲",days:8),.init(title:"乙",days:1),.init(title:"丙",days:4)], revision:4)
        XCTAssertEqual(schedule.items.map(\.title),["丙","甲"])
        XCTAssertEqual(schedule.items.map(\.days),[4,65])
        XCTAssertThrowsError(try schedule.change(.init(title:"错误",days:128),remove:false))
        XCTAssertThrowsError(try schedule.change(.init(title:"http://example.invalid",days:1),remove:false))
    }
}
