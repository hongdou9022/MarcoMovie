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
        public let scopeKind: String
        public let lines: String
        public let pairs: String
    }
    public let revision: Int
    public let schema: Int
    public let works: [Work]
}

public enum CloudTVManagement: Sendable {
    case addFavorite(String)
    case removeFavorites([String]), removeHistory([String]), pin(String, Int?), clearProgress(String)
    case review(String, confirm: Bool), unbind(String)
    case map(String, lines: String, pairs: String)
    case split(String, kind: String, parts: [CloudTVSourcePart])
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
                let lines = data.mapping?.segments.map { "\($0.from)-\($0.to) \($0.season) \($0.first)" } ?? []
                let pairs = data.mapping?.exceptions.map { "\($0.from)=\($0.to)" } ?? []
                works[id]?.sources.append(.init(id:entity.key, label:parts.filter { !$0.isEmpty }.joined(separator:" · "),
                    disputed:data.status == "disputed", scopeKind:scope?.kind ?? "whole",
                    lines:lines.joined(separator:","), pairs:pairs.joined(separator:",")))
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
        case .addFavorite(let id):
            _ = try row("media", id)
            let previous = entities["favorite:" + id]
            guard previous?.value == nil else { throw CloudTVError.status(409) }
            operations = [make("favorite.add", id, previous?.revision ?? 0)]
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
        case .review(let sid,_), .unbind(let sid), .map(let sid,_,_), .split(let sid,_,_):
            let source = try row("source",sid)
            guard let media = source.value?.mediaId else { throw CloudTVError.invalid }
            let base = source.revision
            if case .unbind = command {
                operations = [make("source.unbind",media,base,["sourceId":sid])]
                break
            }
            guard schema == 2 else { throw CloudTVError.invalid }
            switch command {
            case .review(_,let confirm):
                operations = [make("source.review",media,base,
                    ["sourceId":sid,"action":confirm ? "confirm":"dispute","reasonCode":confirm ? "manual_confirm":"wrong_binding"])]
            case .split(_,let kind,let parts):
                guard let value = source.value, value.status != "disputed" else { throw CloudTVError.invalid }
                let ranges = try CloudTVSourceRules.split(parts,kind:kind,source:value,entities:entities)
                operations = [make("source.split",media,base,["sourceId":sid,"parts":ranges])]
            case .map(_,let lines,let pairs):
                guard source.value?.status != "disputed", let target = try row("media",media).value else { throw CloudTVError.invalid }
                let rule = try CloudTVSourceRules.rule(lines,pairs:pairs,for:target,scope:source.value?.scope)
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
