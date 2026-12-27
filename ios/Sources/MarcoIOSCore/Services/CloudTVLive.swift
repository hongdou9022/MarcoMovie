import Foundation
import CryptoKit

/// A synthetic directory is a cache identity only. Never send its URL to a player or HTTP client.
public struct CloudTVLiveSet: Sendable {
    public let members: [LiveSource]
    public let directory: LiveSource

    public init?(_ sources: [LiveSource], owner: String?) {
        guard let owner, !owner.isEmpty else { return nil }
        let subscription = CloudTVScope.prefix + owner
        var keys = Set<String>()
        let selected = sources.filter {
            $0.subscriptionId == subscription && !$0.isEffectivelyPrivate &&
            LiveDirectoryRecovery.key($0).map { keys.insert($0).inserted } == true
        }.prefix(6)
        guard selected.count > 1 else { return nil }
        members = Array(selected)
        let signature = selected.compactMap { LiveDirectoryRecovery.key($0) }.joined()
        directory = LiveSource(name: "网站聚合（\(selected.count) 源）", url: "cloudtv-group:" + signature,
                               group: "", subscriptionId: subscription)
    }

    /// Keep configuration order even if a later playlist finishes first.
    func combine(_ parts: [Int: ParsedLivePlaylist]) -> ParsedLivePlaylist {
        var result = ParsedLivePlaylist()
        for (index, source) in members.enumerated() {
            guard let list = parts[index] else { continue }
            result.groups += LiveChannelOrganizer.organize(list.groups, autoCategorize: false,
                                                           mergeDuplicates: false, logoTemplate: source.logoTemplate ?? "")
            for url in [source.epg ?? ""] + list.epgUrls where !url.isEmpty && !result.epgUrls.contains(url) {
                result.epgUrls.append(url)
            }
        }
        return result
    }

    public func fetch(client: CmsClient) async throws -> (playlist: ParsedLivePlaylist, missing: Int) {
        let parts = await withTaskGroup(of: (Int, ParsedLivePlaylist?).self) { group in
            for (index, source) in members.enumerated() {
                group.addTask {
                    guard !Task.isCancelled, CloudTVScope.shared.accepts(source.subscriptionId) else { return (index, nil) }
                    return (index, try? await client.fetchLivePlaylistWithMetadata(source: source))
                }
            }
            var complete = [Int: ParsedLivePlaylist]()
            for await (index, value) in group {
                if let value, value.groups.contains(where: { !$0.channels.isEmpty }) { complete[index] = value }
            }
            return complete
        }
        try Task.checkCancellation()
        guard CloudTVScope.shared.accepts(directory.subscriptionId) else { throw CloudTVError.accountChanged }
        return (combine(parts), members.count - parts.count)
    }
}

/// Persist fingerprints only, including the exact directory and stream headers.
public struct CloudTVLiveBookmark: Codable, Sendable {
    private let sourceKey: String
    private let channelKey: String
    private let lineKey: String

    private static func digest(_ fields: [String]) -> String {
        let data = (try? JSONEncoder().encode(fields)) ?? Data()
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
    private static func key(_ channel: LiveChannel) -> String {
        digest([channel.group, channel.name, channel.tvgId])
    }
    private static func key(_ line: CmsEpisode) -> String {
        digest([line.url] + line.headers.keys.sorted().flatMap { [$0, line.headers[$0] ?? ""] })
    }

    public init?(source: LiveSource, channel: LiveChannel, index: Int) {
        guard !source.isEffectivelyPrivate, source.subscriptionId.hasPrefix(CloudTVScope.prefix),
              let key = LiveDirectoryRecovery.key(source), channel.episodes.indices.contains(index) else { return nil }
        sourceKey = key
        channelKey = Self.key(channel)
        lineKey = Self.key(channel.episodes[index])
    }
    public func matches(_ source: LiveSource) -> Bool { LiveDirectoryRecovery.key(source) == sourceKey }
    public func resolve(in groups: [LiveGroup]) -> LiveChannel? {
        let candidates = groups.flatMap(\.channels).filter { Self.key($0) == channelKey }
        return candidates.count == 1 ? candidates.first : nil
    }
    public func line(in channel: LiveChannel) -> Int? {
        guard Self.key(channel) == channelKey else { return nil }
        let lines = channel.episodes
        let indices = lines.indices.filter { Self.key(lines[$0]) == lineKey }
        return indices.count == 1 ? indices.first : nil
    }
    public func save(source: LiveSource) {
        guard matches(source), CloudTVScope.shared.accepts(source.subscriptionId),
              let encoded = try? JSONEncoder().encode(self) else { return }
        UserDefaults.standard.set(encoded, forKey: "cloudtv.live.resume." + source.subscriptionId)
    }
    public static func read(owner: String?) -> Self? {
        guard let owner, CloudTVScope.shared.owner == owner,
              let data = UserDefaults.standard.data(forKey: "cloudtv.live.resume." + CloudTVScope.prefix + owner) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: data)
    }
}

public enum CloudTVLiveEmpty: Equatable, Sendable {
    case guest, expired, member, manual, loading, failed, filtered

    public static func resolve(privateSpace: Bool, owner: String?, expired: Bool,
                               sources: Bool, loading: Bool, failed: Bool) -> Self {
        if sources { return loading ? .loading : (failed ? .failed : .filtered) }
        if privateSpace { return .manual }
        if owner != nil { return .member }
        return expired ? .expired : .guest
    }

    public var message: String {
        switch self {
        case .guest: return "暂无直播源。登录后可获取网站直播，也可以在右上角添加自己的 M3U 或 TXT。"
        case .expired: return "CloudTV 登录已失效，请重新登录以获取网站直播。"
        case .member: return "当前账号暂无可用直播源。可刷新网站线路，或在右上角添加自己的直播源。"
        case .manual: return "隐私空间暂无直播源。可添加自己的 M3U 或 TXT。"
        case .loading: return "正在加载直播频道…"
        case .failed: return "直播列表加载失败，请检查网络或切换直播源。"
        case .filtered: return "当前直播源暂无可见频道。可切换直播源、重新测速或取消隐藏失效频道。"
        }
    }
    public var action: String? {
        switch self {
        case .guest: return "登录 CloudTV"
        case .expired: return "重新登录"
        case .member: return "账号与网站线路"
        case .manual, .filtered: return "管理直播源"
        case .failed: return "重新加载"
        case .loading: return nil
        }
    }
}
