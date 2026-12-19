import Foundation
import XCTest
@testable import MarcoIOSCore

final class CloudTVContractTests: XCTestCase {
    func testActualIosParserConsumesWebFixtureWithoutChangingSourceIdentity() throws {
        let root=URL(fileURLWithPath:#filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let url=root.appendingPathComponent("web/contracts/fixtures/compatible.json")
        let data=try Data(contentsOf:url)
        let raw=try XCTUnwrap(String(data:data,encoding:.utf8))
        let obj=try XCTUnwrap(try JSONSerialization.jsonObject(with:data) as? [String:Any])
        let expected=try XCTUnwrap(obj["sites"] as? [[String:Any]]).compactMap{$0["key"] as? String}
        XCTAssertFalse(expected.isEmpty)
        let a=try CmsParser.parseConfig(raw,origin:"https://catalog.example.invalid/config.json")
        let b=try CmsParser.parseConfig(raw,origin:"https://catalog.example.invalid/config.json")
        XCTAssertEqual(a.sites.map(\.key),expected);XCTAssertEqual(a.sites.map(\.key),b.sites.map(\.key))
    }
}
