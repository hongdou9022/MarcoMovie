// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoIOSCore

// MARK: - Deterministic CatPaw Mock Transport & URLProtocol

private final class CatpawReliabilityLockedBox<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var storage: T

    init(_ value: T) {
        self.storage = value
    }

    var value: T {
        lock.lock()
        defer { lock.unlock() }
        return storage
    }

    @discardableResult
    func withLock<R>(_ body: (inout T) -> R) -> R {
        lock.lock()
        defer { lock.unlock() }
        return body(&storage)
    }
}

private struct CatpawReliabilityMockReply: Sendable {
    let statusCode: Int
    let body: Data
    let contentType: String

    static func json(_ obj: Any, statusCode: Int = 200) -> CatpawReliabilityMockReply {
        let data = (try? JSONSerialization.data(withJSONObject: obj)) ?? Data("{}".utf8)
        return CatpawReliabilityMockReply(
            statusCode: statusCode,
            body: data,
            contentType: "application/json; charset=utf-8"
        )
    }
}

private final class CatpawReliabilityMockURLProtocol: URLProtocol, @unchecked Sendable {
    typealias Handler = @Sendable (URLRequest) -> CatpawReliabilityMockReply

    private static let lock = NSLock()
    private static var activeHandler: Handler?

    static func setHandler(_ handler: Handler?) {
        lock.lock()
        activeHandler = handler
        lock.unlock()
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        Self.lock.lock()
        let handler = Self.activeHandler
        Self.lock.unlock()

        guard let handler = handler, let url = request.url else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }

        let reply = handler(request)
        let resp = HTTPURLResponse(
            url: url,
            statusCode: reply.statusCode,
            httpVersion: "HTTP/1.1",
            headerFields: ["Content-Type": reply.contentType]
        )!
        client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: reply.body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

private final class CatpawReliabilityMockTransport: CatpawNativeBridgeTransport, @unchecked Sendable {
    let port: Int
    let secret: String
    private let lock = NSLock()
    private var startedFlag = false

    init(port: Int = 19621, secret: String = String(repeating: "d", count: 64)) {
        self.port = port
        self.secret = secret
    }

    var isAvailable: Bool { true }

    func start(root: String, script: String, ready: String) throws {
        lock.lock()
        startedFlag = true
        lock.unlock()
        let payload: [String: Any] = ["port": port, "secret": secret, "seq": 1]
        let data = try JSONSerialization.data(withJSONObject: payload)
        try data.write(to: URL(fileURLWithPath: ready), options: .atomic)
    }

    func status() -> (started: Bool, exited: Bool) {
        lock.lock()
        defer { lock.unlock() }
        return (startedFlag, false)
    }
}

// MARK: - Adversarial Tests

final class SitePickerFastIndexAndCatpawReliabilityTests: XCTestCase {
    private var tempRoot: URL!

    override func setUpWithError() throws {
        try super.setUpWithError()
        tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("MarcoSitePickerCatpawTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
        CatpawReliabilityMockURLProtocol.setHandler(nil)
    }

    override func tearDownWithError() throws {
        CatpawReliabilityMockURLProtocol.setHandler(nil)
        if let root = tempRoot {
            try? FileManager.default.removeItem(at: root)
        }
        try super.tearDownWithError()
    }

    private func makeMockSession() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [CatpawReliabilityMockURLProtocol.self]
        return URLSession(configuration: cfg)
    }

    // MARK: - 1. SitePickerRemovedIndex Parity & 2000-Site Scale Performance

    func testSitePickerRemovedIndexParityAnd2000SitePerformance() {
        var sites: [CmsSite] = []
        var owners: [SiteOwnershipRecord] = []
        sites.reserveCapacity(2000)
        owners.reserveCapacity(2000)

        for i in 0..<2000 {
            let subId = "sub_\(i % 10)"
            let rawKey = "site_\(i)"
            let canonical = CmsSite.canonicalScopedKey(rawKey: rawKey, subscriptionId: subId)
            let api = "https://api.marco.test/v\(i % 50)/spider"
            let site = CmsSite(
                key: canonical,
                rawKey: rawKey,
                originalKey: "orig_\(i)",
                originalApi: "https://origin.marco.test/s/\(i)",
                name: "片源 \(i) 蓝光4K",
                type: 3,
                api: api,
                group: "分组\(i % 12)",
                subscriptionId: subId
            )
            sites.append(site)
            owners.append(SiteOwnershipRecord(
                canonicalKey: canonical,
                rawKey: rawKey,
                subscriptionId: subId,
                subscriptionName: "订阅\(i % 10)",
                siteName: site.name,
                isEnabled: i % 3 != 0,
                isPrivate: false,
                isSupported: true
            ))
        }

        // Build 500 adversarial removed keys covering every identity encoding + malformed inputs
        var removedKeys: [String] = []
        removedKeys.reserveCapacity(520)
        for i in stride(from: 0, to: 1500, by: 3) {
            let subId = "sub_\(i % 10)"
            let rawKey = "site_\(i)"
            let canonical = CmsSite.canonicalScopedKey(rawKey: rawKey, subscriptionId: subId)
            switch (i / 3) % 6 {
            case 0:
                // JSON 3-tuple with escaped forward slashes (`\/`)
                removedKeys.append("[\"\(subId)\",\"orig_\(i)\",\"https:\\/\\/origin.marco.test\\/s\\/\(i)\"]")
            case 1:
                // Wildcard empty subId tuple matching any subscription
                removedKeys.append("[\"\",\"\(rawKey)\",\"https://origin.marco.test/s/\(i)\"]")
            case 2:
                // Wildcard empty api tuple
                removedKeys.append("[\"\(subId)\",\"\(rawKey)\",\"\"]")
            case 3:
                // Canonical scoped key
                removedKeys.append(canonical)
            case 4:
                // Legacy suffixed key (`rawKey_subId`)
                removedKeys.append("\(rawKey)_\(subId)")
            default:
                // Exact raw key
                removedKeys.append(rawKey)
            }
        }
        // Inject adversarial malformed / empty / wrong-arity entries
        removedKeys.append(contentsOf: [
            "",
            "   \n\t ",
            "[broken_json",
            "[]",
            "[\"only\",\"two\"]",
            "[\"one\",\"two\",\"three\",\"four\"]",
            "[1,2,3]",
            "{\"key\":\"not_an_array\"}",
        ])

        // Reference O(N*M) matcher for exact parity verification
        let removedSet = Set(removedKeys.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })
        let parsedTuples: [(subId: String, siteKey: String, api: String)] = removedSet.compactMap { raw in
            guard raw.hasPrefix("["),
                  let data = raw.data(using: .utf8),
                  let arr = (try? JSONSerialization.jsonObject(with: data)) as? [String],
                  arr.count == 3
            else { return nil }
            return (arr[0], arr[1], arr[2])
        }

        func naiveContainsSite(_ site: CmsSite) -> Bool {
            let ids = IOSStorageManager.sitePickerIdentities(for: site)
            if ids.contains(where: { removedSet.contains($0) }) { return true }
            let subId = site.subscriptionId
            let keys: Set<String> = Set([
                site.key, site.rawKey, site.sourceKey,
                subId.isEmpty ? "" : "\(site.rawKey)_\(subId)",
                subId.isEmpty ? "" : "\(site.sourceKey)_\(subId)",
            ].filter { !$0.isEmpty })
            return parsedTuples.contains { tuple in
                (tuple.subId.isEmpty || tuple.subId == subId)
                    && keys.contains(tuple.siteKey)
                    && (tuple.api.isEmpty || tuple.api == site.sourceApi || tuple.api == site.api)
            }
        }

        func naiveContainsOwner(_ owner: SiteOwnershipRecord) -> Bool {
            let scoped = owner.subscriptionId.isEmpty ? "" : CmsSite.canonicalScopedKey(rawKey: owner.rawKey, subscriptionId: owner.subscriptionId)
            let suffixed = owner.subscriptionId.isEmpty ? "" : "\(owner.rawKey)_\(owner.subscriptionId)"
            if removedSet.contains(owner.canonicalKey) || removedSet.contains(owner.rawKey)
                || (!scoped.isEmpty && removedSet.contains(scoped))
                || (!suffixed.isEmpty && removedSet.contains(suffixed))
            {
                return true
            }
            let ownerKeys = Set([owner.canonicalKey, owner.rawKey, suffixed].filter { !$0.isEmpty })
            return parsedTuples.contains { tuple in
                (tuple.subId.isEmpty || tuple.subId == owner.subscriptionId) && ownerKeys.contains(tuple.siteKey)
            }
        }

        let start = CFAbsoluteTimeGetCurrent()
        let index = SitePickerRemovedIndex(removedKeys: removedKeys)
        var siteMatchCount = 0
        var ownerMatchCount = 0
        for site in sites {
            if index.contains(site: site) { siteMatchCount += 1 }
        }
        for owner in owners {
            if index.contains(owner: owner) { ownerMatchCount += 1 }
        }
        let elapsed = CFAbsoluteTimeGetCurrent() - start

        XCTAssertLessThan(
            elapsed,
            0.25,
            "Building SitePickerRemovedIndex + 4000 lookups must finish well under 250ms (took \(elapsed)s)"
        )
        XCTAssertEqual(siteMatchCount, 500, "Expected exactly 500 removed sites out of 2000")
        XCTAssertGreaterThan(ownerMatchCount, 400, "Expected removed owners to match removed keys")

        // Full 100% parity verification across all 2000 sites & 2000 owners
        for site in sites {
            XCTAssertEqual(
                index.contains(site: site),
                naiveContainsSite(site),
                "SitePickerRemovedIndex.contains(site:) diverged for site \(site.key)"
            )
        }
        for owner in owners {
            XCTAssertEqual(
                index.contains(owner: owner),
                naiveContainsOwner(owner),
                "SitePickerRemovedIndex.contains(owner:) diverged for owner \(owner.canonicalKey)"
            )
        }

        // Unmatched site & owner must return false
        let untouched = sites[1999]
        XCTAssertFalse(index.contains(site: untouched))
        XCTAssertFalse(index.contains(owner: owners[1999]))
    }

    // MARK: - 2. SitePickerHiddenIndex Parity & 2000-Owner Scale Performance

    func testSitePickerHiddenIndexParityAnd2000OwnerPerformance() {
        var owners: [SiteOwnershipRecord] = []
        owners.reserveCapacity(2000)
        for i in 0..<2000 {
            let subId = "sub_\(i % 8)"
            let rawKey = "hidden_site_\(i)"
            let canonical = CmsSite.canonicalScopedKey(rawKey: rawKey, subscriptionId: subId)
            owners.append(SiteOwnershipRecord(
                canonicalKey: canonical,
                rawKey: rawKey,
                subscriptionId: subId,
                subscriptionName: "订阅\(i % 8)",
                siteName: "隐藏源 \(i)",
                isEnabled: false,
                isPrivate: false,
                isSupported: true
            ))
        }

        var overrides: [String: SiteOverride] = [:]
        overrides.reserveCapacity(510)
        for i in stride(from: 0, to: 1500, by: 3) {
            let subId = "sub_\(i % 8)"
            let rawKey = "hidden_site_\(i)"
            let canonical = CmsSite.canonicalScopedKey(rawKey: rawKey, subscriptionId: subId)
            let ov = SiteOverride(hidden: true)
            switch i % 5 {
            case 0:
                overrides["[\"\(subId)\",\"\(rawKey)\",\"https:\\/\\/cdn.test\\/api\"]"] = ov
            case 1:
                overrides["[\"\",\"\(rawKey)\",\"https://cdn.test/api\"]"] = ov
            case 2:
                overrides[canonical] = ov
            case 3:
                overrides["\(rawKey)_\(subId)"] = ov
            default:
                overrides[rawKey] = ov
            }
        }
        overrides["[malformed"] = SiteOverride(hidden: true)
        overrides["[\"short\"]"] = SiteOverride(hidden: true)

        func naiveMatchingHiddenKeys(for owner: SiteOwnershipRecord) -> Set<String> {
            let scoped = CmsSite.canonicalScopedKey(rawKey: owner.rawKey, subscriptionId: owner.subscriptionId)
            let suffixed = "\(owner.rawKey)_\(owner.subscriptionId)"
            var result = Set<String>()
            for rawKey in overrides.keys {
                let clean = rawKey.trimmingCharacters(in: .whitespacesAndNewlines)
                if clean == owner.canonicalKey || clean == owner.rawKey || clean == scoped || clean == suffixed {
                    result.insert(rawKey)
                    continue
                }
                if clean.hasPrefix("["),
                   let data = clean.data(using: .utf8),
                   let arr = (try? JSONSerialization.jsonObject(with: data)) as? [String],
                   arr.count == 3,
                   (arr[0].isEmpty || arr[0] == owner.subscriptionId),
                   (arr[1] == owner.canonicalKey || arr[1] == owner.rawKey || arr[1] == suffixed)
                {
                    result.insert(rawKey)
                }
            }
            return result
        }

        let start = CFAbsoluteTimeGetCurrent()
        let hiddenIndex = SitePickerHiddenIndex(hiddenOverrides: overrides)
        var totalHits = 0
        for owner in owners {
            totalHits += hiddenIndex.matchingHiddenKeys(for: owner).count
        }
        let elapsed = CFAbsoluteTimeGetCurrent() - start

        XCTAssertLessThan(
            elapsed,
            0.25,
            "SitePickerHiddenIndex build + 2000 lookups must finish well under 250ms (took \(elapsed)s)"
        )
        XCTAssertEqual(totalHits, 500)

        for owner in owners {
            XCTAssertEqual(
                Set(hiddenIndex.matchingHiddenKeys(for: owner)),
                naiveMatchingHiddenKeys(for: owner),
                "SitePickerHiddenIndex diverged for owner \(owner.canonicalKey)"
            )
        }
    }

    // MARK: - 3. Multi-Token CJK & Latin Search Matcher + Config Version Monotonicity

    func testSitePickerSearchMatcherAndConfigVersionMonotonicity() throws {
        XCTAssertEqual(SitePickerSearchMatcher.normalizedTokens(for: "   \n\t  "), [])
        XCTAssertEqual(
            SitePickerSearchMatcher.normalizedTokens(for: "  豆瓣   4K  Quark  "),
            ["豆瓣", "4k", "quark"]
        )

        let haystack = SitePickerSearchMatcher.buildHaystack([
            "玩偶哥哥 4K",
            "wogg_quark_site",
            "网盘分组",
            "https://wogg.marco.test/vod",
        ])
        XCTAssertTrue(SitePickerSearchMatcher.matches(haystackLower: haystack, tokens: []))
        XCTAssertTrue(SitePickerSearchMatcher.matches(haystackLower: haystack, tokens: ["玩偶", "4k", "网盘"]))
        XCTAssertTrue(SitePickerSearchMatcher.matches(haystackLower: haystack, tokens: ["WOGG".lowercased(), "marco"]))
        XCTAssertFalse(SitePickerSearchMatcher.matches(haystackLower: haystack, tokens: ["玩偶", "不存在"]))
        // Unit separator `\u{1F}` prevents accidental cross-field token concatenation
        XCTAssertFalse(SitePickerSearchMatcher.matches(haystackLower: haystack, tokens: ["4kwogg"]))

        let storageDir = tempRoot.appendingPathComponent("storage", isDirectory: true)
        try FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        let storage = IOSStorageManager(storageDirectory: storageDir, keychain: InMemoryKeychainStore())
        let v0 = storage.currentConfigVersion
        storage.saveSiteOverrides(["site_a": SiteOverride(hidden: true)])
        let v1 = storage.currentConfigVersion
        XCTAssertGreaterThan(v1, v0, "Mutating site overrides must monotonically increment currentConfigVersion")
        storage.savePickerRemovedSites(["site_a"])
        let v2 = storage.currentConfigVersion
        XCTAssertGreaterThan(v2, v1, "Mutating removed sites must monotonically increment currentConfigVersion")
    }

    // MARK: - 4. CatPaw 9280 Reliability: Timeouts, 503 Reason Formatting & Single Retry on bundle_timeout

    func testCatpawTimeoutsErrorFormattingAnd503BundleTimeoutSingleRetry() async throws {
        XCTAssertGreaterThanOrEqual(
            CmsClient.catpawInstallTimeoutSeconds,
            60.0,
            "CmsClient.catpawInstallTimeoutSeconds must allow >= 60s for remote-bootstrapping CatPaw bundles"
        )
        XCTAssertGreaterThanOrEqual(
            ChecksumSource.companionConfigProbeTimeoutSeconds,
            5.0,
            "ChecksumSource.companionConfigProbeTimeoutSeconds must allow >= 5s on slow mobile links"
        )

        // Verify allowlisted 503 reason formatting (never strips HTTP status code, always actionable)
        let timeoutMsg = CatpawSourceHost.formatHttpStatusError(
            statusCode: 503,
            responseBody: Data(#"{"error":"source_runtime_unavailable","reason":"bundle_timeout"}"#.utf8)
        )
        XCTAssertTrue(timeoutMsg.contains("CatPaw 接口返回 HTTP 503"))
        XCTAssertTrue(timeoutMsg.contains("启动超时"))

        let startFailedMsg = CatpawSourceHost.formatHttpStatusError(
            statusCode: 503,
            responseBody: Data(#"{"error":"source_runtime_unavailable","reason":"bundle_start_failed"}"#.utf8)
        )
        XCTAssertTrue(startFailedMsg.contains("CatPaw 接口返回 HTTP 503"))
        XCTAssertTrue(startFailedMsg.contains("初始化失败"))

        let exitedMsg = CatpawSourceHost.formatHttpStatusError(
            statusCode: 503,
            responseBody: Data(#"{"error":"source_runtime_unavailable","reason":"bundle_exited"}"#.utf8)
        )
        XCTAssertTrue(exitedMsg.contains("意外退出"))

        let queueMsg = CatpawSourceHost.formatHttpStatusError(
            statusCode: 503,
            responseBody: Data(#"{"error":"source_runtime_unavailable","reason":"runtime_queue_timeout"}"#.utf8)
        )
        XCTAssertTrue(queueMsg.contains("并发已满"))

        let limitMsg = CatpawSourceHost.formatHttpStatusError(
            statusCode: 503,
            responseBody: Data(#"{"error":"source_runtime_unavailable","reason":"runtime_limit"}"#.utf8)
        )
        XCTAssertTrue(limitMsg.contains("并发已满"))

        XCTAssertEqual(
            CatpawSourceHost.formatHttpStatusError(statusCode: 503, responseBody: Data("not-json".utf8)),
            "CatPaw 接口返回 HTTP 503"
        )
        XCTAssertEqual(
            CatpawSourceHost.formatHttpStatusError(statusCode: 503, responseBody: Data()),
            "CatPaw 接口返回 HTTP 503"
        )

        // Minimal CatPaw bundle matching `CatpawSourceHost.isBundle`
        let sampleBundle = """
        'use strict';
        // catpaw-shell remote bootstrap fixture
        async function start() {
            const s = global.catServerFactory((req, res) => { res.end('ok'); });
            s.listen(3000, '127.0.0.1');
        }
        module.exports = { start };
        """
        XCTAssertTrue(CatpawSourceHost.isBundle(sampleBundle))

        // Case A: Attempt 1 returns HTTP 503 bundle_timeout -> installBundle retries ONCE and succeeds on Attempt 2
        let t4AttemptsA = CatpawReliabilityLockedBox<Int>(0)
        CatpawReliabilityMockURLProtocol.setHandler { req in
            let path = req.url?.path ?? ""
            if path.hasSuffix("/health") {
                return .json(["ok": true], statusCode: 200)
            }
            if path.hasSuffix("/t4") {
                let n = t4AttemptsA.withLock { c -> Int in
                    c += 1
                    return c
                }
                if n == 1 {
                    return .json(
                        ["error": "source_runtime_unavailable", "reason": "bundle_timeout"],
                        statusCode: 503
                    )
                }
                return .json([
                    "sites": [
                        [
                            "key": "k9280_demo",
                            "name": "9280 影视测试",
                            "type": 4,
                            "api": "/api/spider/k9280_demo/0",
                        ]
                    ]
                ], statusCode: 200)
            }
            return .json(["error": "not_found"], statusCode: 404)
        }

        let hostRootA = tempRoot.appendingPathComponent("catpaw_retry_ok", isDirectory: true)
        let hostA = CatpawSourceHost(
            transport: CatpawReliabilityMockTransport(port: 19621),
            rootDirectory: hostRootA,
            session: makeMockSession()
        )
        let normalizedT4 = try await hostA.installBundle(
            code: sampleBundle,
            sourceUrl: nil,
            companionConfigCode: nil,
            storage: nil,
            installTimeoutSeconds: 65.0
        )
        XCTAssertEqual(t4AttemptsA.value, 2, "installBundle must retry /t4 exactly once after HTTP 503 bundle_timeout")
        let t4Json = try XCTUnwrap(
            try JSONSerialization.jsonObject(with: Data(normalizedT4.utf8)) as? [String: Any],
            "Expected valid JSON object from installBundle"
        )
        let t4Sites = try XCTUnwrap(t4Json["sites"] as? [[String: Any]])
        XCTAssertEqual(t4Sites.count, 1)
        XCTAssertEqual(t4Sites.first?["key"] as? String, "paw_k9280_demo")
        let normalizedApi = (t4Sites.first?["api"] as? String) ?? ""
        XCTAssertTrue(
            normalizedApi.hasPrefix("catpaw://") && normalizedApi.hasSuffix("/api/spider/k9280_demo/0"),
            "Expected durable catpaw:// API URL, got '\(normalizedApi)'"
        )

        // Case B: Non-timeout HTTP 503 (bundle_start_failed) must fail fast without blind retry
        let t4AttemptsB = CatpawReliabilityLockedBox<Int>(0)
        CatpawReliabilityMockURLProtocol.setHandler { req in
            let path = req.url?.path ?? ""
            if path.hasSuffix("/health") {
                return .json(["ok": true], statusCode: 200)
            }
            if path.hasSuffix("/t4") {
                t4AttemptsB.withLock { $0 += 1 }
                return .json(
                    ["error": "source_runtime_unavailable", "reason": "bundle_start_failed"],
                    statusCode: 503
                )
            }
            return .json(["error": "not_found"], statusCode: 404)
        }

        let hostRootB = tempRoot.appendingPathComponent("catpaw_fail_fast", isDirectory: true)
        let hostB = CatpawSourceHost(
            transport: CatpawReliabilityMockTransport(port: 19622),
            rootDirectory: hostRootB,
            session: makeMockSession()
        )
        do {
            _ = try await hostB.installBundle(
                code: sampleBundle,
                sourceUrl: nil,
                companionConfigCode: nil,
                storage: nil,
                installTimeoutSeconds: 65.0
            )
            XCTFail("Expected installBundle to fail on bundle_start_failed")
        } catch let err as MarcoError {
            guard case .scriptExecutionFailed(let msg) = err else {
                return XCTFail("Unexpected MarcoError case: \(err)")
            }
            XCTAssertTrue(msg.contains("HTTP 503"))
            XCTAssertTrue(msg.contains("初始化失败"))
        }
        XCTAssertEqual(
            t4AttemptsB.value,
            1,
            "installBundle must NOT blindly retry non-timeout bundle_start_failed HTTP 503"
        )
    }

    // MARK: - 5. Obfuscated CatPaw Bundle Detection & Sanitized HTTP Error Surfacing

    func testCatpawObfuscatedBundleDetectionAndHttpErrorMessageSurfacing() {
        let obfuscatedExportsBundle = """
        'use strict';
        const SITES = [{ key: 'demo', name: 'Demo' }];
        const HANDLERS = {};
        async function start(config) { return { server: null }; }
        async function stop() {}
        module['expor'+'ts']={'start':start,'stop':stop,'_test':{'SITES':SITES,'HANDLERS':HANDLERS}};
        """
        XCTAssertTrue(
            CatpawSourceHost.isBundle(obfuscatedExportsBundle),
            "CatpawSourceHost.isBundle must recognize obfuscated module['expor'+'ts'] CatPaw bundles"
        )

        let asyncStartStopBundle = """
        'use strict';
        async function start(opts) { return opts; }
        async function stop() { return true; }
        Object.assign(exports, { start, stop });
        """
        XCTAssertTrue(
            CatpawSourceHost.isBundle(asyncStartStopBundle),
            "CatpawSourceHost.isBundle must recognize async function start + stop CatPaw bundles"
        )

        let drpyRuleScript = """
        var rule = {
            title: 'DemoSite',
            host: 'https://demo.marco.test',
            url: '/list/fyclass/fypage.html'
        };
        """
        XCTAssertFalse(
            CatpawSourceHost.isBundle(drpyRuleScript),
            "Plain DRPY rule scripts must NOT be misclassified as CatPaw bundles"
        )

        let companionConfig = """
        export default {
            quark: { cookie: '' },
            site: { name: 'Demo' }
        };
        """
        XCTAssertFalse(
            CatpawSourceHost.isBundle(companionConfig),
            "index.config.js companion configs must NOT be misclassified as CatPaw bundles"
        )

        // HTTP 500 JSON message surfacing (e.g. expired Quark cookie from wexfnw spider /play)
        let errBody = Data("{\"code\":500,\"message\":\"夸克 Cookie 已失效，请重新登录\"}".utf8)
        let formatted500 = CatpawSourceHost.formatHttpStatusError(statusCode: 500, responseBody: errBody)
        XCTAssertTrue(formatted500.contains("HTTP 500"), "Expected HTTP 500 in '\(formatted500)'")
        XCTAssertTrue(
            formatted500.contains("夸克 Cookie 已失效，请重新登录"),
            "Expected upstream JSON message surfaced in '\(formatted500)'"
        )
    }

    // MARK: - 6. CatPaw Base64 JSON Netdisk Play-Token Fallback Decoding

    func testCatPawBase64NetdiskShareTokenDecodingAndFallbackResolution() throws {
        func encodeB64(_ dict: [String: Any], urlSafeNoPad: Bool = false) throws -> String {
            let data = try JSONSerialization.data(withJSONObject: dict)
            var b64 = data.base64EncodedString()
            if urlSafeNoPad {
                b64 = b64
                    .replacingOccurrences(of: "+", with: "-")
                    .replacingOccurrences(of: "/", with: "_")
                    .replacingOccurrences(of: "=", with: "")
            }
            return b64
        }

        let quarkToken = try encodeB64([
            "providerId": "quark",
            "shareId": "abc123456789",
            "fileId": "fid_998877",
            "passCode": "8899",
        ])
        let decodedQuark = try XCTUnwrap(CmsClient.decodeCatPawBase64NetdiskShareUrl(quarkToken))
        XCTAssertTrue(decodedQuark.hasPrefix("mmcloud://quark/share?"), "Unexpected decoded quark URI: \(decodedQuark)")
        XCTAssertTrue(decodedQuark.contains("share_id=abc123456789"))
        XCTAssertTrue(decodedQuark.contains("fid=fid_998877"))
        XCTAssertTrue(decodedQuark.contains("pwd=8899"))

        // Verify resolveNetdiskFallbackTarget picks up the Base64 token when spider /play fails or returns empty URL
        let fallbackTarget = CmsClient.resolveNetdiskFallbackTarget(
            returnedUrl: nil,
            originalUrl: quarkToken,
            episodeUrl: quarkToken,
            lineName: "夸克4K"
        )
        XCTAssertEqual(fallbackTarget, decodedQuark)

        // URL-safe unpadded Base64 + provider alias mapping + nested playToken JSON
        let nestedPlayToken = String(
            data: try JSONSerialization.data(withJSONObject: [
                "shareCode": "t189_code_01",
                "fileId": "f189_001",
                "sharePwd": "abcd",
            ]),
            encoding: .utf8
        )!
        let pan189Token = try encodeB64([
            "providerId": "pan189",
            "playToken": nestedPlayToken,
        ], urlSafeNoPad: true)
        let decodedTianyi = try XCTUnwrap(CmsClient.decodeCatPawBase64NetdiskShareUrl(pan189Token))
        XCTAssertTrue(decodedTianyi.hasPrefix("mmcloud://tianyi/share?"), "Expected pan189 -> tianyi, got \(decodedTianyi)")
        XCTAssertTrue(decodedTianyi.contains("share_id=t189_code_01"))
        XCTAssertTrue(decodedTianyi.contains("fid=f189_001"))
        XCTAssertTrue(decodedTianyi.contains("pwd=abcd"))

        // Additional wexfnw provider aliases: pan115 -> 115, new139 -> yidong, thunder -> xunlei
        for (alias, expectedHost) in [("pan115", "115"), ("new139", "yidong"), ("thunder", "xunlei"), ("pan123", "pan123")] {
            let tok = try encodeB64(["providerId": alias, "shareId": "s_\(alias)", "fileId": "f_\(alias)"])
            let decoded = try XCTUnwrap(CmsClient.decodeCatPawBase64NetdiskShareUrl(tok))
            XCTAssertTrue(
                decoded.hasPrefix("mmcloud://\(expectedHost)/share?"),
                "Expected \(alias) -> mmcloud://\(expectedHost)/share?, got \(decoded)"
            )
        }

        // Negative cases: ordinary HTTP URLs, short strings, unknown providers, and invalid Base64 return nil
        XCTAssertNil(CmsClient.decodeCatPawBase64NetdiskShareUrl("https://stream.marco.test/video.m3u8"))
        XCTAssertNil(CmsClient.decodeCatPawBase64NetdiskShareUrl("not_base64!!!"))
        let unknownProviderTok = try encodeB64(["providerId": "unknown_pan", "shareId": "xyz123"])
        XCTAssertNil(CmsClient.decodeCatPawBase64NetdiskShareUrl(unknownProviderTok))
    }

    // MARK: - 6. Non-ASCII Media URLs, Gzip/Query HLS Proxy, Geo-Block Diagnostics & Tier 4 Direct libmpv

    func testNonAsciiMediaUrlPercentEncodingAndPresignedEscapePreservation() throws {
        // 1. Chinese episode directory (`第01集`) must ALWAYS be percent-encoded deterministically on every iOS version
        let rawChineseHls = "https://cdn.marco.test/video/drama/第01集/index.m3u8"
        let normalizedChinese = CmsParser.normalizeUrl(rawChineseHls)
        XCTAssertEqual(
            normalizedChinese,
            "https://cdn.marco.test/video/drama/%E7%AC%AC01%E9%9B%86/index.m3u8",
            "CmsParser.normalizeUrl must percent-encode non-ASCII UTF-8 segments even when iOS 17+ URL(string:) accepts them"
        )
        XCTAssertNotNil(URLComponents(string: normalizedChinese), "Normalized URL must parse cleanly in URLComponents")
        // Idempotency: re-normalizing must never double-encode `%E7`
        XCTAssertEqual(CmsParser.normalizeUrl(normalizedChinese), normalizedChinese)

        // 2. Relative resolution against a Chinese base path and Chinese segment name
        let resolvedSeg = CmsParser.resolveUrl(base: rawChineseHls, relative: "分片 01.ts")
        XCTAssertEqual(
            resolvedSeg,
            "https://cdn.marco.test/video/drama/%E7%AC%AC01%E9%9B%86/%E5%88%86%E7%89%87%2001.ts"
        )

        // 3. Pre-signed object-storage query escapes (`%3B`, `%20`, `%2A`, `%25E9`) must stay untouched bit-for-bit
        let presigned = "https://eos.marco.test/e86e334f08754001b676?response-content-disposition=attachment%3B%20filename%2A%3DUTF-8%27%27%25E9%25A1%25B6.mp4&X-Amz-Signature=441f87a3"
        XCTAssertEqual(CmsParser.normalizeUrl(presigned), presigned)
    }

    func testLocalHeaderProxyGzipM3u8QueryHlsNonAsciiRedirectAndGeoBlockDiagnostics() async throws {
        let gzippedM3u8 = Data([
            0x1F, 0x8B, 0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x03, 0x53, 0x76,
            0x8D, 0x08, 0xF1, 0x35, 0x0E, 0xE5, 0x52, 0x06, 0xD2, 0xBA, 0x11, 0xBA,
            0x61, 0xAE, 0x41, 0xC1, 0x9E, 0xFE, 0x7E, 0x56, 0xC6, 0x60, 0x01, 0x4F,
            0x3F, 0x37, 0x2B, 0x53, 0x3D, 0x03, 0x1D, 0xAE, 0xE2, 0xD4, 0x74, 0x03,
            0xBD, 0x92, 0x62, 0x98, 0x2A, 0x57, 0x3F, 0x17, 0x1F, 0xCF, 0xE0, 0x10,
            0x2E, 0x00, 0xDF, 0x9B, 0x71, 0xA6, 0x3D, 0x00, 0x00, 0x00,
        ])

        let proxy = LocalHeaderProxyServer { url, _, _ in
            let path = url.path
            let query = url.query ?? ""
            if path.contains("/redirect-cn") {
                return ProxyUpstreamResponse(
                    statusCode: 302,
                    headers: ["Location": "/video/drama/第01集/index.m3u8"],
                    body: Data()
                )
            }
            if path.contains("/%E7%AC%AC01%E9%9B%86/index.m3u8") || url.absoluteString.contains("%E7%AC%AC01%E9%9B%86/index.m3u8") {
                return ProxyUpstreamResponse(
                    statusCode: 200,
                    headers: ["Content-Type": "application/vnd.apple.mpegurl", "Content-Encoding": "gzip"],
                    body: gzippedM3u8
                )
            }
            if path == "/m.php" && query.contains(".m3u8") {
                return ProxyUpstreamResponse(
                    statusCode: 200,
                    headers: ["Content-Type": "application/octet-stream", "Content-Encoding": "gzip"],
                    body: gzippedM3u8
                )
            }
            if path.contains("/geo-blocked") {
                let html = "<html><body><h1>404</h1><div>请使用中国大陆网络访问，海外无法访问</div></body></html>"
                return ProxyUpstreamResponse(
                    statusCode: 404,
                    headers: ["Content-Type": "text/html; charset=utf-8"],
                    body: Data(html.utf8)
                )
            }
            return ProxyUpstreamResponse(statusCode: 404, headers: [:], body: Data("not found".utf8))
        }
        defer { proxy.stop() }

        // A. 302 redirect containing raw Chinese segment (`第01集`) + gzip-compressed M3U8 response
        let redirectOrigin = try XCTUnwrap(URL(string: "https://cdn.marco.test/redirect-cn"))
        let (sidA, proxiedA) = try await proxy.registerStreamWithId(
            url: redirectOrigin,
            headers: ["User-Agent": "okhttp/3.12.1"]
        )
        let (dataA, respA) = try await URLSession.shared.marcoData(from: proxiedA)
        XCTAssertEqual((respA as? HTTPURLResponse)?.statusCode, 200)
        let rewrittenA = String(decoding: dataA, as: UTF8.self)
        XCTAssertTrue(rewrittenA.hasPrefix("#EXTM3U"), "Gzipped M3U8 after Chinese 302 redirect must decompress to #EXTM3U")
        XCTAssertTrue(rewrittenA.contains("/proxy/\(sidA)/seg.ts?u="), "Rewritten playlist must route segments through proxy")

        // B. Extensionless query-param `.m3u8` endpoint returning gzipped manifest with generic Content-Type
        let queryHlsOrigin = try XCTUnwrap(URL(string: "https://cdn.marco.test/m.php?data=abc123&stream.m3u8"))
        let (sidB, proxiedB) = try await proxy.registerStreamWithId(
            url: queryHlsOrigin,
            headers: ["User-Agent": "okhttp/3.12.1"]
        )
        let (dataB, respB) = try await URLSession.shared.marcoData(from: proxiedB)
        XCTAssertEqual((respB as? HTTPURLResponse)?.statusCode, 200)
        let rewrittenB = String(decoding: dataB, as: UTF8.self)
        XCTAssertTrue(rewrittenB.hasPrefix("#EXTM3U"), "Query-param gzipped .m3u8 must decompress to #EXTM3U")
        XCTAssertTrue(rewrittenB.contains("/proxy/\(sidB)/seg.ts?u="))

        // C. Mainland geo-block HTML 404 must be classified into an actionable diagnostic on the session
        let geoOrigin = try XCTUnwrap(URL(string: "https://cdn.marco.test/geo-blocked/index.m3u8"))
        let (sidC, proxiedC) = try await proxy.registerStreamWithId(
            url: geoOrigin,
            headers: ["User-Agent": "okhttp/3.12.1"]
        )
        let (_, respC) = try await URLSession.shared.marcoData(from: proxiedC)
        XCTAssertEqual((respC as? HTTPURLResponse)?.statusCode, 404)
        let failureReason = try XCTUnwrap(proxy.lastUpstreamFailureReason(forSessionId: sidC))
        XCTAssertTrue(failureReason.contains("中国大陆"), "Expected geo-block diagnostic, got: \(failureReason)")
        XCTAssertTrue(failureReason.contains("404"))

        // Direct classification helper for IP-forbidden 403
        let ipBlockMsg = LocalHeaderProxyServer.describeUpstreamHttpFailure(
            statusCode: 403,
            bodyPreview: Data("the source ip is forbidden".utf8)
        )
        XCTAssertTrue(ipBlockMsg.contains("IP") && ipBlockMsg.contains("403"))
    }

    func testTier4DirectMpvBypassPolicyPresignedRoutingAndStreamLavfReconnectOptions() throws {
        // 1. Extensionless S3/EOS attachment URL must route through LocalHeaderProxyServer on first attempt
        let presignedAttachment = try XCTUnwrap(
            URL(string: "https://eos.marco.test/e86e334f?response-content-disposition=attachment%3B%20filename%2A%3DUTF-8%27%27show.mp4&X-Amz-Signature=abc")
        )
        XCTAssertTrue(
            CmsClient.shouldRouteThroughHeaderProxy(
                url: presignedAttachment,
                headers: ["User-Agent": "okhttp/3.12.1"],
                stripHlsAds: true,
                isLive: false
            ),
            "Extensionless presigned attachment URL must route through LocalHeaderProxyServer for immediate AVPlayer MIME resolution"
        )

        // 2. Tier 4 direct libmpv proxy-bypass allows public non-credentialed HLS streams (including Chinese paths)
        XCTAssertTrue(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "https://cdn.marco.test/video/show/第01集/index.m3u8",
                allowInvalidCert: false,
                headers: ["User-Agent": "okhttp/3.12.1", "Referer": "https://origin.marco.test/"],
                isNetdisk: false,
                isOffline: false,
                hasUnknownFormat: false
            )
        )
        // Strictly refuse bypass for credentialed, netdisk, offline, data:, cert-bypass, or disguised-format streams
        XCTAssertFalse(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "https://cdn.marco.test/video/index.m3u8",
                headers: ["Cookie": "session=secret"]
            )
        )
        XCTAssertFalse(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "https://cdn.marco.test/video/index.m3u8",
                headers: ["Authorization": "Bearer secret"]
            )
        )
        XCTAssertFalse(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "https://cdn.marco.test/video/index.m3u8",
                isNetdisk: true
            )
        )
        XCTAssertFalse(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "https://cdn.marco.test/video/index.m3u8",
                allowInvalidCert: true
            )
        )
        XCTAssertFalse(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "https://cdn.marco.test/video/index.m3u8",
                hasUnknownFormat: true
            )
        )
        XCTAssertFalse(
            CmsClient.canBypassHeaderProxyForTier4DirectMpv(
                originalUrlString: "data:application/vnd.apple.mpegurl,#EXTM3U"
            )
        )

        // 3. IosMpvProfile emits stream-lavf-o reconnect & TLS resilience options
        let mpvProps = IosMpvProfile.buildMpvProperties(physicalMemoryBytes: 6 * 1024 * 1024 * 1024)
        let streamLavf = try XCTUnwrap(mpvProps["stream-lavf-o"])
        XCTAssertTrue(streamLavf.contains("tls_verify=0"))
        XCTAssertTrue(streamLavf.contains("reconnect=1"))
        XCTAssertTrue(streamLavf.contains("reconnect_on_network_error=1"))
    }

    func testDirectNetdiskCdnPassThroughNonNetdiskLineNoHijackDashAndNonAsciiCatpaw() async throws {
        // 1. Non-netdisk CDN streams MUST NEVER be hijacked into NetdiskShareResolver solely by line name
        XCTAssertFalse(
            NetdiskShareResolver.shouldInterceptForNativeNetdisk(
                rawUrl: "https://cdn.marco.test/vod/index.m3u8",
                lineName: "移动专线"
            )
        )
        XCTAssertFalse(
            NetdiskShareResolver.shouldInterceptForNativeNetdisk(
                rawUrl: "https://cdn.marco.test/vod/index.m3u8",
                lineName: "夸克秒播"
            )
        )
        XCTAssertFalse(
            NetdiskShareResolver.shouldInterceptForNativeNetdisk(
                rawUrl: "https://cdn.marco.test/vod/index.m3u8",
                lineName: "115超清"
            )
        )
        XCTAssertFalse(
            NetdiskShareResolver.shouldInterceptForNativeNetdisk(
                rawUrl: "http://127.0.0.1:18080/proxy/quark/stream",
                lineName: "夸克4K"
            )
        )
        XCTAssertTrue(
            NetdiskShareResolver.shouldInterceptForNativeNetdisk(
                rawUrl: "https://pan.quark.cn/s/abc123def456",
                lineName: "线路1"
            )
        )

        // 2. Spider-resolved direct self-signed Quark CDN URL plays WITHOUT personal login & preserves spider auth
        let sharedPoolQuarkUrl = "https://drive.quark.cn/path/item/file?abt=3_0_&auth_key=1797854218-1273003&token=5-abc123"
        XCTAssertTrue(NetdiskShareResolver.shouldInterceptForNativeNetdisk(rawUrl: sharedPoolQuarkUrl, lineName: "夸克无限1集#1"))
        XCTAssertTrue(NetdiskShareResolver.isSelfSignedDirectDownloadUrl(sharedPoolQuarkUrl))
        XCTAssertFalse(NetdiskShareResolver.isSelfSignedDirectDownloadUrl("https://pan.quark.cn/s/abc123def456"))

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("marco_netdisk_cdn_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let storage = IOSStorageManager(storageDirectory: tempDir, keychain: InMemoryKeychainStore())
        let resolver = NetdiskShareResolver()
        let resolvedDirect = try await resolver.resolvePlayback(
            rawUrl: sharedPoolQuarkUrl,
            lineName: "夸克无限1集#1",
            extraHeaders: ["User-Agent": "MarcoSpiderPool/1.0"],
            storage: storage,
            rangeProxy: nil,
            headerProxy: nil
        )
        XCTAssertEqual(resolvedDirect.playableUrl.absoluteString, sharedPoolQuarkUrl)
        XCTAssertEqual(resolvedDirect.headers["User-Agent"], "MarcoSpiderPool/1.0")
        XCTAssertNil(resolvedDirect.headers["Cookie"])

        // When spider supplies its own Cookie/Authorization, buildPolicy must preserve it over user's personal cookie
        let spiderPoolPolicy = try XCTUnwrap(
            NetdiskShareResolver.buildPolicy(
                driveKey: "quark",
                credential: "__puus=personal_user_cookie; __pus=personal",
                extraHeaders: ["Cookie": "__puus=spider_vip_pool_cookie", "User-Agent": "SpiderPool/2.0"]
            )
        )
        let outHeaders = spiderPoolPolicy.headers(for: try XCTUnwrap(URL(string: sharedPoolQuarkUrl)))
        XCTAssertEqual(outHeaders["Cookie"], "__puus=spider_vip_pool_cookie")
        XCTAssertEqual(outHeaders["User-Agent"], "SpiderPool/2.0")

        // 3. Non-ASCII CatPaw spider APIs (e.g. Chinese spider names) normalize and survive /t4 parsing
        let bundleHash = String(repeating: "a", count: 64)
        let chineseApi = "catpaw://\(bundleHash)/api/spider/少儿教育/3"
        let normalizedChineseApi = CmsParser.normalizeUrl(chineseApi)
        XCTAssertTrue(normalizedChineseApi.contains("%E5%B0%91%E5%84%BF%E6%95%99%E8%82%B2"))
        XCTAssertTrue(CmsClient.isCatPawHttpT4Api(chineseApi))
        let chineseSite = CmsSite(key: "paw_edu", name: "少儿|教育", type: 4, api: chineseApi)
        XCTAssertEqual(CmsClient.catpawSiteBundleHash(chineseSite), bundleHash)
        let resolvedChineseProxy = try XCTUnwrap(
            CatpawSourceHost.resolveLocalProxyUrlSync(
                chineseApi,
                activeBaseUrl: try XCTUnwrap(URL(string: "http://127.0.0.1:41234/secret")),
                defaultBundleHash: bundleHash
            )
        )
        XCTAssertTrue(resolvedChineseProxy.hasSuffix("/\(bundleHash)/api/spider/%E5%B0%91%E5%84%BF%E6%95%99%E8%82%B2/3"))

        let rawT4 = #"{"sites":[{"key":"nodejs_edu","name":"少儿|教育","type":4,"api":"http://127.0.0.1:41234/\#(bundleHash)/\#(bundleHash)/api/spider/少儿教育/3"}]}"#
        let normalizedT4 = try CatpawSourceHost.normalizeT4Config(rawT4, bundleHash: bundleHash)
        XCTAssertTrue(normalizedT4.contains("%E5%B0%91%E5%84%BF%E6%95%99%E8%82%B2"))

        // 4. Extensionless HLS/MPD leaf names, MPEG-DASH direct-to-libmpv routing, and custom-header proxy routing
        let yueyueUrl = try XCTUnwrap(URL(string: "http://127.0.0.1:41234/sec/hash/spider/yue/3/proxy/yue/m3u8?type=demo.m3u8"))
        XCTAssertEqual(LocalHeaderProxyServer.proxyLeafFileName(for: yueyueUrl), "master.m3u8")

        let queryHlsUrl = try XCTUnwrap(URL(string: "https://stream.marco.test/m.php?data=abc123&xfy.m3u8"))
        XCTAssertEqual(LocalHeaderProxyServer.proxyLeafFileName(for: queryHlsUrl), "master.m3u8")

        let dashProxyUrl = try XCTUnwrap(URL(string: "http://127.0.0.1:41234/sec/hash/spider/bili/3/proxy/mpd/0?id=1"))
        XCTAssertEqual(LocalHeaderProxyServer.proxyLeafFileName(for: dashProxyUrl), "manifest.mpd")
        let dashFeature = StreamFeatureProfile(url: dashProxyUrl.absoluteString, episodeName: "第01集")
        XCTAssertFalse(dashFeature.isAppleNativeFriendly, "MPEG-DASH /proxy/mpd/ stream must bypass AVPlayer and route to libmpv")

        let customHeaderProxyUrl = try XCTUnwrap(URL(string: "http://127.0.0.1:41234/sec/hash/spider/hxq/3/proxy/hxq/aHR0cDovLw"))
        XCTAssertTrue(
            CmsClient.shouldRouteThroughHeaderProxy(
                url: customHeaderProxyUrl,
                headers: ["User-Agent": "tdc.8260"],
                stripHlsAds: true,
                isLive: false
            ),
            "Extensionless spider proxy URL carrying custom User-Agent must route through LocalHeaderProxyServer"
        )
    }

    func testDramaScopedPlaybackSpeedResetsAcrossDramasAndPreservesWithinDrama() {
        let dramaAScope = DramaPlaybackSpeedState.makeScopeKey(videoTitle: "顶楼 第一季", videoId: "1001", siteKey: "site_a")
        let dramaASameOtherSource = DramaPlaybackSpeedState.makeScopeKey(videoTitle: "  顶楼 第一季 ", videoId: "9988", siteKey: "site_b")
        let dramaBScope = DramaPlaybackSpeedState.makeScopeKey(videoTitle: "黑暗荣耀", videoId: "2002", siteKey: "site_a")
        let dramaASeason2Scope = DramaPlaybackSpeedState.makeScopeKey(videoTitle: "顶楼 第二季", videoId: "1002", siteKey: "site_a")

        var state = DramaPlaybackSpeedState(scopeKey: dramaAScope)
        XCTAssertEqual(state.rate, 1.0, accuracy: 0.001)

        // Adjusting speed during Drama A persists within Drama A (including switching sources/episodes of Drama A)
        XCTAssertEqual(state.setRate(1.75), 1.75, accuracy: 0.001)
        XCTAssertEqual(state.activateDrama(scopeKey: dramaASameOtherSource), 1.75, accuracy: 0.001)

        // Opening a different drama resets playback speed to 1.0x
        XCTAssertEqual(state.activateDrama(scopeKey: dramaBScope), 1.0, accuracy: 0.001)
        XCTAssertEqual(state.rate, 1.0, accuracy: 0.001)

        // Adjusting speed on Drama B and switching to another season resets back to 1.0x
        _ = state.setRate(2.25)
        XCTAssertEqual(state.rate, 2.25, accuracy: 0.001)
        XCTAssertEqual(state.activateDrama(scopeKey: dramaASeason2Scope), 1.0, accuracy: 0.001)

        _ = state.setRate(1.5)
        state.resetToDefault(scopeKey: dramaAScope)
        XCTAssertEqual(state.rate, 1.0, accuracy: 0.001)
        XCTAssertEqual(state.scopeKey, dramaAScope)
    }

    func testLocalHeaderProxyStripsRangeForS3WasabiHlsAndRecoversExtensionless206() async throws {
        // 1. shouldStripUpstreamRange must strip client byte ranges for HLS playlists only
        XCTAssertTrue(
            LocalHeaderProxyServer.shouldStripUpstreamRange(
                requestLeaf: "master.m3u8",
                targetUrl: try XCTUnwrap(URL(string: "https://cdn.marco.test/aac/h264/hls/decrypt/index.m3u8"))
            )
        )
        XCTAssertTrue(
            LocalHeaderProxyServer.shouldStripUpstreamRange(
                requestLeaf: "stream.bin",
                targetUrl: try XCTUnwrap(URL(string: "https://cdn.marco.test/m.php?data=abc&live.m3u8"))
            )
        )
        XCTAssertFalse(
            LocalHeaderProxyServer.shouldStripUpstreamRange(
                requestLeaf: "seg.ts",
                targetUrl: try XCTUnwrap(URL(string: "https://cdn.marco.test/aac/h264/hls/decrypt/seg001.ts"))
            )
        )
        XCTAssertFalse(
            LocalHeaderProxyServer.shouldStripUpstreamRange(
                requestLeaf: "stream.bin",
                targetUrl: try XCTUnwrap(URL(string: "https://cdn.marco.test/opaque/stream"))
            )
        )

        let fullEncryptedPlaylist = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXT-X-KEY:METHOD=AES-128,URI="enc.key"
        #EXTINF:6.0,
        seg000.ts
        #EXT-X-ENDLIST
        """
        let fullOpaquePlaylist = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXTINF:6.0,
        chunk_0.ts
        #EXT-X-ENDLIST
        """

        final class FetchTracker: @unchecked Sendable {
            private let lock = NSLock()
            var receivedM3u8Ranges: [String] = []
            var opaqueFetchCount: Int = 0

            func recordM3u8Range(_ range: String?) {
                guard let range = range, !range.isEmpty else { return }
                lock.lock()
                receivedM3u8Ranges.append(range)
                lock.unlock()
            }

            func incrementOpaque() {
                lock.lock()
                opaqueFetchCount += 1
                lock.unlock()
            }

            func snapshot() -> ([String], Int) {
                lock.lock()
                defer { lock.unlock() }
                return (receivedM3u8Ranges, opaqueFetchCount)
            }
        }

        let tracker = FetchTracker()
        let proxy = LocalHeaderProxyServer { url, _, headers in
            let rangeVal = headers.first(where: { $0.key.lowercased() == "range" })?.value
            if url.path.hasSuffix("/decrypt/index.m3u8") {
                tracker.recordM3u8Range(rangeVal)
                // Simulate WasabiS3 / Wangsu CDN behavior: returns application/octet-stream
                // and truncates to 2 bytes `#E` with 206 Partial Content if Range is forwarded!
                if rangeVal != nil {
                    return ProxyUpstreamResponse(
                        statusCode: 206,
                        headers: [
                            "Content-Type": "application/octet-stream",
                            "Content-Range": "bytes 0-1/\(fullEncryptedPlaylist.utf8.count)",
                        ],
                        body: Data("#E".utf8)
                    )
                }
                return ProxyUpstreamResponse(
                    statusCode: 200,
                    headers: ["Content-Type": "application/octet-stream"],
                    body: Data(fullEncryptedPlaylist.utf8)
                )
            }
            if url.path == "/opaque/hls" {
                tracker.incrementOpaque()
                if rangeVal != nil {
                    return ProxyUpstreamResponse(
                        statusCode: 206,
                        headers: [
                            "Content-Type": "application/octet-stream",
                            "Content-Range": "bytes 0-31/\(fullOpaquePlaylist.utf8.count)",
                        ],
                        body: Data(fullOpaquePlaylist.utf8.prefix(32))
                    )
                }
                return ProxyUpstreamResponse(
                    statusCode: 200,
                    headers: ["Content-Type": "application/octet-stream"],
                    body: Data(fullOpaquePlaylist.utf8)
                )
            }
            return ProxyUpstreamResponse(statusCode: 404, headers: [:], body: Data())
        }
        defer { proxy.stop() }

        // A. AVPlayer Range: bytes=0-1 probe on WasabiS3 `.m3u8` MUST strip Range upstream and return full 200 playlist
        let s3Origin = try XCTUnwrap(URL(string: "https://cdn.marco.test/aac/h264/hls/decrypt/index.m3u8"))
        let (sidA, proxiedA) = try await proxy.registerStreamWithId(
            url: s3Origin,
            headers: ["User-Agent": "Lavf/57.83.100"]
        )
        var reqA = URLRequest(url: proxiedA)
        reqA.setValue("bytes=0-1", forHTTPHeaderField: "Range")
        let (dataA, respA) = try await URLSession.shared.marcoData(for: reqA)
        let httpA = try XCTUnwrap(respA as? HTTPURLResponse)
        XCTAssertEqual(httpA.statusCode, 200)
        XCTAssertTrue(
            (httpA.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased().contains("mpegurl"),
            "Expected mpegurl Content-Type for S3 application/octet-stream playlist"
        )
        let bodyA = String(decoding: dataA, as: UTF8.self)
        XCTAssertTrue(bodyA.hasPrefix("#EXTM3U") && bodyA.contains("#EXT-X-ENDLIST"), "Manifest must not be truncated: \(bodyA)")
        XCTAssertTrue(bodyA.contains("/proxy/\(sidA)/seg.key?u=") && bodyA.contains("&raw=1"), "AES-128 .key URI must use seg.key&raw=1, got: \(bodyA)")
        XCTAssertTrue(bodyA.contains("/proxy/\(sidA)/seg.ts?u=") && bodyA.contains("&enc=1"), "Encrypted segment must carry &enc=1, got: \(bodyA)")

        // B. Extensionless URL returning 206 Partial Content with `#EXTM3U` prefix MUST re-fetch full 200 playlist
        let opaqueOrigin = try XCTUnwrap(URL(string: "https://cdn.marco.test/opaque/hls"))
        let (sidB, proxiedB) = try await proxy.registerStreamWithId(
            url: opaqueOrigin,
            headers: ["User-Agent": "Lavf/57.83.100"]
        )
        var reqB = URLRequest(url: proxiedB)
        reqB.setValue("bytes=0-31", forHTTPHeaderField: "Range")
        let (dataB, respB) = try await URLSession.shared.marcoData(for: reqB)
        let httpB = try XCTUnwrap(respB as? HTTPURLResponse)
        XCTAssertEqual(httpB.statusCode, 200)
        let bodyB = String(decoding: dataB, as: UTF8.self)
        XCTAssertTrue(bodyB.contains("/proxy/\(sidB)/seg.ts?u=") && bodyB.contains("#EXT-X-ENDLIST"), "Extensionless 206 HLS must re-fetch full manifest, got: \(bodyB)")

        let (m3u8Ranges, opaqueFetches) = tracker.snapshot()
        XCTAssertTrue(m3u8Ranges.isEmpty, "Proxy must never forward Range header upstream on .m3u8 requests, saw: \(m3u8Ranges)")
        XCTAssertEqual(opaqueFetches, 2, "Extensionless 206 HLS must trigger automatic full re-fetch without Range")
    }

    func testNetdiskSearchFolderAggregationAndDirectCloudShareVideoIdFallback() throws {
        // 1. isBrowsableFolderItem covers both `folder` and `media-folder`, while keeping isDirectoryItem unchanged for V26 badge sanitization
        let panFolder = CmsVideo(id: "qp:group1", title: "夸克 (300)", remarks: "点击查看", tag: "folder")
        XCTAssertTrue(panFolder.isBrowsableFolderItem)
        XCTAssertFalse(panFolder.isDirectoryItem, "V26 contract: dirty `folder` tag must still keep isDirectoryItem == false")
        XCTAssertEqual(panFolder.sanitizedTag, "")

        let mediaFolder = CmsVideo(id: "/movies", title: "Movies", remarks: "文件夹", tag: "media-folder")
        XCTAssertTrue(mediaFolder.isBrowsableFolderItem)
        XCTAssertTrue(mediaFolder.isDirectoryItem)

        let regularMovie = CmsVideo(id: "vod_101", title: "顶楼", remarks: "更新至12集", tag: "")
        XCTAssertFalse(regularMovie.isBrowsableFolderItem)

        // 2. WorkAggregationService keeps identically named pan-search folders from different sites distinct with unique IDs
        let siteQuanpan = CmsSite(key: "soaiquanpan", name: "搜索|全盘", type: 4, api: "catpaw://aaa/api/spider/soaiquanpan/3")
        let siteHaiyin = CmsSite(key: "soaihaiyin", name: "搜索|盘搜", type: 4, api: "catpaw://aaa/api/spider/soaihaiyin/3")
        let siteVod = CmsSite(key: "vod_site", name: "常规片源", type: 1, api: "https://vod.marco.test/api.php/provide/vod/")

        let hits: [(site: CmsSite, video: CmsVideo)] = [
            (siteQuanpan, CmsVideo(id: "qp:quark_300", title: "夸克 (300)", remarks: "点击查看", tag: "folder")),
            (siteHaiyin, CmsVideo(id: "hy:quark_300", title: "夸克 (300)", remarks: "点击查看", tag: "folder")),
            (siteQuanpan, CmsVideo(id: "qp:guangya_4", title: "光鸭 (4)", remarks: "点击查看", tag: "folder")),
            (siteVod, regularMovie),
        ]
        let groups = WorkAggregationService.aggregateSearchResults(hits, query: "顶楼")
        XCTAssertEqual(groups.count, 4, "Each pan-search folder must remain an independent card")
        XCTAssertEqual(Set(groups.map(\.id)).count, 4, "DiffableDataSource requires unique group IDs for identically named folders")
        let quarkFolders = groups.filter { $0.primarySource.video.isBrowsableFolderItem && $0.displayTitle == "夸克 (300)" }
        XCTAssertEqual(quarkFolders.count, 2, "Both `搜索|全盘` and `搜索|盘搜` Quark folders must keep verbatim titles")

        // 3. extractDirectCloudShareFromVideoId decodes raw cloud share URLs & prefixed Base64URL link tokens while ignoring group tokens
        let rawQuark = try XCTUnwrap(CmsClient.extractDirectCloudShareFromVideoId("https://pan.quark.cn/s/abc123def456"))
        XCTAssertTrue(rawQuark.url.contains("pan.quark.cn/s/abc123def456"))

        let rawUc = try XCTUnwrap(CmsClient.extractDirectCloudShareFromVideoId("https://drive.uc.cn/s/demo123456ab?pwd=abcd"))
        XCTAssertTrue(rawUc.url.contains("drive.uc.cn/s/demo123456ab"))
        XCTAssertEqual(rawUc.password, "abcd")

        let pushWrapped = try XCTUnwrap(CmsClient.extractDirectCloudShareFromVideoId("push://https://pan.baidu.com/s/1demoShareKey12345?pwd=8888"))
        XCTAssertTrue(pushWrapped.url.contains("pan.baidu.com/s/1demoShareKey12345"))

        let linkPayload = #"{"mode":"link","key":"顶楼","type":"ali","url":"https://www.alipan.com/s/demo999abcd","password":"4321","note":"顶楼 4K全集"}"#
        let linkB64 = Data(linkPayload.utf8)
            .base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let decodedLink = try XCTUnwrap(CmsClient.extractDirectCloudShareFromVideoId("qp:\(linkB64)"))
        XCTAssertTrue(decodedLink.url.contains("alipan.com/s/demo999abcd"))
        XCTAssertEqual(decodedLink.password, "4321")
        XCTAssertEqual(decodedLink.title, "顶楼 4K全集")

        let groupPayload = #"{"mode":"group","key":"顶楼","type":"quark","url":"https://pan.quark.cn/s/should_ignore"}"#
        let groupB64 = Data(groupPayload.utf8)
            .base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        XCTAssertNil(CmsClient.extractDirectCloudShareFromVideoId("qp:\(groupB64)"), "Group/folder token must NOT be treated as leaf share URL")
        XCTAssertNil(CmsClient.extractDirectCloudShareFromVideoId("123456"))
    }

    func testPanSearchSiteIsolationAnd11DriveClassification() throws {
        // 1. Dedicated pan-search spiders across CatPaw, CSP/JAR, JS, and Python MUST return `isPanSearchSite == true`
        let panSpiders: [CmsSite] = [
            CmsSite(key: "soaiquanpan", name: "搜索|全盘", type: 4, api: "catpaw://local/api/spider/soaiquanpan/3"),
            CmsSite(key: "soaihaiyin", name: "搜索|盘搜", type: 4, api: "catpaw://local/api/spider/soaihaiyin/3"),
            CmsSite(key: "soaiqupanshe", name: "搜索|百度", type: 4, api: "catpaw://local/api/spider/soaiqupanshe/3"),
            CmsSite(key: "soaipansoo", name: "搜索|九七", type: 4, api: "catpaw://local/api/spider/soaipansoo/3"),
            CmsSite(key: "sokaka", name: "搜索|泽索", type: 4, api: "catpaw://local/api/spider/sokaka/3"),
            CmsSite(key: "pansou_csp", name: "盘搜直达", type: 3, api: "csp_PanSou"),
            CmsSite(key: "yiso_csp", name: "易搜云盘", type: 3, api: "csp_YiSo"),
            CmsSite(key: "emoji_pan", name: "🔍搜索｜夸克聚合", type: 3, api: "csp_Custom"),
        ]
        for site in panSpiders {
            XCTAssertTrue(site.isPanSearchSite, "Expected pan-search site '\(site.name)' (\(site.key)) to be classified as isPanSearchSite")
        }

        // 2. Regular movie/TV VOD & multi-category poster catalogue sites MUST return `isPanSearchSite == false`
        let regularVodSites: [CmsSite] = [
            CmsSite(key: "wogg", name: "玩偶哥哥", type: 3, api: "csp_WoGG"),
            CmsSite(key: "guazi", name: "👀瓜子 | 不卡", type: 3, api: "csp_AppGZGuard"),
            CmsSite(key: "douban", name: "豆瓣推荐", type: 3, api: "csp_Douban"),
            CmsSite(key: "vod_cms", name: "极速4K影视", type: 1, api: "https://vod.marco.test/api.php/provide/vod/"),
            CmsSite(key: "config_center", name: "配置中心", type: 3, api: "csp_Config"),
        ]
        for site in regularVodSites {
            XCTAssertFalse(site.isPanSearchSite, "Regular VOD/utility site '\(site.name)' (\(site.key)) must NOT be treated as pan-search")
        }

        // 3. PanSearchDriveClassifier accurately detects all 11 drives from share URLs, qp: tokens, dir: buckets, and titles
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "https://pan.quark.cn/s/demo123456", title: "青铜护卫队 4K")),
            .quark
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "https://pan.baidu.com/s/1demoKey99", title: "青铜护卫队 1080P")),
            .baidu
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "https://drive.uc.cn/s/ucdemo1234", title: "青铜护卫队 UC")),
            .uc
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "https://www.alipan.com/s/alidemo999", title: "青铜护卫队 Ali")),
            .ali
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "dir:xunlei:drama", title: "迅雷 (18)", tag: "folder")),
            .xunlei
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "dir:guangya:drama", title: "光鸭 (4)", tag: "folder")),
            .guangya
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "folder_115", title: "115 (9)", tag: "folder")),
            .drive115
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "folder_ty", title: "天翼云盘 (12)", tag: "folder")),
            .tianyi
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "folder_yd", title: "移动云盘 (6)", tag: "folder")),
            .yidong
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "folder_123", title: "123云盘 (15)", tag: "folder")),
            .pan123
        )
        XCTAssertEqual(
            PanSearchDriveClassifier.detectDrive(for: CmsVideo(id: "folder_pp", title: "PikPak (3)", tag: "folder")),
            .pikpak
        )
        XCTAssertEqual(PanSearchDriveClassifier.estimatedFolderCount(from: "夸克 (300)"), 300)
        XCTAssertEqual(PanSearchDriveClassifier.estimatedFolderCount(from: "迅雷（18）"), 18)
    }
}


