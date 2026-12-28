// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import XCTest
@testable import MarcoIOSCore

final class SeriesPlaybackTests: XCTestCase {
    private let duration: Int64 = 2_400_000

    func testReplayAndOneOutlierCannotManufactureVotes() throws {
        var model = SeriesSkipLearning()
        for _ in 0..<100 {
            model.observe(episode: 1, duration: duration, position: 0, seekTarget: 90_000)
        }
        model.observe(episode: 2, duration: duration, position: 0, seekTarget: 89_000)
        model.observe(episode: 3, duration: duration, position: 0, seekTarget: 145_000)
        XCTAssertNil(model.prediction(.opening, duration: duration))
        model.observe(episode: 4, duration: duration, position: 10_000, seekTarget: 91_000)
        XCTAssertEqual(model.prediction(.opening, duration: duration), 88)
        XCTAssertNil(model.prediction(.opening, duration: duration / 2))
        XCTAssertNil(model.prediction(.credits, duration: duration))
        let reloaded = try JSONDecoder().decode(SeriesSkipLearning.self, from: JSONEncoder().encode(model))
        XCTAssertEqual(reloaded.prediction(.opening, duration: duration), 88)
    }

    func testUndoDropsOnlyThatBoundary() {
        var model = SeriesSkipLearning()
        for number in 1...3 {
            model.observe(episode: number, duration: duration, position: 10_000, seekTarget: 71_000)
            model.observe(episode: number, duration: duration, position: duration - 95_000, seekTarget: nil)
        }
        XCTAssertEqual(model.prediction(.credits, duration: duration), 93)
        model.clear(.credits)
        XCTAssertNil(model.prediction(.credits, duration: duration))
        XCTAssertEqual(model.prediction(.opening, duration: duration), 69)
    }

    func testRefusesLateScrubsSpecialsSeekButtonsAndInvalidDurations() {
        var model = SeriesSkipLearning()
        for d: Int64 in [.min, -1, 0, 45_000, 470_000, .max] {
            XCTAssertFalse(model.observe(episode: 1, duration: d, position: 1, seekTarget: 90_000))
            XCTAssertNil(model.prediction(.opening, duration: d))
        }
        for t: Int64 in [.min, -1, 0, 15_000, 211_000, .max] {
            XCTAssertFalse(model.observe(episode: 1, duration: duration, position: 0, seekTarget: t))
        }
        XCTAssertFalse(model.observe(episode: 3, duration: duration, position: 19_000, seekTarget: 90_000))
        XCTAssertFalse(model.observe(episode: 3, duration: duration, position: duration - 1000, seekTarget: nil))
        XCTAssertFalse(model.observe(episode: 0, duration: duration, position: 1, seekTarget: 90_000))
    }

    func testLanguageIsSemanticAndNotAnEngineID() {
        XCTAssertEqual(SubtitleLanguage.tag("chi", title: "繁中"), "zh-Hant")
        XCTAssertEqual(SubtitleLanguage.tag("zho", title: "简体中文字幕"), "zh-Hans")
        XCTAssertEqual(SubtitleLanguage.tag("zh_TW", title: ""), "zh-Hant")
        XCTAssertEqual(SubtitleLanguage.tag("eng", title: "English"), "en")
        XCTAssertEqual(SubtitleLanguage.tag("und", title: "正片.chs.srt"), "zh-Hans")
        XCTAssertNil(SubtitleLanguage.tag("", title: "Track 2"))
        XCTAssertNil(SubtitleLanguage.tag("https://secret.invalid", title: "Track 2"))
    }

    func testPositiveAndNegativeDelayAndTwoPointDrift() {
        var clock = SubtitleTiming()
        clock.shift(by: 500)
        XCTAssertEqual(clock.cueTime(at: 0), -500)
        clock.shift(by: -1000)
        XCTAssertEqual(clock.cueTime(at: 0), 500)
        XCTAssertTrue(clock.align(cue: 10_000, media: 12_000))
        XCTAssertTrue(clock.align(cue: 110_000, media: 116_000))
        XCTAssertEqual(clock.cueTime(at: 64_000), 60_000)
        XCTAssertEqual(clock.cueTime(at: 12_000), 10_000)
        XCTAssertFalse(clock.align(cue: 310_000, media: 640_000))
        XCTAssertFalse(clock.align(cue: .max, media: .min))
        XCTAssertEqual(clock.cueTime(at: 116_000), 110_000)
        clock.shift(by: .min)
        clock.shift(by: .max)
        XCTAssertLessThanOrEqual(abs(clock.delay), 600_000)
    }

    func testReferenceRequiresUniqueConsistentMatches() {
        var reference = SubtitleTiming.Reference()
        let cues = (1...5).map { (Int64($0 * 4_000), "这是一句测试台词\($0)") }
        func estimate(_ input: [(Int64, String)]) -> Int64? {
            reference.estimate(in: input, time: { $0.0 }, text: { $0.1 })
        }
        for cue in cues.prefix(3) { reference.note(cue.1 + "！", at: cue.0 + 1_900) }
        XCTAssertNil(estimate(cues))
        reference.note(cues[3].1, at: cues[3].0 + 2_000)
        XCTAssertEqual(estimate(cues), 1_900)
        XCTAssertNil(estimate(cues + cues))
        reference.note(cues[4].1, at: cues[4].0 + 35_000)
        XCTAssertEqual(estimate(cues), 1_900)
        let drifted = cues.map { ($0.0 * 2, $0.1) }
        XCTAssertNil(estimate(drifted))
    }

    func testCalendarRejectsMissingAndImpossibleDates() {
        for date in ["", "未知", "2026-02-29", "2025-12-32", "2026-09-11T20:00:00Z", "2026-1-001"] {
            XCTAssertNil(SeriesSchedule.reminder(on: date))
        }
        XCTAssertNotNil(SeriesSchedule.reminder(on: "2028-02-29"))
        let plan = SeriesSchedule(season: 2, year: "", dates: [1: "2026-04-09", 2: "2026-04-11", 3: "", -1: "2026-04-01"])
        XCTAssertEqual(plan.dates.count, 2)
        XCTAssertEqual(plan.released(through: "2026-04-10", remarks: "全12集"), 1)
        XCTAssertNil(SeriesSchedule.latestPublished(in: "2026 4K HDR 60FPS 共12集"))
        XCTAssertEqual(SeriesSchedule.latestPublished(in: "更新至第 08 集 / 共30集"), 8)
        XCTAssertNil(SeriesSchedule.latestPublished(in: "全12000集"))
    }

    func testCalendarKeepsPartialEpisodeAndClampsEstimates() {
        XCTAssertEqual(SeriesSchedule.remaining(released: 10, current: 3, complete: false), 8)
        XCTAssertEqual(SeriesSchedule.remaining(released: 10, current: 3, complete: true), 7)
        XCTAssertEqual(SeriesSchedule.remaining(released: 10, current: nil, complete: true), 10)
        XCTAssertEqual(SeriesSchedule.remaining(released: 10, current: 11, complete: true), 0)
        XCTAssertEqual(SeriesSchedule.remaining(released: .min, current: .max, complete: false), 0)
    }

    func testLocalRemindersCoalesceAndRespectCutoffAndCapacity() throws {
        let zone = try XCTUnwrap(TimeZone(secondsFromGMT: 8 * 3600))
        let today = "2026-01-02"
        let now = try XCTUnwrap(SeriesSchedule.reminder(on: today, timeZone: zone))
        XCTAssertEqual(SeriesSchedule.day(now, timeZone: zone), today)
        let days = ["invalid", "2026-01-01", today, today, "2026-01-03"]
        XCTAssertEqual(SeriesSchedule.pendingDays(days, now: now.addingTimeInterval(-1), timeZone: zone), [today, "2026-01-03"])
        XCTAssertEqual(SeriesSchedule.pendingDays(days, now: now, timeZone: zone), ["2026-01-03"])
        let long = (0...95).map { SeriesSchedule.day(now.addingTimeInterval(Double($0 * 86400)), timeZone: zone) }
        XCTAssertEqual(SeriesSchedule.pendingDays(long.reversed(), now: now, timeZone: zone), Array(long[1...32]))
    }
}
