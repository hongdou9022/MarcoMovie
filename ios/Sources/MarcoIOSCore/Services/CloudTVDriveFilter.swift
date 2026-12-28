// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Uses only listing evidence, before grouping and per-source result limits.
enum CloudTVDriveFilter {
    private typealias Drives = Set<NetdiskProvider>
    private static let anyDrive = Drives(NetdiskProvider.allCases)
    private static let labels: [(NetdiskProvider, NSRegularExpression)] = {
        let patterns: [(NetdiskProvider, String)] = [
            (.quark, "夸克|夸父|quark|kuake|qkpan|qk4k|(?<![a-z0-9])qk(?![a-z0-9])"),
            (.uc, "优汐|优视|優視|神马网盘|uctv|ucpan|ucdrive|uc4k|ucsearch|(?<![a-z0-9])uc(?![a-z0-9])"),
            (.baidu, "百度|百盘|摆渡|baidu|bdpan|bdwp"),
            (.ali, "阿里|阿狸|阿雲|阿盤|阿盘|alipan|aliyun|(?<![a-z0-9])ali(?![a-z0-9])"),
            (.drive115, numeric("115")),
            (.tianyi, "天翼|tianyi|" + numeric("189")),
            (.yidong, "移动云|移动网盘|移动原画|和彩云|" + numeric("139")),
            (.pan123, numeric("123")),
            (.xunlei, "迅雷|xunlei|thunder"),
            (.pikpak, "pikpak"),
            (.guangya, "光鸭|guangya")
        ]
        return patterns.map { ($0.0, try! NSRegularExpression(pattern: $0.1, options: .caseInsensitive)) }
    }()
    private static func numeric(_ key: String) -> String {
        "pan\(key)|(?<![a-z0-9])\(key)(?=pan|网盘|云|盘|原画|超清)"
    }
    private static let badges = try! NSRegularExpression(pattern: #"[【\[（(「┃|]([^】\]）)」┃|]{1,36})(?:[】\]）)」]|$)"#)
    private static let direct = try! NSRegularExpression(pattern: "直链|直连播放|秒播|免登|免授权|非网盘")
    private static let generic = try! NSRegularExpression(pattern: "网盘|云盘|盘搜|搜盘|四盘|多盘|盘源")
    private static let media = try! NSRegularExpression(
        pattern: #"^(?:(?:rtsps?|rtmp[ste]?|rtmfp|udp|rtp|mms|srt)://|https?://[^?#]*\.(?:m3u8|mp4|flv|mkv|ts|avi|mpd|mov|webm|m4v)(?:[?#|]|$))"#,
        options: .caseInsensitive)

    private static func matches(_ regex: NSRegularExpression, _ text: String) -> Bool {
        !text.isEmpty && regex.firstMatch(in: text, range: NSRange(location: 0, length: text.utf16.count)) != nil
    }

    private static func providers(_ label: String, source: Bool = true) -> Drives {
        if label.isEmpty { return [] }
        if source, let provider = NetdiskProvider.fromKey(label) { return [provider] }
        return Drives(labels.compactMap { matches($0.1, label) ? $0.0 : nil })
    }

    private static func share(_ value: String) -> Drives {
        guard value.contains("://") else { return [] }
        if let key = NetdiskShareResolver.detectDriveKey(for: value), let provider = NetdiskProvider.fromKey(key) {
            return [provider]
        }
        if value.hasPrefix("mmshare://") || value.hasPrefix("push://") {
            return providers(URLComponents(string: value)?.host ?? "")
        }
        return []
    }

    private static func sourceDrives(_ site: CmsSite) -> Drives {
        if matches(direct, site.name) || site.name.contains("直连") { return [] }
        let ids = providers(site.name).union(providers(site.sourceKey, source: false))
        if !ids.isEmpty { return ids }
        let api = site.api.lowercased()
        if api.hasPrefix("csp_") {
            var adapter = String(api.dropFirst(4))
            if adapter.hasSuffix("guard") { adapter.removeLast(5) }
            let named = providers(adapter)
            if !named.isEmpty { return named }
        }
        return site.isNetdiskSite || matches(generic, site.name) || api.contains("mogg") || api.contains("muou")
            || site.name.contains("玩偶") || site.name.contains("木偶") ? anyDrive : []
    }

    static func filter(_ videos: [CmsVideo], site: CmsSite, available: [String]) -> [CmsVideo] {
        guard !site.isExternalLibrarySite, !site.isEffectivelyPrivate,
              !["alist://", "emby://", "jellyfin://", "plex://"].contains(where: {
                  site.api.lowercased().hasPrefix($0)
              }) else { return videos }
        let configured = Drives(available.compactMap(NetdiskProvider.fromKey))
        if configured == anyDrive { return videos }
        let siteDrives = sourceDrives(site)
        func usable(_ drives: Drives) -> Bool { !configured.isDisjoint(with: drives) }
        return videos.filter { video in
            let id = share(video.id)
            if id.isEmpty && matches(media, video.id) { return true }
            var lines = Drives()
            for line in video.lines {
                var linked = Drives()
                for episode in line.episodes where episode.url.contains("://") {
                    let keys = share(episode.url)
                    if keys.isEmpty && matches(media, episode.url) { return true }
                    linked.formUnion(keys)
                }
                if linked.isEmpty {
                    if matches(direct, line.name) || matches(direct, line.id) { return true }
                    linked = providers(line.name).union(providers(line.id))
                    if linked.isEmpty, let key = line.netdiskDriveKey, let drive = NetdiskProvider.fromKey(key) {
                        linked.insert(drive)
                    }
                    if linked.isEmpty && (line.isNetdiskLine || matches(generic, line.name)) { linked = anyDrive }
                }
                lines.formUnion(linked)
                if usable(lines) { return true }
            }
            if !lines.isEmpty { return false }
            if !id.isEmpty { return usable(id) }
            if matches(direct, video.remarks) || matches(direct, video.searchPlayFrom) { return true }
            let from = video.searchPlayFrom.components(separatedBy: "$$$").reduce(into: Drives()) {
                $0.formUnion(providers($1))
            }
            if !from.isEmpty { return usable(from) }
            let hints = providers(video.remarks, source: false).union(providers(video.tag, source: false))
            if !hints.isEmpty { return usable(hints) }
            let title = video.title as NSString
            var marked = Drives()
            for badge in badges.matches(in: video.title, range: NSRange(location: 0, length: title.length)) {
                marked.formUnion(providers(title.substring(with: badge.range(at: 1))))
            }
            if !marked.isEmpty { return usable(marked) }
            if !siteDrives.isEmpty { return usable(siteDrives) }
            return !matches(generic, video.remarks) || !configured.isEmpty
        }
    }
}
