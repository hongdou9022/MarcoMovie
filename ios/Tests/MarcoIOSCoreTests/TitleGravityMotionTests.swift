// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class TitleGravityMotionTests: XCTestCase {
    func testRestIsQuietAndHoldingANewPoseReturnsToExactZero() throws {
        var motion = TitleGravityMotion()
        for i in 0..<120 {
            let noise = i.isMultiple(of: 2) ? 0.001 : -0.001
            XCTAssertNil(motion.process(x: noise, y: 0, z: -1, timestamp: Double(i) / 60))
        }
        var events: [TitleGravityMotion.Sample] = []
        for i in 120...720 {
            if let sample = motion.process(x: 0.18, y: 0, z: -0.984, timestamp: Double(i) / 60) {
                events.append(sample)
            }
        }
        let peak = try XCTUnwrap(events.map { $0.offset(for: .portrait).x }.max())
        XCTAssertGreaterThan(peak, 2)
        XCTAssertLessThan(peak, 4.5)
        XCTAssertEqual(events.last, .zero)
        XCTAssertEqual(events.filter { $0 == .zero }.count, 1)
    }

    func testFlatScreenAxesRespectEachWindowOrientation() throws {
        var motion = TitleGravityMotion()
        XCTAssertNil(motion.process(x: 0, y: 0, z: -1, timestamp: 0))
        let tilt = try XCTUnwrap(motion.process(x: 0.15, y: 0, z: -0.99, timestamp: 0.1))
        let portrait = tilt.offset(for: .portrait)
        XCTAssertGreaterThan(portrait.x, 1)
        XCTAssertEqual(portrait.y, 0, accuracy: 0.01)
        XCTAssertEqual(tilt.offset(for: .unknown), portrait)
        XCTAssertEqual(tilt.offset(for: .portraitUpsideDown).x, -portrait.x, accuracy: 0.01)
        XCTAssertEqual(tilt.offset(for: .landscapeLeft).y, portrait.x, accuracy: 0.01)
        XCTAssertEqual(tilt.offset(for: .landscapeRight).y, -portrait.x, accuracy: 0.01)
    }

    func testUprightPitchWorksAcrossVerticalWithoutRollFlip() throws {
        var motion = TitleGravityMotion()
        XCTAssertNil(motion.process(x: 0, y: -1, z: 0, timestamp: 0))
        let a = try XCTUnwrap(motion.process(x: 0, y: -0.995, z: -0.1, timestamp: 0.1))
        let b = try XCTUnwrap(motion.process(x: 0, y: -0.995, z: 0.1, timestamp: 0.2))
        XCTAssertLessThan(a.offset(for: .portrait).y, -1)
        XCTAssertGreaterThan(b.offset(for: .portrait).y, 0.5)
        XCTAssertEqual(b.offset(for: .portrait).x, 0, accuracy: 0.001)
    }

    func testInvalidSamplesAndLargePostureOrTimeChangesCannotLeaveTitleTilted() throws {
        var motion = TitleGravityMotion()
        XCTAssertNil(motion.process(x: 0, y: 0, z: -1, timestamp: 0))
        XCTAssertNil(motion.process(x: .nan, y: 0, z: -1, timestamp: 1))
        XCTAssertNil(motion.process(x: 0, y: 0, z: 0, timestamp: 1))
        XCTAssertNil(motion.process(x: 0.2, y: 0, z: -1, timestamp: .infinity))
        XCTAssertNil(motion.process(x: 0.2, y: 0, z: -1, timestamp: -1))
        XCTAssertNotNil(motion.process(x: 0.2, y: 0, z: -1, timestamp: 0.1))
        XCTAssertEqual(motion.process(x: 0, y: -1, z: 0, timestamp: 0.2), .zero)
        XCTAssertNotNil(motion.process(x: 0.2, y: -1, z: 0, timestamp: 0.3))
        XCTAssertEqual(motion.process(x: 0.2, y: -1, z: 0, timestamp: 5), .zero)
        XCTAssertNil(motion.process(x: 0.2, y: -1, z: 0, timestamp: 5.1))
    }

    func testDiagonalTravelBoundAndFrameRateIndependence() {
        var peaks: [CGFloat] = []
        for hz in [30, 60, 120] {
            var motion = TitleGravityMotion()
            var peak: CGFloat = 0
            _ = motion.process(x: 0, y: 0, z: -1, timestamp: 0)
            for i in 1...hz {
                guard let sample = motion.process(
                    x: 0.36, y: 0.36, z: -0.86, timestamp: Double(i) / Double(hz)
                ) else { continue }
                for orientation in DuoInterfaceOrientationHint.allCases {
                    let point = sample.offset(for: orientation)
                    let distance = hypot(point.x, point.y)
                    XCTAssertLessThanOrEqual(distance, CGFloat(TitleGravityMotion.maximumTravel))
                    peak = max(peak, distance)
                }
            }
            XCTAssertGreaterThan(peak, 4)
            peaks.append(peak)
        }
        XCTAssertEqual(peaks[0], peaks[2], accuracy: 0.08)
    }
}
