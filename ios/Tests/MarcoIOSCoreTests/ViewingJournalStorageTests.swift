// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoIOSCore

final class ViewingJournalStorageTests: XCTestCase {
    func testLocalOnlyVisibilityAndErasure() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let store = IOSStorageManager(storageDirectory: dir, keychain: InMemoryKeychainStore(), defaults: defaults)
        defer {
            store.flushPendingDiskWrites()
            try? FileManager.default.removeItem(at: dir)
            defaults.removePersistentDomain(forName: suite)
        }
        let item = WatchHistoryItem(site: "emby://public", id: "secretID", title: "secretTitle", position: 2_400_000)
        let config = CmsConfig()
        let credits = ViewingCredits(workID: "opaque", genres: ["喜剧"], actors: ["甲"], directors: [])
        func record(_ item: WatchHistoryItem) {
            store.recordViewing(item, credits: credits, milliseconds: 15_000, ending: Date(timeIntervalSince1970: 1_780_000_000), config: config)
        }
        store.upsertWatchHistory(item)
        XCTAssertTrue(store.visibleViewingJournal(for: config).isEmpty)
        record(item)
        XCTAssertEqual(store.visibleViewingJournal(for: config).report(year: 2026).total, 15_000)
        store.flushPendingDiskWrites()
        let contents = try String(contentsOf: dir.appendingPathComponent("viewing-journal.json"), encoding: .utf8)
        XCTAssertFalse(contents.contains("secret"))
        XCTAssertFalse(contents.contains("emby://"))
        store.setActiveSpace(isPrivate: true)
        record(item)
        XCTAssertTrue(store.visibleViewingJournal(for: config).isEmpty)
        store.clearWatchHistory()
        store.setActiveSpace(isPrivate: false)
        XCTAssertEqual(store.visibleViewingJournal(for: config).report(year: 2026).total, 15_000)
        store.removeWatchHistory(site: item.site, id: item.id)
        record(item)
        store.upsertWatchHistory(item)
        XCTAssertTrue(store.visibleViewingJournal(for: config).isEmpty)
        record(item)
        store.clearWatchHistory()
        store.upsertWatchHistory(item)
        let orphan = WatchHistoryItem(site: "unknown", id: item.id, title: item.title)
        store.upsertWatchHistory(orphan)
        record(orphan)
        XCTAssertTrue(store.visibleViewingJournal(for: config).isEmpty)
    }
}
