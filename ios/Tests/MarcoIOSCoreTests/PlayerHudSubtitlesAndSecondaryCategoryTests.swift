// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Regression Core Tests:
// 1. libmpv CJK Subtitle Performance Policy (bitmap vs text sub-visibility, font provider disabled)
// 2. SubtitleDocumentCodec.stripMarkup fast-path & ASS/HTML tag stripping
// 3. CmsParser two-level categories (JSON type_pid, nested children, XML pid) & multi-format filters
// 4. CatalogCategoryHierarchy (topLevelCategories, childCategories, activeTopLevelCategoryId,
//    flexible filter resolution, and primary inline sub-filter selection)

import Foundation
import XCTest
@testable import MarcoIOSCore

final class PlayerHudSubtitlesAndSecondaryCategoryTests: XCTestCase {

    // MARK: - 1. libmpv CJK Subtitle & Font Policy

    func testBitmapSubtitleCodecClassification() {
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("hdmv_pgs_subtitle"))
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("PGS"))
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("dvd_subtitle"))
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("dvdsub"))
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("dvb_subtitle"))
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("vobsub"))
        XCTAssertTrue(IosMpvProfile.isBitmapSubtitleCodec("xsub"))

        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec(""))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("ass"))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("ssa"))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("subrip"))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("srt"))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("webvtt"))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("mov_text"))
        XCTAssertFalse(IosMpvProfile.isBitmapSubtitleCodec("hdmv_text_subtitle"))
    }

    func testMpvSubVisibilityOnlyEnabledForVisibleBitmapTracks() {
        // Text subtitles (including CJK ASS/SRT) render via UIKit `sub-text`, so mpv `sub-visibility` stays OFF.
        XCTAssertFalse(
            IosMpvProfile.shouldEnableMpvSubVisibility(overlayEnabled: true, selectedTrackIsBitmap: false)
        )
        XCTAssertFalse(
            IosMpvProfile.shouldEnableMpvSubVisibility(overlayEnabled: false, selectedTrackIsBitmap: false)
        )
        // Graphic/bitmap subtitles (PGS/VOBSUB/DVB) enable mpv `sub-visibility` ONLY when overlay is visible.
        XCTAssertTrue(
            IosMpvProfile.shouldEnableMpvSubVisibility(overlayEnabled: true, selectedTrackIsBitmap: true)
        )
        XCTAssertFalse(
            IosMpvProfile.shouldEnableMpvSubVisibility(overlayEnabled: false, selectedTrackIsBitmap: true)
        )
    }

    func testMpvProfileDisablesLibassFontScanningAndEmbeddedFonts() {
        let props = IosMpvProfile.buildMpvProperties()
        XCTAssertEqual(props["sub-font-provider"], "none")
        XCTAssertEqual(props["embeddedfonts"], "no")
        XCTAssertEqual(props["sub-ass-override"], "strip")
    }

    // MARK: - 2. SubtitleDocumentCodec.stripMarkup Fast-Path & Tag Stripping

    func testStripMarkupFastPathAndMarkupRemoval() {
        XCTAssertEqual(SubtitleDocumentCodec.stripMarkup(""), "")
        XCTAssertEqual(SubtitleDocumentCodec.stripMarkup("  今天天气真好  "), "今天天气真好")
        XCTAssertEqual(SubtitleDocumentCodec.stripMarkup("Hello world"), "Hello world")
        XCTAssertEqual(
            SubtitleDocumentCodec.stripMarkup(#"{\an8\fnPingFang SC}第一行\N<i>第二行</i>\h结束"#),
            "第一行\n第二行 结束"
        )
        XCTAssertEqual(
            SubtitleDocumentCodec.stripMarkup(#"Line 1\nLine 2"#),
            "Line 1\nLine 2"
        )
    }

    // MARK: - 3. CmsParser Secondary Categories & Flexible Filters (Issue #279)

    func testParseCategoriesSupportsFlatParentIdNestedChildrenAndXmlPid() {
        let flatJson = """
        {
          "class": [
            {"type_id": 1, "type_pid": 0, "type_name": "电影"},
            {"type_id": 2, "type_pid": 0, "type_name": "电视剧"},
            {"type_id": 6, "type_pid": 1, "type_name": "动作片"},
            {"type_id": 7, "type_pid": 1, "type_name": "喜剧片"},
            {"type_id": 13, "type_pid": 2, "type_name": "国产剧"}
          ]
        }
        """
        let flatCats = CmsParser.parseCategories(flatJson)
        XCTAssertEqual(flatCats.count, 5)
        XCTAssertTrue(CatalogCategoryHierarchy.hasHierarchy(in: flatCats))
        XCTAssertEqual(CatalogCategoryHierarchy.topLevelCategories(from: flatCats).map(\.id), ["1", "2"])
        XCTAssertEqual(CatalogCategoryHierarchy.childCategories(of: "1", in: flatCats).map(\.name), ["动作片", "喜剧片"])
        XCTAssertEqual(CatalogCategoryHierarchy.childCategories(of: "2", in: flatCats).map(\.name), ["国产剧"])
        XCTAssertEqual(CatalogCategoryHierarchy.activeTopLevelCategoryId(for: "6", in: flatCats), "1")
        XCTAssertEqual(CatalogCategoryHierarchy.activeTopLevelCategoryId(for: "1", in: flatCats), "1")

        let nestedJson = """
        {
          "class": [
            {
              "type_id": "movie",
              "type_name": "电影",
              "children": [
                {"id": "movie_action", "name": "动作"},
                {"id": "movie_scifi", "name": "科幻"}
              ]
            }
          ]
        }
        """
        let nestedCats = CmsParser.parseCategories(nestedJson)
        XCTAssertEqual(CatalogCategoryHierarchy.topLevelCategories(from: nestedCats).map(\.id), ["movie"])
        XCTAssertEqual(
            CatalogCategoryHierarchy.childCategories(of: "movie", in: nestedCats).map(\.id),
            ["movie_action", "movie_scifi"]
        )

        let xml = """
        <?xml version="1.0" encoding="utf-8"?>
        <rss version="5.1">
          <class>
            <ty id="1" pid="0">电影</ty>
            <ty id="6" pid="1">动作片</ty>
            <ty id="7" type_pid="1">喜剧片</ty>
          </class>
        </rss>
        """
        let xmlCats = CmsParser.parseCategories(xml)
        XCTAssertEqual(CatalogCategoryHierarchy.topLevelCategories(from: xmlCats).map(\.id), ["1"])
        XCTAssertEqual(CatalogCategoryHierarchy.childCategories(of: "1", in: xmlCats).map(\.id), ["6", "7"])
    }

    func testParseCategoriesPreservesOrphanParentIdsAtTopLevel() {
        let categories = [
            CmsCategory(id: "10", name: "电影", parentId: "99"),
            CmsCategory(id: "20", name: "剧集", parentId: "0"),
        ]
        XCTAssertFalse(CatalogCategoryHierarchy.hasHierarchy(in: categories))
        XCTAssertEqual(CatalogCategoryHierarchy.topLevelCategories(from: categories).map(\.id), ["10", "20"])
    }

    func testParseFiltersSupportsAlternativeSchemasAndStringifiedPayloads() {
        let singularFilterJson = """
        {
          "filter": {
            "电影": [
              {"key": "area", "name": "地区", "options": [{"title": "全部", "id": ""}, {"title": "大陆", "id": "CN"}]},
              {"key": "class", "name": "剧情", "values": ["动作", "喜剧", "科幻"]}
            ],
            "*": {
              "id": "year",
              "label": "年份",
              "value": "2026,2025,2024"
            }
          }
        }
        """
        let parsed = CmsParser.parseFilters(singularFilterJson)
        XCTAssertEqual(parsed["电影"]?.count, 2)
        XCTAssertEqual(parsed["电影"]?[1].options.map(\.name), ["动作", "喜剧", "科幻"])
        XCTAssertEqual(parsed["*"]?.first?.key, "year")
        XCTAssertEqual(parsed["*"]?.first?.options.map(\.value), ["2026", "2025", "2024"])

        let nestedDataJson = """
        {
          "data": {
            "filters": "{\\"1\\":[{\\"key\\":\\"type\\",\\"name\\":\\"类型\\",\\"value\\":[{\\"n\\":\\"悬疑\\",\\"v\\":\\"mystery\\"}]}]}"
          }
        }
        """
        let nestedParsed = CmsParser.parseFilters(nestedDataJson)
        XCTAssertEqual(nestedParsed["1"]?.first?.key, "type")
        XCTAssertEqual(nestedParsed["1"]?.first?.options.first?.value, "mystery")
    }

    func testResolveFilterGroupsAndPrimaryInlineSubFilterPriority() {
        let categories = [
            CmsCategory(id: "1", name: "电影", parentId: "0"),
            CmsCategory(id: "6", name: "动作片", parentId: "1"),
            CmsCategory(id: "2", name: "动漫", parentId: "0"),
        ]
        let filtersByCategory: [String: [CmsFilterGroup]] = [
            "电影": [
                CmsFilterGroup(key: "year", name: "年份", options: [CmsFilterOption(name: "2026", value: "2026")]),
                CmsFilterGroup(
                    key: "class",
                    name: "剧情",
                    options: [
                        CmsFilterOption(name: "全部", value: ""),
                        CmsFilterOption(name: "科幻", value: "scifi"),
                        CmsFilterOption(name: "悬疑", value: "suspense"),
                    ]
                ),
            ],
            "*": [
                CmsFilterGroup(key: "area", name: "地区", options: [CmsFilterOption(name: "日本", value: "JP")]),
            ],
        ]

        // Matches by category display name
        let movieGroups = CatalogCategoryHierarchy.resolveFilterGroups(
            forCategoryId: "1",
            categories: categories,
            filtersByCategory: filtersByCategory
        )
        XCTAssertEqual(movieGroups.map(\.key), ["year", "class"])

        // Child category inherits parent filters when no child-specific map exists
        let actionGroups = CatalogCategoryHierarchy.resolveFilterGroups(
            forCategoryId: "6",
            categories: categories,
            filtersByCategory: filtersByCategory
        )
        XCTAssertEqual(actionGroups.map(\.key), ["year", "class"])

        // Unmatched category falls back to wildcard "*"
        let animeGroups = CatalogCategoryHierarchy.resolveFilterGroups(
            forCategoryId: "2",
            categories: categories,
            filtersByCategory: filtersByCategory
        )
        XCTAssertEqual(animeGroups.map(\.key), ["area"])

        // Primary inline sub-filter prioritizes `class`/`剧情` ahead of `year`
        let primary = CatalogCategoryHierarchy.primaryInlineSubFilterGroup(from: movieGroups)
        XCTAssertEqual(primary?.key, "class")
    }

    // MARK: - 5. High-FPS Speed-Up ProMotion Frame Pacing & Vsync Skip Cadence

    func testFramePacingPlanRampsProMotionTo120HzFor60FpsSpeedUp() {
        // 50/59.94/60FPS @ 1.0x on 120Hz ProMotion unlocks 120Hz (exact 2:1 integer cadence, zero 60Hz beat drops)
        // and never parks Metal frames behind a Main-Thread CADisplayLink gate.
        for fps in [50.0, 59.94, 60.0] {
            let baseHighFps = IosMpvProfile.resolveFramePacingPlan(
                sourceFps: fps,
                playbackRate: 1.0,
                displayMaxRefreshHz: 120.0
            )
            XCTAssertEqual(baseHighFps.minimumDisplayHz, 80.0, accuracy: 0.1)
            XCTAssertEqual(baseHighFps.maximumDisplayHz, 120.0, accuracy: 0.1)
            XCTAssertEqual(baseHighFps.preferredDisplayHz, 120.0, accuracy: 0.1)
            XCTAssertFalse(baseHighFps.shouldThrottleExcessRenders)
            XCTAssertFalse(baseHighFps.gatesMetalPresentationOnVsync)
        }

        // 60FPS @ 1.25x, 1.5x (90fps), and 2.0x (120fps) on 120Hz ProMotion ramp to 120Hz without render-skipping.
        for rate in [1.25, 1.5, 2.0] {
            let plan = IosMpvProfile.resolveFramePacingPlan(
                sourceFps: 60.0,
                playbackRate: rate,
                displayMaxRefreshHz: 120.0
            )
            XCTAssertEqual(plan.minimumDisplayHz, 80.0, accuracy: 0.1)
            XCTAssertEqual(plan.maximumDisplayHz, 120.0, accuracy: 0.1)
            XCTAssertEqual(plan.preferredDisplayHz, 120.0, accuracy: 0.1)
            XCTAssertFalse(plan.shouldThrottleExcessRenders)
            XCTAssertFalse(plan.gatesMetalPresentationOnVsync)
        }

        // 60FPS @ 3.0x (180fps) exceeds even 120Hz ProMotion and enables excess-render throttling.
        let fastProMotion = IosMpvProfile.resolveFramePacingPlan(
            sourceFps: 60.0,
            playbackRate: 3.0,
            displayMaxRefreshHz: 120.0
        )
        XCTAssertEqual(fastProMotion.preferredDisplayHz, 120.0, accuracy: 0.1)
        XCTAssertTrue(fastProMotion.shouldThrottleExcessRenders)
        XCTAssertFalse(fastProMotion.gatesMetalPresentationOnVsync)

        // On 60Hz displays, 60FPS @ 1.0x never throttles, while 1.25x-3.0x enables uniform PTS throttling.
        let normal60Hz = IosMpvProfile.resolveFramePacingPlan(
            sourceFps: 60.0,
            playbackRate: 1.0,
            displayMaxRefreshHz: 60.0
        )
        XCTAssertEqual(normal60Hz.preferredDisplayHz, 60.0, accuracy: 0.1)
        XCTAssertFalse(normal60Hz.shouldThrottleExcessRenders)

        let fast60Hz = IosMpvProfile.resolveFramePacingPlan(
            sourceFps: 60.0,
            playbackRate: 1.5,
            displayMaxRefreshHz: 60.0
        )
        XCTAssertEqual(fast60Hz.maximumDisplayHz, 60.0, accuracy: 0.1)
        XCTAssertEqual(fast60Hz.preferredDisplayHz, 60.0, accuracy: 0.1)
        XCTAssertTrue(fast60Hz.shouldThrottleExcessRenders)

        // 24FPS and 30FPS @ 1.0x on 120Hz ProMotion stay at 60Hz preferred (power efficient) and never throttle.
        for fps in [23.976, 30.0] {
            let standardPlan = IosMpvProfile.resolveFramePacingPlan(
                sourceFps: fps,
                playbackRate: 1.0,
                displayMaxRefreshHz: 120.0
            )
            XCTAssertEqual(standardPlan.preferredDisplayHz, 60.0, accuracy: 0.1)
            XCTAssertFalse(standardPlan.shouldThrottleExcessRenders)
            XCTAssertFalse(standardPlan.gatesMetalPresentationOnVsync)
        }
    }

    func testTargetPtsBresenhamPacingCoordinatesWithDecoderNonrefAndSeeks() {
        func simulateTargetPtsStream(
            displayHz: Double,
            effectiveFps: Double,
            incomingFrameFps: Double? = nil,
            durationSeconds: Double = 2.0
        ) -> (renderedFps: Double, skippedCount: Int, maxGap: Int, maxConsecutiveSkips: Int) {
            let actualIncomingFps = incomingFrameFps ?? effectiveFps
            let stepUs = Int64((1_000_000.0 / actualIncomingFps).rounded())
            let totalFrames = Int((actualIncomingFps * durationSeconds).rounded())
            var nextAllowedUs: Int64 = 0
            var lastSeenUs: Int64 = 0
            var consecutiveSkipped = 0
            var maxConsecutiveSkips = 0
            var renderedCount = 0
            var skippedCount = 0
            var prevRenderedIndex: Int?
            var maxGap = 1

            for idx in 1...totalFrames {
                let targetUs = 5_000_000 + Int64(idx) * stepUs
                let decision = IosMpvProfile.resolveTargetPtsPacing(
                    frameTargetTimeUs: targetUs,
                    frameFlags: 1,
                    nextAllowedTargetTimeUs: nextAllowedUs,
                    lastSeenTargetTimeUs: lastSeenUs,
                    displayRefreshHz: displayHz,
                    effectiveVideoFps: effectiveFps,
                    consecutiveSkippedCount: consecutiveSkipped
                )
                nextAllowedUs = decision.nextAllowedTargetTimeUs
                lastSeenUs = decision.lastSeenTargetTimeUs
                if decision.shouldSkip {
                    skippedCount += 1
                    consecutiveSkipped += 1
                    maxConsecutiveSkips = max(maxConsecutiveSkips, consecutiveSkipped)
                } else {
                    renderedCount += 1
                    if let prev = prevRenderedIndex {
                        maxGap = max(maxGap, idx - prev)
                    }
                    prevRenderedIndex = idx
                    consecutiveSkipped = 0
                }
            }
            return (Double(renderedCount) / durationSeconds, skippedCount, maxGap, maxConsecutiveSkips)
        }

        // 1. 60FPS @ 1.0x on 60Hz and 120Hz: strictly 0 dropped frames!
        let normal60 = simulateTargetPtsStream(displayHz: 60.0, effectiveFps: 60.0)
        XCTAssertEqual(normal60.skippedCount, 0)
        XCTAssertEqual(normal60.renderedFps, 60.0, accuracy: 0.5)

        // 2. 60FPS @ 1.5x (90fps -> 60Hz): smooth 2-of-3 Bresenham cadence (60fps, max 1 consecutive skip).
        let speed15On60 = simulateTargetPtsStream(displayHz: 60.0, effectiveFps: 90.0)
        XCTAssertEqual(speed15On60.renderedFps, 60.0, accuracy: 1.5)
        XCTAssertLessThanOrEqual(speed15On60.maxGap, 2)
        XCTAssertLessThanOrEqual(speed15On60.maxConsecutiveSkips, 1)

        // 3. 60FPS @ 2.0x (120fps -> 60Hz vs 120Hz ProMotion):
        let speed20On60 = simulateTargetPtsStream(displayHz: 60.0, effectiveFps: 120.0)
        XCTAssertEqual(speed20On60.renderedFps, 60.0, accuracy: 1.0)
        XCTAssertEqual(speed20On60.maxGap, 2)
        XCTAssertEqual(speed20On60.maxConsecutiveSkips, 1)

        let speed20On120 = simulateTargetPtsStream(displayHz: 120.0, effectiveFps: 120.0)
        XCTAssertEqual(speed20On120.skippedCount, 0)
        XCTAssertEqual(speed20On120.renderedFps, 120.0, accuracy: 0.5)

        // 4. Decoder `vd-lavc-framedrop=nonref` coordination: if FFmpeg already dropped non-reference
        // B-frames down to 60fps (16.67ms PTS spacing) while nominal effectiveVideoFps is 120fps or 180fps,
        // VO PTS pacing MUST NOT double-drop surviving reference frames!
        let preDropped60 = simulateTargetPtsStream(
            displayHz: 60.0,
            effectiveFps: 120.0,
            incomingFrameFps: 60.0
        )
        XCTAssertEqual(preDropped60.skippedCount, 0)
        XCTAssertEqual(preDropped60.renderedFps, 60.0, accuracy: 0.5)

        // 5. 60FPS @ 3.0x (180fps -> 60Hz and 120Hz ProMotion):
        let speed30On60 = simulateTargetPtsStream(displayHz: 60.0, effectiveFps: 180.0)
        XCTAssertEqual(speed30On60.renderedFps, 60.0, accuracy: 1.5)
        XCTAssertLessThanOrEqual(speed30On60.maxGap, 3)
        XCTAssertLessThanOrEqual(speed30On60.maxConsecutiveSkips, 2)

        let speed30On120 = simulateTargetPtsStream(displayHz: 120.0, effectiveFps: 180.0)
        XCTAssertEqual(speed30On120.renderedFps, 120.0, accuracy: 1.5)
        XCTAssertLessThanOrEqual(speed30On120.maxGap, 2)
        XCTAssertLessThanOrEqual(speed30On120.maxConsecutiveSkips, 1)

        // 6. Redraw frames (`MPV_RENDER_FRAME_INFO_REDRAW = 1 << 1`) and seek discontinuities never skip.
        let redrawDecision = IosMpvProfile.resolveTargetPtsPacing(
            frameTargetTimeUs: 10_005_000,
            frameFlags: 1 | (1 << 1),
            nextAllowedTargetTimeUs: 10_016_667,
            lastSeenTargetTimeUs: 10_000_000,
            displayRefreshHz: 60.0,
            effectiveVideoFps: 120.0,
            consecutiveSkippedCount: 0
        )
        XCTAssertFalse(redrawDecision.shouldSkip)

        let seekResetDecision = IosMpvProfile.resolveTargetPtsPacing(
            frameTargetTimeUs: 2_000_000,
            frameFlags: 1,
            nextAllowedTargetTimeUs: 10_016_667,
            lastSeenTargetTimeUs: 10_000_000,
            displayRefreshHz: 60.0,
            effectiveVideoFps: 120.0,
            consecutiveSkippedCount: 1
        )
        XCTAssertFalse(seekResetDecision.shouldSkip)
        XCTAssertEqual(seekResetDecision.nextAllowedTargetTimeUs, 2_000_000 + 16_667)
    }

    func testHighFpsSpeedTuningAndDirectStreamStartupBufferingFixes() {
        // 1. Dynamic decoder/scaler tuning across 1.0x -> 3.0x
        let normal1x = IosMpvProfile.resolveHighFpsSpeedTuning(sourceFps: 60.0, playbackRate: 1.0)
        XCTAssertEqual(normal1x.framedrop, "vo")
        XCTAssertEqual(normal1x.vdLavcFramedrop, "default")
        XCTAssertEqual(normal1x.scale, "spline36")
        XCTAssertFalse(normal1x.bypassGlslShaders)

        let speed125 = IosMpvProfile.resolveHighFpsSpeedTuning(sourceFps: 60.0, playbackRate: 1.25)
        XCTAssertEqual(speed125.framedrop, "decoder+vo")
        XCTAssertEqual(speed125.vdLavcFramedrop, "default")
        XCTAssertEqual(speed125.scale, "bilinear")
        XCTAssertTrue(speed125.bypassGlslShaders)

        for rate in [1.5, 2.0, 3.0] {
            let highSpeed = IosMpvProfile.resolveHighFpsSpeedTuning(sourceFps: 60.0, playbackRate: rate)
            XCTAssertEqual(highSpeed.framedrop, "decoder+vo")
            XCTAssertEqual(highSpeed.vdLavcFramedrop, "nonref")
            XCTAssertEqual(highSpeed.scale, "bilinear")
            XCTAssertTrue(highSpeed.bypassGlslShaders)
        }

        let swDecode = IosMpvProfile.resolveHighFpsSpeedTuning(
            sourceFps: 60.0,
            playbackRate: 1.25,
            hwdecCurrent: "no"
        )
        XCTAssertEqual(swDecode.vdLavcFramedrop, "nonref")

        // 2. Fast keyframe resume (`hr-seek = default`, `hr-seek-framedrop = yes`) while preserving `hwdec-image-format = auto`
        let props = IosMpvProfile.buildMpvProperties()
        XCTAssertEqual(props["hr-seek"], "default")
        XCTAssertEqual(props["hr-seek-framedrop"], "yes")
        XCTAssertEqual(props["hwdec-image-format"], "auto")

        // 3. Direct stream startup tuning & elimination of competing startup HTTP Range DV probes
        let localTuning = IosMpvProfile.resolveDirectStreamTuning(
            url: URL(fileURLWithPath: "/tmp/local_60fps.mkv"),
            hasDolbyVisionHint: true
        )
        XCTAssertEqual(localTuning.cachePause, "no")
        XCTAssertEqual(localTuning.streamLavfOptions, "")
        XCTAssertFalse(localTuning.shouldRunStartupNetworkDvProbe)

        let loopbackTuning = IosMpvProfile.resolveDirectStreamTuning(
            url: URL(string: "http://127.0.0.1:19080/stream?id=1")!,
            originalUrlHint: "https://pan.quark.cn/video.dovi.mkv",
            hasDolbyVisionHint: true
        )
        XCTAssertEqual(loopbackTuning.cachePause, "yes")
        XCTAssertEqual(loopbackTuning.streamLavfOptions, "")
        XCTAssertFalse(loopbackTuning.shouldRunStartupNetworkDvProbe)

        let hlsTuning = IosMpvProfile.resolveDirectStreamTuning(
            url: URL(string: "https://cdn.vod.example/live/index.m3u8")!,
            isLive: false,
            isHighRamDevice: true,
            hasDolbyVisionHint: false
        )
        XCTAssertEqual(hlsTuning.probesizeBytes, "1572864")
        XCTAssertEqual(hlsTuning.analyzeDurationSeconds, "1.5")
        XCTAssertEqual(hlsTuning.readaheadSeconds, "35")
        XCTAssertEqual(hlsTuning.cachePauseWaitSeconds, "0.5")
        XCTAssertFalse(hlsTuning.shouldRunStartupNetworkDvProbe)

        let remoteDvTuning = IosMpvProfile.resolveDirectStreamTuning(
            url: URL(string: "https://cdn.vod.example/movies/dovi_p5.mp4")!,
            hasDolbyVisionHint: true
        )
        XCTAssertEqual(remoteDvTuning.probesizeBytes, "4194304")
        XCTAssertEqual(remoteDvTuning.analyzeDurationSeconds, "3.0")
        XCTAssertTrue(remoteDvTuning.shouldRunStartupNetworkDvProbe)

        // 4. Buffering overlay debounce: immediate before frame 1, 0.55s once video is on screen
        XCTAssertEqual(IosMpvProfile.bufferingOverlayDebounceSeconds(hasRenderedFirstFrame: false), 0.0, accuracy: 0.001)
        XCTAssertEqual(IosMpvProfile.bufferingOverlayDebounceSeconds(hasRenderedFirstFrame: true), 0.55, accuracy: 0.001)
    }

    func testShouldSkipIntermediateRenderFrameProducesUniformVsyncCadence() {
        // Adversarial vo_libmpv simulation matching MMMpvNativeBridge.mm:
        // - video-timing-offset = 0.025 (frames arrive up to 25ms early)
        // - Skipped frames use BLOCK_FOR_TARGET_TIME = 0 (wall clock advances only 0.1ms!)
        // - Rendered frames use BLOCK_FOR_TARGET_TIME = 1 (render 1ms then wait until exact PTS)
        func simulateRealisticVoLibmpv(
            displayHz: Double,
            effectiveFps: Double,
            phase: Double,
            useVsyncTimestamp: Bool = true,
            durationSeconds: Double = 2.0
        ) -> (fps: Double, maxGap: Int, maxConsecutiveSkips: Int) {
            let vsyncInterval = 1.0 / displayHz
            let frameInterval = 1.0 / effectiveFps
            let totalFrames = Int((effectiveFps * durationSeconds).rounded())
            var wallTime = 10.0
            var lastRendered = 0.0
            var consecutiveSkipped = 0
            var maxConsecutiveSkips = 0
            var renderedCount = 0
            var previousRenderedIndex: Int?
            var maxGap = 1

            for index in 1...totalFrames {
                let pts = 10.0 + Double(index) * frameInterval
                let arrive = max(wallTime, pts - 0.025)
                let nextVsync: Double
                if useVsyncTimestamp {
                    let bucket = floor((arrive - (10.0 + phase * vsyncInterval)) / vsyncInterval) + 1.0
                    nextVsync = 10.0 + (bucket + phase) * vsyncInterval
                } else {
                    nextVsync = 0.0
                }
                let skip = IosMpvProfile.shouldSkipIntermediateRenderFrame(
                    nowSeconds: arrive,
                    lastRenderedSeconds: lastRendered,
                    nextVsyncTargetSeconds: nextVsync,
                    displayRefreshHz: displayHz,
                    effectiveVideoFps: effectiveFps,
                    consecutiveSkippedCount: consecutiveSkipped
                )
                if skip {
                    consecutiveSkipped += 1
                    maxConsecutiveSkips = max(maxConsecutiveSkips, consecutiveSkipped)
                    wallTime = arrive + 0.0001
                } else {
                    wallTime = max(arrive + 0.001, pts)
                    renderedCount += 1
                    if let prev = previousRenderedIndex {
                        maxGap = max(maxGap, index - prev)
                    }
                    previousRenderedIndex = index
                    lastRendered = wallTime
                    consecutiveSkipped = 0
                }
            }
            return (Double(renderedCount) / durationSeconds, maxGap, maxConsecutiveSkips)
        }

        // Sweep across 5 vsync phase offsets on BOTH 60Hz and 120Hz ProMotion displays.
        for phase in [0.0, 0.2, 0.4, 0.6, 0.8] {
            let r75 = simulateRealisticVoLibmpv(displayHz: 60.0, effectiveFps: 75.0, phase: phase)
            XCTAssertEqual(r75.fps, 60.0, accuracy: 1.5)
            XCTAssertLessThanOrEqual(r75.maxGap, 2)
            XCTAssertLessThanOrEqual(r75.maxConsecutiveSkips, 1)

            let r90 = simulateRealisticVoLibmpv(displayHz: 60.0, effectiveFps: 90.0, phase: phase)
            XCTAssertEqual(r90.fps, 60.0, accuracy: 1.5)
            XCTAssertLessThanOrEqual(r90.maxGap, 2)
            XCTAssertLessThanOrEqual(r90.maxConsecutiveSkips, 1)

            // Critical regression: 120fps on 60Hz MUST NOT burst-skip 4 frames under BLOCK=0!
            let r120 = simulateRealisticVoLibmpv(displayHz: 60.0, effectiveFps: 120.0, phase: phase)
            XCTAssertEqual(r120.fps, 60.0, accuracy: 1.5)
            XCTAssertLessThanOrEqual(r120.maxGap, 2)
            XCTAssertLessThanOrEqual(r120.maxConsecutiveSkips, 1)

            let r180 = simulateRealisticVoLibmpv(displayHz: 60.0, effectiveFps: 180.0, phase: phase)
            XCTAssertEqual(r180.fps, 60.0, accuracy: 1.5)
            XCTAssertLessThanOrEqual(r180.maxGap, 3)
            XCTAssertLessThanOrEqual(r180.maxConsecutiveSkips, 2)

            // 120Hz ProMotion: 120fps renders every single frame; 180fps converges cleanly to 120fps.
            let pro120 = simulateRealisticVoLibmpv(displayHz: 120.0, effectiveFps: 120.0, phase: phase)
            XCTAssertEqual(pro120.fps, 120.0, accuracy: 0.5)
            XCTAssertEqual(pro120.maxGap, 1)
            XCTAssertEqual(pro120.maxConsecutiveSkips, 0)

            let pro180 = simulateRealisticVoLibmpv(displayHz: 120.0, effectiveFps: 180.0, phase: phase)
            XCTAssertEqual(pro180.fps, 120.0, accuracy: 1.5)
            XCTAssertLessThanOrEqual(pro180.maxGap, 2)
            XCTAssertLessThanOrEqual(pro180.maxConsecutiveSkips, 1)
        }

        // Fallback mode (nextVsyncTargetSeconds == 0) must also never burst-skip under BLOCK=0.
        let fallback120 = simulateRealisticVoLibmpv(displayHz: 60.0, effectiveFps: 120.0, phase: 0.0, useVsyncTimestamp: false)
        XCTAssertEqual(fallback120.fps, 60.0, accuracy: 1.5)
        XCTAssertLessThanOrEqual(fallback120.maxConsecutiveSkips, 1)

        let fallback180 = simulateRealisticVoLibmpv(displayHz: 60.0, effectiveFps: 180.0, phase: 0.0, useVsyncTimestamp: false)
        XCTAssertEqual(fallback180.fps, 60.0, accuracy: 1.5)
        XCTAssertLessThanOrEqual(fallback180.maxConsecutiveSkips, 2)
    }

    func testFramePacingAndSkipDecisionsHandleAdversarialInputs() {
        // Non-finite, zero, and negative inputs sanitize safely without NaN/crash.
        let badPlan = IosMpvProfile.resolveFramePacingPlan(
            sourceFps: .nan,
            playbackRate: .infinity,
            displayMaxRefreshHz: -10.0
        )
        XCTAssertEqual(badPlan.sourceFps, 30.0, accuracy: 0.01)
        XCTAssertEqual(badPlan.playbackRate, 1.0, accuracy: 0.01)
        XCTAssertEqual(badPlan.effectiveDisplayCapHz, 60.0, accuracy: 0.01)
        XCTAssertFalse(badPlan.shouldThrottleExcessRenders)

        // First frame (lastRenderedSeconds == 0), NaN inputs, and starvation cap >= 4 never skip.
        XCTAssertFalse(
            IosMpvProfile.shouldSkipIntermediateRenderFrame(
                nowSeconds: 10.0,
                lastRenderedSeconds: 0.0,
                nextVsyncTargetSeconds: 10.016,
                displayRefreshHz: 60.0,
                effectiveVideoFps: 180.0,
                consecutiveSkippedCount: 0
            )
        )
        XCTAssertFalse(
            IosMpvProfile.shouldSkipIntermediateRenderFrame(
                nowSeconds: .nan,
                lastRenderedSeconds: 10.0,
                nextVsyncTargetSeconds: 10.016,
                displayRefreshHz: 60.0,
                effectiveVideoFps: 180.0,
                consecutiveSkippedCount: 0
            )
        )
        XCTAssertFalse(
            IosMpvProfile.shouldSkipIntermediateRenderFrame(
                nowSeconds: 10.005,
                lastRenderedSeconds: 10.000,
                nextVsyncTargetSeconds: 10.0166,
                displayRefreshHz: 60.0,
                effectiveVideoFps: 180.0,
                consecutiveSkippedCount: 4
            )
        )
        // Stale far-future nextVsyncTargetSeconds falls back cleanly instead of infinite skipping.
        XCTAssertFalse(
            IosMpvProfile.shouldSkipIntermediateRenderFrame(
                nowSeconds: 10.005,
                lastRenderedSeconds: 10.000,
                nextVsyncTargetSeconds: 999.0,
                displayRefreshHz: 60.0,
                effectiveVideoFps: 90.0,
                consecutiveSkippedCount: 0
            )
        )
    }

    // MARK: - 6. Cloudflare Workers `danmu_api` Hedged DoH Anti-Poisoning & Direct-IP Header Normalization

    func testDanmuApiCloudflareWorkersDnsPoisoningRecoveryAndHeaderNormalization() async throws {
        let syntheticWorkerHost = "danmu-fixture.workers.dev"
        var workerComps = URLComponents()
        workerComps.scheme = "https"
        workerComps.host = syntheticWorkerHost
        let workerOrigin = try XCTUnwrap(workerComps.url?.absoluteString)

        // 1. Serverless & Cloudflare classification + exclusion of cross-zone 104.16.x.x / 1.1.1.1 edges
        XCTAssertTrue(DanmuService.isDnsPoisonProneServerlessHost(syntheticWorkerHost))
        XCTAssertTrue(DanmuService.isCloudflareServerlessHost(syntheticWorkerHost))
        XCTAssertTrue(DanmuService.isDnsPoisonProneServerlessHost("my-danmu.vercel.app"))
        XCTAssertFalse(DanmuService.isCloudflareServerlessHost("my-danmu.vercel.app"))
        for ip in DanmuService.cloudflareWorkersAnycastFallbackIps {
            XCTAssertFalse(ip.hasPrefix("104.16."), "104.16.x.x returns CF 1003/1000 on *.workers.dev")
            XCTAssertNotEqual(ip, "1.1.1.1")
        }
        XCTAssertTrue(
            DohResolver.isCloudflareEdgeCrossZoneRejection(
                statusCode: 403,
                body: Data("error code: 1003".utf8)
            )
        )
        XCTAssertFalse(
            DohResolver.isCloudflareEdgeCrossZoneRejection(
                statusCode: 403,
                body: Data(#"{"errorCode":403,"message":"invalid token"}"#.utf8)
            )
        )

        // 2. Simulate Mainland China carrier UDP DNS poisoning where URLSession blackholes for 8s,
        // while DoH + direct-IP TLS SNI succeeds in <1s via 0.05s test hedge delay.
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [WorkersBlackholeMockURLProtocol.self]
        cfg.timeoutIntervalForRequest = 10
        let poisonedSession = URLSession(configuration: cfg)
        defer { poisonedSession.invalidateAndCancel() }

        let recordedCandidateIps = V31LockedStringArrayBox()

        let mockDoh = DohResolver(
            systemLookup: { _ in [] },
            dohQuery: { endpointUrl, _ in
                let queried = URLComponents(url: endpointUrl, resolvingAgainstBaseURL: false)?
                    .queryItems?.first(where: { $0.name == "name" || $0.name == "dn" })?.value ?? ""
                let json = #"{"Status":0,"Answer":[{"name":"\#(queried)","type":1,"TTL":120,"data":"104.21.96.156"}]}"#
                return Data(json.utf8)
            },
            directIpFetch: { req, ips, _ in
                recordedCandidateIps.set(ips)

                let url = req.url!
                let path = url.path
                if path == "/fixture_tok_01/api/config" {
                    let body = #"{"message":"ok","version":"1.13.4","deployPlatform":"cloudflare","hasPermission":true}"#
                    let resp = HTTPURLResponse(
                        url: url,
                        statusCode: 200,
                        httpVersion: "HTTP/1.1",
                        headerFields: [
                            "Content-Type": "application/json",
                            "Content-Encoding": "gzip",
                            "Transfer-Encoding": "chunked",
                        ]
                    )!
                    return (Data(body.utf8), resp)
                }
                if path.hasSuffix("/api/config") {
                    let resp = HTTPURLResponse(url: url, statusCode: 401, httpVersion: "HTTP/1.1", headerFields: nil)!
                    return (Data(#"{"message":"unauthorized"}"#.utf8), resp)
                }
                if path.contains("/api/v2/comment") {
                    let body = #"{"count":1,"comments":[{"cid":1,"p":"12.50,1,16777215,[BiliBili]1","m":"Workers直连弹幕成功"}]}"#
                    let resp = HTTPURLResponse(
                        url: url,
                        statusCode: 200,
                        httpVersion: "HTTP/1.1",
                        headerFields: [
                            "Content-Type": "application/json",
                            "Content-Encoding": "deflate",
                            "Transfer-Encoding": "chunked",
                        ]
                    )!
                    return (Data(body.utf8), resp)
                }
                let resp = HTTPURLResponse(url: url, statusCode: 404, httpVersion: "HTTP/1.1", headerFields: nil)!
                return (Data("{}".utf8), resp)
            },
            providers: [
                DohResolver.DohProvider(
                    endpoint: "https://doh-mock.test/resolve",
                    bootstrapIp: "223.5.5.5",
                    isDomestic: true
                ),
            ]
        )

        let service = DanmuService(
            session: poisonedSession,
            dohResolver: mockDoh,
            serverlessHedgeDelaySeconds: 0.05,
            standardHedgeDelaySeconds: 0.20
        )

        var okSettings = DanmuSettings()
        okSettings.danmuApiEnabled = true
        okSettings.danmuApiBaseUrl = workerOrigin
        okSettings.danmuApiToken = "fixture_tok_01"

        let t0 = CFAbsoluteTimeGetCurrent()
        let okReport = await service.probeDanmuApiConnectivity(settings: okSettings)
        let elapsed = CFAbsoluteTimeGetCurrent() - t0
        XCTAssertTrue(okReport.isReachable, "Expected hedged DoH recovery, got: \(okReport.message)")
        XCTAssertTrue(okReport.isAuthenticated)
        XCTAssertEqual(okReport.deployPlatform, "cloudflare")
        XCTAssertLessThan(elapsed, 2.5, "Hedged DoH race must cancel hanging poisoned URLSession well before 10s timeout")

        let capturedIps = recordedCandidateIps.get()
        XCTAssertTrue(capturedIps.contains("104.21.96.156"))
        XCTAssertTrue(capturedIps.contains("172.64.151.45"))

        var badSettings = okSettings
        badSettings.danmuApiToken = "wrong_token"
        let badReport = await service.probeDanmuApiConnectivity(settings: badSettings)
        XCTAssertTrue(badReport.isReachable)
        XCTAssertFalse(badReport.isAuthenticated)

        // Verify normalized Content-Encoding / Transfer-Encoding headers prevent double-inflate errors
        let candidate = DanmuFongmiCandidate(
            name: "测试剧集【B站】",
            platformTag: "B站",
            commentUrl: "\(workerOrigin)/fixture_tok_01/api/v2/comment/1001"
        )
        let comments = try await service.fetchCommentsFromFongmiCandidate(candidate, settings: okSettings)
        XCTAssertEqual(comments.count, 1)
        XCTAssertEqual(comments.first?.text, "Workers直连弹幕成功")

        // 3. Verify 302 redirect to loopback/private IP is strictly blocked by SSRF guard
        let ssrfDoh = DohResolver(
            systemLookup: { _ in [] },
            dohQuery: { endpointUrl, _ in
                let queried = URLComponents(url: endpointUrl, resolvingAgainstBaseURL: false)?
                    .queryItems?.first(where: { $0.name == "name" || $0.name == "dn" })?.value ?? ""
                let json = #"{"Status":0,"Answer":[{"name":"\#(queried)","type":1,"TTL":120,"data":"104.21.96.156"}]}"#
                return Data(json.utf8)
            },
            directIpFetch: { req, _, _ in
                let resp = HTTPURLResponse(
                    url: req.url!,
                    statusCode: 302,
                    httpVersion: "HTTP/1.1",
                    headerFields: ["Location": "http://127.0.0.1:9321/admin"]
                )!
                return (Data(), resp)
            },
            providers: [
                DohResolver.DohProvider(
                    endpoint: "https://doh-mock.test/resolve",
                    bootstrapIp: "223.5.5.5",
                    isDomestic: true
                ),
            ]
        )
        let ssrfService = DanmuService(
            session: poisonedSession,
            dohResolver: ssrfDoh,
            serverlessHedgeDelaySeconds: 0.01
        )
        do {
            _ = try await ssrfService.performDanmuRequest(
                URLRequest(url: URL(string: "\(workerOrigin)/redirect_ssrf")!, timeoutInterval: 5)
            )
            XCTFail("Expected SSRF loopback redirect to be blocked")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("内网") || error.localizedDescription.contains("回环"))
        }

        // 4. Verify DohResolver.coalesceInFlight unblocks cancelled waiters immediately without waiting 4s
        let slowDoh = DohResolver(
            systemLookup: { _ in [] },
            dohQuery: { _, _ in
                try await Task.sleep(nanoseconds: 4_000_000_000)
                return Data(#"{"Status":0,"Answer":[]}"#.utf8)
            },
            providers: [
                DohResolver.DohProvider(
                    endpoint: "https://doh-mock.test/resolve",
                    bootstrapIp: "223.5.5.5",
                    isDomestic: true
                ),
            ]
        )
        let cancelStart = CFAbsoluteTimeGetCurrent()
        let lookupTask = Task {
            await slowDoh.resolveViaDohOnly(host: syntheticWorkerHost)
        }
        try await Task.sleep(nanoseconds: 40_000_000)
        lookupTask.cancel()
        let cancelledIps = await lookupTask.value
        let cancelElapsed = CFAbsoluteTimeGetCurrent() - cancelStart
        XCTAssertTrue(cancelledIps.isEmpty)
        XCTAssertLessThan(cancelElapsed, 1.0, "Cancelled coalesceInFlight waiter must resume immediately")
    }

    func testSelfHostedDanmuPrepareCommentsForPlaybackSortsFiltersAndCapsBurstDuplicates() {
        var raw: [DanmuComment] = []
        raw.reserveCapacity(5_050)

        // Reverse-ordered 5,000 comments simulating merged multi-platform self-hosted danmu_api payload
        for idx in stride(from: 4_999, through: 0, by: -1) {
            raw.append(
                DanmuComment(
                    id: "c_\(idx)",
                    timeMs: idx * 300 + 1_000,
                    mode: .scroll,
                    colorRgb: 0xFFFFFF,
                    text: "弹幕条目 #\(idx)"
                )
            )
        }

        // Negative timestamp + whitespace-padded comment
        raw.append(DanmuComment(id: "neg_1", timeMs: -180, mode: .scroll, colorRgb: 0xFFCC00, text: "  开场高能  \n"))
        // Blank comment (must be dropped)
        raw.append(DanmuComment(id: "blank_1", timeMs: 500, mode: .scroll, colorRgb: 0xFFFFFF, text: "   \t  "))
        // Blocked keyword & regex comments (must be dropped)
        raw.append(DanmuComment(id: "blk_kw", timeMs: 1_200, mode: .scroll, colorRgb: 0xFFFFFF, text: "这里有剧透警告内容"))
        raw.append(DanmuComment(id: "blk_re", timeMs: 1_300, mode: .top, colorRgb: 0xFFFFFF, text: "加微 123456 领资源"))

        // 15 identical scroll burst duplicates + 4 top burst duplicates inside the same 250ms bucket [2000, 2249]
        for dup in 0..<15 {
            raw.append(
                DanmuComment(
                    id: "burst_scroll_\(dup)",
                    timeMs: 2_000 + (dup * 10),
                    mode: .scroll,
                    colorRgb: 0xFFFFFF,
                    text: "前方核能"
                )
            )
        }
        for dup in 0..<4 {
            raw.append(
                DanmuComment(
                    id: "burst_top_\(dup)",
                    timeMs: 2_020 + (dup * 15),
                    mode: .top,
                    colorRgb: 0xFF4444,
                    text: "前方核能"
                )
            )
        }

        let prepared = DanmuService.prepareCommentsForPlayback(
            raw,
            blockRules: ["剧透", #"re:加微\s?\d+"#],
            maxSameBucketDuplicates: 2
        )

        // Verify strict chronological ordering & negative timeMs clamped to 0
        XCTAssertEqual(prepared.first?.id, "neg_1")
        XCTAssertEqual(prepared.first?.timeMs, 0)
        XCTAssertEqual(prepared.first?.text, "开场高能")
        for i in 1..<prepared.count {
            XCTAssertLessThanOrEqual(prepared[i - 1].timeMs, prepared[i].timeMs)
        }

        // Verify blocked & blank entries were removed
        XCTAssertFalse(prepared.contains(where: { $0.id == "blank_1" || $0.id == "blk_kw" || $0.id == "blk_re" }))

        // Verify burst duplicates in bucket 8 (2000..2249ms) are capped to 2 per (mode, text)
        let scrollBurst = prepared.filter { ($0.timeMs / 250) == 8 && $0.mode == .scroll && $0.text == "前方核能" }
        let topBurst = prepared.filter { ($0.timeMs / 250) == 8 && $0.mode == .top && $0.text == "前方核能" }
        XCTAssertEqual(scrollBurst.count, 2)
        XCTAssertEqual(topBurst.count, 2)
        XCTAssertEqual(prepared.count, 5_000 + 1 + 2 + 2)
    }

    func testSubscriptionInPlaceOverwriteAndBundledLiveOverridePersistence() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("marco_v32_overwrite_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let storage = IOSStorageManager(storageDirectory: tempDir, keychain: InMemoryKeychainStore())

        // 1. Seed two subscriptions (first is multi-depot, second is regular) to verify slot order preservation
        let depotJson = #"{"sites":[{"key":"s_old","name":"旧子仓站点","type":1,"api":"https://vod1.example/api.php/provide/vod/"}]}"#
        let firstSub = try storage.upsertSubscription(
            id: "sub_slot_0",
            name: "原多仓订阅",
            url: "https://depot.example/sub1.json",
            rawContent: depotJson,
            group: "主力分组",
            enabled: false,
            warehouseUrl: "https://depot.example/index.json",
            activeDepotUrl: "https://depot.example/sub1.json",
            activeDepotName: "一号子仓",
            depots: [CmsDepot(name: "一号子仓", url: "https://depot.example/sub1.json", subscriptionId: "sub_slot_0")]
        ).entry

        let secondJson = #"""
        {
          "sites":[{"key":"s_two","name":"二号站点","type":1,"api":"https://vod2.example/api.php/provide/vod/"}],
          "lives":[
            {"name":"内置央视源","url":"https://live.example/cctv.m3u","ua":"LegacyUA/1.0"},
            {"name":"内置地方源","url":"https://live.example/local.m3u"}
          ]
        }
        """#
        _ = try storage.upsertSubscription(
            id: "sub_slot_1",
            name: "二号订阅",
            url: "https://vod2.example/config.json",
            rawContent: secondJson,
            group: "备用分组",
            enabled: true
        )
        let orderBeforeOverwrite = storage.subscriptions().map(\.id)
        XCTAssertEqual(orderBeforeOverwrite, ["sub_slot_1", "sub_slot_0"])

        // Overwrite sub_slot_0 in-place with a single-repository inline JSON config (replaceDepotMetadata: true)
        let overwrittenJson = #"{"sites":[{"key":"s_new_a","name":"新覆盖甲","type":1,"api":"https://vod-a.example/api.php/provide/vod/"},{"key":"s_new_b","name":"新覆盖乙","type":1,"api":"https://vod-b.example/api.php/provide/vod/"}]}"#
        let overwritten = try storage.upsertSubscription(
            id: firstSub.id,
            name: "已覆盖单仓订阅",
            url: "",
            rawContent: overwrittenJson,
            group: "4K分组",
            isPrivate: firstSub.isPrivate,
            enabled: firstSub.enabled,
            warehouseUrl: "",
            activeDepotUrl: "",
            activeDepotName: "",
            depots: [],
            replaceDepotMetadata: true
        ).entry

        let allSubs = storage.subscriptions()
        XCTAssertEqual(allSubs.map(\.id), orderBeforeOverwrite, "In-place overwrite must preserve original card order")
        XCTAssertEqual(overwritten.name, "已覆盖单仓订阅")
        XCTAssertEqual(overwritten.group, "4K分组")
        XCTAssertEqual(overwritten.enabled, false, "In-place overwrite must preserve existing enabled state")
        XCTAssertEqual(overwritten.siteCount, 2)
        XCTAssertTrue(overwritten.warehouseUrl.isEmpty, "replaceDepotMetadata must clear stale multi-depot warehouseUrl")
        XCTAssertTrue(overwritten.activeDepotUrl.isEmpty)
        XCTAssertTrue(overwritten.activeDepotName.isEmpty)
        XCTAssertTrue(overwritten.depots.isEmpty)

        let oldSyncKey = WebDavSyncService.canonicalSubscriptionSyncKey(
            url: firstSub.url,
            rawContent: firstSub.rawContent,
            warehouseUrl: firstSub.warehouseUrl
        )
        let newSyncKey = WebDavSyncService.canonicalSubscriptionSyncKey(
            url: overwritten.url,
            rawContent: overwritten.rawContent,
            warehouseUrl: overwritten.warehouseUrl
        )
        XCTAssertNotNil(
            storage.tombstones()["sub:\(oldSyncKey)"],
            "Overwriting a public subscription URL/content must tombstone the previous syncKey so WebDAV auto-sync never resurrects the old URL"
        )
        XCTAssertNil(storage.tombstones()["sub:\(newSyncKey)"])

        // 2. BundledLiveOverride: override name, inline playlist, User-Agent & logoTemplate while keeping disable toggle stable
        let initialLives = storage.mergedConfig().publicSupportedLives
        let cctvLive = try XCTUnwrap(initialLives.first(where: { $0.name == "内置央视源" }))
        storage.setBundledLiveSourceEnabled(false, for: cctvLive, isPrivate: false)
        XCTAssertFalse(storage.isBundledLiveSourceEnabled(cctvLive, isPrivate: false))

        let customM3u = "#EXTM3U\n#EXTINF:-1,CCTV-1 4K\nhttps://live.example/cctv1-4k.m3u8"
        storage.upsertBundledLiveOverride(
            BundledLiveOverride(
                name: "精修央视 4K 源",
                url: "",
                inlineContent: customM3u,
                userAgent: "MarcoLive/0.9.2",
                logoTemplate: "https://logo.example/{name}.png"
            ),
            for: cctvLive,
            isPrivate: false
        )

        let overriddenLives = storage.mergedConfig().publicSupportedLives
        let mutatedLive = try XCTUnwrap(overriddenLives.first(where: { $0.name == "精修央视 4K 源" }))
        XCTAssertEqual(mutatedLive.url, "")
        XCTAssertEqual(mutatedLive.inlineContent, customM3u)
        XCTAssertEqual(mutatedLive.headers["User-Agent"], "MarcoLive/0.9.2")
        XCTAssertEqual(mutatedLive.logoTemplate, "https://logo.example/{name}.png")
        XCTAssertFalse(mutatedLive.overrideIdentityKey.isEmpty)
        XCTAssertFalse(
            storage.isBundledLiveSourceEnabled(mutatedLive, isPrivate: false),
            "Bundled live enable/disable state must remain bound via overrideIdentityKey after rename & URL edit"
        )
        XCTAssertNotNil(storage.bundledLiveOverride(for: mutatedLive, isPrivate: false))

        // Reload a fresh IOSStorageManager on the same directory to verify disk persistence
        let reloadedStorage = IOSStorageManager(storageDirectory: tempDir, keychain: InMemoryKeychainStore())
        let reloadedLive = try XCTUnwrap(
            reloadedStorage.mergedConfig().publicSupportedLives.first(where: { $0.name == "精修央视 4K 源" })
        )
        XCTAssertEqual(reloadedLive.inlineContent, customM3u)
        XCTAssertFalse(reloadedStorage.isBundledLiveSourceEnabled(reloadedLive, isPrivate: false))

        // Restore default bundled live config
        reloadedStorage.removeBundledLiveOverride(for: reloadedLive, isPrivate: false)
        let restoredLive = try XCTUnwrap(
            reloadedStorage.mergedConfig().publicSupportedLives.first(where: { $0.name == "内置央视源" })
        )
        XCTAssertEqual(restoredLive.url, "https://live.example/cctv.m3u")
        XCTAssertTrue(restoredLive.inlineContent.isEmpty)

        // Re-apply an override and delete sub_slot_1 -> verify removeSubscription prunes orphaned override & disabled entries
        reloadedStorage.upsertBundledLiveOverride(
            BundledLiveOverride(name: "待清理覆盖", url: "https://live.example/temp.m3u"),
            for: restoredLive,
            isPrivate: false
        )
        reloadedStorage.removeSubscription(id: "sub_slot_1")
        XCTAssertNil(reloadedStorage.bundledLiveOverride(for: restoredLive, isPrivate: false))
        XCTAssertTrue(reloadedStorage.isBundledLiveSourceEnabled(restoredLive, isPrivate: false))
    }
}

private final class V31LockedStringArrayBox: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String] = []

    func set(_ next: [String]) {
        lock.lock()
        items = next
        lock.unlock()
    }

    func get() -> [String] {
        lock.lock()
        let copy = items
        lock.unlock()
        return copy
    }
}

private final class WorkersBlackholeMockURLProtocol: URLProtocol {
    private let stateLock = NSLock()
    private var workItem: DispatchWorkItem?
    private var stopped = false

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        let item = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.stateLock.lock()
            let isStopped = self.stopped
            self.stateLock.unlock()
            guard !isStopped else { return }
            self.client?.urlProtocol(self, didFailWithError: URLError(.timedOut))
        }
        stateLock.lock()
        workItem = item
        stateLock.unlock()
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + 8.0, execute: item)
    }

    override func stopLoading() {
        stateLock.lock()
        stopped = true
        let item = workItem
        workItem = nil
        stateLock.unlock()
        item?.cancel()
    }
}


