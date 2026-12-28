// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import CoreMotion
import MarcoIOSCore
import UIKit

/// A single sensor and off-main gravity filter serve all visible title layers.
/// Each observer uses the orientation of its own window scene.
@MainActor
public final class DeviceTiltParallaxDriver {
    public static let shared = DeviceTiltParallaxDriver()

    /// Filtered stereoscopic tilt offset for Plane 2 title and its inverse optical cast shadow.
    public struct TiltOffset: Equatable, Sendable {
        public let titleOffset: CGPoint
        public let shadowOffset: CGPoint

        public static let zero = TiltOffset(titleOffset: .zero, shadowOffset: .zero)

        public init(titleOffset: CGPoint, shadowOffset: CGPoint) {
            self.titleOffset = titleOffset
            self.shadowOffset = shadowOffset
        }
    }

    // MARK: - Off-Main Sensor & Filter Engine

    private final class MotionSensorEngine: @unchecked Sendable {
        private static let updateIntervalSeconds: TimeInterval = 1.0 / 60.0

        private let lock = NSLock()
        private let motionManager: CMMotionManager = {
            let manager = CMMotionManager()
            manager.deviceMotionUpdateInterval = updateIntervalSeconds
            return manager
        }()
        private let motionQueue: OperationQueue = {
            let queue = OperationQueue()
            queue.name = "com.pilipala.marcomovie.ios.device-tilt"
            queue.maxConcurrentOperationCount = 1
            queue.qualityOfService = .userInteractive
            return queue
        }()

        private var isRunning: Bool = false
        private var activeGeneration: UInt64 = 0
        private var filter = TitleGravityMotion()

        var isDeviceMotionAvailable: Bool {
            motionManager.isDeviceMotionAvailable
        }

        func start(
            generation: UInt64,
            onSample: @escaping @Sendable (UInt64, TitleGravityMotion.Sample) -> Void
        ) -> Bool {
            guard motionManager.isDeviceMotionAvailable else {
                return false
            }

            lock.lock()
            if isRunning && activeGeneration == generation {
                lock.unlock()
                return true
            }
            isRunning = true
            activeGeneration = generation
            filter = TitleGravityMotion()
            lock.unlock()

            motionManager.deviceMotionUpdateInterval = Self.updateIntervalSeconds
            motionManager.startDeviceMotionUpdates(to: motionQueue) { [weak self] motion, error in
                guard let self = self, error == nil, let motion = motion else {
                    return
                }
                if let sample = self.processGravity(motion, expectedGeneration: generation) {
                    onSample(generation, sample)
                }
            }
            return true
        }

        func stop() {
            lock.lock()
            let wasRunning = isRunning
            isRunning = false
            activeGeneration &+= 1
            filter = TitleGravityMotion()
            lock.unlock()

            if wasRunning || motionManager.isDeviceMotionActive {
                motionManager.stopDeviceMotionUpdates()
            }
        }

        private func processGravity(
            _ motion: CMDeviceMotion,
            expectedGeneration: UInt64
        ) -> TitleGravityMotion.Sample? {
            lock.lock()
            defer { lock.unlock() }
            guard isRunning, activeGeneration == expectedGeneration else { return nil }
            let g = motion.gravity
            return filter.process(x: g.x, y: g.y, z: g.z, timestamp: motion.timestamp)
        }
    }

    // MARK: - MainActor State

    private let sensorEngine = MotionSensorEngine()
    private var observers: [String: @MainActor (TitleGravityMotion.Sample) -> Void] = [:]
    private var isAppActive: Bool
    private var isTracking: Bool = false
    private var activeGeneration: UInt64 = 0
    private var lifecycleTokens: [NSObjectProtocol] = []

    private init() {
        self.isAppActive = (UIApplication.shared.applicationState == .active)
        installLifecycleObservers()
    }

    // MARK: - Public Observer Registration

    public func register(
        id: String,
        in view: UIView,
        handler: @escaping @MainActor (TiltOffset) -> Void
    ) {
        let trimmedId = id.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedId.isEmpty else { return }

        observers[trimmedId] = { [weak view] sample in
            let orientation = MarcoFormFactorPostureCoordinator.interfaceOrientationHint(
                from: view?.window?.windowScene?.interfaceOrientation
            )
            let point = sample.offset(for: orientation)
            handler(TiltOffset(
                titleOffset: point,
                shadowOffset: CGPoint(x: -point.x * 0.55, y: -point.y * 0.55)
            ))
        }
        handler(.zero)
        if UIAccessibility.isReduceMotionEnabled {
            stopUpdatesIfRunning()
            return
        }
        syncMotionUpdatesState()
    }

    public func unregister(id: String) {
        let trimmedId = id.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedId.isEmpty else { return }

        observers.removeValue(forKey: trimmedId)
        if observers.isEmpty {
            stopUpdatesIfRunning()
        }
    }

    // MARK: - Lifecycle & Sensor State Machine

    private func installLifecycleObservers() {
        let center = NotificationCenter.default

        let resignToken = center.addObserver(
            forName: UIApplication.willResignActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.handleAppDidBecomeInactive()
            }
        }

        let backgroundToken = center.addObserver(
            forName: UIApplication.didEnterBackgroundNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.handleAppDidBecomeInactive()
            }
        }

        let activeToken = center.addObserver(
            forName: UIApplication.didBecomeActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.handleAppDidBecomeActive()
            }
        }

        let reduceMotionToken = center.addObserver(
            forName: UIAccessibility.reduceMotionStatusDidChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.handleReduceMotionDidChange()
            }
        }

        lifecycleTokens = [resignToken, backgroundToken, activeToken, reduceMotionToken]
    }

    private func handleAppDidBecomeInactive() {
        guard isAppActive else { return }
        isAppActive = false
        stopUpdatesIfRunning()
        dispatchToAllObservers(.zero)
    }

    private func handleAppDidBecomeActive() {
        isAppActive = true
        syncMotionUpdatesState()
    }

    private func handleReduceMotionDidChange() {
        if UIAccessibility.isReduceMotionEnabled {
            stopUpdatesIfRunning()
            dispatchToAllObservers(.zero)
        } else {
            syncMotionUpdatesState()
        }
    }

    private func syncMotionUpdatesState() {
        let shouldRun = !observers.isEmpty
            && isAppActive
            && !UIAccessibility.isReduceMotionEnabled
            && sensorEngine.isDeviceMotionAvailable

        if shouldRun {
            startUpdatesIfNeeded()
        } else {
            stopUpdatesIfRunning()
        }
    }

    private func startUpdatesIfNeeded() {
        guard !isTracking else { return }
        activeGeneration &+= 1
        let expectedGeneration = activeGeneration

        let started = sensorEngine.start(generation: expectedGeneration) { [weak self] sampleGen, sample in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    self?.deliverSample(sample, generation: sampleGen)
                }
            }
        }
        isTracking = started
    }

    private func stopUpdatesIfRunning() {
        activeGeneration &+= 1
        isTracking = false
        sensorEngine.stop()
    }

    private func deliverSample(_ sample: TitleGravityMotion.Sample, generation: UInt64) {
        guard isTracking,
              generation == activeGeneration,
              isAppActive,
              !UIAccessibility.isReduceMotionEnabled,
              !observers.isEmpty
        else {
            return
        }
        dispatchToAllObservers(sample)
    }

    private func dispatchToAllObservers(_ sample: TitleGravityMotion.Sample) {
        let snapshot = Array(observers.values)
        for handler in snapshot {
            handler(sample)
        }
    }
}
