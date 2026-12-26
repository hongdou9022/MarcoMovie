import CryptoKit
import Foundation

enum LiveIntegrity {
    static func complete(_ response: HTTPURLResponse, bytes: Int) -> Bool {
        guard response.statusCode == 200, response.value(forHTTPHeaderField:"Content-Range") == nil else { return false }
        // URLSession hands us decoded data. A compressed response's Content-Length is the wire size.
        let encoding = response.value(forHTTPHeaderField:"Content-Encoding")?.lowercased() ?? "identity"
        guard encoding == "identity", let length = response.value(forHTTPHeaderField:"Content-Length") else { return true }
        return Int(length) == bytes
    }

    static func epg(_ original: URLRequest, session: URLSession) async throws -> Data {
        let deadline = ProcessInfo.processInfo.systemUptime + original.timeoutInterval
        var request = original
        for attempt in 0...1 {
            try Task.checkCancellation()
            let remaining = deadline - ProcessInfo.processInfo.systemUptime
            guard remaining > 0 else { break }
            request.timeoutInterval = remaining
            if attempt == 1 { request.setValue("identity", forHTTPHeaderField:"Accept-Encoding") }
            do {
                let (bytes,response) = try await session.marcoData(for:request)
                guard let http = response as? HTTPURLResponse else { break }
                if complete(http,bytes:bytes.count) { return bytes }
                if http.statusCode != 200 && http.statusCode != 206 { break }
            } catch let error as URLError where attempt == 0 && error.code == .networkConnectionLost {
                continue
            }
        }
        throw MarcoError.networkFailure("节目单传输不完整")
    }
}

/// Only complete, account-scoped directories are eligible for recovery. Reads never extend their age.
public actor LiveDirectoryRecovery {
    public static let shared = LiveDirectoryRecovery()
    private struct Entry: Codable {
        let date: Date
        let playlist: ParsedLivePlaylist
    }
    private var recent = [String:Entry]()
    private let folder: URL?

    init(folder: URL? = FileManager.default.urls(for:.cachesDirectory, in:.userDomainMask).first?
        .appendingPathComponent("LiveDirectories",isDirectory:true)) {
        self.folder = folder
    }

    static func key(_ source: LiveSource) -> String? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let bytes = try? encoder.encode(source) else { return nil }
        return SHA256.hash(data:bytes).map { String(format:"%02x",$0) }.joined()
    }

    public func save(_ playlist: ParsedLivePlaylist, for source: LiveSource, now: Date = Date()) {
        guard !Task.isCancelled, CloudTVScope.shared.accepts(source.subscriptionId),
              !source.isEffectivelyPrivate, !playlist.groups.isEmpty, let key = Self.key(source) else { return }
        let entry = Entry(date:now,playlist:playlist)
        recent[key] = entry
        if recent.count > 6, let first = recent.min(by:{ $0.value.date < $1.value.date })?.key {
            recent.removeValue(forKey:first)
        }
        guard let folder, source.subscriptionId.hasPrefix(CloudTVScope.prefix),
              let data = try? JSONEncoder().encode(entry), data.count <= 12 * 1024 * 1024 else { return }
        try? FileManager.default.createDirectory(at:folder,withIntermediateDirectories:true)
        var options: Data.WritingOptions = .atomic
        #if os(iOS)
        options.insert(.completeFileProtection)
        #endif
        try? data.write(to:folder.appendingPathComponent(key),options:options)
        let files = (try? FileManager.default.contentsOfDirectory(at:folder, includingPropertiesForKeys:[.contentModificationDateKey])) ?? []
        let dated = files.compactMap { url -> (URL,Date)? in
            guard url.lastPathComponent.range(of:"^[0-9a-f]{64}$", options:.regularExpression) != nil,
                  let date = try? url.resourceValues(forKeys:[.contentModificationDateKey]).contentModificationDate else { return nil }
            return (url,date)
        }.sorted { $0.1 > $1.1 }
        for (index,file) in dated.enumerated() where index >= 12 || now.timeIntervalSince(file.1) > 604800 {
            try? FileManager.default.removeItem(at:file.0)
        }
    }

    public func fallback(for source: LiveSource, now: Date = Date()) -> ParsedLivePlaylist? {
        guard !Task.isCancelled, !source.isEffectivelyPrivate, CloudTVScope.shared.accepts(source.subscriptionId),
              let key = Self.key(source) else { return nil }
        if let mem = recent[key], (0...1800).contains(now.timeIntervalSince(mem.date)) { return mem.playlist }
        guard let folder, source.subscriptionId.hasPrefix(CloudTVScope.prefix),
              let data = try? Data(contentsOf:folder.appendingPathComponent(key)),
              let entry = try? JSONDecoder().decode(Entry.self,from:data),
              (0...604800).contains(now.timeIntervalSince(entry.date)) else { return nil }
        return entry.playlist
    }
}
