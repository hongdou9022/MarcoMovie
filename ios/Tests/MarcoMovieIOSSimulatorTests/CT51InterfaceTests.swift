#if os(iOS)
import XCTest
import UIKit
@testable import MarcoIOSCore
@testable import MarcoMovieIOS

final class CT51InterfaceTests: XCTestCase {
    func testCategoryAdvancesPastEmptyAndDuplicatePagesButStopsAfterFour() {
        var state = CatalogPageProgress()
        state.accept(requested:1,reported:1,total:8,added:20)
        for page in 2...5 {
            state.accept(requested:page,reported:1,total:1,added:0)
            XCTAssertEqual(state.page,page)
            XCTAssertEqual(state.upper,8)
            XCTAssertEqual(state.canAutoLoad,page < 5)
        }
        XCTAssertTrue(state.hasNext)
        state.accept(requested:6,reported:6,total:0,added:1)
        XCTAssertTrue(state.canAutoLoad)
        state.failed = true
        XCTAssertFalse(state.canAutoLoad)
        XCTAssertTrue(state.hasNext)
        state.accept(requested:8,reported:8,total:8,added:0)
        XCTAssertFalse(state.hasNext)
    }

    @MainActor
    func testContinuationAndDanmuFitPhoneLandscapeAndSplitWidths() {
        let frame = CGRect(x:0,y:0,width:320,height:56)
        let footer = CatalogContinueFooter(frame:frame)
        let track = DanmakuMetalLayerView(frame:frame)
        let comment = DanmuComment(id:"one",timeMs:10,text:"模拟弹幕")
        var count = 0
        footer.onTap = { count += 1 }
        for size in [CGSize(width:320,height:180),CGSize(width:844,height:390),
                     CGSize(width:507,height:740),CGSize(width:1024,height:768)] {
            footer.frame.size.width = size.width
            footer.layoutIfNeeded()
            XCTAssertGreaterThanOrEqual(footer.button.bounds.height,48)
            XCTAssertTrue(footer.bounds.contains(footer.button.frame))
            footer.button.sendActions(for:.touchUpInside)
            track.frame.size = size
            track.load(comments:[comment,comment])
            track.updatePlaybackTime(ms:10,isPlaying:false)
            track.layoutIfNeeded()
            XCTAssertEqual(track.loadedCommentCount,1)
        }
        XCTAssertEqual(count,4)
    }

    @MainActor
    func testWeekSelectionIsReversibleAndIndependentOfLogin() {
        let initial = CloudTVSeries(title:"本机夹具",days:1)
        let page = CloudTVDayPicker(initial,labels:["一","二","三","四","五","六","日"]) { _,_ in
            XCTFail("Selecting a weekday must not implicitly save or remove the schedule")
        }
        page.loadViewIfNeeded()
        let day = IndexPath(row:6,section:0)
        page.tableView(page.tableView,didSelectRowAt:day)
        XCTAssertEqual(page.tableView(page.tableView,cellForRowAt:day).accessoryType,.checkmark)
        page.tableView(page.tableView,didSelectRowAt:day)
        XCTAssertEqual(page.tableView(page.tableView,cellForRowAt:day).accessoryType,.none)
    }
}
#endif
