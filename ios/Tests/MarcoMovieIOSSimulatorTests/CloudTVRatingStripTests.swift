#if os(iOS)
import XCTest
import UIKit
@testable import MarcoIOSCore
@testable import MarcoMovieIOS

final class CloudTVRatingStripTests: XCTestCase {
    @MainActor
    func testLateDeviceProfileAndPlaybackRebinding() async throws {
        let scope = CloudTVScope()
        scope.activate("fixture")
        let data = Data("""
        {"schemaVersion":1,"revision":2,"tmdb":{"mode":"enabled","apiKey":"fixture"},
         "mdblist":{"mode":"enabled","apiKey":"fixture"},
         "ratings":{"managed":true,"tmdb":true,"mdblist":true,"rotten":true,"douban":true}}
        """.utf8)
        let profile = try JSONDecoder().decode(CloudTVMetadata.self, from: data)
        let service = CloudTVRatingService(snapshot: { scope.ratingSnapshot }, load: { request in
            switch request.url?.path {
            case "/3/movie/27205":
                return Data(#"{"id":27205,"vote_average":8.372,"vote_count":42}"#.utf8)
            case "/tmdb/movie/27205":
                return Data(#"{"score":86,"ratings":[{"source":"tomatoes","value":86}]}"#.utf8)
            default:
                XCTFail("Unexpected fixture request")
                return nil
            }
        })
        var privateSpace = false
        let strip = CloudTVRatingStrip(scope: scope, service: service, privateSpaceActive: { privateSpace })
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 320, height: 480))
        window.addSubview(strip)
        strip.frame = CGRect(x: 0, y: 0, width: 300, height: 24)
        let site = CmsSite(key: "demo", name: "sample", type: 1, api: "https://cms.invalid/")
        let listing = try CmsParser.parseListing("""
        {"list":[{"vod_id":"cms-7","vod_name":"盗梦空间","vod_year":"2010","type_name":"电影","tmdb_id":27205}]}
        """)
        let video = try XCTUnwrap(listing.videos.first)
        strip.bind(video: video, site: site, excluded: false)
        XCTAssertTrue(strip.isHidden)
        let ready = expectation(description: "Settings loaded after the player was created")
        strip.onChange = { scores in
            if scores?.mdblist == 86 { ready.fulfill() }
        }
        scope.apply(profile, owner: "fixture")
        await fulfillment(of: [ready], timeout: 2)
        XCTAssertFalse(strip.isHidden)
        XCTAssertEqual(strip.currentTitle, "TMDB 8.4  ·  MDBList 86  ·  烂番茄 86%")
        strip.onChange = nil
        strip.bind(video: video, site: site, excluded: true)
        XCTAssertTrue(strip.isHidden)
        strip.bind(video: video, site: site, excluded: false)
        privateSpace = true
        NotificationCenter.default.post(name: .marcoPrivacyDidChange, object: nil)
        XCTAssertTrue(strip.isHidden)
        privateSpace = false
        let externalSite = CmsSite(key: "drive", name: "test", type: 1, api: "cloudlib://account/drive")
        strip.bind(video: video, site: externalSite, excluded: false)
        XCTAssertFalse(strip.hasManagedRatings)
        strip.bind(video: video, site: site, excluded: false)
        scope.activate("second")
        scope.apply(profile, owner: "second")
        NotificationCenter.default.post(name: .cloudTVRatingsChanged, object: nil)
        XCTAssertFalse(strip.hasManagedRatings)
        XCTAssertTrue(strip.isHidden)
        strip.removeFromSuperview()
    }
}
#endif
