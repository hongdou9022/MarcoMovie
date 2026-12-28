// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoIOSCore

final class ViewingYearTests: XCTestCase {
    private let utc = TimeZone(secondsFromGMT: 0)!
    private let newYear = Date(timeIntervalSince1970: 1_767_225_600)
    private let one = ViewingCredits(workID: "a", genres: ["剧情", "动作", "剧情"], actors: ["甲", "乙", "甲"], directors: ["林"])

    func testClockDoesNotCountResumeSeekStallOrPause() {
        var clock = ViewingClock()
        func tick(_ pos: Int64, _ time: Double, playing: Bool = true) -> Int {
            clock.sample(position: pos, time: time, speed: 1, playing: playing)
        }
        XCTAssertEqual(tick(1_500_000, 0), 0)
        XCTAssertEqual(tick(1_501_000, 1), 1000)
        XCTAssertEqual(tick(1_501_000, 2), 0)
        XCTAssertEqual(tick(1_501_000, 3), 0)
        XCTAssertEqual(tick(1_601_000, 4), 0)
        XCTAssertEqual(tick(120_000, 5), 0)
        XCTAssertEqual(tick(121_000, 6, playing: false), 0)
        XCTAssertEqual(tick(122_000, 7), 0)
        XCTAssertEqual(tick(142_000, 27), 0)
        XCTAssertEqual(tick(143_000, 28), 1000)
        clock.interrupt()
        XCTAssertEqual(tick(144_000, 29), 0)
    }

    func testSpeedAndDuplicateProgressCallbacksDoNotInflateTime() {
        for speed in [0.5, 1, 1.25, 2, 4] {
            var clock = ViewingClock()
            var sum = 0
            for tick in 0...100 {
                let t = Double(tick) / 10
                for _ in 0..<2 {
                    sum += clock.sample(position: Int64((t * 1000 * speed).rounded()), time: t, speed: speed, playing: true)
                }
            }
            XCTAssertEqual(sum, 10_000)
        }
    }

    func testClockRejectsBadInputs() {
        var clock = ViewingClock()
        for value: Double in [.infinity, .nan, -1, -.infinity] {
            XCTAssertEqual(clock.sample(position: 0, time: value, speed: 1, playing: true), 0)
            XCTAssertEqual(clock.sample(position: 0, time: 10, speed: value, playing: true), 0)
        }
        for position: Int64 in [.max, .min, -1] {
            XCTAssertEqual(clock.sample(position: position, time: 15, speed: 1, playing: true), 0)
        }
    }

    func testMidnightIsSplitAtLocalYearBoundary() throws {
        var journal = ViewingJournal()
        journal.append(key: "m", credits: one, milliseconds: 10_000, ending: newYear.addingTimeInterval(4), timeZone: utc)
        XCTAssertEqual(journal.years, [2026, 2025])
        XCTAssertEqual(journal.report(year: 2025).monthly[11], 6000)
        XCTAssertEqual(journal.report(year: 2026).monthly[0], 4000)
        let shanghai = try XCTUnwrap(TimeZone(identifier: "Asia/Shanghai"))
        journal.append(key: "m", credits: one, milliseconds: 2000, ending: newYear.addingTimeInterval(-28800), timeZone: shanghai)
        XCTAssertEqual(journal.report(year: 2025).total, 8000)
        XCTAssertEqual(journal.report(year: 2026).activeDays, 1)
    }

    func testDistinctWorksAcrossSourcesAndRemoval() throws {
        var journal = ViewingJournal()
        let two = ViewingCredits(workID: "b", genres: ["动作"], actors: ["乙"], directors: ["林", "张"])
        for (index, credit) in [one, one, two].enumerated() {
            journal.append(key: "\(index)", credits: credit, milliseconds: 12_000,
                           ending: newYear.addingTimeInterval(120 + 86400 * Double(index)), timeZone: utc)
        }
        var restored = try JSONDecoder().decode(ViewingJournal.self, from: JSONEncoder().encode(journal))
        let report = restored.report(year: 2026)
        XCTAssertEqual(report.workCount, 2)
        XCTAssertEqual(report.activeDays, 3)
        XCTAssertEqual(report.total, 36_000)
        XCTAssertEqual(report.genres.first?.name, "动作")
        XCTAssertEqual(report.actors.first?.name, "乙")
        XCTAssertEqual(report.actors.first?.milliseconds, 36_000)
        XCTAssertEqual(report.actors.last?.works, 1)
        XCTAssertEqual(report.directors.first?.name, "林")
        XCTAssertTrue(restored.retain(["0"]))
        XCTAssertEqual(restored.report(year: 2026).total, 12_000)
        restored.retain([])
        XCTAssertTrue(restored.years.isEmpty)
    }

    func testCreditsAndImplausibleDurationsAreRejected() {
        let bad = ViewingCredits(workID: "opaque", genres: ["未知", "剧情", "剧情"], actors: ["https://test.invalid/", "内详", "x=secret", "周杰伦"], directors: [])
        XCTAssertEqual(bad.actors, ["周杰伦"])
        XCTAssertEqual(bad.genres, ["剧情"])
        var journal = ViewingJournal()
        for duration in [Int.max, Int.min, 0, -1] {
            journal.append(key: "a", credits: bad, milliseconds: duration, ending: newYear)
        }
        XCTAssertTrue(journal.isEmpty)
    }

    func testPosterMotionStaysWithinOverscanAndSettles() {
        for size in [CGSize(width: 320, height: 550), CGSize(width: 1366, height: 400)] {
            for n in -90...90 {
                let gesture = CGPoint(x: n, y: -n)
                let pose = PosterDepthMotion(tilt: gesture, size: size, enabled: true)
                XCTAssertLessThanOrEqual(abs(pose.background.x), size.width * (pose.scale - 1) / 2)
                XCTAssertLessThanOrEqual(abs(pose.background.y), size.height * (pose.scale - 1) / 2)
                XCTAssertEqual(pose.subject.x, -2 * pose.background.x, accuracy: 0.0001)
                XCTAssertLessThanOrEqual(hypot(pose.subject.x, pose.subject.y), 3.25)
            }
            XCTAssertEqual(PosterDepthMotion(tilt: .zero, size: size, enabled: true).scale, 1)
            XCTAssertEqual(PosterDepthMotion(tilt: CGPoint(x: 1, y: 2), size: size, enabled: false).subject, .zero)
            XCTAssertEqual(PosterDepthMotion(tilt: CGPoint(x: CGFloat.nan, y: 1), size: size, enabled: true).scale, 1)
        }
    }
}
