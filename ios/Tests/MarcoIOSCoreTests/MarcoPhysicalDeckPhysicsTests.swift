// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Adversarial Unit Tests for Physical Card Deck Spacing, Non-Intersecting Z-Layers & Continuous Pinch Physics

import XCTest
@testable import MarcoIOSCore

final class MarcoPhysicalDeckPhysicsTests: XCTestCase {
    private typealias Physics = MarcoPhysicalDeckPhysics

    func testFourCleanModesExcludePerspectiveCascade() {
        XCTAssertEqual(MarcoDeckSpacingMode.allCases.count, 4)
        XCTAssertEqual(
            MarcoDeckSpacingMode.allCases.map(\.displayTitle),
            ["紧凑", "层叠", "散开", "舒展"]
        )
        XCTAssertFalse(MarcoDeckSpacingMode.allCases.map(\.displayTitle).contains("立体翻转"))
        XCTAssertEqual(Physics.defaultSpacingProgress, MarcoDeckSpacingMode.fannedStack.presetProgress)
    }

    func testContinuousPinchAndTargetResolution() {
        let densities: [MarcoDeckSpacingMode] = [.tightDeck, .fannedStack, .spacedGallery]
        for (i, mode) in densities.enumerated() {
            XCTAssertEqual(Physics.pinchTarget(from: mode, expanding: true), densities[min(i + 1, 2)])
            XCTAssertEqual(Physics.pinchTarget(from: mode, expanding: false), densities[max(i - 1, 0)])
        }
        XCTAssertEqual(Physics.pinchTarget(from: .scattered, expanding: true), .spacedGallery)
        XCTAssertEqual(Physics.pinchTarget(from: .scattered, expanding: false), .tightDeck)

        for scale in [0, -1, .nan, .infinity] {
            XCTAssertEqual(Physics.pinchFraction(scale: scale), 0)
        }
        for step in 0...12 {
            let scale = pow(1.5, Double(step) / 10)
            let progress = min(1, Double(step) / 10)
            XCTAssertEqual(Physics.pinchFraction(scale: scale), progress, accuracy: 1e-9)
            XCTAssertEqual(Physics.pinchFraction(scale: 1 / scale), progress, accuracy: 1e-9)
        }

        // Gentle single-step pinch from tightDeck -> fannedStack
        let gentleExpand = Physics.continuousLinearPinchProgress(from: MarcoDeckSpacingMode.tightDeck.presetProgress, scale: 1.55)
        XCTAssertEqual(
            Physics.linearMode(for: gentleExpand),
            .fannedStack
        )
        // Wide continuous pinch from tightDeck -> spacedGallery in a single sweep
        let wideExpand = Physics.continuousLinearPinchProgress(from: MarcoDeckSpacingMode.tightDeck.presetProgress, scale: 2.8)
        XCTAssertEqual(
            Physics.linearMode(for: wideExpand),
            .spacedGallery
        )
        // Micro accidental pinch stays on current mode
        let microPinch = Physics.continuousLinearPinchProgress(from: MarcoDeckSpacingMode.fannedStack.presetProgress, scale: 1.08)
        XCTAssertEqual(
            Physics.linearMode(for: microPinch),
            .fannedStack
        )
    }

    func testPinchKeepsFingerAnchorAndNeverEntersTabletop() {
        let initial = 0.46
        let oldPitch = Physics.visualPitch(for: initial, cardHeight: 200)
        for step in 0...100 {
            let scale = 0.65 + Double(step) / 100
            let progress = Physics.continuousLinearPinchProgress(from: initial, scale: scale)
            XCTAssertTrue(Physics.linearMode(for: progress).isLinearStack)
            if progress > 0.04 && progress < 0.98 {
                XCTAssertEqual(Physics.continuousLinearPinchProgress(from: progress, scale: 1 / scale), initial, accuracy: 1e-9)
            }
            let offset = Physics.adjustedScrollOffsetForLinearPinch(
                oldLinearProgress: initial, newLinearProgress: progress, oldOffset: oldPitch * 12,
                cardCount: 500, cardHeight: 200, viewportHeight: 850, topInset: 100,
                bottomInset: 90, anchorViewportY: 358
            )
            let cards = Physics.layoutLinearStackCards(
                cardCount: 500, linearProgress: progress, scrollOffset: offset, cardHeight: 200,
                viewportHeight: 850, topInset: 100, bottomInset: 90, visibleOnly: true
            )
            let anchor = cards.first { $0.index == 15 }
            XCTAssertEqual((anchor?.viewportCenterY ?? 0) - 100, 358, accuracy: 1e-7)
            XCTAssertTrue(cards.allSatisfy { $0.rotationZRadians == 0 })
        }
    }

    func testWindowIncludesAllFadingCardsAndPreservesAbsoluteIndices() {
        for p in [0.10, 0.32, 0.46, 0.56, 0.68, 0.74, 0.84, 0.94] {
            for offset in [-70.0, 0, 47.25, 1567.8, 7900.4, 27000] {
                func frame(visibleOnly: Bool) -> [MarcoPhysicalDeckCardPose] {
                    Physics.layoutCards(
                        cardCount: 100, spacingProgress: p, scrollOffset: offset,
                        cardHeight: 172, viewportHeight: 838, topInset: 30, bottomInset: 90,
                        stretch: 0.4, visibleOnly: visibleOnly
                    )
                }
                let all = frame(visibleOnly: false)
                let window = frame(visibleOnly: true)
                let visible: (MarcoPhysicalDeckCardPose) -> Bool = { $0.alpha > 0 }
                XCTAssertEqual(window.filter(visible), all.filter(visible))
                XCTAssertEqual(window.filter(\.isFocal).count, 1)
                if let first = window.first {
                    XCTAssertEqual(window, Array(all[first.index..<(first.index + window.count)]))
                }
            }
        }
        for mode in MarcoDeckSpacingMode.allCases {
            let stride = Physics.scrollStride(for: mode.presetProgress, cardHeight: 172)
            let window = Physics.layoutCards(
                cardCount: 1_000_000, spacingProgress: mode.presetProgress, scrollOffset: stride * 873_421.6,
                cardHeight: 172, viewportHeight: 838, topInset: 30, bottomInset: 90, visibleOnly: true
            )
            XCTAssertLessThan(window.count, 24)
            XCTAssertEqual(window.first(where: \.isFocal)?.index, 873_422)
        }
    }

    func testZero3DPlaneIntersectionAcrossAllModesPinchesAndTransitions() {
        let cardHeight = 200.0
        let cardWidth = cardHeight * Physics.aspectRatio

        func maxLocalZExcursion(_ card: MarcoPhysicalDeckCardPose) -> Double {
            let pitchZ = (cardHeight * 0.5) * abs(sin(card.rotationXRadians))
            let yawZ = (cardWidth * 0.5) * abs(sin(card.rotationYRadians))
            return card.scale * (pitchZ + yawZ)
        }

        func assertPairwiseNonIntersecting(_ cards: [MarcoPhysicalDeckCardPose], context: String) {
            let visible = cards.filter { $0.alpha > 0.001 }
            for card in visible {
                XCTAssertEqual(card.rotationYRadians, 0.0, accuracy: 1e-9, "Zero Y-rotation allowed (\(context))")
                XCTAssertLessThanOrEqual(abs(card.rotationXRadians), 0.05, "X-tilt must remain subtle (\(context))")
            }
            for i in 0..<visible.count {
                for j in (i + 1)..<visible.count {
                    let a = visible[i]
                    let b = visible[j]
                    let zGap = abs(a.zPosition - b.zPosition)
                    let requiredClearance = maxLocalZExcursion(a) + maxLocalZExcursion(b) + 16.0
                    XCTAssertGreaterThanOrEqual(
                        zGap,
                        requiredClearance,
                        "Cards \(a.index) and \(b.index) risk 3D Z-buffer plane clipping in \(context): zGap=\(zGap), required=\(requiredClearance)"
                    )
                }
            }
        }

        for p in [0.05, 0.10, 0.28, 0.46, 0.64, 0.74, 0.85, 0.94, 1.0] {
            for stretch in [0.0, 0.5, 1.0] {
                for offset in [-60.0, 0.0, 140.0, 520.0, 1100.0] {
                    let cards = Physics.layoutCards(
                        cardCount: 11,
                        spacingProgress: p,
                        scrollOffset: offset,
                        cardHeight: cardHeight,
                        viewportHeight: 800,
                        topInset: 96,
                        bottomInset: 98,
                        stretch: stretch
                    )
                    assertPairwiseNonIntersecting(cards, context: "p=\(p), stretch=\(stretch), offset=\(offset)")
                }
            }
        }

        // Verify transitions between every pair of presets never cross Z-planes or flap in 3D
        for fromMode in MarcoDeckSpacingMode.allCases {
            for toMode in MarcoDeckSpacingMode.allCases where fromMode != toMode {
                let startPoses = poses(fromMode, at: 3)
                let endPoses = poses(toMode, at: 3)
                for tick in 0...36 {
                    let elapsed = Double(tick) / 60.0
                    let frame = startPoses.indices.map { idx in
                        Physics.transition(
                            from: startPoses[idx],
                            to: endPoses[idx],
                            elapsed: elapsed,
                            delay: Double(abs(idx - 3)) * 0.010,
                            scattering: toMode == .scattered,
                            cardHeight: cardHeight
                        )
                    }
                    assertPairwiseNonIntersecting(frame, context: "transition \(fromMode)->\(toMode) t=\(elapsed)")
                }
            }
        }
    }

    func testPinchPreservesMonotonicZOrderAndRetracesExactPath() {
        let start = poses(.tightDeck)
        let end = poses(.fannedStack)
        for i in 1..<start.count {
            XCTAssertGreaterThan(start[i].zPosition, start[i - 1].zPosition)
            XCTAssertGreaterThan(end[i].zPosition, end[i - 1].zPosition)
            XCTAssertEqual(start[i].zPosition, end[i].zPosition, accuracy: 1e-8, "Unified stack modes never swap Z-order!")
        }
        for i in 0...5 {
            for frame in 0...100 {
                let fraction = Double(frame) / 100
                let opening = Physics.interpolate(from: start[i], to: end[i], fraction: fraction, cardHeight: 200)
                let closing = Physics.interpolate(from: end[i], to: start[i], fraction: 1 - fraction, cardHeight: 200)
                XCTAssertEqual(opening.viewportCenterY, closing.viewportCenterY, accuracy: 1e-8)
                XCTAssertEqual(opening.zPosition, closing.zPosition, accuracy: 1e-8)
                XCTAssertEqual(opening.rotationXRadians, closing.rotationXRadians, accuracy: 1e-8)
            }
        }
    }

    func testModeBoundariesAndClamping() {
        XCTAssertEqual(Physics.mode(for: -1.0), .tightDeck)
        XCTAssertEqual(Physics.mode(for: 0.0), .tightDeck)
        XCTAssertEqual(Physics.mode(for: 0.28), .tightDeck)
        XCTAssertEqual(Physics.mode(for: 0.29), .fannedStack)
        XCTAssertEqual(Physics.mode(for: 0.46), .fannedStack)
        XCTAssertEqual(Physics.mode(for: 0.62), .fannedStack)
        XCTAssertEqual(Physics.mode(for: 0.63), .scattered)
        XCTAssertEqual(Physics.mode(for: 0.83), .scattered)
        XCTAssertEqual(Physics.mode(for: 0.84), .spacedGallery)
        for mode in MarcoDeckSpacingMode.allCases {
            XCTAssertEqual(Physics.mode(for: mode.presetProgress), mode)
        }
        XCTAssertEqual(Physics.mode(for: 1.0), .spacedGallery)
        XCTAssertEqual(Physics.mode(for: 2.5), .spacedGallery)
        XCTAssertEqual(Physics.mode(for: .nan), .tightDeck)
    }

    func testVisualPitchIsStrictlyMonotonicAcrossFullPinchRange() {
        let cardHeight = 200.0
        var prevPitch = -1.0
        for step in 0...100 {
            let p = Double(step) / 100.0
            let pitch = Physics.visualPitch(for: p, cardHeight: cardHeight)
            XCTAssertTrue(pitch.isFinite, "Pitch must always be finite at p=\(p)")
            XCTAssertGreaterThan(pitch, prevPitch, "Pitch must increase monotonically at p=\(p)")
            prevPitch = pitch
        }

        let tightPitch = Physics.visualPitch(for: MarcoDeckSpacingMode.tightDeck.presetProgress, cardHeight: cardHeight)
        let fannedPitch = Physics.visualPitch(for: MarcoDeckSpacingMode.fannedStack.presetProgress, cardHeight: cardHeight)
        let galleryPitch = Physics.visualPitch(for: MarcoDeckSpacingMode.spacedGallery.presetProgress, cardHeight: cardHeight)

        XCTAssertLessThanOrEqual(tightPitch, 45.0, "Tight deck must keep headers compactly stacked")
        XCTAssertGreaterThanOrEqual(tightPitch, 26.0, "Tight deck must still expose upper card header rims")
        XCTAssertGreaterThanOrEqual(fannedPitch, 75.0, "Default fanned stack must expose crisp card header strip")
        XCTAssertLessThan(fannedPitch, cardHeight * 0.6, "Fanned stack must meaningfully overlap cards")
        XCTAssertGreaterThanOrEqual(galleryPitch, cardHeight + 14.0, "Spaced gallery must completely eliminate overlap")
    }

    func testHeaderSpaceTracksNextCardDuringPinchAndScroll() {
        for height in [152.0, 186, 212, 284] {
            for progress in [0.04, 0.10, 0.25, 0.46, 0.74, 0.94, 0.98] {
                let rows = Physics.layoutLinearStackCards(
                    cardCount: 11, linearProgress: progress, scrollOffset: 137,
                    cardHeight: height, viewportHeight: 850, topInset: 110, bottomInset: 96, stretch: 0.2
                )
                for (row, next) in zip(rows, rows.dropFirst()) {
                    let pitch = next.viewportCenterY - row.viewportCenterY
                    XCTAssertEqual(row.exposedHeightRatio * height, min(height, pitch), accuracy: 0.001)
                }
                XCTAssertEqual(rows.last?.exposedHeightRatio, 1)
            }
        }
    }

    func testLayoutEdgeCasesNeverProduceNaNOrInvalidScales() {
        XCTAssertTrue(
            Physics.layoutCards(
                cardCount: 0,
                spacingProgress: 0.46,
                scrollOffset: 0,
                cardHeight: 200,
                viewportHeight: 700,
                topInset: 10,
                bottomInset: 100
            ).isEmpty
        )

        let single = Physics.layoutCards(
            cardCount: 1,
            spacingProgress: 0.46,
            scrollOffset: -40,
            cardHeight: 200,
            viewportHeight: 700,
            topInset: 10,
            bottomInset: 100
        )
        XCTAssertEqual(single.count, 1)
        XCTAssertEqual(single[0].scale, 1.0, accuracy: 0.001)
        XCTAssertTrue(single[0].isFocal)

        for p in [0.0, 0.10, 0.28, 0.46, 0.64, 0.74, 0.85, 0.94, 1.0] {
            for offset in [-80.0, 0.0, 180.0, 900.0, 2400.0] {
                let poses = Physics.layoutCards(
                    cardCount: 11,
                    spacingProgress: p,
                    scrollOffset: offset,
                    cardHeight: 200,
                    viewportHeight: 720,
                    topInset: 10,
                    bottomInset: 100
                )
                XCTAssertEqual(poses.count, 11)
                for pose in poses {
                    XCTAssertTrue(pose.viewportCenterY.isFinite)
                    XCTAssertTrue(pose.scale.isFinite && pose.scale > 0.5 && pose.scale <= 1.2)
                    XCTAssertTrue(pose.rotationXRadians.isFinite)
                    XCTAssertEqual(pose.rotationYRadians, 0.0, accuracy: 1e-9)
                    XCTAssertTrue(pose.rotationZRadians.isFinite)
                    XCTAssertTrue(pose.offsetX.isFinite)
                    XCTAssertTrue(pose.alpha >= 0.0 && pose.alpha <= 1.0)
                    XCTAssertTrue(pose.shadowOpacity >= 0.0 && pose.shadowOpacity <= 1.0)
                    XCTAssertTrue(pose.zPosition.isFinite)
                }
            }
        }
    }

    func testUnifiedAppleWalletStackingAndSpacedGalleryZeroOverlap() {
        let cardH = 200.0
        for mode in [MarcoDeckSpacingMode.tightDeck, .fannedStack] {
            let stride = Physics.scrollStride(for: mode.presetProgress, cardHeight: cardH)
            let rows = Physics.layoutCards(
                cardCount: 11,
                spacingProgress: mode.presetProgress,
                scrollOffset: 4.0 * stride,
                cardHeight: cardH,
                viewportHeight: 800,
                topInset: 44,
                bottomInset: 98
            )
            XCTAssertEqual(rows[0].alpha, 0)
            XCTAssertTrue(rows[4].isFocal)
            XCTAssertEqual(rows[4].scale, 1.0, accuracy: 0.001)
            XCTAssertLessThan(rows[3].viewportCenterY, rows[4].viewportCenterY)
            XCTAssertLessThan(rows[3].scale, rows[4].scale)
            XCTAssertGreaterThan(rows[5].viewportCenterY, rows[4].viewportCenterY)
            XCTAssertGreaterThan(rows[5].zPosition, rows[4].zPosition)
        }

        let listPoses = Physics.layoutCards(
            cardCount: 11,
            spacingProgress: MarcoDeckSpacingMode.spacedGallery.presetProgress,
            scrollOffset: 0.0,
            cardHeight: cardH,
            viewportHeight: 720,
            topInset: 10,
            bottomInset: 100
        )
        for idx in 1..<listPoses.count {
            let deltaY = listPoses[idx].viewportCenterY - listPoses[idx - 1].viewportCenterY
            XCTAssertGreaterThanOrEqual(deltaY, cardH + 14.0, "Spaced gallery cards must never overlap")
            XCTAssertEqual(listPoses[idx].scale, 1.0, accuracy: 0.001)
            XCTAssertEqual(listPoses[idx].rotationXRadians, 0.0, accuracy: 0.001)
        }
    }

    func testScatterRefocusLeavesOtherCardsInTheirSlots() {
        let before = poses(.scattered, at: 3)
        let after = poses(.scattered, at: 7)
        XCTAssertEqual(before[3].viewportCenterY, after[7].viewportCenterY)
        XCTAssertEqual(after[7].offsetX, 0)
        XCTAssertEqual(after[7].rotationZRadians, 0)
        for i in after.indices where i != 7 {
            XCTAssertGreaterThan(abs(after[i].rotationZRadians), 0)
            XCTAssertLessThan(after[i].zPosition, after[7].zPosition)
            if i != 3 { XCTAssertEqual(before[i], after[i]) }
        }
        let many = poses(.scattered, at: 120, count: 300)
        XCTAssertEqual(many.filter { $0.alpha == 1 }.count, 15)
        XCTAssertTrue(many[120].isFocal)
    }

    func testInterruptedSpringStartsAtDisplayedPoseAndSettlesSmoothlyWithoutWobble() {
        let first = poses(.tightDeck)[2]
        let target = poses(.fannedStack)[2]
        let final = poses(.scattered)[2]
        func frame(_ from: MarcoPhysicalDeckCardPose, _ to: MarcoPhysicalDeckCardPose,
                   _ elapsed: Double) -> MarcoPhysicalDeckCardPose {
            Physics.transition(
                from: from, to: to, elapsed: elapsed, delay: 0.03, scattering: to == final, cardHeight: 200
            )
        }
        XCTAssertEqual(frame(first, target, 0.02), first)
        let current = frame(first, target, 0.14)
        XCTAssertNotEqual(current, first)
        XCTAssertNotEqual(current, target)
        XCTAssertEqual(current.rotationXRadians, 0.0, accuracy: 1e-8, "Transition must never inject artificial X-flap wobble")
        XCTAssertEqual(frame(current, final, 0), current)
        XCTAssertEqual(frame(current, final, 0.65), final)
    }

    private func poses(
        _ mode: MarcoDeckSpacingMode, at index: Double = 0, stretch: Double = 0, count: Int = 11
    ) -> [MarcoPhysicalDeckCardPose] {
        let p = mode.presetProgress
        let stride = Physics.scrollStride(for: p, cardHeight: 200)
        return Physics.layoutCards(
            cardCount: count, spacingProgress: p, scrollOffset: index * stride,
            cardHeight: 200, viewportHeight: 800, topInset: 44, bottomInset: 98, stretch: stretch
        )
    }

    func testBundledLiveEnableTogglePersistenceHugeDataUrlAndPrivacyIsolation() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("MarcoBundledLiveToggle_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let storage = IOSStorageManager(storageDirectory: dir, keychain: InMemoryKeychainStore())
        let remoteLive = LiveSource(
            name: "央卫高清",
            url: "https://iptv.marco.test/live.m3u",
            subscriptionId: "sub_main"
        )
        let hugeDataUrl = "data:text/plain;base64," + String(repeating: "QUJDREVGR0hJ", count: 8192)
        let embeddedLive = LiveSource(
            name: "内嵌频道",
            url: hugeDataUrl,
            subscriptionId: "sub_main"
        )

        XCTAssertTrue(storage.isBundledLiveSourceEnabled(remoteLive, isPrivate: false))
        XCTAssertTrue(storage.isBundledLiveSourceEnabled(embeddedLive, isPrivate: false))

        storage.setBundledLiveSourceEnabled(false, for: remoteLive, isPrivate: false)
        storage.setBundledLiveSourceEnabled(false, for: embeddedLive, isPrivate: false)

        XCTAssertFalse(storage.isBundledLiveSourceEnabled(remoteLive, isPrivate: false))
        XCTAssertFalse(storage.isBundledLiveSourceEnabled(embeddedLive, isPrivate: false))
        // Must remain completely isolated from Privacy Space
        XCTAssertTrue(storage.isBundledLiveSourceEnabled(remoteLive, isPrivate: true))
        XCTAssertTrue(storage.isBundledLiveSourceEnabled(embeddedLive, isPrivate: true))

        // Persisted disabled_bundled_lives.json must hash huge data: URLs so file stays compact (< 512 bytes)
        storage.flushPendingDiskWrites()
        let persistedFile = dir.appendingPathComponent("disabled_bundled_lives.json")
        let persistedData = try Data(contentsOf: persistedFile)
        XCTAssertLessThan(persistedData.count, 512, "SHA-256 key truncation must prevent multi-KB data URLs from bloating disk")

        // Reloading a fresh IOSStorageManager on the same directory must preserve disable state
        let reloaded = IOSStorageManager(storageDirectory: dir, keychain: InMemoryKeychainStore())
        XCTAssertFalse(reloaded.isBundledLiveSourceEnabled(remoteLive, isPrivate: false))
        XCTAssertFalse(reloaded.isBundledLiveSourceEnabled(embeddedLive, isPrivate: false))

        reloaded.setBundledLiveSourceEnabled(true, for: remoteLive, isPrivate: false)
        XCTAssertTrue(reloaded.isBundledLiveSourceEnabled(remoteLive, isPrivate: false))

        reloaded.setBundledLiveSourceEnabled(false, for: remoteLive, isPrivate: true)
        XCTAssertFalse(reloaded.isBundledLiveSourceEnabled(remoteLive, isPrivate: true))
        try reloaded.resetAllData()
        XCTAssertTrue(reloaded.isBundledLiveSourceEnabled(remoteLive, isPrivate: false))
        XCTAssertTrue(reloaded.isBundledLiveSourceEnabled(remoteLive, isPrivate: true))
        XCTAssertTrue(reloaded.isBundledLiveSourceEnabled(embeddedLive, isPrivate: false))
    }

    func testUpsertSubscriptionCanonicalTrailingSlashAndActiveDepotDeduplication() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("MarcoSubDedupe_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let storage = IOSStorageManager(storageDirectory: dir, keychain: InMemoryKeychainStore())
        let rawJson = #"{"sites":[{"key":"s1","name":"测试站","type":1,"api":"https://cms.marco.test/api.php/provide/vod/"}]}"#

        let first = try storage.upsertSubscription(
            name: "主仓",
            url: "https://depot.marco.test/sub-a.json",
            rawContent: rawJson,
            warehouseUrl: "https://warehouse.marco.test/dc.json",
            activeDepotUrl: "https://depot.marco.test/sub-a.json",
            activeDepotName: "线路A",
            depots: [
                CmsDepot(name: "线路A", url: "https://depot.marco.test/sub-a.json"),
                CmsDepot(name: "线路B", url: "https://depot.marco.test/sub-b.json"),
            ]
        )
        XCTAssertEqual(storage.subscriptions().count, 1)

        // Re-importing warehouse URL with trailing slash & mixed case must update in place instead of duplicating
        let second = try storage.upsertSubscription(
            name: "主仓更新",
            url: "https://depot.marco.test/sub-b.json",
            rawContent: rawJson,
            warehouseUrl: "HTTPS://WAREHOUSE.MARCO.TEST/dc.json/",
            activeDepotUrl: "https://depot.marco.test/sub-b.json"
        )
        XCTAssertEqual(storage.subscriptions().count, 1)
        XCTAssertEqual(second.entry.id, first.entry.id)

        // Importing the active depot URL directly as a single-depot URL must also match instead of creating a duplicate card
        let third = try storage.upsertSubscription(
            name: "单仓同址",
            url: "https://depot.marco.test/sub-b.json/",
            rawContent: rawJson
        )
        XCTAssertEqual(storage.subscriptions().count, 1)
        XCTAssertEqual(third.entry.id, first.entry.id)
    }
}
