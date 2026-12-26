import Foundation

public struct CloudTVSourcePart: Sendable {
    public let media: String
    public let range: String
    public init(media: String, range: String) { self.media = media; self.range = range }
}

enum CloudTVSourceRules {
    typealias Value = CloudTVEntity.Value
    typealias Object = [String:Any]

    static func compatible(_ origin: Value, _ target: Value, edition: String) -> Bool {
        if edition != "main" {
            let a = origin.profile?.editions?.first { $0.editionId == edition }
            let b = target.profile?.editions?.first { $0.editionId == edition }
            guard let a, a.kind == b?.kind else { return false }
        }
        let left = origin.mediaType ?? "other", right = target.mediaType ?? "other"
        guard left == right || left == "other" || right == "other" else { return false }
        for name in ["tmdb","imdb","douban"] {
            guard origin.profile?.idProvenance?[name]?.type == "series",
                  target.profile?.idProvenance?[name]?.type == "series",
                  let a = origin.externalIds?[name], let b = target.externalIds?[name] else { continue }
            if a != b { return false }
        }
        return true
    }

    private static func endpoints(_ text: String) throws -> (Int,Int) {
        let pieces = text.components(separatedBy:"-")
        guard pieces.count == 2, let a = Int(pieces[0]), let b = Int(pieces[1]), a >= 1, a <= b,
              text == "\(a)-\(b)" else { throw CloudTVError.invalid }
        return (a,b)
    }

    static func rule(_ text: String, pairs: String, for media: Value, scope: CloudTVRange?) throws -> Object {
        let kind = scope?.kind ?? "whole"
        var segments = [[String:Int]](), exceptions = [[String:String]]()
        var input = [ClosedRange<Int>](), output = [(Int,ClosedRange<Int>)]()
        func validSeason(_ season: Int) -> Bool {
            (1...999).contains(season) && (media.season == nil || media.season == season)
                && (scope?.season == nil || scope?.season == season)
        }
        for line in text.split(whereSeparator:{ $0 == "," || $0 == "\n" }) {
            let columns = line.split(whereSeparator:\.isWhitespace)
            guard kind != "date", columns.count == 3, segments.count < 8,
                  let season = Int(columns[1]), validSeason(season), let first = Int(columns[2]),
                  (1...1_000_000).contains(first) else { throw CloudTVError.invalid }
            let (a,b) = try endpoints(String(columns[0]))
            guard b <= 1_000_000, first + (b-a) <= 1_000_000 else { throw CloudTVError.invalid }
            if kind == "absolute", scope?.accepts(String(a)) != true || scope?.accepts(String(b)) != true { throw CloudTVError.invalid }
            let target = first...(first + (b-a))
            guard !input.contains(where: { $0.overlaps(a...b) }),
                  !output.contains(where: { $0.0 == season && $0.1.overlaps(target) }) else { throw CloudTVError.invalid }
            segments.append(["from":a,"to":b,"season":season,"first":first])
            input.append(a...b)
            output.append((season,target))
        }
        var used = Set<String>()
        for line in pairs.split(whereSeparator:{ $0 == "," || $0 == "\n" }) {
            let fields = line.split(whereSeparator:{ $0.isWhitespace || $0 == "=" }).map(String.init)
            guard fields.count == 2, exceptions.count < 16, fields.allSatisfy({
                $0.range(of:"^[A-Za-z0-9._-]{1,64}$",options:.regularExpression) != nil
            }) else { throw CloudTVError.invalid }
            let from = fields[0], to = fields[1]
            guard let source = CloudTVEpisode.key(from), scope?.accepts(source) != false,
                  used.insert(source).inserted, used.insert(CloudTVEpisode.key(to) ?? to).inserted else { throw CloudTVError.invalid }
            let normalized: String
            if kind == "date" { normalized = String(source.dropFirst()) }
            else if source.hasPrefix("ep-") { normalized = String(source.dropFirst(3)) }
            else { normalized = source }
            guard normalized == from else { throw CloudTVError.invalid }
            let number = kind == "season" ? Int(source.components(separatedBy:"-e").last ?? "") : Int(from)
            if let number, input.contains(where: { $0.contains(number) }) { throw CloudTVError.invalid }
            if let coord = CloudTVEpisode.key(to), coord.hasPrefix("s"), coord.contains("-e") {
                let parts = String(coord.dropFirst()).components(separatedBy:"-e")
                guard let s = Int(parts[0]), let n = Int(parts[1]), validSeason(s),
                      !output.contains(where: { $0.0 == s && $0.1.contains(n) }) else { throw CloudTVError.invalid }
            } else if to.hasPrefix("d20"), CloudTVEpisode.key(to) == nil { throw CloudTVError.invalid }
            exceptions.append(["from":from, "to":to])
        }
        let mode = segments.isEmpty ? (exceptions.isEmpty ? "identity" : "explicit") : "linear"
        let result: Object = ["formatVersion":1,"mode":mode,"segments":segments,"exceptions":exceptions]
        guard try JSONSerialization.data(withJSONObject:result).count <= 1900 else { throw CloudTVError.invalid }
        return result
    }

    static func split(_ parts: [CloudTVSourcePart], kind: String, source: Value,
                      entities: [String:CloudTVEntity]) throws -> [Object] {
        let original = source.scope?.kind ?? "whole"
        guard let id = source.mediaId, let media = entities["media:" + id]?.value,
              ["absolute","season","date"].contains(kind), (2...5).contains(parts.count),
              original == "whole" || (kind == original && kind != "season"),
              parts.filter({ $0.media == id }).count == 1 else { throw CloudTVError.invalid }
        var occupied = [ClosedRange<Int>]()
        return try parts.map { part in
            guard let row = entities["media:" + part.media], !row.deleted, let target = row.value,
                  compatible(media,target,edition:source.editionId ?? "main") else { throw CloudTVError.invalid }
            let spec = part.range.trimmingCharacters(in:.whitespacesAndNewlines)
            var scope: Object = ["kind":kind]
            let interval: ClosedRange<Int>
            if kind == "season" {
                guard let n = Int(spec), (1...999).contains(n), target.season == nil || target.season == n else {
                    throw CloudTVError.invalid
                }
                scope["season"] = n
                interval = n...n
            } else {
                let (a,b) = try endpoints(String(spec.prefix(while: { !$0.isWhitespace })))
                if kind == "date" {
                    guard spec == "\(a)-\(b)", CloudTVEpisode.key(String(a)) == "d\(a)",
                          CloudTVEpisode.key(String(b)) == "d\(b)" else { throw CloudTVError.invalid }
                    scope["from"] = String(a)
                    scope["to"] = String(b)
                } else {
                    guard b <= 1_000_000 else { throw CloudTVError.invalid }
                    scope["from"] = a
                    scope["to"] = b
                }
                if let old = source.scope, original != "whole" {
                    guard a >= (old.from ?? Int.max), b <= (old.to ?? 0) else { throw CloudTVError.invalid }
                }
                interval = a...b
            }
            guard !occupied.contains(where: { $0.overlaps(interval) }) else { throw CloudTVError.invalid }
            occupied.append(interval)
            let mapping = try rule(kind == "absolute" ? spec : "", pairs:"", for:target, scope:nil)
            return ["mediaId":part.media,"mediaRevision":row.revision,"scope":scope,
                    "mapping":mapping,"matchType":"confirmed","evidence":["manual"]]
        }
    }
}
