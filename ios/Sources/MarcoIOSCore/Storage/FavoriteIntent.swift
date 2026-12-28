// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import CryptoKit

public struct FavoriteIntent: Sendable {
    let site: String
    let video: CmsVideo
    let isPrivate: Bool
    let removeOnly: Bool
    let owner: String?
    let session: UInt64
    let space: UInt64
    let drive: UInt64?

    public struct Key: Hashable, Sendable {
        let site: String
        let id: String
        let isPrivate: Bool
        let session: UInt64
        let space: UInt64
        let drive: UInt64?
    }

    public var key: Key {
        Key(site: site, id: video.id, isPrivate: isPrivate, session: session, space: space, drive: drive)
    }
}

public enum FavoriteFailure: LocalizedError {
    case changed, invalid, ambiguous, unreadable, full(Int)
    public var errorDescription: String? {
        switch self {
        case .changed: return "账号、来源或收藏已变更，请刷新后重试。"
        case .invalid: return "影片标识无效，未更新收藏。"
        case .ambiguous: return "该片有多条记录，请在观影记录中核对来源和分季。"
        case .unreadable: return "未能确认收藏写入，请检查存储空间并重新打开收藏。"
        case .full(let limit): return "已达 \(limit) 条收藏上限，请先取消部分收藏。"
        }
    }
}

public struct FavoriteChoice: Equatable, Sendable {
    let media: String
    let revision: Int
    public let title: String
    public let selected: Bool
}

public enum FavoriteResult: Sendable {
    case saved(Bool)
    case choose([FavoriteChoice])
}

extension CloudTVLedger {
    /// A split card is not a single favorite. Resolve the actual media, including
    /// whole-site aliases of a split season, and preserve the picker watermark.
    func favoriteChoices(_ edit: CloudTVEdit) throws -> [FavoriteChoice] {
        let rows = sources(edit)
        guard !rows.isEmpty else { return [] }
        let active = rows.compactMap { row in row.value?.activeBinding == true ? row.value : nil }
        let media = Set(active.compactMap(\.mediaId))
        guard !media.isEmpty else { throw FavoriteFailure.ambiguous }
        let split = entities.values.contains { row in
            guard row.kind == "source", !row.deleted, let value = row.value,
                  let id = value.mediaId, media.contains(id) else { return false }
            return (value.scope?.kind ?? "whole") != "whole"
        }
        let hasAlias = entities.values.contains { row in
            guard row.kind == "source", !row.deleted, let value = row.value, value.activeBinding,
                  let id = value.mediaId, media.contains(id) else { return false }
            return value.lineId != edit.line || value.vodId != edit.vod
        }
        guard split || hasAlias || media.count > 1 else { return [] }
        guard let cursor else { throw FavoriteFailure.changed }
        return try media.sorted().map { id in
            guard let title = entities["media:" + id]?.value?.title else { throw FavoriteFailure.invalid }
            let scope = active.first(where: { $0.mediaId == id })?.scope
            let label: String
            if let season = scope?.season { label = "第 \(season) 季" }
            else if let from = scope?.from, let to = scope?.to { label = "\(from)–\(to)" }
            else { label = "版本 \(id.prefix(6))" }
            return FavoriteChoice(media: id, revision: cursor, title: title + " · " + label,
                                  selected: entities["favorite:" + id]?.value != nil)
        }
    }
}

extension ExternalMediaLibraryDispatcher {
    /// Only file references may be bookmarked. Never save a resolved stream or its headers.
    public static func favoriteFile(_ episode: CmsEpisode, site: String) -> PersonalCloudFile? {
        guard let file = parseCloudEpisodeUrl(episode.url, fallbackName: episode.name),
              CloudTVDriveAccess.provider(for: site) == file.provider, !file.id.isEmpty else { return nil }
        return file
    }

    public static func personalEpisode(_ file: PersonalCloudFile, fallbackDrive: String = "") -> CmsEpisode {
        func escaped(_ value: String) -> String {
            value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        }
        let drive = file.driveId.isEmpty ? fallbackDrive : file.driveId
        let url = "mmcloudlib://\(file.provider.rawValue)/\(escaped(file.id))?name=\(escaped(file.name))"
            + "&driveId=\(escaped(drive))&path=\(escaped(file.path))&pickCode=\(escaped(file.pickCode))"
        return CmsEpisode(name: cleanMediaTitle(file.name), url: url, originalFileName: file.name,
                          directoryPath: file.path, containerHint: (file.name as NSString).pathExtension.lowercased())
    }
}

extension FavoriteIntent {
    private var bookmarkAccount: String {
        let digest = SHA256.hash(data: Data((site + "\n" + video.id).utf8))
        let suffix = digest.map { String(format: "%02x", $0) }.joined()
        return (isPrivate ? "private." : "") + "favorite.file." + suffix
    }

    var isDriveFile: Bool {
        drive != nil && CloudTVDriveAccess.provider(for: site) != nil
    }

    func saveFileReference(in storage: IOSStorageManager) throws {
        guard isDriveFile else { return }
        guard let episode = video.lines.first?.episodes.first,
              let file = ExternalMediaLibraryDispatcher.favoriteFile(episode, site: site),
              file.id == video.id else { throw FavoriteFailure.invalid }
        try storage.keychain.setData(JSONEncoder().encode(file), forAccount: bookmarkAccount)
    }

    func clearFileReference(in storage: IOSStorageManager) {
        if isDriveFile { try? storage.keychain.removeData(forAccount: bookmarkAccount) }
    }

    public func readFileReference(in storage: IOSStorageManager) throws -> PersonalCloudFile {
        guard isDriveFile, storage.isCurrentFavorite(self), try storage.favoriteSelected(self),
              let data = try storage.keychain.data(forAccount: bookmarkAccount),
              let file = try? JSONDecoder().decode(PersonalCloudFile.self, from: data),
              file.id == video.id, CloudTVDriveAccess.provider(for: site) == file.provider,
              !file.isDir, storage.isCurrentFavorite(self) else { throw FavoriteFailure.invalid }
        return file
    }
}
