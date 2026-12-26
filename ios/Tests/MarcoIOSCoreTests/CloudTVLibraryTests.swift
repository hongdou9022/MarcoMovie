import XCTest
@testable import MarcoIOSCore

final class CloudTVLibraryTests: XCTestCase {
    private let site = "sub::cloudtv-managed:a::ct_one"
    private func play(_ episode: String = "第02集", _ position: Int = 18000) throws -> CloudTVEdit {
        let item = WatchHistoryItem(site:site, id:"42", title:"示例", episode:episode,
                                    position:position, duration:100000)
        return try XCTUnwrap(CloudTVEdit.make(.play, site:site, vod:"42", title:item.title, owner:"a", item:item))
    }

    func testDatesSpecialsAndExplicitSourceCoordinates() throws {
        XCTAssertNil(CloudTVEpisode.key("20250229"))
        XCTAssertEqual(CloudTVEpisode.key("2024-02-29-a"),"d20240229-a")
        XCTAssertEqual(CloudTVEpisode.key("SP01"),"sp01")
        let rule = CloudTVMapping(formatVersion:1,mode:"explicit",segments:[],exceptions:[
            .init(from:"1",to:"sp01"), .init(from:"20240229-a",to:"leap")
        ])
        XCTAssertEqual(rule.local("leap"),"d20240229-a")
        XCTAssertEqual(rule.local("sp01"),"ep-1")
        XCTAssertNil(rule.canonical("ep-2"))
    }

    func testManagementPinsRevisionAndNeverGuessesOnAStaleSplit() throws {
        let media = UUID().uuidString.lowercased(), other = UUID().uuidString.lowercased()
        let source = UUID().uuidString.lowercased()
        var book = CloudTVLedger()
        book.cursor = 9
        book.schema = 2
        for id in [media, other] {
            book.entities["media:"+id] = CloudTVEntity(kind:"media",key:id,revision:3,deleted:false,
                                                       value:.init(mediaId:id,title:"示例"))
        }
        book.entities["source:"+source] = CloudTVEntity(kind:"source",key:source,revision:7,deleted:false,
            value:.init(mediaId:media,lineId:"one",vodId:"42",sourceId:source,editionId:"cut"))
        let edit = try book.managementEdit(.split(source,target:other,first:1,boundary:10,last:20),version:9)
        let batch = try XCTUnwrap(book.batch(for:edit,seq:1))
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with:batch.data) as? [String:Any])
        let op = try XCTUnwrap((payload["operations"] as? [[String:Any]])?.first)
        XCTAssertEqual(op["type"] as? String,"source.split")
        XCTAssertEqual(op["baseRevision"] as? Int,7)
        XCTAssertEqual((op["parts"] as? [[String:Any]])?.count,2)
        XCTAssertThrowsError(try book.managementEdit(.merge(media,target:other),version:9))
        XCTAssertThrowsError(try book.managementEdit(.split(source,target:other,first:1,boundary:10,last:9),version:9))
        book.cursor = 10
        XCTAssertThrowsError(try book.batch(for:edit,seq:1))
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

    func testUnrelatedDeltaDoesNotRaiseObservedWatermark() throws {
        var book = CloudTVLedger()
        book.cursor = 1
        book.enqueue(try play())
        book.cursor = 5
        let batch = try XCTUnwrap(book.batch(for:book.queue[0],seq:2))
        let raw = try XCTUnwrap(JSONSerialization.jsonObject(with:batch.data) as? [String:Any])
        let ops = try XCTUnwrap(raw["operations"] as? [[String:Any]])
        XCTAssertEqual(raw["cursor"] as? Int,5)
        XCTAssertEqual(ops.last?["observedRevision"] as? Int,1)
    }

    func testUpgradeProtectsOldFlightAndUsesV2SourceCoordinates() throws {
        var book = CloudTVLedger()
        book.cursor = 3
        book.enqueue(try play())
        let old = try XCTUnwrap(book.batch(for:book.queue[0],seq:1))
        book.frozen = old
        book.upgrade()
        XCTAssertNil(book.frozen)
        XCTAssertNil(book.cursor)
        XCTAssertEqual(book.archivedV1?.data,old.data)
        XCTAssertNotNil(book.queue[0].conflict)
        book.cursor = 4
        book.queue[0].conflict = nil
        book.queue[0].observed = 4
        let next = try XCTUnwrap(book.batch(for:book.queue[0],seq:2))
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with:next.data) as? [String:Any])
        let ops = try XCTUnwrap(body["operations"] as? [[String:Any]])
        XCTAssertEqual(body["schemaVersion"] as? Int,2)
        XCTAssertEqual(ops[1]["evidence"] as? [String],["verified_catalog"])
        XCTAssertEqual(ops[2]["sourceOpIndex"] as? Int,1)
        XCTAssertEqual(ops[3]["sourceOpIndex"] as? Int,1)
        let sid = UUID().uuidString.lowercased()
        let mapping = CloudTVMapping(formatVersion:1,mode:"linear",
            segments:[.init(from:2,to:9,season:3,first:1)],exceptions:[.init(from:"1",to:"pilot")])
        let value = CloudTVEntity.Value(mediaId:UUID().uuidString.lowercased(),lineId:"one",vodId:"42",
            matchType:"verified",status:"active",sourceId:sid,mapping:mapping,editionId:"main")
        XCTAssertEqual(value.local("s3-e8"),"ep-9")
        XCTAssertEqual(value.canonical("ep-1"),"pilot")
        XCTAssertEqual(value.local("pilot"),"ep-1")
        XCTAssertNil(value.canonical("ep-10"))
        let row = CloudTVEntity(kind:"source",key:sid,revision:4,deleted:false,value:value)
        book.entities[row.identity] = row
        let mapped = try XCTUnwrap(book.batch(for:book.queue[0],seq:2))
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with:mapped.data) as? [String:Any])
        let events = try XCTUnwrap(payload["operations"] as? [[String:Any]])
        XCTAssertEqual(events.count,2)
        XCTAssertEqual(events.last?["episodeId"] as? String,"s3-e1")
        XCTAssertEqual(events.last?["sourceId"] as? String,sid)
        XCTAssertEqual(events.last?["sourceRevision"] as? Int,4)
        book.queue[0].observed = 3
        XCTAssertThrowsError(try book.batch(for:book.queue[0],seq:2))
    }

    func testPinSurvivesLocalRoundTripWithoutEnteringPortableFavorites() throws {
        var item = FavoriteItem(site:site,id:"42",title:"示例",updated:1234)
        item.cloudTVPin = 3
        let stored = try JSONDecoder().decode(FavoriteItem.self,from:JSONEncoder().encode(item))
        XCTAssertEqual(stored.cloudTVPin,3)
        XCTAssertEqual(stored.updated,1234)
        XCTAssertNil(stored.toDictionary()["cloudTVPin"])
        item.site = "manual"
        let local = try JSONDecoder().decode(FavoriteItem.self,from:JSONEncoder().encode(item))
        XCTAssertNil(local.cloudTVPin)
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

    func testSeriesObservationsStayLocalAndRejectStaleChecks() throws {
        var schedule = try JSONDecoder().decode(CloudTVSchedule.self, from: Data(#"{"items":[],"revision":0,"dirty":[]}"#.utf8))
        let item = CloudTVSeries(title:"示例", siteKey:site, video:"42", owner:"a", year:"2025")
        try schedule.change(item, remove:false)
        var video = CmsVideo(id:"42", title:"示例", year:"2025")
        let episode = CmsEpisode(name:"第1集", url:"")
        video.lines = [CmsLine(name:"a", episodes:[episode]), CmsLine(name:"b", episodes:[episode])]
        let now = Date()
        XCTAssertEqual(schedule.observe(item, video: video, opened:false, now:now), 0)
        XCTAssertEqual(schedule.observations?[item.title]?.count, 1)
        video.lines[1].episodes.append(CmsEpisode(name:"第2集", url:""))
        XCTAssertEqual(schedule.observe(item, video: video, opened:false, now:now), 1)
        XCTAssertEqual(schedule.observe(item, video: video, opened:false, now:now), 0)
        XCTAssertEqual(schedule.observations?[item.title]?.unread, 1)
        XCTAssertNil(schedule.observe(item, video: video, opened:true, now:now.addingTimeInterval(-10)))
        XCTAssertEqual(schedule.observe(item, video: video, opened:true, now:now), 0)
        XCTAssertEqual(schedule.observations?[item.title]?.unread, 0)
        video.year = "2024"
        XCTAssertNil(schedule.observe(item, video: video, opened:true, now:now))
        try schedule.change(item, remove:true)
        XCTAssertTrue(schedule.observations?.isEmpty == true)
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
