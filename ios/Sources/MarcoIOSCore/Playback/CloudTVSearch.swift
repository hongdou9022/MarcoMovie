// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import CryptoKit

/// Capture this before dispatch. Returning to the same account or interface
/// does not make an earlier response current again.
public struct CloudTVSearchContext: Hashable, Sendable {
    let session: UInt64
    let drives: UInt64
    let generation: UInt64
    public init() {
        session = CloudTVScope.shared.sessionRevision
        drives = CloudTVScope.shared.driveRevision
        generation = NetworkPathTransitionCoordinator.shared.networkGeneration
    }
    public var current: Bool { self == Self() }
    public func accepts(_ site: CmsSite) -> Bool {
        current && site.supported && !site.isEffectivelyPrivate
            && site.subscriptionId.hasPrefix(CloudTVScope.prefix)
            && CloudTVScope.shared.accepts(site.subscriptionId)
    }
}

/// Owned by the search screen. Results and keywords never enter the statistics store.
public struct CloudTVSearchCache {
    private struct Key: Hashable {
        let site: CmsSite
        let query: String
    }
    private struct Entry {
        let videos: [CmsVideo]
        let time: TimeInterval
    }
    private var context: CloudTVSearchContext?
    private var entries: [Key:Entry] = [:]
    public init() {}

    public mutating func result(_ site: CmsSite, query: String, in scope: CloudTVSearchContext,
                                now: TimeInterval = ProcessInfo.processInfo.systemUptime) -> [CmsVideo]? {
        guard scope.accepts(site), scope == context else { return nil }
        let key = Key(site: site, query: query)
        guard let row = entries[key] else { return nil }
        guard (0..<180).contains(now - row.time) else { entries[key] = nil; return nil }
        return row.videos
    }

    public mutating func store(_ videos: [CmsVideo], site: CmsSite, query: String, delay: Int,
                               in scope: CloudTVSearchContext, now: TimeInterval = ProcessInfo.processInfo.systemUptime) {
        guard scope.accepts(site), delay >= 0, !query.isEmpty, !videos.isEmpty, videos.count <= 200,
              videos.contains(where: { !$0.id.isEmpty && !$0.title.isEmpty }) else { return }
        if context != scope { entries.removeAll(); context = scope }
        let key = Key(site: site, query: query)
        if entries[key] == nil, entries.count >= 256,
           let oldest = entries.min(by: { $0.value.time < $1.value.time })?.key { entries[oldest] = nil }
        entries[key] = Entry(videos: videos, time: now)
    }
}

public actor CloudTVSearchStats {
    public static let shared = CloudTVSearchStats()
    public enum Outcome: Sendable { case hit, empty, failure, timeout }

    public struct Counts: Codable, Sendable {
        public private(set) var hits = 0
        public private(set) var empty = 0
        public private(set) var failures = 0
        public private(set) var timeouts = 0
        public var successful: Int { hits + empty }
        public var total: Int { successful + failures + timeouts }
        public var meanMs: Int? { successful == 0 ? nil : elapsed / successful }
        private var elapsed = 0
        fileprivate var revision = UUID()
        fileprivate var updated = Date()
        mutating func add(_ outcome: Outcome, delay: Int) {
            switch outcome {
            case .hit: hits += 1
            case .empty: empty += 1
            case .failure: failures += 1
            case .timeout: timeouts += 1
            }
            if outcome == .hit || outcome == .empty { elapsed += max(0, delay) }
            revision = UUID()
            updated = Date()
        }
    }

    private let suite: String
    private lazy var defaults = UserDefaults(suiteName: suite) ?? .standard
    private let prefix = "source."
    private var count: Int?
    init(suite: String = "com.cloud.movie.search.stats") {
        self.suite = suite
    }

    private func key(_ site: CmsSite, context: CloudTVSearchContext, network: String) -> String? {
        guard context.accepts(site), !network.isEmpty else { return nil }
        let bytes = Data((site.subscriptionId + "\n" + site.key + "\n" + network).utf8)
        return prefix + SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
    }

    private func read(_ key: String) -> Counts? {
        guard let data = defaults.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(Counts.self, from: data)
    }

    public func record(_ outcome: Outcome, delay: Int, site: CmsSite, context: CloudTVSearchContext) {
        let network = CloudTVRoutes.network
        guard delay >= 0, let id = key(site, context: context, network: network) else { return }
        let previous = read(id)
        var next = previous ?? Counts()
        next.add(outcome, delay: delay)
        guard let data = try? JSONEncoder().encode(next), context.current else { return }
        if previous == nil {
            if count == nil { count = defaults.dictionaryRepresentation().keys.filter { $0.hasPrefix(prefix) }.count }
            if (count ?? 0) >= 4096 {
                let oldest = defaults.dictionaryRepresentation().keys.filter { $0.hasPrefix(prefix) }
                    .map { ($0, read($0)?.updated ?? .distantPast) }.sorted { $0.1 < $1.1 }.prefix(128)
                for row in oldest { defaults.removeObject(forKey: row.0) }
                count = (count ?? 0) - oldest.count
            }
            count = (count ?? 0) + 1
        }
        defaults.set(data, forKey: id)
        if outcome == .hit {
            CloudTVRoutes.record(.search, site: site, delay: delay, network: network)
        }
    }

    public struct Row: Sendable {
        public let site: CmsSite
        public let counts: Counts?
        public let route: CloudTVRoutes.Summary?
        public let context: CloudTVSearchContext
        fileprivate let key: String
    }

    public func rows(_ sites: [CmsSite], context: CloudTVSearchContext) -> [Row] {
        let network = CloudTVRoutes.network
        return sites.compactMap { site in
            guard let id = key(site, context: context, network: network) else { return nil }
            return Row(site: site, counts: read(id), route: CloudTVRoutes.summary(site), context: context, key: id)
        }
    }

    public func reset(_ row: Row) -> Bool {
        guard let revision = row.counts?.revision,
              key(row.site, context: row.context, network: CloudTVRoutes.network) == row.key,
              read(row.key)?.revision == revision else { return false }
        defaults.removeObject(forKey: row.key)
        count = nil
        return true
    }
}
