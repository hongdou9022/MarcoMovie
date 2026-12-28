// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import Foundation
import XCTest
#if canImport(CoreGraphics)
import CoreGraphics
#endif
#if canImport(CoreText)
import CoreText
#endif
#if canImport(Vision)
import Vision
#endif
@testable import MarcoIOSCore

private final class V28MockURLProtocol: URLProtocol {
    typealias Handler = @Sendable (URLRequest) throws -> (Data, HTTPURLResponse)

    private static let lock = NSLock()
    private static var handler: Handler?

    static func setHandler(_ next: Handler?) {
        lock.lock()
        handler = next
        lock.unlock()
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        Self.lock.lock()
        let active = Self.handler
        Self.lock.unlock()

        guard let active else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        do {
            let (data, response) = try active(request)
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
        } catch {
            client?.urlProtocol(self, didFailWithError: error)
        }
    }

    override func stopLoading() {}
}

private final class V28LockedCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count: Int = 0

    func increment() {
        lock.lock()
        count += 1
        lock.unlock()
    }

    var value: Int {
        lock.lock()
        defer { lock.unlock() }
        return count
    }
}

final class NetdiskDanmuApiActorProfileAndAiFixesTests: XCTestCase {
    private func makeMockSession() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [V28MockURLProtocol.self]
        return URLSession(configuration: cfg)
    }

    private func makeTempDir(prefix: String) throws -> URL {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(prefix)_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func makeUnlockedAi(tempDir: URL, session: URLSession? = nil) throws -> (IOSStorageManager, AiService) {
        let storage = IOSStorageManager(storageDirectory: tempDir, keychain: InMemoryKeychainStore())
        var cfg = AiConfig()
        cfg.enabled = true
        cfg.protocolType = .openaiCompatible
        cfg.baseUrl = "https://ai.marco.test/v1"
        cfg.model = "marco-pro"
        cfg.fastModel = "marco-fast"
        storage.saveAiConfig(cfg)
        try storage.setAiSecret("sk-v28-unit-test")

        let ai = AiService(storage: storage, session: session ?? makeMockSession())
        let privKey = Curve25519.Signing.PrivateKey()
        let pubHex = privKey.publicKey.rawRepresentation.map { String(format: "%02x", $0) }.joined()
        ai.labPasscodePublicKeyHex = pubHex
        let token = try AiLabPasscodeVerifier.signForTesting(
            payload: ["v": 1, "tag": "v28-unit", "plat": "ios"],
            privateKey: privKey
        )
        _ = try ai.saveLabPasscode(token, publicKeyHex: pubHex)
        return (storage, ai)
    }

    override func tearDown() {
        V28MockURLProtocol.setHandler(nil)
        super.tearDown()
    }

    // MARK: - 1. `huangxd-/danmu_api` Origin Normalization, Keychain Scrubbing & Protocol Tests

    func testDanmuApiOriginResolutionKeychainScrubbingFongmiAndSegmentComment() async throws {
        // 1. Path TOKEN & accidental endpoint suffix normalization
        var ds = DanmuSettings()
        ds.danmuApiEnabled = true
        ds.danmuApiBaseUrl = "https://danmu.marco.test/api/v2/"
        ds.danmuApiToken = "my_custom_token"
        XCTAssertEqual(
            DanmuService.resolvedDanmuApiOrigin(from: ds),
            "https://danmu.marco.test/my_custom_token"
        )

        // Pre-embedded token in base URL must not double-append
        var embedded = DanmuSettings()
        embedded.danmuApiEnabled = true
        embedded.danmuApiBaseUrl = "http://127.0.0.1:9321/my_custom_token/danmaku"
        embedded.danmuApiToken = "my_custom_token"
        XCTAssertEqual(
            DanmuService.resolvedDanmuApiOrigin(from: embedded),
            "http://127.0.0.1:9321/my_custom_token"
        )

        // Disabled gateway returns nil and falls back solely to serverUrls
        embedded.danmuApiEnabled = false
        embedded.serverUrls = "https://dandan-backup.marco.test"
        XCTAssertNil(DanmuService.resolvedDanmuApiOrigin(from: embedded))
        XCTAssertEqual(
            DanmuService.effectiveConfiguredOrigins(from: embedded),
            ["https://dandan-backup.marco.test"]
        )

        // Enabled gateway prioritizes danmu_api first
        ds.serverUrls = "https://dandan-backup.marco.test"
        XCTAssertEqual(
            DanmuService.effectiveConfiguredOrigins(from: ds),
            ["https://danmu.marco.test/my_custom_token", "https://dandan-backup.marco.test"]
        )

        // Official VOD page URL detection vs raw HLS/MP4 stream rejection
        XCTAssertTrue(DanmuService.isOfficialPlatformPageUrl("https://v.qq.com/x/cover/mzc00200abc/x001.html"))
        XCTAssertFalse(DanmuService.isOfficialPlatformPageUrl("https://cdn.marco.test/stream/index.m3u8"))

        // 2. Keychain storage & plaintext JSON scrubbing + resetAllData wipe
        let tempDir = try makeTempDir(prefix: "marco_danmu_api_kc")
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let keychain = InMemoryKeychainStore()
        let storage = IOSStorageManager(storageDirectory: tempDir, keychain: keychain)
        storage.savePublicDanmuSettings(ds)
        storage.flushPendingDiskWrites()

        let jsonOnDisk = try String(
            contentsOf: tempDir.appendingPathComponent("danmu_settings.json"),
            encoding: .utf8
        )
        XCTAssertFalse(
            jsonOnDisk.contains("my_custom_token"),
            "danmuApiToken must be stored in Keychain and scrubbed from plaintext danmu_settings.json"
        )

        let reloadedStorage = IOSStorageManager(storageDirectory: tempDir, keychain: keychain)
        XCTAssertEqual(reloadedStorage.publicDanmuSettings().danmuApiToken, "my_custom_token")
        XCTAssertEqual(reloadedStorage.publicDanmuSettings().danmuApiBaseUrl, "https://danmu.marco.test/api/v2/")

        _ = try reloadedStorage.importOuterSettingsIntoPrivacySpace(scope: .allSettingsOnly)
        reloadedStorage.flushPendingDiskWrites()
        XCTAssertEqual(reloadedStorage.privateDanmuSettings().danmuApiToken, "my_custom_token")
        let privJsonOnDisk = try String(
            contentsOf: tempDir.appendingPathComponent("private_danmu_settings.json"),
            encoding: .utf8
        )
        XCTAssertFalse(
            privJsonOnDisk.contains("my_custom_token"),
            "private_danmu_settings.json must scrub danmuApiToken and store it in private Keychain"
        )

        try reloadedStorage.resetAllData()
        XCTAssertEqual(reloadedStorage.publicDanmuSettings().danmuApiToken, "")
        XCTAssertEqual(reloadedStorage.privateDanmuSettings().danmuApiToken, "")

        // 3. FongMi multi-platform payload parsing + `segmentList` POST `/api/v2/segmentcomment` + `/api/config` probe
        let fongmiRaw = Data("""
        [
          {"name": "庆余年第二季 - 第05集 【腾讯】", "url": "/my_custom_token/api/v2/comment/1001?format=xml"},
          {"name": "庆余年第二季 - 第05集 【爱奇艺】", "url": "https://danmu.marco.test/my_custom_token/api/v2/comment/2002"}
        ]
        """.utf8)
        let fongmiParsed = DanmuService.parseFongmiCandidatesPayload(
            fongmiRaw,
            baseOrigin: "https://danmu.marco.test"
        )
        XCTAssertEqual(fongmiParsed.count, 2)
        XCTAssertEqual(fongmiParsed[0].platformTag, "腾讯")
        XCTAssertEqual(
            fongmiParsed[0].commentUrl,
            "https://danmu.marco.test/my_custom_token/api/v2/comment/1001?format=xml"
        )
        XCTAssertEqual(fongmiParsed[1].platformTag, "爱奇艺")

        V28MockURLProtocol.setHandler { req in
            let url = req.url!
            let path = url.path
            if path.hasSuffix("/api/config") {
                if path.contains("bad_tok") {
                    return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 401, httpVersion: nil, headerFields: nil)!)
                }
                let body = #"{"message":"ok","version":"1.12.2","deployPlatform":"cloudflare","hasPermission":true}"#
                return (Data(body.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if path.hasSuffix("/api/v2/comment/9988") {
                let segManifest = #"{"segmentList":[{"platform":"qq","bid":"seg1"},{"platform":"qq","bid":"seg2"}]}"#
                return (Data(segManifest.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if path.hasSuffix("/api/v2/segmentcomment") && req.httpMethod == "POST" {
                let segComments = #"{"comments":[{"p":"10.5,1,16777215,qq","m":"分段弹幕拉取成功"}]}"#
                return (Data(segComments.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: nil)!)
        }

        let service = DanmuService(session: makeMockSession())
        let okReport = await service.probeDanmuApiConnectivity(settings: ds)
        XCTAssertTrue(okReport.isReachable)
        XCTAssertTrue(okReport.isAuthenticated)
        XCTAssertEqual(okReport.deployPlatform, "cloudflare")

        var badTokenSettings = ds
        badTokenSettings.danmuApiToken = "bad_tok"
        let authFailReport = await service.probeDanmuApiConnectivity(settings: badTokenSettings)
        XCTAssertTrue(authFailReport.isReachable)
        XCTAssertFalse(authFailReport.isAuthenticated)

        let segComments = try await service.fetchComments(
            origin: "https://danmu.marco.test/my_custom_token",
            episodeId: "9988",
            settings: ds
        )
        XCTAssertEqual(segComments.count, 2)
        XCTAssertEqual(segComments.first?.text, "分段弹幕拉取成功")
    }

    // MARK: - 2. Actor Profile HD Upgrade, Viewport Aspect Selection, Rotation, Sorting & Privacy Fuse

    func testActorProfileAdaptiveHeroRotationSortingAndPrivacyFuse() async throws {
        // 1. HD URL upgrade & silhouette rejection
        XCTAssertEqual(
            ActorProfileService.upgradeToHdPhotoUrl("https://image.tmdb.org/t/p/w185/abc.jpg", forHero: true),
            "https://image.tmdb.org/t/p/original/abc.jpg"
        )
        XCTAssertEqual(
            ActorProfileService.upgradeToHdPhotoUrl("http://img3.doubanio.com/view/photo/s/public/p12345.webp", forHero: true),
            "https://img3.doubanio.com/view/photo/l/public/p12345.jpg"
        )
        XCTAssertEqual(
            ActorProfileService.upgradeToHdPhotoUrl("http://img3.doubanio.com/view/personage/m/public/db1b7ba236.jpg", forHero: true),
            "https://img3.doubanio.com/view/personage/raw/public/db1b7ba236.jpg"
        )
        XCTAssertEqual(
            ActorProfileService.upgradeToHdPhotoUrl("https://img3.doubanio.com/f/movie/celebrity-default-medium.png"),
            ""
        )

        // 1b. Mainland Chinese Actor Name Pinyin (Chinese order `Surname Givenname`, NEVER English inverted `Given Surname`)
        XCTAssertEqual(
            ActorProfileService.formatActorSubtitleName(
                actorName: "杨昆",
                rawForeignName: "Kun Yang",
                birthplace: "中国,云南,昆明"
            ),
            "Yang Kun"
        )
        XCTAssertEqual(
            ActorProfileService.formatActorSubtitleName(
                actorName: "张云龙",
                rawForeignName: "Yunlong Zhang",
                birthplace: "中国,辽宁,大连"
            ),
            "Zhang Yunlong"
        )
        XCTAssertEqual(
            ActorProfileService.formatActorSubtitleName(
                actorName: "欧阳娜娜",
                rawForeignName: "Nana Ouyang",
                birthplace: "中国江西"
            ),
            "Ouyang Nana"
        )
        XCTAssertEqual(
            ActorProfileService.formatActorSubtitleName(
                actorName: "单依纯",
                rawForeignName: "",
                birthplace: "中国浙江东阳"
            ),
            "Shan Yichun"
        )
        // Non-Mainland international actor keeps clean non-pinyin aliases with Douban `(本名)` / `(昵称)` stripped
        XCTAssertEqual(
            ActorProfileService.formatActorSubtitleName(
                actorName: "柳真",
                rawForeignName: "김유진(本名) / Eugene (昵称) / Kim Yoo-jin (本名) / Gim Yu-jin",
                birthplace: "韩国,首尔"
            ),
            "김유진 · Eugene"
        )

        // 1c. Strict Chinese-only filmography character roles (NEVER Pinyin, English, Hangul, or Kana)
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("演员 (饰 汪可)"), "饰 汪可")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("演员（饰 李大婶）"), "饰 李大婶")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("演员 - 自己"), "本人")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("Self - Guest"), "本人")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("Wang Xudong"), "主演")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("饰 Gong Ziyu"), "主演")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("오윤희"), "主演")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("野原しんのすけ"), "主演")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("孙悟空 / Monkey King"), "饰 孙悟空")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("程蝶衣 (Cheng Dieyi)"), "饰 程蝶衣")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("叶问 (voice)"), "配音 叶问")

        // 1d. Douban Rexxar `entry["work"]` parsing + Extended personal metrics (`身高`/`体重`/`三围`/`血型`/`星座`/`MBTI`/`毕业院校`)
        let doubanWorksRaw = Data("""
        {
          "works": [
            {
              "roles": ["演员 (饰 汪可)"],
              "work": {
                "id": "35154209",
                "title": "在一起",
                "year": "2020",
                "subtype": "tv",
                "rating": {"value": 8.4, "count": 111958},
                "pic": {"large": "https://img2.doubanio.com/view/photo/m_ratio_poster/public/p2606155671.jpg"}
              }
            }
          ]
        }
        """.utf8)
        let parsedDouban = ActorProfileService.parseDoubanCelebrityBundlePayloads(
            infoData: nil,
            worksDataPages: [doubanWorksRaw]
        )
        XCTAssertEqual(parsedDouban.works.count, 1)
        XCTAssertEqual(parsedDouban.works.first?.title, "在一起")
        XCTAssertEqual(parsedDouban.works.first?.subtitleRole, "饰 汪可")

        // Baike `<sup>` citation stripping & extended attributes (`身高`, `体重`, `三围`, `血型`, `星座`, `IMBT`/`MBTI`, `毕业院校`)
        XCTAssertEqual(
            ActorProfileService.cleanBaikeHtmlText("183.5 cm<sup>90</sup><a name=\"ref_90\"></a>"),
            "183.5 cm"
        )
        var attrBundle = ActorProfileService.PartialActorBundle()
        ActorProfileService.ingestMetadataKeyValue(key: "身高", value: "183.5 cm", into: &attrBundle)
        ActorProfileService.ingestMetadataKeyValue(key: "体重", value: "73 kg", into: &attrBundle)
        ActorProfileService.ingestMetadataKeyValue(key: "三围", value: "86-60-88 cm", into: &attrBundle)
        ActorProfileService.ingestMetadataKeyValue(key: "血型", value: "B", into: &attrBundle)
        ActorProfileService.ingestMetadataKeyValue(key: "星座", value: "双鱼座", into: &attrBundle)
        ActorProfileService.ingestMetadataKeyValue(key: "IMBT", value: "enfp-t", into: &attrBundle)
        ActorProfileService.ingestMetadataKeyValue(key: "毕业院校", value: "北京电影学院", into: &attrBundle)
        XCTAssertEqual(attrBundle.height, "183.5 cm")
        XCTAssertEqual(attrBundle.weight, "73 kg")
        XCTAssertEqual(attrBundle.measurements, "86-60-88 cm")
        XCTAssertEqual(attrBundle.bloodType, "B型")
        XCTAssertEqual(attrBundle.constellation, "双鱼座")
        XCTAssertEqual(attrBundle.mbti, "ENFP-T")
        XCTAssertEqual(attrBundle.almaMater, "北京电影学院")
        XCTAssertEqual(ActorProfileService.inferConstellation(fromBirthday: "1988年3月2日"), "双鱼座")

        // TMDB homonym rejection (`"柳真"` search must NEVER accept `"柳海真"`)
        let tmdbCandidates: [[String: Any]] = [
            ["id": 9991, "name": "柳海真", "original_name": "柳海真"],
            ["id": 2223, "name": "柳真", "original_name": "유진"],
        ]
        XCTAssertEqual(
            ActorProfileService.selectMatchingTmdbPersonId(from: tmdbCandidates, targetActorName: "柳真"),
            "2223"
        )

        // 2. Viewport aspect-ratio matching + low-res filtering + full non-repeating deck rotation
        let photos: [ActorHeroPhoto] = [
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/tiny_thumb.jpg", width: 180, height: 240, source: "thumb"),
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/portrait_a.jpg", width: 1000, height: 1500, source: "tmdb-profile"),
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/portrait_b.jpg", width: 1200, height: 1600, source: "tmdb-profile"),
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/portrait_c.jpg", width: 1400, height: 2100, source: "baike-official"),
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/portrait_d.jpg", width: 1080, height: 1620, source: "douban-official"),
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/landscape_a.jpg", width: 1920, height: 1080, source: "tmdb-tagged"),
            ActorHeroPhoto(url: "https://image.tmdb.org/t/p/original/landscape_b.jpg", width: 2560, height: 1440, source: "tmdb-tagged"),
        ]

        let portraitPick1 = try XCTUnwrap(
            ActorProfileService.selectAdaptiveHeroPhoto(
                from: photos,
                viewportAspectRatio: 0.85,
                previousUrl: nil,
                randomIndexSelector: { _ in 0 }
            )
        )
        XCTAssertFalse(portraitPick1.isLandscape, "Portrait iPhone viewport must select portrait HD photo")
        XCTAssertNotEqual(portraitPick1.url, "https://image.tmdb.org/t/p/original/tiny_thumb.jpg")

        let portraitPick2 = try XCTUnwrap(
            ActorProfileService.selectAdaptiveHeroPhoto(
                from: photos,
                viewportAspectRatio: 0.85,
                previousUrl: portraitPick1.url,
                randomIndexSelector: { _ in 0 }
            )
        )
        XCTAssertNotEqual(
            portraitPick2.url,
            portraitPick1.url,
            "Re-entering actor profile must rotate to a different HD portrait than previousUrl"
        )

        let landscapePick = try XCTUnwrap(
            ActorProfileService.selectAdaptiveHeroPhoto(
                from: photos,
                viewportAspectRatio: 1.85,
                previousUrl: nil,
                randomIndexSelector: { _ in 0 }
            )
        )
        XCTAssertTrue(landscapePick.isLandscape, "Wide landscape viewport must select widescreen HD character still")

        // Verify stateful 4-photo portrait deck rotates through ALL 4 distinct portraits before repeating any URL
        let rotationService = ActorProfileService(session: makeMockSession())
        let portraitOnlyDeck = photos.filter { !$0.isLandscape && $0.width >= 1000 }
        var seenCycleUrls: [String] = []
        for _ in 0..<4 {
            let next = await rotationService.pickNextAdaptiveHeroPhoto(
                forActorKey: "cycle_test_actor",
                from: portraitOnlyDeck,
                viewportAspectRatio: 0.75
            )
            if let u = next?.url {
                seenCycleUrls.append(u)
            }
        }
        XCTAssertEqual(
            Set(seenCycleUrls).count,
            4,
            "Stateful hero rotation must cycle through all 4 distinct official HD portraits without repeating back-to-back"
        )

        // 3. 3-mode filmography sorting (时间 / 热度 / 评分)
        let works: [ActorFilmographyItem] = [
            ActorFilmographyItem(id: "w1", title: "早期高分作", year: "2015", releaseDate: "2015-05-01", popularity: 40, rating: 9.3),
            ActorFilmographyItem(id: "w2", title: "最新待映作", year: "2026", releaseDate: "2026-10-01", popularity: 75, rating: 0.0),
            ActorFilmographyItem(id: "w3", title: "现象级爆款", year: "2023", releaseDate: "2023-01-22", popularity: 260, rating: 8.6),
        ]
        XCTAssertEqual(ActorProfileService.sortWorks(works, by: .releaseDate).map(\.id), ["w2", "w3", "w1"])
        XCTAssertEqual(ActorProfileService.sortWorks(works, by: .popularity).map(\.id), ["w3", "w2", "w1"])
        XCTAssertEqual(ActorProfileService.sortWorks(works, by: .rating).map(\.id), ["w1", "w3", "w2"])

        // 4. Hard Privacy Space fuse: zero network requests when isPrivate == true
        let networkCounter = V28LockedCounter()
        V28MockURLProtocol.setHandler { req in
            networkCounter.increment()
            return (Data("{}".utf8), HTTPURLResponse(url: req.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
        let actorService = ActorProfileService(session: makeMockSession())
        let localVideos = [
            CmsVideo(id: "loc1", title: "本地珍藏影片", year: "2024", actor: "张若昀, 李沁"),
            CmsVideo(id: "loc2", title: "无关影片", year: "2022", actor: "其他演员"),
        ]
        let privateProfile = await actorService.fetchActorProfile(
            member: CastMember(name: "张若昀", role: "饰 范闲", doubanCelebrityId: "1274567"),
            tmdbApiKey: "tmdb_fake_key",
            localCatalogVideos: localVideos,
            isPrivate: true
        )
        XCTAssertEqual(networkCounter.value, 0, "Privacy Space must issue ZERO external network requests for ActorProfileService")
        XCTAssertTrue(privateProfile.heroPhotos.isEmpty)
        XCTAssertEqual(privateProfile.works.map(\.title), ["本地珍藏影片"])
    }

    // MARK: - 3. Real-Device AI Subtitle Search, AI Danmu Search & Thinking-Model Refinement Fixes

    func testThinkingModelJsonParsingAssrtRarAvoidanceBilibiliCcAndLazyOpenSubtitles() async throws {
        let tempDir = try makeTempDir(prefix: "marco_v28_ai_fixes")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        // 1. Reasoning model `<think>...</think>` + Markdown fences + string index `"0"` parsing
        let rawLlmOutput = """
        <think>
        The user wants me to refine 2 subtitle cues. Note that { "i": 999, "t": "draft" } is inside my thinking trace!
        </think>
        ```json
        {
          "items": [
            {"i": "0", "t": "黎明前必须全员撤离！"},
            {"index": 1, "translation": "收到，立刻执行。"}
          ]
        }
        ```
        """
        let parsedBatch = AiSubtitleRefinementService.parseBatchRefinementJson(rawLlmOutput)
        XCTAssertEqual(parsedBatch[0], "黎明前必须全员撤离！")
        XCTAssertEqual(parsedBatch[1], "收到，立刻执行。")
        XCTAssertNil(parsedBatch[999], "Braces inside <think>...</think> must never leak into JSON extraction")

        // Live cue `<think>` stripping test
        V28MockURLProtocol.setHandler { req in
            let payload: [String: Any] = [
                "choices": [[
                    "message": [
                        "content": "<think>Translating idiom naturally...</think>\n\"愿原力与你同在。\""
                    ]
                ]],
                "usage": ["prompt_tokens": 15, "completion_tokens": 12],
            ]
            let data = try JSONSerialization.data(withJSONObject: payload)
            return (data, HTTPURLResponse(url: req.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
        let (_, aiService) = try makeUnlockedAi(tempDir: tempDir, session: makeMockSession())
        let refiner = AiSubtitleRefinementService(aiService: aiService)
        let liveLines = try await refiner.refineLiveCueLines(
            ["May the Force be with you."],
            workTitle: "星球大战",
            style: .bilingualZhTop
        )
        XCTAssertEqual(liveLines.first, "愿原力与你同在。")
        XCTAssertFalse(liveLines.joined(separator: "\n").contains("<think>"))

        // 2. ASSRT `.rar` archive avoidance in favor of `filelist` direct episode `.ass` URL
        let assrtDetailNode: [String: Any] = [
            "filename": "Shogun.S01.Complete.rar",
            "url": "https://sub.marco.test/archive/Shogun.S01.Complete.rar",
            "filelist": [
                ["f": "Shogun.S01E01.chs&eng.ass", "url": "https://sub.marco.test/files/e01.ass"],
                ["f": "Shogun.S01E02.chs&eng.ass", "url": "https://sub.marco.test/files/e02.ass"],
            ],
        ]
        let pickedAssrt = OnlineSubtitleSearchService.selectBestAssrtDownloadEntry(
            from: assrtDetailNode,
            fallbackFileName: "Shogun.S01.Complete.rar",
            episodeIndex: 2
        )
        XCTAssertEqual(pickedAssrt.url, "https://sub.marco.test/files/e02.ass")
        XCTAssertEqual(pickedAssrt.fileName, "Shogun.S01E02.chs&eng.ass")

        // 3. Bilibili JSON CC subtitle conversion + OpenSubtitles lazy download quota protection & yearless retry
        let openSubDownloadCalls = V28LockedCounter()
        let openSubSearchCalls = V28LockedCounter()
        let biliCcJson = Data("""
        {
          "body": [
            {"from": 1.25, "to": 3.5, "content": "第一句公开CC字幕"},
            {"from": 4.0, "to": 6.8, "content": "第二句公开CC字幕"}
          ]
        }
        """.utf8)

        let subtitleHunter = AiSmartSubtitleHunterService(
            aiService: aiService,
            httpFetcher: { req in
                let url = req.url!
                let u = url.absoluteString
                if u.contains("api.opensubtitles.com/api/v1/subtitles") {
                    openSubSearchCalls.increment()
                    // Simulate year mismatch: query with `year=2025` returns empty, retry without `year` returns 3 items!
                    if u.contains("year=2025") {
                        return (Data(#"{"data":[]}"#.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                    }
                    let searchBody = """
                    {
                      "data": [
                        {"id": "os1", "attributes": {"release": "Show.S01E01.zh", "language": "zh-cn", "files": [{"file_id": 111, "file_name": "Show.S01E01.srt"}]}},
                        {"id": "os2", "attributes": {"release": "Show.S01E01.en", "language": "en", "files": [{"file_id": 222, "file_name": "Show.S01E01.en.srt"}]}},
                        {"id": "os3", "attributes": {"release": "Show.S01E01.tw", "language": "zh-tw", "files": [{"file_id": 333, "file_name": "Show.S01E01.tw.srt"}]}}
                      ]
                    }
                    """
                    return (Data(searchBody.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if u.contains("api.opensubtitles.com/api/v1/download") && req.httpMethod == "POST" {
                    openSubDownloadCalls.increment()
                    let dlJson = #"{"link":"https://dl.marco.test/os_winner.json"}"#
                    return (Data(dlJson.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if u == "https://dl.marco.test/os_winner.json" {
                    return (biliCcJson, HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                return (Data(), HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: nil)!)
            },
            outputDirectory: tempDir
        )

        let subResult = try await subtitleHunter.huntAndRefineSubtitle(
            rawTitle: "Show",
            year: "2025",
            seasonNumber: 1,
            episodeIndex: 1,
            enableBilingualRefinement: false,
            openSubtitlesApiKey: "os_test_key"
        )
        XCTAssertEqual(openSubSearchCalls.value, 2, "OpenSubtitles must retry without year when strict year returns 0 results")
        XCTAssertEqual(
            openSubDownloadCalls.value,
            1,
            "OpenSubtitles POST /api/v1/download must be called lazily ONLY ONCE for the selected candidate, not 3 times during search"
        )
        XCTAssertEqual(subResult.cues.count, 2)
        XCTAssertEqual(subResult.cues.first?.text, "第一句公开CC字幕")

        // 4. AI Danmu Hunter: Bilibili `Cookie: buvid3=...` + `Accept-Encoding: identity` + UGC video fallback + `danmu_api` `/api/v2/match`
        var sawIdentityEncodingOnListSo = false
        var sawBuvidCookieOnSearch = false
        let danmuHunter = AiSmartDanmuHunterService(
            aiService: aiService,
            httpFetcher: { req in
                let url = req.url!
                let u = url.absoluteString
                if u.contains("danmu.marco.test/tok88/api/v2/match") && req.httpMethod == "POST" {
                    let matchJson = #"{"isMatched":true,"matches":[{"animeId":1,"animeTitle":"幕府将军","episodeId":"7701","episodeTitle":"第1集"}]}"#
                    return (Data(matchJson.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if u.contains("danmu.marco.test/tok88/api/v2/comment/7701") {
                    let cJson = #"{"comments":[{"p":"6.0,1,16777215,tx","m":"聚合网关匹配弹幕成功"}]}"#
                    return (Data(cJson.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if u.contains("api.bilibili.com/x/web-interface/search/type") {
                    if (req.value(forHTTPHeaderField: "Cookie") ?? "").contains("buvid3=") {
                        sawBuvidCookieOnSearch = true
                    }
                    if u.contains("search_type=video") {
                        let vSearch = #"{"data":{"result":[{"bvid":"BV1xx411c7mD","title":"幕府将军 第1集","danmaku":320}]}}"#
                        return (Data(vSearch.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                    }
                    return (Data(#"{"data":{"result":[]}}"#.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if u.contains("api.bilibili.com/x/web-interface/view?bvid=BV1xx411c7mD") {
                    let vDetail = #"{"data":{"cid":554433,"pages":[{"cid":554433,"part":"第1集"}]}}"#
                    return (Data(vDetail.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if u.contains("api.bilibili.com/x/v1/dm/list.so?oid=554433") {
                    if req.value(forHTTPHeaderField: "Accept-Encoding") == "identity" {
                        sawIdentityEncodingOnListSo = true
                    }
                    let xml = #"<?xml version="1.0" encoding="UTF-8"?><i><d p="8.0,1,25,16777215,1,0,a,1">B站UGC回退弹幕</d></i>"#
                    return (Data(xml.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: nil)!)
            }
        )

        var huntDs = DanmuSettings()
        huntDs.danmuApiEnabled = true
        huntDs.danmuApiBaseUrl = "https://danmu.marco.test"
        huntDs.danmuApiToken = "tok88"

        let danmuRes = try await danmuHunter.huntAndMountComments(
            rawTitle: "幕府将军",
            episodeIndex: 1,
            settings: huntDs,
            includePublicFallback: false
        )
        XCTAssertTrue(sawBuvidCookieOnSearch, "Bilibili search requests must attach buvid3 cookie to prevent HTTP 412")
        XCTAssertEqual(danmuRes.comments.first?.text, "聚合网关匹配弹幕成功")

        let ugcCand = try XCTUnwrap(danmuRes.candidates.first(where: { $0.sourceKind == .bilibiliPgc && $0.cid == "554433" }))
        let ugcComments = try await danmuHunter.fetchComments(for: ugcCand, settings: huntDs)
        XCTAssertTrue(sawIdentityEncodingOnListSo, "Bilibili list.so must request Accept-Encoding: identity to prevent URLSession -1015")
        XCTAssertEqual(ugcComments.first?.text, "B站UGC回退弹幕")
    }

    // MARK: - 4. Adversarial Cast Homonym Official Rejection, Director Backfill, Gala Filtering, Unified Category Subtitles & Cross-Site Guard

    func testAdversarialCastHomonymRejectionDirectorBackfillGalaFilteringWorkCategorySubtitlesAndCrossSiteGuard() async throws {
        // 1. Baidu Baike homonym rejection: reject politicians/officials (even when bio mentions "主持工作")
        //    and non-person ballet works, while accepting real actors & directors!
        let officialWangXinjun: [String: Any] = [
            "title": "王新军",
            "desc": "宁夏回族自治区水利厅党委书记、厅长",
            "abstract": "王新军，男，汉族，现任宁夏回族自治区水利厅党委书记、厅长，主持自治区水利厅全面工作。",
            "card": [
                ["name": "职务", "value": ["自治区水利厅党委书记、厅长"]],
            ],
        ]
        XCTAssertFalse(
            CastAvatarService.isVerifiedEntertainmentBaikePayload(officialWangXinjun, expectedName: "王新军"),
            "Homonym government official 王新军 must NEVER be accepted as an actor portrait even when bio contains '主持'"
        )

        let balletGiselle: [String: Any] = [
            "title": "吉赛尔",
            "desc": "浪漫主义芭蕾舞剧",
            "abstract": "《吉赛尔》是浪漫主义芭蕾舞剧的代表作，由多位芭蕾演员主演。",
        ]
        XCTAssertFalse(
            CastAvatarService.isVerifiedEntertainmentBaikePayload(balletGiselle, expectedName: "吉赛尔"),
            "Non-person ballet work sharing a name must be rejected"
        )

        let realActorWangXinjun: [String: Any] = [
            "title": "王新军",
            "desc": "中国内地影视男演员",
            "abstract": "王新军，出生于甘肃省兰州市，毕业于北京电影学院表演系，中国内地影视男演员。",
            "card": [
                ["name": "职业", "value": ["演员"]],
                ["name": "代表作品", "value": ["黄河绝恋", "历史的天空"]],
            ],
        ]
        XCTAssertTrue(
            CastAvatarService.isVerifiedEntertainmentBaikePayload(realActorWangXinjun, expectedName: "王新军")
        )

        let realDirectorWangZhi: [String: Any] = [
            "title": "王之",
            "desc": "中国内地导演、编剧",
            "abstract": "王之，中国内地男导演、编剧，执导都市剧《你是我的荣耀》《心诉》。",
            "card": [
                ["name": "职业", "value": ["导演", "编剧"]],
            ],
        ]
        XCTAssertTrue(
            CastAvatarService.isVerifiedEntertainmentBaikePayload(realDirectorWangZhi, expectedName: "王之")
        )

        // 2. Detail-page cast & director portrait backfill (`rawDirector` included + Desktop UA on `movie.douban.com`)
        var sawDesktopAjaxOnDoubanSuggest = false
        V28MockURLProtocol.setHandler { req in
            let url = req.url!
            let u = url.absoluteString
            if url.host == "movie.douban.com" && u.contains("subject_suggest") {
                let ua = req.value(forHTTPHeaderField: "User-Agent") ?? ""
                let xhr = req.value(forHTTPHeaderField: "X-Requested-With") ?? ""
                if ua.contains("Macintosh") && xhr == "XMLHttpRequest" {
                    sawDesktopAjaxOnDoubanSuggest = true
                }
                let q = url.query?.removingPercentEncoding ?? ""
                if q.contains("q=王之") {
                    let body = #"[{"id":"1330177","title":"王之","type":"celebrity","img":"https://img1.doubanio.com/view/celebrity/s_ratio_celebrity/public/p15001.jpg"}]"#
                    return (Data(body.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if q.contains("q=王阳") {
                    let body = #"[{"id":"1323174","title":"王阳","type":"celebrity","img":"https://img2.doubanio.com/view/personage/m/public/94eb3609.jpg"}]"#
                    return (Data(body.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if q.contains("q=孙千") {
                    let body = #"[{"id":"1382522","title":"孙千","type":"celebrity","img":"https://img3.doubanio.com/view/personage/m/public/p223344.jpg"}]"#
                    return (Data(body.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                return (Data("[]".utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }

        let castService = CastAvatarService(session: makeMockSession())
        let resolvedCast = await castService.fetchCast(
            title: "心诉",
            year: "2026",
            rawActors: "王阳, 孙千",
            rawDirector: "王之"
        )
        XCTAssertTrue(sawDesktopAjaxOnDoubanSuggest, "movie.douban.com/j/subject_suggest must send Desktop UA + XMLHttpRequest")
        XCTAssertEqual(resolvedCast.map(\.name), ["王之", "王阳", "孙千"])
        XCTAssertEqual(resolvedCast.first?.role, "导演")
        XCTAssertTrue(
            resolvedCast.allSatisfy { !$0.avatarUrl.isEmpty && !$0.doubanCelebrityId.isEmpty },
            "Directors and actors must all receive verified Douban entertainment portraits and celebrity IDs"
        )

        // 3. Gala / brief guest cameo / foreign homonym filtering & "电影/剧集/综艺 · 饰 xxx / 本人" formatting:
        // 3a. Korean actress 李智雅 (`1276081`): filter out homonym `我要上春晚2015` while keeping `突击的吉赛尔` (2025, 韩国, 剧集)
        let leeInfo = Data(#"{"id":"1276081","name":"李智雅","latin_title":"Lee Ji-ah","born_place":"韩国首尔"}"#.utf8)
        let leeWorks = Data("""
        {
          "works": [
            {
              "roles": ["演员 (饰 沈秀莲)"],
              "work": {
                "id": "351801",
                "title": "顶楼",
                "year": "2020",
                "subtype": "tv",
                "card_subtitle": "2020 / 韩国 / 剧情 悬疑 / 朱东民 / 李智雅 金素妍 柳真",
                "rating": {"value": 7.7, "count": 98000}
              }
            },
            {
              "roles": ["演员"],
              "work": {
                "id": "369901",
                "title": "突击的吉赛尔",
                "year": "2025",
                "subtype": "tv",
                "card_subtitle": "2025 / 韩国 / 剧情 动作 / 李智雅 姜其永",
                "rating": {"value": 0, "count": 0}
              }
            },
            {
              "roles": ["演员 - 自己"],
              "work": {
                "id": "263001",
                "title": "我要上春晚2015",
                "year": "2015",
                "subtype": "tv",
                "card_subtitle": "2015 / 中国大陆 / 音乐 歌舞 真人秀 / 朴芝妍 董卿",
                "rating": {"value": 6.1, "count": 320}
              }
            }
          ]
        }
        """.utf8)
        let parsedLee = ActorProfileService.parseDoubanCelebrityBundlePayloads(
            infoData: leeInfo,
            worksDataPages: [leeWorks],
            actorName: "李智雅"
        )
        XCTAssertEqual(parsedLee.works.map(\.title), ["顶楼", "突击的吉赛尔"], "我要上春晚2015 must be filtered out of 李智雅's works")
        XCTAssertEqual(parsedLee.works.first?.formattedCardSubtitle, "剧集 · 饰 沈秀莲")
        let giselleItem = try XCTUnwrap(parsedLee.works.first(where: { $0.title == "突击的吉赛尔" }))
        XCTAssertEqual(giselleItem.workCategory, .series)
        XCTAssertEqual(giselleItem.countryArea, "韩国")
        XCTAssertEqual(giselleItem.formattedCardSubtitle, "剧集 · 主演")

        // 3b. Actor 王阳 (`1978-03-13`): filter out `1983 中央广播电视总台春节联欢晚会` & 1-episode `种地吧`,
        //     keep regular multi-episode variety `奔跑吧` (`综艺 · 本人`), movie (`电影 · 饰 韩明`), drama (`剧集 · 饰 滕梓荆`)
        let wangTmdbPayload = Data("""
        {
          "id": 1590922,
          "name": "王阳",
          "birthday": "1978-03-13",
          "place_of_birth": "Harbin, Heilongjiang, China",
          "known_for_department": "Acting",
          "profile_path": "/wangyang.jpg",
          "combined_credits": {
            "cast": [
              {"id": 101, "media_type": "tv", "name": "中央广播电视总台春节联欢晚会", "first_air_date": "1983-02-12", "character": "Self", "genre_ids": [10764], "episode_count": 3, "poster_path": "/gala.jpg"},
              {"id": 102, "media_type": "tv", "name": "种地吧", "first_air_date": "2023-02-04", "character": "Self - Guest", "genre_ids": [10764], "episode_count": 1, "poster_path": "/farm.jpg"},
              {"id": 103, "media_type": "tv", "name": "奔跑吧", "first_air_date": "2024-04-26", "character": "常驻嘉宾", "genre_ids": [10764], "episode_count": 12, "origin_country": ["CN"], "poster_path": "/run.jpg"},
              {"id": 104, "media_type": "tv", "name": "庆余年", "first_air_date": "2019-11-26", "character": "滕梓荆", "genre_ids": [18], "episode_count": 46, "origin_country": ["CN"], "poster_path": "/qyn.jpg"},
              {"id": 105, "media_type": "movie", "title": "第二十条", "release_date": "2024-02-10", "character": "韩明", "genre_ids": [18], "origin_country": ["CN"], "poster_path": "/art20.jpg"}
            ]
          }
        }
        """.utf8)
        let parsedWang = try XCTUnwrap(
            ActorProfileService.parseTmdbPersonDetailPayload(
                wangTmdbPayload,
                expectedActorName: "王阳",
                knownBirthday: "1978-03-13"
            )
        )
        XCTAssertEqual(
            parsedWang.works.map(\.title),
            ["奔跑吧", "庆余年", "第二十条"],
            "1983 春节联欢晚会 and 1-episode 种地吧 cameo must be excluded while keeping regular variety, drama, and movie works"
        )
        let byTitle = Dictionary(uniqueKeysWithValues: parsedWang.works.map { ($0.title, $0) })
        XCTAssertEqual(byTitle["奔跑吧"]?.formattedCardSubtitle, "综艺 · 本人")
        XCTAssertEqual(byTitle["庆余年"]?.formattedCardSubtitle, "剧集 · 饰 滕梓荆")
        XCTAssertEqual(byTitle["第二十条"]?.formattedCardSubtitle, "电影 · 饰 韩明")
        XCTAssertEqual(
            ActorProfileService.formatWorkCardSubtitle(category: .variety, rawRole: "主演"),
            "综艺 · 本人",
            "Variety works must ALWAYS display '综艺 · 本人'"
        )

        // 4. Cross-site prefix & homonym collision guard (`《突击的吉赛尔》` 2025 韩国 vs `《突击》` 2023 中国)
        XCTAssertEqual(
            CuratedDiscoveryService.titleMatchScore(targetTitle: "突击的吉赛尔", candidateTitle: "突击"),
            0,
            "Short 2-char unrelated prefix '突击' must NEVER score >= 80 against '突击的吉赛尔'"
        )
        XCTAssertEqual(
            CuratedDiscoveryService.titleMatchScore(targetTitle: "突击", candidateTitle: "突击的吉赛尔"),
            0
        )
        XCTAssertGreaterThanOrEqual(
            CuratedDiscoveryService.titleMatchScore(targetTitle: "庆余年第一季", candidateTitle: "庆余年"),
            80,
            "Legitimate season suffix ('庆余年第一季' vs '庆余年') must still match at >= 80"
        )
        XCTAssertGreaterThanOrEqual(
            CuratedDiscoveryService.titleMatchScore(targetTitle: "繁花", candidateTitle: "繁花沪语版"),
            80,
            "Legitimate language edition suffix ('繁花' vs '繁花沪语版') must still match at >= 80"
        )

        let targetGiselle = CmsVideo(
            id: "curated_douban-369901",
            title: "突击的吉赛尔",
            year: "2025",
            area: "韩国",
            actor: "李智雅",
            tag: "剧集"
        )
        let chineseTuji2023 = CmsVideo(
            id: "9981",
            title: "突击",
            year: "2023",
            area: "中国",
            actor: "徐佳, 吴京安, 王新军",
            tag: "电影"
        )
        XCTAssertFalse(
            CmsClient.isCompatibleCrossSiteCandidate(target: targetGiselle, candidate: chineseTuji2023, titleScore: 80),
            "2023 Chinese military movie 《突击》 must be rejected for 2025 Korean drama 《突击的吉赛尔》"
        )

        // Even an exact-title cross-country/cross-year collision (`2025 韩国 《突击》` vs `2023 中国 《突击》`) must be rejected
        // post-`fetchDetailFastTwoStage` when search hit omitted year/area and detail revealed `2023 / 中国`!
        let exactTitleKoreanTarget = CmsVideo(
            id: "curated_douban-777",
            title: "突击",
            year: "2025",
            area: "韩国",
            actor: "李智雅",
            tag: "剧集"
        )
        V28MockURLProtocol.setHandler { req in
            let url = req.url!
            let q = url.query?.removingPercentEncoding ?? ""
            if q.contains("wd=") {
                // Lightweight CMS search response omits vod_year / vod_area
                let searchJson = #"{"code":1,"list":[{"vod_id":9981,"vod_name":"突击","vod_pic":"https://cms.marco.test/tuji.jpg","vod_remarks":"HD"}]}"#
                return (Data(searchJson.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if q.contains("ids=9981") {
                let detailJson = """
                {
                  "code": 1,
                  "list": [{
                    "vod_id": 9981,
                    "vod_name": "突击",
                    "vod_year": "2023",
                    "vod_area": "中国大陆",
                    "vod_actor": "徐佳,吴京安,王新军",
                    "vod_play_from": "ffm3u8",
                    "vod_play_url": "正片$https://cdn.marco.test/tuji2023.m3u8"
                  }]
                }
                """
                return (Data(detailJson.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: nil)!)
        }

        let cmsClient = CmsClient(session: makeMockSession())
        let mockSite = CmsSite(
            key: "mock_cms",
            name: "测试采集站",
            type: 1,
            api: "https://cms.marco.test/api.php/provide/vod/",
            searchable: true
        )
        let mismatchedWinner = await cmsClient.fetchPlayableDetailAcrossSites(
            video: exactTitleKoreanTarget,
            sites: [mockSite]
        )
        XCTAssertNil(
            mismatchedWinner,
            "Post-detail year/region verification must reject 2023 Mainland Chinese 《突击》 when target is 2025 Korean work"
        )

        // Meanwhile, a supporting actor's real Chinese drama (`王阳 -> 2019 中国大陆 《庆余年》`) whose CMS cast only lists top-3 leads must PASS!
        let targetQingYuNian = CmsVideo(
            id: "curated_douban-301",
            title: "庆余年",
            year: "2019",
            area: "中国大陆",
            actor: "王阳",
            tag: "剧集"
        )
        let cmsQingYuNian = CmsVideo(
            id: "5501",
            title: "庆余年",
            year: "2019",
            area: "大陆",
            actor: "张若昀, 李沁, 陈道明",
            tag: "国产剧"
        )
        XCTAssertTrue(
            CmsClient.isCompatibleCrossSiteCandidate(target: targetQingYuNian, candidate: cmsQingYuNian, titleScore: 100),
            "Exact-title work matching year (2019) and region (中国大陆) must succeed even when supporting actor is omitted from top-3 CMS cast"
        )
    }

    // MARK: - 5. Adversarial Role Prefix Pollution Cleanup ("演女主角窦缕美") & Multi-Source Character Role Backfill (Eliminating Blank "主演")

    func testAdversarialRolePrefixPollutionCleanupAndMultiSourceCharacterRoleBackfill() async throws {
        // 1. Regression for "剧集 · 饰 演女主角窦缕美" (`中饰` must NEVER match inside `中饰演`, and rank prefixes must strip)
        let leeBio = "2007年出演《太王四神记》中饰演秀芝妮。2008年，在电视剧《贝多芬病毒》中饰演女主角窦缕美，获MBC演技大赏新人奖；后参演《我的大叔》（饰 姜允熙）。"
        let proseMap = ActorProfileService.extractWorkRoleMapFromChineseText(leeBio)
        XCTAssertEqual(proseMap["贝多芬病毒"], "饰 窦缕美", "Must strip '演女主角' and never produce '饰 演女主角窦缕美'")
        XCTAssertEqual(proseMap["太王四神记"], "饰 秀芝妮")
        XCTAssertEqual(proseMap["我的大叔"], "饰 姜允熙")

        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("演女主角窦缕美"), "饰 窦缕美")
        XCTAssertEqual(ActorProfileService.sanitizeChineseWorkRole("饰演第一男主角池翔一角"), "饰 池翔")
        XCTAssertEqual(
            ActorProfileService.formatWorkCardSubtitle(category: .series, rawRole: "饰 演女主角窦缕美"),
            "剧集 · 饰 窦缕美"
        )

        // 2. Birth-year homonym guard (`1978` actress Lee Ji-ah vs `1987` homonym singer HaNa 李智雅)
        XCTAssertFalse(ActorProfileService.isBirthYearCompatible("1987年8月6日", with: "1978-08-06"))
        XCTAssertTrue(ActorProfileService.isBirthYearCompatible("1978年8月6日", with: "1978-08-06"))

        // 3. 360 Baike hidden anti-scrape CSS leaf noise stripping & structured filmography table parsing
        let soBaikeHtml = """
        <html>
        <head>
          <title>李智雅(韩国女演员)_360百科</title>
          <script>var inlineNoise = "<style>.shouldNotBreakBody{display:none}</style>";</script>
          <style>
            .a8fej8j23ru, .x7hidden0 { display:inline-block; width:.1px; height:.1px; overflow:hidden; visibility:hidden; }
            .zfont0 { font-size:0px; }
          </style>
        </head>
        <body>
          <table>
            <tr><th>首播时间</th><th>剧名</th><th>扮演角色</th><th>导演</th><th>合作演员</th></tr>
            <tr>
              <td>2009</td>
              <td>《<span class="zfont0">乱码干扰</span>情人眼里出西施》</td>
              <td><strong class="a8fej8j23ru">经粉我弦弱片困调</strong>李书晶[1]</td>
              <td>李长秀</td>
              <td>姜至奂</td>
            </tr>
            <tr>
              <td>2009</td>
              <td>Style</td>
              <td><span class="x7hidden0">噪词</span>李徐晶</td>
              <td>吴钟禄</td>
              <td>金惠秀、柳时元</td>
            </tr>
            <tr>
              <td>2010</td>
              <td>雅典娜:战争女神</td>
              <td>韩在熙</td>
              <td>金英俊</td>
              <td>郑雨盛、车胜元</td>
            </tr>
            <tr>
              <td>2014</td>
              <td>未定名短片</td>
              <td>---</td>
              <td>---</td>
              <td>---</td>
            </tr>
            <tr>
              <td>2015</td>
              <td>某客串剧</td>
              <td>友情客串</td>
              <td>金某</td>
              <td>---</td>
            </tr>
          </table>
          <table>
            <tr><th>歌曲名称</th><th>发行时间</th><th>扮演角色</th></tr>
            <tr><td>Love Virus</td><td>2008</td><td>主唱</td></tr>
          </table>
        </body>
        </html>
        """
        let parsedTable = ActorProfileService.parseSoBaikeFilmographyTables(soBaikeHtml)
        XCTAssertEqual(parsedTable.byTitle["情人眼里出西施"], "饰 李书晶")
        XCTAssertEqual(parsedTable.byTitle["style"], "饰 李徐晶")
        XCTAssertEqual(parsedTable.byTitle["雅典娜战争女神"], "饰 韩在熙")
        XCTAssertNil(parsedTable.byTitle["未定名短片"])
        XCTAssertNil(parsedTable.byTitle["某客串剧"])
        XCTAssertNil(parsedTable.byTitle["lovevirus"], "Music/song tables must never be ingested as acting roles")

        // 4. TMDB `language=zh-TW` Traditional -> Simplified Chinese role fallback
        var tmdbBundle = ActorProfileService.PartialActorBundle(
            works: [
                ActorFilmographyItem(
                    id: "tmdb-tv:215001",
                    title: "绝佳的解决师",
                    subtitleRole: "主演",
                    year: "2024",
                    mediaType: "tv",
                    workCategory: .series
                ),
                ActorFilmographyItem(
                    id: "tmdb-tv:35002",
                    title: "雅典娜：战争女神",
                    subtitleRole: "主演",
                    year: "2010",
                    mediaType: "tv",
                    workCategory: .series
                ),
            ]
        )
        let zhTwCredits = Data("""
        {
          "cast": [
            {"id": 215001, "media_type": "tv", "name": "絕佳的解決師", "character": "金莎拉"},
            {"id": 35002, "media_type": "tv", "name": "雅典娜：戰爭女神", "character": "韓在熙"}
          ]
        }
        """.utf8)
        ActorProfileService.applyTmdbTraditionalChineseCreditFallback(into: &tmdbBundle, zhTwCreditsData: zhTwCredits)
        XCTAssertEqual(tmdbBundle.works[0].formattedCardSubtitle, "剧集 · 饰 金莎拉")
        XCTAssertEqual(tmdbBundle.works[1].formattedCardSubtitle, "剧集 · 饰 韩在熙")

        // 5. Work synopsis character extraction + Year/Director cross-language rescue + Franchise inheritance + Parallel synopsis backfill
        XCTAssertEqual(
            ActorProfileService.extractActorRoleFromWorkSynopsis("该剧围绕失忆女性洪泰拉（李智雅饰）展开复仇。", actorName: "李智雅"),
            "饰 洪泰拉"
        )
        XCTAssertEqual(
            ActorProfileService.extractActorRoleFromWorkSynopsis("该剧围绕一位失忆女性洪泰拉（李智雅饰）展开。", actorName: "李智雅"),
            "饰 洪泰拉"
        )
        XCTAssertEqual(
            ActorProfileService.extractActorRoleFromWorkSynopsis("性格古怪的女巡警车奉善（李智雅 饰）与徐载熙相识。", actorName: "李智雅"),
            "饰 车奉善"
        )
        XCTAssertEqual(
            ActorProfileService.extractActorRoleFromWorkSynopsis("第三季以沈秀莲（李智雅）与朱丹泰的对决为核心。", actorName: "李智雅"),
            "饰 沈秀莲"
        )
        XCTAssertEqual(
            ActorProfileService.extractActorRoleFromWorkSynopsis("李智雅在剧中扮演离婚解决师金莎拉一角。", actorName: "李智雅"),
            "饰 金莎拉"
        )
        XCTAssertNil(
            ActorProfileService.extractActorRoleFromWorkSynopsis("李智雅在剧中饰演一位女警察。", actorName: "李智雅"),
            "Bare occupation noun without a personal character name must return nil"
        )
        XCTAssertNil(
            ActorProfileService.extractActorRoleFromWorkSynopsis("李智雅在剧中扮演一个小角色。", actorName: "李智雅")
        )

        let doubanBundle = ActorProfileService.PartialActorBundle(
            foreignName: "Lee Ji-ah",
            nationality: "韩国",
            birthday: "1978-08-06",
            birthplace: "韩国首尔",
            works: [
                ActorFilmographyItem(id: "douban-351801", title: "顶楼 第一季", subtitleRole: "饰 沈秀莲", year: "2020", popularity: 95, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-354003", title: "顶楼 3", subtitleRole: "主演", year: "2021", popularity: 90, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-3874975", title: "风格", subtitleRole: "主演", year: "2009", popularity: 85, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-4821001", title: "雅典娜：战争女神", subtitleRole: "主演", year: "2010", popularity: 84, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-6012002", title: "雅典娜：无间谍局", subtitleRole: "主演", year: "2011", popularity: 80, mediaType: "movie", workCategory: .movie, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-6873101", title: "我也是花", subtitleRole: "主演", year: "2011", popularity: 79, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-3610011", title: "潘多拉：被操纵的乐园", subtitleRole: "主演", year: "2023", popularity: 78, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
                ActorFilmographyItem(id: "douban-3669022", title: "绝佳的解决师", subtitleRole: "主演", year: "2024", popularity: 77, mediaType: "tv", workCategory: .series, countryArea: "韩国"),
            ],
            doubanWorkSubtitlesById: [
                "douban-3874975": "2009 / 韩国 / 喜剧 爱情 / 吴钟禄 / 金惠秀 柳时元 李智雅",
            ]
        )

        let soBaikeBundle = ActorProfileService.PartialActorBundle(
            birthday: "1978年8月6日",
            workRoleOverrides: parsedTable.byTitle,
            tableRoleEntries: parsedTable.entries
        )

        let initialMerged = ActorProfileService.mergeActorBundles(
            member: CastMember(name: "李智雅", role: "演员", doubanCelebrityId: "1276081"),
            tmdb: nil,
            douban: doubanBundle,
            baike: nil,
            soBaike: soBaikeBundle,
            localCatalogVideos: [],
            localMatchedWorks: []
        )

        let initialByTitle = Dictionary(uniqueKeysWithValues: initialMerged.works.map { ($0.title, $0.formattedCardSubtitle) })
        XCTAssertEqual(initialByTitle["风格"], "剧集 · 饰 李徐晶", "Year (2009) + Director (吴钟禄) must cross-match 360 Baike 'Style' to Douban '风格'")
        XCTAssertEqual(initialByTitle["雅典娜：战争女神"], "剧集 · 饰 韩在熙")
        XCTAssertEqual(initialByTitle["雅典娜：无间谍局"], "电影 · 饰 韩在熙", "Spin-off movie sharing 3+ CJK franchise prefix '雅典娜' must inherit '饰 韩在熙'")
        XCTAssertEqual(initialByTitle["顶楼 3"], "剧集 · 饰 沈秀莲", "Sequel season must inherit '饰 沈秀莲' from sibling season")

        V28MockURLProtocol.setHandler { req in
            let url = req.url!
            let u = url.absoluteString
            if u.contains("m.douban.com/rexxar/api/v2/tv/6873101") {
                let json = #"{"id":"6873101","title":"我也是花","original_title":"나도, 꽃!","intro":"性格古怪的女巡警车奉善（李智雅 饰）因心理创伤与隐瞒身世的徐载熙相遇。"}"#
                return (Data(json.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if url.host == "baike.baidu.com" {
                let q = url.query?.removingPercentEncoding ?? ""
                if q.contains("潘多拉：被操纵的乐园") {
                    let json = #"{"title":"潘多拉：被操纵的乐园","abstract":"《潘多拉：被操纵的乐园》是由崔英勋执导的悬疑剧，围绕失忆女性洪泰拉（李智雅饰）展开。"}"#
                    return (Data(json.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
                if q.contains("绝佳的解决师") {
                    let json = #"{"title":"绝佳的解决师","abstract":"该剧讲述韩国顶级离婚解决师的故事，李智雅在剧中扮演离婚解决师金莎拉一角。"}"#
                    return (Data(json.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
                }
            }
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }

        let finalMerged = await ActorProfileService.backfillMissingWorkRolesFromWorkSynopses(
            into: initialMerged,
            soBaikeEntries: soBaikeBundle.tableRoleEntries,
            session: makeMockSession()
        )
        let finalByTitle = Dictionary(uniqueKeysWithValues: finalMerged.works.map { ($0.title, $0.formattedCardSubtitle) })
        XCTAssertEqual(finalByTitle["我也是花"], "剧集 · 饰 车奉善")
        XCTAssertEqual(finalByTitle["潘多拉：被操纵的乐园"], "剧集 · 饰 洪泰拉")
        XCTAssertEqual(finalByTitle["绝佳的解决师"], "剧集 · 饰 金莎拉")
        XCTAssertFalse(
            finalMerged.works.contains(where: { $0.formattedCardSubtitle.hasSuffix("· 主演") }),
            "All 8 works for 李智雅 must resolve to specific Chinese character names without any leftover blank '主演'"
        )
    }

    // MARK: - 10. All 11 Netdisks Native App Deep Links, LAN Console & CatPaw Baidu 4K MKV Loopback Fast-Path

    func testAll11NetdiskAppDeepLinksLanConsoleAndCatPawBaiduMkvPlayback() async throws {
        // 1. All 11 canonical netdisks support native App authorization launch on both iPhone & iPad
        XCTAssertEqual(NetdiskProvider.allCases.count, 11)
        for provider in NetdiskProvider.allCases {
            XCTAssertTrue(
                NetdiskService.supportsNativeAppLaunch(driveKey: provider.rawValue),
                "Netdisk \(provider.rawValue) must expose native App launch support"
            )
            let qrSample = NetdiskService.buildNativeWebAuthUrl(driveKey: provider.rawValue)
            let phoneLinks = NetdiskService.buildNativeAppDeepLinks(
                driveKey: provider.rawValue,
                qrContent: qrSample,
                isTablet: false
            )
            let padLinks = NetdiskService.buildNativeAppDeepLinks(
                driveKey: provider.rawValue,
                qrContent: qrSample,
                isTablet: true
            )
            XCTAssertFalse(phoneLinks.isEmpty, "iPhone deep links must be non-empty for \(provider.rawValue)")
            XCTAssertFalse(padLinks.isEmpty, "iPad deep links must be non-empty for \(provider.rawValue)")
        }
        XCTAssertTrue(
            NetdiskService.buildNativeAppDeepLinks(driveKey: "xunlei", qrContent: "https://auth.marco.test/xunlei").contains(where: { $0.hasPrefix("xunlei://") || $0.hasPrefix("xunleipan://") })
        )
        XCTAssertTrue(
            NetdiskService.buildNativeAppDeepLinks(driveKey: "tianyi", qrContent: "https://auth.marco.test/tianyi").contains(where: { $0.hasPrefix("cloud189://") || $0.hasPrefix("e189://") })
        )
        XCTAssertTrue(
            NetdiskService.buildNativeAppDeepLinks(driveKey: "yidong", qrContent: "https://auth.marco.test/yidong").contains(where: { $0.hasPrefix("hecaiyun://") || $0.hasPrefix("chinamobilecloud://") })
        )
        XCTAssertTrue(
            NetdiskService.buildNativeAppDeepLinks(driveKey: "pan123", qrContent: "https://auth.marco.test/pan123").contains(where: { $0.hasPrefix("pan123://") || $0.hasPrefix("123pan://") })
        )
        XCTAssertTrue(
            NetdiskService.buildNativeAppDeepLinks(driveKey: "pikpak", qrContent: "https://auth.marco.test/pikpak").contains(where: { $0.hasPrefix("pikpak://") || $0.hasPrefix("mypikpak://") })
        )
        XCTAssertTrue(
            NetdiskService.buildNativeAppDeepLinks(driveKey: "guangya", qrContent: "https://auth.marco.test/guangya").contains(where: { $0.hasPrefix("guangyapan://") || $0.hasPrefix("guangya://") })
        )

        // 2. LAN Mobile Web Console includes all 11 netdisk options + ?drive=<key> auto-focus script
        let lanHtml = LanConfigServer.buildMobileWebConsoleHtml(fullUrl: "http://127.0.0.1:8899/tok123")
        for provider in NetdiskProvider.allCases {
            XCTAssertTrue(
                lanHtml.contains("value=\"\(provider.rawValue)\""),
                "LAN mobile web console must include <option value=\"\(provider.rawValue)\">"
            )
        }
        XCTAssertTrue(lanHtml.contains("autoFocusRequestedDrive"))

        // 3. CatPaw 9280 Baidu Base64URL playToken -> mmcloud://baidu/share?... -> CloudShareClient Baidu DLNA fast-path (.mkv)
        let nestedPlayTokenObj: [String: Any] = [
            "fsId": 99_887_766,
            "name": "Proxies.2026.2160p.NF.WEB-DL.DUAL.DDP5.1.Atmos.DV.HDR.H.265.mkv",
            "uk": 55_443_322,
            "shareId": 1_122_334_455,
            "surl": "abcDEF1234567890xyz",
            "pwd": "8899",
            "tempCookie": "BAIDUID=1; BDCLND=sekey_abc123",
        ]
        let nestedPlayTokenStr = String(
            data: try JSONSerialization.data(withJSONObject: nestedPlayTokenObj),
            encoding: .utf8
        )!
        let outerTokenObj: [String: Any] = [
            "providerId": "baidu",
            "shareId": "1abcDEF1234567890xyz",
            "fileId": "99887766",
            "name": "[12.5GB]Proxies.2026.2160p.NF.WEB-DL.DUAL.DDP5.1.Atmos.DV.HDR.H.265.mkv",
            "playToken": nestedPlayTokenStr,
        ]
        let b64Token = try JSONSerialization.data(withJSONObject: outerTokenObj)
            .base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")

        let decodedMmcloud = try XCTUnwrap(
            CmsClient.decodeCatPawBase64NetdiskShareUrl("mmpaw://play?flag=%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98&id=\(b64Token)")
        )
        let decodedComps = try XCTUnwrap(URLComponents(string: decodedMmcloud))
        let qMap = Dictionary(uniqueKeysWithValues: (decodedComps.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        XCTAssertEqual(decodedComps.scheme, "mmcloud")
        XCTAssertEqual(decodedComps.host, "baidu")
        XCTAssertEqual(qMap["share_id"], "1122334455")
        XCTAssertEqual(qMap["surl"], "abcDEF1234567890xyz")
        XCTAssertEqual(qMap["uk"], "55443322")
        XCTAssertEqual(qMap["sekey"], "sekey_abc123")
        XCTAssertEqual(qMap["fid"], "99887766")
        XCTAssertEqual(qMap["pwd"], "8899")

        let tempDir = try makeTempDir(prefix: "marco_baidu_mkv_v29")
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let storage = IOSStorageManager(storageDirectory: tempDir, keychain: InMemoryKeychainStore())
        try storage.setNetdiskCredential("BDUSS=bduss_valid_v29_test_token_1234567890; STOKEN=stoken_v29", for: "baidu")

        final class LockedStringBox: @unchecked Sendable {
            private let lock = NSLock()
            private var storage = ""
            func set(_ next: String) {
                lock.lock()
                storage = next
                lock.unlock()
            }
            var value: String {
                lock.lock()
                defer { lock.unlock() }
                return storage
            }
        }
        let observedDlnaQueries = V28LockedCounter()
        let captured115ShareCode = LockedStringBox()

        V28MockURLProtocol.setHandler { req in
            let url = req.url!
            let host = url.host?.lowercased() ?? ""
            let path = url.path
            if host == "mbd.baidu.com" && path.contains("/userx/v1/info/get") {
                let json = #"{"errno":0,"data":{"fields":{"uid":"77889900"}}}"#
                return (Data(json.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if host == "pan.baidu.com" && path == "/share/list" && (url.query ?? "").contains("origin=dlna") {
                observedDlnaQueries.increment()
                let q = url.query ?? ""
                XCTAssertTrue(q.contains("shareid=1122334455"), "Baidu DLNA query must carry numeric shareid, got \(q)")
                XCTAssertTrue(q.contains("uk=55443322"), "Baidu DLNA query must carry uk, got \(q)")
                XCTAssertTrue(q.contains("fid=99887766"), "Baidu DLNA query must carry fid, got \(q)")
                let json = #"{"errno":0,"list":[{"fs_id":99887766,"server_filename":"Proxies.2026.2160p.mkv","dlink":"https://media.marco.test/baidu/Proxies.2026.2160p.mkv"}]}"#
                return (Data(json.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if host.contains("115.com") && path.contains("/share/snap") {
                let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
                let code = comps?.queryItems?.first(where: { $0.name == "share_code" })?.value ?? ""
                captured115ShareCode.set(code)
                let json = #"{"state":false,"error":"stub_stop"}"#
                return (Data(json.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            if host == "t4.marco.test" {
                let pstJson: [String: Any] = [
                    "url": "https://pan.baidu.com/api/mediadrive/stream",
                    "headers": [
                        "User-Agent": "com.android.chrome/131.0.6778.200 (Linux;Android 10) AndroidXMedia3/1.5.1",
                        "Referer": "https://pan.baidu.com/",
                        "Cookie": "BDUSS=secret_upstream_cookie_must_not_leak_to_loopback",
                    ],
                ]
                let pstB64 = try JSONSerialization.data(withJSONObject: pstJson)
                    .base64EncodedString()
                    .replacingOccurrences(of: "+", with: "-")
                    .replacingOccurrences(of: "/", with: "_")
                    .replacingOccurrences(of: "=", with: "")
                let playReply: [String: Any] = [
                    "parse": 0,
                    "url": "http://127.0.0.1:9988/spider/huban/3/proxy/baidu/u1?pst=\(pstB64)",
                    "header": [:] as [String: String],
                    "format": "",
                ]
                let data = try JSONSerialization.data(withJSONObject: playReply)
                return (data, HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: nil)!)
        }

        let mockSession = makeMockSession()
        defer { mockSession.invalidateAndCancel() }
        let shareClient = CloudShareClient(session: mockSession)
        let baiduResolved = try await shareClient.resolvePlayback(rawUrl: decodedMmcloud, storage: storage)
        XCTAssertEqual(observedDlnaQueries.value, 1, "mmcloud://baidu/share with share_id+uk+fid+sekey must hit Baidu DLNA fast-path")
        XCTAssertEqual(baiduResolved.playableUrl.absoluteString, "https://media.marco.test/baidu/Proxies.2026.2160p.mkv")
        XCTAssertEqual(baiduResolved.containerHint, "mkv")

        // Verify mmcloud://115/share?share_id=sw12345abc never mis-parses '/share' path segment as share_code="share"
        _ = try? await shareClient.listShare(
            rawUrl: "mmcloud://115/share?share_id=sw12345abc&pwd=abcd",
            cookieProvider: { _ in "UID=1; CID=2; SEID=3" }
        )
        XCTAssertEqual(captured115ShareCode.value, "sw12345abc")

        // 4. Loopback CatPaw chunk proxy URL (parse == 0, extensionless /proxy/baidu/<uuid>?pst=...) must NEVER trigger 12s webSniffer
        //    (preventing Baidu 10s scheduleDelete timer expiration!) and must extract User-Agent/Referer while stripping Cookie!
        let snifferCalls = V28LockedCounter()
        let cmsClient = CmsClient(timeoutSeconds: 4.0, session: mockSession, cloudShareClient: shareClient)
        cmsClient.setWebSniffer { _, _, _, _, _ in
            snifferCalls.increment()
            return nil
        }
        let t4Site = CmsSite(key: "t4_huban", name: "💗虎斑｜4K💗", type: 4, api: "https://t4.marco.test/vod")
        let mkvEpisode = CmsEpisode(
            name: "[12.5GB]Proxies.2026.2160p.NF.WEB-DL.DUAL.DDP5.1.Atmos.DV.HDR.H.265.mkv",
            url: "mmt4://play?flag=%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98&id=ep265"
        )
        let loopbackResolved = try await cmsClient.resolvePlayableStream(
            site: t4Site,
            lineName: "百度网盘",
            episode: mkvEpisode,
            storage: storage
        )
        XCTAssertEqual(
            snifferCalls.value,
            0,
            "Extensionless 127.0.0.1 stream proxy URL with parse==0 must skip webSniffer completely so CatPaw 10s temp transfer never expires"
        )
        XCTAssertTrue(loopbackResolved.playableUrl.absoluteString.hasPrefix("http://127.0.0.1:9988/spider/huban/3/proxy/baidu/u1?pst="))
        XCTAssertEqual(
            loopbackResolved.headers["User-Agent"],
            "com.android.chrome/131.0.6778.200 (Linux;Android 10) AndroidXMedia3/1.5.1"
        )
        XCTAssertNil(
            loopbackResolved.headers["Cookie"],
            "extractCatPawPstHeaders must never leak upstream account Cookie onto loopback requests"
        )
    }

    // MARK: - 7. WebDAV Encrypted `.netdisk.json` Sidecar 3-Way Merge, UC Dual Complement & Privacy Space Isolation

    private final class InMemoryWebDavMockTransport: WebDavTransportProtocol, @unchecked Sendable {
        private let lock = NSLock()
        private var files: [String: (body: Data, etag: String)] = [:]
        private var rev: Int = 1

        func rawBytes(for urlString: String) -> Data? {
            lock.lock()
            defer { lock.unlock() }
            return files[urlString]?.body
        }

        func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> WebDavHttpResponse {
            let key = url.absoluteString
            let upper = method.uppercased()
            lock.lock()
            defer { lock.unlock() }

            switch upper {
            case "MKCOL":
                return WebDavHttpResponse(statusCode: 201)
            case "GET":
                if let entry = files[key] {
                    return WebDavHttpResponse(statusCode: 200, headers: ["ETag": entry.etag], body: entry.body)
                }
                return WebDavHttpResponse(statusCode: 404)
            case "PUT":
                if let inm = headers.first(where: { $0.key.lowercased() == "if-none-match" })?.value,
                   inm == "*", files[key] != nil
                {
                    return WebDavHttpResponse(statusCode: 412)
                }
                if let im = headers.first(where: { $0.key.lowercased() == "if-match" })?.value,
                   let existing = files[key], existing.etag != im
                {
                    return WebDavHttpResponse(statusCode: 412)
                }
                rev += 1
                let nextEtag = "\"etag-\(rev)\""
                files[key] = (body ?? Data(), nextEtag)
                return WebDavHttpResponse(statusCode: 201, headers: ["ETag": nextEtag])
            default:
                return WebDavHttpResponse(statusCode: 405)
            }
        }
    }

    func testWebDavEncryptedNetdiskSidecarThreeWayMergeUcDualComplementAndPrivacyIsolation() async throws {
        let dirA = try makeTempDir(prefix: "marco_webdav_nd_a")
        let dirB = try makeTempDir(prefix: "marco_webdav_nd_b")
        defer {
            try? FileManager.default.removeItem(at: dirA)
            try? FileManager.default.removeItem(at: dirB)
        }

        XCTAssertEqual(
            WebDavSyncService.resolveNetdiskSidecarUrl(
                fromMainSyncUrl: "https://dav.marco.test/MarcoMovie/marco-movie-sync.json"
            )?.absoluteString,
            "https://dav.marco.test/MarcoMovie/marco-movie-sync.netdisk.json"
        )

        let transport = InMemoryWebDavMockTransport()
        let storageA = IOSStorageManager(storageDirectory: dirA, keychain: InMemoryKeychainStore())
        let storageB = IOSStorageManager(storageDirectory: dirB, keychain: InMemoryKeychainStore())

        let davCfg = WebDavConfig(
            url: "https://dav.marco.test/MarcoMovie/",
            username: "sync_user@marco.test",
            password: "StrongAppPassword#2026",
            autoSync: true,
            syncSubscriptions: true,
            syncHistory: true,
            syncDanmu: false,
            syncNetdiskCookies: true
        )
        try storageA.saveWebDavConfig(davCfg)
        try storageB.saveWebDavConfig(davCfg)

        // Device A logs into public Quark, Baidu, and UC (PC Cookie half), PLUS a Privacy Space Baidu cookie!
        try storageA.setPublicNetdiskCredential("__pus=quark_pub_secret_a_123456; __puus=puus_pub_a_123456", for: "quark")
        try storageA.setPublicNetdiskCredential("BDUSS=baidu_pub_secret_a_123456; STOKEN=stoken_pub_a", for: "baidu")
        try storageA.setPublicNetdiskCredential("__pus=uc_pc_cookie_secret_a_123456; __puus=uc_puus_a_123456", for: "uc")
        try storageA.setPrivateNetdiskCredential("BDUSS=PRIVATE_SPACE_NEVER_UPLOAD_999999; STOKEN=priv_stoken", for: "baidu")

        // Activate Privacy Space on Device A during syncNow to prove strict Outer Space isolation!
        storageA.setActiveSpace(isPrivate: true)
        let syncA = WebDavSyncService(storage: storageA, transport: transport)
        let sumA1 = try await syncA.syncNow()
        XCTAssertEqual(sumA1.netdiskSyncedCount, 3)

        // 1. Raw bytes on WebDAV must be AES-256-GCM encrypted (zero plaintext cookies or private credentials!)
        let sidecarKey = "https://dav.marco.test/MarcoMovie/marco-movie-sync.netdisk.json"
        let rawSidecar = try XCTUnwrap(transport.rawBytes(for: sidecarKey))
        let rawSidecarText = String(decoding: rawSidecar, as: UTF8.self)
        XCTAssertTrue(rawSidecarText.contains("\"cipher\":\"aes-256-gcm\""))
        XCTAssertFalse(rawSidecarText.contains("quark_pub_secret_a"), "Plaintext Quark cookie must never appear in WebDAV payload")
        XCTAssertFalse(rawSidecarText.contains("baidu_pub_secret_a"), "Plaintext Baidu cookie must never appear in WebDAV payload")
        XCTAssertFalse(rawSidecarText.contains("PRIVATE_SPACE_NEVER_UPLOAD"), "Privacy Space credential must NEVER enter WebDAV sidecar")

        // 2. Wrong WebDAV password fails closed without leaking or corrupting data
        var wrongCfg = davCfg
        wrongCfg.password = "WrongPassword!"
        XCTAssertThrowsError(
            try WebDavSyncService.openNetdiskSyncEnvelope(rawSidecar, config: wrongCfg, sidecarUrl: URL(string: sidecarKey)!)
        )

        // 3. Device B syncs with matching WebDAV credentials and receives all 3 public netdisks (zero private leak)
        let syncB = WebDavSyncService(storage: storageB, transport: transport)
        let sumB1 = try await syncB.syncNow()
        XCTAssertEqual(sumB1.netdiskSyncedCount, 3)
        XCTAssertTrue(storageB.publicNetdiskCredential(for: "quark").contains("quark_pub_secret_a_123456"))
        XCTAssertTrue(storageB.publicNetdiskCredential(for: "baidu").contains("baidu_pub_secret_a_123456"))
        XCTAssertTrue(storageB.publicNetdiskCredential(for: "uc").contains("uc_pc_cookie_secret_a_123456"))
        XCTAssertEqual(storageB.privateNetdiskCredential(for: "baidu"), "")

        // 4. Device B deliberately logs out of public Baidu AND adds UC TV OpenAPI token on a fresh UC login
        try await Task.sleep(nanoseconds: 5_000_000)
        try storageB.removePublicNetdiskCredential(for: "baidu")
        let tvOnlyUc = NetdiskService.mergeUcDualCredential(
            existing: nil,
            tvAccessToken: "uc_tv_access_b_8888",
            tvRefreshToken: "uc_tv_refresh_b_9999",
            tvDeviceId: "0123456789abcdef0123456789abcdef"
        )
        try storageB.setPublicNetdiskCredential(tvOnlyUc, for: "uc")

        let sumB2 = try await syncB.syncNow()
        XCTAssertEqual(sumB2.netdiskSyncedCount, 2, "Baidu logout tombstone leaves Quark + UC active")

        // 5. Device A syncs again: public Baidu is removed by tombstone, Privacy Space Baidu stays untouched,
        //    and UC automatically combines Device A's PC Cookie with Device B's TV Token into a complete dual credential!
        let sumA2 = try await syncA.syncNow()
        XCTAssertEqual(sumA2.netdiskSyncedCount, 2)
        XCTAssertEqual(storageA.publicNetdiskCredential(for: "baidu"), "", "Newer remote logout tombstone must clear public Baidu")
        XCTAssertTrue(
            storageA.privateNetdiskCredential(for: "baidu").contains("PRIVATE_SPACE_NEVER_UPLOAD_999999"),
            "Privacy Space Baidu credential must remain 100% untouched by public WebDAV sync"
        )
        let mergedUcOnA = NetdiskService.parseUcDualCredential(storageA.publicNetdiskCredential(for: "uc"))
        XCTAssertTrue(mergedUcOnA.hasPcCookie, "Merged UC credential must retain PC cookie half")
        XCTAssertTrue(mergedUcOnA.hasTvToken, "Merged UC credential must gain TV OpenAPI token half")
        XCTAssertTrue(mergedUcOnA.isDualReady, "Complemented UC credential across devices must become dual-ready")
    }

    // MARK: - 8. Multi-Account AI Custom Priority Ordering, Enablement & Automatic Failover

    func testMultiAccountAiCustomOrderingEnablementAndAutomaticFailover() async throws {
        let tempDir = try makeTempDir(prefix: "marco_ai_wallet_failover")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let (storage, aiService) = try makeUnlockedAi(tempDir: tempDir, session: makeMockSession())

        let card1 = AiProviderInstance(
            id: "card_primary_ds",
            name: "DeepSeek 主力",
            presetId: "deepseek",
            protocolType: .openaiCompatible,
            authMode: .apiKey,
            baseUrl: "https://ai-primary.marco.test/v1",
            model: "deepseek-chat",
            isEnabled: true
        )
        let card2Disabled = AiProviderInstance(
            id: "card_disabled_mid",
            name: "已停用备用卡",
            presetId: "openai",
            protocolType: .openaiCompatible,
            authMode: .apiKey,
            baseUrl: "https://ai-disabled.marco.test/v1",
            model: "gpt-4o-mini",
            isEnabled: false
        )
        let card3Backup = AiProviderInstance(
            id: "card_backup_or",
            name: "OpenRouter 顺位 #2",
            presetId: "openrouter",
            protocolType: .openaiCompatible,
            authMode: .apiKey,
            baseUrl: "https://ai-backup.marco.test/v1",
            model: "openrouter-auto",
            isEnabled: true
        )
        let card4Backup = AiProviderInstance(
            id: "card_backup_third",
            name: "硅基流动 顺位 #3",
            presetId: "siliconflow",
            protocolType: .openaiCompatible,
            authMode: .apiKey,
            baseUrl: "https://ai-third.marco.test/v1",
            model: "Qwen2.5-72B",
            isEnabled: true
        )

        // Custom user order: [card4Backup, card2Disabled, card3Backup, card1], while card1 is starred as primary!
        storage.saveAiProviderInstances([card4Backup, card2Disabled, card3Backup, card1])
        try storage.setAiSecret("sk-test-primary-1111111111", forProfileId: card1.id)
        try storage.setAiSecret("sk-test-disabled-2222222222", forProfileId: card2Disabled.id)
        try storage.setAiSecret("sk-test-backup3-3333333333", forProfileId: card3Backup.id)
        try storage.setAiSecret("sk-test-backup4-4444444444", forProfileId: card4Backup.id)

        var cfg = storage.aiConfig()
        cfg.enabled = true
        cfg.activeProfileId = card1.id
        storage.saveAiConfig(cfg)

        // Candidate order must try starred primary `card1` first, skip disabled `card2Disabled`,
        // then follow exact custom card order (`card4Backup` -> `card3Backup`)!
        XCTAssertEqual(
            aiService.orderedCandidateInstances().map(\.id),
            ["card_primary_ds", "card_backup_third", "card_backup_or"]
        )

        var hitHosts: [String] = []
        let hostLock = NSLock()
        V28MockURLProtocol.setHandler { req in
            let url = req.url!
            let host = url.host ?? ""
            hostLock.lock()
            hitHosts.append(host)
            hostLock.unlock()

            if host == "ai-primary.marco.test" {
                let rateLimit = Data(#"{"error":{"message":"Rate limit exceeded"}}"#.utf8)
                return (rateLimit, HTTPURLResponse(url: url, statusCode: 429, httpVersion: nil, headerFields: nil)!)
            }
            if host == "ai-third.marco.test" {
                let overload = Data(#"{"error":{"message":"Upstream overloaded"}}"#.utf8)
                return (overload, HTTPURLResponse(url: url, statusCode: 503, httpVersion: nil, headerFields: nil)!)
            }
            if host == "ai-backup.marco.test" {
                let okPayload: [String: Any] = [
                    "choices": [["message": ["content": "顺位容灾账号响应成功"]]],
                    "usage": ["prompt_tokens": 10, "completion_tokens": 8],
                ]
                let data = try JSONSerialization.data(withJSONObject: okPayload)
                return (data, HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
            }
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 500, httpVersion: nil, headerFields: nil)!)
        }

        let res = try await aiService.complete(systemPrompt: "You are concise.", userPrompt: "Hello")
        XCTAssertEqual(res.text, "顺位容灾账号响应成功")
        XCTAssertEqual(
            hitHosts,
            ["ai-primary.marco.test", "ai-third.marco.test", "ai-backup.marco.test"],
            "AiService.complete must fail over strictly in [primary -> custom card order] and completely skip disabled cards"
        )
    }

    // MARK: - 9. Pure Textless HD Poster Vision OCR Verifier, TMDB `requirePureTextless`, & Read-Only `?image_language=xx`

    func testPureTextlessPosterVisionOcrEvaluatorTmdbPureTextlessAndReadOnlyXxWebChannel() async throws {
        // 1. Deterministic TextlessPosterOcrVerifier observation matrix
        XCTAssertTrue(
            TextlessPosterOcrVerifier.evaluateObservations([], targetTitle: "庆余年").isTextless,
            "Zero OCR text boxes must pass as pure textless"
        )
        let tinyPropSign = TextlessPosterOcrVerifier.OcrTextBox(
            text: "CAFE",
            confidence: 0.88,
            minX: 0.72,
            minY: 0.76,
            width: 0.06,
            height: 0.016
        )
        XCTAssertTrue(
            TextlessPosterOcrVerifier.evaluateObservations([tinyPropSign], targetTitle: "庆余年").isTextless,
            "Tiny background scene prop sign outside ClearLogo zone must not false-reject clean key-art"
        )

        let cjkTitleBox = TextlessPosterOcrVerifier.OcrTextBox(
            text: "庆余年",
            confidence: 0.96,
            minX: 0.22,
            minY: 0.24,
            width: 0.48,
            height: 0.09
        )
        let cjkEval = TextlessPosterOcrVerifier.evaluateObservations([cjkTitleBox], targetTitle: "庆余年 第二季")
        XCTAssertFalse(cjkEval.isTextless)
        XCTAssertEqual(cjkEval.rejectionReason, "burned_in_title_match")

        let latinTitleBox = TextlessPosterOcrVerifier.OcrTextBox(
            text: "DUNE PART TWO",
            confidence: 0.94,
            minX: 0.18,
            minY: 0.20,
            width: 0.64,
            height: 0.07
        )
        let latinEval = TextlessPosterOcrVerifier.evaluateObservations(
            [latinTitleBox],
            targetTitle: "沙丘2",
            originalTitle: "Dune: Part Two"
        )
        XCTAssertFalse(latinEval.isTextless)
        XCTAssertEqual(latinEval.rejectionReason, "burned_in_title_match")

        for markerText in ["张若昀 领衔主演", "腾讯视频全网独播", "Directed by Denis Villeneuve"] {
            let billingBox = TextlessPosterOcrVerifier.OcrTextBox(
                text: markerText,
                confidence: 0.90,
                minX: 0.15,
                minY: 0.68,
                width: 0.50,
                height: 0.025
            )
            let billingEval = TextlessPosterOcrVerifier.evaluateObservations([billingBox], targetTitle: "未知剧集")
            XCTAssertFalse(billingEval.isTextless, "Poster carrying '\(markerText)' must be rejected")
            XCTAssertEqual(billingEval.rejectionReason?.hasPrefix("promo_or_billing_marker"), true)
        }

        let clearLogoZoneSlogan = TextlessPosterOcrVerifier.OcrTextBox(
            text: "风云再起",
            confidence: 0.91,
            minX: 0.28,
            minY: 0.28,
            width: 0.34,
            height: 0.036
        )
        let zoneEval = TextlessPosterOcrVerifier.evaluateObservations([clearLogoZoneSlogan], targetTitle: "少年歌行")
        XCTAssertFalse(zoneEval.isTextless)
        XCTAssertEqual(zoneEval.rejectionReason, "clearlogo_zone_cjk_typography")

        let giantSingleGlyph = TextlessPosterOcrVerifier.OcrTextBox(
            text: "镖",
            confidence: 0.93,
            minX: 0.38,
            minY: 0.36,
            width: 0.18,
            height: 0.14
        )
        let singleGlyphEval = TextlessPosterOcrVerifier.evaluateObservations([giantSingleGlyph], targetTitle: "大漠风歌")
        XCTAssertFalse(singleGlyphEval.isTextless)
        XCTAssertEqual(singleGlyphEval.rejectionReason, "giant_single_cjk_glyph")

        // 2. Live CoreGraphics + CoreText + Apple Vision OCR check (UIKit-free)
        #if canImport(CoreGraphics) && canImport(CoreText) && canImport(Vision)
        let imgW = 800
        let imgH = 1200
        if let cleanCtx = CGContext(
            data: nil,
            width: imgW,
            height: imgH,
            bitsPerComponent: 8,
            bytesPerRow: imgW * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) {
            cleanCtx.setFillColor(red: 0.09, green: 0.12, blue: 0.20, alpha: 1.0)
            cleanCtx.fill(CGRect(x: 0, y: 0, width: imgW, height: imgH))
            cleanCtx.setFillColor(red: 0.82, green: 0.52, blue: 0.20, alpha: 0.9)
            cleanCtx.fillEllipse(in: CGRect(x: 200, y: 520, width: 400, height: 400))
            if let cleanCg = cleanCtx.makeImage() {
                let cleanOk = await TextlessPosterOcrVerifier.isTextlessKeyArtAsync(
                    cgImage: cleanCg,
                    targetTitle: "沙丘2",
                    originalTitle: "Dune: Part Two"
                )
                XCTAssertTrue(cleanOk, "Clean geometric CGImage without typography must pass Vision textless verifier")
            }

            let ctFont = CTFontCreateWithName("Helvetica-Bold" as CFString, 76, nil)
            let attrs: [CFString: Any] = [
                kCTFontAttributeName: ctFont,
                kCTForegroundColorFromContextAttributeName: kCFBooleanTrue!,
            ]
            if let attrStr = CFAttributedStringCreate(kCFAllocatorDefault, "DUNE PART TWO" as CFString, attrs as CFDictionary) {
                let line = CTLineCreateWithAttributedString(attrStr)
                cleanCtx.setFillColor(red: 1.0, green: 1.0, blue: 1.0, alpha: 1.0)
                cleanCtx.textPosition = CGPoint(x: 72, y: 240)
                CTLineDraw(line, cleanCtx)
            }
            if let titledCg = cleanCtx.makeImage() {
                let titledOk = await TextlessPosterOcrVerifier.isTextlessKeyArtAsync(
                    cgImage: titledCg,
                    targetTitle: "沙丘2",
                    originalTitle: "Dune: Part Two"
                )
                XCTAssertFalse(titledOk, "CGImage with rendered title typography must be rejected by Vision textless verifier")
            }
        }
        #endif

        // 3. TMDB `requirePureTextless: true` strictly rejects zh/ja/en titled posters across standard & anime modes
        let mixedImagesJson: [String: Any] = [
            "posters": [
                [
                    "file_path": "/zh_titled_high_vote.jpg",
                    "iso_639_1": "zh",
                    "iso_3166_1": "CN",
                    "width": 2000,
                    "height": 3000,
                    "vote_average": 9.6,
                    "vote_count": 40,
                ],
                [
                    "file_path": "/ja_titled_anime.jpg",
                    "iso_639_1": "ja",
                    "width": 2000,
                    "height": 3000,
                    "vote_average": 9.4,
                    "vote_count": 32,
                ],
                [
                    "file_path": "/en_titled_poster.jpg",
                    "iso_639_1": "en",
                    "width": 2000,
                    "height": 3000,
                    "vote_average": 9.1,
                    "vote_count": 28,
                ],
                [
                    "file_path": "/pure_textless_null_1.jpg",
                    "iso_639_1": NSNull(),
                    "width": 2000,
                    "height": 3000,
                    "vote_average": 5.8,
                    "vote_count": 8,
                ],
                [
                    "file_path": "/pure_textless_xx_2.jpg",
                    "iso_639_1": "xx",
                    "width": 1600,
                    "height": 2400,
                    "vote_average": 5.4,
                    "vote_count": 4,
                ],
            ],
            "backdrops": [
                [
                    "file_path": "/zh_titled_backdrop.jpg",
                    "iso_639_1": "zh",
                    "width": 3840,
                    "height": 2160,
                    "vote_average": 9.2,
                    "vote_count": 25,
                ],
                [
                    "file_path": "/clean_textless_backdrop.jpg",
                    "iso_639_1": NSNull(),
                    "width": 3840,
                    "height": 2160,
                    "vote_average": 6.5,
                    "vote_count": 12,
                ],
            ],
        ]

        let topPureStandard = TmdbNetworkCoordinator.selectTopTextlessKeyArtPaths(
            fromImagesJson: mixedImagesJson,
            preferPortrait: true,
            requirePureTextless: true,
            preferAnime: false,
            limit: 4
        )
        XCTAssertEqual(
            topPureStandard,
            ["/pure_textless_null_1.jpg", "/pure_textless_xx_2.jpg"],
            "requirePureTextless must return ONLY null/xx textless posters and never include zh/ja/en titled posters"
        )

        let topPureAnime = TmdbNetworkCoordinator.selectTopTextlessKeyArtPaths(
            fromImagesJson: mixedImagesJson,
            preferPortrait: true,
            requirePureTextless: true,
            preferAnime: true,
            limit: 4
        )
        XCTAssertEqual(
            topPureAnime,
            ["/pure_textless_null_1.jpg", "/pure_textless_xx_2.jpg"],
            "Even when preferAnime == true, requirePureTextless must strictly exclude zh/ja titled anime covers"
        )

        let topPureLandscape = TmdbNetworkCoordinator.selectTopTextlessKeyArtPaths(
            fromImagesJson: mixedImagesJson,
            preferPortrait: false,
            requirePureTextless: true,
            targetAspectRatio: 16.0 / 9.0,
            limit: 4
        )
        XCTAssertEqual(topPureLandscape, ["/clean_textless_backdrop.jpg"])

        let titledOnlyJson: [String: Any] = [
            "posters": [
                [
                    "file_path": "/only_zh_titled.jpg",
                    "iso_639_1": "zh",
                    "width": 2000,
                    "height": 3000,
                    "vote_average": 8.8,
                    "vote_count": 15,
                ],
            ],
        ]
        XCTAssertNil(
            TmdbNetworkCoordinator.selectBestTextlessKeyArtPath(
                fromImagesJson: titledOnlyJson,
                preferPortrait: true,
                requirePureTextless: true
            ),
            "When TMDB only has language-tagged titled posters, requirePureTextless must return nil so clean backdrop/textless channels rescue"
        )

        // 4. Keyless TMDB web HTML parser: untagged localized `/images/posters` vs `?image_language=xx`
        let localizedHtml = """
        <ul class="images posters">
          <li class="card">
            <a href="https://image.tmdb.org/t/p/original/untagged_localized_zh.jpg"></a>
            <div class="info"><span>2000x3000</span></div>
          </li>
          <li class="card">
            <a href="https://image.tmdb.org/t/p/original/explicit_no_language.jpg"></a>
            <div class="info"><span>2000x3000</span><span>无语言</span></div>
          </li>
        </ul>
        """
        let parsedLocalized = TmdbNetworkCoordinator.parseReadOnlyTmdbImagesPage(
            html: localizedHtml,
            kind: "posters",
            forceTextlessLanguage: false,
            defaultIso639WhenUntagged: "zh"
        )
        XCTAssertEqual(parsedLocalized.count, 2)
        XCTAssertEqual(
            parsedLocalized[0]["iso_639_1"] as? String,
            "zh",
            "Untagged cards on default localized /images/posters page must inherit defaultIso639WhenUntagged ('zh') instead of masquerading as textless"
        )
        XCTAssertTrue(
            parsedLocalized[1]["iso_639_1"] is NSNull,
            "Cards explicitly labeled '无语言' / 'No Language' must remain NSNull() pure textless"
        )

        let xxTabHtml = """
        <ul class="images posters">
          <li class="card">
            <a href="https://image.tmdb.org/t/p/original/xx_tab_clean_poster.jpg"></a>
            <div class="info"><span>2000x3000</span></div>
          </li>
        </ul>
        """
        let parsedXxTab = TmdbNetworkCoordinator.parseReadOnlyTmdbImagesPage(
            html: xxTabHtml,
            kind: "posters",
            forceTextlessLanguage: true
        )
        XCTAssertEqual(parsedXxTab.count, 1)
        XCTAssertTrue(
            parsedXxTab[0]["iso_639_1"] is NSNull,
            "Cards fetched from ?image_language=xx tab with forceTextlessLanguage: true must always be tagged NSNull() pure textless"
        )
    }
}


