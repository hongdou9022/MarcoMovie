// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Universal Sample-Buffer Picture-in-Picture Engine for libmpv Kernels
// Enables native system PiP across both libmpv Metal Hardware (Tier 3) and libmpv Multi-Core
// Software (Tier 4) kernels with zero background OpenGL ES / Metal GPU calls (zero 0xdeadfa11 risk)
// and pure-CPU CoreGraphics/CoreText subtitle + Real-Time AI Bilingual Subtitle burn-in.

import AVFoundation
import AVKit
import Accelerate
import CoreGraphics
import CoreMedia
import CoreText
import CoreVideo
import Foundation
import MarcoIOSCore
import QuartzCore
import UIKit

// MARK: - Playback Snapshot & Delegate

public struct MarcoMpvPiPPlaybackSnapshot: Equatable, Sendable {
    public var isPlaying: Bool
    public var isBuffering: Bool
    public var isLive: Bool
    public var positionMs: Int64
    public var durationMs: Int64
    public var rate: Float
    public var videoSize: CGSize

    public init(
        isPlaying: Bool = false,
        isBuffering: Bool = false,
        isLive: Bool = false,
        positionMs: Int64 = 0,
        durationMs: Int64 = 0,
        rate: Float = 1.0,
        videoSize: CGSize = .zero
    ) {
        self.isPlaying = isPlaying
        self.isBuffering = isBuffering
        self.isLive = isLive
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.rate = rate
        self.videoSize = videoSize
    }
}

public protocol MarcoMpvPiPCoordinatorDelegate: AnyObject {
    func mpvPiPCoordinator(
        _ coordinator: MarcoMpvPiPCoordinator,
        onStateChanged isActive: Bool,
        isPossible: Bool,
        phase: String,
        error: String?
    )
    func mpvPiPCoordinator(_ coordinator: MarcoMpvPiPCoordinator, didRequestSetPlaying playing: Bool)
    func mpvPiPCoordinator(
        _ coordinator: MarcoMpvPiPCoordinator,
        didRequestSkipBySeconds deltaSeconds: Double,
        completion: @escaping () -> Void
    )
    func mpvPiPCoordinatorDidRequestRestoreUserInterface(
        _ coordinator: MarcoMpvPiPCoordinator,
        completion: @escaping (Bool) -> Void
    )
}

// MARK: - AVSampleBufferDisplayLayer Host View (iOS 14.0+ Safe)

/// Window-mounted backing view hosting `AVSampleBufferDisplayLayer` behind `MarcoMpvMetalView`
/// so AVKit maintains `isPictureInPicturePossible == true` and animates PiP entry/exit cleanly.
public final class MarcoSampleBufferDisplayView: UIView {
    public override class var layerClass: AnyClass {
        AVSampleBufferDisplayLayer.self
    }

    public var sampleBufferLayer: AVSampleBufferDisplayLayer {
        layer as! AVSampleBufferDisplayLayer
    }

    private var installedTimebase: CMTimebase?

    public override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
        isUserInteractionEnabled = false
        // Keep tiny non-zero alpha inline so CoreAnimation/AVKit treats the layer as actively
        // visible in the window hierarchy without interfering with CAMetalLayer above it.
        alpha = 0.015
        sampleBufferLayer.videoGravity = .resizeAspect
        configureTimebaseIfNeeded()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    public func setAspectMode(_ mode: MarcoVideoAspectMode) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        sampleBufferLayer.videoGravity = mode.avVideoGravity
        CATransaction.commit()
    }

    @discardableResult
    public func configureTimebaseIfNeeded() -> CMTimebase? {
        if let existing = installedTimebase {
            return existing
        }
        var tb: CMTimebase?
        let status: OSStatus
        if #available(iOS 15.0, *) {
            status = CMTimebaseCreateWithSourceClock(
                allocator: kCFAllocatorDefault,
                sourceClock: CMClockGetHostTimeClock(),
                timebaseOut: &tb
            )
        } else {
            status = CMTimebaseCreateWithMasterClock(
                allocator: kCFAllocatorDefault,
                masterClock: CMClockGetHostTimeClock(),
                timebaseOut: &tb
            )
        }
        if status == noErr, let created = tb {
            CMTimebaseSetTime(created, time: .zero)
            CMTimebaseSetRate(created, rate: 1.0)
            sampleBufferLayer.controlTimebase = created
            installedTimebase = created
            return created
        }
        return nil
    }

    public func syncTimebase(positionMs: Int64, rate: Float, isPlaying: Bool, isLive: Bool) {
        guard let tb = configureTimebaseIfNeeded() else { return }
        if isLive {
            CMTimebaseSetRate(tb, rate: isPlaying ? 1.0 : 0.0)
            return
        }
        let safeMs = max(0, positionMs)
        let target = CMTime(value: safeMs, timescale: 1000)
        let current = CMTimebaseGetTime(tb)
        let driftSec = abs(CMTimeGetSeconds(current) - CMTimeGetSeconds(target))
        if !current.isValid || driftSec >= 0.35 || !isPlaying {
            CMTimebaseSetTime(tb, time: target)
        }
        let targetRate = isPlaying ? Double(max(0.25, min(rate, 4.0))) : 0.0
        if abs(CMTimebaseGetRate(tb) - targetRate) > 0.01 {
            CMTimebaseSetRate(tb, rate: targetRate)
        }
    }

    public func flushAndRemoveImage() {
        sampleBufferLayer.flushAndRemoveImage()
    }
}

// MARK: - Public iOS 14.0+ Compatible Coordinator Wrapper

/// iOS 14.0+ safe wrapper managing `AVSampleBufferDisplayLayer`-backed Picture-in-Picture
/// on iOS 15.0+ for `libmpv` Hardware and Software kernels.
public final class MarcoMpvPiPCoordinator {
    public weak var delegate: MarcoMpvPiPCoordinatorDelegate?
    public var onSessionStateTransition: ((_ isActive: Bool, _ phase: String) -> Void)?
    public let displayView: MarcoSampleBufferDisplayView
    private let sampleBufferLayerRef: AVSampleBufferDisplayLayer

    private let stateLock = NSLock()
    private var snapshot = MarcoMpvPiPPlaybackSnapshot()
    private var activeSubtitleOverlayText: String = ""
    private var autoPipEnabled: Bool = true
    private var isActiveEngineMpv: Bool = false
    private var isPipActiveCached: Bool = false
    private var isPipStartingCached: Bool = false
    private var lastInlineSeedMediaTime: CFTimeInterval = 0
    private var lastSeededVideoSize: CGSize = .zero

    private let compositorQueue = DispatchQueue(
        label: "com.pilipala.marcomovie.ios.mpv.pip.compositor",
        qos: .userInitiated
    )
    private var isCompositingFrame = false
    private var outputPool: CVPixelBufferPool?
    private var poolWidth: Int = 0
    private var poolHeight: Int = 0
    private var halfFloatConvertScratch: [UInt8] = []

    private var driverBox: AnyObject?

    public static var isSupportedOnCurrentOS: Bool {
        if #available(iOS 15.0, *) {
            return AVPictureInPictureController.isPictureInPictureSupported()
        }
        return false
    }

    public var isPipSupported: Bool {
        Self.isSupportedOnCurrentOS
    }

    public var isPipPossible: Bool {
        if Thread.isMainThread, #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver {
            return driver.isPipPossible
        }
        return false
    }

    public var isPipActive: Bool {
        if Thread.isMainThread, #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver {
            return driver.isPipActive
        }
        stateLock.lock()
        let active = isPipActiveCached
        stateLock.unlock()
        return active
    }

    public var isPipActiveOrStarting: Bool {
        if Thread.isMainThread, #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver {
            return driver.isPipActiveOrStarting
        }
        stateLock.lock()
        let live = isPipActiveCached || isPipStartingCached
        stateLock.unlock()
        return live
    }

    public var canAutoStartInlinePiP: Bool {
        stateLock.lock()
        let ok = autoPipEnabled && isActiveEngineMpv && snapshot.isPlaying
        stateLock.unlock()
        return ok && Self.isSupportedOnCurrentOS
    }

    public init(displayView: MarcoSampleBufferDisplayView = MarcoSampleBufferDisplayView()) {
        self.displayView = displayView
        self.sampleBufferLayerRef = displayView.sampleBufferLayer
        if #available(iOS 15.0, *), AVPictureInPictureController.isPictureInPictureSupported() {
            let driver = MarcoSampleBufferPiPDriver(displayView: displayView)
            self.driverBox = driver
            driver.owner = self
        }
    }

    public func setActiveEngineMode(_ mode: IosPlaybackEngineMode) {
        let isMpv = (mode == .mpv)
        stateLock.lock()
        let changed = (isActiveEngineMpv != isMpv)
        isActiveEngineMpv = isMpv
        if !isMpv {
            isPipActiveCached = false
            isPipStartingCached = false
        }
        let autoEnabled = autoPipEnabled
        stateLock.unlock()

        if #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver {
            if isMpv {
                driver.attachIfNeeded(autoPipEnabled: autoEnabled)
                displayView.isHidden = false
            } else {
                if driver.isPipActiveOrStarting {
                    driver.stopPictureInPicture()
                }
                driver.setAutoStartEnabled(false)
                displayView.flushAndRemoveImage()
                displayView.isHidden = true
            }
            if changed {
                driver.invalidatePlaybackState()
            }
        } else {
            displayView.isHidden = !isMpv
        }
    }

    public func setAutoPictureInPictureEnabled(_ enabled: Bool) {
        stateLock.lock()
        autoPipEnabled = enabled
        let isMpv = isActiveEngineMpv
        stateLock.unlock()

        if #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver {
            driver.setAutoStartEnabled(enabled && isMpv)
        }
    }

    public func setAspectMode(_ mode: MarcoVideoAspectMode) {
        displayView.setAspectMode(mode)
    }

    public func setSubtitleOverlayText(_ text: String?) {
        let cleaned = (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        stateLock.lock()
        activeSubtitleOverlayText = cleaned
        stateLock.unlock()
    }

    public func updatePlaybackSnapshot(
        isPlaying: Bool,
        isBuffering: Bool,
        isLive: Bool,
        positionMs: Int64,
        durationMs: Int64,
        rate: Float,
        videoSize: CGSize
    ) {
        var shouldInvalidate = false
        stateLock.lock()
        let prev = snapshot
        let next = MarcoMpvPiPPlaybackSnapshot(
            isPlaying: isPlaying,
            isBuffering: isBuffering,
            isLive: isLive,
            positionMs: max(0, positionMs),
            durationMs: max(0, durationMs),
            rate: max(0.25, min(rate, 4.0)),
            videoSize: videoSize
        )
        snapshot = next
        if prev.isPlaying != next.isPlaying
            || prev.isLive != next.isLive
            || abs(prev.rate - next.rate) > 0.01
            || abs(prev.durationMs - next.durationMs) >= 500
            || abs(prev.positionMs - next.positionMs) >= 1500
        {
            shouldInvalidate = true
        }
        let isMpv = isActiveEngineMpv
        stateLock.unlock()

        guard isMpv else { return }
        if Thread.isMainThread {
            displayView.syncTimebase(
                positionMs: next.positionMs,
                rate: next.rate,
                isPlaying: next.isPlaying,
                isLive: next.isLive
            )
            if shouldInvalidate, #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver {
                driver.invalidatePlaybackState()
            }
        } else {
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.displayView.syncTimebase(
                    positionMs: next.positionMs,
                    rate: next.rate,
                    isPlaying: next.isPlaying,
                    isLive: next.isLive
                )
                if shouldInvalidate, #available(iOS 15.0, *), let driver = self.driverBox as? MarcoSampleBufferPiPDriver {
                    driver.invalidatePlaybackState()
                }
            }
        }
    }

    public func currentSnapshot() -> MarcoMpvPiPPlaybackSnapshot {
        stateLock.lock()
        let copy = snapshot
        stateLock.unlock()
        return copy
    }

    @discardableResult
    public func startPictureInPicture() -> Bool {
        guard #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver else {
            return false
        }
        stateLock.lock()
        let autoEnabled = autoPipEnabled
        isActiveEngineMpv = true
        isPipStartingCached = true
        stateLock.unlock()
        driver.attachIfNeeded(autoPipEnabled: autoEnabled)
        let started = driver.startPictureInPicture()
        if !started {
            stateLock.lock()
            isPipStartingCached = driver.isPipActiveOrStarting
            stateLock.unlock()
        }
        return started
    }

    public func stopPictureInPicture() {
        stateLock.lock()
        isPipStartingCached = false
        isPipActiveCached = false
        stateLock.unlock()
        guard #available(iOS 15.0, *), let driver = driverBox as? MarcoSampleBufferPiPDriver else {
            return
        }
        driver.stopPictureInPicture()
    }

    @discardableResult
    public func togglePictureInPicture() -> Bool {
        if isPipActive {
            stopPictureInPicture()
            return true
        }
        return startPictureInPicture()
    }

    public func resetForStop() {
        stateLock.lock()
        snapshot = MarcoMpvPiPPlaybackSnapshot()
        activeSubtitleOverlayText = ""
        isPipActiveCached = false
        isPipStartingCached = false
        lastInlineSeedMediaTime = 0
        lastSeededVideoSize = .zero
        stateLock.unlock()
        compositorQueue.async { [weak self] in
            guard let self = self else { return }
            self.outputPool = nil
            self.poolWidth = 0
            self.poolHeight = 0
            self.halfFloatConvertScratch.removeAll(keepingCapacity: false)
        }
        if Thread.isMainThread {
            displayView.flushAndRemoveImage()
        } else {
            DispatchQueue.main.async { [weak self] in
                self?.displayView.flushAndRemoveImage()
            }
        }
    }

    // MARK: - Frame Enqueue & Pure-CPU PiP Subtitle Compositor

    /// Feeds a `CVPixelBuffer` produced by `MMMpvNativeBridge` into `AVSampleBufferDisplayLayer`.
    /// - Always copies/composes into a dedicated `CVPixelBufferPool`-allocated buffer on `compositorQueue`
    ///   while holding `onReleaseSource` lease so `MMMpvNativeBridge`'s ring buffers are never mutated
    ///   mid-read or mid-display by `mediaserverd`.
    /// - Uses 100% thread-safe CoreGraphics + CoreText + Accelerate `vImage` (zero UIKit / zero GPU in background).
    public func ingestMpvPixelBuffer(
        _ pixelBuffer: CVPixelBuffer,
        isSoftwarePiPFrame: Bool,
        isDolbyVisionProfile5: Bool,
        onReleaseSource: (@Sendable () -> Void)? = nil
    ) {
        _ = isDolbyVisionProfile5
        guard Self.isSupportedOnCurrentOS else {
            onReleaseSource?()
            return
        }

        let now = CACurrentMediaTime()
        let srcW = CVPixelBufferGetWidth(pixelBuffer)
        let srcH = CVPixelBufferGetHeight(pixelBuffer)
        guard srcW >= 32, srcH >= 32 else {
            onReleaseSource?()
            return
        }

        stateLock.lock()
        let isMpv = isActiveEngineMpv
        let pipLive = isPipActiveCached || isPipStartingCached || isSoftwarePiPFrame
        let subText = pipLive ? activeSubtitleOverlayText : ""
        let sizeChanged = abs(CGFloat(srcW) - lastSeededVideoSize.width) >= 2.0
            || abs(CGFloat(srcH) - lastSeededVideoSize.height) >= 2.0
        if !isMpv {
            stateLock.unlock()
            onReleaseSource?()
            return
        }
        if !pipLive {
            if !sizeChanged && (now - lastInlineSeedMediaTime) < 1.5 {
                stateLock.unlock()
                onReleaseSource?()
                return
            }
            lastInlineSeedMediaTime = now
            lastSeededVideoSize = CGSize(width: srcW, height: srcH)
        }
        if isCompositingFrame {
            stateLock.unlock()
            onReleaseSource?()
            return
        }
        isCompositingFrame = true
        stateLock.unlock()

        compositorQueue.async { [weak self] in
            guard let self = self else {
                onReleaseSource?()
                return
            }
            var releasedSource = false
            defer {
                if !releasedSource {
                    onReleaseSource?()
                }
                self.stateLock.lock()
                self.isCompositingFrame = false
                self.stateLock.unlock()
            }
            let prepared = self.composeCompact32BgraPiPBuffer(
                from: pixelBuffer,
                subtitleText: subText
            )
            // Release source ring-slot lease immediately once CPU copy/downscale completes.
            releasedSource = true
            onReleaseSource?()

            if let readyBuffer = prepared {
                self.enqueueReadyPixelBuffer(readyBuffer)
            }
        }
    }

    private func enqueueReadyPixelBuffer(_ pixelBuffer: CVPixelBuffer) {
        var formatDesc: CMVideoFormatDescription?
        let fmtStatus = CMVideoFormatDescriptionCreateForImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescriptionOut: &formatDesc
        )
        guard fmtStatus == noErr, let validFormat = formatDesc else { return }

        let pts = CMClockGetTime(CMClockGetHostTimeClock())
        var timing = CMSampleTimingInfo(
            duration: .invalid,
            presentationTimeStamp: pts,
            decodeTimeStamp: .invalid
        )
        var sampleBuffer: CMSampleBuffer?
        let sbStatus = CMSampleBufferCreateReadyWithImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescription: validFormat,
            sampleTiming: &timing,
            sampleBufferOut: &sampleBuffer
        )
        guard sbStatus == noErr, let validSample = sampleBuffer else { return }

        if let attachments = CMSampleBufferGetSampleAttachmentsArray(validSample, createIfNecessary: true),
           CFArrayGetCount(attachments) > 0
        {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(
                dict,
                Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()
            )
        }

        let layer = sampleBufferLayerRef
        let submitBlock = { [weak self] in
            guard let self = self else { return }
            if layer.status == .failed {
                layer.flush()
            }
            layer.enqueue(validSample)
            let targetAlpha: CGFloat = self.isPipActiveOrStarting ? 1.0 : 0.015
            if abs(self.displayView.alpha - targetAlpha) > 0.005 {
                self.displayView.alpha = targetAlpha
            }
        }
        if Thread.isMainThread {
            submitBlock()
        } else {
            DispatchQueue.main.async(execute: submitBlock)
        }
    }

    private func dequeuePooledOutputBufferOnCompositorQueue(width: Int, height: Int) -> CVPixelBuffer? {
        let safeW = max(160, width) & ~1
        let safeH = max(90, height) & ~1
        if outputPool == nil || poolWidth != safeW || poolHeight != safeH {
            outputPool = nil
            poolWidth = 0
            poolHeight = 0
            let poolAttrs: [CFString: Any] = [
                kCVPixelBufferPoolMinimumBufferCountKey: 4,
            ]
            let pixelAttrs: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey: safeW,
                kCVPixelBufferHeightKey: safeH,
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
                kCVPixelBufferCGImageCompatibilityKey: true,
                kCVPixelBufferCGBitmapContextCompatibilityKey: true,
            ]
            var createdPool: CVPixelBufferPool?
            let st = CVPixelBufferPoolCreate(
                kCFAllocatorDefault,
                poolAttrs as CFDictionary,
                pixelAttrs as CFDictionary,
                &createdPool
            )
            guard st == kCVReturnSuccess, let validPool = createdPool else {
                return nil
            }
            outputPool = validPool
            poolWidth = safeW
            poolHeight = safeH
        }
        guard let activePool = outputPool else { return nil }
        var pb: CVPixelBuffer?
        let status = CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, activePool, &pb)
        guard status == kCVReturnSuccess else { return nil }
        return pb
    }

    /// Pure-CPU (`vImage` + `CoreGraphics` + `CoreText`) converter & subtitle burn-in compositor.
    /// Zero OpenGL ES, zero Metal, and zero UIKit calls — 100% safe on background threads & `.background`.
    private func composeCompact32BgraPiPBuffer(
        from sourceBuffer: CVPixelBuffer,
        subtitleText: String
    ) -> CVPixelBuffer? {
        let srcW = CVPixelBufferGetWidth(sourceBuffer)
        let srcH = CVPixelBufferGetHeight(sourceBuffer)
        guard srcW >= 32, srcH >= 32 else { return nil }

        let maxW = 854.0
        let maxH = 480.0
        let scale = min(1.0, min(maxW / Double(srcW), maxH / Double(srcH)))
        let dstW = max(160, Int((Double(srcW) * scale).rounded()) & ~1)
        let dstH = max(90, Int((Double(srcH) * scale).rounded()) & ~1)

        guard let dstBuffer = dequeuePooledOutputBufferOnCompositorQueue(width: dstW, height: dstH) else {
            return nil
        }

        guard CVPixelBufferLockBaseAddress(sourceBuffer, .readOnly) == kCVReturnSuccess else {
            return nil
        }
        defer { CVPixelBufferUnlockBaseAddress(sourceBuffer, .readOnly) }

        guard CVPixelBufferLockBaseAddress(dstBuffer, []) == kCVReturnSuccess else {
            return nil
        }
        defer { CVPixelBufferUnlockBaseAddress(dstBuffer, []) }

        guard let srcBase = CVPixelBufferGetBaseAddress(sourceBuffer),
              let dstBase = CVPixelBufferGetBaseAddress(dstBuffer)
        else {
            return nil
        }

        let srcBytesPerRow = CVPixelBufferGetBytesPerRow(sourceBuffer)
        let dstBytesPerRow = CVPixelBufferGetBytesPerRow(dstBuffer)
        let srcFormat = CVPixelBufferGetPixelFormatType(sourceBuffer)

        if srcFormat == kCVPixelFormatType_32BGRA {
            if srcW == dstW && srcH == dstH && srcBytesPerRow == dstBytesPerRow {
                memcpy(dstBase, srcBase, dstBytesPerRow * dstH)
            } else if srcW == dstW && srcH == dstH {
                let rowBytes = dstW * 4
                for row in 0..<dstH {
                    memcpy(
                        dstBase.advanced(by: row * dstBytesPerRow),
                        srcBase.advanced(by: row * srcBytesPerRow),
                        rowBytes
                    )
                }
            } else {
                var srcV = vImage_Buffer(
                    data: srcBase,
                    height: vImagePixelCount(srcH),
                    width: vImagePixelCount(srcW),
                    rowBytes: srcBytesPerRow
                )
                var dstV = vImage_Buffer(
                    data: dstBase,
                    height: vImagePixelCount(dstH),
                    width: vImagePixelCount(dstW),
                    rowBytes: dstBytesPerRow
                )
                vImageScale_ARGB8888(&srcV, &dstV, nil, vImage_Flags(kvImageNoFlags))
            }
        } else if srcFormat == kCVPixelFormatType_64RGBAHalf {
            // Pure-CPU vImage Float16 RGBA -> 8-bit BGRA conversion + downscale using reusable scratch storage.
            let tmpRgbaStride = srcW * 4
            let neededBytes = tmpRgbaStride * srcH
            if halfFloatConvertScratch.count < neededBytes {
                halfFloatConvertScratch = [UInt8](repeating: 0, count: neededBytes)
            }
            halfFloatConvertScratch.withUnsafeMutableBytes { rawTmp in
                guard let tmpPtr = rawTmp.baseAddress else { return }
                var srcPlanar = vImage_Buffer(
                    data: srcBase,
                    height: vImagePixelCount(srcH),
                    width: vImagePixelCount(srcW * 4),
                    rowBytes: srcBytesPerRow
                )
                var dstPlanar = vImage_Buffer(
                    data: tmpPtr,
                    height: vImagePixelCount(srcH),
                    width: vImagePixelCount(srcW * 4),
                    rowBytes: tmpRgbaStride
                )
                vImageConvert_Planar16FtoPlanar8(&srcPlanar, &dstPlanar, vImage_Flags(kvImageNoFlags))

                var rgba8 = vImage_Buffer(
                    data: tmpPtr,
                    height: vImagePixelCount(srcH),
                    width: vImagePixelCount(srcW),
                    rowBytes: tmpRgbaStride
                )
                // Copy descriptor struct so Swift exclusive-access checks pass cleanly for in-place permute.
                var srcRgba8 = rgba8
                let permuteMap: [UInt8] = [2, 1, 0, 3]
                vImagePermuteChannels_ARGB8888(&srcRgba8, &rgba8, permuteMap, vImage_Flags(kvImageNoFlags))

                var dstV = vImage_Buffer(
                    data: dstBase,
                    height: vImagePixelCount(dstH),
                    width: vImagePixelCount(dstW),
                    rowBytes: dstBytesPerRow
                )
                if srcW == dstW && srcH == dstH {
                    for row in 0..<dstH {
                        memcpy(
                            dstBase.advanced(by: row * dstBytesPerRow),
                            tmpPtr.advanced(by: row * tmpRgbaStride),
                            dstW * 4
                        )
                    }
                } else {
                    vImageScale_ARGB8888(&rgba8, &dstV, nil, vImage_Flags(kvImageNoFlags))
                }
            }
        } else {
            return nil
        }

        if !subtitleText.isEmpty {
            drawSubtitleOverlayOn32Bgra(
                baseAddress: dstBase,
                width: dstW,
                height: dstH,
                bytesPerRow: dstBytesPerRow,
                text: subtitleText
            )
        }
        return dstBuffer
    }

    /// Thread-safe pure CoreGraphics + CoreText subtitle & Real-Time AI Bilingual Subtitle renderer.
    private func drawSubtitleOverlayOn32Bgra(
        baseAddress: UnsafeMutableRawPointer,
        width: Int,
        height: Int,
        bytesPerRow: Int,
        text: String
    ) {
        let rawLines = text
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !rawLines.isEmpty else { return }
        let lines = Array(rawLines.prefix(3))

        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        guard let ctx = CGContext(
            data: baseAddress,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: bytesPerRow,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            return
        }

        let primaryFontSize = max(13.0, min(22.0, CGFloat(height) * 0.046))
        let secondaryFontSize = max(11.5, primaryFontSize * 0.86)
        let primaryFont = CTFontCreateWithName("PingFangSC-Semibold" as CFString, primaryFontSize, nil)
        let secondaryFont = CTFontCreateWithName("PingFangSC-Regular" as CFString, secondaryFontSize, nil)

        guard let whiteColor = CGColor(colorSpace: colorSpace, components: [1.0, 1.0, 1.0, 1.0]),
              let subWhiteColor = CGColor(colorSpace: colorSpace, components: [0.90, 0.93, 0.98, 0.95]),
              let pillFillColor = CGColor(colorSpace: colorSpace, components: [0.04, 0.04, 0.06, 0.74]),
              let shadowColor = CGColor(colorSpace: colorSpace, components: [0.0, 0.0, 0.0, 0.88])
        else {
            return
        }

        let maxTextWidth = Double(CGFloat(width) * 0.88)
        struct PreparedCtLine {
            let line: CTLine
            let width: CGFloat
            let ascent: CGFloat
            let descent: CGFloat
            let leading: CGFloat
        }

        var preparedLines: [PreparedCtLine] = []
        for (idx, lineStr) in lines.enumerated() {
            let font = (idx == 0 || lines.count == 1) ? primaryFont : secondaryFont
            let fg = (idx == 0 || lines.count == 1) ? whiteColor : subWhiteColor
            let attrs: [CFString: Any] = [
                kCTFontAttributeName: font,
                kCTForegroundColorAttributeName: fg,
            ]
            guard let attrStr = CFAttributedStringCreate(
                kCFAllocatorDefault,
                lineStr as CFString,
                attrs as CFDictionary
            ) else {
                continue
            }
            let fullLine = CTLineCreateWithAttributedString(attrStr)
            var ascent: CGFloat = 0
            var descent: CGFloat = 0
            var leading: CGFloat = 0
            var lineW = CTLineGetTypographicBounds(fullLine, &ascent, &descent, &leading)
            var finalLine = fullLine
            if lineW > maxTextWidth,
               let ellipsisAttr = CFAttributedStringCreate(
                   kCFAllocatorDefault,
                   "…" as CFString,
                   attrs as CFDictionary
               )
            {
                let token = CTLineCreateWithAttributedString(ellipsisAttr)
                if let truncated = CTLineCreateTruncatedLine(fullLine, maxTextWidth, .end, token) {
                    finalLine = truncated
                    lineW = CTLineGetTypographicBounds(truncated, &ascent, &descent, &leading)
                }
            }
            preparedLines.append(
                PreparedCtLine(
                    line: finalLine,
                    width: CGFloat(min(maxTextWidth, ceil(max(1.0, lineW)))),
                    ascent: max(10.0, ceil(ascent)),
                    descent: max(3.0, ceil(descent)),
                    leading: max(0.0, ceil(leading))
                )
            )
        }
        guard !preparedLines.isEmpty else { return }

        let lineGap: CGFloat = 3.0
        let maxLineW = preparedLines.map(\.width).max() ?? 40.0
        let totalTextH = preparedLines.reduce(CGFloat(0)) { $0 + $1.ascent + $1.descent }
            + CGFloat(max(0, preparedLines.count - 1)) * lineGap
        let padX: CGFloat = 10.0
        let padY: CGFloat = 5.0
        let pillW = min(CGFloat(width) - 8.0, maxLineW + padX * 2.0)
        let pillH = totalTextH + padY * 2.0
        let pillX = (CGFloat(width) - pillW) * 0.5
        // Standard CGBitmapContext has user-space origin (0, 0) at bottom-left, +Y pointing up.
        let pillY = max(10.0, CGFloat(height) * 0.05)

        ctx.saveGState()
        let pillRect = CGRect(x: pillX, y: pillY, width: pillW, height: pillH)
        let pillPath = CGPath(roundedRect: pillRect, cornerWidth: 8.0, cornerHeight: 8.0, transform: nil)
        ctx.setFillColor(pillFillColor)
        ctx.addPath(pillPath)
        ctx.fillPath()

        ctx.setShadow(offset: CGSize(width: 0, height: -1), blur: 2.0, color: shadowColor)
        ctx.textMatrix = .identity

        var cursorTopY = pillY + pillH - padY
        for item in preparedLines {
            let baselineY = cursorTopY - item.ascent
            let lineX = (CGFloat(width) - item.width) * 0.5
            ctx.textPosition = CGPoint(x: lineX, y: baselineY)
            CTLineDraw(item.line, ctx)
            cursorTopY = baselineY - item.descent - lineGap
        }
        ctx.restoreGState()
    }

    // MARK: - Internal Driver Callbacks

    fileprivate func notifyStateChanged(isActive: Bool, isPossible: Bool, phase: String, error: String?) {
        stateLock.lock()
        isPipActiveCached = isActive
        if phase == "will_start" {
            isPipStartingCached = true
        } else if phase == "started" || phase == "stopped" || phase == "failed" {
            isPipStartingCached = false
        }
        stateLock.unlock()

        let targetAlpha: CGFloat = (isActive || phase == "will_start") ? 1.0 : 0.015
        let deliver = { [weak self] in
            guard let self = self else { return }
            self.displayView.alpha = targetAlpha
            self.onSessionStateTransition?(isActive, phase)
            self.delegate?.mpvPiPCoordinator(self, onStateChanged: isActive, isPossible: isPossible, phase: phase, error: error)
        }
        if Thread.isMainThread {
            deliver()
        } else {
            DispatchQueue.main.async(execute: deliver)
        }
    }

    fileprivate func handleDriverSetPlaying(_ playing: Bool) {
        if Thread.isMainThread {
            delegate?.mpvPiPCoordinator(self, didRequestSetPlaying: playing)
        } else {
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.mpvPiPCoordinator(self, didRequestSetPlaying: playing)
            }
        }
    }

    fileprivate func handleDriverSkip(seconds: Double, completion: @escaping () -> Void) {
        if Thread.isMainThread {
            if let delegate = delegate {
                delegate.mpvPiPCoordinator(self, didRequestSkipBySeconds: seconds, completion: completion)
            } else {
                completion()
            }
        } else {
            DispatchQueue.main.async { [weak self] in
                guard let self = self, let delegate = self.delegate else {
                    completion()
                    return
                }
                delegate.mpvPiPCoordinator(self, didRequestSkipBySeconds: seconds, completion: completion)
            }
        }
    }

    fileprivate func handleDriverRestoreUI(completion: @escaping (Bool) -> Void) {
        if Thread.isMainThread {
            if let delegate = delegate {
                delegate.mpvPiPCoordinatorDidRequestRestoreUserInterface(self, completion: completion)
            } else {
                completion(true)
            }
        } else {
            DispatchQueue.main.async { [weak self] in
                guard let self = self, let delegate = self.delegate else {
                    completion(true)
                    return
                }
                delegate.mpvPiPCoordinatorDidRequestRestoreUserInterface(self, completion: completion)
            }
        }
    }
}

// MARK: - iOS 15.0+ AVPictureInPictureController Sample-Buffer Driver

@available(iOS 15.0, *)
private final class MarcoSampleBufferPiPDriver: NSObject,
    AVPictureInPictureControllerDelegate,
    AVPictureInPictureSampleBufferPlaybackDelegate
{
    weak var owner: MarcoMpvPiPCoordinator?
    private let displayView: MarcoSampleBufferDisplayView
    private var pipController: AVPictureInPictureController?
    private var possibleObservation: NSKeyValueObservation?
    private var isStarting = false
    private var pendingStartRetryWorkItem: DispatchWorkItem?

    var isPipPossible: Bool {
        pipController?.isPictureInPicturePossible ?? false
    }

    var isPipActive: Bool {
        pipController?.isPictureInPictureActive ?? false
    }

    var isPipActiveOrStarting: Bool {
        isStarting || (pipController?.isPictureInPictureActive == true)
    }

    init(displayView: MarcoSampleBufferDisplayView) {
        self.displayView = displayView
        super.init()
    }

    deinit {
        pendingStartRetryWorkItem?.cancel()
        possibleObservation?.invalidate()
    }

    func attachIfNeeded(autoPipEnabled: Bool) {
        guard AVPictureInPictureController.isPictureInPictureSupported() else { return }
        if let existing = pipController {
            existing.canStartPictureInPictureAutomaticallyFromInline = autoPipEnabled
            return
        }
        _ = displayView.configureTimebaseIfNeeded()
        let contentSource = AVPictureInPictureController.ContentSource(
            sampleBufferDisplayLayer: displayView.sampleBufferLayer,
            playbackDelegate: self
        )
        let controller = AVPictureInPictureController(contentSource: contentSource)
        controller.delegate = self
        controller.canStartPictureInPictureAutomaticallyFromInline = autoPipEnabled
        controller.requiresLinearPlayback = false
        pipController = controller

        possibleObservation = controller.observe(\.isPictureInPicturePossible, options: [.initial, .new]) { [weak self] ctrl, _ in
            guard let self = self else { return }
            self.owner?.notifyStateChanged(
                isActive: ctrl.isPictureInPictureActive,
                isPossible: ctrl.isPictureInPicturePossible,
                phase: "possible_changed",
                error: nil
            )
        }
    }

    func setAutoStartEnabled(_ enabled: Bool) {
        pipController?.canStartPictureInPictureAutomaticallyFromInline = enabled
    }

    func invalidatePlaybackState() {
        guard let ctrl = pipController else { return }
        let snap = owner?.currentSnapshot() ?? MarcoMpvPiPPlaybackSnapshot()
        ctrl.requiresLinearPlayback = snap.isLive
        ctrl.invalidatePlaybackState()
    }

    func startPictureInPicture() -> Bool {
        guard let ctrl = pipController else { return false }
        if ctrl.isPictureInPictureActive {
            return true
        }
        pendingStartRetryWorkItem?.cancel()
        pendingStartRetryWorkItem = nil

        // Ensure AVAudioSession is in `.playback` mode before requesting PiP start.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        ctrl.invalidatePlaybackState()

        if ctrl.isPictureInPicturePossible {
            isStarting = true
            ctrl.startPictureInPicture()
            return true
        }

        // When a fresh frame was just enqueued on `AVSampleBufferDisplayLayer`, AVKit may update
        // `isPictureInPicturePossible` asynchronously on the next runloop turn (< 250ms).
        isStarting = true
        var attemptsLeft = 4
        func scheduleRetry() {
            let item = DispatchWorkItem { [weak self] in
                guard let self = self, let activeCtrl = self.pipController else { return }
                if activeCtrl.isPictureInPictureActive {
                    self.isStarting = false
                    self.pendingStartRetryWorkItem = nil
                    return
                }
                if activeCtrl.isPictureInPicturePossible {
                    self.pendingStartRetryWorkItem = nil
                    self.isStarting = true
                    activeCtrl.startPictureInPicture()
                    return
                }
                attemptsLeft -= 1
                if attemptsLeft > 0 {
                    scheduleRetry()
                } else {
                    self.isStarting = false
                    self.pendingStartRetryWorkItem = nil
                    self.owner?.notifyStateChanged(
                        isActive: false,
                        isPossible: activeCtrl.isPictureInPicturePossible,
                        phase: "failed",
                        error: "画中画尚未准备就绪，请待画面正常播放后再试"
                    )
                }
            }
            pendingStartRetryWorkItem = item
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.08, execute: item)
        }
        scheduleRetry()
        return true
    }

    func stopPictureInPicture() {
        pendingStartRetryWorkItem?.cancel()
        pendingStartRetryWorkItem = nil
        isStarting = false
        if let ctrl = pipController, ctrl.isPictureInPictureActive {
            ctrl.stopPictureInPicture()
        }
    }

    // MARK: - AVPictureInPictureSampleBufferPlaybackDelegate

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        setPlaying playing: Bool
    ) {
        owner?.handleDriverSetPlaying(playing)
        pictureInPictureController.invalidatePlaybackState()
    }

    func pictureInPictureControllerTimeRangeForPlayback(
        _ pictureInPictureController: AVPictureInPictureController
    ) -> CMTimeRange {
        let snap = owner?.currentSnapshot() ?? MarcoMpvPiPPlaybackSnapshot()
        if snap.isLive || snap.durationMs <= 0 {
            return CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity)
        }
        return CMTimeRange(
            start: .zero,
            duration: CMTime(value: max(1000, snap.durationMs), timescale: 1000)
        )
    }

    func pictureInPictureControllerIsPlaybackPaused(
        _ pictureInPictureController: AVPictureInPictureController
    ) -> Bool {
        let snap = owner?.currentSnapshot() ?? MarcoMpvPiPPlaybackSnapshot()
        return !snap.isPlaying
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        didTransitionToRenderSize newRenderSize: CMVideoDimensions
    ) {
        _ = newRenderSize
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        skipByInterval skipInterval: CMTime,
        completion completionHandler: @escaping () -> Void
    ) {
        let seconds = CMTimeGetSeconds(skipInterval)
        guard seconds.isFinite, let activeOwner = owner else {
            completionHandler()
            return
        }
        activeOwner.handleDriverSkip(seconds: seconds) { [weak pictureInPictureController] in
            completionHandler()
            pictureInPictureController?.invalidatePlaybackState()
        }
    }

    // MARK: - AVPictureInPictureControllerDelegate

    func pictureInPictureControllerWillStartPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        isStarting = true
        owner?.notifyStateChanged(
            isActive: false,
            isPossible: pictureInPictureController.isPictureInPicturePossible,
            phase: "will_start",
            error: nil
        )
    }

    func pictureInPictureControllerDidStartPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        isStarting = false
        pictureInPictureController.invalidatePlaybackState()
        owner?.notifyStateChanged(
            isActive: true,
            isPossible: pictureInPictureController.isPictureInPicturePossible,
            phase: "started",
            error: nil
        )
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error
    ) {
        isStarting = false
        owner?.notifyStateChanged(
            isActive: false,
            isPossible: pictureInPictureController.isPictureInPicturePossible,
            phase: "failed",
            error: error.localizedDescription
        )
    }

    func pictureInPictureControllerWillStopPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        isStarting = false
        owner?.notifyStateChanged(
            isActive: pictureInPictureController.isPictureInPictureActive,
            isPossible: pictureInPictureController.isPictureInPicturePossible,
            phase: "will_stop",
            error: nil
        )
    }

    func pictureInPictureControllerDidStopPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        isStarting = false
        owner?.notifyStateChanged(
            isActive: false,
            isPossible: pictureInPictureController.isPictureInPicturePossible,
            phase: "stopped",
            error: nil
        )
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
    ) {
        if let activeOwner = owner {
            activeOwner.handleDriverRestoreUI(completion: completionHandler)
        } else {
            completionHandler(true)
        }
    }
}
