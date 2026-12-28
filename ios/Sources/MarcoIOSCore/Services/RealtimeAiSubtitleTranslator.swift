// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Real-Time Non-Cancelling AI Bilingual Subtitle & Contextual Dialogue Engine

import Foundation

// MARK: - Real-Time AI Subtitle & Contextual Dialogue Models

public struct DialogueTranscriptEntry: Sendable, Equatable, Identifiable {
    public let id: String
    public let timestampMs: Int64
    public let sourceText: String
    public var translatedText: String
    public var isRefined: Bool

    public init(
        id: String = UUID().uuidString,
        timestampMs: Int64,
        sourceText: String,
        translatedText: String = "",
        isRefined: Bool = false
    ) {
        self.id = id
        self.timestampMs = max(0, timestampMs)
        self.sourceText = sourceText
        self.translatedText = translatedText
        self.isRefined = isRefined
    }

    public var formattedTimestamp: String {
        RealtimeAiSubtitleTranslator.formatTimestamp(ms: timestampMs)
    }

    public func renderedText(style: AiSubtitleDisplayStyle) -> String {
        let synthetic = SubtitleCueItem(
            index: 1,
            startMs: timestampMs,
            endMs: timestampMs + 2_000,
            text: sourceText,
            translatedText: translatedText.isEmpty ? nil : translatedText
        )
        return synthetic.renderedText(style: style)
    }
}

public struct RealtimeAiCueDelivery: Sendable, Equatable {
    public let normalizedKey: String
    public let timestampMs: Int64
    public let sourceText: String
    public let translatedText: String
    public let renderedText: String
    public let entry: DialogueTranscriptEntry

    public init(
        normalizedKey: String,
        timestampMs: Int64,
        sourceText: String,
        translatedText: String,
        renderedText: String,
        entry: DialogueTranscriptEntry
    ) {
        self.normalizedKey = normalizedKey
        self.timestampMs = timestampMs
        self.sourceText = sourceText
        self.translatedText = translatedText
        self.renderedText = renderedText
        self.entry = entry
    }
}

public struct RealtimeAiDialogueExplanation: Sendable, Equatable {
    public let sourceText: String
    public let literalMeaningZh: String
    public let contextAndSubtextZh: String
    public let culturalOrSlangNoteZh: String

    public init(
        sourceText: String,
        literalMeaningZh: String,
        contextAndSubtextZh: String,
        culturalOrSlangNoteZh: String
    ) {
        self.sourceText = sourceText
        self.literalMeaningZh = literalMeaningZh
        self.contextAndSubtextZh = contextAndSubtextZh
        self.culturalOrSlangNoteZh = culturalOrSlangNoteZh
    }
}

public struct RealtimeAiSceneInsight: Sendable, Equatable {
    public let timestampLabel: String
    public let sceneSummaryZh: String
    public let subtextAndForeshadowingZh: String
    public let emotionToneZh: String

    public init(
        timestampLabel: String,
        sceneSummaryZh: String,
        subtextAndForeshadowingZh: String,
        emotionToneZh: String
    ) {
        self.timestampLabel = timestampLabel
        self.sceneSummaryZh = sceneSummaryZh
        self.subtextAndForeshadowingZh = subtextAndForeshadowingZh
        self.emotionToneZh = emotionToneZh
    }
}

public struct RealtimeAiWatchAnswer: Sendable, Equatable {
    public let question: String
    public let answerZh: String
    public let timestampLabel: String

    public init(question: String, answerZh: String, timestampLabel: String) {
        self.question = question
        self.answerZh = answerZh
        self.timestampLabel = timestampLabel
    }
}

// MARK: - Non-Cancelling Real-Time AI Subtitle & Sliding-Window Translator

/// Real-time AI precision subtitle engine inspired by LLPlayer & VideoCaptioner:
/// 1. Decouples live stream subtitle cues (`libmpv sub-text` / `AVPlayer legibleOutput`) from cue-change
///    cancellation using a bounded async micro-batch worker pool (`maxConcurrentWorkers = 2`), so rapidly
///    advancing movie dialogue never aborts in-flight LLM requests.
/// 2. Maintains a rolling bilingual dialogue transcript (`DialogueTranscriptEntry`) that feeds character/pronoun
///    consistency context into subsequent cues AND powers live scene insights, slang explanation, and Q&A.
/// 3. Drives playhead-anchored sliding-window translation for external `.srt`/`.vtt`/`.ass` cue documents,
///    dynamically re-anchoring immediately whenever the user seeks to an untranslated timestamp.
public final class RealtimeAiSubtitleTranslator: @unchecked Sendable {
    private struct PendingLiveCueJob {
        let normalizedKey: String
        let rawLines: [String]
        let timestampMs: Int64
        let workTitle: String
        let episodeName: String
        let style: AiSubtitleDisplayStyle
        let isPrivateSpace: Bool
        var deliveryHandlers: [@Sendable (RealtimeAiCueDelivery) -> Void]
        var errorHandlers: [@Sendable (Error) -> Void]
    }

    private let aiService: AiService
    private let maxConcurrentWorkers: Int
    private let maxMicroBatchSize: Int
    private let maxCachedCues: Int
    private let maxTranscriptEntries: Int

    private let lock = NSLock()
    private var episodeSessionGeneration: UInt64 = 1
    private var cueCache: [String: String] = [:]
    private var cueCacheOrder: [String] = []
    private var pendingQueue: [PendingLiveCueJob] = []
    private var inFlightJobsByKey: [String: PendingLiveCueJob] = [:]
    private var activeWorkerCount: Int = 0
    private var liveWorkerTasks: [UUID: Task<Void, Never>] = [:]
    private var totalTranslatedCuesCount: Int = 0
    private var rollingTranscript: [DialogueTranscriptEntry] = []
    private var transcriptUpdatedHandler: (@Sendable ([DialogueTranscriptEntry], Int) -> Void)?

    // Sliding-window document state
    private var documentGeneration: UInt64 = 0
    private var documentTask: Task<Void, Never>?
    private var workingDocumentCues: [SubtitleCueItem] = []
    private var translatedDocumentIndices: Set<Int> = []
    private var targetDocumentIndices: [Int] = []
    private var latestPlayheadMs: Int64 = 0
    private var lastAnchoredPlayheadMs: Int64 = 0
    private var playheadReanchorRequested: Bool = false

    public var onTranscriptUpdated: (@Sendable ([DialogueTranscriptEntry], Int) -> Void)? {
        get {
            lock.lock()
            defer { lock.unlock() }
            return transcriptUpdatedHandler
        }
        set {
            lock.lock()
            transcriptUpdatedHandler = newValue
            lock.unlock()
        }
    }

    public init(
        aiService: AiService,
        maxConcurrentWorkers: Int = 2,
        maxMicroBatchSize: Int = 5,
        maxCachedCues: Int = 600,
        maxTranscriptEntries: Int = 36
    ) {
        self.aiService = aiService
        self.maxConcurrentWorkers = max(1, min(maxConcurrentWorkers, 4))
        self.maxMicroBatchSize = max(1, min(maxMicroBatchSize, 8))
        self.maxCachedCues = max(64, maxCachedCues)
        self.maxTranscriptEntries = max(12, maxTranscriptEntries)
    }

    deinit {
        documentTask?.cancel()
        for (_, task) in liveWorkerTasks {
            task.cancel()
        }
    }

    // MARK: - Lifecycle & Snapshots

    public func resetForEpisodeChange(clearCueCache: Bool = true) {
        let taskToCancel: Task<Void, Never>?
        let workersToCancel: [Task<Void, Never>]
        lock.lock()
        episodeSessionGeneration &+= 1
        documentGeneration &+= 1
        taskToCancel = documentTask
        documentTask = nil
        workersToCancel = Array(liveWorkerTasks.values)
        liveWorkerTasks.removeAll()
        pendingQueue.removeAll()
        inFlightJobsByKey.removeAll()
        workingDocumentCues.removeAll()
        translatedDocumentIndices.removeAll()
        targetDocumentIndices.removeAll()
        rollingTranscript.removeAll()
        latestPlayheadMs = 0
        lastAnchoredPlayheadMs = 0
        playheadReanchorRequested = false
        if clearCueCache {
            cueCache.removeAll()
            cueCacheOrder.removeAll()
            totalTranslatedCuesCount = 0
        }
        let callback = transcriptUpdatedHandler
        let countSnap = totalTranslatedCuesCount
        lock.unlock()

        taskToCancel?.cancel()
        for worker in workersToCancel {
            worker.cancel()
        }
        callback?([], countSnap)
    }

    public func cancelDocumentTranslationOnly() {
        let taskToCancel: Task<Void, Never>?
        lock.lock()
        documentGeneration &+= 1
        taskToCancel = documentTask
        documentTask = nil
        lock.unlock()
        taskToCancel?.cancel()
    }

    public func transcriptSnapshot() -> [DialogueTranscriptEntry] {
        lock.lock()
        defer { lock.unlock() }
        return rollingTranscript
    }

    public func translatedCueCount() -> Int {
        lock.lock()
        defer { lock.unlock() }
        return totalTranslatedCuesCount
    }

    public static func normalizeCueText(_ rawText: String) -> String {
        let stripped = SubtitleDocumentCodec.stripMarkup(rawText)
        return stripped
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: "\n")
    }

    public static func formatTimestamp(ms: Int64) -> String {
        let totalSec = max(0, Int(ms / 1000))
        let h = totalSec / 3600
        let m = (totalSec % 3600) / 60
        let s = totalSec % 60
        if h > 0 {
            return String(format: "%d:%02d:%02d", h, m, s)
        }
        return String(format: "%02d:%02d", m, s)
    }

    public func cachedLiveDelivery(
        for rawText: String,
        timestampMs: Int64 = 0,
        style: AiSubtitleDisplayStyle
    ) -> RealtimeAiCueDelivery? {
        let key = Self.normalizeCueText(rawText)
        guard !key.isEmpty else { return nil }
        lock.lock()
        let hit = cueCache[key]
        lock.unlock()
        guard let polished = hit, !polished.isEmpty else { return nil }
        let entry = recordTranscriptEntry(
            timestampMs: timestampMs,
            sourceText: key,
            translatedText: polished,
            isRefined: true
        )
        return RealtimeAiCueDelivery(
            normalizedKey: key,
            timestampMs: timestampMs,
            sourceText: key,
            translatedText: polished,
            renderedText: entry.renderedText(style: style),
            entry: entry
        )
    }

    /// Records a passive (untranslated) subtitle line into the rolling transcript so scene guide and Q&A
    /// remain dialogue-aware even before AI subtitle translation is toggled on.
    public func observePassiveSubtitleCue(rawText: String, timestampMs: Int64) {
        let key = Self.normalizeCueText(rawText)
        guard !key.isEmpty else { return }
        lock.lock()
        let existingCached = cueCache[key]
        lock.unlock()
        _ = recordTranscriptEntry(
            timestampMs: timestampMs,
            sourceText: key,
            translatedText: existingCached ?? "",
            isRefined: existingCached != nil
        )
    }

    // MARK: - Non-Cancelling Live Cue Queue + Micro-Batch Coalescer

    /// Enqueues a live subtitle cue without cancelling already in-flight cue translations.
    /// If the cue is already cached, delivers synchronously (`returns non-nil`) and invokes `onDelivered`.
    @discardableResult
    public func enqueueLiveCue(
        rawText: String,
        timestampMs: Int64,
        workTitle: String,
        episodeName: String = "",
        mode: AiSubtitleRefinementMode = .replaceMatched,
        style: AiSubtitleDisplayStyle = .bilingualZhTop,
        polishCjkWhenOverwriteMode: Bool = false,
        isPrivateSpace: Bool = false,
        onDelivered: (@Sendable (RealtimeAiCueDelivery) -> Void)? = nil,
        onError: (@Sendable (Error) -> Void)? = nil
    ) -> RealtimeAiCueDelivery? {
        guard !isPrivateSpace else {
            onError?(MarcoError.unsupported("隐私空间已硬性禁用 AI 字幕精译请求"))
            return nil
        }
        let key = Self.normalizeCueText(rawText)
        guard !key.isEmpty else { return nil }

        // 0ms LRU cache hit
        if let hit = cachedLiveDelivery(for: key, timestampMs: timestampMs, style: style) {
            onDelivered?(hit)
            return hit
        }

        // In strict auto-overwrite mode (background passive check), skip already clean CJK lines unless
        // the user explicitly requested refinement (`replaceMatched` / `alwaysRefine` / `polishCjkWhenOverwriteMode`).
        if mode == .overwriteIncomplete && !polishCjkWhenOverwriteMode {
            let needsTranslate = AiSubtitleRefinementService.isCueCorruptedOrIncomplete(key)
                || !AiSubtitleRefinementService.containsCjkCharacters(key)
            if !needsTranslate {
                let entry = recordTranscriptEntry(
                    timestampMs: timestampMs,
                    sourceText: key,
                    translatedText: "",
                    isRefined: false
                )
                let passthrough = RealtimeAiCueDelivery(
                    normalizedKey: key,
                    timestampMs: timestampMs,
                    sourceText: key,
                    translatedText: key,
                    renderedText: key,
                    entry: entry
                )
                onDelivered?(passthrough)
                return passthrough
            }
        }

        // Record source immediately in transcript so UI shows incoming live cue as "精译中…"
        _ = recordTranscriptEntry(
            timestampMs: timestampMs,
            sourceText: key,
            translatedText: "",
            isRefined: false
        )

        let rawLines = key.components(separatedBy: "\n")
        var shouldSpawnWorker = false
        var workerGeneration: UInt64 = 0

        lock.lock()
        workerGeneration = episodeSessionGeneration
        if var inFlight = inFlightJobsByKey[key] {
            if let onDelivered { inFlight.deliveryHandlers.append(onDelivered) }
            if let onError { inFlight.errorHandlers.append(onError) }
            inFlightJobsByKey[key] = inFlight
            lock.unlock()
            return nil
        }
        if let queuedIdx = pendingQueue.firstIndex(where: { $0.normalizedKey == key }) {
            if let onDelivered { pendingQueue[queuedIdx].deliveryHandlers.append(onDelivered) }
            if let onError { pendingQueue[queuedIdx].errorHandlers.append(onError) }
            // Promote re-seen cue to the front so active on-screen dialogue gets priority
            let job = pendingQueue.remove(at: queuedIdx)
            pendingQueue.insert(job, at: 0)
        } else {
            let job = PendingLiveCueJob(
                normalizedKey: key,
                rawLines: rawLines,
                timestampMs: timestampMs,
                workTitle: workTitle,
                episodeName: episodeName,
                style: style,
                isPrivateSpace: isPrivateSpace,
                deliveryHandlers: onDelivered.map { [$0] } ?? [],
                errorHandlers: onError.map { [$0] } ?? []
            )
            // Bounded queue: drop oldest stale unstarted cue if backlog exceeds 18 cues
            if pendingQueue.count >= 18 {
                pendingQueue.removeFirst()
            }
            pendingQueue.append(job)
        }
        if activeWorkerCount < maxConcurrentWorkers {
            activeWorkerCount += 1
            shouldSpawnWorker = true
        }
        lock.unlock()

        if shouldSpawnWorker {
            spawnLiveWorkerTask(forGeneration: workerGeneration)
        }
        return nil
    }

    private func spawnLiveWorkerTask(forGeneration gen: UInt64) {
        let workerId = UUID()
        let task: Task<Void, Never> = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self = self else { return }
            await self.runLiveWorkerLoop(workerId: workerId, expectedGeneration: gen)
        }
        lock.lock()
        if episodeSessionGeneration == gen {
            liveWorkerTasks[workerId] = task
            lock.unlock()
        } else {
            lock.unlock()
            task.cancel()
        }
    }

    private func runLiveWorkerLoop(workerId: UUID, expectedGeneration: UInt64) async {
        while true {
            let batch: [PendingLiveCueJob]
            let contextPairs: [(String, String)]

            lock.lock()
            if episodeSessionGeneration != expectedGeneration || pendingQueue.isEmpty {
                liveWorkerTasks.removeValue(forKey: workerId)
                activeWorkerCount = max(0, activeWorkerCount - 1)
                // If an episode switch queued new cues while this old worker was finishing, spawn a replacement worker!
                let nextGen = episodeSessionGeneration
                let needsReplacement = !pendingQueue.isEmpty && activeWorkerCount < maxConcurrentWorkers
                if needsReplacement {
                    activeWorkerCount += 1
                }
                lock.unlock()
                if needsReplacement {
                    spawnLiveWorkerTask(forGeneration: nextGen)
                }
                return
            }
            // Pop up to `maxMicroBatchSize` compatible jobs for micro-batch LLM coalescing
            let first = pendingQueue.removeFirst()
            var selected: [PendingLiveCueJob] = [first]
            inFlightJobsByKey[first.normalizedKey] = first

            while selected.count < maxMicroBatchSize,
                  let nextIdx = pendingQueue.firstIndex(where: {
                      $0.workTitle == first.workTitle && $0.isPrivateSpace == first.isPrivateSpace
                  })
            {
                let nextJob = pendingQueue.remove(at: nextIdx)
                selected.append(nextJob)
                inFlightJobsByKey[nextJob.normalizedKey] = nextJob
            }
            contextPairs = Array(
                rollingTranscript.suffix(8).compactMap { item -> (String, String)? in
                    guard item.isRefined, !item.translatedText.isEmpty else { return nil }
                    return (item.sourceText, item.translatedText)
                }.suffix(6)
            )
            batch = selected
            lock.unlock()

            do {
                let translations = try await translateMicroBatch(
                    jobs: batch,
                    contextPairs: contextPairs,
                    workTitle: first.workTitle,
                    episodeName: first.episodeName,
                    isPrivateSpace: first.isPrivateSpace
                )

                for job in batch {
                    let finalizedJob: PendingLiveCueJob?
                    lock.lock()
                    let stillValid = (episodeSessionGeneration == expectedGeneration)
                    finalizedJob = inFlightJobsByKey.removeValue(forKey: job.normalizedKey)
                    if stillValid, let polished = translations[job.normalizedKey], !polished.isEmpty {
                        storeInCueCacheLocked(key: job.normalizedKey, value: polished)
                        totalTranslatedCuesCount += 1
                    }
                    lock.unlock()

                    guard stillValid, let activeJob = finalizedJob ?? Optional(job) else { continue }
                    let polished = translations[job.normalizedKey]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    let effectiveTranslated = polished.isEmpty ? job.normalizedKey : polished
                    let entry = recordTranscriptEntry(
                        timestampMs: activeJob.timestampMs,
                        sourceText: activeJob.normalizedKey,
                        translatedText: effectiveTranslated,
                        isRefined: !polished.isEmpty
                    )
                    let delivery = RealtimeAiCueDelivery(
                        normalizedKey: activeJob.normalizedKey,
                        timestampMs: activeJob.timestampMs,
                        sourceText: activeJob.normalizedKey,
                        translatedText: effectiveTranslated,
                        renderedText: entry.renderedText(style: activeJob.style),
                        entry: entry
                    )
                    for handler in activeJob.deliveryHandlers {
                        handler(delivery)
                    }
                }
            } catch {
                for job in batch {
                    lock.lock()
                    let stillValid = (episodeSessionGeneration == expectedGeneration)
                    let finalizedJob = inFlightJobsByKey.removeValue(forKey: job.normalizedKey)
                    lock.unlock()
                    guard stillValid, let activeJob = finalizedJob else { continue }
                    for errHandler in activeJob.errorHandlers {
                        errHandler(error)
                    }
                }
            }
        }
    }

    private func translateMicroBatch(
        jobs: [PendingLiveCueJob],
        contextPairs: [(String, String)],
        workTitle: String,
        episodeName: String,
        isPrivateSpace: Bool
    ) async throws -> [String: String] {
        guard !jobs.isEmpty else { return [:] }
        let contextText: String
        if contextPairs.isEmpty {
            contextText = "无前文"
        } else {
            contextText = contextPairs
                .map { pair in
                    let src = pair.0.replacingOccurrences(of: "\n", with: " ")
                    let dst = pair.1.replacingOccurrences(of: "\n", with: " ")
                    return "\(src) => \(dst)"
                }
                .joined(separator: " | ")
        }

        if jobs.count == 1, let single = jobs.first {
            let isAlreadyCjk = AiSubtitleRefinementService.containsCjkCharacters(single.normalizedKey)
                && !AiSubtitleRefinementService.isCueCorruptedOrIncomplete(single.normalizedKey)
            let sysPrompt = isAlreadyCjk
                ? "你是影视字幕精译润色师。结合前文语境，将当前生硬机翻或口语字幕润色为地道、简练、符合银幕节奏的简体中文；严禁解释或输出任何网址，仅直接输出润色后的中文台词。"
                : "你是影视实时同传字幕精译师。结合影片与前文人称代词语境，将当前外语或残缺台词实时精译为地道自然的简体中文；严禁解释或输出任何网址，仅直接输出精译中文台词。"
            let epPart = episodeName.isEmpty ? "" : " · \(episodeName)"
            let userPrompt = "影片：《\(workTitle)》\(epPart)\n近期对白参考：\(contextText)\n当前台词：\n\(single.normalizedKey)"
            let res = try await aiService.complete(
                systemPrompt: sysPrompt,
                userPrompt: userPrompt,
                preferFastModel: true,
                isPrivateSpace: isPrivateSpace
            )
            var clean = AiService.stripReasoningAndCodeFences(res.text)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if clean.count >= 2 && clean.hasPrefix("\"") && clean.hasSuffix("\"") {
                clean = String(clean.dropFirst().dropLast()).trimmingCharacters(in: .whitespacesAndNewlines)
            }
            guard !clean.isEmpty, !AiService.containsForbiddenUrl(clean) else {
                return [:]
            }
            return [single.normalizedKey: clean]
        }

        let payloadItems: [[String: Any]] = jobs.enumerated().map { offset, job in
            ["i": offset, "t": job.normalizedKey]
        }
        let payloadData = try JSONSerialization.data(withJSONObject: payloadItems, options: [])
        let payloadJson = String(decoding: payloadData, as: UTF8.self)
        let sysPrompt = """
        你是影视实时字幕精译师。结合影片与前文对白语境，将以下连续台词实时精译/润色为自然地道的简体中文：
        1) 外语直接精译为地道中文；生硬机翻中文或残缺错字直接润色修正；
        2) 保持角色称谓、代词与专有名词前后一致，简练符合银幕阅读节奏；
        3) 严格仅输出 JSON 对象：{"items":[{"i":索引,"t":"精译中文"}]}，严禁输出任何网址或多余说明。
        """
        let epPart = episodeName.isEmpty ? "" : " · \(episodeName)"
        let userPrompt = "影片：《\(workTitle)》\(epPart)\n近期对白参考：\(contextText)\n待精译队列：\n\(payloadJson)"
        let res = try await aiService.complete(
            systemPrompt: sysPrompt,
            userPrompt: userPrompt,
            preferFastModel: true,
            isPrivateSpace: isPrivateSpace
        )
        let parsed = AiSubtitleRefinementService.parseBatchRefinementJson(res.text)
        var mapped: [String: String] = [:]
        for (offset, job) in jobs.enumerated() {
            if let text = parsed[offset]?.trimmingCharacters(in: .whitespacesAndNewlines),
               !text.isEmpty,
               !AiService.containsForbiddenUrl(text)
            {
                mapped[job.normalizedKey] = text
            }
        }
        return mapped
    }

    // MARK: - Playhead-Anchored Sliding-Window Document Translator (Seek-Responsive)

    /// Starts or restarts sliding-window AI refinement over a parsed `.srt`/`.vtt`/`.ass` subtitle track.
    /// Translates a compact urgent batch (`6` cues) right at `initialPlayheadMs` first so bilingual subtitles
    /// appear on screen in ~1–2s, then streams lookahead batches (`14` cues), dynamically jumping to the new
    /// playhead whenever `updatePlayheadPosition(_:)` detects a seek into an untranslated region.
    public func startDocumentSlidingWindowTranslation(
        rawSubtitle: String,
        workTitle: String,
        episodeName: String = "",
        mode: AiSubtitleRefinementMode,
        style: AiSubtitleDisplayStyle,
        videoDurationMs: Int64 = 0,
        initialPlayheadMs: Int64 = 0,
        polishWhenAllCjk: Bool = true,
        urgentBatchSize: Int = 6,
        lookaheadBatchSize: Int = 14,
        isPrivateSpace: Bool = false,
        onBatchProgress: @escaping @Sendable (Int, Int, [SubtitleCueItem]) -> Void,
        onCompleted: @escaping @Sendable (AiSubtitleRefinementResult) -> Void,
        onFailed: @escaping @Sendable (Error) -> Void
    ) {
        guard !isPrivateSpace else {
            onFailed(MarcoError.unsupported("隐私空间已硬性禁用 AI 字幕精译请求"))
            return
        }
        let parsed = SubtitleDocumentCodec.parse(rawSubtitle)
        let report = AiSubtitleRefinementService.analyzeCompleteness(cues: parsed, videoDurationMs: videoDurationMs)
        guard !parsed.isEmpty else {
            onFailed(MarcoError.invalidFormat("当前字幕内容为空或格式无法解析"))
            return
        }

        var prefilled = parsed
        var alreadyTranslated = Set<Int>()
        lock.lock()
        for idx in prefilled.indices {
            let norm = Self.normalizeCueText(prefilled[idx].text)
            if let cached = cueCache[norm], !cached.isEmpty {
                prefilled[idx].translatedText = cached
                alreadyTranslated.insert(idx)
            }
        }
        lock.unlock()

        let shouldRefineAll = (mode == .replaceMatched || mode == .alwaysRefine)
        var targets: [Int]
        if shouldRefineAll {
            targets = Array(prefilled.indices)
        } else {
            let incomplete = prefilled.indices.filter { idx in
                let txt = prefilled[idx].text
                return AiSubtitleRefinementService.isCueCorruptedOrIncomplete(txt)
                    || !AiSubtitleRefinementService.containsCjkCharacters(txt)
            }
            if !incomplete.isEmpty {
                targets = incomplete
            } else if report.isIncomplete || polishWhenAllCjk {
                targets = Array(prefilled.indices)
            } else {
                targets = []
            }
        }

        let previousTask: Task<Void, Never>?
        let activeGen: UInt64
        lock.lock()
        documentGeneration &+= 1
        activeGen = documentGeneration
        previousTask = documentTask
        workingDocumentCues = prefilled
        translatedDocumentIndices = alreadyTranslated
        targetDocumentIndices = targets
        latestPlayheadMs = max(0, initialPlayheadMs)
        lastAnchoredPlayheadMs = max(0, initialPlayheadMs)
        playheadReanchorRequested = false
        lock.unlock()
        previousTask?.cancel()

        if !alreadyTranslated.isEmpty {
            seedTranscriptAroundPlayhead(cues: prefilled, playheadMs: initialPlayheadMs)
            onBatchProgress(alreadyTranslated.count, max(1, targets.count), prefilled)
        }

        let remainingCount = targets.filter { !alreadyTranslated.contains($0) }.count
        if remainingCount == 0 {
            let srt = SubtitleDocumentCodec.serializeSrt(prefilled, style: style)
            let vtt = SubtitleDocumentCodec.serializeWebVtt(prefilled, style: style)
            onCompleted(
                AiSubtitleRefinementResult(
                    cues: prefilled,
                    srtText: srt,
                    webVttText: vtt,
                    report: report,
                    replacedOriginal: shouldRefineAll && !alreadyTranslated.isEmpty,
                    overwroteIncomplete: !shouldRefineAll && !alreadyTranslated.isEmpty,
                    refinedCount: alreadyTranslated.count
                )
            )
            return
        }

        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self = self else { return }
            await self.runDocumentSlidingWindowLoop(
                expectedGeneration: activeGen,
                workTitle: workTitle,
                episodeName: episodeName,
                mode: mode,
                style: style,
                report: report,
                urgentBatchSize: max(2, min(urgentBatchSize, 10)),
                lookaheadBatchSize: max(4, min(lookaheadBatchSize, 24)),
                isPrivateSpace: isPrivateSpace,
                onBatchProgress: onBatchProgress,
                onCompleted: onCompleted,
                onFailed: onFailed
            )
        }
        lock.lock()
        if documentGeneration == activeGen {
            documentTask = task
        } else {
            task.cancel()
        }
        lock.unlock()
    }

    /// Updates the current playback timestamp (`positionMs`) so any ongoing sliding-window document
    /// translation immediately jumps its next batch to the user's new playhead on seek!
    public func updatePlayheadPosition(_ positionMs: Int64) {
        let clamped = max(0, positionMs)
        var snapshotToSeed: [SubtitleCueItem]?
        lock.lock()
        latestPlayheadMs = clamped
        if !workingDocumentCues.isEmpty, abs(clamped - lastAnchoredPlayheadMs) >= 12_000 {
            // Check whether the cue at or immediately after `clamped` is still untranslated
            if let nextIdx = workingDocumentCues.firstIndex(where: { $0.endMs >= clamped }),
               targetDocumentIndices.contains(nextIdx),
               !translatedDocumentIndices.contains(nextIdx)
            {
                playheadReanchorRequested = true
                lastAnchoredPlayheadMs = clamped
            }
            snapshotToSeed = workingDocumentCues
        }
        lock.unlock()

        if let cues = snapshotToSeed {
            seedTranscriptAroundPlayhead(cues: cues, playheadMs: clamped)
        }
    }

    private func runDocumentSlidingWindowLoop(
        expectedGeneration: UInt64,
        workTitle: String,
        episodeName: String,
        mode: AiSubtitleRefinementMode,
        style: AiSubtitleDisplayStyle,
        report: SubtitleCompletenessReport,
        urgentBatchSize: Int,
        lookaheadBatchSize: Int,
        isPrivateSpace: Bool,
        onBatchProgress: @escaping @Sendable (Int, Int, [SubtitleCueItem]) -> Void,
        onCompleted: @escaping @Sendable (AiSubtitleRefinementResult) -> Void,
        onFailed: @escaping @Sendable (Error) -> Void
    ) async {
        var isFirstUrgentSlice = true

        while !Task.isCancelled {
            let nextSlice: [Int]
            let currentCuesSnapshot: [SubtitleCueItem]
            let totalTargetsCount: Int
            let playheadSnap: Int64
            let useFastModel: Bool
            let contextPairs: [(String, String)]

            lock.lock()
            guard documentGeneration == expectedGeneration else {
                lock.unlock()
                return
            }
            let remaining = targetDocumentIndices.filter { !translatedDocumentIndices.contains($0) }
            totalTargetsCount = targetDocumentIndices.count
            if remaining.isEmpty {
                let finalCues = workingDocumentCues
                lock.unlock()

                let refinedTotal = finalCues.filter {
                    !(($0.translatedText ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }.count
                let shouldRefineAll = (mode == .replaceMatched || mode == .alwaysRefine)
                let srt = SubtitleDocumentCodec.serializeSrt(finalCues, style: style)
                let vtt = SubtitleDocumentCodec.serializeWebVtt(finalCues, style: style)
                onCompleted(
                    AiSubtitleRefinementResult(
                        cues: finalCues,
                        srtText: srt,
                        webVttText: vtt,
                        report: report,
                        replacedOriginal: shouldRefineAll && refinedTotal > 0,
                        overwroteIncomplete: (!shouldRefineAll || report.isIncomplete) && refinedTotal > 0,
                        refinedCount: refinedTotal
                    )
                )
                return
            }

            playheadSnap = latestPlayheadMs
            let wasReanchored = playheadReanchorRequested
            playheadReanchorRequested = false
            lastAnchoredPlayheadMs = playheadSnap

            let desiredSize = (isFirstUrgentSlice || wasReanchored) ? urgentBatchSize : lookaheadBatchSize
            useFastModel = (isFirstUrgentSlice || wasReanchored)
            isFirstUrgentSlice = false

            // Pick the first untranslated target cue at or after `playheadSnap` (wrapping backward only after forward lookahead finishes)
            let anchorPosInRemaining: Int = {
                if let fwd = remaining.firstIndex(where: { workingDocumentCues[$0].endMs >= playheadSnap }) {
                    return fwd
                }
                return max(0, remaining.count - desiredSize)
            }()
            let endPos = min(remaining.count, anchorPosInRemaining + desiredSize)
            nextSlice = Array(remaining[anchorPosInRemaining..<endPos])
            currentCuesSnapshot = workingDocumentCues

            // Gather up to 4 preceding translated cues near `nextSlice.first` for character/pronoun continuity
            var nearContext: [(String, String)] = []
            if let firstCueIdx = nextSlice.first, firstCueIdx > 0 {
                let lower = max(0, firstCueIdx - 6)
                for cIdx in lower..<firstCueIdx {
                    let c = workingDocumentCues[cIdx]
                    if let translated = c.translatedText?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !translated.isEmpty
                    {
                        nearContext.append((c.text, translated))
                    }
                }
            }
            contextPairs = Array(nearContext.suffix(4))
            lock.unlock()

            do {
                try Task.checkCancellation()
                let payloadItems: [[String: Any]] = nextSlice.map { idx in
                    ["i": idx, "t": currentCuesSnapshot[idx].text]
                }
                let payloadData = try JSONSerialization.data(withJSONObject: payloadItems, options: [])
                let payloadJson = String(decoding: payloadData, as: UTF8.self)
                let ctxLine = contextPairs.isEmpty
                    ? ""
                    : "\n前文参考：" + contextPairs.map {
                        "\($0.0.replacingOccurrences(of: "\n", with: " ")) => \($0.1.replacingOccurrences(of: "\n", with: " "))"
                    }.joined(separator: " | ")

                let sysPrompt = """
                你是影视字幕专业精译师。结合影片语境与口语节奏，将以下字幕条目实时精译/润色为自然地道的简体中文：
                1) 外语、机翻生硬、错字乱码或残缺条目请直接精译覆盖修正；
                2) 保留专有名词与人称一致性，对白简练符合银幕阅读节奏；
                3) 严格仅输出 JSON 对象：{"items":[{"i":原索引,"t":"精译中文"}]}，严禁输出任何网址或解释。
                """
                let epPart = episodeName.isEmpty ? "" : " \(episodeName)"
                let userPrompt = "影片：《\(workTitle)》\(epPart)\(ctxLine)\n当前时间锚点：\(Self.formatTimestamp(ms: playheadSnap))\n字幕片段：\n\(payloadJson)"
                let completion = try await aiService.complete(
                    systemPrompt: sysPrompt,
                    userPrompt: userPrompt,
                    preferFastModel: useFastModel,
                    isPrivateSpace: isPrivateSpace
                )
                try Task.checkCancellation()

                let translatedMap = AiSubtitleRefinementService.parseBatchRefinementJson(completion.text)
                let updatedCuesSnapshot: [SubtitleCueItem]
                let completedTargetsCount: Int
                let currentPlayheadNow: Int64

                lock.lock()
                guard documentGeneration == expectedGeneration else {
                    lock.unlock()
                    return
                }
                for idx in nextSlice {
                    if let polished = translatedMap[idx]?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !polished.isEmpty,
                       !AiService.containsForbiddenUrl(polished)
                    {
                        workingDocumentCues[idx].translatedText = polished
                        let norm = Self.normalizeCueText(workingDocumentCues[idx].text)
                        if !norm.isEmpty {
                            storeInCueCacheLocked(key: norm, value: polished)
                        }
                        totalTranslatedCuesCount += 1
                    }
                    // Mark index processed so malformed/empty single lines never spin in an infinite loop
                    translatedDocumentIndices.insert(idx)
                }
                updatedCuesSnapshot = workingDocumentCues
                completedTargetsCount = translatedDocumentIndices.count
                currentPlayheadNow = latestPlayheadMs
                lock.unlock()

                seedTranscriptAroundPlayhead(cues: updatedCuesSnapshot, playheadMs: currentPlayheadNow)
                onBatchProgress(completedTargetsCount, max(1, totalTargetsCount), updatedCuesSnapshot)
            } catch is CancellationError {
                return
            } catch {
                lock.lock()
                let stillActive = (documentGeneration == expectedGeneration)
                lock.unlock()
                if stillActive && !Task.isCancelled {
                    onFailed(error)
                }
                return
            }
        }
    }

    private func seedTranscriptAroundPlayhead(cues: [SubtitleCueItem], playheadMs: Int64) {
        guard !cues.isEmpty else { return }
        let anchorIdx = cues.firstIndex(where: { $0.endMs >= playheadMs }) ?? max(0, cues.count - 1)
        let lower = max(0, anchorIdx - 8)
        let upper = min(cues.count - 1, anchorIdx + 3)
        guard lower <= upper else { return }

        var entries: [DialogueTranscriptEntry] = []
        for idx in lower...upper {
            let cue = cues[idx]
            let src = Self.normalizeCueText(cue.text)
            guard !src.isEmpty else { continue }
            let dst = (cue.translatedText ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            entries.append(
                DialogueTranscriptEntry(
                    id: "doc_\(cue.index)_\(cue.startMs)",
                    timestampMs: cue.startMs,
                    sourceText: src,
                    translatedText: dst,
                    isRefined: !dst.isEmpty
                )
            )
        }
        guard !entries.isEmpty else { return }

        let callback: (@Sendable ([DialogueTranscriptEntry], Int) -> Void)?
        let snap: [DialogueTranscriptEntry]
        let countSnap: Int
        lock.lock()
        rollingTranscript = entries
        snap = rollingTranscript
        countSnap = totalTranslatedCuesCount
        callback = transcriptUpdatedHandler
        lock.unlock()
        callback?(snap, countSnap)
    }

    // MARK: - Practical Contextual AI Companion Skills (Slang Explainer, Live Scene Insight, Contextual Q&A)

    /// 1-Tap explanation of idioms, puns, cultural references, or plot subtext in a specific subtitle line.
    public func explainDialogueCue(
        cueText: String,
        translatedText: String = "",
        workTitle: String,
        episodeName: String = "",
        timestampMs: Int64 = 0,
        isPrivateSpace: Bool = false
    ) async throws -> RealtimeAiDialogueExplanation {
        guard !isPrivateSpace else {
            throw MarcoError.unsupported("隐私空间已硬性禁用外部 AI 联网请求")
        }
        let cleanCue = Self.normalizeCueText(cueText)
        guard !cleanCue.isEmpty else {
            throw MarcoError.invalidFormat("暂无可解析的当前台词")
        }
        let recentLines = transcriptSnapshot().suffix(8).map { item -> String in
            let dst = item.translatedText.isEmpty ? "" : "（\(item.translatedText)）"
            return "[\(item.formattedTimestamp)] \(item.sourceText)\(dst)"
        }.joined(separator: "\n")

        let sys = """
        你是精通双语俚语与影视潜台词的伴看顾问。针对用户点选的台词，结合上下文给出简洁实用的解析，严禁剧透后续未播结局，严禁输出任何网址。
        仅输出合法 JSON：{"literal":"一句话地道释义(40字内)","subtext":"当前语境与潜台词(70字内)","culturalNote":"俚语/双关/文化梗科普(无特殊梗则写日常口语表达，60字内)"}。
        """
        let epPart = episodeName.isEmpty ? "" : " · \(episodeName)"
        let transPart = translatedText.isEmpty ? "" : "\n当前译文：\(translatedText)"
        let user = "作品：《\(workTitle)》\(epPart) @ \(Self.formatTimestamp(ms: timestampMs))\n近期对白：\n\(recentLines.isEmpty ? "无" : recentLines)\n目标台词：\(cleanCue)\(transPart)"
        let res = try await aiService.complete(
            systemPrompt: sys,
            userPrompt: user,
            preferFastModel: true,
            isPrivateSpace: isPrivateSpace
        )
        guard let slice = AiService.extractJsonObjectSlice(res.text),
              let obj = (try? JSONSerialization.jsonObject(with: Data(slice.utf8))) as? [String: Any]
        else {
            let plain = AiService.stripReasoningAndCodeFences(res.text).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !plain.isEmpty, !AiService.containsForbiddenUrl(plain) else {
                throw MarcoError.invalidFormat("未能解析台词梗科普结果")
            }
            return RealtimeAiDialogueExplanation(
                sourceText: cleanCue,
                literalMeaningZh: translatedText.isEmpty ? cleanCue : translatedText,
                contextAndSubtextZh: plain,
                culturalOrSlangNoteZh: "结合上下文语境解读"
            )
        }
        let literal = ((obj["literal"] ?? obj["meaning"]) as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let subtext = ((obj["subtext"] ?? obj["context"]) as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let note = ((obj["culturalNote"] ?? obj["note"]) as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let combined = "\(literal) \(subtext) \(note)"
        if AiService.containsForbiddenUrl(combined) {
            throw MarcoError.invalidFormat("台词解析包含不安全链接，已拦截")
        }
        return RealtimeAiDialogueExplanation(
            sourceText: cleanCue,
            literalMeaningZh: literal.isEmpty ? (translatedText.isEmpty ? "直译见原句" : translatedText) : literal,
            contextAndSubtextZh: subtext.isEmpty ? "承接当前角色对话情绪推进剧情。" : subtext,
            culturalOrSlangNoteZh: note.isEmpty ? "自然口语化表达。" : note
        )
    }

    /// 1-Tap live scene analysis grounded in the current playhead timestamp AND the last 12 lines of live dialogue.
    public func analyzeCurrentScene(
        workTitle: String,
        episodeName: String = "",
        episodeNumber: Int = 1,
        timestampMs: Int64,
        overview: String = "",
        spoilerFree: Bool = true,
        isPrivateSpace: Bool = false
    ) async throws -> RealtimeAiSceneInsight {
        guard !isPrivateSpace else {
            throw MarcoError.unsupported("隐私空间已硬性禁用外部 AI 联网请求")
        }
        let tsLabel = Self.formatTimestamp(ms: timestampMs)
        let recentLines = transcriptSnapshot().suffix(12).map { item -> String in
            let dst = item.translatedText.isEmpty ? "" : " -> \(item.translatedText)"
            return "[\(item.formattedTimestamp)] \(item.sourceText)\(dst)"
        }.joined(separator: "\n")

        let spoilerRule = spoilerFree
            ? "严禁泄露当前时间点（第 \(max(1, episodeNumber)) 集 \(tsLabel)）之后的反转、结局或角色生死！"
            : "可结合全剧脉络点出伏笔呼应。"
        let sys = """
        你是沉浸式影院实时伴看导览员。结合当前播放时间点与刚刚出现的真实字幕对白，解读此刻的场面焦点与潜台词细节。\(spoilerRule)严禁输出任何网址。
        仅输出合法 JSON：{"sceneSummary":"当前片段正在发生的核心看点(80字内)","subtext":"细节伏笔与人物心理博弈(90字内)","emotionTone":"氛围关键词(12字内)"}。
        """
        let epPart = episodeName.isEmpty ? "第 \(max(1, episodeNumber)) 集" : episodeName
        let dialogueBlock = recentLines.isEmpty ? "（当前片段暂无软字幕对白，请结合作品与集数节点导览）" : recentLines
        let user = "作品：《\(workTitle)》（\(epPart) · 进度 \(tsLabel)）\n作品简介：\(overview.isEmpty ? "暂无" : overview)\n刚刚播放的实时对白：\n\(dialogueBlock)"
        let res = try await aiService.complete(
            systemPrompt: sys,
            userPrompt: user,
            preferFastModel: true,
            isPrivateSpace: isPrivateSpace
        )
        guard let slice = AiService.extractJsonObjectSlice(res.text),
              let obj = (try? JSONSerialization.jsonObject(with: Data(slice.utf8))) as? [String: Any]
        else {
            let plain = AiService.stripReasoningAndCodeFences(res.text).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !plain.isEmpty, !AiService.containsForbiddenUrl(plain) else {
                throw MarcoError.invalidFormat("未能解析当前片段导览")
            }
            return RealtimeAiSceneInsight(
                timestampLabel: tsLabel,
                sceneSummaryZh: plain,
                subtextAndForeshadowingZh: "已启用防剧透保护，仅分析至当前进度。",
                emotionToneZh: "沉浸观影"
            )
        }
        let summary = (obj["sceneSummary"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let subtext = (obj["subtext"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let tone = (obj["emotionTone"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "剧情推进"
        if AiService.containsForbiddenUrl("\(summary) \(subtext) \(tone)") {
            throw MarcoError.invalidFormat("片段导览包含不安全链接，已拦截")
        }
        return RealtimeAiSceneInsight(
            timestampLabel: tsLabel,
            sceneSummaryZh: summary.isEmpty ? "《\(workTitle)》当前节点正在推进核心人物冲突。" : summary,
            subtextAndForeshadowingZh: subtext.isEmpty ? "留意角色台词中的停顿与立场微妙变化。" : subtext,
            emotionToneZh: tone.isEmpty ? "沉浸伴看" : tone
        )
    }

    /// Multi-turn contextual Q&A grounded automatically in current playback time and live subtitle dialogue.
    public func askContextualWatchQuestion(
        question: String,
        workTitle: String,
        episodeName: String = "",
        episodeNumber: Int = 1,
        timestampMs: Int64,
        overview: String = "",
        spoilerFree: Bool = true,
        previousTurns: [(String, String)] = [],
        isPrivateSpace: Bool = false
    ) async throws -> RealtimeAiWatchAnswer {
        guard !isPrivateSpace else {
            throw MarcoError.unsupported("隐私空间已硬性禁用外部 AI 联网请求")
        }
        let cleanQ = question.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanQ.isEmpty else {
            throw MarcoError.invalidFormat("请输入您想了解的剧情或台词问题")
        }
        let tsLabel = Self.formatTimestamp(ms: timestampMs)
        let recentLines = transcriptSnapshot().suffix(10).map { item -> String in
            let dst = item.translatedText.isEmpty ? "" : "（\(item.translatedText)）"
            return "[\(item.formattedTimestamp)] \(item.sourceText)\(dst)"
        }.joined(separator: "\n")
        let historyText = previousTurns.suffix(3).map {
            "问：\($0.0)\n答：\($0.1)"
        }.joined(separator: "\n---\n")

        let spoilerGuard = spoilerFree
            ? "严守防剧透底线：观众当前仅看到第 \(max(1, episodeNumber)) 集 \(tsLabel)，绝对不要透露后续反转或结局。"
            : "观众允许结合完整剧情作答。"
        let sys = "你是贴心的私人影院伴看助手。结合当前播放时间点与刚刚出现的实时字幕对白，用简明、好读的中文直接回答问题（控制在 160 字以内），\(spoilerGuard)严禁输出任何网址。"
        let epPart = episodeName.isEmpty ? "第 \(max(1, episodeNumber)) 集" : episodeName
        var user = "作品：《\(workTitle)》（\(epPart) · 当前进度 \(tsLabel)）"
        if !overview.isEmpty {
            user += "\n简介：\(overview)"
        }
        if !recentLines.isEmpty {
            user += "\n刚刚出现的字幕对白：\n\(recentLines)"
        }
        if !historyText.isEmpty {
            user += "\n前序对话：\n\(historyText)"
        }
        user += "\n当前提问：\(cleanQ)"

        let res = try await aiService.complete(
            systemPrompt: sys,
            userPrompt: user,
            preferFastModel: true,
            isPrivateSpace: isPrivateSpace
        )
        let cleanAns = AiService.stripReasoningAndCodeFences(res.text)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanAns.isEmpty, !AiService.containsForbiddenUrl(cleanAns) else {
            throw MarcoError.invalidFormat("AI 回答为空或包含不安全链接，已拦截")
        }
        return RealtimeAiWatchAnswer(
            question: cleanQ,
            answerZh: cleanAns,
            timestampLabel: tsLabel
        )
    }

    // MARK: - Internal Helpers

    private func storeInCueCacheLocked(key: String, value: String) {
        if cueCache[key] == nil {
            cueCacheOrder.append(key)
            if cueCacheOrder.count > maxCachedCues {
                let dropCount = max(1, maxCachedCues / 6)
                let evicted = cueCacheOrder.prefix(dropCount)
                for k in evicted {
                    cueCache.removeValue(forKey: k)
                }
                cueCacheOrder.removeFirst(min(dropCount, cueCacheOrder.count))
            }
        }
        cueCache[key] = value
    }

    private func recordTranscriptEntry(
        timestampMs: Int64,
        sourceText: String,
        translatedText: String,
        isRefined: Bool
    ) -> DialogueTranscriptEntry {
        let entry: DialogueTranscriptEntry
        let snap: [DialogueTranscriptEntry]
        let countSnap: Int
        let callback: (@Sendable ([DialogueTranscriptEntry], Int) -> Void)?

        lock.lock()
        if let existingIdx = rollingTranscript.lastIndex(where: { $0.sourceText == sourceText }) {
            var updated = rollingTranscript[existingIdx]
            if !translatedText.isEmpty {
                updated.translatedText = translatedText
            }
            if isRefined {
                updated.isRefined = true
            }
            rollingTranscript[existingIdx] = updated
            entry = updated
        } else {
            let created = DialogueTranscriptEntry(
                timestampMs: timestampMs,
                sourceText: sourceText,
                translatedText: translatedText,
                isRefined: isRefined
            )
            rollingTranscript.append(created)
            if rollingTranscript.count > maxTranscriptEntries {
                rollingTranscript.removeFirst(rollingTranscript.count - maxTranscriptEntries)
            }
            entry = created
        }
        snap = rollingTranscript
        countSnap = totalTranslatedCuesCount
        callback = transcriptUpdatedHandler
        lock.unlock()

        callback?(snap, countSnap)
        return entry
    }
}
