// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

public struct EpisodeChapter: Equatable, Sendable {
    public let startMs: Int64
    public let title: String

    public init?(seconds: Double, title: String) {
        guard seconds.isFinite, (0..<864_000).contains(seconds) else { return nil }
        self.startMs = Int64((seconds * 1000).rounded())
        self.title = title
    }
}

/// Media-time boundaries. A named interval needs a real end marker. Never infer
/// the end of a cold open or the absence of a post-credit scene from duration.
public struct EpisodeContinuity: Sendable {
    public enum Destination: Equatable, Sendable {
        case stop, replay, episode(Int)
    }

    public static func destination(index: Int, count: Int, autoNext: Bool, repeatMode: String,
                                   sleepAtEnd: Bool) -> Destination {
        guard !sleepAtEnd, autoNext, (0..<count).contains(index) else { return .stop }
        if repeatMode == "one" { return .replay }
        if index + 1 < count { return .episode(index + 1) }
        if repeatMode == "all" { return count == 1 ? .replay : .episode(0) }
        return .stop
    }

    public let intro: Range<Int64>?
    public let outroStartMs: Int64?
    public let durationMs: Int64

    public init(durationMs: Int64, chapters: [EpisodeChapter], introSeconds: Int, outroSeconds: Int,
                useChapters: Bool) {
        self.durationMs = max(0, durationMs)
        guard durationMs > 30_000 else {
            intro = nil
            outroStartMs = nil
            return
        }
        var opening: Range<Int64>?
        var ending: Int64?
        let manualIntro = Int64(min(600, max(0, introSeconds))) * 1000
        let manualOutro = Int64(min(600, max(0, outroSeconds))) * 1000
        if manualIntro > 0, manualIntro + 10_000 < durationMs { opening = 0..<manualIntro }
        if manualOutro > 0, manualOutro + 30_000 < durationMs { ending = durationMs - manualOutro }

        if useChapters, chapters.count <= 128,
           zip(chapters, chapters.dropFirst()).allSatisfy({ $0.startMs < $1.startMs }),
           (chapters.last?.startMs ?? 0) < durationMs {
            for (i, chapter) in chapters.enumerated() {
                let name = chapter.title.lowercased().components(separatedBy: .whitespacesAndNewlines).joined()
                let start = chapter.startMs
                if manualIntro == 0, opening == nil, i + 1 < chapters.count,
                   start <= min(600_000, durationMs / 4),
                   ["op", "opening", "intro", "openingcredits", "片头", "片头曲", "オープニング"].contains(name) {
                    let end = chapters[i + 1].startMs
                    if (5_000...300_000).contains(end - start), end < durationMs / 2 {
                        opening = start..<end
                    }
                }
                if manualOutro == 0, i + 1 == chapters.count, start >= durationMs - durationMs / 4,
                   (5_000...360_000).contains(durationMs - start),
                   ["ed", "ending", "outro", "endcredits", "credits", "片尾", "片尾曲", "エンディング"].contains(name) {
                    ending = start
                }
            }
        }
        if let opening, let ending, opening.upperBound + 10_000 > ending {
            self.intro = nil
            self.outroStartMs = nil
        } else {
            self.intro = opening
            self.outroStartMs = ending
        }
    }

    /// Roughly 30 seconds of wall time, bounded to avoid opening signed URLs
    /// too early. Short clips never launch a chain of speculative requests.
    public func shouldPrepare(positionMs: Int64, rate: Double) -> Bool {
        let boundary = outroStartMs ?? durationMs
        guard boundary > 30_000, positionMs >= 0, positionMs < boundary else { return false }
        let lead = Int64(30_000 * (rate.isFinite ? min(2, max(0.5, rate)) : 1))
        return boundary - positionMs <= min(lead, boundary / 2)
    }

    public func introTarget(at positionMs: Int64) -> Int64? {
        guard let intro, intro.contains(positionMs), intro.upperBound - positionMs > 1_500 else { return nil }
        return intro.upperBound
    }
}
