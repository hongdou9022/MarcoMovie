// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Physical card deck layout presets.
/// `.tightDeck`, `.fannedStack`, and `.spacedGallery` form one continuous, monotonic
/// Apple-Wallet vertical cascade (zero Z-order reversals), while `.scattered` arranges
/// cards on a flat 2D tabletop around the upright focal card.
public enum MarcoDeckSpacingMode: Int, CaseIterable, Sendable {
    case tightDeck, fannedStack, scattered, spacedGallery

    public var displayTitle: String {
        switch self {
        case .tightDeck: return "紧凑"
        case .fannedStack: return "层叠"
        case .scattered: return "散开"
        case .spacedGallery: return "舒展"
        }
    }

    public var symbolName: String {
        switch self {
        case .tightDeck: return "tray.full"
        case .fannedStack: return "rectangle.stack"
        case .scattered: return "circle.grid.2x2"
        case .spacedGallery: return "rectangle.grid.1x2"
        }
    }

    public var presetProgress: Double {
        switch self {
        case .tightDeck: return 0.10
        case .fannedStack: return 0.46
        case .scattered: return 0.74
        case .spacedGallery: return 0.94
        }
    }

    public var isLinearStack: Bool {
        switch self {
        case .tightDeck, .fannedStack, .spacedGallery:
            return true
        case .scattered:
            return false
        }
    }

    public var nextCycledMode: MarcoDeckSpacingMode {
        Self.allCases[(rawValue + 1) % Self.allCases.count]
    }
}

/// Coordinates are relative to the viewport, independent of UIScrollView's content offset.
public struct MarcoPhysicalDeckCardPose: Equatable, Sendable {
    public let index: Int
    public var viewportCenterY: Double
    public var offsetX: Double = 0
    public var scale: Double = 1
    public var rotationXRadians: Double = 0
    public var rotationYRadians: Double = 0
    public var rotationZRadians: Double = 0
    public var alpha: Double = 1
    /// Portion of the face above the next card, in unscaled card heights.
    public var exposedHeightRatio: Double = 1
    public var shadowOpacity: Double = 0.07
    public var zPosition: Double = 0
    public var isFocal: Bool = false

    fileprivate func blended(to other: Self, fraction: Double, depthFraction: Double) -> Self {
        func mix(_ start: Double, _ end: Double) -> Double {
            start + (end - start) * fraction
        }
        var result = other
        result.viewportCenterY = mix(viewportCenterY, other.viewportCenterY)
        result.offsetX = mix(offsetX, other.offsetX)
        result.scale = mix(scale, other.scale)
        result.rotationXRadians = mix(rotationXRadians, other.rotationXRadians)
        result.rotationYRadians = 0
        result.rotationZRadians = mix(rotationZRadians, other.rotationZRadians)
        result.alpha = max(0, min(1, mix(alpha, other.alpha)))
        result.exposedHeightRatio = max(0, min(1, mix(exposedHeightRatio, other.exposedHeightRatio)))
        result.shadowOpacity = max(0, min(1, mix(shadowOpacity, other.shadowOpacity)))
        let z = MarcoPhysicalDeckPhysics.clamp(depthFraction, min: 0, max: 1)
        if abs(zPosition - other.zPosition) < 1e-6 {
            result.zPosition = other.zPosition
        } else if abs(z - 0.5) < 1e-9 {
            result.zPosition = Swift.max(zPosition, other.zPosition)
        } else {
            result.zPosition = z < 0.5 ? zPosition : other.zPosition
        }
        result.isFocal = fraction < 0.5 ? isFocal : other.isFocal
        return result
    }
}

public enum MarcoPhysicalDeckPhysics {
    public static let defaultSpacingProgress = MarcoDeckSpacingMode.fannedStack.presetProgress
    public static let aspectRatio = 1.76
    /// Z separation between adjacent card ranks in Core Animation layer space.
    /// Exceeds the maximum local 3D tilt excursion (~4pt) by >15x so sibling card
    /// planes can never intersect in Core Animation's 3D depth buffer ("穿模").
    public static let zLayerStep = 64.0

    public static func clamp(_ value: Double, min lo: Double, max hi: Double) -> Double {
        value.isFinite ? Swift.max(lo, Swift.min(hi, value)) : lo
    }

    fileprivate static func smoothstep(_ low: Double, _ high: Double, _ x: Double) -> Double {
        guard high > low else { return x >= high ? 1 : 0 }
        let t = clamp((x - low) / (high - low), min: 0, max: 1)
        return t * t * (3 - 2 * t)
    }

    public static func mode(for spacingProgress: Double) -> MarcoDeckSpacingMode {
        let p = clamp(spacingProgress, min: 0, max: 1)
        if p <= 0.28 { return .tightDeck }
        if p <= 0.62 { return .fannedStack }
        if p <= 0.83 { return .scattered }
        return .spacedGallery
    }

    /// Maps a pinch gesture onto the continuous linear stack density (`紧凑 <-> 层叠 <-> 舒展`).
    public static func continuousLinearPinchProgress(from startLinearProgress: Double, scale: Double) -> Double {
        guard scale.isFinite, scale > 0 else {
            return clamp(startLinearProgress, min: 0.04, max: 0.98)
        }
        // Scaling the shifted value preserves fine control near the compact
        // end and lets an inverse pinch retrace the same path until clamped.
        let live = (1 + startLinearProgress) * pow(scale, 0.64) - 1
        return clamp(live, min: 0.04, max: 0.98)
    }

    /// A label for a continuous spacing value. The tabletop is a separate
    /// presentation, never an intermediate step when fingers spread apart.
    public static func linearMode(for progress: Double) -> MarcoDeckSpacingMode {
        if progress <= 0.28 { return .tightDeck }
        return progress < 0.70 ? .fannedStack : .spacedGallery
    }

    public static func resolvedPinchTargetMode(
        from startMode: MarcoDeckSpacingMode, liveLinearProgress: Double,
        scale: Double, committed: Bool = false
    ) -> MarcoDeckSpacingMode {
        guard scale.isFinite, scale > 0 else { return startMode }
        if startMode.isLinearStack { return linearMode(for: liveLinearProgress) }
        guard pinchFraction(scale: scale) >= (committed ? 0.36 : 0.48) else { return .scattered }
        return pinchTarget(from: .scattered, expanding: scale > 1)
    }

    /// Legacy single-step helper kept for direct directional queries.
    public static func pinchTarget(from mode: MarcoDeckSpacingMode, expanding: Bool) -> MarcoDeckSpacingMode {
        switch mode {
        case .tightDeck: return expanding ? .fannedStack : .tightDeck
        case .spacedGallery: return expanding ? .spacedGallery : .fannedStack
        case .fannedStack, .scattered:
            return expanding ? .spacedGallery : .tightDeck
        }
    }

    public static func pinchFraction(scale: Double) -> Double {
        guard scale.isFinite, scale > 0 else { return 0 }
        return min(1, abs(log2(scale)) / log2(1.5))
    }

    /// Direct pose interpolation with zero artificial 3D X/Y wobble so cards never clip mid-pinch.
    public static func interpolate(
        from start: MarcoPhysicalDeckCardPose, to end: MarcoPhysicalDeckCardPose,
        fraction: Double, cardHeight: Double
    ) -> MarcoPhysicalDeckCardPose {
        _ = cardHeight
        let t = clamp(fraction, min: 0, max: 1)
        guard t > 0 else { return start }
        guard t < 1 else { return end }
        return start.blended(to: end, fraction: t, depthFraction: t)
    }

    /// Maps general `spacingProgress` (including `.scattered` at `0.74`) into a blend
    /// between the unified linear stack density and the 2D `.scattered` tabletop layout.
    private struct LayoutRegime {
        let linearProgress: Double
        let scatterWeight: Double

        init(_ progress: Double) {
            let p = clamp(progress, min: 0, max: 1)
            if p <= 0.56 {
                linearProgress = p
                scatterWeight = 0
            } else if p < 0.74 {
                let t = smoothstep(0.56, 0.74, p)
                linearProgress = 0.46 + (0.68 - 0.46) * t
                scatterWeight = t
            } else if p < 0.90 {
                let t = smoothstep(0.74, 0.90, p)
                linearProgress = 0.68 + (0.90 - 0.68) * t
                scatterWeight = 1 - t
            } else {
                linearProgress = p
                scatterWeight = 0
            }
        }

        var listWeight: Double {
            1 - scatterWeight
        }
    }

    /// Monotonic vertical pitch between adjacent cards across the linear stack continuum (`0...1`).
    public static func visualPitch(for spacingProgress: Double, cardHeight: Double) -> Double {
        let h = max(120, cardHeight.isFinite ? cardHeight : 196)
        let p = clamp(spacingProgress, min: 0, max: 1)
        if p < 0.46 {
            // 0.0 -> 0.105*h (~21pt), 0.10 (.tightDeck) -> 0.176*h (~33pt iPhone / ~49.9pt iPad), 0.46 (.fannedStack) -> 0.43*h
            return h * (0.105 + 0.325 * (p / 0.46))
        }
        if p < 0.94 {
            // 0.46 -> 0.43*h, 0.94 (.spacedGallery) -> 1.08*h (cardHeight + 16pt full separation)
            return h * (0.43 + 0.65 * ((p - 0.46) / 0.48))
        }
        return h * (1.08 + 0.18 * (p - 0.94))
    }

    public static func linearScrollStride(for linearProgress: Double, cardHeight: Double) -> Double {
        visualPitch(for: linearProgress, cardHeight: cardHeight)
    }

    public static func scrollStride(for spacingProgress: Double, cardHeight: Double) -> Double {
        let h = max(120, cardHeight.isFinite ? cardHeight : 196)
        let regime = LayoutRegime(spacingProgress)
        let linearStride = visualPitch(for: regime.linearProgress, cardHeight: h)
        let scatterStride = h * 0.72
        return linearStride + (scatterStride - linearStride) * regime.scatterWeight
    }

    public static func linearContentHeight(
        cardCount: Int, linearProgress: Double, cardHeight: Double, viewportHeight: Double,
        topInset: Double, bottomInset: Double
    ) -> Double {
        let vh = max(1, viewportHeight)
        guard cardCount > 1 else { return vh }
        let stride = linearScrollStride(for: linearProgress, cardHeight: cardHeight)
        let travel = Double(cardCount - 1) * stride
        let rawSpare = max(0, vh - topInset - bottomInset - cardHeight - 12)
        let spare = min(rawSpare, 11.5 * stride)
        return vh + travel - min(spare, travel)
    }

    public static func contentHeight(
        cardCount: Int, spacingProgress: Double, cardHeight: Double, viewportHeight: Double,
        topInset: Double, bottomInset: Double
    ) -> Double {
        let vh = max(1, viewportHeight)
        guard cardCount > 1 else { return vh }
        let regime = LayoutRegime(spacingProgress)
        let stride = scrollStride(for: spacingProgress, cardHeight: cardHeight)
        let travel = Double(cardCount - 1) * stride
        let rawSpare = max(0, vh - topInset - bottomInset - cardHeight - 12)
        let spare = min(rawSpare, 11.5 * visualPitch(for: regime.linearProgress, cardHeight: cardHeight))
        return vh + travel - min(spare, travel) * regime.listWeight
    }

    public static func adjustedScrollOffsetForLinearPinch(
        oldLinearProgress: Double, newLinearProgress: Double, oldOffset: Double, cardCount: Int,
        cardHeight: Double, viewportHeight: Double, topInset: Double, bottomInset: Double,
        anchorViewportY: Double
    ) -> Double {
        guard cardCount > 1 else { return 0 }
        let oldStride = linearScrollStride(for: oldLinearProgress, cardHeight: cardHeight)
        let newStride = linearScrollStride(for: newLinearProgress, cardHeight: cardHeight)
        // Anchor to the exposed top edges. In a tight stack the geometric
        // center of a card can be several rows below the user's fingers.
        let anchor = max(0, min(viewportHeight - bottomInset, anchorViewportY) - topInset)
        let index = (oldOffset + anchor) / max(1, oldStride)
        let newOffset = index * newStride - anchor
        let height = linearContentHeight(
            cardCount: cardCount, linearProgress: newLinearProgress, cardHeight: cardHeight,
            viewportHeight: viewportHeight, topInset: topInset, bottomInset: bottomInset
        )
        return clamp(newOffset, min: 0, max: max(0, height - viewportHeight))
    }

    public static func adjustedScrollOffsetForPinch(
        oldProgress: Double, newProgress: Double, oldOffset: Double, cardCount: Int,
        cardHeight: Double, viewportHeight: Double, topInset: Double, bottomInset: Double,
        anchorViewportY: Double
    ) -> Double {
        guard cardCount > 1 else { return 0 }
        let oldRegime = LayoutRegime(oldProgress)
        let newRegime = LayoutRegime(newProgress)
        let oldStride = scrollStride(for: oldProgress, cardHeight: cardHeight)
        let newStride = scrollStride(for: newProgress, cardHeight: cardHeight)
        let anchor = max(0, min(viewportHeight - bottomInset, anchorViewportY) - topInset - cardHeight * 0.5)
        let index = (oldOffset + anchor * oldRegime.listWeight) / max(1, oldStride)
        let newOffset = index * newStride - anchor * newRegime.listWeight
        let height = contentHeight(
            cardCount: cardCount, spacingProgress: newProgress, cardHeight: cardHeight,
            viewportHeight: viewportHeight, topInset: topInset, bottomInset: bottomInset
        )
        return clamp(newOffset, min: 0, max: max(0, height - viewportHeight))
    }

    // Stable 2D tabletop slots for `.scattered`. Values are normalized to card width and stage height.
    private static let slots: [(x: Double, y: Double, angle: Double)] = [
        (-0.36, 0.80, 0.30), (0.08, 0.19, -0.14), (0.40, 0.45, 0.06),
        (-0.17, 0.61, -0.34), (0.37, 0.79, -0.24), (-0.39, 0.24, -0.30),
        (0.34, 0.21, 0.20), (-0.08, 0.17, -0.06), (-0.38, 0.44, 0.24),
        (0.14, 0.84, -0.18), (-0.08, 0.72, 0.12), (-0.28, 0.32, -0.14),
        (0.38, 0.65, -0.24), (-0.39, 0.62, -0.28), (0.13, 0.64, 0.13),
        (0.24, 0.33, 0.30)
    ]

    /// Pure linear stack layout (`紧凑 <-> 层叠 <-> 舒展`) used for direct 1:1 continuous pinch scrubbing
    /// without passing through `.scattered`.
    public static func layoutLinearStackCards(
        cardCount: Int, linearProgress: Double, scrollOffset: Double, cardHeight: Double,
        viewportHeight: Double, topInset: Double, bottomInset: Double, stretch: Double = 0,
        visibleOnly: Bool = false
    ) -> [MarcoPhysicalDeckCardPose] {
        computeCards(
            cardCount: cardCount,
            linearProgress: clamp(linearProgress, min: 0, max: 1),
            scatterWeight: 0,
            stride: linearScrollStride(for: linearProgress, cardHeight: cardHeight),
            scrollOffset: scrollOffset,
            cardHeight: cardHeight,
            viewportHeight: viewportHeight,
            topInset: topInset,
            bottomInset: bottomInset,
            stretch: stretch,
            visibleOnly: visibleOnly
        )
    }

    public static func layoutCards(
        cardCount: Int, spacingProgress: Double, scrollOffset: Double, cardHeight: Double,
        viewportHeight: Double, topInset: Double, bottomInset: Double, stretch: Double = 0,
        visibleOnly: Bool = false
    ) -> [MarcoPhysicalDeckCardPose] {
        let progress = clamp(spacingProgress, min: 0, max: 1)
        let regime = LayoutRegime(progress)
        return computeCards(
            cardCount: cardCount,
            linearProgress: regime.linearProgress,
            scatterWeight: regime.scatterWeight,
            stride: scrollStride(for: progress, cardHeight: cardHeight),
            scrollOffset: scrollOffset,
            cardHeight: cardHeight,
            viewportHeight: viewportHeight,
            topInset: topInset,
            bottomInset: bottomInset,
            stretch: stretch,
            visibleOnly: visibleOnly
        )
    }

    private static func computeCards(
        cardCount: Int,
        linearProgress: Double,
        scatterWeight: Double,
        stride: Double,
        scrollOffset: Double,
        cardHeight: Double,
        viewportHeight: Double,
        topInset: Double,
        bottomInset: Double,
        stretch: Double,
        visibleOnly: Bool
    ) -> [MarcoPhysicalDeckCardPose] {
        guard cardCount > 0 else { return [] }
        let h = max(120, cardHeight.isFinite ? cardHeight : 196)
        let w = h * aspectRatio
        let top = max(0, topInset)
        let stageHeight = max(h, viewportHeight - top - max(0, bottomInset))
        let center = top + h * 0.5 + (stageHeight - h) * 0.36
        let safeStride = max(1, stride)
        let index = clamp(scrollOffset / safeStride, min: -1.5, max: Double(cardCount) + 0.5)
        let clipped = clamp(index, min: 0, max: Double(cardCount - 1))
        let focal = clipped >= Double(cardCount - 1) ? cardCount - 1 : Int(clipped.rounded())
        let pull = (clipped - index) * safeStride * 0.45
        let extensionFactor = clamp(stretch, min: 0, max: 1)
        let pitch = visualPitch(for: linearProgress, cardHeight: h)
        let span = Double(slots.count - 1)
        let firstSlot = clamp(clipped - span / 2, min: 0, max: max(0, Double(cardCount - slots.count)))

        func bounded(_ value: Double) -> Int {
            if value >= Double(cardCount - 1) { return cardCount - 1 }
            return value > 0 ? Int(value) : 0
        }

        func linearVisibleRange() -> ClosedRange<Int> {
            let rows = max(0, (viewportHeight - top + h * 0.5) / max(12, pitch))
            // Cap visible window in ultra-dense tight decks so 1,000,000-card decks mount < 24 cards
            let maxBelow = min(rows, 15)
            return bounded(index - 4)...max(focal, bounded(ceil(index + maxBelow)))
        }

        func scatterVisibleRange() -> ClosedRange<Int> {
            bounded(firstSlot)...bounded(ceil(firstSlot + span))
        }

        func linearPose(_ i: Int) -> MarcoPhysicalDeckCardPose {
            let row = Double(i) - index
            let tucked = min(4, max(0, -row))
            let spread = 0.15 - 0.08 * smoothstep(0.46, 0.94, linearProgress)
            let tuckStep = min(pitch * 0.42, h * 0.042)
            func centerY(_ position: Double) -> Double {
                let gap = min(6, max(0, position)) * h * extensionFactor * spread
                return top + h * 0.5 + max(0, position) * pitch + gap - min(4, max(0, -position)) * tuckStep
            }

            var card = MarcoPhysicalDeckCardPose(index: i, viewportCenterY: centerY(row))
            if i < cardCount - 1 {
                let available = centerY(row + 1) - card.viewportCenterY
                card.exposedHeightRatio = clamp(available / h, min: 0, max: 1)
            }
            card.isFocal = i == focal
            card.scale = 1 - tucked * 0.028
            // Subtle elastic tilt during fast scroll only; strictly bounded so Z excursion < 4pt << zLayerStep (64pt).
            card.rotationXRadians = -extensionFactor * 0.038 * min(1, abs(row))
            card.rotationYRadians = 0
            card.rotationZRadians = 0
            let belowStage = card.viewportCenterY > viewportHeight + h
            let pastWindow = row > 14.5
            if belowStage || pastWindow {
                card.alpha = 0
            } else if row > 12.5 {
                card.alpha = (1 - smoothstep(12.5, 14.5, row)) * (1 - smoothstep(2.8, 4, -row))
            } else {
                card.alpha = 1 - smoothstep(2.8, 4, -row)
            }
            // Monotonic Apple-Wallet ascending depth: card `i` always sits cleanly in front of `i - 1`.
            card.zPosition = Double(i) * zLayerStep
            card.shadowOpacity = 0.06 + 0.03 * (1 - smoothstep(0.46, 0.94, linearProgress))
            return card
        }

        func scatterPose(_ i: Int) -> MarcoPhysicalDeckCardPose {
            let d = Double(i) - clipped
            let distance = abs(d)
            let slot = slots[i % slots.count]
            let away = smoothstep(0, 1, distance)
            let relativeY = top + slot.y * stageHeight - center

            var card = MarcoPhysicalDeckCardPose(index: i, viewportCenterY: center + pull + relativeY * away)
            card.isFocal = i == focal
            card.offsetX = slot.x * w * away
            card.scale = 1 - 0.41 * away
            card.rotationXRadians = 0
            card.rotationYRadians = 0
            card.rotationZRadians = slot.angle * away
            // Background cards preserve `i * zLayerStep` while the focal card occupies a disjoint upper band
            // `(cardCount + 2 + i) * zLayerStep`, guaranteeing `|z_i - z_j| >= 64pt` for all `i != j` on every frame.
            card.zPosition = Double(i == focal ? (cardCount + 2 + i) : i) * zLayerStep
            let overflow = max(firstSlot - Double(i), Double(i) - firstSlot - span)
            card.alpha = 1 - smoothstep(0, 1, overflow)
            card.shadowOpacity = 0.07 + 0.05 * (1 - away)
            return card
        }

        var indices = 0...(cardCount - 1)
        if visibleOnly {
            if scatterWeight <= 0 {
                indices = linearVisibleRange()
            } else if scatterWeight >= 1 {
                indices = scatterVisibleRange()
            } else {
                let a = linearVisibleRange()
                let b = scatterVisibleRange()
                indices = min(a.lowerBound, b.lowerBound)...max(a.upperBound, b.upperBound)
            }
        }

        return indices.map { i in
            if scatterWeight <= 0 { return linearPose(i) }
            if scatterWeight >= 1 { return scatterPose(i) }
            return interpolate(from: linearPose(i), to: scatterPose(i), fraction: scatterWeight, cardHeight: h)
        }
    }

    /// Silky near-critically-damped Apple spring sampled at display refresh rate.
    /// Eliminates artificial sinusoidal X/Z flapping so layout transitions glide smoothly without 3D clipping.
    public static func transition(
        from start: MarcoPhysicalDeckCardPose, to end: MarcoPhysicalDeckCardPose,
        elapsed: Double, delay: Double, scattering: Bool, cardHeight: Double
    ) -> MarcoPhysicalDeckCardPose {
        _ = scattering
        _ = cardHeight
        guard start != end else { return end }
        let time = elapsed - delay
        guard time > 0 else { return start }
        let duration = 0.54
        guard time < duration else { return end }

        // Near-critically-damped spring (zeta = 0.94, omega_n = 14.5): immediate response,
        // silky deceleration, <0.4% micro-settle, zero oscillation wobble or Z-bounce.
        let omega = 14.5
        let zeta = 0.94
        let omegaD = omega * sqrt(1 - zeta * zeta)
        let decay = exp(-zeta * omega * time)
        let rawAmount = 1 - decay * (cos(omegaD * time) + (zeta * omega / omegaD) * sin(omegaD * time))
        let tail = smoothstep(duration - 0.10, duration, time)
        let amount = rawAmount + (1 - rawAmount) * tail
        let depth = clamp(amount, min: 0, max: 1)
        return start.blended(to: end, fraction: amount, depthFraction: depth)
    }
}
