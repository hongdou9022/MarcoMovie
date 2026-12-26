import XCTest
@testable import MarcoIOSCore

final class CloudTVLiveTests: XCTestCase {
    func testAggregateKeepsOwnerOrderAndOnlySixDistinctPublicEntries() throws {
        var sources = (0..<8).map {
            LiveSource(name: "源\($0)", url: "https://example.invalid/\($0)", subscriptionId: CloudTVScope.prefix + "a",
                       epg: "guide\($0)")
        }
        var other = sources[1]
        other.subscriptionId = CloudTVScope.prefix + "b"
        var hidden = sources[2]
        hidden.isPrivate = true
        let set = try XCTUnwrap(CloudTVLiveSet([other, hidden, sources[0]] + sources, owner: "a"))
        XCTAssertEqual(set.members, Array(sources.prefix(6)))
        XCTAssertNil(CloudTVLiveSet([other, hidden, sources[0]], owner: "a"))
        let first = ParsedLivePlaylist(groups: [LiveGroup(name: "新闻", channels: [
            LiveChannel(name: "新闻台", group: "新闻", urls: ["one"])
        ])], epgUrls: ["guide0", "shared"])
        let output = set.combine([1: first, 0: first])
        XCTAssertEqual(output.epgUrls, ["guide0", "shared", "guide1"])
        sources[0].headers = ["User-Agent":"fixture"]
        XCTAssertNotEqual(CloudTVLiveSet(sources, owner: "a")?.directory, set.directory)
    }

    func testSuccessfulLineMatchesAfterReorderingButNeverCrossesASource() throws {
        var source = LiveSource(name: "源", url: "https://fixture.invalid/list", subscriptionId: CloudTVScope.prefix + "a")
        var channel = LiveChannel(name: "台", group: "新闻", urls: ["line1", "line2"])
        let mark = try XCTUnwrap(CloudTVLiveBookmark(source: source, channel: channel, index: 1))
        channel.urls.reverse()
        XCTAssertEqual(mark.line(in: channel), 0)
        XCTAssertEqual(mark.resolve(in: [LiveGroup(name: "新闻", channels: [channel])]), channel)
        XCTAssertNil(mark.resolve(in: [LiveGroup(name: "新闻", channels: [channel, channel])]))
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(mark), as: UTF8.self).contains("line2"))
        source.subscriptionId = CloudTVScope.prefix + "b"
        XCTAssertFalse(mark.matches(source))
        source.isPrivate = true
        XCTAssertNil(CloudTVLiveBookmark(source: source, channel: channel, index: 0))
    }
}
