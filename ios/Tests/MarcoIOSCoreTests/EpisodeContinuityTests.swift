// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class EpisodeContinuityTests: XCTestCase {
    private func timeline(_ markers: [(Double, String)], intro: Int = 0, outro: Int = 0,
                          detect: Bool = true, length: Int64 = 1_200_000) -> EpisodeContinuity {
        EpisodeContinuity(durationMs: length, chapters: markers.compactMap {
            EpisodeChapter(seconds: $0.0, title: $0.1)
        }, introSeconds: intro, outroSeconds: outro, useChapters: detect)
    }

    func testPreserveColdOpenAndSkipExactChapterOnly() {
        let plan = timeline([(0, "序幕"), (45, "OP"), (129.25, "Part A"), (1110, "片尾曲")])
        XCTAssertNil(plan.introTarget(at: 0))
        XCTAssertEqual(plan.introTarget(at: 45_000), 129_250)
        XCTAssertNil(plan.introTarget(at: 129_000))
        XCTAssertEqual(plan.outroStartMs, 1_110_000)
        XCTAssertTrue(plan.shouldPrepare(positionMs: 1_080_000, rate: 1))
        XCTAssertFalse(plan.shouldPrepare(positionMs: 1_079_999, rate: 1))
        XCTAssertTrue(plan.shouldPrepare(positionMs: 1_050_000, rate: 2))
    }

    func testPostCreditSceneAndAmbiguousNamesAreProtected() {
        let plan = timeline([(0, "Operation"), (92, "Story"), (1100, "ED"), (1180, "彩蛋")])
        XCTAssertNil(plan.intro)
        XCTAssertNil(plan.outroStartMs)
        XCTAssertFalse(plan.shouldPrepare(positionMs: 1_090_000, rate: 1))
        XCTAssertTrue(plan.shouldPrepare(positionMs: 1_175_000, rate: 1))
        XCTAssertNil(timeline([(0, "Opening")]).intro)
        XCTAssertNil(timeline([(0, "Intro"), (100, "Story"), (200, "Credits")]).outroStartMs)
    }

    func testManualOverridesAndOptOut() {
        let chapters: [(Double, String)] = [(0, "片头"), (85, "正片"), (1100, "End Credits")]
        let manual = timeline(chapters, intro: 55, outro: 70)
        XCTAssertEqual(manual.introTarget(at: 0), 55_000)
        XCTAssertEqual(manual.outroStartMs, 1_130_000)
        XCTAssertNil(timeline(chapters, detect: false).intro)
        XCTAssertNil(timeline(chapters, detect: false).outroStartMs)
        XCTAssertEqual(timeline(chapters).outroStartMs, 1_100_000)
    }

    func testMalformedChaptersShortClipsAndOverlappingRanges() {
        XCTAssertNil(EpisodeChapter(seconds: .nan, title: "OP"))
        XCTAssertNil(EpisodeChapter(seconds: .infinity, title: "ED"))
        XCTAssertNil(timeline([(0, "OP"), (20, "Part A"), (10, "Part B")]).intro)
        XCTAssertNil(timeline([(0, "OP"), (0, "Part A")]).intro)
        XCTAssertNil(timeline([(0, "OP"), (12, "Part A")], length: 25_000).intro)
        let overlap = timeline([], intro: 70, outro: 70, length: 120_000)
        XCTAssertNil(overlap.intro)
        XCTAssertNil(overlap.outroStartMs)
        XCTAssertFalse(timeline([], length: 0).shouldPrepare(positionMs: 0, rate: .nan))
    }

    func testRepeatSleepAndEndOfSeries() {
        func next(_ index: Int, _ mode: String = "off", auto: Bool = true, sleep: Bool = false) -> EpisodeContinuity.Destination {
            EpisodeContinuity.destination(index: index, count: 3, autoNext: auto, repeatMode: mode, sleepAtEnd: sleep)
        }
        XCTAssertEqual(next(1), .episode(2))
        XCTAssertEqual(next(1, auto: false), .stop)
        XCTAssertEqual(next(0, "one"), .replay)
        XCTAssertEqual(next(1, "one", sleep: true), .stop)
        XCTAssertEqual(next(2), .stop)
        XCTAssertEqual(next(2, "all"), .episode(0))
        XCTAssertEqual(next(3, "all"), .stop)
    }
}
