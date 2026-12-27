// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import UIKit

enum PlaybackMetrics {
    static func text(bytes: Double, battery: String, width: CGFloat) -> String {
        guard width >= 340 else { return "" }
        var values = [String]()
        if width >= 460, bytes.isFinite, bytes > 0, bytes < 1e12 {
            values.append(ByteCountFormatter.string(fromByteCount: Int64(bytes), countStyle: .decimal) + "/s")
        }
        if !battery.isEmpty { values.append(battery) }
        return values.joined(separator: "  ")
    }
}

/// UIDevice monitoring is shared by all scenes. Preserve the state that preceded
/// the first visible player and use notifications instead of polling each frame.
@MainActor
final class PlaybackBatteryLease: NSObject {
    private static var visible = 0
    private static var previouslyEnabled = false
    private let changed: (String) -> Void

    init(changed: @escaping (String) -> Void) {
        self.changed = changed
        super.init()
        if Self.visible == 0 {
            Self.previouslyEnabled = UIDevice.current.isBatteryMonitoringEnabled
            UIDevice.current.isBatteryMonitoringEnabled = true
        }
        Self.visible += 1
        for event in [UIDevice.batteryLevelDidChangeNotification, UIDevice.batteryStateDidChangeNotification] {
            NotificationCenter.default.addObserver(self, selector: #selector(update), name: event, object: nil)
        }
        update()
    }

    @objc private func update() {
        let device = UIDevice.current
        let level = device.batteryLevel
        guard (0...1).contains(level) else { changed(""); return }
        let charging = device.batteryState == .charging ? "⚡" : ""
        changed(charging + "\(Int((level * 100).rounded()))%")
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
        DispatchQueue.main.async {
            PlaybackBatteryLease.visible -= 1
            if PlaybackBatteryLease.visible == 0 {
                UIDevice.current.isBatteryMonitoringEnabled = PlaybackBatteryLease.previouslyEnabled
            }
        }
    }
}
