// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// One physical row grid for scrolling, top and bottom comments. Times are relative
/// to the same playback frame, including comments which have not yet become visible.
public struct DanmuLanePlanner {
    public static let pinLifetimeMs: Int64 = 4_000
    public static let minimumReadMs: Int64 = 1_000
    public static let gap: CGFloat = 28

    public struct Placement: Equatable {
        public let row: Int
        public let waitMs: Int64
    }

    private let width: CGFloat
    private let rows: Int
    private let speed: CGFloat
    private let left: CGFloat
    private let right: CGFloat
    private let remainingMs: Int64
    private var clearAfter: [Int64]

    public static func rowCount(height: CGFloat, top: CGFloat, bottom: CGFloat,
                                area: Double, pitch: CGFloat, limit: Int) -> Int {
        let available = max(0, height - top)
        let usable = min(available * CGFloat(area), available - max(0, bottom))
        guard usable.isFinite, pitch > 0, usable >= pitch else { return 0 }
        return max(0, min(limit, Int(usable / pitch)))
    }

    /// A speed of zero denotes an incoming fixed comment.
    public init(width: CGFloat, rows: Int, textWidth: CGFloat, speed: CGFloat, remainingMs: Int64) {
        self.width = width
        self.rows = max(0, rows)
        self.speed = speed
        self.remainingMs = remainingMs
        left = floor((width - textWidth) / 2)
        right = left + textWidth
        clearAfter = Array(repeating: 0, count: self.rows)
    }

    public mutating func occupy(row: Int, x: CGFloat, textWidth: CGFloat,
                                speed otherSpeed: CGFloat, remainingMs otherMs: Int64) {
        guard row >= 0, row < rows, otherMs > 0 else { return }
        let tail = x + textWidth
        if speed > 0 {
            // Require separation until the leader exits or the fixed text expires.
            let separation = width - tail - Self.gap
            let overlap = otherSpeed > 0 ? max(0, tail) / otherSpeed : CGFloat(otherMs) / 1_000
            if separation < max(0, speed - otherSpeed) * overlap { clearAfter[row] = .max }
        } else if otherSpeed == 0 {
            clearAfter[row] = .max
        } else {
            // A moving comment can share the row before reaching the pin or after passing it.
            if x - otherSpeed * CGFloat(remainingMs) / 1_000 >= right + Self.gap { return }
            let distance = tail - max(0, left - Self.gap)
            if distance > 0 {
                let wait = min(otherMs, Int64(ceil(distance * 1_000 / otherSpeed)))
                clearAfter[row] = max(clearAfter[row], wait)
            }
        }
    }

    public func placement(bottom: Bool, allowWait: Bool) -> Placement? {
        let pin = speed == 0
        guard remainingMs >= (pin ? Self.minimumReadMs : 1) else { return nil }
        var best: Placement?
        for index in 0..<rows {
            let row = bottom ? rows - 1 - index : index
            let delay = clearAfter[row]
            if delay == 0 { return Placement(row: row, waitMs: 0) }
            if pin && allowWait && rows >= 4 && delay <= remainingMs - Self.minimumReadMs
                && delay < (best?.waitMs ?? .max) {
                best = Placement(row: row, waitMs: delay)
            }
        }
        return best
    }
}
