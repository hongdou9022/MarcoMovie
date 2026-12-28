// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// A directory belongs to one authorization source. Never retry a stale file ID
/// with the credentials of a different account or a local mount.
public struct CloudTVDriveAccess: Sendable, Hashable {
    public let provider: NetdiskProvider
    public let subscription: String
    public let isPrivate: Bool
    private let revision: UInt64

    public var siteKey: String {
        CmsSite.canonicalScopedKey(rawKey: "cloud_" + provider.rawValue, subscriptionId: subscription)
    }

    public static func provider(for site: String) -> NetdiskProvider? {
        let scoped = CmsSite.parseScopedKey(site)
        if let scoped, !scoped.subscriptionId.hasPrefix(CloudTVScope.prefix) { return nil }
        let raw = scoped?.rawKey ?? site
        guard raw.hasPrefix("cloud_") else { return nil }
        return NetdiskProvider(rawValue: String(raw.dropFirst(6)))
    }

    public static func local(_ provider: NetdiskProvider, isPrivate: Bool) -> Self {
        Self(provider: provider, subscription: "", isPrivate: isPrivate, revision: CloudTVScope.shared.driveRevision)
    }

    public static func managed(_ provider: NetdiskProvider, isPrivate: Bool) -> Self? {
        let scope = CloudTVScope.shared
        let revision = scope.driveRevision
        guard !isPrivate, let owner = scope.owner else { return nil }
        let access = Self(provider: provider, subscription: CloudTVScope.prefix + owner,
                          isPrivate: false, revision: revision)
        guard let value = scope.credential(provider.rawValue, subscription: access.subscription),
              usable(provider, value), scope.driveRevision == revision else { return nil }
        return access
    }

    public static func usable(_ provider: NetdiskProvider, _ value: String) -> Bool {
        guard NetdiskSessionValidator.isUsable(driveKey: provider.rawValue, credential: value) else { return false }
        return provider != .uc || NetdiskService.parseUcDualCredential(value).hasPcCookie
    }

    public func current(in storage: IOSStorageManager) -> Bool {
        isPrivate == storage.isPrivateSpaceActive && CloudTVScope.shared.accepts(subscription)
            && revision == CloudTVScope.shared.driveRevision
    }

    func credential(for expected: NetdiskProvider, in storage: IOSStorageManager) throws -> String {
        guard provider == expected, current(in: storage) else { throw CloudTVError.accountChanged }
        let value = subscription.isEmpty
            ? storage.netdiskCredential(for: provider, isPrivate: isPrivate)
            : CloudTVScope.shared.credential(provider.rawValue, subscription: subscription) ?? ""
        guard Self.usable(provider, value), current(in: storage) else { throw CloudTVError.accountChanged }
        return value
    }

    static func playback(_ site: CmsSite, provider: NetdiskProvider, storage: IOSStorageManager) throws -> Self? {
        let subscription = CmsSite.parseScopedKey(site.key)?.subscriptionId ?? ""
        guard subscription.hasPrefix(CloudTVScope.prefix) || site.subscriptionId.hasPrefix(CloudTVScope.prefix)
            else { return nil }
        guard subscription == site.subscriptionId, !site.isEffectivelyPrivate,
              let access = managed(provider, isPrivate: storage.isPrivateSpaceActive),
              access.siteKey == site.key, access.current(in: storage) else { throw CloudTVError.accountChanged }
        return access
    }
}
