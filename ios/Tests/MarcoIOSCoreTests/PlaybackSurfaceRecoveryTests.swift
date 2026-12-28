// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class PlaybackSurfaceRecoveryTests: XCTestCase {
    func testLateCompletionCannotConfirmReplacementSurface() throws {
        var recovery = PlaybackSurfaceRecovery()
        recovery.arm()
        let old = try XCTUnwrap(recovery.ticket)
        recovery.arm()
        let current = try XCTUnwrap(recovery.ticket)
        recovery.didRender(ticket: old)
        XCTAssertEqual(recovery.check(now: 1, eligible: true), .redraw)
        recovery.didRender(ticket: current)
        XCTAssertEqual(recovery.check(now: 10, eligible: true), .none)
    }

    func testLostVideoDoesNotLoopEvenIfAudioKeepsAdvancing() {
        var recovery = PlaybackSurfaceRecovery()
        recovery.arm()
        XCTAssertEqual(recovery.check(now: 1, eligible: true), .redraw)
        XCTAssertEqual(recovery.check(now: 2, eligible: true), .none)
        XCTAssertEqual(recovery.check(now: 3, eligible: true), .reopen)
        XCTAssertEqual(recovery.check(now: 8, eligible: true), .none)
    }

    func testPauseDetachBufferingAndStopDoNotTriggerReopen() {
        var recovery = PlaybackSurfaceRecovery()
        recovery.arm()
        XCTAssertEqual(recovery.check(now: 1, eligible: true), .redraw)
        XCTAssertEqual(recovery.check(now: 2, eligible: false), .none)
        XCTAssertEqual(recovery.check(now: 300, eligible: false), .none)
        XCTAssertEqual(recovery.check(now: 301, eligible: true), .redraw)
        recovery.cancel()
        XCTAssertEqual(recovery.check(now: 310, eligible: true), .none)
    }
}
