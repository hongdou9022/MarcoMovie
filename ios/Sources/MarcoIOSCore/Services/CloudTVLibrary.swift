import Foundation

public struct CloudTVLibraryStatus: Sendable {
    public struct Issue: Sendable {
        public let id: String
        public let title: String
        public let message: String
        public let revision: Int
        public let canReplay: Bool
    }
    public let note: String
    public let pending: Int
    public let conflicts: [Issue]
    public let series: [CloudTVSeries]
    public var observations: [String: CloudTVSeriesObservation] = [:]
}

private struct LibraryPage: Decodable {
    struct Receipt: Decodable {
        let batchId: String
        let deviceSeq: Int
        let appliedRevision: Int
    }
    let schemaVersion: Int
    let nextCursor: Int?
    let hasMore: Bool
    let nextPage: String?
    let changes: [CloudTVEntity]
    let receipt: Receipt?
}

/// Serialized journal per account. Network awaits may interleave with new local edits, but never
/// replace an in-flight request. A crash between server acceptance and persistence replays its bytes.
public actor CloudTVLibrary {
    public static let shared = CloudTVLibrary()
    public static var scheduleOwner: String { CloudTVScope.shared.owner ?? "guest" }
    private let root: URL
    private let account = CloudTVAccount.shared
    private var books = [String:CloudTVLedger]()
    private var running = Set<String>()
    private var notes = [String:String]()
    private var wakeups = [String:Task<Void,Never>]()
    private var lastUpload = [String:Date]()
    private var interval: TimeInterval = 90

    init(directory: URL? = nil) {
        root = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("CloudTVLibrary", isDirectory: true)
    }

    private func load(_ owner: String) throws {
        guard !owner.isEmpty, owner == "guest" || owner.allSatisfy({ $0.isHexDigit }),
              owner == Self.scheduleOwner else {
            throw CloudTVError.accountChanged
        }
        if books[owner] != nil { return }
        let file = root.appendingPathComponent(owner + ".json")
        if FileManager.default.fileExists(atPath: file.path) {
            books[owner] = try JSONDecoder().decode(CloudTVLedger.self, from: Data(contentsOf: file))
        } else { books[owner] = CloudTVLedger() }
    }

    private func persist(_ owner: String) throws {
        guard let book = books[owner] else { throw CloudTVError.invalid }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let file = root.appendingPathComponent(owner + ".json")
        var options: Data.WritingOptions = .atomic
        #if os(iOS)
        options.insert(.completeFileProtectionUntilFirstUserAuthentication)
        #endif
        try JSONEncoder().encode(book).write(to: file, options: options)
    }

    static func record(_ kind: CloudTVEdit.Kind, site: String, vod: String, title: String,
                       item: WatchHistoryItem? = nil, immediate: Bool = true) {
        guard let owner = CloudTVScope.shared.owner,
              let edit = CloudTVEdit.make(kind, site: site, vod: vod, title: title, owner: owner, item: item) else { return }
        Task { await shared.append(edit, owner: owner, immediate: immediate) }
    }

    private func append(_ value: CloudTVEdit, owner: String, immediate: Bool) {
        do {
            try load(owner)
            books[owner]?.enqueue(value)
            try persist(owner)
            let delay = immediate ? 0.4 : max(1, interval + (lastUpload[owner]?.timeIntervalSinceNow ?? -interval))
            if immediate { wakeups[owner]?.cancel(); wakeups[owner] = nil }
            schedule(owner, delay: delay)
        } catch { notes[owner] = "本机队列保存失败，原记录已保留。" }
    }

    private func schedule(_ owner: String, delay: TimeInterval) {
        guard wakeups[owner] == nil else { return }
        wakeups[owner] = Task {
            try? await Task.sleep(nanoseconds: UInt64(max(0,delay) * 1_000_000_000))
            guard !Task.isCancelled else { return }
            wakeups[owner] = nil
            await synchronize(owner: owner, includeSchedule: false)
        }
    }

    /// Actor isolation keeps a website projection from racing its own local edits.
    /// The main actor never waits for the writer or reads the library JSON.
    public func changeFavorite(_ intent: FavoriteIntent, choice: FavoriteChoice? = nil,
                               storage: IOSStorageManager) async throws -> FavoriteResult {
        guard storage.isCurrentFavorite(intent) else { throw FavoriteFailure.changed }
        if intent.isDriveFile || !intent.site.hasPrefix("sub::cloudtv-managed:") {
            return .saved(try storage.commitFavorite(intent))
        }
        guard !intent.isPrivate, let owner = intent.owner,
              var edit = CloudTVEdit.make(.add, site: intent.site, vod: intent.video.id,
                                          title: intent.video.title, owner: owner) else {
            throw FavoriteFailure.invalid
        }
        try load(owner)
        guard let prior = books[owner] else { throw FavoriteFailure.invalid }
        let choices = try prior.favoriteChoices(edit)
        if !choices.isEmpty || choice != nil {
            if let choice {
                guard choices.contains(choice), !intent.removeOnly || choice.selected,
                      storage.isCurrentFavorite(intent) else { throw FavoriteFailure.changed }
                let command: CloudTVManagement = choice.selected
                    ? .removeFavorites([choice.media]) : .addFavorite(choice.media)
                try await manage(command, owner: owner, revision: choice.revision)
                guard storage.isCurrentFavorite(intent),
                      let latest = books[owner],
                      let updated = try latest.favoriteChoices(edit).first(where: { $0.media == choice.media }),
                      updated.selected != choice.selected else { throw FavoriteFailure.changed }
                return .saved(updated.selected)
            }
            let available = choices.filter { !intent.removeOnly || $0.selected }
            return available.isEmpty ? .saved(false) : .choose(available)
        }

        if prior.sources(edit).count > 1 { throw FavoriteFailure.ambiguous }
        let selected = try storage.favoriteSelected(intent)
        if intent.removeOnly && !selected { return .saved(false) }
        edit.kind = selected ? .remove : .add
        var next = prior
        next.enqueue(edit)
        guard next.queue.last?.id == edit.id else { throw FavoriteFailure.ambiguous }
        books[owner] = next
        do {
            try persist(owner)
            let saved = try storage.commitFavorite(intent, expected: selected)
            wakeups[owner]?.cancel()
            wakeups[owner] = nil
            schedule(owner, delay: 0.4)
            return .saved(saved)
        } catch {
            books[owner] = prior
            try persist(owner)
            throw error
        }
    }

    public func status(owner: String) throws -> CloudTVLibraryStatus {
        try load(owner)
        guard let book = books[owner] else { throw CloudTVError.invalid }
        let issues = book.queue.compactMap { edit -> CloudTVLibraryStatus.Issue? in
            guard let reason = edit.conflict else { return nil }
            var message = reason
            if edit.kind == .play {
                let binding = book.binding(edit)?.value
                let media = binding?.mediaId ?? ""
                let remote = book.progress(media,binding?.canonical(edit.episode) ?? edit.episode, edition: binding?.editionId ?? "main")?.value?.positionMs
                message += "\n\(edit.episode) · 本机 \(edit.position / 1000) 秒 · 网站 " + (remote.map { "\($0 / 1000) 秒" } ?? "无进度")
            }
            return .init(id: edit.id, title: edit.title.isEmpty ? "记录变更" : edit.title,
                         message: message, revision: book.cursor ?? 0, canReplay: edit.kind != .manage)
        }
        if owner == "guest" {
            return CloudTVLibraryStatus(note:"访客排期仅保存在本机，登录后独立管理账号排期。",pending:0,
                                        conflicts:[],series:book.schedule.items)
        }
        return CloudTVLibraryStatus(note: notes[owner] ?? "尚未同步", pending: book.queue.count + book.schedule.dirty.count,
                                    conflicts: issues, series: book.schedule.items, observations: book.schedule.observations ?? [:])
    }

    public func resolve(_ issue: CloudTVLibraryStatus.Issue, owner: String, keepLocal: Bool) async throws {
        try load(owner)
        guard var book = books[owner], !running.contains(owner), book.cursor == issue.revision,
              let index = book.queue.firstIndex(where: { $0.id == issue.id && $0.conflict != nil }),
              book.frozen?.editID != issue.id else { throw CloudTVError.accountChanged }
        if keepLocal {
            guard book.queue[index].kind != .manage else { throw CloudTVError.invalid }
            book.queue[index].observed = issue.revision
            book.queue[index].conflict = nil
        } else {
            let edit = book.queue.remove(at: index)
            book.projected.insert(edit.target)
        }
        books[owner] = book
        try persist(owner)
        await synchronize(owner: owner, includeSchedule: false)
    }

    public func collection(owner: String) throws -> CloudTVCollection {
        try load(owner)
        guard let book = books[owner] else { throw CloudTVError.invalid }
        return try book.collection()
    }

    public func manage(_ command: CloudTVManagement, owner: String, revision: Int) async throws {
        try load(owner)
        guard owner != "guest", var book = books[owner], book.queue.isEmpty, book.frozen == nil,
              !running.contains(owner) else { throw CloudTVError.offline }
        let edit = try book.managementEdit(command, version: revision)
        let previous = book
        book.enqueue(edit)
        books[owner] = book
        do { try persist(owner) }
        catch { books[owner] = previous; throw error }
        await synchronize(owner: owner, includeSchedule: false)
        guard books[owner]?.queue.contains(where: { $0.id == edit.id }) == false else { throw CloudTVError.offline }
    }

    public func update(_ item: CloudTVSeries, owner: String, remove: Bool) async throws {
        try load(owner)
        guard !running.contains(owner) else { throw CloudTVError.offline }
        try books[owner]?.schedule.change(item, remove: remove)
        if owner == "guest" { books[owner]?.schedule.dirty.removeAll() }
        try persist(owner)
        if owner != "guest" { await synchronize(owner: owner) }
    }

    public func observeSeries(owner: String, site: CmsSite, video: CmsVideo,
                              expected: CloudTVSeries? = nil, started: Date = Date()) throws -> Int? {
        try load(owner)
        guard !Task.isCancelled, !IOSStorageManager.shared.isPrivateSpaceActive,
              site.subscriptionId == CloudTVScope.prefix + owner, !site.isEffectivelyPrivate,
              var book = books[owner],
              let item = book.schedule.items.first(where: { $0.title == video.title.trimmingCharacters(in: .whitespacesAndNewlines) }),
              expected == nil || expected == item, let raw = item.site,
              raw == site.rawKey || CloudTVScope.shared.currentKey(raw, owner: owner) == site.rawKey,
              let delta = book.schedule.observe(item, video: video, opened: expected == nil, now: started)
        else { return nil }
        books[owner] = book
        try persist(owner)
        return delta
    }

    private func object(_ reply: CloudTVRequest.Reply) throws -> [String:Any] {
        guard (200..<300).contains(reply.status) else { throw CloudTVError.status(reply.status) }
        guard let result = try JSONSerialization.jsonObject(with: reply.bytes) as? [String:Any] else { throw CloudTVError.invalid }
        return result
    }

    private func syncSchedule(_ owner: String) async throws {
        struct Snapshot: Decodable { let revision: Int; let items: [CloudTVSeries] }
        for _ in 0..<2 {
            let path = "series-schedule"
            let read = try await account.request(owner: owner, path: path)
            guard read.status == 200 else { throw CloudTVError.status(read.status) }
            let remote = try JSONDecoder().decode(Snapshot.self, from: read.bytes)
            try books[owner]?.schedule.merge(remote.items, revision: remote.revision)
            try persist(owner)
            guard let list = books[owner]?.schedule, !list.dirty.isEmpty else { return }
            let payload = try JSONEncoder().encode(["items":list.items])
            let result = try await account.request(owner: owner, path: path, method: "PATCH", payload: payload,
                                                   matching: "\"\(list.revision)\"")
            if result.status == 412 { continue }
            guard result.status == 200 else { throw CloudTVError.status(result.status) }
            let saved = try JSONDecoder().decode(Snapshot.self, from: result.bytes)
            guard saved.revision > list.revision, saved.items == list.items else { throw CloudTVError.invalid }
            books[owner]?.schedule.revision = saved.revision
            books[owner]?.schedule.dirty.removeAll()
            try persist(owner)
            return
        }
        throw CloudTVError.status(412)
    }

    public func synchronize(owner: String, includeSchedule: Bool = true) async {
        guard owner == CloudTVScope.shared.owner, running.insert(owner).inserted else { return }
        defer { running.remove(owner) }
        var messages = [String]()
        do {
            try load(owner)
            let caps = try object(try await account.request(owner: owner, path: "capabilities"))
            let sync = caps["librarySync"] as? [String:Any] ?? [:]
            let identity = caps["libraryIdentity"] as? [String:Any] ?? [:]
            // Read the account's existing schema. Do not migrate an account just because a rollout offers it.
            let v2 = identity["enabled"] as? Bool == true && identity["mappingVersion"] as? Int == 1
                && identity["accountSchema"] as? Int == 2
            if v2 && books[owner]?.schema != 2 {
                books[owner]?.upgrade()
                try persist(owner)
            }
            let v1 = sync["enabled"] as? Bool == true && sync["schemaVersion"] as? Int == 1 && books[owner]?.schema != 2
            if v2 || v1 {
                interval = sync["progressIntervalSeconds"] as? Int == 60 ? 60 : 90
                try await exchange(owner)
                lastUpload[owner] = Date()
                messages.append(v2 ? "观影库 v2 已回读" : "观影库 v1 已回读")
            } else { messages.append("网站暂未开放兼容的观影同步") }
        } catch CloudTVError.status(429) {
            messages.append("网站繁忙，稍后重试")
            schedule(owner, delay: 120)
        } catch {
            messages.append("观影同步未完成，已保留本机队列")
            if books[owner]?.queue.isEmpty == false { schedule(owner, delay: 90) }
        }
        if includeSchedule, books[owner] != nil {
            do { try await syncSchedule(owner); messages.append("排期已同步") }
            catch CloudTVError.status(403) { messages.append("网站未向本设备开放排期，本机修改留存") }
            catch { messages.append("排期暂未同步") }
        }
        guard CloudTVScope.shared.owner == owner else { return }
        notes[owner] = messages.joined(separator: "\n")
        DispatchQueue.main.async { NotificationCenter.default.post(name: .cloudTVLibraryChanged, object: nil) }
    }

    private func exchange(_ owner: String) async throws {
        let schema = books[owner]?.schema ?? 1
        let state = try object(try await account.request(owner: owner, path: "library/state",schema:schema))
        guard state["schemaVersion"] as? Int == schema, var sequence = state["deviceSeq"] as? Int, let floor = state["minRevision"] as? Int,
              let current = state["revision"] as? Int else { throw CloudTVError.invalid }
        let cursor = books[owner]?.cursor ?? -1
        if cursor < floor || cursor > current {
            try await pull(owner, snapshot: true)
            if var book = books[owner] {
                for i in book.queue.indices where book.queue[i].id != book.frozen?.editID &&
                    (book.queue[i].observed < floor || book.queue[i].observed > current) {
                    book.queue[i].conflict = "原同步版本已过期，请核对完整快照。"
                }
                books[owner] = book
                try persist(owner)
            }
        }
        try await pull(owner, snapshot: false)
        for _ in 0..<16 {
            guard let book = books[owner] else { throw CloudTVError.invalid }
            let batch: CloudTVBatch
            if let pending = book.frozen {
                guard Date().timeIntervalSince(pending.created) < 7 * 86400,
                      pending.deviceSeq == sequence + 1 || pending.deviceSeq == sequence else {
                    markConflict(owner, id: pending.editID, reason: "设备水位已变更，请核对网站记录。")
                    try persist(owner)
                    continue
                }
                batch = pending
            } else if let edit = book.queue.first(where: { $0.conflict == nil }) {
                do {
                    guard let next = try book.batch(for: edit, seq: sequence + 1) else {
                        books[owner]?.queue.removeAll { $0.id == edit.id }
                        try persist(owner)
                        continue
                    }
                    batch = next
                } catch {
                    markConflict(owner, id: edit.id, reason: "另一台设备已更改记录。")
                    try persist(owner)
                    continue
                }
                books[owner]?.frozen = batch
            } else { break }
            try persist(owner)
            let reply = try await account.request(owner: owner, path:"library/sync", method:"POST", payload:batch.data,schema:schema)
            if reply.status == 409 || reply.status == 400 || reply.status == 413 {
                let error = try JSONSerialization.jsonObject(with: reply.bytes) as? [String:Any]
                if let data = error?["receipt"] as? [String:Any], data["batchId"] as? String == batch.batchID,
                   let applied = data["appliedRevision"] as? Int, data["deviceSeq"] as? Int == batch.deviceSeq {
                    accept(owner, batch, applied: applied)
                    sequence = batch.deviceSeq
                    try persist(owner)
                    try await pull(owner, snapshot: true)
                } else {
                    markConflict(owner, id: batch.editID, reason: "网站未接受本次变更，请核对版本、来源或容量。")
                    try persist(owner)
                }
                try await pull(owner, snapshot: false)
                continue
            }
            guard reply.status == 200 else { throw CloudTVError.status(reply.status) }
            let page = try JSONDecoder().decode(LibraryPage.self, from: reply.bytes)
            guard page.schemaVersion == schema, let receipt = page.receipt, receipt.batchId == batch.batchID,
                  receipt.deviceSeq == batch.deviceSeq else { throw CloudTVError.invalid }
            accept(owner, batch, applied: receipt.appliedRevision)
            sequence = batch.deviceSeq
            try persist(owner)
            // A replay may have an older cursor than our local view. Always pull from our durable watermark.
            try await pull(owner, snapshot: false)
        }
        guard let book = books[owner], CloudTVScope.shared.owner == owner else { throw CloudTVError.accountChanged }
        books[owner]?.projected = IOSStorageManager.shared.applyCloudTV(book, owner: owner)
        try persist(owner)
        if book.queue.contains(where: { $0.conflict == nil }) { schedule(owner, delay: 8) }
    }

    private func markConflict(_ owner: String, id: String, reason: String) {
        guard var book = books[owner], let index = book.queue.firstIndex(where: { $0.id == id }) else { return }
        book.queue[index].conflict = reason
        book.frozen = nil
        books[owner] = book
    }

    private func accept(_ owner: String, _ batch: CloudTVBatch, applied: Int) {
        guard var book = books[owner], let edit = book.queue.first(where: { $0.id == batch.editID }) else { return }
        book.frozen = nil
        book.sessions[edit.slot] = batch.session
        book.projected.insert(edit.target)
        if !batch.takeover { book.queue.removeAll { $0.id == edit.id } }
        for i in book.queue.indices where book.queue[i].target == edit.target && book.queue[i].conflict == nil {
            // Only advance past our own write. Do not implicitly accept a later revision from a peer.
            if book.queue[i].id == edit.id || book.queue[i].observed == book.cursor {
                book.queue[i].observed = applied
            }
        }
        books[owner] = book
    }

    private func pull(_ owner: String, snapshot: Bool) async throws {
        guard let book = books[owner] else { throw CloudTVError.invalid }
        let cursor = book.cursor ?? 0
        let schema = book.schema ?? 1
        var staged = snapshot ? [:] : book.entities
        var token: String?
        var tokens = Set<String>()
        repeat {
            let reply: CloudTVRequest.Reply
            if snapshot {
                let tail = token.map { "&page=" + $0 } ?? ""
                reply = try await account.request(owner: owner, path: "library/snapshot?limit=100" + tail,schema:schema)
            } else {
                var request: [String:Any] = ["schemaVersion":schema,"cursor":cursor,"operations":[],"limit":100]
                request["page"] = token
                reply = try await account.request(owner:owner, path:"library/sync", method:"POST",
                                                  payload:JSONSerialization.data(withJSONObject:request),schema:schema)
            }
            guard reply.status == 200 else { throw CloudTVError.status(reply.status) }
            let page = try JSONDecoder().decode(LibraryPage.self, from:reply.bytes)
            guard page.schemaVersion == schema, page.changes.count <= 100 else { throw CloudTVError.invalid }
            for row in page.changes {
                guard row.deleted == (row.value == nil) else { throw CloudTVError.invalid }
                if row.revision >= (staged[row.identity]?.revision ?? 0) { staged[row.identity] = row }
            }
            if !page.hasMore {
                guard let next = page.nextCursor, next >= (snapshot ? 0 : cursor) else { throw CloudTVError.invalid }
                books[owner]?.entities = staged
                books[owner]?.cursor = next
                try persist(owner)
                return
            }
            guard let more = page.nextPage, more.count <= 2048,
                  more.range(of: #"^[-_a-zA-Z0-9]+\.[-_a-zA-Z0-9]+$"#, options:.regularExpression) != nil,
                  tokens.insert(more).inserted else { throw CloudTVError.invalid }
            token = more
        } while !Task.isCancelled
        throw CancellationError()
    }
}
