// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// A trial starts before URL resolution and spans all decoder attempts for one
/// route. The mini player and fullscreen controller share it through handoff.
public struct PlaybackRouteTrial: Sendable {
    public let id = UUID()
    public private(set) var firstFrameMs: Int?
    public private(set) var stalls = 0
    public private(set) var recoveries = 0
    public private(set) var failed = false
    public private(set) var hasReopenedVideo = false
    private let started: TimeInterval
    private var waitingSince: TimeInterval?
    private var ignoreUntil: TimeInterval

    public init(now: TimeInterval) {
        started = now
        ignoreUntil = now
    }

    public mutating func firstFrame(at now: TimeInterval) -> Bool {
        guard !failed, firstFrameMs == nil, now.isFinite, now >= started else { return false }
        firstFrameMs = Int((min(300, now - started) * 1000).rounded())
        return true
    }

    public mutating func interrupt(at now: TimeInterval) {
        waitingSince = nil
        ignoreUntil = now + 2
    }

    /// Ignore initial buffering, seeks, pauses, and short rebuffer notifications.
    public mutating func buffering(_ waiting: Bool, at now: TimeInterval) -> Bool {
        guard !failed, firstFrameMs != nil, now >= ignoreUntil, now.isFinite else { return false }
        if waiting {
            if waitingSince == nil { waitingSince = now }
            return false
        }
        defer { waitingSince = nil }
        guard let start = waitingSince, now - start >= 1.5 else { return false }
        stalls += 1
        return true
    }

    public mutating func recover(reopeningVideo: Bool = false) -> Bool {
        guard !failed, !reopeningVideo || !hasReopenedVideo else { return false }
        if reopeningVideo { hasReopenedVideo = true }
        waitingSince = nil
        recoveries += 1
        return true
    }

    public mutating func fail() -> Bool {
        guard !failed else { return false }
        failed = true
        waitingSince = nil
        return true
    }
}

/// Bounded local history of anonymous route keys and numeric outcomes. A
/// subsequent stall or failure replaces the first-frame result for that trial.
public struct PlaybackRouteHistory: Codable, Sendable {
    private struct Observation: Codable, Sendable {
        let id: UUID
        let key: String
        let date: TimeInterval
        let cost: Double
    }
    private var observations: [Observation] = []
    private static let lifetime: TimeInterval = 14 * 86400
    public init() {}

    public mutating func record(_ trial: PlaybackRouteTrial, key: String, now: TimeInterval) {
        guard !key.isEmpty, now.isFinite, trial.firstFrameMs != nil || trial.failed else { return }
        observations.removeAll { $0.id == trial.id || now - $0.date > Self.lifetime || $0.date > now }
        let startup = Double(trial.firstFrameMs ?? 0) / 1000
        let cost = trial.failed ? 30 : min(24, startup + Double(trial.stalls) * 4 + Double(trial.recoveries) * 3)
        observations.append(Observation(id: trial.id, key: key, date: now, cost: cost))
        if observations.count > 192 { observations.removeFirst(observations.count - 192) }
    }

    /// Lower is better. Blend with an untested route and discount older starts.
    public func cost(for key: String, now: TimeInterval) -> Double {
        var total = 5.0
        var weight = 1.0
        var count = 0
        for sample in observations.reversed() where sample.key == key {
            let age = now - sample.date
            guard (0...Self.lifetime).contains(age), (0...30).contains(sample.cost) else { continue }
            let w = 1 / (1 + age / 86400)
            total += sample.cost * w
            weight += w
            count += 1
            if count == 6 { break }
        }
        return total / weight
    }
}

/// Number of *different* lines is bounded separately from same-line decoder
/// recovery. An explicit retry or a new episode starts a fresh budget.
public struct PlaybackRouteRecovery: Sendable {
    public private(set) var visited: Set<Int> = []
    public var manual = false

    public init() {}

    public mutating func begin(line: Int, preservingAttempts: Bool) {
        if !preservingAttempts { visited.removeAll() }
        visited.insert(line)
    }

    public func allows(_ line: Int) -> Bool {
        !manual && visited.count < 3 && !visited.contains(line)
    }
}
