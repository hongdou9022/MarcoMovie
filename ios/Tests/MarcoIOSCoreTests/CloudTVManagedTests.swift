import Foundation
import XCTest
@testable import MarcoIOSCore

final class CloudTVManagedTests: XCTestCase {
    func testLiveOnlyAndCatalogCollision() throws {
        let live = #"{"sites":[],"lives":[{"key":"ct_live","name":"测试","url":"https://live.example/list"}]}"#
        XCTAssertEqual(try CloudTVCatalog(data: Data(live.utf8)).lives, 1)
        for bad in [live.replacingOccurrences(of: "/list", with: "/list?secret=x"),
                    live.replacingOccurrences(of: "[]", with: #"[{"key":"ct_live"}]"#),
                    live.replacingOccurrences(of: "ct_live", with: "ct_")] {
            XCTAssertThrowsError(try CloudTVCatalog(data: Data(bad.utf8)))
        }
    }

    func testAlternatesRequirePriorMatchingParameters() throws {
        let old = #"{"sites":[{"key":"ct_a","api":"one"}]}"#
        let new = #"{"sites":[{"key":"ct_b","api":"one","ctAlternates":["ct_a"]}]}"#
        let first = try CloudTVCatalog(data: Data(old.utf8))
        XCTAssertTrue(try CloudTVCatalog(data: Data(new.utf8)).aliases.isEmpty)
        XCTAssertEqual(try CloudTVCatalog(data: Data(new.utf8), previous: first.seen).aliases["ct_a"], "ct_b")
        let reused = try CloudTVCatalog(data: Data(old.replacingOccurrences(of: "one", with: "two").utf8), previous: first.seen)
        XCTAssertTrue(try CloudTVCatalog(data: Data(new.utf8), previous: reused.seen).aliases.isEmpty)
    }

    func testPrivateOverlayFollowsMemberAndProvider() {
        let scope = CloudTVScope()
        scope.activate("a")
        scope.apply(drives: ["189":"fixture", "uc_tv":"separate"], owner: "a")
        XCTAssertEqual(scope.credential("tianyi", subscription: "cloudtv-managed:a"), "fixture")
        XCTAssertNil(scope.credential("uc", subscription: "cloudtv-managed:a"))
        XCTAssertNil(scope.credential("tianyi", subscription: "manual"))
        scope.activate("b")
        scope.apply(drives: ["189":"late"], owner: "a")
        XCTAssertNil(scope.credential("tianyi", subscription: "cloudtv-managed:b"))
        XCTAssertFalse(scope.acceptsSite("sub::cloudtv-managed:a::ct_one"))
    }

    func testTVApprovalBoundToSite() throws {
        let origin = "https://member.example"
        let ticket = String(repeating: "a", count: 64)
        let code = "cloudtv://login?server=https%3A%2F%2Fmember.example&ticket=" + ticket
        XCTAssertEqual(try CloudTVAccount.televisionTicket(code, origin: origin), ticket)
        XCTAssertThrowsError(try CloudTVAccount.televisionTicket(code, origin: "https://other.example"))
        XCTAssertThrowsError(try CloudTVAccount.televisionTicket(code + "&ticket=" + ticket, origin: origin))
    }
}
