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

    func canonical(_ label: String, season: Int? = nil) -> String? {
        guard formatVersion == 1, segments.count <= 8, exceptions.count <= 16 else { return nil }
        let origin = CloudTVEpisode.key(label) ?? label
        let exceptions = self.exceptions.filter { (CloudTVEpisode.key($0.from) ?? $0.from) == origin }
        let n: Int?
        if let season {
            let parts = origin.components(separatedBy:"-e")
            guard parts.count == 2, parts.first == String(format:"s%02d",season) else { return nil }
            n = Int(parts[1])
        } else { n = origin.hasPrefix("ep-") ? Int(origin.dropFirst(3)) : Int(origin) }
        let matches = segments.filter { part in
            guard let n else { return false }
            return part.valid && part.from <= n && n <= part.to && (season == nil || part.season == season)
        }
        if !exceptions.isEmpty { return matches.isEmpty && exceptions.count == 1 ? exceptions[0].to : nil }
        guard !self.exceptions.contains(where:{ $0.to == origin }) else { return nil }
        if ["identity","date","range","special"].contains(mode) { return origin }
        guard mode == "linear", let number = n, matches.count == 1, let part = matches.first else { return nil }
        return String(format:"s%02d-e%03d",part.season,part.first + number - part.from)
    }

    func local(_ episode: String, season: Int? = nil) -> String? {
        guard formatVersion == 1 else { return nil }
        if let item = exceptions.first(where:{ $0.to == episode }) {
            guard let local = CloudTVEpisode.key(item.from), canonical(local,season:season) == episode else { return nil }
            return local
        }
        let normalized = CloudTVEpisode.key(episode) ?? episode
        if ["identity","date","range","special"].contains(mode) {
            return canonical(normalized,season:season) == normalized ? normalized : nil
        }
        guard mode == "linear", normalized.first == "s" else { return nil }
        let parts = String(normalized.dropFirst()).components(separatedBy:"-e")
        guard parts.count == 2, let s = Int(parts[0]), let n = Int(parts[1]) else { return nil }
        let matches = segments.filter {
            $0.valid && $0.season == s && $0.first <= n && n <= $0.first + ($0.to - $0.from)
        }
        guard matches.count == 1, let part = matches.first else { return nil }
        let number = part.from + n - part.first
        let label = season.map { String(format:"s%02d-e%03d",$0,number) } ?? "ep-\(number)"
        return canonical(label,season:season) == normalized ? label : nil
    }
}

extension CloudTVEntity.Value {
    var activeBinding: Bool { editionId != nil && (status == nil || status == "active") }
    var unchangedTimeline: Bool {
        activeBinding && editionId == "main" && (scope?.kind ?? "whole") == "whole" && (mapping ?? .identity).unmodified
    }
    func canonical(_ key: String) -> String? {
        guard activeBinding, scope?.accepts(key) != false else { return nil }
        return (mapping ?? .identity).canonical(key,season:scope?.season)
    }
    func local(_ episode: String) -> String? {
        guard activeBinding, let key = (mapping ?? .identity).local(episode,season:scope?.season),
              scope?.accepts(key) != false else { return nil }
        return key
    }
}
