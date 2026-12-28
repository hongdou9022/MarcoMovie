// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Each episode gets at most one vote per boundary. Only user gestures are observations.
public struct SeriesSkipLearning: Codable, Sendable {
    public enum Boundary: String, Codable, Sendable { case opening, credits }
    private struct Sample: Codable, Sendable {
        let episode: Int
        let boundary: Boundary
        let seconds: Int
        let runtime: Int64
    }
    private var samples: [Sample] = []
    public init() {}

    public mutating func clear(_ boundary: Boundary) {
        samples.removeAll { $0.boundary == boundary }
    }

    @discardableResult
    public mutating func observe(episode: Int, duration: Int64, position: Int64, seekTarget: Int64?) -> Bool {
        guard (1...100_000).contains(episode), (480_000...14_400_000).contains(duration),
              (0..<duration).contains(position) else { return false }
        let boundary: Boundary
        let interval: Int64
        if let seekTarget {
            guard position <= 15_000, (25_000...210_000).contains(seekTarget),
                  seekTarget - position >= 20_000 else { return false }
            boundary = .opening
            interval = seekTarget
        } else {
            boundary = .credits
            interval = duration - position
            guard (20_000...180_000).contains(interval) else { return false }
        }
        guard interval <= duration / 4 else { return false }
        samples.removeAll { $0.episode == episode && $0.boundary == boundary }
        samples.append(Sample(episode: episode, boundary: boundary, seconds: Int(interval / 1000), runtime: duration))
        samples = Array(samples.suffix(16))
        return true
    }

    public func prediction(_ boundary: Boundary, duration: Int64) -> Int? {
        guard (480_000...14_400_000).contains(duration) else { return nil }
        let values = samples.filter {
            $0.boundary == boundary && (20...210).contains($0.seconds)
                && (duration - duration / 8...duration + duration / 8).contains($0.runtime)
                && Int64($0.seconds) * 1000 <= duration / 4
        }.suffix(5)
        guard Set(values.map(\.episode)).count >= 3 else { return nil }
        let sorted = values.map(\.seconds).sorted()
        let median = sorted[sorted.count / 2]
        let group = sorted.filter { abs($0 - median) <= 5 }
        guard group.count >= max(3, sorted.count - 1) else { return nil }
        // Keep a small margin of extra footage at either end.
        return max(0, group[group.count / 2] - 2)
    }
}

public enum SubtitleLanguage {
    /// Store language tags only. Provider-specific track IDs are valid for one file.
    public static func tag(_ language: String, title: String) -> String? {
        let raw = language.lowercased().replacingOccurrences(of: "_", with: "-")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let label = String(title.prefix(128)).lowercased()
        let parts = label.components(separatedBy: CharacterSet.alphanumerics.inverted)
        let base = raw.components(separatedBy: "-")[0]
        let aliases = ["chi": "zh", "zho": "zh", "chs": "zh", "cht": "zh", "cmn": "zh",
                       "eng": "en", "jpn": "ja", "kor": "ko", "fra": "fr", "fre": "fr",
                       "deu": "de", "ger": "de", "spa": "es", "rus": "ru", "por": "pt"]
        var result = aliases[base] ?? base
        if result.utf8.count != 2 || !result.utf8.allSatisfy({ (97...122).contains($0) }) {
            if label.contains("中") || label.contains("简") || label.contains("繁")
                || parts.contains(where: { ["zh","chs","cht","chinese","hans","hant"].contains($0) }) { result = "zh" }
            else if label.contains("英") || parts.contains(where: { ["en","eng","english"].contains($0) }) { result = "en" }
            else if label.contains("日语") || label.contains("日文") || parts.contains("japanese") { result = "ja" }
            else if label.contains("韩") || parts.contains("korean") { result = "ko" }
            else { return nil }
        }
        if result == "zh" {
            if ["zh-tw","zh-hk","zh-hant","cht"].contains(raw) || label.contains("繁")
                || parts.contains("cht") || parts.contains("hant") { return "zh-Hant" }
            if ["zh-cn","zh-sg","zh-hans","chs"].contains(raw) || label.contains("简") || label.contains("簡")
                || parts.contains("chs") || parts.contains("hans") { return "zh-Hans" }
        }
        return result
    }
}

/// Positive delay displays text later. Times are milliseconds in the original media clock.
public struct SubtitleTiming: Sendable {
    public private(set) var delay: Int64 = 0
    public private(set) var scale: Double = 1
    private var anchor: (cue: Int64, media: Int64)?
    public init() {}

    public func cueTime(at media: Int64) -> Int64 {
        let time = (Double(media) - Double(delay)) / scale
        return Int64(min(864_000_000, max(-600_000, time)).rounded())
    }

    public mutating func shift(by amount: Int64) {
        delay = min(600_000, max(-600_000, delay + min(600_000, max(-600_000, amount))))
        anchor = nil
    }

    /// With two distant points also correct frame-rate drift. Reject incompatible cuts.
    @discardableResult
    public mutating func align(cue: Int64, media: Int64) -> Bool {
        guard (0...864_000_000).contains(cue), (0...864_000_000).contains(media),
              abs(cue - media) <= 600_000 else { return false }
        var ratio = 1.0
        if let anchor, abs(cue - anchor.cue) >= 60_000 {
            ratio = Double(media - anchor.media) / Double(cue - anchor.cue)
            guard (0.94...1.06).contains(ratio) else { return false }
        }
        let offset = media - Int64((Double(cue) * ratio).rounded())
        guard abs(offset) <= 600_000 else { return false }
        anchor = (cue, media)
        scale = ratio
        delay = offset
        return true
    }

    public struct Reference: Sendable {
        private var lines: [(key: String, time: Int64)] = []
        public init() {}

        private func key(_ text: String) -> String? {
            guard text.utf8.count <= 512 else { return nil }
            let clean = text.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).joined()
            return clean.count >= 6 ? clean : nil
        }

        public mutating func note(_ text: String, at time: Int64) {
            guard (0...864_000_000).contains(time), let key = key(text), lines.last?.key != key else { return }
            lines.append((key, time))
            if lines.count > 64 { lines.removeFirst() }
        }

        /// Repeated dialog, short phrases and isolated matches are insufficient evidence.
        public func estimate<C: Collection>(in cues: C, time: (C.Element) -> Int64,
                                             text: (C.Element) -> String) -> Int64? {
            guard lines.count >= 4, cues.count <= 12_000 else { return nil }
            let reference = Dictionary(grouping: lines, by: \.key).filter { $0.value.count == 1 }
            var offsets: [String: Int64] = [:]
            var repeated = Set<String>()
            for cue in cues {
                let start = time(cue)
                guard (0...864_000_000).contains(start), let id = key(text(cue)),
                      let match = reference[id]?.first else { continue }
                if offsets.updateValue(match.time - start, forKey: id) != nil { repeated.insert(id) }
            }
            let sorted = offsets.filter { !repeated.contains($0.key) }.values.sorted()
            guard sorted.count >= 4 else { return nil }
            let median = sorted[sorted.count / 2]
            guard (500...120_000).contains(abs(median)),
                  sorted.filter({ abs($0 - median) < 400 }).count >= max(4, sorted.count * 4 / 5) else { return nil }
            return median
        }
    }
}
