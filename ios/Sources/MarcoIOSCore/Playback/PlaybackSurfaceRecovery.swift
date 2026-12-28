// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// A media clock can advance with no video output. Track just the interval
/// between restoring the inline renderer and receiving a fresh GPU completion.
public struct PlaybackSurfaceRecovery: Sendable {
    public enum Action: Equatable, Sendable { case none, redraw, reopen }
    private var generation: UInt64 = 0
    public private(set) var ticket: UInt64?
    private var startedAt: TimeInterval?
    private var retried = false

    public init() {}

    public mutating func arm() {
        generation &+= 1
        ticket = generation
        startedAt = nil
        retried = false
    }

    public mutating func cancel() { ticket = nil }

    public mutating func didRender(ticket: UInt64) {
        if ticket == self.ticket { cancel() }
    }

    public mutating func check(now: TimeInterval, eligible: Bool) -> Action {
        guard ticket != nil else { return .none }
        guard eligible else {
            startedAt = nil
            retried = false
            return .none
        }
        if !retried {
            retried = true
            startedAt = now
            return .redraw
        }
        guard let start = startedAt, now - start >= 2 else { return .none }
        cancel()
        return .reopen
    }
}
