import Foundation

/// Mapping format 1. The mobile record stores the upstream label. The server
/// stores the canonical coordinate, which can refer to another season or numbering.
struct CloudTVRange: Codable, Sendable {
    let kind: String
    let season: Int?
    let from: Int?
    let to: Int?

    enum CodingKeys: CodingKey { case kind, season, from, to }
    init(from decoder: Decoder) throws {
        let data = try decoder.container(keyedBy:CodingKeys.self)
        kind = try data.decode(String.self,forKey:.kind)
        season = try data.decodeIfPresent(Int.self,forKey:.season)
        func number(_ key: CodingKeys) -> Int? {
            if let n = try? data.decode(Int.self,forKey:key) { return n }
            if let raw = try? data.decode(String.self,forKey:key) { return Int(raw) }
            return nil
        }
        from = number(.from)
        to = number(.to)
    }

    func accepts(_ value: String) -> Bool {
        switch kind {
        case "whole": return true
        case "season":
            guard value.first == "s", let season else { return false }
            return Int(value.dropFirst().prefix(while: { $0.isNumber })) == season
        case "absolute":
            guard let from, let to, let number = Int(value.hasPrefix("ep-") ? String(value.dropFirst(3)) : value) else { return false }
            return from <= number && number <= to
        case "date":
            guard let from, let to, let day = Int(value.drop(while:{ $0 == "d" }).prefix(8)) else { return false }
            return from <= day && day <= to
        default: return false
        }
    }
}

struct CloudTVMapping: Codable, Sendable {
    struct Segment: Codable, Sendable {
        let from: Int
        let to: Int
        let season: Int
        let first: Int
        var valid: Bool {
            from >= 1 && from <= to && to <= 1_000_000 && (1...999).contains(season) && (1...1_000_000).contains(first)
        }
    }
    struct Exception: Codable, Sendable { let from: String; let to: String }
    let formatVersion: Int
    let mode: String
    let segments: [Segment]
    let exceptions: [Exception]

    static let identity = CloudTVMapping(formatVersion:1,mode:"identity",segments:[],exceptions:[])

    var unmodified: Bool {
        formatVersion == 1 && mode == "identity" && segments.isEmpty && exceptions.isEmpty
    }

    func canonical(_ label: String) -> String? {
        guard formatVersion == 1, segments.count <= 8, exceptions.count <= 16 else { return nil }
        let ordinal = label.hasPrefix("ep-") ? String(label.dropFirst(3)) : label
        let exceptions = self.exceptions.filter { $0.from == label || $0.from == ordinal }
        if !exceptions.isEmpty { return exceptions.count == 1 ? exceptions[0].to : nil }
        guard !self.exceptions.contains(where:{ $0.to == label }) else { return nil }
        if mode == "identity" { return label }
        guard mode == "linear", let number = Int(ordinal) else { return nil }
        let matches = segments.filter { $0.valid && $0.from <= number && number <= $0.to }
        guard matches.count == 1, let part = matches.first else { return nil }
        return "s\(part.season)-e\(part.first + number - part.from)"
    }

    func local(_ episode: String) -> String? {
        guard formatVersion == 1 else { return nil }
        if let item = exceptions.first(where:{ $0.to == episode }) {
            guard let local = CloudTVEpisode.key(item.from), canonical(local) == episode else { return nil }
            return local
        }
        if mode == "identity" { return canonical(episode) == episode ? episode : nil }
        guard mode == "linear", episode.first == "s" else { return nil }
        let parts = String(episode.dropFirst()).components(separatedBy:"-e")
        guard parts.count == 2, let season = Int(parts[0]), let n = Int(parts[1]) else { return nil }
        let matches = segments.filter {
            $0.valid && $0.season == season && $0.first <= n && n <= $0.first + ($0.to - $0.from)
        }
        guard matches.count == 1, let part = matches.first else { return nil }
        let label = "ep-\(part.from + n - part.first)"
        return canonical(label) == episode ? label : nil
    }
}

extension CloudTVEntity.Value {
    var activeBinding: Bool { editionId == "main" && (status == nil || status == "active") }
    var unchangedTimeline: Bool {
        activeBinding && (scope?.kind ?? "whole") == "whole" && (mapping ?? .identity).unmodified
    }
    func canonical(_ key: String) -> String? {
        guard activeBinding, scope?.accepts(key) != false else { return nil }
        return (mapping ?? .identity).canonical(key)
    }
    func local(_ episode: String) -> String? {
        guard activeBinding, let key = (mapping ?? .identity).local(episode), scope?.accepts(key) != false else { return nil }
        return key
    }
}
