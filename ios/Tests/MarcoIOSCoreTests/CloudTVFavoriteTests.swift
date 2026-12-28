// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class CloudTVFavoriteTests: XCTestCase {
    private final class DelayedKeychain: KeychainStoreProtocol, @unchecked Sendable {
        let started = DispatchSemaphore(value: 0)
        let proceed = DispatchSemaphore(value: 0)
        private let values = InMemoryKeychainStore()
        func setData(_ data: Data, forAccount account: String) throws {
            if account.contains("favorite.file.") {
                started.signal()
                guard proceed.wait(timeout: .now() + 5) == .success else { throw FavoriteFailure.unreadable }
            }
            try values.setData(data, forAccount: account)
        }
        func data(forAccount account: String) throws -> Data? { try values.data(forAccount: account) }
        func removeData(forAccount account: String) throws { try values.removeData(forAccount: account) }
    }

    private func withStorage(keychain: KeychainStoreProtocol = InMemoryKeychainStore(),
                             _ body: (IOSStorageManager) throws -> Void) throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let name = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        let storage = IOSStorageManager(storageDirectory: root, keychain: keychain,
                                        defaults: defaults, documentsDirectory: root)
        defer {
            storage.flushPendingDiskWrites()
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: root)
        }
        try body(storage)
    }

    func testQueuedClickReadsLatestRowsAndDeleteRemainsIdempotent() throws {
        try withStorage { storage in
            let target = CmsVideo(id: "42", title: "示例")
            let intent = storage.favoriteIntent(site: "one", video: target, isPrivate: false)
            let other = FavoriteItem(site: "two", id: "42", title: "同名不同来源", updated: 9)
            storage.saveFavoritesRaw([other, FavoriteItem(site: "one", id: "42", title: "示例")])
            XCTAssertFalse(try storage.commitFavorite(intent))
            let remove = storage.favoriteIntent(site: "one", video: target, isPrivate: false, removeOnly: true)
            XCTAssertFalse(try storage.commitFavorite(remove))
            XCTAssertEqual(storage.favorites(), [other])
            XCTAssertTrue(try storage.commitFavorite(intent))
            let data = try Data(contentsOf: storage.storageDirectory.appendingPathComponent("favorites.json"))
            XCTAssertEqual(try JSONDecoder().decode([FavoriteItem].self, from: data), storage.favorites())
        }
    }

    func testReenteredSpaceAndReloginInvalidateOldClicks() throws {
        let scope = CloudTVScope.shared
        let previous = scope.owner
        defer { scope.activate(previous) }
        try withStorage { storage in
            scope.activate("aa")
            let intent = storage.favoriteIntent(site: "s", video: CmsVideo(id: "1", title: "同名"), isPrivate: false)
            scope.activate("bb")
            scope.activate("aa")
            XCTAssertThrowsError(try storage.commitFavorite(intent))
            let next = storage.favoriteIntent(site: "s", video: CmsVideo(id: "1", title: "同名"), isPrivate: false)
            storage.setActiveSpace(isPrivate: true)
            storage.setActiveSpace(isPrivate: false)
            XCTAssertThrowsError(try storage.commitFavorite(next))
            XCTAssertTrue(storage.favorites().isEmpty)
            XCTAssertTrue(storage.privateFavorites().isEmpty)
        }
    }

    func testCorruptionAndCapacityNeverEvictExistingRows() throws {
        try withStorage { storage in
            let full = (0..<CmsParser.maxFavoriteEntries).map { FavoriteItem(site: "one", id: String($0), title: "原片") }
            storage.saveFavoritesRaw(full)
            let add = storage.favoriteIntent(site: "one", video: CmsVideo(id: "extra", title: "新增"), isPrivate: false)
            XCTAssertThrowsError(try storage.commitFavorite(add))
            XCTAssertEqual(storage.favorites(), full)
            let remove = storage.favoriteIntent(site: "one", video: CmsVideo(id: "0", title: "原片"), isPrivate: false)
            XCTAssertFalse(try storage.commitFavorite(remove))
            storage.flushPendingDiskWrites()
            let file = storage.storageDirectory.appendingPathComponent("favorites.json")
            try Data("[".utf8).write(to: file)
            XCTAssertThrowsError(try storage.commitFavorite(add))
            XCTAssertEqual(try Data(contentsOf: file), Data("[".utf8))
            XCTAssertEqual(storage.favorites(), Array(full.dropFirst()))
        }
    }

    func testSlowBookmarkAllowsReadersAndRejectsSpaceChangeBeforeCommit() throws {
        let keychain = DelayedKeychain()
        try withStorage(keychain: keychain) { storage in
            let file = PersonalCloudFile(id: "track", provider: .quark, name: "样片.mp4", isDir: false)
            let line = CmsLine(name: "原画", episodes: [ExternalMediaLibraryDispatcher.personalEpisode(file)])
            let video = CmsVideo(id: file.id, title: "样片", lines: [line])
            let intent = storage.favoriteIntent(site: "cloud_quark", video: video, isPrivate: false)
            let completion = expectation(description: "过期请求退出")
            DispatchQueue.global(qos: .userInitiated).async {
                defer { completion.fulfill() }
                do {
                    _ = try storage.commitFavorite(intent)
                    XCTFail("切换空间后不得写入")
                } catch FavoriteFailure.changed {
                    // The blocked write lost its original scope.
                } catch { XCTFail("非预期错误：\(error)") }
            }
            XCTAssertEqual(keychain.started.wait(timeout: .now() + 2), .success)
            XCTAssertFalse(storage.isFavorite(site: "cloud_quark", id: file.id, isPrivateSpace: false))
            storage.setActiveSpace(isPrivate: true)
            keychain.proceed.signal()
            wait(for: [completion], timeout: 3)
            XCTAssertTrue(storage.favorites().isEmpty)
            XCTAssertTrue(storage.privateFavorites().isEmpty)
        }
    }

    func testPrivateFileBookmarkIsLocalAndEscapesSeparators() throws {
        try withStorage { storage in
            storage.setActiveSpace(isPrivate: true)
            let file = PersonalCloudFile(id: "a/b?=", provider: .quark, name: "甲 & 乙.mp4", isDir: false,
                                         driveId: "d&1", path: "/本地?资料", pickCode: "fixture+%")
            let episode = ExternalMediaLibraryDispatcher.personalEpisode(file)
            let video = CmsVideo(id: file.id, title: "样片", lines: [CmsLine(name: "原画", episodes: [episode])])
            let intent = storage.favoriteIntent(site: "cloud_quark", video: video, isPrivate: true)
            XCTAssertTrue(try storage.commitFavorite(intent))
            XCTAssertEqual(try intent.readFileReference(in: storage), file)
            XCTAssertTrue(storage.favorites().isEmpty)
            let data = try Data(contentsOf: storage.storageDirectory.appendingPathComponent("private_favorites.json"))
            XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("fixture"))
            XCTAssertFalse(try storage.commitFavorite(intent))
            XCTAssertThrowsError(try intent.readFileReference(in: storage))
            try storage.removePrivateNetdiskCredential(for: .quark)
            XCTAssertFalse(storage.isCurrentFavorite(intent))
        }
    }

    func testSplitFavoriteCarriesMediaRevisionAndDoesNotPickFirstSeason() throws {
        let edit = CloudTVEdit(kind: .add, line: "one", vod: "42", title: "分季")
        var book = CloudTVLedger()
        book.schema = 2
        book.cursor = 9
        for season in 1...2 {
            let media = "00000000-0000-4000-8000-00000000000\(season)"
            let source: [String:Any] = ["mediaId": media, "lineId": "one", "vodId": "42",
                "editionId": "main", "scope": ["kind": "season", "season": season]]
            let values: [(String, [String:Any])] = [("media", ["title": "分季"]), ("source", source)]
            for (kind, fields) in values {
                let value = try JSONDecoder().decode(CloudTVEntity.Value.self,
                    from: JSONSerialization.data(withJSONObject: fields))
                let row = CloudTVEntity(kind: kind, key: media, revision: 8, deleted: false, value: value)
                book.entities[row.identity] = row
            }
        }
        let choices = try book.favoriteChoices(edit)
        XCTAssertEqual(choices.count, 2)
        let second = choices[1]
        XCTAssertTrue(second.title.contains("第 2 季"))
        let command = CloudTVManagement.addFavorite(second.media)
        let selection = try book.managementEdit(command, version: second.revision)
        let ops = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(selection.management)) as? [[String:Any]])
        XCTAssertEqual(ops.first?["mediaId"] as? String, second.media)
        XCTAssertEqual(ops.first?["type"] as? String, "favorite.add")
        book.cursor = 10
        XCTAssertThrowsError(try book.managementEdit(command, version: second.revision))
    }

    func testManagedDirectoryCannotCrossAccountOrFallBackToLocalFileIDs() throws {
        let scope = CloudTVScope.shared
        let previous = scope.owner
        defer { scope.activate(previous) }
        scope.activate("a")
        try withStorage { storage in
            let web = "__puus=web_cookie_for_fixture"
            let local = "__puus=local_cookie_for_fixture"
            try storage.setPublicNetdiskCredential(local, for: .quark)
            let before = CloudTVSearchContext()
            scope.apply(drives: ["quark":web], owner: "a")
            XCTAssertFalse(before.current)
            let context = CloudTVSearchContext()
            scope.apply(drives: ["quark":web], owner: "a")
            XCTAssertTrue(context.current)
            let access = try XCTUnwrap(CloudTVDriveAccess.managed(.quark, isPrivate: false))
            XCTAssertNil(CloudTVDriveAccess.managed(.quark, isPrivate: true))
            XCTAssertEqual(try access.credential(for: .quark, in: storage), web)
            XCTAssertThrowsError(try access.credential(for: .baidu, in: storage))
            XCTAssertEqual(storage.netdiskCredential(for: .quark, isPrivate: false), local)
            let site = CmsSite(key: access.siteKey, name: "网盘", type: 3, api: "cloudlib://account/quark",
                               subscriptionId: access.subscription)
            XCTAssertEqual(try CloudTVDriveAccess.playback(site, provider: .quark, storage: storage), access)
            let file = PersonalCloudFile(id: "track", provider: .quark, name: "样片.mp4", isDir: false)
            let line = CmsLine(name: "原画", episodes: [ExternalMediaLibraryDispatcher.personalEpisode(file)])
            let video = CmsVideo(id: file.id, title: "样片", lines: [line])
            let intent = storage.favoriteIntent(site: site.key, video: video, isPrivate: false)
            XCTAssertTrue(try storage.commitFavorite(intent))
            XCTAssertEqual(try intent.readFileReference(in: storage).id, file.id)
            XCTAssertFalse(storage.isFavorite(site: "cloud_quark", id: file.id, isPrivateSpace: false))
            scope.apply(drives: [:], owner: "a")
            XCTAssertThrowsError(try access.credential(for: .quark, in: storage))
            XCTAssertThrowsError(try CloudTVDriveAccess.playback(site, provider: .quark, storage: storage))
            XCTAssertFalse(storage.isCurrentFavorite(intent))
            XCTAssertTrue(storage.searchableDrives(subscription: access.subscription).contains("quark"))
            scope.activate("b")
            scope.apply(drives: ["quark":web], owner: "b")
            XCTAssertTrue(storage.favorites().isEmpty)
            XCTAssertThrowsError(try CloudTVDriveAccess.playback(site, provider: .quark, storage: storage))
        }
    }
}
