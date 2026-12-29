#if os(iOS)
import XCTest
import UIKit
@testable import MarcoIOSCore
@testable import MarcoMovieIOS

final class CT51InterfaceTests: XCTestCase {
    func testPlaybackMetricsYieldToTimeAndProgressOnNarrowScreens() {
        XCTAssertEqual(PlaybackMetrics.text(bytes: 1024, battery: "86%", width: 320), "")
        XCTAssertEqual(PlaybackMetrics.text(bytes: 1024, battery: "86%", width: 390), "86%")
        XCTAssertEqual(PlaybackMetrics.text(bytes: .nan, battery: "86%", width: 700), "86%")
        XCTAssertTrue(PlaybackMetrics.text(bytes: 2000000, battery: "86%", width: 740).contains("/s"))
    }

    @MainActor
    func testPreviewRowsRespectSharedGridAndSubtitleCeiling() {
        let view = DanmakuMetalLayerView(frame: CGRect(x: 0, y: 0, width: 440, height: 180))
        let subtitle = UIView(frame: CGRect(x: 0, y: 70, width: 440, height: 100))
        view.addSubview(subtitle)
        view.subtitleObstacle = subtitle
        view.applySettings(DanmuSettings(enabled: true, displayArea: 1, fontSize: 20))
        view.sendLocalPreviewDanmaku("置顶", mode: .top)
        view.sendLocalPreviewDanmaku("置底", mode: .bottom)
        view.sendLocalPreviewDanmaku("滚动", mode: .scroll)
        let drawn = (view.layer.sublayers ?? []).compactMap { $0 as? CATextLayer }.filter { !$0.isHidden }
        XCTAssertEqual(drawn.count, 1)
        XCTAssertLessThanOrEqual(drawn.first?.frame.maxY ?? .infinity, subtitle.frame.minY)
        view.clear()
        view.frame.size.height = 55
        view.layoutIfNeeded()
        view.sendLocalPreviewDanmaku("短窗", mode: .bottom)
        XCTAssertTrue((view.layer.sublayers ?? []).compactMap { $0 as? CATextLayer }.allSatisfy(\.isHidden))
    }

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
    func testDanmuPickerShowsTheChosenEpisodeInCompactAndRegularWidths() {
        let items = [DanmuMatchCandidate(sourceOrigin:"https://fixture.invalid",animeId:"show",
                                         animeTitle:"示例",episodeId:"2",episodeTitle:"第 2 集")]
        let picker = CloudTVDanmuPicker(items) { _ in XCTFail("Layout must not change the track") }
        picker.loadViewIfNeeded()
        let path = IndexPath(row:0, section:0)
        for width: CGFloat in [320,507,844,1024] {
            picker.view.frame = CGRect(x:0,y:0,width:width,height:420)
            picker.view.layoutIfNeeded()
            let cell = picker.tableView(picker.tableView,cellForRowAt:path)
            XCTAssertEqual(cell.textLabel?.text,"第 2 集")
            XCTAssertEqual(cell.textLabel?.numberOfLines,0)
            XCTAssertTrue(cell.detailTextLabel?.text?.contains("fixture.invalid") == true)
        }
        let search = picker.navigationItem.searchController!
        search.searchBar.text = "未命中"
        picker.updateSearchResults(for:search)
        XCTAssertEqual(picker.tableView(picker.tableView,numberOfRowsInSection:0),0)
    }

    @MainActor
    func testDanmuPickerAppendsWithoutLosingFilterOrScrollAndStopsOnClose() {
        func item(_ n: Int) -> DanmuMatchCandidate {
            DanmuMatchCandidate(sourceOrigin:"builtin:imgo",animeId:"fixture",animeTitle:"后会友期",
                                episodeId:"https://fixture.invalid/\(n)",episodeTitle:n == 0 ? "" : "第\(n)期")
        }
        let picker = CloudTVDanmuPicker((0...120).map(item)) { _ in XCTFail("Appending must not select") }
        picker.loadViewIfNeeded()
        picker.view.frame = CGRect(x:0, y:0, width:320, height:400)
        picker.view.layoutIfNeeded()
        let first = picker.tableView(picker.tableView,cellForRowAt:IndexPath(row:0,section:0))
        XCTAssertEqual(first.textLabel?.text,"未标集号")
        XCTAssertFalse(first.detailTextLabel?.text?.contains("fixture.invalid") ?? true)
        let search = picker.navigationItem.searchController!
        search.searchBar.text = "第"
        picker.updateSearchResults(for:search)
        picker.tableView.layoutIfNeeded()
        picker.tableView.contentOffset.y = 320
        let position = picker.tableView.contentOffset
        picker.append([item(121), item(0)])
        XCTAssertEqual(picker.tableView.numberOfRows(inSection:0),121)
        XCTAssertEqual(picker.tableView.contentOffset,position)
        XCTAssertEqual(search.searchBar.text,"第")
        picker.close()
        picker.append([item(122)])
        XCTAssertEqual(picker.tableView.numberOfRows(inSection:0),121)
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

    @MainActor
    func testChangedAuthorizationClosesTheDirectoryBeforeTheFirstRequest() throws {
        let access = CloudTVDriveAccess.local(.quark, isPrivate: false)
        let page = NetdiskAndMediaBrowserViewController(
            mode: .personalNetdisk(provider: .quark, folderId: "fixture", title: "夹具目录"),
            access: access)
        CloudTVScope.shared.localDrivesChanged()
        page.loadViewIfNeeded()
        func collection(_ view: UIView) -> UICollectionView? {
            if let found = view as? UICollectionView { return found }
            for child in view.subviews {
                if let found = collection(child) { return found }
            }
            return nil
        }
        let list = try XCTUnwrap(collection(page.view))
        XCTAssertEqual(page.collectionView(list, numberOfItemsInSection: 0), 0)
        XCTAssertEqual((list.backgroundView as? UILabel)?.text, "网盘授权已变更，请返回重新打开目录")
        XCTAssertFalse((page.navigationItem.rightBarButtonItems ?? []).contains {
            $0.accessibilityIdentifier == "marco.media_browser.mount_folder_button"
        })
    }
}
#endif
