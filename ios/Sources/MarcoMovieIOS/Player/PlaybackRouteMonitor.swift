// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import CryptoKit
import MarcoIOSCore
import UIKit

/// Only coarse network classes and hashed route identities may reach disk.
/// Never import the source's raw error text, headers or media URL into a report.
@MainActor
final class PlaybackRouteMonitor {
    private static let storageKey = "marco.ios.routeQuality.v1"
    private static var history: PlaybackRouteHistory = {
        guard let data = UserDefaults.standard.data(forKey: storageKey), data.count < 128 * 1024,
              let value = try? JSONDecoder().decode(PlaybackRouteHistory.self, from: data)
        else { return PlaybackRouteHistory() }
        return value
    }()

    private static var networkClass: String {
        let network = NetworkPathTransitionCoordinator.shared.currentSnapshot
        guard network.isSatisfied else { return "" }
        let names = network.primaryInterfaceNames.joined().lowercased()
        let kind = names.contains("wifi") ? "Wi-Fi" : (names.contains("cellular") ? "蜂窝" : "其他")
        return network.isVpnOrProxyActive ? kind + " · 代理" : kind
    }

    private static func key(site: CmsSite, depot: String, line: CmsLine, network: String) -> String {
        let parts = [site.subscriptionId, depot, site.key, site.sourceApi, line.id, line.name, network]
        let data = parts.map { "\($0.utf8.count):\($0)" }.joined()
        return Data(SHA256.hash(data: Data(data.utf8))).base64EncodedString()
    }

    static func costs(site: CmsSite, depot: String, lines: [CmsLine]) -> [Int: Double] {
        guard !site.isEffectivelyPrivate, !site.isLiveRoomSource, !AppStateStore.shared.isPrivacySpaceUnlocked,
              !AppStateStore.shared.isSimulatorDemoMode, lines.count > 1 else { return [:] }
        let network = networkClass
        guard !network.isEmpty else { return [:] }
        let now = Date().timeIntervalSince1970
        var result: [Int: Double] = [:]
        for (index, line) in lines.enumerated() where !line.episodes.isEmpty {
            let route = key(site: site, depot: depot, line: line, network: network)
            result[index] = history.cost(for: route, now: now)
        }
        return result
    }

    typealias Target = (line: Int, episode: Int)
    private var matchingTask: Task<Target?, Never>?
    var recovery = PlaybackRouteRecovery()
    private(set) var trial = PlaybackRouteTrial(now: CACurrentMediaTime())
    private var routeKey: String?
    private var network = ""
    private var failure: String?
    private var priorFailures = 0
    private var eligible = false
    private var networkGeneration: UInt64 = 0

    func begin(site: CmsSite?, depot: String, line: CmsLine?, index: Int, enabled: Bool,
               preservingAttempts: Bool = false) {
        cancelMatch()
        recovery.begin(line: index, preservingAttempts: preservingAttempts)
        if !preservingAttempts { priorFailures = 0 }
        trial = PlaybackRouteTrial(now: CACurrentMediaTime())
        failure = nil
        eligible = enabled && site?.isEffectivelyPrivate != true && !AppStateStore.shared.isPrivacySpaceUnlocked
        routeKey = nil
        networkGeneration = NetworkPathTransitionCoordinator.shared.networkGeneration
        network = eligible ? Self.networkClass : ""
        guard eligible, !network.isEmpty, let site, let line, !site.isLiveRoomSource else { return }
        routeKey = Self.key(site: site, depot: depot, line: line, network: network)
    }

    func cancelMatch() {
        matchingTask?.cancel()
        matchingTask = nil
    }

    /// Scraping a long season involves filename analysis. Do it off the main
    /// thread and discard late results after retry, navigation or episode change.
    func match(site: CmsSite, depot: String, lines: [CmsLine], from line: Int,
               episode: Int, title: String, loggedIn: Set<String>, blockedDrive: String? = nil,
               completion: @escaping @MainActor (Target?) -> Void) {
        guard matchingTask == nil else { return }
        guard !recovery.manual, recovery.visited.count < 3, lines.count > 1,
              UIApplication.shared.applicationState == .active,
              NetworkPathTransitionCoordinator.shared.currentSnapshot.isSatisfied else {
            completion(nil)
            return
        }
        let request = trial.id
        let attempts = recovery
        let costs = eligible ? Self.costs(site: site, depot: depot, lines: lines) : [:]
        let work = Task.detached(priority: .userInitiated) {
            PlaybackLineSelectionResolver.recoveryTarget(
                in: lines, from: line, episode: episode, title: title, recovery: attempts,
                loggedInDrives: loggedIn, costs: costs, blockedDrive: blockedDrive
            )
        }
        matchingTask = work
        Task { [weak self] in
            let result = await work.value
            guard let self, !work.isCancelled, request == self.trial.id else { return }
            self.matchingTask = nil
            let allowed = !self.recovery.manual && UIApplication.shared.applicationState == .active
                && NetworkPathTransitionCoordinator.shared.currentSnapshot.isSatisfied
            completion(allowed ? result : nil)
        }
    }

    private func save() {
        guard let key = routeKey, network == Self.networkClass,
              networkGeneration == NetworkPathTransitionCoordinator.shared.networkGeneration,
              !AppStateStore.shared.isPrivacySpaceUnlocked,
              UIApplication.shared.applicationState == .active else { return }
        Self.history.record(trial, key: key, now: Date().timeIntervalSince1970)
        if let data = try? JSONEncoder().encode(Self.history) {
            UserDefaults.standard.set(data, forKey: Self.storageKey)
        }
    }

    func firstFrame() {
        if trial.firstFrame(at: CACurrentMediaTime()) { save() }
    }

    func buffering(_ waiting: Bool) {
        if trial.buffering(waiting, at: CACurrentMediaTime()) { save() }
    }

    func interrupt() {
        // A startup interrupted by the user is not representative of this route.
        if trial.firstFrameMs == nil { routeKey = nil }
        trial.interrupt(at: CACurrentMediaTime())
    }

    @discardableResult
    func recover(reopeningVideo: Bool = false) -> Bool {
        let allowed = trial.recover(reopeningVideo: reopeningVideo)
        if allowed && trial.firstFrameMs != nil { save() }
        return allowed
    }

    func fail(resolving: Bool, authentication: Bool) {
        guard trial.fail() else { return }
        priorFailures += 1
        failure = authentication ? "需要授权" : (resolving ? "片源解析失败" : "解码或播放中断")
        if !authentication { save() }
    }

    func report(tier: IosDecoderTier, spec: MediaTrackSpec) -> String? {
        guard eligible, !AppStateStore.shared.isPrivacySpaceUnlocked else { return nil }
        let range = spec.isDolbyVision ? "DV" : spec.isHdr10Plus ? "HDR10+" :
            spec.isHdr10 ? "HDR10" : spec.isHlg ? "HLG" : spec.isHdr ? "HDR" : "SDR / 未识别"
        let codec = (spec.videoCodec ?? "").lowercased()
        let known = ["hevc", "h265", "h264", "avc", "av1", "vp9", "vp8", "mpeg2video"]
        let format = known.contains(codec) ? codec : "其他"
        let first = trial.firstFrameMs.map { "\($0) ms" } ?? "尚无首帧"
        let size = (1...16384).contains(spec.width) && (1...16384).contains(spec.height)
            ? "\(spec.width)×\(spec.height)" : "未知分辨率"
        let state = failure ?? (trial.firstFrameMs == nil ? "等待起播" : "已输出首帧")
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "-"
        return [
            "Marco Movie \(version) · iOS \(UIDevice.current.systemVersion)",
            "\(network.isEmpty ? "网络未就绪" : network) · \(tier.title)",
            "\(format) · \(size) · \(range)",
            "\(state) · 首帧 \(first)",
            "当前线路卡顿 \(trial.stalls) 次 · 恢复尝试 \(trial.recoveries) 次",
            "本集尝试 \(recovery.visited.count) 条线路 · 失败 \(priorFailures) 次"
        ].joined(separator: "\n")
    }
}

extension MarcoSharedPlaybackSession {
    func presentRouteReport(from owner: UIViewController) {
        guard let text = routeMonitor.report(tier: activeDecoderTier, spec: activeTrackSpec),
              owner.presentedViewController == nil else { return }
        let alert = UIAlertController(title: "脱敏播放报告", message: text, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "复制报告", style: .default) { _ in
            UIPasteboard.general.setItems([["public.utf8-plain-text": text]], options: [
                .localOnly: true, .expirationDate: Date().addingTimeInterval(600)
            ])
        })
        alert.addAction(UIAlertAction(title: "关闭", style: .cancel))
        owner.present(alert, animated: true)
    }
}
