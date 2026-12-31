import Foundation
import CryptoKit

/// Server IDs are meaningful only inside the authenticated origin + member namespace.
public struct CloudTVCatalog {
    public let sites: Int
    public let lives: Int
    public let seen: [String:String]
    public let aliases: [String:String]

    public init(data: Data, previous: [String:String] = [:]) throws {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String:Any],
              let vod = root["sites"] as? [[String:Any]],
              let live = (root["lives"] ?? []) as? [[String:Any]] else { throw CloudTVError.invalid }
        var used = Set<String>(), marks = previous, trusted = [String:String]()
        func register(_ input: Any?) throws -> String {
            guard let key = input as? String, key.range(of: #"^ct_[a-zA-Z0-9_.-]{1,160}$"#, options: .regularExpression) != nil,
                  used.insert(key).inserted else { throw CloudTVError.invalid }
            return key
        }
        for entry in vod {
            let key = try register(entry["key"])
            guard let others = (entry["ctAlternates"] ?? []) as? [String] else { throw CloudTVError.invalid }
            var parts: [Any] = ["type","api","ext","jar","playerType"].map { entry[$0] ?? NSNull() }
            parts.append(root["spider"] ?? NSNull())
            let bytes = try JSONSerialization.data(withJSONObject: parts, options: .sortedKeys)
            let hash = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            let mark = (entry["api"] as? String ?? "").isEmpty ? "" : hash
            if let old = marks[key], old != mark { marks[key] = "" }
            else if marks.count < 4096 { marks[key] = mark }
            for other in others {
                _ = try register(other)
                if !mark.isEmpty, marks[key] == mark, previous[other] == mark { trusted[other] = key }
            }
        }
        for entry in live {
            _ = try register(entry["key"])
            guard let name = entry["name"] as? String, !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  let raw = entry["url"] as? String, let url = URLComponents(string: raw),
                  ["http","https"].contains(url.scheme?.lowercased() ?? ""), !(url.host ?? "").isEmpty,
                  url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
                  Set(entry.keys).isDisjoint(with: ["api","jar","header","headers","channels","groups"])
            else { throw CloudTVError.invalid }
        }
        sites = vod.count
        lives = live.count
        seen = marks
        aliases = trusted
    }
}

public struct CloudTVMetadata: Decodable, Equatable, Sendable {
    public struct Provider: Decodable, Equatable, Sendable {
        public let mode: String
        let apiKey: String?
        public let language: String?
        let apiProxy: String?
        let imageProxy: String?
        var valid: Bool {
            if mode == "disabled" { return apiKey == nil }
            guard mode == "enabled", !(apiKey ?? "").isEmpty else { return false }
            return [apiProxy, imageProxy].compactMap { $0 }.allSatisfy { raw in
                if raw.isEmpty { return true }
                guard let url = URLComponents(string: raw) else { return false }
                return url.scheme == "https" && !(url.host ?? "").isEmpty && url.user == nil
                    && url.password == nil && url.query == nil && url.fragment == nil
            }
        }
    }
    let schemaVersion: Int
    public let revision: Int
    public let tmdb: Provider
    public let mdblist: Provider?
    public let ratings: [String:Bool]?
    var valid: Bool {
        schemaVersion == 1 && revision >= 0 && tmdb.valid && mdblist?.valid != false
            && ["zh-CN","zh-TW","en-US"].contains(tmdb.language ?? "zh-CN")
    }
}

struct CloudTVDrives: Decodable {
    let schemaVersion: Int
    let revision: Int
    let drives: [String:String]
    static let names = ["xunlei":"thunder", "yidong":"139", "tianyi":"189", "pan123":"123"]
    var valid: Bool {
        schemaVersion == 1 && revision >= 0 && drives.values.allSatisfy {
            (10...8192).contains($0.utf8.count) && $0.utf8.allSatisfy { (32...126).contains($0) }
        }
    }
}

/// In-memory access for synchronous player callbacks. Neither local Keychain slots nor
/// exportable preferences, plugin configuration files or subscription JSON receive these values.
public final class CloudTVScope: @unchecked Sendable {
    public static let shared = CloudTVScope()
    public static let prefix = "cloudtv-managed:"
    @TaskLocal static var playbackSubscription: String = ""
    private let lock = NSLock()
    private var member: String?
    private var expiredLogin = false
    public var loginExpired: Bool {
        lock.lock(); defer { lock.unlock() }
        return expiredLogin
    }
    private var generation: UInt64 = 0
    // Site revisions can repeat between accounts and even after restoring a backup.
    private var ratingGeneration: UInt64 = 0
    public var ratingRevision: UInt64 { lock.lock(); defer { lock.unlock() }; return ratingGeneration }
    var ratingSnapshot: (UInt64, CloudTVMetadata?) {
        lock.lock(); defer { lock.unlock() }
        return (ratingGeneration, metadata)
    }

    private func invalidateRatingsLocked() {
        ratingGeneration &+= 1
        DispatchQueue.main.async {
            NotificationCenter.default.post(name: .cloudTVRatingsChanged, object: nil)
        }
    }

    private var driveGeneration: UInt64 = 0
    public var driveRevision: UInt64 { lock.lock(); defer { lock.unlock() }; return driveGeneration }

    private func invalidateDrivesLocked() {
        driveGeneration &+= 1
        DispatchQueue.main.async {
            NotificationCenter.default.post(name: .cloudTVDrivesChanged, object: nil)
        }
    }

    func localDrivesChanged() {
        lock.lock(); defer { lock.unlock() }
        invalidateDrivesLocked()
    }
    var sessionRevision: UInt64 { lock.lock(); defer { lock.unlock() }; return generation }
    var favoriteSession: (String?, UInt64) {
        lock.lock(); defer { lock.unlock() }
        return (member, generation)
    }
    private var bindings = [String:String]()
    private var linkedFavorites = Set<String>()

    func hasLinkedFavorite(site: String, vod: String) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return linkedFavorites.contains(site + "\n" + vod)
    }
    private var metadata: CloudTVMetadata?
    private var drives = [String:String]()
    public var owner: String? { lock.lock(); defer { lock.unlock() }; return member }
    public var profile: CloudTVMetadata? { lock.lock(); defer { lock.unlock() }; return metadata }
    var language: String {
        IOSStorageManager.shared.isPrivateSpaceActive ? "zh-CN" : (profile?.tmdb.language ?? "zh-CN")
    }
    public var driveCount: Int { lock.lock(); defer { lock.unlock() }; return drives.count }

    func activate(_ id: String?, expired: Bool = false) {
        lock.lock(); defer { lock.unlock() }
        if member != id { bindings.removeAll(); linkedFavorites.removeAll() }
        generation &+= 1
        invalidateDrivesLocked()
        member = id
        expiredLogin = id == nil && expired
        metadata = nil
        invalidateRatingsLocked()
        drives = [:]
    }

    func apply(_ value: CloudTVMetadata?, owner: String) {
        lock.lock(); defer { lock.unlock() }
        guard member == owner, metadata != value else { return }
        metadata = value
        invalidateRatingsLocked()
    }

    func apply(drives: [String:String], owner: String) {
        lock.lock(); defer { lock.unlock() }
        guard member == owner, self.drives != drives else { return }
        self.drives = drives
        invalidateDrivesLocked()
    }

    public var updateIdentity: CloudTVUpdateIdentity {
        lock.lock(); defer { lock.unlock() }
        return CloudTVUpdateIdentity(owner: member, generation: generation)
    }
    func publish(_ entities: [CloudTVEntity], owner: String) {
        var next = [String:String]()
        var aliases = [String:Set<String>]()
        var scoped = Set<String>()
        let selected = Set(entities.filter { $0.kind == "favorite" && !$0.deleted && $0.value != nil }.map(\.key))
        for row in entities where row.kind == "source" && !row.deleted {
            guard let value = row.value, let line = value.lineId, let vod = value.vodId else { continue }
            let id = CmsSite.canonicalScopedKey(rawKey:"ct_" + line, subscriptionId:Self.prefix + owner) + "\n" + vod
            if value.activeBinding, let media = value.mediaId {
                aliases[media, default: []].insert(id)
                if (value.scope?.kind ?? "whole") != "whole" { scoped.insert(media) }
            }
            // An alternate cut or disputed range on the same source also makes a silent swap ambiguous.
            guard value.unchangedTimeline, value.matchType == "confirmed" || value.matchType == "verified",
                  let media = value.mediaId, next[id] == nil else { next[id] = ""; continue }
            next[id] = media
        }
        lock.lock(); defer { lock.unlock() }
        if member == owner {
            bindings = next
            linkedFavorites = Set(selected.flatMap { media -> Set<String> in
                guard let keys = aliases[media], keys.count > 1 || scoped.contains(media) else { return [] }
                return keys
            })
        }
    }

    public func sameEdition(_ site: String, _ vod: String, as other: String, _ candidate: String) -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard member != nil, let media = bindings[site + "\n" + vod], !media.isEmpty else { return false }
        return bindings[other + "\n" + candidate] == media
    }

    public func accepts(_ subscription: String) -> Bool {
        guard subscription.hasPrefix(Self.prefix) else { return true }
        return owner.map { subscription == Self.prefix + $0 } ?? false
    }

    public func acceptsSite(_ site: String) -> Bool {
        guard let ref = CmsSite.parseScopedKey(site) else { return true }
        return accepts(ref.subscriptionId)
    }

    public func credential(_ provider: String, subscription: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        guard let member, subscription == Self.prefix + member else { return nil }
        return drives[CloudTVDrives.names[provider] ?? provider]
    }

    public func currentKey(_ raw: String, owner: String) -> String {
        let aliases = UserDefaults.standard.dictionary(forKey: "cloudtv.aliases." + owner)
        return aliases?[raw] as? String ?? raw
    }
}

public struct CloudTVDevice: Decodable, Sendable {
    public let id: String
    public let kind: String
    public let last_seen: Int64
    public let revoked: Int
}

public extension Notification.Name {
    static let cloudTVSessionChanged = Notification.Name("cloudtv.session.changed")
    static let cloudTVLibraryChanged = Notification.Name("cloudtv.library.changed")
}

public extension Notification.Name {
    static let cloudTVRatingsChanged = Notification.Name("Marco.CloudTV.RatingsChanged")
    static let cloudTVDrivesChanged = Notification.Name("Marco.CloudTV.DrivesChanged")
}
