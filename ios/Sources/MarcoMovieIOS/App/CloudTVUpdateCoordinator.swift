// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import UIKit
import MarcoIOSCore

extension Notification.Name {
    static let cloudTVUpdateChanged = Notification.Name("Marco.CloudTV.UpdateChanged")
}

/// One pending prompt across all scenes. The settings page observes the same check as the alert.
@MainActor
final class CloudTVUpdateCoordinator: NSObject {
    private weak var store: AppStateStore?
    private weak var alert: UIAlertController?
    private var work: Task<Void, Never>?
    private var gate = CloudTVUpdateGate()
    private var identity: CloudTVUpdateIdentity { CloudTVScope.shared.updateIdentity }
    private var allowed: Bool {
        guard let store else { return false }
        return !store.isPrivacySpaceUnlocked && !store.isSimulatorDemoMode
    }

    init(store: AppStateStore) {
        self.store = store
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(networkChanged(_:)),
                                               name: .marcoNetworkEnvironmentDidChange, object: nil)
    }

    @objc private func networkChanged(_ note: Notification) {
        guard note.userInfo?["kind"] as? String == NetworkTransitionKind.connectivityRestored.rawValue else { return }
        check(reconnect: true)
    }

    func scopeChanged() {
        work?.cancel()
        work = nil
        alert?.dismiss(animated: false)
        alert = nil
        gate.reset()
        changed()
        check()
    }

    private func changed() {
        NotificationCenter.default.post(name: .cloudTVUpdateChanged, object: self)
    }

    var result: CloudTVUpdateResult {
        guard allowed else { return .idle }
        if gate.result.release != nil && gate.release(in: identity) == nil { return .idle }
        return gate.result
    }

    func check(manual: Bool = false, reconnect: Bool = false, opening expected: CloudTVUpdate? = nil) {
        let scope = identity
        guard allowed, expected == nil || gate.release(in: scope) == expected,
              let ticket = gate.begin(scope, manual: manual, reconnect: reconnect) else { return }
        work?.cancel()
        alert?.dismiss(animated: false)
        alert = nil
        changed()
        work = Task { [weak self] in
            let outcome: CloudTVUpdateResult
            if let device = CloudTVUpdateDevice.installed() {
                outcome = await CloudTVAccount.shared.checkUpdate(device: device, identity: scope, manual: manual)
            } else {
                outcome = .incompatible
            }
            guard !Task.isCancelled, let self, self.allowed,
                  self.gate.finish(ticket, scope: self.identity, value: outcome) else { return }
            self.work = nil
            self.changed()
            // Re-check on tap so a withdrawal, policy change or logout cannot open an old offer.
            if let expected {
                guard let fresh = self.gate.release(in: self.identity), fresh.sameRelease(as: expected) else {
                    self.report("发布信息已变化或暂不可用，请重新检查。", scope: scope)
                    return
                }
                guard self.presentationHost(for: .open) != nil else { return }
                UIApplication.shared.open(fresh.url, options: [:]) { [weak self] success in
                    if !success { self?.report("无法打开发布页，请稍后在软件更新中重试。", scope: scope) }
                }
            } else if !manual {
                self.presentPending()
            }
        }
    }

    func dismiss(_ update: CloudTVUpdate, skip: Bool) {
        gate.dismiss(update, in: identity, skip: skip)
        changed()
    }

    private enum Action { case prompt, open, report }

    private func isBusy(_ controller: UIViewController, for action: Action) -> Bool {
        if controller.viewIfLoaded?.window == nil { return false }
        if controller is CinemaPlayerViewController || controller is SplitMiniPlayerViewController ||
            controller is VideoDetailViewController || controller is LiveTvViewController { return true }
        if action == .prompt && controller is AboutAndUpdateSettingsViewController { return true }
        // A fast response to an explicit tap can arrive during dismissal of our own prompt.
        if action != .open && (controller is UIAlertController || controller.isBeingPresented ||
            controller.isBeingDismissed || controller.transitionCoordinator != nil) { return true }
        if let next = controller.presentedViewController, isBusy(next, for: action) { return true }
        return controller.children.contains { isBusy($0, for: action) }
    }

    private func presentationHost(for action: Action) -> UIViewController? {
        guard allowed, UIApplication.shared.applicationState == .active,
              !RemoteNoticeCoordinator.shared.isBlockingActive, !MarcoScreenAwakeGuard.shared.isKeepingScreenAwake else { return nil }
        let roots = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .filter { $0.activationState == .foregroundActive }
            .compactMap { $0.windows.first(where: { $0.isKeyWindow })?.rootViewController }
        guard !roots.contains(where: { isBusy($0, for: action) }), let root = roots.first,
              root.viewIfLoaded?.window != nil else { return nil }
        return MarcoModalPresenter.topPresenter(from: root)
    }

    private func report(_ message: String, scope: CloudTVUpdateIdentity) {
        guard scope == identity, let presenter = presentationHost(for: .report) else { return }
        let dialog = UIAlertController(title: "软件更新", message: message, preferredStyle: .alert)
        dialog.addAction(UIAlertAction(title: "好", style: .cancel))
        presenter.present(dialog, animated: true)
    }

    func presentPending() {
        guard alert == nil, let presenter = presentationHost(for: .prompt),
              let update = gate.takePrompt(in: identity, playing: MarcoScreenAwakeGuard.shared.isKeepingScreenAwake) else { return }
        let scope = identity
        let notes = AppUpdateService.summarizeReleaseNotes(update.notes, maxItems: 4, maxLineLength: 44)
        let dialog = UIAlertController(title: "发现新版本 \(update.version)（\(update.build)）",
                                       message: notes.isEmpty ? "可在发布页查看新版。" : notes, preferredStyle: .alert)
        dialog.addAction(UIAlertAction(title: "打开发布页", style: .default) { [weak self] _ in
            guard let self, scope == self.identity else { return }
            self.check(manual: true, opening: update)
        })
        for (title, skip) in [("稍后", false), ("跳过此版本", true)] {
            dialog.addAction(UIAlertAction(title: title, style: skip ? .default : .cancel) { [weak self] _ in
                guard let self, scope == self.identity else { return }
                self.dismiss(update, skip: skip)
            })
        }
        alert = dialog
        presenter.present(dialog, animated: true)
    }
}
