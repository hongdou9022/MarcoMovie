import Foundation
import XCTest
@testable import MarcoIOSCore

final class LiveDirectoryRecoveryTests: XCTestCase {
    private let list = "#EXTM3U\n#EXTINF:-1,频道\nhttps://stream.invalid/one.m3u8"

    func testRejectsPartialResponsesAndBrokenDocuments() throws {
        let url = try XCTUnwrap(URL(string:"https://fixture.invalid/list"))
        func check(_ status: Int, _ headers: [String:String]) throws -> Bool {
            let http = try XCTUnwrap(HTTPURLResponse(url:url,statusCode:status,httpVersion:"HTTP/1.1",headerFields:headers))
            return LiveIntegrity.complete(http,bytes:5)
        }
        XCTAssertTrue(try check(200, ["Content-Length":"5"]))
        XCTAssertFalse(try check(206, [:]))
        XCTAssertFalse(try check(200, ["Content-Range":"bytes 0-4/10"]))
        XCTAssertFalse(try check(200, ["Content-Length":"12"]))
        XCTAssertTrue(try check(200, ["Content-Encoding":"gzip","Content-Length":"12"]))
        XCTAssertThrowsError(try LiveCatalogParser.parsePlaylistWithMetadata(list + "\n#EXTINF:-1,末尾\n#EXTVLCOPT:http-user-agent=x"))
        XCTAssertThrowsError(try LiveCatalogParser.parsePlaylistWithMetadata(#"{"name":"x"}{"name":"y""#))
        XCTAssertEqual(try LiveCatalogParser.parsePlaylistWithMetadata(list).groups.first?.channels.count,1)
    }

    func testRecoveryRequiresOriginalConfigurationAndDoesNotRenewAge() async throws {
        let cache = LiveDirectoryRecovery(folder:nil)
        let parsed = try LiveCatalogParser.parsePlaylistWithMetadata(list)
        let now = Date()
        var source = LiveSource(name:"示例",url:"https://fixture.invalid",subscriptionId:"test")
        await cache.save(parsed,for:source,now:now)
        let hit = await cache.fallback(for:source,now:now.addingTimeInterval(1799))
        XCTAssertEqual(hit,parsed)
        let expired = await cache.fallback(for:source,now:now.addingTimeInterval(1801))
        XCTAssertNil(expired)
        source.headers = ["User-Agent":"other"]
        let changed = await cache.fallback(for:source,now:now)
        XCTAssertNil(changed)
        source.isPrivate = true
        await cache.save(parsed,for:source,now:now)
        let hidden = await cache.fallback(for:source,now:now)
        XCTAssertNil(hidden)
    }
}
