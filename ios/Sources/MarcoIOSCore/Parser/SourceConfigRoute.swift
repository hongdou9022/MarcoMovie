// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Configuration items are commands belonging to their source. Drive names
/// in labels, help text and URLs are not instructions to open the app wallet.
public enum SourceConfigRoute: Equatable, Sendable {
    case nativeLogin(NetdiskProvider)
    case category(String)
    case web(URL)
    case dialog(String)
    case action(String)
    case options
    case detail
    case info

    public static func webURL(_ raw: String) -> URL? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.contains(where: { $0.isWhitespace }),
              let url = URL(string: value), let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              url.host?.isEmpty == false, url.user == nil, url.password == nil else { return nil }
        return url
    }

    public static func panel(in site: CmsSite) -> URL? {
        guard site.isConfigCenterSite else { return nil }
        // Only explicit panel links. An arbitrary ext can be code or an API.
        if let url = webURL(site.ext),
           ["config", "settings", "admin", "config.html", "index.html", "settings.html"].contains(url.lastPathComponent.lowercased()) {
            return url
        }
        guard let fields = try? JSONSerialization.jsonObject(with: Data(site.ext.utf8)) as? [String: Any]
        else { return nil }
        for key in ["configUrl", "config_url", "configCenterUrl", "configPage", "settingsUrl", "webConfig"] {
            if let text = fields[key] as? String, let url = webURL(text) { return url }
        }
        return nil
    }

    public static func resolve(_ item: CmsVideo) -> SourceConfigRoute {
        let id = item.id.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = id.lowercased()
        let tag = item.tag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let isAction = lower.hasPrefix("action://")
        let prefix = isAction ? "action://" : (lower.hasPrefix("config://") ? "config://" : "")
        let value = String(id.dropFirst(prefix.count))
        let command = !prefix.isEmpty && !value.lowercased().hasPrefix("http") && !value.hasPrefix("{")
            ? (value.removingPercentEncoding ?? value) : value
        if command.hasPrefix("{"),
           let dict = try? JSONSerialization.jsonObject(with: Data(command.utf8)) as? [String: Any] {
            let type = (dict["type"] as? String)?.lowercased() ?? ""
            if ["url", "web", "browser", "link"].contains(type),
               let raw = dict["url"] as? String, let url = webURL(raw) { return .web(url) }
            if ["actionId", "type", "option", "button", "buttons", "msg"].contains(where: { dict[$0] != nil }) {
                return .dialog(command)
            }
        }
        if !id.isEmpty && (item.isBrowsableFolderItem || ["dir", "directory", "category"].contains(tag)) {
            return .category(id)
        }
        if let url = webURL(command) { return .web(url) }
        if item.lines.contains(where: { !$0.episodes.isEmpty }) { return .options }
        if !command.isEmpty && (isAction || tag == "action") { return .action(command) }
        if let url = webURL(item.description) { return .web(url) }
        if lower.hasPrefix("netdisk_qr:"), let drive = NetdiskProvider.fromKey(String(lower.dropFirst("netdisk_qr:".count))) {
            return .nativeLogin(drive)
        }
        return id.isEmpty ? .info : .detail
    }

    public static func sameSite(_ a: CmsSite, _ b: CmsSite) -> Bool {
        a.key == b.key && a.subscriptionId == b.subscriptionId && a.isEffectivelyPrivate == b.isEffectivelyPrivate
    }
}
