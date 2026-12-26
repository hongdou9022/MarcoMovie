import XCTest
@testable import MarcoIOSCore

final class CloudTVRouteTests: XCTestCase {
    private let now = 2_000_000.0
    private func sample(_ kind: CloudTVRoutes.Outcome, age: Double = 0) -> CloudTVRoutes.Sample {
        .init(time:now - age, kind:kind, delay:330, pixels:1080, title:"movie", episode:"ep-5")
    }

    func testMeasuredDeliveryUsesPlaybackSpeedAndKeepsMissingRatesNeutral() {
        XCTAssertNil(CloudTVRoutes.delivery(bitsPerSecond:0,mediaBitrate:1000,speed:1))
        XCTAssertNil(CloudTVRoutes.delivery(bitsPerSecond:.nan,mediaBitrate:1000,speed:1))
        XCTAssertEqual(CloudTVRoutes.delivery(bitsPerSecond:1000,mediaBitrate:1000,speed:2),0.5)
        var slow = sample(.success)
        slow.delivery = 0.1
        var fast = slow
        fast.delivery = 1
        let neutral = CloudTVRoutes.score([sample(.success)],now:now)
        XCTAssertGreaterThan(CloudTVRoutes.score([fast],now:now),neutral)
        XCTAssertLessThan(CloudTVRoutes.score([slow],now:now),neutral)
    }

    func testWindowAndConfidence() {
        let many = Array(repeating:sample(.success), count:30) + Array(repeating:sample(.search), count:12)
        let kept = CloudTVRoutes.active(many,now:now)
        XCTAssertEqual(kept.count,24)
        XCTAssertEqual(kept.filter { $0.kind == .search }.count,6)
        XCTAssertTrue(CloudTVRoutes.active([sample(.failure,age:1_209_601),sample(.success,age:-1)],now:now).isEmpty)
        XCTAssertEqual(CloudTVRoutes.score([],now:now),0.5,accuracy:0.001)
        let healthy = CloudTVRoutes.score([sample(.success)],now:now)
        XCTAssertGreaterThan(healthy,0.5)
        XCTAssertLessThan(CloudTVRoutes.score([sample(.success),sample(.stall)],now:now),healthy)
        XCTAssertEqual(CloudTVRoutes.score([sample(.failure)],title:"movie",episode:"ep-5",now:now),-1)
        XCTAssertGreaterThan(CloudTVRoutes.score([sample(.failure)],title:"movie",episode:"ep-6",now:now),0)
    }

    func testSameEditionRequiresTwoActiveBindingsAndSameOwner() {
        let scope = CloudTVScope()
        scope.activate("one")
        let site = "sub::cloudtv-managed:one::ct_a"
        let other = "sub::cloudtv-managed:one::ct_b"
        let left = CloudTVEntity(kind:"source",key:"a",revision:1,deleted:false,
            value:.init(mediaId:"m",lineId:"a",vodId:"1",matchType:"verified",editionId:"main"))
        let right = CloudTVEntity(kind:"source",key:"b",revision:1,deleted:false,
            value:.init(mediaId:"m",lineId:"b",vodId:"2",matchType:"confirmed",editionId:"main"))
        scope.publish([left,right],owner:"one")
        XCTAssertTrue(scope.sameEdition(site,"1",as:other,"2"))
        XCTAssertFalse(scope.sameEdition(site,"2",as:other,"1"))
        let alternate = CloudTVEntity(kind:"source",key:"c",revision:2,deleted:false,
            value:.init(mediaId:"m",lineId:"b",vodId:"2",matchType:"confirmed",editionId:"cut"))
        for items in [[left,right,alternate],[alternate,left,right]] {
            scope.publish(items,owner:"one")
            XCTAssertFalse(scope.sameEdition(site,"1",as:other,"2"))
        }
        let disputed = CloudTVEntity(kind:"source",key:"b",revision:2,deleted:false,
            value:.init(mediaId:"m",lineId:"b",vodId:"2",matchType:"confirmed",status:"disputed",editionId:"main"))
        scope.publish([left,disputed],owner:"one")
        XCTAssertFalse(scope.sameEdition(site,"1",as:other,"2"))
        scope.activate("two")
        scope.publish([left,left],owner:"one")
        XCTAssertFalse(scope.sameEdition(site,"1",as:site,"1"))
    }
}
