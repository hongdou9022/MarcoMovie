// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoIOSCore

final class PlaybackRouteQualityTests: XCTestCase {
    func testOnlyRenderedFrameStartsScoringAndSeeksDoNotCountAsStalls() {
        var trial = PlaybackRouteTrial(now: 10)
        XCTAssertFalse(trial.buffering(true, at: 10))
        XCTAssertFalse(trial.buffering(false, at: 14))
        XCTAssertFalse(trial.firstFrame(at: .infinity))
        XCTAssertFalse(trial.firstFrame(at: 9))
        XCTAssertTrue(trial.firstFrame(at: 14.5))
        XCTAssertFalse(trial.firstFrame(at: 16))
        XCTAssertEqual(trial.firstFrameMs, 4500)
        XCTAssertFalse(trial.buffering(true, at: 17))
        XCTAssertFalse(trial.buffering(false, at: 18))
        XCTAssertFalse(trial.buffering(true, at: 19))
        trial.interrupt(at: 20)
        XCTAssertFalse(trial.buffering(false, at: 120))
        XCTAssertFalse(trial.buffering(true, at: 121))
        XCTAssertFalse(trial.buffering(true, at: 122))
        XCTAssertTrue(trial.buffering(false, at: 122.5))
        XCTAssertFalse(trial.buffering(false, at: 124))
        XCTAssertEqual(trial.stalls, 1)
    }

    func testHistoryReplacesTrialInsteadOfRewardingAStreamThatFailedAfterFirstFrame() throws {
        var history = PlaybackRouteHistory()
        var trial = PlaybackRouteTrial(now: 0)
        history.record(trial, key: "a", now: 0)
        XCTAssertEqual(history.cost(for: "a", now: 1), 5)
        XCTAssertTrue(trial.firstFrame(at: 1))
        history.record(trial, key: "a", now: 1)
        XCTAssertEqual(history.cost(for: "a", now: 1), 3)
        XCTAssertTrue(trial.fail())
        XCTAssertFalse(trial.fail())
        XCTAssertFalse(trial.recover())
        history.record(trial, key: "a", now: 3)
        let saved = try JSONEncoder().encode(history)
        let restored = try JSONDecoder().decode(PlaybackRouteHistory.self, from: saved)
        XCTAssertEqual(restored.cost(for: "a", now: 3), 17.5)
        XCTAssertEqual(restored.cost(for: "b", now: 3), 5)
        XCTAssertEqual(restored.cost(for: "a", now: 2), 5)
        XCTAssertEqual(restored.cost(for: "a", now: 15 * 86400), 5)
    }

    func testRouteBudgetPersistsAcrossEngineChangesAndStopsCycles() {
        var recovery = PlaybackRouteRecovery()
        recovery.begin(line: 1, preservingAttempts: false)
        XCTAssertFalse(recovery.allows(1))
        XCTAssertTrue(recovery.allows(2))
        recovery.manual = true
        XCTAssertFalse(recovery.allows(2))
        recovery.manual = false
        recovery.begin(line: 2, preservingAttempts: true)
        recovery.begin(line: 2, preservingAttempts: true)
        XCTAssertTrue(recovery.allows(3))
        recovery.begin(line: 3, preservingAttempts: true)
        XCTAssertFalse(recovery.allows(4))
        recovery.begin(line: 0, preservingAttempts: false)
        XCTAssertTrue(recovery.allows(1))
        var trial = PlaybackRouteTrial(now: 0)
        XCTAssertTrue(trial.recover(reopeningVideo: true))
        XCTAssertFalse(trial.recover(reopeningVideo: true))
        XCTAssertTrue(trial.recover())
        XCTAssertEqual(trial.recoveries, 2)
    }

    func testStallPenaltiesAndHistoryEviction() {
        var history = PlaybackRouteHistory()
        var trial = PlaybackRouteTrial(now: 0)
        XCTAssertTrue(trial.firstFrame(at: 0.5))
        for t in stride(from: 1.0, through: 20.0, by: 4) {
            _ = trial.buffering(true, at: t)
            XCTAssertTrue(trial.buffering(false, at: t + 3))
        }
        history.record(trial, key: "old", now: 20)
        XCTAssertGreaterThan(history.cost(for: "old", now: 20), 12)
        for i in 1...192 {
            let now = Double(i + 20)
            var next = PlaybackRouteTrial(now: now - 1)
            XCTAssertTrue(next.firstFrame(at: now))
            history.record(next, key: "new", now: now)
        }
        XCTAssertEqual(history.cost(for: "old", now: 212), 5)
        XCTAssertLessThan(history.cost(for: "new", now: 212), 5)
    }

    private func line(_ id: String, _ names: [String]) -> CmsLine {
        CmsLine(id: id, name: id, episodes: names.enumerated().map {
            CmsEpisode(name: $0.element, url: "https://example.invalid/\(id)/\($0.offset).m3u8")
        })
    }

    func testCostsNeverOverrideHistoryManualOrPreferredLine() {
        let lines = [line("A", ["正片"]), line("B", ["正片"]), line("C", [])]
        func choose(manual: Bool = false, history: String? = nil, keyword: String? = nil) -> Int {
            PlaybackLineSelectionResolver.resolveLineIndex(
                in: lines, currentIndex: 0, userExplicitlySelected: manual, explicitSnapshot: nil,
                historyLineId: history, preferredLineKeyword: keyword, loggedInDrives: [],
                routeCosts: [0: 20, 1: 2, 2: 0]
            )
        }
        XCTAssertEqual(choose(), 1)
        XCTAssertEqual(choose(manual: true), 0)
        XCTAssertEqual(choose(history: "A"), 0)
        XCTAssertEqual(choose(keyword: "A"), 0)
    }

    func testRecoverySkipsDuplicatesMissingEpisodesAndWrongSeasons() throws {
        let source = line("A", ["Show.S01E01.mkv", "Show.S01E05.mkv"])
        let lines = [
            source, line("B", ["第05集", "第05集"]), line("C", ["第01集", "第06集"]),
            line("D", ["Show.S02E01.mkv", "Show.S02E05.mkv"]),
            line("E", ["第05集", "第01集"]), line("F", ["第01集", "第05集"])
        ]
        var recovery = PlaybackRouteRecovery()
        recovery.begin(line: 0, preservingAttempts: false)
        func next(_ excluded: Set<Int>) -> (line: Int, episode: Int)? {
            PlaybackLineSelectionResolver.recoveryTarget(
                in: lines, from: 0, episode: 1, title: "Show", recovery: recovery, loggedInDrives: [],
                costs: [4: 7, 5: 6], excluding: excluded
            )
        }
        XCTAssertEqual(next([])?.line, 5)
        let reversed = try XCTUnwrap(next([5]))
        XCTAssertEqual(reversed.line, 4)
        XCTAssertEqual(reversed.episode, 0)
        XCTAssertNil(next([4, 5]))
        recovery.manual = true
        XCTAssertNil(next([]))
    }
}
