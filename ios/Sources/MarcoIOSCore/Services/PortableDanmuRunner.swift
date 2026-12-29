// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import CryptoKit

private enum PortableDanmuScripts {
    static let files: Result<[String], Error> = Result {
        #if SWIFT_PACKAGE
        let bundle = Bundle.module
        #else
        let bundle = Bundle.main
        #endif
        return try [
            ("protocol", "870efdf15ab962fcdc1e39484689acbcb5e7442e1413e4c2c2ed22a7d5834f96"),
            ("engine", "93ff55bf53865773c9d7487259cd0a870ac7a8583b5b4902ea40ed8aa7b4a374")
        ].map { name, hash in
            guard let url = bundle.url(forResource: name, withExtension: "js", subdirectory: "portable-danmu"),
                  let data = try? Data(contentsOf: url), data.count <= 1_048_576,
                  SHA256.hash(data: data).map({ String(format: "%02x", $0) }).joined() == hash,
                  let source = String(data: data, encoding: .utf8) else { throw PortableDanmuError.invalid }
            return source
        }
    }
}

/// Shared across the mini-player and the full-screen player. Never retain transport responses.
private actor PortableDanmuLimits {
    static let shared = PortableDanmuLimits()
    private var cooldowns = DanmuCooldowns()
    private var active = 0
    private var now: TimeInterval { ProcessInfo.processInfo.systemUptime }
    func paused() -> [String] { cooldowns.active(now: now) }
    func pause(_ values: [String: Int]) { cooldowns.pause(values, now: now) }
    func send(_ work: PortableDanmuRequest, via transport: PortableDanmuRunner.Transport) async -> String {
        while active >= 8 {
            do { try await Task.sleep(nanoseconds: 15_000_000) } catch { return PortableDanmuHTTP.failure }
        }
        guard !Task.isCancelled, work.cool.isEmpty || !paused().contains(work.cool) else {
            return PortableDanmuHTTP.failure
        }
        active += 1
        defer { active -= 1 }
        return await transport(work)
    }
}

struct PortableDanmuRunner: PortableDanmuEngine {
    typealias Transport = @Sendable (PortableDanmuRequest) async -> String
    var transport: Transport = { await PortableDanmuHTTP($0).send() }
    private enum Event: Sendable {
        case response(Int, String)
        case wake(Int)
    }

    /// begin and tick return synchronously. QuickJS drains their microtasks, then
    /// take returns the next requests and timer delay. No promise holds the VM queue.
    func run(_ input: PortableDanmuQuery,
             preview: @escaping @Sendable ([PortableDanmuShow]) -> Void = { _ in }) async throws -> PortableDanmuResult {
        try Task.checkCancellation()
        let limits = PortableDanmuLimits.shared
        var query = input
        query.paused = await limits.paused()
        let vm = try QuickJSBridge(memoryLimitBytes: 96 * 1024 * 1024, maxStackBytes: 512 * 1024,
                                   isPrivate: true, danmuOnly: true)
        defer { vm.close() }
        let budget = input.method == "window" ? 9.0 : input.supplement == true ? 4.7 : 6.5
        let deadline = ProcessInfo.processInfo.systemUptime + budget
        func remaining() throws -> Double {
            try Task.checkCancellation()
            let seconds = deadline - ProcessInfo.processInfo.systemUptime
            guard seconds > 0 else { throw PortableDanmuError.deadline }
            return seconds
        }
        for script in try PortableDanmuScripts.files.get() {
            _ = try await vm.evaluateAsync(script, timeoutSeconds: remaining())
        }
        _ = try await vm.evaluateAsync("""
            globalThis.ctStart = s => { ctDanmu.begin(s); };
            globalThis.ctStep = s => { ctDanmu.tick(s); };
            globalThis.ctRead = () => ctDanmu.take();
            void 0
            """, timeoutSeconds: remaining())
        let json = String(decoding: try JSONEncoder().encode(query), as: UTF8.self)
        _ = try await vm.callGlobalFunctionAsync("ctStart", arguments: [json], timeoutSeconds: remaining())

        let (events, channel) = AsyncStream<Event>.makeStream()
        var iterator = events.makeAsyncIterator()
        var pending = [PortableDanmuRequest]()
        var jobs = [Int: Task<Void, Never>]()
        var wake: Task<Void, Never>?
        var applied = Set<String>()
        defer {
            channel.finish()
            wake?.cancel()
            for task in jobs.values { task.cancel() }
        }

        var replies = "[]"
        for turn in 0..<2048 {
            _ = try await vm.callGlobalFunctionAsync("ctStep", arguments: [replies], timeoutSeconds: remaining())
            let raw = try await vm.callGlobalFunctionAsync("ctRead", timeoutSeconds: remaining())
            let packet = try JSONDecoder().decode(PortableDanmuPacket.self, from: Data(raw.utf8))
            let pauses = packet.pauses.filter { applied.insert($0.key).inserted }
            if !pauses.isEmpty { await limits.pause(pauses) }
            try Task.checkCancellation()
            for group in packet.groups { preview(group) }
            if let result = packet.result {
                guard result.failed != true else { throw PortableDanmuError.unavailable }
                return result
            }
            let removed = Set(packet.abort)
            for id in removed { jobs.removeValue(forKey: id)?.cancel() }
            pending.append(contentsOf: packet.work)
            pending.removeAll { removed.contains($0.id) }
            while jobs.count < 6, !pending.isEmpty {
                let request = pending.removeFirst()
                guard jobs[request.id] == nil else { throw PortableDanmuError.invalid }
                jobs[request.id] = Task {
                    let reply = await limits.send(request, via: transport)
                    if !Task.isCancelled { channel.yield(.response(request.id, reply)) }
                }
            }
            replies = "[]"
            if packet.wait <= 0 { continue }
            let delay = min(Double(packet.wait) / 1000, try remaining())
            wake = Task {
                do { try await Task.sleep(nanoseconds: UInt64(delay * 1e9)) } catch { return }
                channel.yield(.wake(turn))
            }
            eventLoop: while let event = await iterator.next() {
                switch event {
                case .wake(let generation):
                    if generation == turn { break eventLoop }
                case .response(let id, let value):
                    guard jobs.removeValue(forKey: id) != nil else { continue }
                    let batch: [[Any]] = [[id, value]]
                    let bytes = try JSONSerialization.data(withJSONObject: batch)
                    guard bytes.count <= 24 * 1024 * 1024 else { throw PortableDanmuError.invalid }
                    replies = String(decoding: bytes, as: UTF8.self)
                    break eventLoop
                }
            }
            wake?.cancel()
        }
        throw PortableDanmuError.deadline
    }
}
