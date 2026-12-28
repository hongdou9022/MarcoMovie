// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import Foundation
import XCTest
@testable import MarcoIOSCore

private final class V28LockedBox<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var storage: T

    init(_ initial: T) {
        self.storage = initial
    }

    var value: T {
        get {
            lock.lock()
            defer { lock.unlock() }
            return storage
        }
        set {
            lock.lock()
            storage = newValue
            lock.unlock()
        }
    }

    func withLock<R>(_ body: (inout T) -> R) -> R {
        lock.lock()
        defer { lock.unlock() }
        return body(&storage)
    }
}

private final class V28AiMockURLProtocol: URLProtocol {
    typealias Handler = @Sendable (URLRequest) throws -> (Int, Data)
    private static let lock = NSLock()
    private static var handler: Handler?

    static func setHandler(_ next: @escaping Handler) {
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
        let req = request
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                let (code, body) = try active(req)
                let resp = HTTPURLResponse(
                    url: req.url ?? URL(string: "https://ai-sub.example/v1/chat/completions")!,
                    statusCode: code,
                    httpVersion: "HTTP/1.1",
                    headerFields: ["Content-Type": "application/json"]
                )!
                self.client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
                self.client?.urlProtocol(self, didLoad: body)
                self.client?.urlProtocolDidFinishLoading(self)
            } catch {
                self.client?.urlProtocol(self, didFailWithError: error)
            }
        }
    }

    override func stopLoading() {}
}

final class V28UniversalPipSpeedAndRealtimeAiTests: XCTestCase {

    private func makeMockAiSession() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [V28AiMockURLProtocol.self]
        return URLSession(configuration: cfg)
    }

    private func makeUnlockedAiService(storageDir: URL) throws -> (IOSStorageManager, AiService) {
        let storage = IOSStorageManager(
            storageDirectory: storageDir,
            keychain: InMemoryKeychainStore()
        )
        storage.saveAiConfig(
            AiConfig(
                enabled: true,
                authMode: .apiKey,
                protocolType: .openaiCompatible,
                baseUrl: "https://ai-sub.example/v1",
                model: "marco-fast-v28",
                fastModel: "marco-fast-v28",
                subtitleTranslateEnabled: true,
                subtitleRefinementMode: .replaceMatched,
                subtitleDisplayStyle: .bilingualZhTop,
                autoOverwriteIncompleteSubtitles: true
            )
        )
        try storage.setAiSecret("sk-v28-unit-test-secret")
        let aiService = AiService(storage: storage, session: makeMockAiSession())
        let privKey = Curve25519.Signing.PrivateKey()
        let pubHex = privKey.publicKey.rawRepresentation.map { String(format: "%02x", $0) }.joined()
        aiService.labPasscodePublicKeyHex = pubHex
        let labToken = try AiLabPasscodeVerifier.signForTesting(
            payload: ["v": 1, "tag": "v28-unit", "plat": "ios"],
            privateKey: privKey
        )
        _ = try aiService.saveLabPasscode(labToken, publicKeyHex: pubHex)
        return (storage, aiService)
    }

    private static func readBodyString(_ request: URLRequest) -> String {
        let data: Data
        if let body = request.httpBody {
            data = body
        } else if let stream = request.httpBodyStream {
            stream.open()
            defer { stream.close() }
            var acc = Data()
            var buf = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let n = stream.read(&buf, maxLength: buf.count)
                if n <= 0 { break }
                acc.append(buf, count: n)
            }
            data = acc
        } else {
            data = Data()
        }
        return String(decoding: data, as: UTF8.self)
    }

    // MARK: - 1. IosMpvProfile Bracketed stream-lavf-o, Async Decode Queues & Direct File Unwrap

    func testIosMpvProfileBracketedStreamLavfOptionsAsyncDecodeQueuesAndDirectUnwrap() {
        let vodOpts = IosMpvProfile.remoteVodStreamLavfOptions
        XCTAssertTrue(
            vodOpts.contains("reconnect_on_http_error=[429,500,502,503,504]"),
            "reconnect_on_http_error MUST wrap comma-separated HTTP codes in [...] so libmpv key-value parser preserves tcp_nodelay & rw_timeout: \(vodOpts)"
        )
        XCTAssertTrue(vodOpts.contains("tcp_nodelay=1"))
        XCTAssertTrue(vodOpts.contains("rw_timeout=4500000"))

        let fallbackOpts = IosMpvProfile.fallbackStreamLavfOptions
        XCTAssertFalse(
            fallbackOpts.contains("reconnect_on_http_error"),
            "Fallback stream-lavf-o must omit reconnect_on_http_error for older FFmpeg builds"
        )
        XCTAssertTrue(fallbackOpts.contains("tcp_nodelay=1"))

        XCTAssertEqual(IosMpvProfile.effectiveBridgeHwdec(for: "no"), "no")
        XCTAssertEqual(
            IosMpvProfile.effectiveBridgeHwdec(for: "videotoolbox"),
            "videotoolbox,videotoolbox-copy,auto-safe"
        )

        let hiProfile = DeviceHardwareProfile(
            physicalMemoryBytes: 8 * 1024 * 1024 * 1024,
            isLowPowerModeEnabled: false,
            processorCount: 6
        )
        let queueProps = IosMpvProfile.asyncDecodeQueueProperties(
            physicalMemoryBytes: hiProfile.physicalMemoryBytes,
            isLive: false,
            lowPowerThermalMode: false
        )
        XCTAssertEqual(queueProps["vd-queue-enable"], "yes")
        XCTAssertEqual(queueProps["ad-queue-enable"], "yes")

        // Direct MP4/MKV streams (non-netdisk, non-HLS, known container) can bypass loopback proxy for libmpv
        XCTAssertTrue(
            CmsClient.canUnwrapDirectFileForMpv(
                originalUrlString: "https://cdn.example/video/episode01.mp4",
                containerHint: "mp4",
                isNetdisk: false,
                isOffline: false,
                hasUnknownFormat: false
            )
        )
        XCTAssertFalse(
            CmsClient.canUnwrapDirectFileForMpv(
                originalUrlString: "https://cdn.example/video/episode01.mp4",
                containerHint: "mp4",
                isNetdisk: true,
                isOffline: false,
                hasUnknownFormat: false
            )
        )
        XCTAssertFalse(
            CmsClient.canUnwrapDirectFileForMpv(
                originalUrlString: "https://cdn.example/hls/index.m3u8",
                containerHint: "m3u8",
                isNetdisk: false,
                isOffline: false,
                hasUnknownFormat: false
            )
        )
    }

    // MARK: - 2. LocalHeaderProxyServer Parallel HLS k+1..k+3 Segment Lookahead Prefetch

    func testLocalHeaderProxyParallelHlsLookaheadPrefetch() async throws {
        let fetchedPaths = V28LockedBox<[String]>([])
        let proxy = LocalHeaderProxyServer { url, _, _ in
            fetchedPaths.withLock { $0.append(url.path) }
            if url.path.hasSuffix(".m3u8") {
                let m3u8 = """
                #EXTM3U
                #EXT-X-VERSION:3
                #EXT-X-TARGETDURATION:4
                #EXTINF:4.0,
                https://cdn.example/vod/seg0.ts
                #EXTINF:4.0,
                https://cdn.example/vod/seg1.ts
                #EXTINF:4.0,
                https://cdn.example/vod/seg2.ts
                #EXTINF:4.0,
                https://cdn.example/vod/seg3.ts
                #EXT-X-ENDLIST
                """
                return ProxyUpstreamResponse(
                    statusCode: 200,
                    headers: ["Content-Type": "application/vnd.apple.mpegurl"],
                    body: Data(m3u8.utf8)
                )
            }
            let payload = Data("SEGMENT_BYTES_\(url.lastPathComponent)".utf8)
            return ProxyUpstreamResponse(
                statusCode: 200,
                headers: ["Content-Type": "video/mp2t"],
                body: payload
            )
        }
        proxy.enableLookaheadPrefetchWithCustomFetcher = true
        defer { proxy.stop() }

        let (_, playlistProxyUrl) = try await proxy.registerStreamWithId(
            url: URL(string: "https://cdn.example/vod/master.m3u8")!,
            headers: ["Referer": "https://site.example/"],
            isLive: false
        )
        let (playlistData, playlistResp) = try await URLSession.shared.marcoData(from: playlistProxyUrl)
        XCTAssertEqual((playlistResp as? HTTPURLResponse)?.statusCode, 200)
        let rewritten = String(decoding: playlistData, as: UTF8.self)
        let segLines = rewritten
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { $0.hasPrefix("http://127.0.0.1:") }
        XCTAssertEqual(segLines.count, 4, "Rewritten HLS playlist must expose 4 proxied segments")

        // Fetch segment 0 -> must automatically trigger parallel k+1..k+3 lookahead prefetch!
        let seg0Url = try XCTUnwrap(URL(string: segLines[0]))
        let (seg0Data, seg0Resp) = try await URLSession.shared.marcoData(from: seg0Url)
        XCTAssertEqual((seg0Resp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(String(decoding: seg0Data, as: UTF8.self), "SEGMENT_BYTES_seg0.ts")

        // Wait briefly for detached parallel lookahead tasks to complete
        let deadline = Date().addingTimeInterval(2.5)
        while Date() < deadline {
            let paths = Set(fetchedPaths.value)
            if paths.contains("/vod/seg1.ts") && paths.contains("/vod/seg2.ts") && paths.contains("/vod/seg3.ts") {
                break
            }
            try await Task.sleep(nanoseconds: 40_000_000)
        }
        let allFetched = Set(fetchedPaths.value)
        XCTAssertTrue(allFetched.contains("/vod/seg1.ts"), "Lookahead must prefetch k+1 segment: \(allFetched)")
        XCTAssertTrue(allFetched.contains("/vod/seg2.ts"), "Lookahead must prefetch k+2 segment: \(allFetched)")
        XCTAssertTrue(allFetched.contains("/vod/seg3.ts"), "Lookahead must prefetch k+3 segment: \(allFetched)")
    }

    // MARK: - 3. Non-Cancelling Real-Time AI Subtitle Queue & Rolling Context

    func testRealtimeAiSubtitleTranslatorDoesNotCancelInFlightCuesOnRapidDialogueAdvance() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("marco_v28_live_ai_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let (_, aiService) = try makeUnlockedAiService(storageDir: tempDir)

        V28AiMockURLProtocol.setHandler { req in
            // Simulate 90ms LLM latency (> 25ms cue interval!) so older cancelling implementations would abort 100% of cues
            Thread.sleep(forTimeInterval: 0.09)
            let bodyStr = Self.readBodyString(req)
            if bodyStr.contains("\"items\"") || bodyStr.contains("待精译队列") {
                // Parse micro-batch indices
                var itemsOut: [[String: Any]] = []
                if let reqObj = (try? JSONSerialization.jsonObject(with: Data(bodyStr.utf8))) as? [String: Any],
                   let msgs = reqObj["messages"] as? [[String: Any]],
                   let userStr = msgs.last?["content"] as? String,
                   let start = userStr.firstIndex(of: "["),
                   let end = userStr.lastIndex(of: "]"),
                   let arr = (try? JSONSerialization.jsonObject(with: Data(String(userStr[start...end]).utf8))) as? [[String: Any]]
                {
                    for entry in arr {
                        let idx = (entry["i"] as? NSNumber)?.intValue ?? 0
                        let txt = (entry["t"] as? String) ?? ""
                        itemsOut.append(["i": idx, "t": "译：\(txt)"])
                    }
                }
                let inner = try JSONSerialization.data(withJSONObject: ["items": itemsOut])
                let resp = try JSONSerialization.data(withJSONObject: [
                    "choices": [["message": ["content": String(decoding: inner, as: UTF8.self)]]],
                    "usage": ["prompt_tokens": 20, "completion_tokens": 20],
                ])
                return (200, resp)
            } else {
                var cueLine = "未知"
                if let reqObj = (try? JSONSerialization.jsonObject(with: Data(bodyStr.utf8))) as? [String: Any],
                   let msgs = reqObj["messages"] as? [[String: Any]],
                   let userStr = msgs.last?["content"] as? String,
                   let r = userStr.range(of: "当前台词：\n")
                {
                    cueLine = String(userStr[r.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
                }
                let resp = try JSONSerialization.data(withJSONObject: [
                    "choices": [["message": ["content": "译：\(cueLine)"]]],
                    "usage": ["prompt_tokens": 15, "completion_tokens": 12],
                ])
                return (200, resp)
            }
        }

        let translator = RealtimeAiSubtitleTranslator(aiService: aiService, maxConcurrentWorkers: 2, maxMicroBatchSize: 4)
        let delivered = V28LockedBox<[String: String]>([:])
        let cues = [
            ("Winter is coming.", Int64(1_000)),
            ("Hold the door!", Int64(2_200)),
            ("The North remembers.", Int64(3_400)),
            ("Valar Morghulis.", Int64(4_600)),
        ]

        for (text, ts) in cues {
            _ = translator.enqueueLiveCue(
                rawText: text,
                timestampMs: ts,
                workTitle: "权力的游戏",
                episodeName: "S01E01",
                mode: .replaceMatched,
                style: .bilingualZhTop,
                onDelivered: { delivery in
                    delivered.withLock { $0[delivery.normalizedKey] = delivery.translatedText }
                }
            )
            // Advance dialogue every 20ms while LLM takes 90ms — ZERO cues may be cancelled!
            try await Task.sleep(nanoseconds: 20_000_000)
        }

        let deadline = Date().addingTimeInterval(3.0)
        while Date() < deadline && delivered.value.count < cues.count {
            try await Task.sleep(nanoseconds: 30_000_000)
        }

        let finalMap = delivered.value
        XCTAssertEqual(finalMap.count, 4, "All 4 rapid live subtitle cues MUST finish without self-cancellation: \(finalMap)")
        XCTAssertEqual(finalMap["Winter is coming."], "译：Winter is coming.")
        XCTAssertEqual(finalMap["Valar Morghulis."], "译：Valar Morghulis.")
        XCTAssertEqual(translator.transcriptSnapshot().count, 4)

        // 0ms synchronous cache hit on replay
        let cached = translator.cachedLiveDelivery(
            for: "Hold the door!",
            timestampMs: 2_200,
            style: .bilingualZhTop
        )
        XCTAssertNotNil(cached)
        XCTAssertEqual(cached?.renderedText, "译：Hold the door!\nHold the door!")
    }

    // MARK: - 4. Sliding-Window CJK Polish, Dynamic Seek Re-Anchoring & Contextual Scene / Slang Skills

    func testRealtimeAiSubtitleTranslatorSlidingWindowReanchorsOnSeekAndExplainsSlang() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("marco_v28_doc_ai_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let (_, aiService) = try makeUnlockedAiService(storageDir: tempDir)
        let batchAnchors = V28LockedBox<[[Int]]>([])

        V28AiMockURLProtocol.setHandler { req in
            let bodyStr = Self.readBodyString(req)
            if let reqObj = (try? JSONSerialization.jsonObject(with: Data(bodyStr.utf8))) as? [String: Any],
               let msgs = reqObj["messages"] as? [[String: Any]],
               let userStr = msgs.last?["content"] as? String
            {
                if userStr.contains("字幕片段："),
                   let start = userStr.firstIndex(of: "["),
                   let end = userStr.lastIndex(of: "]"),
                   let arr = (try? JSONSerialization.jsonObject(with: Data(String(userStr[start...end]).utf8))) as? [[String: Any]]
                {
                    Thread.sleep(forTimeInterval: 0.05)
                    var indices: [Int] = []
                    var outItems: [[String: Any]] = []
                    for item in arr {
                        let idx = (item["i"] as? NSNumber)?.intValue ?? 0
                        let txt = (item["t"] as? String) ?? ""
                        indices.append(idx)
                        outItems.append(["i": idx, "t": "润色：\(txt)"])
                    }
                    batchAnchors.withLock { $0.append(indices) }
                    let inner = try JSONSerialization.data(withJSONObject: ["items": outItems])
                    let resp = try JSONSerialization.data(withJSONObject: [
                        "choices": [["message": ["content": String(decoding: inner, as: UTF8.self)]]],
                        "usage": ["prompt_tokens": 25, "completion_tokens": 25],
                    ])
                    return (200, resp)
                }
                if userStr.contains("目标台词：") {
                    let inner = try JSONSerialization.data(withJSONObject: [
                        "literal": "破冰问候",
                        "subtext": "角色试图缓解紧张对峙气氛",
                        "culturalNote": "美剧常见双关冷幽默",
                    ])
                    let resp = try JSONSerialization.data(withJSONObject: [
                        "choices": [["message": ["content": String(decoding: inner, as: UTF8.self)]]],
                        "usage": ["prompt_tokens": 18, "completion_tokens": 22],
                    ])
                    return (200, resp)
                }
                if userStr.contains("刚刚播放的实时对白：") {
                    let inner = try JSONSerialization.data(withJSONObject: [
                        "sceneSummary": "主角在审讯室试探对方底牌",
                        "subtext": "台词停顿暗示幕后另有隐情",
                        "emotionTone": "暗流涌动",
                    ])
                    let resp = try JSONSerialization.data(withJSONObject: [
                        "choices": [["message": ["content": String(decoding: inner, as: UTF8.self)]]],
                        "usage": ["prompt_tokens": 20, "completion_tokens": 24],
                    ])
                    return (200, resp)
                }
            }
            let fallback = try JSONSerialization.data(withJSONObject: [
                "choices": [["message": ["content": "这是一段无剧透的上下文解答。"]]],
                "usage": ["prompt_tokens": 10, "completion_tokens": 10],
            ])
            return (200, fallback)
        }

        // Build 24 ALL-CJK rough machine-translated cues (0s .. 120s, 5s each) — verify overwriteIncomplete + polishWhenAllCjk=true refines all 24!
        var srtLines: [String] = []
        for i in 0..<24 {
            let s = i * 5
            let e = s + 4
            let sm = s / 60, ss = s % 60
            let em = e / 60, es = e % 60
            srtLines.append("\(i + 1)")
            srtLines.append(String(format: "00:%02d:%02d,000 --> 00:%02d:%02d,000", sm, ss, em, es))
            srtLines.append("生硬机翻台词第\(i + 1)句")
            srtLines.append("")
        }
        let rawSrt = srtLines.joined(separator: "\n")

        let translator = RealtimeAiSubtitleTranslator(aiService: aiService)
        let finishedResult = V28LockedBox<AiSubtitleRefinementResult?>(nil)

        translator.startDocumentSlidingWindowTranslation(
            rawSubtitle: rawSrt,
            workTitle: "暗夜追凶",
            episodeName: "第 1 集",
            mode: .overwriteIncomplete,
            style: .bilingualZhTop,
            videoDurationMs: 120_000,
            initialPlayheadMs: 0,
            polishWhenAllCjk: true,
            urgentBatchSize: 4,
            lookaheadBatchSize: 4,
            onBatchProgress: { completed, _, _ in
                if completed == 4 {
                    // Simulate user seeking straight to 01:15 (75,000ms -> cue index 15) right after batch 1!
                    translator.updatePlayheadPosition(75_000)
                }
            },
            onCompleted: { res in
                finishedResult.value = res
            },
            onFailed: { err in
                XCTFail("Sliding window translation failed unexpectedly: \(err)")
            }
        )

        let deadline = Date().addingTimeInterval(4.0)
        while Date() < deadline && finishedResult.value == nil {
            try await Task.sleep(nanoseconds: 30_000_000)
        }

        let res = try XCTUnwrap(finishedResult.value)
        XCTAssertEqual(res.refinedCount, 24, "polishWhenAllCjk=true must refine all 24 CJK lines instead of returning 0")
        let recordedBatches = batchAnchors.value
        XCTAssertGreaterThanOrEqual(recordedBatches.count, 3)
        XCTAssertEqual(recordedBatches[0], [0, 1, 2, 3], "Batch 1 must start at initialPlayheadMs=0")
        XCTAssertTrue(
            recordedBatches.dropFirst().prefix(2).contains(where: { $0.contains(15) }),
            "Seeking to 75,000ms (cue 15) must dynamically re-anchor an upcoming urgent batch to cue 15: \(recordedBatches)"
        )

        let slang = try await translator.explainDialogueCue(
            cueText: "Break the ice.",
            translatedText: "打破僵局。",
            workTitle: "暗夜追凶",
            episodeName: "第 1 集",
            timestampMs: 75_000
        )
        XCTAssertEqual(slang.literalMeaningZh, "破冰问候")
        XCTAssertTrue(slang.culturalOrSlangNoteZh.contains("幽默"))

        let insight = try await translator.analyzeCurrentScene(
            workTitle: "暗夜追凶",
            episodeName: "第 1 集",
            episodeNumber: 1,
            timestampMs: 75_000
        )
        XCTAssertEqual(insight.timestampLabel, "01:15")
        XCTAssertTrue(insight.sceneSummaryZh.contains("审讯室"))
    }

    // MARK: - 5. On-Demand Module Management System (MPV / Python / JS / CSP / Shaders / HLS / OpenCC / IPTV)

    func testMarcoModuleManagerLifecycleHooksSecurityAndMultiSourceAdaptations() async throws {
        let tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("marco_v28_modules_\(UUID().uuidString)", isDirectory: true)
        let suiteName = "marco.v28.modules.test.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer {
            try? FileManager.default.removeItem(at: tempRoot)
            defaults.removePersistentDomain(forName: suiteName)
            MarcoModuleManager.shared.resetAllModulesToDefaults()
        }

        let manager = MarcoModuleManager(
            rootDirectory: tempRoot,
            userDefaults: defaults,
            stateStorageKey: "test.state",
            syncSpiderRegistry: false
        )

        // 1. Catalog completeness: 3 core engines + 12 on-demand expansion modules
        let allItems = manager.allCatalogItems()
        let coreItems = allItems.filter(\.descriptor.isCoreEngine)
        let expansionItems = allItems.filter { !$0.descriptor.isCoreEngine }
        XCTAssertEqual(coreItems.count, 3)
        XCTAssertEqual(expansionItems.count, 12)
        XCTAssertTrue(manager.isCoreEngineEnabled(MarcoModuleManager.coreMpvEngineId))
        XCTAssertTrue(manager.isCoreEngineEnabled(MarcoModuleManager.corePythonEngineId))
        XCTAssertTrue(manager.isCoreEngineEnabled(MarcoModuleManager.coreJsEngineId))

        // 2. Security validation: path traversal & non-HTTPS URLs rejected
        XCTAssertThrowsError(try MarcoModuleManager.validateRelativeModuleFilePath("../escape.py"))
        XCTAssertThrowsError(try MarcoModuleManager.validateRelativeModuleFilePath("/etc/passwd"))
        XCTAssertThrowsError(try MarcoModuleManager.validateRelativeModuleFilePath(".hidden/secret.js"))
        XCTAssertThrowsError(try MarcoModuleManager.validateRemoteHttpsOrLoopbackURL("http://remote.example/mod.json"))
        XCTAssertNoThrow(try MarcoModuleManager.validateRemoteHttpsOrLoopbackURL("https://repo.example/index.json"))

        // 3. 1-tap Recommended Suite installation & real disk materialization + SHA-256 verification
        let installedRecs = try await manager.installRecommendedBundle()
        XCTAssertGreaterThanOrEqual(installedRecs.count, 9)
        XCTAssertGreaterThan(manager.totalInstalledDiskBytes, 1_500)
        for rec in installedRecs {
            XCTAssertEqual(rec.sha256.count, 64, "Installed module \(rec.moduleId) must record full SHA-256 digest")
            XCTAssertFalse(rec.files.isEmpty)
        }

        // 4. Shader pack preset switching materializes real .glsl files on disk
        let defaultShaders = manager.activeCustomGlslShaderPaths()
        XCTAssertEqual(defaultShaders.count, 1)
        XCTAssertTrue(defaultShaders[0].hasSuffix("CAS_Sharpen.glsl"))
        XCTAssertTrue(FileManager.default.fileExists(atPath: defaultShaders[0]))

        try manager.setModuleActivePreset(id: MarcoModuleManager.mpvCinemaShaderPackId, presetId: "combo_cas_deband")
        let comboShaders = manager.activeCustomGlslShaderPaths()
        XCTAssertEqual(comboShaders.count, 2)
        XCTAssertTrue(comboShaders[0].hasSuffix("Deband_Smooth.glsl"))
        XCTAssertTrue(comboShaders[1].hasSuffix("CAS_Sharpen.glsl"))

        // 5. Audio DSP (linear FFmpeg units, never dB suffix), MPV universal protocol, Python stdlib pack, JS polyfill & anti-hotlink headers
        try manager.setModuleActivePreset(id: MarcoModuleManager.mpvCinemaAudioDspId, presetId: "night_compressor")
        let audioAf = try XCTUnwrap(manager.extraMpvAudioFilterExpression())
        XCTAssertTrue(audioAf.contains("acompressor=threshold=0.1"))
        XCTAssertFalse(audioAf.contains("dB"), "FFmpeg acompressor threshold/makeup must use linear scalars, not dB suffix")
        XCTAssertTrue(manager.extraMpvProperties(isLive: false)["demuxer-lavf-o"]?.contains("discardcorrupt") == true)

        let pySupport = manager.injectedPythonSupportFiles()
        XCTAssertNotNil(pySupport.files["marco_py_compat.py"])
        XCTAssertNotNil(pySupport.files["pyquery_lite.py"])
        XCTAssertTrue(pySupport.bootstrapImportLine.contains("marco_py_compat.install()"))

        XCTAssertTrue(manager.injectedJavaScriptPreamble().contains("__marcoJsCompatPolyfillInstalled"))

        let hotlinkHeaders = manager.extraAntiHotlinkHeaders(for: URL(string: "https://vod.example/stream/index.m3u8")!)
        XCTAssertEqual(hotlinkHeaders["Referer"], "https://vod.example/")
        XCTAssertNotNil(hotlinkHeaders["User-Agent"])
        // Presigned S3/OSS and Netdisk URLs must NEVER receive forged Referer/UA headers
        XCTAssertTrue(
            manager.extraAntiHotlinkHeaders(for: URL(string: "https://cdn.example/video.mp4?X-Amz-Signature=abc123")!).isEmpty
        )
        XCTAssertTrue(
            manager.extraAntiHotlinkHeaders(for: URL(string: "https://drive.quark.cn/file/stream.m3u8")!).isEmpty
        )

        // 6. Subtitle Traditional -> idiomatic Mainland Simplified conversion (while preserving Japanese Kana & ASS Font headers!)
        let subInput = """
        [V4+ Styles]
        Style: Default,微軟正黑體,22
        東京の電話は繋がらない
        史蒂芬在太空船上用雷射修復硬碟與記憶體
        """
        let convertedSub = manager.applySubtitleCjkAndTimelineEnhancement(subInput)
        XCTAssertTrue(convertedSub.contains("Style: Default,微軟正黑體,22"), "ASS Style font header must not be altered")
        XCTAssertTrue(convertedSub.contains("東京の電話は繋がらない"), "Japanese Kana lines must preserve Kanji intact")
        XCTAssertTrue(convertedSub.contains("斯蒂芬在宇宙飞船上用激光修复硬盘与内存"))

        // 7. Live shared integration: HLS ad-block expansion + CSP SpiderPluginRegistry sync + IPTV channel alias merge
        _ = try await MarcoModuleManager.shared.installModule(id: MarcoModuleManager.hlsAdblockPlusId)
        _ = try await MarcoModuleManager.shared.installModule(id: MarcoModuleManager.cspAdapterBridgePackId)
        _ = try await MarcoModuleManager.shared.installModule(id: MarcoModuleManager.liveIptvProtocolPackId)
        let m3u8WithPreroll = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXTINF:5.0,
        https://vod.example/preroll/ad0.ts
        #EXT-X-DISCONTINUITY
        #EXTINF:6.0,
        https://vod.example/main/ep01_001.ts
        #EXTINF:6.0,
        https://vod.example/main/ep01_002.ts
        #EXTINF:6.0,
        https://vod.example/main/ep01_003.ts
        #EXT-X-ENDLIST
        """
        let stripped = LocalHeaderProxyServer.stripHlsAdsIfVod(
            m3u8WithPreroll,
            origin: URL(string: "https://vod.example/main/index.m3u8")!,
            enabled: true,
            isLive: false
        )
        XCTAssertEqual(stripped.removedSegments, 1, "Installed HLS adblock module must strip /preroll/ discontinuity block")
        XCTAssertFalse(stripped.playlist.contains("/preroll/ad0.ts"))

        let cspMacCmsSite = CmsSite(
            key: "csp_demo_maccms",
            name: "MacCMS JSON Demo",
            type: 3,
            api: "csp_MacCmsJson",
            ext: "https://cms.example/api.php/provide/vod/"
        )
        let matchedRule = try XCTUnwrap(
            SpiderPluginRegistry.shared.matchAdapterRule(for: cspMacCmsSite),
            "Installing spider.adapter.csp-bridge-pack must auto-register local CSP MacCMS/JSON translation rules"
        )
        XCTAssertEqual(matchedRule.materializeSite(cspMacCmsSite).api, "csp_LocalScript.js")

        let builtinAppV2Site = CmsSite(key: "native_appv2", name: "BuiltIn AppYsV2", type: 3, api: "csp_AppYsV2", ext: "https://cms.example/api.php/app/")
        XCTAssertNil(
            SpiderPluginRegistry.shared.matchAdapterRule(for: builtinAppV2Site),
            "CSP adapter module must NEVER hijack natively built-in csp_AppYsV2 sites"
        )

        XCTAssertEqual(
            LiveChannelOrganizer.canonicalChannelKey("凤凰中文 HD"),
            LiveChannelOrganizer.canonicalChannelKey("鳳凰衛視中文台 [1080P]"),
            "Installed IPTV module must merge 凤凰中文 and 鳳凰衛視中文台 to identical canonical key"
        )

        // 8. Custom JSON module import + custom repository sync (minimal fields) + clean uninstall
        let customJson = """
        {
          "id": "user.custom.deband-tweak",
          "title": "自定义去色带微调包",
          "version": "1.0.1",
          "category": "mpv_playback",
          "summary": "用户自定义 MPV 去色带参数扩展",
          "adaptedTargets": ["MPV"],
          "licenseSpdx": "MIT",
          "files": { "tweak.conf": "deband=yes" },
          "mpvProperties": { "  DEBAND ": "yes" }
        }
        """
        let customRec = try await manager.importModulePackage(fromJsonOrUrl: customJson)
        XCTAssertEqual(customRec.moduleId, "user.custom.deband-tweak")
        XCTAssertEqual(manager.extraMpvProperties(isLive: false)["deband"], "yes")

        manager.setRemoteFetcherForTesting { _ in
            let repoJson = """
            {
              "name": "测试扩展源仓库",
              "modules": [
                {
                  "id": "community.js.extra-helper",
                  "title": "社区 JS 辅助模块"
                }
              ]
            }
            """
            return Data(repoJson.utf8)
        }
        let syncedCount = try await manager.syncCustomRepository(url: "https://repo.example/modules.json")
        XCTAssertEqual(syncedCount, 1)
        XCTAssertNotNil(manager.item(forModuleId: "community.js.extra-helper"))

        try manager.uninstallModule(id: "user.custom.deband-tweak")
        XCTAssertNil(manager.extraMpvProperties(isLive: false)["deband"])
    }

    // MARK: - 9. Structured Release Changelog Document Parser (Subpage Model)

    func testReleaseChangelogDocumentParsesMarkdownTablesNestedBulletsInlineCodeAndStripsHtmlComments() {
        let markdown = """
        # Marco Movie iOS / iPadOS 0.9.3（构建号 131）

        发布日期：2026-12-25。

        ## 主要修复与优化

        - **60FPS 原速（`1.0x`）与高倍速（`>1.0x`）画面平滑度彻底重构**：
          - 移除 `MMMpvNativeBridge.mm` 中阻塞时钟线程的 `glClientWaitSync` 等待。
          - 在 `>= 48fps` 资源下解锁 **120Hz** 高刷区间。
        - **按需「模块管理」中心**：支持 MPV、Python 与 JS 扩展包一键安装。

        ## 包信息与下载

        - iOS 15.0 及以上选择 `MarcoMovie-0.9.3-ios-iphone-ipad-unsigned.ipa`。
        - iOS 14 选择 `MarcoMovie-0.9.3-ios14-unsigned.ipa`。

        ## 验证范围

        <!-- publish-after: 2026-12-28T03:25:00Z -->

        - CI 构建提交：[`4d0ceddb`](https://github.com/Pilipala9919/MarcoMovie/commit/4d0ceddb67af35bfe4b1a3d4500296688b20aa10)
        - CI 验证记录：[Run #51793765403](https://github.com/Pilipala9919/MarcoMovie/actions/runs/51793765403)

        ## 文件校验（SHA-256）

        | 文件 | 大小 / 说明 | SHA-256 |
        |---|---|---|
        | `MarcoMovie-0.9.3-ios-iphone-ipad-unsigned.ipa` | 67591933（iOS 15.0+ 主包，推荐） | `0f775c56525a4b7bf2552b83cf0a4f31e75822f8e39435421ad4534ead315219` |
        | `MarcoMovie-ios-v0.9.3-source.zip` | 见 Release 页 | 对应主线提交完整源码包 |
        """

        let doc = AppUpdateService.parseChangelogDocument(markdown)
        XCTAssertEqual(doc.headline, "Marco Movie iOS / iPadOS 0.9.3（构建号 131）")
        XCTAssertEqual(doc.publishedDateText, "2026-12-25")
        XCTAssertEqual(doc.sections.count, 4)
        XCTAssertEqual(doc.sections[0].kind, .highlights)
        XCTAssertEqual(doc.sections[1].kind, .packages)
        XCTAssertEqual(doc.sections[2].kind, .verification)
        XCTAssertEqual(doc.sections[3].kind, .checksums)
        XCTAssertFalse(doc.plainTextForCopy.contains("publish-after"))
        XCTAssertFalse(doc.plainTextForCopy.contains("|---|"))
        XCTAssertTrue(doc.plainTextForCopy.contains("64.5 MB"))

        // Verify FeatureItem preserves inline code spans inside bold titles and nested sub-bullets
        if case let .featureList(features) = doc.sections[0].blocks.first {
            XCTAssertEqual(features.count, 2)
            XCTAssertEqual(features[0].details.count, 2)
            XCTAssertTrue(
                features[0].titleRuns.contains(.code("1.0x", isBold: true)),
                "Inline code span inside leading **bold** title must preserve code + bold styling"
            )
            XCTAssertTrue(
                features[0].details[1].contains(.text("120Hz", isBold: true)),
                "Inline **120Hz** inside sub-bullet must parse as bold run without raw ** delimiters"
            )
        } else {
            XCTFail("Expected .featureList in highlights section")
        }

        // Verify Markdown links with code label [`4d0ceddb`](url) collapse clean label without raw URL
        if case let .bulletList(items) = doc.sections[2].blocks.first {
            XCTAssertEqual(items.count, 2)
            XCTAssertTrue(
                items[0].contains {
                    if case let .link(label, _, isCode, _) = $0 {
                        return label == "4d0ceddb" && isCode
                    }
                    return false
                }
            )
        } else {
            XCTFail("Expected .bulletList in verification section")
        }

        // Verify table parsing & SHA-256 extraction
        if case let .table(headers, rows) = doc.sections[3].blocks.first {
            XCTAssertEqual(headers, ["文件", "大小 / 说明", "SHA-256"])
            XCTAssertEqual(rows.count, 2)
            XCTAssertEqual(rows[0].cells[0], "MarcoMovie-0.9.3-ios-iphone-ipad-unsigned.ipa")
            XCTAssertEqual(
                AppUpdateService.humanizedTableSizeDetail(rows[0].cells[1]),
                "64.5 MB（iOS 15.0+ 主包，推荐）"
            )
            XCTAssertEqual(
                AppUpdateService.extractSha256HexDigest(rows[0].cells[2]),
                "0f775c56525a4b7bf2552b83cf0a4f31e75822f8e39435421ad4534ead315219"
            )
            XCTAssertNil(AppUpdateService.extractSha256HexDigest(rows[1].cells[2]))
        } else {
            XCTFail("Expected .table in checksums section")
        }

        // Verify Python dunder identifiers inside bold titles & fenced code blocks
        let edgeMarkdown = """
        ## 引擎细节
        - **修复 Python __init__ 与 foo__bar__ 解析**：兼容 **CPython** 运行时。
        ```ini
        # mpv option sample
        hr-seek=default
        ```
        """
        let edgeDoc = AppUpdateService.parseChangelogDocument(edgeMarkdown)
        XCTAssertEqual(edgeDoc.sections.count, 1)
        if case let .featureList(edgeFeatures)? = edgeDoc.sections[0].blocks.first {
            let joinedTitle = edgeFeatures[0].titleRuns.map(\.plainText).joined()
            XCTAssertEqual(joinedTitle, "修复 Python __init__ 与 foo__bar__ 解析")
            XCTAssertTrue(edgeFeatures[0].titleRuns.allSatisfy {
                if case let .text(_, isBold) = $0 { return isBold }
                return true
            })
        } else {
            XCTFail("Expected .featureList in edgeDoc")
        }
        XCTAssertTrue(
            edgeDoc.sections[0].blocks.contains(.codeBlock("# mpv option sample\nhr-seek=default")),
            "Fenced code block must preserve # comment lines without misparsing them as headings"
        )

        // Empty fallback must remain clean and non-empty
        let emptyDoc = AppUpdateService.parseChangelogDocument("   \n  ", fallbackTitle: "Marco Movie v0.9.3")
        XCTAssertEqual(emptyDoc.headline, "Marco Movie v0.9.3")
        XCTAssertEqual(emptyDoc.sections.count, 1)
    }
}
