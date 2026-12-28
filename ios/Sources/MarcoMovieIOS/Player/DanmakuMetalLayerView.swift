// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — 120Hz ProMotion Core Animation Danmaku Renderer
// Uses CADisplayLink (CAFrameRateRange 60–120Hz on iOS 15+) driving a recycled CALayer pool
// with background CoreText lookahead pre-rasterization, bounded LRU bitmap caching, lane-first
// fast rejection, playback-rate PLL clock smoothing, and single-CATransaction position stepping.

import CoreGraphics
import CoreText
import Foundation
import MarcoIOSCore
import QuartzCore
import UIKit

// MARK: - Weak CADisplayLink Proxy (Zero Retain Cycle)

private final class DanmakuDisplayLinkProxy: NSObject {
    weak var target: DanmakuMetalLayerView?

    init(target: DanmakuMetalLayerView) {
        self.target = target
    }

    @objc func handleDisplayLinkTick(_ link: CADisplayLink) {
        target?.stepFrame(link)
    }
}

// MARK: - Thread-Safe CoreText Bitmap Cache

private struct DanmakuBitmapCacheKey: Hashable, Sendable {
    let text: String
    let colorRgb: UInt32
    let fontDeciPt: Int
    let scaleDeci: Int
}

private struct DanmakuRenderedBitmap: @unchecked Sendable {
    let cgImage: CGImage
    let pointSize: CGSize
    let byteCost: Int
}

private final class DanmakuBitmapCache: @unchecked Sendable {
    private let lock = NSLock()
    private var entries: [DanmakuBitmapCacheKey: DanmakuRenderedBitmap] = [:]
    private var order: [DanmakuBitmapCacheKey] = []
    private var totalBytes: Int = 0
    private let maxEntries: Int
    private let maxBytes: Int

    init(maxEntries: Int = 256, maxBytes: Int = 28 * 1024 * 1024) {
        self.maxEntries = maxEntries
        self.maxBytes = maxBytes
    }

    func get(_ key: DanmakuBitmapCacheKey) -> DanmakuRenderedBitmap? {
        lock.lock()
        let hit = entries[key]
        lock.unlock()
        return hit
    }

    func insert(_ bitmap: DanmakuRenderedBitmap, for key: DanmakuBitmapCacheKey) {
        guard key.text.utf16.count <= 120, bitmap.byteCost <= (maxBytes / 4) else { return }
        lock.lock()
        if let existing = entries[key] {
            totalBytes -= existing.byteCost
            entries[key] = bitmap
            totalBytes += bitmap.byteCost
            lock.unlock()
            return
        }
        entries[key] = bitmap
        order.append(key)
        totalBytes += bitmap.byteCost
        while order.count > maxEntries || totalBytes > maxBytes {
            let oldest = order.removeFirst()
            if let removed = entries.removeValue(forKey: oldest) {
                totalBytes = max(0, totalBytes - removed.byteCost)
            }
        }
        lock.unlock()
    }

    func clear() {
        lock.lock()
        entries.removeAll()
        order.removeAll()
        totalBytes = 0
        lock.unlock()
    }
}

// MARK: - 120Hz Hardware-Accelerated Danmaku Overlay View

/// Hardware-composited danmaku layer view driven at up to 120Hz by `CADisplayLink`.
/// Pre-rasterizes each bullet comment off-main-thread via CoreText two-pass outer-only stroke +
/// solid fill bitmaps onto recycled `CALayer` nodes so 10,000+ self-hosted `danmu_api` barrages
/// glide smoothly without Main-Thread TextKit stalls or `time-pos` sawtooth jitter.
public final class DanmakuMetalLayerView: UIView {
    private struct ActiveDanmakuNode {
        let layer: CALayer
        let mode: DanmuMode
        let laneIndex: Int
        let width: CGFloat
        let height: CGFloat
        var x: CGFloat
        let y: CGFloat
        let velocityPxPerSec: CGFloat
        var remainingPinnedSec: CFTimeInterval
    }

    private static let maxPoolSize = 96
    private static let maxSimultaneousActive = 90
    private static let maxSpawnsPerFrame = 4
    private static let maxSyncCacheMissRendersPerFrame = 2
    private static let lookaheadPreRasterCount = 36
    private static let sameTickStaggerStepX: CGFloat = 18.0
    private static let horizontalLaneGap: CGFloat = 28.0
    private static let topSafeInset: CGFloat = 10.0
    private static let bottomSafeInset: CGFloat = 64.0

    private static let sharedColorSpace = CGColorSpaceCreateDeviceRGB()

    public private(set) var settings: DanmuSettings = DanmuSettings()
    public var isDanmakuEnabled: Bool = true {
        didSet {
            guard oldValue != isDanmakuEnabled else { return }
            isHidden = !isDanmakuEnabled
            if !isDanmakuEnabled {
                recycleAllActiveNodes()
            } else if !comments.isEmpty {
                seekCursor(toMs: currentInterpolatedTimeMs())
            }
            updateDisplayLinkActivity()
        }
    }

    public var loadedCommentCount: Int {
        comments.count
    }

    private var comments: [DanmuComment] = []
    private var nextCommentIndex: Int = 0
    private var lastPreRasterEndIndex: Int = -1
    private var blockFilter = DanmuBlockFilter(rules: [])

    private let bitmapCache = DanmakuBitmapCache()
    private let preRasterQueue = DispatchQueue(
        label: "com.pilipala.marcomovie.danmaku.preraster",
        qos: .userInitiated
    )
    private let generationLock = NSLock()
    private var preRasterGeneration: UInt64 = 0

    private var activeNodes: [ActiveDanmakuNode] = []
    private var recycledLayers: [CALayer] = []

    private var displayLink: CADisplayLink?
    private var lastFrameTimestamp: CFTimeInterval = 0

    private var isExternallyPaused: Bool = false
    private var isAppBackgrounded: Bool = false
    private var isPlaybackPlaying: Bool = false
    private var playbackRate: Float = 1.0
    private var playbackAnchorMs: Int64 = 0
    private var playbackAnchorHostTime: CFTimeInterval = 0
    private var lastSubmittedPlaybackMs: Int64 = -1

    private var lifecycleObservers: [NSObjectProtocol] = []

    // MARK: - Init & Lifecycle

    public override init(frame: CGRect) {
        super.init(frame: frame)
        commonInit()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        bumpPreRasterGeneration()
        invalidateDisplayLink()
        for token in lifecycleObservers {
            NotificationCenter.default.removeObserver(token)
        }
        lifecycleObservers.removeAll()
    }

    private func commonInit() {
        backgroundColor = .clear
        isOpaque = false
        isUserInteractionEnabled = false
        clipsToBounds = true
        layer.allowsGroupOpacity = false

        let center = NotificationCenter.default
        lifecycleObservers.append(
            center.addObserver(
                forName: UIApplication.didEnterBackgroundNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                self?.isAppBackgrounded = true
                self?.updateDisplayLinkActivity()
            }
        )
        lifecycleObservers.append(
            center.addObserver(
                forName: UIApplication.willEnterForegroundNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                self?.isAppBackgrounded = false
                self?.lastFrameTimestamp = 0
                self?.updateDisplayLinkActivity()
            }
        )
        lifecycleObservers.append(
            center.addObserver(
                forName: UIApplication.didReceiveMemoryWarningNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                self?.bitmapCache.clear()
            }
        )
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        let scale = resolvedScreenScale()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for node in activeNodes {
            node.layer.contentsScale = scale
        }
        for pooled in recycledLayers {
            pooled.contentsScale = scale
        }
        CATransaction.commit()
        updateDisplayLinkActivity()
    }

    public override func layoutSubviews() {
        super.layoutSubviews()
        realignPinnedNodesAfterBoundsChange()
    }

    // MARK: - Public API

    /// Replaces the loaded danmaku track with `comments` (auto-sorted, filtered, and deduplicated).
    public func load(comments newComments: [DanmuComment]) {
        let prepared = DanmuService.prepareCommentsForPlayback(
            newComments,
            blockRules: settings.blockRules
        )
        loadPrepared(comments: prepared)
    }

    /// Installs an already off-main-thread prepared (`prepareCommentsForPlayback`) danmaku track
    /// in O(1) main-thread time and kicks off background lookahead glyph pre-rasterization.
    public func loadPrepared(comments preparedComments: [DanmuComment]) {
        bumpPreRasterGeneration()
        recycleAllActiveNodes()
        blockFilter = DanmuBlockFilter(rules: settings.blockRules)
        comments = preparedComments
        lastPreRasterEndIndex = -1
        seekCursor(toMs: currentInterpolatedTimeMs())
        updateDisplayLinkActivity()
    }

    /// Updates active playback rate (`0.5x–3.0x`) while preserving smooth monotonic interpolation.
    public func setPlaybackRate(_ rate: Float) {
        let safeRate = (rate.isFinite && rate > 0.1) ? min(max(rate, 0.25), 5.0) : 1.0
        guard abs(safeRate - playbackRate) > 0.005 else { return }
        let now = CACurrentMediaTime()
        playbackAnchorMs = currentInterpolatedTimeMs(atHostTime: now)
        playbackAnchorHostTime = now
        playbackRate = safeRate
    }

    /// Synchronizes playback clock with the active player engine using monotonic PLL drift slewing
    /// so 80ms–250ms `time-pos` main-thread dispatch jitter never causes backward/forward danmaku bursts.
    public func updatePlaybackTime(ms: Int64, isPlaying: Bool, playbackRate: Float? = nil) {
        let now = CACurrentMediaTime()
        let clampedMs = max(0, ms)
        let prevMs = lastSubmittedPlaybackMs
        let wasPlaying = isPlaybackPlaying

        let didJumpBackward = prevMs >= 0 && clampedMs < prevMs - 1_200
        let didJumpForward = prevMs >= 0 && clampedMs > prevMs + 2_500

        lastSubmittedPlaybackMs = clampedMs
        isPlaybackPlaying = isPlaying

        if didJumpBackward || didJumpForward {
            playbackAnchorMs = clampedMs
            playbackAnchorHostTime = now
            if let explicitRate = playbackRate, explicitRate.isFinite, explicitRate > 0.1 {
                self.playbackRate = min(max(explicitRate, 0.25), 5.0)
            }
            recycleAllActiveNodes()
            seekCursor(toMs: clampedMs)
        } else if prevMs < 0 || !wasPlaying || !isPlaying {
            playbackAnchorMs = clampedMs
            playbackAnchorHostTime = now
            if let explicitRate = playbackRate, explicitRate.isFinite, explicitRate > 0.1 {
                self.playbackRate = min(max(explicitRate, 0.25), 5.0)
            }
            if prevMs < 0 {
                seekCursor(toMs: clampedMs)
            }
        } else {
            let predictedMs = currentInterpolatedTimeMs(atHostTime: now)
            let driftMs = clampedMs - predictedMs
            if abs(driftMs) > 380 {
                playbackAnchorMs = clampedMs
            } else if driftMs >= 0 {
                // Gently pull forward by 1/3 of positive drift
                playbackAnchorMs = predictedMs + (driftMs / 3)
            } else {
                // Never snap backward during normal forward playback; hold/slow gently
                playbackAnchorMs = predictedMs + (driftMs / 5)
            }
            playbackAnchorHostTime = now
            if let explicitRate = playbackRate, explicitRate.isFinite, explicitRate > 0.1 {
                self.playbackRate = min(max(explicitRate, 0.25), 5.0)
            }
        }

        updateDisplayLinkActivity()
    }

    public func setPaused(_ paused: Bool) {
        guard isExternallyPaused != paused else { return }
        let now = CACurrentMediaTime()
        if paused {
            playbackAnchorMs = currentInterpolatedTimeMs(atHostTime: now)
            playbackAnchorHostTime = now
        } else {
            lastFrameTimestamp = 0
            playbackAnchorHostTime = now
        }
        isExternallyPaused = paused
        updateDisplayLinkActivity()
    }

    public func clear() {
        bumpPreRasterGeneration()
        comments.removeAll()
        nextCommentIndex = 0
        lastPreRasterEndIndex = -1
        lastSubmittedPlaybackMs = -1
        playbackAnchorMs = 0
        recycleAllActiveNodes()
        bitmapCache.clear()
        updateDisplayLinkActivity()
    }

    public func applySettings(_ newSettings: DanmuSettings) {
        let offsetChanged = newSettings.timeOffsetMs != settings.timeOffsetMs
        let blockRulesChanged = newSettings.blockRules != settings.blockRules
        let fontChanged = abs(newSettings.fontSize - settings.fontSize) > 0.05
        settings = newSettings
        blockFilter = DanmuBlockFilter(rules: newSettings.blockRules)
        if fontChanged {
            bumpPreRasterGeneration()
            bitmapCache.clear()
            lastPreRasterEndIndex = -1
        }

        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let alpha = Float(newSettings.opacity)
        for node in activeNodes {
            node.layer.opacity = alpha
            switch node.mode {
            case .scroll:
                node.layer.isHidden = !newSettings.showScroll
            case .top:
                node.layer.isHidden = !newSettings.showTop
            case .bottom:
                node.layer.isHidden = !newSettings.showBottom
            }
        }
        CATransaction.commit()

        if blockRulesChanged && !comments.isEmpty {
            comments = comments.filter { !blockFilter.shouldBlock($0.text) }
            lastPreRasterEndIndex = -1
            seekCursor(toMs: currentInterpolatedTimeMs())
        } else if offsetChanged || fontChanged {
            seekCursor(toMs: currentInterpolatedTimeMs())
        }
        updateDisplayLinkActivity()
    }

    /// Injects an immediate on-screen comment (useful for user-sent or demo preview danmaku).
    public func sendLocalPreviewDanmaku(
        _ text: String,
        colorRgb: UInt32 = 0xFFFFFF,
        mode: DanmuMode = .scroll
    ) {
        guard isDanmakuEnabled, bounds.width > 40, bounds.height > 40 else { return }
        let comment = DanmuComment(
            id: "local_\(UUID().uuidString)",
            timeMs: Int(currentInterpolatedTimeMs()),
            mode: mode,
            colorRgb: colorRgb,
            text: text
        )
        var syncMisses = 0
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        _ = spawnCommentIfPossible(
            comment,
            allowOverflowFallback: true,
            staggerIndex: 0,
            syncCacheMissCount: &syncMisses
        )
        CATransaction.commit()
        updateDisplayLinkActivity()
    }

    // MARK: - DisplayLink Management

    private func ensureDisplayLink() {
        guard displayLink == nil else { return }
        let proxy = DanmakuDisplayLinkProxy(target: self)
        let link = CADisplayLink(target: proxy, selector: #selector(DanmakuDisplayLinkProxy.handleDisplayLinkTick(_:)))
        if #available(iOS 15.0, *) {
            link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        } else {
            link.preferredFramesPerSecond = 60
        }
        link.add(to: .main, forMode: .common)
        displayLink = link
    }

    private func invalidateDisplayLink() {
        displayLink?.invalidate()
        displayLink = nil
        lastFrameTimestamp = 0
    }

    private func updateDisplayLinkActivity() {
        let shouldRun = isDanmakuEnabled
            && !isExternallyPaused
            && !isAppBackgrounded
            && window != nil
            && (isPlaybackPlaying || !activeNodes.isEmpty)

        if shouldRun {
            ensureDisplayLink()
            if displayLink?.isPaused == true {
                lastFrameTimestamp = 0
                displayLink?.isPaused = false
            }
        } else {
            displayLink?.isPaused = true
            lastFrameTimestamp = 0
        }
    }

    // MARK: - Frame Stepping (60–120Hz Single-CATransaction Pipeline)

    fileprivate func stepFrame(_ link: CADisplayLink) {
        let frameTargetTime = link.targetTimestamp > 0 ? link.targetTimestamp : link.timestamp
        let dt: CFTimeInterval
        if lastFrameTimestamp <= 0 {
            let nominal = link.targetTimestamp > link.timestamp
                ? (link.targetTimestamp - link.timestamp)
                : (1.0 / 60.0)
            dt = min(max(nominal, 1.0 / 140.0), 0.033)
        } else {
            dt = min(max(frameTargetTime - lastFrameTimestamp, 0.002), 0.04)
        }
        lastFrameTimestamp = frameTargetTime

        guard isDanmakuEnabled && !isExternallyPaused && !isAppBackgrounded else {
            updateDisplayLinkActivity()
            return
        }

        let viewWidth = bounds.width
        guard viewWidth > 40 && bounds.height > 40 else { return }

        CATransaction.begin()
        CATransaction.setDisableActions(true)

        // 1. Advance existing nodes first so newly vacated right-edge lane slots are immediately reusable.
        var writeIdx = 0
        for readIdx in 0..<activeNodes.count {
            var node = activeNodes[readIdx]
            var alive = true

            switch node.mode {
            case .scroll:
                node.x -= node.velocityPxPerSec * CGFloat(dt)
                if node.x + node.width < -16.0 {
                    alive = false
                } else {
                    node.layer.position = CGPoint(x: node.x, y: node.y)
                }

            case .top, .bottom:
                node.remainingPinnedSec -= dt
                if node.remainingPinnedSec <= 0 {
                    alive = false
                }
            }

            if alive {
                activeNodes[writeIdx] = node
                writeIdx += 1
            } else {
                recycleLayer(node.layer)
            }
        }
        if writeIdx < activeNodes.count {
            activeNodes.removeSubrange(writeIdx..<activeNodes.count)
        }

        // 2. Emit due comments up to current interpolated playback timestamp.
        if isPlaybackPlaying && !comments.isEmpty {
            let currentMs = currentInterpolatedTimeMs(atHostTime: frameTargetTime)
            let effectiveMs = Int64(
                DanmuSegmentCache.computeEffectiveMs(
                    rawPositionMs: Int(currentMs),
                    timeOffsetMs: settings.timeOffsetMs
                )
            )
            var spawnedThisFrame = 0
            var syncMissRenders = 0
            var inspectedThisFrame = 0

            while nextCommentIndex < comments.count
                && spawnedThisFrame < Self.maxSpawnsPerFrame
                && inspectedThisFrame < 16
            {
                let candidate = comments[nextCommentIndex]
                let commentTimeMs = Int64(candidate.timeMs)
                if commentTimeMs > effectiveMs {
                    break
                }
                inspectedThisFrame += 1

                // Drop stale comments older than 1.2s behind the effective playhead immediately.
                if effectiveMs < 0 || (effectiveMs - commentTimeMs) > 1_200 {
                    nextCommentIndex += 1
                    continue
                }

                let outcome = spawnCommentIfPossible(
                    candidate,
                    allowOverflowFallback: false,
                    staggerIndex: spawnedThisFrame,
                    syncCacheMissCount: &syncMissRenders
                )
                switch outcome {
                case .spawned:
                    nextCommentIndex += 1
                    spawnedThisFrame += 1
                case .skippedNoLaneOrDisabled:
                    nextCommentIndex += 1
                case .deferredForBackgroundPreRaster:
                    // Leave `nextCommentIndex` on `candidate` so the very next vsync picks up
                    // the background-rasterized bitmap without spiking Main-Thread frame time.
                    inspectedThisFrame = 16
                }
            }

            scheduleLookaheadPreRasterizationIfNeeded()
        }

        CATransaction.commit()

        if !isPlaybackPlaying && activeNodes.isEmpty {
            updateDisplayLinkActivity()
        }
    }

    // MARK: - Spawning, Lane-First Rejection & Background Pre-Rasterization

    private enum SpawnAttemptOutcome {
        case spawned
        case skippedNoLaneOrDisabled
        case deferredForBackgroundPreRaster
    }

    private func spawnCommentIfPossible(
        _ comment: DanmuComment,
        allowOverflowFallback: Bool,
        staggerIndex: Int,
        syncCacheMissCount: inout Int
    ) -> SpawnAttemptOutcome {
        guard activeNodes.count < Self.maxSimultaneousActive else {
            return .skippedNoLaneOrDisabled
        }
        switch comment.mode {
        case .scroll where !settings.showScroll: return .skippedNoLaneOrDisabled
        case .top where !settings.showTop: return .skippedNoLaneOrDisabled
        case .bottom where !settings.showBottom: return .skippedNoLaneOrDisabled
        default: break
        }

        let fontSize = CGFloat(settings.fontSize)
        let laneHeight = ceil(fontSize * 1.42) + 6.0
        let usableHeight = max(laneHeight, bounds.height * CGFloat(settings.displayArea) - Self.topSafeInset)
        let maxLanes = min(settings.maxRows, max(1, Int(floor(usableHeight / laneHeight))))
        let viewWidth = bounds.width

        // Fast lane-availability pre-check BEFORE touching CoreText or bitmap cache!
        var preAllocatedPinnedLane: Int?
        switch comment.mode {
        case .scroll:
            if !allowOverflowFallback && !hasPotentiallyOpenScrollLane(maxLanes: maxLanes, viewWidth: viewWidth) {
                return .skippedNoLaneOrDisabled
            }
        case .top:
            let pinnedLanes = max(1, min(maxLanes, 5))
            guard let lane = allocatePinnedLane(mode: .top, maxLanes: pinnedLanes) else {
                return .skippedNoLaneOrDisabled
            }
            preAllocatedPinnedLane = lane
        case .bottom:
            let bottomMaxLanes = max(1, min(settings.maxRows, 4))
            guard let lane = allocatePinnedLane(mode: .bottom, maxLanes: bottomMaxLanes) else {
                return .skippedNoLaneOrDisabled
            }
            preAllocatedPinnedLane = lane
        }

        let screenScale = resolvedScreenScale()
        let cacheKey = Self.makeBitmapCacheKey(
            text: comment.text,
            colorRgb: comment.colorRgb,
            fontSize: fontSize,
            scale: screenScale
        )
        let rendered: DanmakuRenderedBitmap
        if let cached = bitmapCache.get(cacheKey) {
            rendered = cached
        } else {
            if !allowOverflowFallback && syncCacheMissCount >= Self.maxSyncCacheMissRendersPerFrame {
                return .deferredForBackgroundPreRaster
            }
            syncCacheMissCount += 1
            guard let fresh = Self.renderOutlinedCommentBitmap(
                text: comment.text,
                colorRgb: comment.colorRgb,
                fontSize: fontSize,
                scale: screenScale
            ) else {
                return .skippedNoLaneOrDisabled
            }
            bitmapCache.insert(fresh, for: cacheKey)
            rendered = fresh
        }

        let itemWidth = rendered.pointSize.width
        let itemHeight = rendered.pointSize.height

        switch comment.mode {
        case .scroll:
            let baseDuration = max(4.2, min(11.0, (7.6 / max(0.5, settings.speedMultiplier))))
            let velocity = (viewWidth + itemWidth) / CGFloat(baseDuration)
            let startX = viewWidth + 8.0 + CGFloat(max(0, staggerIndex)) * Self.sameTickStaggerStepX
            guard let lane = allocateScrollLane(
                maxLanes: maxLanes,
                incomingStartX: startX,
                incomingWidth: itemWidth,
                incomingVelocity: velocity,
                viewWidth: viewWidth,
                allowOverflowFallback: allowOverflowFallback
            ) else {
                return .skippedNoLaneOrDisabled
            }
            let y = Self.topSafeInset + CGFloat(lane) * laneHeight
            let bitmapLayer = dequeueLayer()
            configureInActiveTransaction(
                layer: bitmapLayer,
                bitmap: rendered,
                scale: screenScale,
                x: startX,
                y: y
            )
            activeNodes.append(
                ActiveDanmakuNode(
                    layer: bitmapLayer,
                    mode: .scroll,
                    laneIndex: lane,
                    width: itemWidth,
                    height: itemHeight,
                    x: startX,
                    y: y,
                    velocityPxPerSec: velocity,
                    remainingPinnedSec: 0
                )
            )
            return .spawned

        case .top:
            guard let lane = preAllocatedPinnedLane else { return .skippedNoLaneOrDisabled }
            let y = Self.topSafeInset + CGFloat(lane) * laneHeight
            let x = floor((viewWidth - itemWidth) * 0.5)
            let holdSec = min(5.5, max(2.6, 4.0 / max(0.5, settings.speedMultiplier)))
            let bitmapLayer = dequeueLayer()
            configureInActiveTransaction(
                layer: bitmapLayer,
                bitmap: rendered,
                scale: screenScale,
                x: x,
                y: y
            )
            activeNodes.append(
                ActiveDanmakuNode(
                    layer: bitmapLayer,
                    mode: .top,
                    laneIndex: lane,
                    width: itemWidth,
                    height: itemHeight,
                    x: x,
                    y: y,
                    velocityPxPerSec: 0,
                    remainingPinnedSec: holdSec
                )
            )
            return .spawned

        case .bottom:
            guard let lane = preAllocatedPinnedLane else { return .skippedNoLaneOrDisabled }
            let y = max(
                Self.topSafeInset,
                bounds.height - Self.bottomSafeInset - CGFloat(lane + 1) * laneHeight
            )
            let x = floor((viewWidth - itemWidth) * 0.5)
            let holdSec = min(5.5, max(2.6, 4.0 / max(0.5, settings.speedMultiplier)))
            let bitmapLayer = dequeueLayer()
            configureInActiveTransaction(
                layer: bitmapLayer,
                bitmap: rendered,
                scale: screenScale,
                x: x,
                y: y
            )
            activeNodes.append(
                ActiveDanmakuNode(
                    layer: bitmapLayer,
                    mode: .bottom,
                    laneIndex: lane,
                    width: itemWidth,
                    height: itemHeight,
                    x: x,
                    y: y,
                    velocityPxPerSec: 0,
                    remainingPinnedSec: holdSec
                )
            )
            return .spawned
        }
    }

    private func hasPotentiallyOpenScrollLane(maxLanes: Int, viewWidth: CGFloat) -> Bool {
        guard maxLanes > 0 else { return false }
        let thresholdX = viewWidth - Self.horizontalLaneGap
        var blockedLanes = 0
        var seenBlocked = Set<Int>()
        for node in activeNodes where node.mode == .scroll && node.laneIndex < maxLanes {
            if (node.x + node.width) > thresholdX {
                if seenBlocked.insert(node.laneIndex).inserted {
                    blockedLanes += 1
                    if blockedLanes >= maxLanes {
                        return false
                    }
                }
            }
        }
        return blockedLanes < maxLanes
    }

    private func allocateScrollLane(
        maxLanes: Int,
        incomingStartX: CGFloat,
        incomingWidth: CGFloat,
        incomingVelocity: CGFloat,
        viewWidth: CGFloat,
        allowOverflowFallback: Bool
    ) -> Int? {
        for lane in 0..<maxLanes {
            var rightmost: ActiveDanmakuNode?
            for node in activeNodes where node.mode == .scroll && node.laneIndex == lane {
                if let existing = rightmost {
                    if (node.x + node.width) > (existing.x + existing.width) {
                        rightmost = node
                    }
                } else {
                    rightmost = node
                }
            }
            guard let prev = rightmost else {
                return lane
            }
            let prevTailX = prev.x + prev.width
            guard prevTailX <= incomingStartX - Self.horizontalLaneGap else {
                continue
            }
            if incomingVelocity > prev.velocityPxPerSec {
                let prevRemainingExitSec = max(0, prevTailX) / max(1.0, prev.velocityPxPerSec)
                let catchupDistance = max(0, incomingStartX - prevTailX - Self.horizontalLaneGap)
                let catchupTime = catchupDistance / (incomingVelocity - prev.velocityPxPerSec)
                if catchupTime < prevRemainingExitSec {
                    continue
                }
            }
            return lane
        }
        let _ = incomingWidth
        let _ = viewWidth
        return allowOverflowFallback ? Int.random(in: 0..<max(1, maxLanes)) : nil
    }

    private func allocatePinnedLane(mode: DanmuMode, maxLanes: Int) -> Int? {
        var occupied = Set<Int>()
        for node in activeNodes where node.mode == mode {
            occupied.insert(node.laneIndex)
        }
        for lane in 0..<maxLanes where !occupied.contains(lane) {
            return lane
        }
        return nil
    }

    private func bumpPreRasterGeneration() {
        generationLock.lock()
        preRasterGeneration &+= 1
        generationLock.unlock()
    }

    private func currentPreRasterGeneration() -> UInt64 {
        generationLock.lock()
        let gen = preRasterGeneration
        generationLock.unlock()
        return gen
    }

    private func resolvedScreenScale() -> CGFloat {
        max(1.0, window?.screen.scale ?? UIScreen.main.scale)
    }

    private func scheduleLookaheadPreRasterizationIfNeeded(force: Bool = false) {
        guard !comments.isEmpty, nextCommentIndex < comments.count else { return }
        if !force && lastPreRasterEndIndex >= nextCommentIndex + (Self.lookaheadPreRasterCount / 2) {
            return
        }
        let startIdx = nextCommentIndex
        let endIdx = min(comments.count, startIdx + Self.lookaheadPreRasterCount)
        guard endIdx > startIdx else { return }
        lastPreRasterEndIndex = endIdx

        let slice = Array(comments[startIdx..<endIdx])
        let fontSize = CGFloat(settings.fontSize)
        let scale = resolvedScreenScale()
        let expectedGen = currentPreRasterGeneration()
        let cache = bitmapCache

        preRasterQueue.async { [weak self] in
            for item in slice {
                if let self = self {
                    if self.currentPreRasterGeneration() != expectedGen {
                        return
                    }
                } else {
                    return
                }
                let key = Self.makeBitmapCacheKey(
                    text: item.text,
                    colorRgb: item.colorRgb,
                    fontSize: fontSize,
                    scale: scale
                )
                if cache.get(key) != nil {
                    continue
                }
                if let rendered = Self.renderOutlinedCommentBitmap(
                    text: item.text,
                    colorRgb: item.colorRgb,
                    fontSize: fontSize,
                    scale: scale
                ) {
                    cache.insert(rendered, for: key)
                }
            }
        }
    }

    private static func makeBitmapCacheKey(
        text: String,
        colorRgb: UInt32,
        fontSize: CGFloat,
        scale: CGFloat
    ) -> DanmakuBitmapCacheKey {
        DanmakuBitmapCacheKey(
            text: text,
            colorRgb: colorRgb & 0x00FF_FFFF,
            fontDeciPt: Int((fontSize * 10.0).rounded()),
            scaleDeci: Int((scale * 10.0).rounded())
        )
    }

    // MARK: - Layer Pool & Thread-Safe CoreText Two-Pass Outer-Stroke Rasterization

    private func dequeueLayer() -> CALayer {
        if let reused = recycledLayers.popLast() {
            reused.isHidden = false
            return reused
        }
        let bitmapLayer = CALayer()
        bitmapLayer.anchorPoint = .zero
        bitmapLayer.contentsScale = resolvedScreenScale()
        bitmapLayer.contentsGravity = .resize
        bitmapLayer.drawsAsynchronously = false
        layer.addSublayer(bitmapLayer)
        return bitmapLayer
    }

    private func configureInActiveTransaction(
        layer bitmapLayer: CALayer,
        bitmap: DanmakuRenderedBitmap,
        scale: CGFloat,
        x: CGFloat,
        y: CGFloat
    ) {
        bitmapLayer.contents = bitmap.cgImage
        bitmapLayer.contentsScale = scale
        bitmapLayer.bounds = CGRect(origin: .zero, size: bitmap.pointSize)
        bitmapLayer.position = CGPoint(x: x, y: y)
        bitmapLayer.opacity = Float(settings.opacity)
        bitmapLayer.isHidden = false
    }

    private func recycleLayer(_ bitmapLayer: CALayer) {
        bitmapLayer.isHidden = true
        bitmapLayer.contents = nil
        if recycledLayers.count < Self.maxPoolSize {
            recycledLayers.append(bitmapLayer)
        } else {
            bitmapLayer.removeFromSuperlayer()
        }
    }

    private func recycleAllActiveNodes() {
        guard !activeNodes.isEmpty else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for node in activeNodes {
            recycleLayer(node.layer)
        }
        activeNodes.removeAll(keepingCapacity: true)
        CATransaction.commit()
    }

    private func realignPinnedNodesAfterBoundsChange() {
        guard !activeNodes.isEmpty, bounds.width > 40 else { return }
        let viewWidth = bounds.width
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for idx in 0..<activeNodes.count {
            if activeNodes[idx].mode == .top || activeNodes[idx].mode == .bottom {
                let centeredX = floor((viewWidth - activeNodes[idx].width) * 0.5)
                activeNodes[idx].x = centeredX
                activeNodes[idx].layer.position = CGPoint(x: centeredX, y: activeNodes[idx].y)
            }
        }
        CATransaction.commit()
    }

    private static let fontCacheLock = NSLock()
    private static var semiboldCtFontCache: [Int: CTFont] = [:]

    private static func cachedSemiboldCTFont(ofSize fontSize: CGFloat) -> CTFont {
        let fontDeciPt = Int((fontSize * 10.0).rounded())
        fontCacheLock.lock()
        if let hit = semiboldCtFontCache[fontDeciPt] {
            fontCacheLock.unlock()
            return hit
        }
        fontCacheLock.unlock()

        let resolvedSize = CGFloat(fontDeciPt) / 10.0
        let created = UIFont.systemFont(ofSize: resolvedSize, weight: .semibold) as CTFont

        fontCacheLock.lock()
        if semiboldCtFontCache.count >= 32 {
            semiboldCtFontCache.removeAll(keepingCapacity: true)
        }
        semiboldCtFontCache[fontDeciPt] = created
        fontCacheLock.unlock()
        return created
    }

    private static func renderOutlinedCommentBitmap(
        text: String,
        colorRgb: UInt32,
        fontSize: CGFloat,
        scale: CGFloat
    ) -> DanmakuRenderedBitmap? {
        guard !text.isEmpty else { return nil }
        let safeFontSize = max(10.0, min(fontSize, 64.0))
        let safeScale = max(1.0, min(scale, 4.0))
        let ctFont = cachedSemiboldCTFont(ofSize: safeFontSize)

        let attrs: [CFString: Any] = [
            kCTFontAttributeName: ctFont,
            kCTForegroundColorFromContextAttributeName: kCFBooleanTrue as Any,
        ]
        guard let cfAttr = CFAttributedStringCreate(
            kCFAllocatorDefault,
            text as CFString,
            attrs as CFDictionary
        ) else {
            return nil
        }
        let ctLine = CTLineCreateWithAttributedString(cfAttr)

        var ascent: CGFloat = 0
        var descent: CGFloat = 0
        var leading: CGFloat = 0
        let typoWidth = CGFloat(CTLineGetTypographicBounds(ctLine, &ascent, &descent, &leading))

        let strokeLineWidth = max(2.4, safeFontSize * 0.15)
        let padX: CGFloat = max(5.0, ceil(strokeLineWidth * 0.5 + 2.0))
        let padY: CGFloat = max(3.5, ceil(strokeLineWidth * 0.5 + 1.5))
        let textW = max(1.0, min(2_048.0, ceil(typoWidth)))
        let textH = max(ceil(safeFontSize * 1.26), ceil(ascent + descent + max(0, leading)))
        let pointSize = CGSize(width: textW + padX * 2.0, height: textH + padY * 2.0)

        let pxW = max(1, Int(ceil(pointSize.width * safeScale)))
        let pxH = max(1, Int(ceil(pointSize.height * safeScale)))
        let bitmapInfo = CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue

        guard let ctx = CGContext(
            data: nil,
            width: pxW,
            height: pxH,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: sharedColorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            return nil
        }

        ctx.scaleBy(x: safeScale, y: safeScale)
        ctx.setAllowsAntialiasing(true)
        ctx.setShouldAntialias(true)
        ctx.setAllowsFontSmoothing(true)
        ctx.setShouldSmoothFonts(false)

        let baselineY = padY + descent + max(0.0, (textH - (ascent + descent)) * 0.5)

        // Pass 1: Back — crisp rounded black outer contour (zero Gaussian shadow convolution,
        // zero negative strokeWidth, 100% thread-safe on background queues).
        ctx.saveGState()
        ctx.setLineJoin(.round)
        ctx.setLineCap(.round)
        ctx.setLineWidth(strokeLineWidth)
        ctx.setStrokeColor(red: 0.0, green: 0.0, blue: 0.0, alpha: 0.92)
        ctx.setTextDrawingMode(.stroke)
        ctx.textPosition = CGPoint(x: padX, y: baselineY)
        CTLineDraw(ctLine, ctx)
        ctx.restoreGState()

        // Pass 2: Front — 100% opaque solid RGB glyph fill covering internal component seams.
        let r = CGFloat((colorRgb >> 16) & 0xFF) / 255.0
        let g = CGFloat((colorRgb >> 8) & 0xFF) / 255.0
        let b = CGFloat(colorRgb & 0xFF) / 255.0
        ctx.saveGState()
        ctx.setFillColor(red: r, green: g, blue: b, alpha: 1.0)
        ctx.setTextDrawingMode(.fill)
        ctx.textPosition = CGPoint(x: padX, y: baselineY)
        CTLineDraw(ctLine, ctx)
        ctx.restoreGState()

        guard let cgImage = ctx.makeImage() else {
            return nil
        }
        return DanmakuRenderedBitmap(
            cgImage: cgImage,
            pointSize: pointSize,
            byteCost: pxW * pxH * 4
        )
    }

    /// Renders a single bullet comment using true two-pass outer-only stroke compositing:
    /// Pass 1 strokes the outer rounded contour in black, and Pass 2 paints 100% opaque solid RGB
    /// fill on top so variable-font CJK component seams never appear inside glyphs on iOS 17–26.
    public static func renderOutlinedCommentImage(
        text: String,
        colorRgb: UInt32,
        fontSize: CGFloat,
        scale: CGFloat
    ) -> UIImage {
        let safeScale = max(1.0, scale)
        if let bitmap = renderOutlinedCommentBitmap(
            text: text,
            colorRgb: colorRgb,
            fontSize: fontSize,
            scale: safeScale
        ) {
            return UIImage(cgImage: bitmap.cgImage, scale: safeScale, orientation: .up)
        }
        return UIImage()
    }

    public static func renderOutlinedDanmakuImageForTesting(
        text: String,
        colorRgb: UInt32 = 0xFFFFFF,
        fontSize: CGFloat = 20.0,
        scale: CGFloat = 2.0
    ) -> UIImage {
        renderOutlinedCommentImage(text: text, colorRgb: colorRgb, fontSize: fontSize, scale: scale)
    }

    // MARK: - Playback-Rate-Aware PLL Clock & Binary Search Cursor

    private func currentInterpolatedTimeMs(atHostTime hostTime: CFTimeInterval = CACurrentMediaTime()) -> Int64 {
        guard isPlaybackPlaying && !isExternallyPaused else {
            return playbackAnchorMs
        }
        let elapsedSec = max(0, hostTime - playbackAnchorHostTime)
        let scaledSec = min(elapsedSec, 1.5) * Double(playbackRate)
        let clampedElapsedMs = Int64((scaledSec * 1000.0).rounded())
        return playbackAnchorMs + clampedElapsedMs
    }

    private func seekCursor(toMs targetMs: Int64) {
        let effectiveTargetMs = Int64(
            DanmuSegmentCache.computeEffectiveMs(
                rawPositionMs: Int(targetMs),
                timeOffsetMs: settings.timeOffsetMs
            )
        )
        var low = 0
        var high = comments.count
        while low < high {
            let mid = (low + high) >> 1
            let commentTimeMs = Int64(comments[mid].timeMs)
            if commentTimeMs < effectiveTargetMs {
                low = mid + 1
            } else {
                high = mid
            }
        }
        nextCommentIndex = low
        lastPreRasterEndIndex = -1
        scheduleLookaheadPreRasterizationIfNeeded(force: true)
    }
}
