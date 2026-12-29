// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — 120Hz ProMotion Core Animation Danmaku Renderer
// Uses CADisplayLink (CAFrameRateRange 60–120Hz on iOS 15+) driving a recycled CATextLayer pool
// with multi-lane collision avoidance and zero Auto Layout churn.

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

// MARK: - 120Hz Hardware-Accelerated Danmaku Overlay View

/// Hardware-composited danmaku layer view driven at up to 120Hz by `CADisplayLink`.
/// Recycles `CATextLayer` nodes directly on the layer tree so scrolling bullet comments remain
/// razor-sharp and stutter-free across iPhone ProMotion displays and iPad Split View.
public final class DanmakuMetalLayerView: UIView {
    private struct ActiveDanmakuNode {
        let id: String
        let layer: CATextLayer
        let mode: DanmuMode
        let laneIndex: Int
        let width: CGFloat
        var x: CGFloat
        let velocityPxPerSec: CGFloat
        let startMs: Int64
        let contested: Bool
        let visibleMs: Int64
        let endMs: Int64
    }

    private static let maxPoolSize = 96
    private static let maxSimultaneousActive = 90
    /// The subtitle is hosted outside this layer in both fullscreen and portrait layouts.
    weak var subtitleObstacle: UIView?
    private var lastRows: Int?
    private var lastRenderedMs: Int64?
    private var collisions = DanmuCollisionQueue()
    private var previousScrollTime: Int?
    private var currentWindow: (id: String, index: Int)?
    private var pins = [DanmuComment]()
    private var nextPinIndex = 0
    private static let topSafeInset: CGFloat = 10.0
    private static let bottomSafeInset: CGFloat = 64.0

    public private(set) var settings: DanmuSettings = DanmuSettings()
    public var isDanmakuEnabled: Bool = true {
        didSet {
            guard oldValue != isDanmakuEnabled else { return }
            isHidden = !isDanmakuEnabled
            if !isDanmakuEnabled {
                recycleAllActiveNodes()
            } else if loadedCommentCount > 0 {
                seekCursor(toMs: currentInterpolatedTimeMs())
            }
            updateDisplayLinkActivity()
        }
    }

    public var loadedCommentCount: Int {
        comments.count + pins.count
    }

    private var comments: [DanmuComment] = []
    private var original: [DanmuComment] = []
    private var measuredSizes = [String:CGSize]()
    private var lastCanvas = CGSize.zero
    private var nextCommentIndex: Int = 0
    private var blockFilter = DanmuBlockFilter(rules: [])

    private var activeNodes: [ActiveDanmakuNode] = []
    private var recycledLayers: [CATextLayer] = []

    private var displayLink: CADisplayLink?

    private var isExternallyPaused: Bool = false
    private var isAppBackgrounded: Bool = false
    private var isPlaybackPlaying: Bool = false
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
                self?.updateDisplayLinkActivity()
            }
        )
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        let scale = window?.screen.scale ?? UIScreen.main.scale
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
        if lastCanvas != bounds.size {
            if lastCanvas != .zero {
                recycleAllActiveNodes()
                seekCursor(toMs:currentInterpolatedTimeMs())
            }
            lastCanvas = bounds.size
        }
    }

    // MARK: - Public API

    /// Replaces the loaded danmaku track with `comments` (auto-sorted by timestamp and filtered).
    func loadWindow(_ track: DanmuTrack) {
        guard let source = track.source, let index = track.window else {
            load(comments: track.comments)
            return
        }
        // A sparse current window may already be on screen while alternatives load.
        if currentWindow?.id == source.id, currentWindow?.index == index, original == track.comments { return }
        if currentWindow?.id == source.id, currentWindow?.index == index - 1 {
            // Preserve live layers, including pending pins. Never replay the previous window's tail.
            original = track.comments
            rebuildTracks()
            seekCursor(toMs: currentInterpolatedTimeMs(), minimum: Int64(index * 30_000))
            updateDisplayLinkActivity()
        } else {
            load(comments: track.comments)
        }
        currentWindow = (source.id, index)
    }

    public func load(comments newComments: [DanmuComment]) {
        currentWindow = nil
        recycleAllActiveNodes()
        blockFilter = DanmuBlockFilter(rules: settings.blockRules)
        original = DanmuSegmentCache.normalized(newComments)
        rebuildTracks()
        seekCursor(toMs: currentInterpolatedTimeMs())
        updateDisplayLinkActivity()
    }

    private func rebuildTracks() {
        comments.removeAll(keepingCapacity: true)
        pins.removeAll(keepingCapacity: true)
        for item in original where !blockFilter.shouldBlock(item.text) {
            if item.mode == .scroll { comments.append(item) } else { pins.append(item) }
        }
    }

    /// Synchronizes playback clock with the active player engine; automatically detects seeks.
    public func updatePlaybackTime(ms: Int64, isPlaying: Bool) {
        let now = CACurrentMediaTime()
        let clampedMs = max(0, ms)
        let prevMs = lastSubmittedPlaybackMs

        let didJumpBackward = prevMs >= 0 && clampedMs < prevMs - 1_200
        let didJumpForward = prevMs >= 0 && clampedMs > prevMs + 2_500

        lastSubmittedPlaybackMs = clampedMs
        playbackAnchorMs = clampedMs
        playbackAnchorHostTime = now
        isPlaybackPlaying = isPlaying

        if didJumpBackward || didJumpForward {
            recycleAllActiveNodes()
            seekCursor(toMs: clampedMs)
        } else if prevMs < 0 {
            seekCursor(toMs: clampedMs)
        }

        updateDisplayLinkActivity()
    }

    func seekPlaybackTime(ms: Int64, isPlaying: Bool) {
        recycleAllActiveNodes()
        lastSubmittedPlaybackMs = -1
        updatePlaybackTime(ms: ms, isPlaying: isPlaying)
    }

    public func setPaused(_ paused: Bool) {
        guard isExternallyPaused != paused else { return }
        isExternallyPaused = paused
        if !paused {
            playbackAnchorHostTime = CACurrentMediaTime()
        }
        updateDisplayLinkActivity()
    }

    public func clear() {
        currentWindow = nil
        pins.removeAll()
        nextPinIndex = 0
        original.removeAll()
        comments.removeAll()
        measuredSizes.removeAll()
        nextCommentIndex = 0
        lastSubmittedPlaybackMs = -1
        playbackAnchorMs = 0
        recycleAllActiveNodes()
        updateDisplayLinkActivity()
    }

    public func applySettings(_ newSettings: DanmuSettings) {
        let offsetChanged = newSettings.timeOffsetMs != settings.timeOffsetMs
        let blockRulesChanged = newSettings.blockRules != settings.blockRules
        let geometryChanged = newSettings.fontSize != settings.fontSize || newSettings.maxRows != settings.maxRows
            || newSettings.displayArea != settings.displayArea
        if newSettings.showScroll != settings.showScroll || newSettings.showTop != settings.showTop ||
            newSettings.showBottom != settings.showBottom || newSettings.speedMultiplier != settings.speedMultiplier {
            collisions.clear()
            previousScrollTime = nil
        }
        if geometryChanged { measuredSizes.removeAll() }
        settings = newSettings
        blockFilter = DanmuBlockFilter(rules: newSettings.blockRules)

        for node in activeNodes { node.layer.opacity = Float(newSettings.opacity) }
        let hiddenModes = activeNodes.contains {
            switch $0.mode {
            case .scroll: return !newSettings.showScroll
            case .top: return !newSettings.showTop
            case .bottom: return !newSettings.showBottom
            }
        }
        if blockRulesChanged { rebuildTracks() }
        if hiddenModes || blockRulesChanged || offsetChanged || geometryChanged {
            recycleAllActiveNodes()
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
        let now = max(lastRenderedMs ?? effectiveMs, effectiveMs)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        spawnCommentIfPossible(comment, now: now, start: now, rows: usableRows, allowWait: false)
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
    }

    private func updateDisplayLinkActivity() {
        let shouldRun = isDanmakuEnabled
            && !isExternallyPaused
            && !isAppBackgrounded
            && window != nil
            && isPlaybackPlaying && (loadedCommentCount > 0 || !activeNodes.isEmpty)

        if shouldRun {
            ensureDisplayLink()
            if displayLink?.isPaused == true {
                displayLink?.isPaused = false
            }
        } else {
            displayLink?.isPaused = true
        }
    }

    // MARK: - Frame Stepping (120Hz)

    private var effectiveMs: Int64 {
        Int64(DanmuSegmentCache.computeEffectiveMs(
            rawPositionMs: Int(currentInterpolatedTimeMs()), timeOffsetMs: settings.timeOffsetMs
        ))
    }

    private var pitch: CGFloat { ceil(CGFloat(settings.fontSize) * 1.42) + 6 }

    private var usableRows: Int {
        var bottom = max(safeAreaInsets.bottom, Self.bottomSafeInset)
        if let obstacle = subtitleObstacle, !obstacle.isHidden, obstacle.window === window {
            let rect = convert(obstacle.bounds, from: obstacle)
            if rect.intersects(bounds) { bottom = max(bottom, bounds.maxY - rect.minY + 6) }
        }
        return DanmuLanePlanner.rowCount(height: bounds.height, top: max(safeAreaInsets.top, Self.topSafeInset),
                                          bottom: bottom, area: settings.displayArea,
                                          pitch: pitch, limit: settings.maxRows)
    }

    fileprivate func stepFrame(_ link: CADisplayLink) {
        guard isDanmakuEnabled && isPlaybackPlaying && !isExternallyPaused && !isAppBackgrounded else {
            updateDisplayLinkActivity()
            return
        }
        let rows = usableRows
        let clock = effectiveMs
        // Ignore minor player clock corrections. Explicit seeks reset the presentation clock.
        let now = max(lastRenderedMs ?? clock, clock)
        lastRenderedMs = now
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        var count = 0
        var hasContestedPin = false
        for index in activeNodes.indices {
            var node = activeNodes[index]
            guard node.endMs > now, node.laneIndex < rows, bounds.width > 40 else {
                recycleLayer(node.layer)
                continue
            }
            if node.mode == .scroll {
                node.x = bounds.width - node.velocityPxPerSec * CGFloat(now - node.startMs) / 1_000
                node.layer.frame.origin.x = node.x
            } else {
                node.layer.isHidden = now < node.visibleMs
                if node.contested { hasContestedPin = true }
            }
            activeNodes[count] = node
            count += 1
        }
        if count < activeNodes.count { activeNodes.removeSubrange(count...) }
        guard rows > 0, bounds.width > 40 else {
            collisions.clear()
            previousScrollTime = nil
            lastRows = 0
            return
        }
        if lastRows == 0 { seekCursor(toMs: currentInterpolatedTimeMs()) }
        lastRows = rows

        // The two cursors let a pin due in this frame win over an as-yet undrawn
        // scroll without evicting an existing layer or rescanning earlier segments.
        let budget = max(6, min(16, rows + 2))
        var allowWait = !hasContestedPin
        for _ in 0..<min(4, budget / 2) where nextPinIndex < pins.count {
            let pin = pins[nextPinIndex]
            let start = Int64(pin.timeMs)
            guard start <= now else { break }
            nextPinIndex += 1
            guard now - start <= DanmuLanePlanner.pinLifetimeMs - DanmuLanePlanner.minimumReadMs,
                  pin.mode == .top ? settings.showTop : settings.showBottom else { continue }
            spawnCommentIfPossible(pin, now: now, start: start, rows: rows, allowWait: allowWait)
            allowWait = false
        }
        for _ in 0..<budget where nextCommentIndex < comments.count {
            let candidate = comments[nextCommentIndex]
            let start = Int64(candidate.timeMs)
            guard start <= now else { break }
            nextCommentIndex += 1
            guard settings.showScroll, now - start <= 1_200 else { continue }
            let simultaneous = previousScrollTime == candidate.timeMs
            previousScrollTime = candidate.timeMs
            if !spawnCommentIfPossible(candidate, now: now, start: now, rows: rows, allowWait: false), simultaneous {
                collisions.offer(candidate, now: now, rows: rows)
            }
        }
        let occupied = activeNodes.contains { $0.mode != .scroll } ||
            (nextPinIndex < pins.count && pins[nextPinIndex].timeMs <= Int(now)) ||
            (nextCommentIndex < comments.count && comments[nextCommentIndex].timeMs <= Int(now))
        var pending = collisions
        pending.retry(now: now, rows: rows, hasPin: occupied) { item in
            self.spawnCommentIfPossible(item, now: now, start: now, rows: rows, allowWait: false)
        }
        collisions = pending
    }

    @discardableResult
    private func spawnCommentIfPossible(_ comment: DanmuComment, now: Int64, start: Int64,
                                        rows: Int, allowWait: Bool) -> Bool {
        guard settings.allows(comment.mode) else { return true }
        if activeNodes.contains(where: { $0.id == comment.id }) { return true }
        guard activeNodes.count < Self.maxSimultaneousActive else { return false }

        let fontSize = CGFloat(settings.fontSize)
        let attributed = makeAttributedText(for: comment, fontSize: fontSize)
        let measured: CGSize
        if let cached = measuredSizes[comment.text] {
            measured = cached
        } else {
            measured = attributed.boundingRect(
                with: CGSize(width: CGFloat.greatestFiniteMagnitude, height: fontSize * 1.6),
                options: [.usesLineFragmentOrigin, .usesFontLeading],
                context: nil
            ).size
            if measuredSizes.count >= 512 { measuredSizes.removeAll(keepingCapacity:true) }
            measuredSizes[comment.text] = measured
        }
        let itemWidth = ceil(measured.width) + 12.0
        let itemHeight = ceil(max(measured.height, fontSize * 1.32)) + 4.0
        guard rows > 0, itemHeight <= pitch else { return true }
        let scrolling = comment.mode == .scroll
        let seconds = max(4.2, min(11, 7.6 / max(0.5, settings.speedMultiplier)))
        let speed = scrolling ? (bounds.width + itemWidth) / CGFloat(seconds) : 0
        let end = start + (scrolling ? Int64(seconds * 1_000) : DanmuLanePlanner.pinLifetimeMs)
        var planner = DanmuLanePlanner(width: bounds.width, rows: rows, textWidth: itemWidth,
                                       speed: speed, remainingMs: end - now)
        for node in activeNodes {
            planner.occupy(row: node.laneIndex, x: node.x, textWidth: node.width,
                           speed: node.velocityPxPerSec, remainingMs: node.endMs - now)
        }
        guard let placement = planner.placement(bottom: comment.mode == .bottom, allowWait: allowWait)
        else { return false }
        let y = max(safeAreaInsets.top, Self.topSafeInset) + CGFloat(placement.row) * pitch
        let x = scrolling ? bounds.width : floor((bounds.width - itemWidth) / 2)
        let textLayer = dequeueLayer()
        configure(layer: textLayer, attributedString: attributed, alignment: scrolling ? .left : .center)
        textLayer.isHidden = placement.waitMs > 0
        textLayer.frame = CGRect(x: x, y: y, width: itemWidth, height: itemHeight)
        activeNodes.append(ActiveDanmakuNode(
            id: comment.id, layer: textLayer, mode: comment.mode, laneIndex: placement.row, width: itemWidth,
            x: x, velocityPxPerSec: speed, startMs: scrolling ? now : start,
            contested: placement.waitMs > 0, visibleMs: now + placement.waitMs, endMs: end
        ))
        return true
    }

    // MARK: - Layer Pool & Styling

    private func dequeueLayer() -> CATextLayer {
        if let reused = recycledLayers.popLast() {
            reused.isHidden = false
            return reused
        }
        let textLayer = CATextLayer()
        textLayer.contentsScale = window?.screen.scale ?? UIScreen.main.scale
        textLayer.isWrapped = false
        textLayer.truncationMode = .none
        textLayer.shadowColor = UIColor.black.cgColor
        textLayer.shadowOpacity = 0.85
        textLayer.shadowRadius = 1.6
        textLayer.shadowOffset = CGSize(width: 0, height: 1.0)
        layer.addSublayer(textLayer)
        return textLayer
    }

    private func configure(
        layer textLayer: CATextLayer,
        attributedString: NSAttributedString,
        alignment: CATextLayerAlignmentMode
    ) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        textLayer.string = attributedString
        textLayer.alignmentMode = alignment
        textLayer.opacity = Float(settings.opacity)
        textLayer.contentsScale = window?.screen.scale ?? UIScreen.main.scale
        textLayer.isHidden = false
        CATransaction.commit()
    }

    private func recycleLayer(_ textLayer: CATextLayer) {
        textLayer.isHidden = true
        textLayer.string = nil
        if recycledLayers.count < Self.maxPoolSize {
            recycledLayers.append(textLayer)
        } else {
            textLayer.removeFromSuperlayer()
        }
    }

    private func recycleAllActiveNodes() {
        collisions.clear()
        previousScrollTime = nil
        lastRenderedMs = nil
        guard !activeNodes.isEmpty else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for node in activeNodes {
            recycleLayer(node.layer)
        }
        activeNodes.removeAll(keepingCapacity: true)
        CATransaction.commit()
    }

    private func makeAttributedText(for comment: DanmuComment, fontSize: CGFloat) -> NSAttributedString {
        let r = CGFloat((comment.colorRgb >> 16) & 0xFF) / 255.0
        let g = CGFloat((comment.colorRgb >> 8) & 0xFF) / 255.0
        let b = CGFloat(comment.colorRgb & 0xFF) / 255.0
        let fgColor = UIColor(red: r, green: g, blue: b, alpha: 1.0)
        let font = UIFont.systemFont(ofSize: fontSize, weight: settings.fontSize == 11.2 ? .regular : .semibold)
        let attrs: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: fgColor,
            .strokeColor: UIColor.black.withAlphaComponent(0.76),
            .strokeWidth: -2.6,
        ]
        return NSAttributedString(string: comment.text, attributes: attrs)
    }

    // MARK: - Clock & Binary Search Cursor

    private func currentInterpolatedTimeMs() -> Int64 {
        guard isPlaybackPlaying && !isExternallyPaused else {
            return playbackAnchorMs
        }
        let elapsedSec = max(0, CACurrentMediaTime() - playbackAnchorHostTime)
        // Clamp extrapolation so a stalled engine doesn't run danmaku ahead indefinitely.
        let clampedElapsedMs = Int64((min(elapsedSec, 1.5) * 1000.0).rounded())
        return playbackAnchorMs + clampedElapsedMs
    }

    private func seekCursor(toMs targetMs: Int64, minimum: Int64 = 0) {
        let effectiveTargetMs = Int64(
            DanmuSegmentCache.computeEffectiveMs(
                rawPositionMs: Int(targetMs),
                timeOffsetMs: settings.timeOffsetMs
            )
        )
        func lowerBound(_ track: [DanmuComment], _ threshold: Int64) -> Int {
            var low = 0
            var high = track.count
            while low < high {
                let mid = (low + high) >> 1
                if Int64(track[mid].timeMs) < max(minimum, threshold) { low = mid + 1 } else { high = mid }
            }
            return low
        }
        nextPinIndex = lowerBound(pins, effectiveTargetMs - DanmuLanePlanner.pinLifetimeMs
                                   + DanmuLanePlanner.minimumReadMs)
        nextCommentIndex = lowerBound(comments, effectiveTargetMs - 250)
    }
}
