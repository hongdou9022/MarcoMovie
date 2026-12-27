// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class DanmuLanePlannerTests: XCTestCase {
    func testPartialAreaAndSubtitleCeiling() {
        func rows(_ height: CGFloat, _ bottom: CGFloat, _ area: Double) -> Int {
            DanmuLanePlanner.rowCount(height: height, top: 10, bottom: bottom, area: area,
                                      pitch: 35, limit: 14)
        }
        XCTAssertEqual(rows(78, 0, 0.5), 0)
        XCTAssertEqual(rows(80, 0, 0.5), 1)
        XCTAssertEqual(rows(405, 64, 0.75), 8)
        XCTAssertEqual(rows(405, 161, 0.75), 6)
        XCTAssertEqual(rows(720, 64, 1), 14)
        XCTAssertEqual(rows(96, 64, 1), 0)
    }

    func testDenseRowsWaitOnlyForEarliestSafeGapAndKeepOriginalDeadline() {
        for width: CGFloat in [720, 1280] {
            for bottom in [false, true] {
                func plan(_ rows: Int, _ remaining: Int64, _ allow: Bool) -> DanmuLanePlanner.Placement? {
                    var p = DanmuLanePlanner(width: width, rows: rows, textWidth: 120,
                                              speed: 0, remainingMs: remaining)
                    for row in 0..<rows {
                        p.occupy(row: row, x: width / 2, textWidth: 112,
                                 speed: 100, remainingMs: 6_000)
                    }
                    return p.placement(bottom: bottom, allowWait: allow)
                }
                XCTAssertEqual(plan(10, 4000, true)?.row, bottom ? 9 : 0)
                XCTAssertEqual(plan(10, 4000, true)?.waitMs, 2_000)
                XCTAssertEqual(plan(4, 3000, true)?.waitMs, 2_000)
                XCTAssertNil(plan(4, 2999, true))
                XCTAssertNil(plan(3, 4000, true))
                XCTAssertNil(plan(10, 4000, false))
            }
        }
    }

    func testMutualExclusionAndSafeSharedMotion() {
        var pin = DanmuLanePlanner(width: 720, rows: 2, textWidth: 120, speed: 0, remainingMs: 4000)
        pin.occupy(row: 0, x: 300, textWidth: 120, speed: 0, remainingMs: 100)
        pin.occupy(row: 1, x: 150, textWidth: 122, speed: 100, remainingMs: 2720)
        XCTAssertEqual(pin.placement(bottom: false, allowWait: true)?.row, 1)
        pin.occupy(row: 1, x: 151, textWidth: 122, speed: 100, remainingMs: 2730)
        XCTAssertNil(pin.placement(bottom: true, allowWait: true))

        var moving = DanmuLanePlanner(width: 720, rows: 2, textWidth: 120, speed: 100, remainingMs: 8400)
        moving.occupy(row: 0, x: 300, textWidth: 120, speed: 0, remainingMs: 2721)
        moving.occupy(row: 1, x: 300, textWidth: 120, speed: 0, remainingMs: 2720)
        XCTAssertEqual(moving.placement(bottom: false, allowWait: false)?.row, 1)
        moving.occupy(row: 1, x: 450, textWidth: 120, speed: 60, remainingMs: 9500)
        XCTAssertNil(moving.placement(bottom: false, allowWait: false))
    }
}
