// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CoreImage
import MarcoIOSCore
import UIKit
import Vision

/// One small matte per visible hero. All recognition runs locally and only
/// after a real tilt. A reused cell cannot install an old image's result.
private enum PosterMatte {
    static let queue: OperationQueue = {
        let queue = OperationQueue()
        queue.name = "com.pilipala.marcomovie.poster.subject"
        queue.qualityOfService = .utility
        queue.maxConcurrentOperationCount = 1
        return queue
    }()
    static let context = CIContext(options: [.cacheIntermediates: false])

    static func make(_ source: CGImage) -> CGImage? {
        let factor = min(1, 512.0 / CGFloat(max(source.width, source.height)))
        let input = CIImage(cgImage: source).transformed(by: CGAffineTransform(scaleX: factor, y: factor))
        guard let small = context.createCGImage(input, from: input.extent.integral) else { return nil }
        let handler = VNImageRequestHandler(cgImage: small, options: [:])
        let mask: CIImage
        if #available(iOS 15.0, *) {
            let request = VNGeneratePersonSegmentationRequest()
            request.qualityLevel = .balanced
            request.outputPixelFormat = kCVPixelFormatType_OneComponent8
            guard (try? handler.perform([request])) != nil,
                  let buffer = request.results?.first?.pixelBuffer else { return nil }
            // Extend beyond hair and shoulders so the original outline stays covered.
            let raw = CIImage(cvPixelBuffer: buffer)
            let radius = max(3, max(raw.extent.width, raw.extent.height) * 0.018)
            mask = raw.clampedToExtent()
                .applyingFilter("CIMorphologyMaximum", parameters: [kCIInputRadiusKey: radius])
                .applyingGaussianBlur(sigma: radius * 0.6).cropped(to: raw.extent)
        } else {
            // iOS 14 has no pixel-level segmentation. Feather detected human regions only.
            // Read the base request results. The typed human observation requires iOS 15.
            let request: VNRequest = VNDetectHumanRectanglesRequest()
            guard (try? handler.perform([request])) != nil,
                  let people = request.results as? [VNDetectedObjectObservation], !people.isEmpty else { return nil }
            let bounds = CGRect(x: 0, y: 0, width: small.width, height: small.height)
            var regions = CIImage(color: CIColor.black).cropped(to: bounds)
            for person in people.prefix(6) where person.confidence > 0.5 {
                let rect = VNImageRectForNormalizedRect(person.boundingBox, small.width, small.height)
                regions = CIImage(color: CIColor.white).cropped(to: rect).composited(over: regions)
            }
            mask = regions.clampedToExtent().applyingGaussianBlur(sigma: 16).cropped(to: bounds)
        }
        let alpha = mask.applyingFilter("CIMaskToAlpha")
        return context.createCGImage(alpha, from: mask.extent)
    }
}

@MainActor
final class SpatialPosterImageView: UIImageView {
    private var base = CATransform3DIdentity
    private var tilt: CGPoint = .zero
    private var pending: BlockOperation?
    private var attempted = false
    private var subject: CALayer?
    private var generation: UInt64 = 0

    override var image: UIImage? {
        didSet {
            guard image !== oldValue else { return }
            clearMatte()
            if tilt != .zero { prepareMatte() }
        }
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil {
            clearMatte()
            applyDepth(.zero)
        }
    }

    private func clearMatte() {
        generation &+= 1
        pending?.cancel()
        pending = nil
        attempted = false
        subject?.removeFromSuperlayer()
        subject = nil
    }

    private func prepareMatte() {
        guard !attempted, window != nil, let image, image.imageOrientation == .up,
              let source = image.cgImage, min(source.width, source.height) >= 200 else { return }
        attempted = true
        let ticket = generation
        let operation = BlockOperation()
        operation.addExecutionBlock { [weak operation, weak self] in
            guard operation?.isCancelled == false else { return }
            let matte = autoreleasepool { PosterMatte.make(source) }
            DispatchQueue.main.async { [weak self] in
                guard let self, self.generation == ticket else { return }
                self.pending = nil
                guard let matte, self.window != nil else { return }
                self.installSubject(source, matte: matte)
            }
        }
        pending = operation
        PosterMatte.queue.addOperation(operation)
    }

    private func installSubject(_ source: CGImage, matte: CGImage) {
        let plane = CALayer()
        plane.contents = source
        let mask = CALayer()
        mask.contents = matte
        plane.mask = mask
        subject = plane
        layer.addSublayer(plane)
        applyDepth(tilt)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if subject != nil || tilt != .zero { applyDepth(tilt) }
    }

    func applyDepth(_ offset: CGPoint, over scrollTransform: CATransform3D? = nil) {
        if let scrollTransform { base = scrollTransform }
        let enabled = offset != .zero && !UIAccessibility.isReduceMotionEnabled
            && !ProcessInfo.processInfo.isLowPowerModeEnabled
            && ProcessInfo.processInfo.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue
        tilt = enabled ? offset : .zero
        let motion = PosterDepthMotion(tilt: tilt, size: bounds.size, enabled: enabled)
        if enabled && !attempted { prepareMatte() }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        var next = CATransform3DScale(base, motion.scale, motion.scale, 1)
        next.m41 = base.m41 + motion.background.x
        next.m42 = base.m42 + motion.background.y
        layer.transform = next
        guard let subject, let mask = subject.mask else { return }
        subject.isHidden = !enabled
        guard enabled else { return }
        // Match the poster's upper-third crop on every rotation and late artwork replacement.
        if subject.bounds != bounds || subject.contentsRect != layer.contentsRect || subject.contentsGravity != layer.contentsGravity {
            subject.bounds = bounds
            subject.position = CGPoint(x: bounds.midX, y: bounds.midY)
            mask.frame = bounds
            for part in [subject, mask] {
                part.contentsGravity = layer.contentsGravity
                part.contentsRect = layer.contentsRect
            }
        }
        subject.setAffineTransform(CGAffineTransform(translationX: motion.subject.x, y: motion.subject.y))
    }
}
