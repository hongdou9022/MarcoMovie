// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Share only the raw detail fetch. A page owns its own expansion budget and callbacks.
/// The worker lives independently of its first caller, until the last waiter leaves.
actor CloudTVDetailFlight {
    struct Key: Hashable, Sendable {
        let site: CmsSite
        let video: CmsVideo
        let context: CloudTVSearchContext
        let storage: ObjectIdentifier?
    }
    typealias Output = (video: CmsVideo, bypassShareExpansion: Bool)
    private struct Entry {
        let id: UUID
        let worker: Task<Void, Never>
        var waiting: [UUID: CheckedContinuation<Output, Error>]
    }
    private var entries = [Key: Entry]()

    func fetch(_ key: Key, operation: @escaping @Sendable () async throws -> Output) async throws -> Output {
        try Task.checkCancellation()
        let ticket = UUID()
        let value: Output = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                if entries[key] != nil {
                    entries[key]?.waiting[ticket] = continuation
                    return
                }
                let id = UUID()
                let worker = Task {
                    do {
                        try Task.checkCancellation()
                        let result = try await operation()
                        finish(key, id: id, result: .success(result))
                    } catch {
                        finish(key, id: id, result: .failure(error))
                    }
                }
                entries[key] = Entry(id: id, worker: worker, waiting: [ticket: continuation])
            }
        } onCancel: {
            Task { await self.cancel(key, ticket: ticket) }
        }
        try Task.checkCancellation()
        return value
    }

    private func cancel(_ key: Key, ticket: UUID) {
        guard let waiter = entries[key]?.waiting.removeValue(forKey: ticket) else { return }
        if entries[key]?.waiting.isEmpty == true {
            entries.removeValue(forKey: key)?.worker.cancel()
        }
        waiter.resume(throwing: CancellationError())
    }

    private func finish(_ key: Key, id: UUID, result: Result<Output, Error>) {
        guard entries[key]?.id == id, let entry = entries.removeValue(forKey: key) else { return }
        for waiter in entry.waiting.values { waiter.resume(with: result) }
    }

    #if DEBUG
    func waiterCount(_ key: Key) -> Int { entries[key]?.waiting.count ?? 0 }
    #endif
}
