// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// owner already incorporates the station origin and account. A fresh login changes generation
/// even when the same account connects again. Neither identity nor ticket carries a bearer token.
public struct CloudTVUpdateIdentity: Equatable, Sendable {
    public let owner: String?
    let generation: UInt64
}

public struct CloudTVUpdateGate {
    public struct Ticket: Equatable, Sendable {
        private let id = UUID()
        let identity: CloudTVUpdateIdentity
        let manual: Bool
    }

    private let defaults: UserDefaults
    private var identity: CloudTVUpdateIdentity?
    private var active: Ticket?
    private var retryAfter = Date.distantPast
    private var pending = false
    public private(set) var result = CloudTVUpdateResult.idle

    public init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    public mutating func reset() {
        active = nil
        identity = nil
        retryAfter = .distantPast
        pending = false
        result = .idle
    }

    public mutating func begin(_ scope: CloudTVUpdateIdentity, manual: Bool, reconnect: Bool = false,
                               now: Date = Date()) -> Ticket? {
        if identity != scope { reset() }
        if !manual {
            guard scope.owner != nil, active == nil, reconnect || now >= retryAfter else { return nil }
        }
        identity = scope
        let ticket = Ticket(identity: scope, manual: manual)
        active = ticket
        result = .checking
        pending = false
        return ticket
    }

    /// Returns false for a superseded task or a reply from a previous login.
    public mutating func finish(_ ticket: Ticket, scope: CloudTVUpdateIdentity, value: CloudTVUpdateResult,
                                now: Date = Date()) -> Bool {
        guard active == ticket, ticket.identity == scope else { return false }
        active = nil
        result = value
        if let release = value.release {
            let key = prefix(for: release) + "serial"
            if !release.isCurrent(at: now) || release.serial < defaults.integer(forKey: key) {
                result = .invalid
            } else {
                defaults.set(release.serial, forKey: key)
                pending = !ticket.manual
            }
        }
        retryAfter = now.addingTimeInterval(result == .unavailable || result == .invalid ? 60 : 6 * 3600)
        return true
    }

    private func prefix(for update: CloudTVUpdate) -> String {
        "cloudtv.ios.updates." + (identity?.owner ?? "local") + "." + update.repository.lowercased() + ":"
    }

    public func release(in scope: CloudTVUpdateIdentity, now: Date = Date()) -> CloudTVUpdate? {
        guard identity == scope, let release = result.release, release.isCurrent(at: now) else { return nil }
        return release
    }

    public mutating func takePrompt(in scope: CloudTVUpdateIdentity, playing: Bool,
                                    now: Date = Date()) -> CloudTVUpdate? {
        guard pending, !playing, let update = release(in: scope, now: now),
              defaults.integer(forKey: prefix(for: update) + "skip." + update.channel) != update.build,
              defaults.double(forKey: prefix(for: update) + "later") <= now.timeIntervalSince1970 else { return nil }
        pending = false
        return update
    }

    public mutating func dismiss(_ update: CloudTVUpdate, in scope: CloudTVUpdateIdentity, skip: Bool,
                                 now: Date = Date()) {
        guard release(in: scope, now: now) == update else { return }
        pending = false
        if skip {
            defaults.set(update.build, forKey: prefix(for: update) + "skip." + update.channel)
        } else {
            defaults.set(now.addingTimeInterval(6 * 3600).timeIntervalSince1970, forKey: prefix(for: update) + "later")
        }
        result = .idle
    }
}
