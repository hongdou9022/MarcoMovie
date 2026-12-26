import Foundation

public struct CloudTVCollection: Sendable {
    public struct Work: Sendable {
        public let id: String
        public let title: String
        public let favorite: Bool
        public let rank: Int?
        public let history: Bool
        public var progress = 0
        public var sources = [Source]()
    }
    public struct Source: Sendable {
        public let id: String
        public let label: String
        public let disputed: Bool
        public let whole: Bool
    }
    public let revision: Int
    public let schema: Int
    public let works: [Work]
}

public enum CloudTVManagement: Sendable {
    case removeFavorites([String]), removeHistory([String]), pin(String, Int?), clearProgress(String)
    case review(String, confirm: Bool), unbind(String)
    case identity(String), linear(String, from: Int, to: Int, season: Int, first: Int)
    case explicit(String, pairs: [String:String])
    case split(String, target: String, first: Int, boundary: Int, last: Int)
    case merge(String, target: String)
}

extension CloudTVLedger {
    func collection() throws -> CloudTVCollection {
        guard let cursor else { throw CloudTVError.offline }
        var works = [String: CloudTVCollection.Work]()
        for row in entities.values where row.kind == "media" && !row.deleted {
            guard let name = row.value?.title else { continue }
            let favorite = entities["favorite:" + row.key]?.value
            let history = entities["history:" + row.key]?.value
            works[row.key] = .init(id: row.key, title: name, favorite: favorite != nil,
                                    rank: favorite?.pinnedRank, history: history != nil)
        }
        for entity in entities.values where !entity.deleted {
            guard let data = entity.value, let id = data.mediaId else { continue }
            if entity.kind == "progress" { works[id]?.progress += 1 }
            if entity.kind == "source", let line = data.lineId, let vod = data.vodId {
                let scope = data.scope
                let range: String
                switch scope?.kind {
                case "season": range = "季 \(scope?.season ?? 0)"
                case "absolute", "date": range = "\(scope?.from ?? 0)–\(scope?.to ?? 0)"
                default: range = "全部"
                }
                let parts = [line, vod, data.editionId ?? "main", range, data.mapping?.mode ?? "identity", data.reasonCode ?? ""]
                works[id]?.sources.append(.init(id:entity.key, label:parts.filter { !$0.isEmpty }.joined(separator:" · "),
                                                 disputed:data.status == "disputed", whole:(scope?.kind ?? "whole") == "whole"))
            }
        }
        let sorted = works.values.sorted { a, b in
            if a.rank != b.rank { return (a.rank ?? 11) < (b.rank ?? 11) }
            if a.title == b.title { return a.id < b.id }
            return a.title.localizedStandardCompare(b.title) == .orderedAscending
        }
        return CloudTVCollection(revision: cursor, schema: schema ?? 1, works: sorted)
    }

    /// Save the exact revisions seen on the confirmation screen, including on an offline retry.
    func managementEdit(_ command: CloudTVManagement, version: Int) throws -> CloudTVEdit {
        guard cursor == version else { throw CloudTVError.status(409) }
        typealias Object = [String:Any]
        func row(_ kind: String, _ id: String) throws -> CloudTVEntity {
            guard let item = entities[kind + ":" + id], item.value != nil, !item.deleted else { throw CloudTVError.invalid }
            return item
        }
        func make(_ type: String, _ id: String, _ base: Int, _ fields: Object = [:]) -> Object {
            var result = fields
            result["type"] = type
            result["mediaId"] = id
            result["baseRevision"] = base
            result["observedRevision"] = version
            return result
        }
        let operations: [Object]
        switch command {
        case .removeHistory(let ids), .removeFavorites(let ids):
            guard (1...8).contains(ids.count), Set(ids).count == ids.count else { throw CloudTVError.invalid }
            operations = try ids.map { id in
                if case .removeHistory = command {
                    return make("history.remove", id, try row("history",id).revision, ["clearProgress":false])
                }
                return make("favorite.remove", id, try row("favorite",id).revision)
            }
        case .pin(let id, let rank):
            if let rank {
                guard (1...10).contains(rank),
                      !entities.values.contains(where: { $0.kind == "favorite" && $0.value?.pinnedRank == rank }) else {
                    throw CloudTVError.invalid
                }
            }
            operations = [make("favorite.pin",id,try row("favorite",id).revision,["pinnedRank":rank.map { $0 as Any } ?? NSNull()])]
        case .clearProgress(let id):
            _ = try row("media", id)
            operations = [make("progress.clear", id, version, ["scope":"media"])]
        case .merge(let id, let target):
            guard schema != 2, target != id else { throw CloudTVError.invalid }
            operations = [make("media.merge", id, try row("media",id).revision,
                               ["targetMediaId":target,"targetRevision":try row("media",target).revision,"confirmed":true])]
        case .review(let sid,_), .unbind(let sid), .identity(let sid), .linear(let sid,_,_,_,_),
             .explicit(let sid,_), .split(let sid,_,_,_,_):
            let source = try row("source",sid)
            guard let media = source.value?.mediaId else { throw CloudTVError.invalid }
            let base = source.revision
            if case .unbind = command {
                operations = [make("source.unbind",media,base,["sourceId":sid])]
                break
            }
            guard schema == 2 else { throw CloudTVError.invalid }
            let identity: Object = ["formatVersion":1, "mode":"identity", "segments":[], "exceptions":[]]
            var rule = identity
            switch command {
            case .review(_,let confirm):
                operations = [make("source.review",media,base,
                    ["sourceId":sid,"action":confirm ? "confirm":"dispute","reasonCode":confirm ? "manual_confirm":"wrong_binding"])]
            case .split(_,let target,let start,let end,let last):
                guard media != target, (source.value?.scope?.kind ?? "whole") == "whole",
                      start > 0, start <= end, end < last, last <= 1_000_000 else { throw CloudTVError.invalid }
                func part(_ id: String, _ a: Int, _ b: Int) throws -> Object {
                    let scope: Object = ["kind":"absolute","from":a,"to":b]
                    return ["mediaId":id,"mediaRevision":try row("media",id).revision,"scope":scope,
                            "mapping":identity,"matchType":"confirmed","evidence":["manual"]]
                }
                operations = [make("source.split",media,base,
                    ["sourceId":sid,"parts":[try part(media,start,end),try part(target,end+1,last)]])]
            case .linear, .identity, .explicit:
                if case .linear(_,let a,let b,let season,let first) = command {
                    guard a > 0, a <= b, b <= 1_000_000, (1...999).contains(season),
                          (1...1_000_000).contains(first), first + (b-a) <= 1_000_000 else { throw CloudTVError.invalid }
                    rule["mode"] = "linear"
                    rule["segments"] = [["from":a,"to":b,"season":season,"first":first]]
                } else if case .explicit(_,let pairs) = command {
                    guard (1...16).contains(pairs.count), Set(pairs.values).count == pairs.count,
                          Set(pairs.keys).isDisjoint(with:pairs.values),
                          (Array(pairs.keys) + Array(pairs.values)).allSatisfy({
                              $0.range(of:"^[A-Za-z0-9._-]{1,64}$", options:.regularExpression) != nil
                          }) else { throw CloudTVError.invalid }
                    rule["mode"] = "explicit"
                    rule["exceptions"] = pairs.keys.sorted().map { ["from":$0, "to":pairs[$0]!] }
                }
                operations = [make("source.map",media,base,["sourceId":sid,"mapping":rule,
                    "ruleVersion":1,"mediaRevision":try row("media",media).revision,"evidence":["manual"]])]
            default: throw CloudTVError.invalid
            }
        }
        var edit = CloudTVEdit(kind:.manage, line:"", vod:"", title:"观影库管理 · \(operations.count) 项")
        edit.observed = version
        edit.management = try JSONSerialization.data(withJSONObject:operations, options:.sortedKeys)
        return edit
    }
}
