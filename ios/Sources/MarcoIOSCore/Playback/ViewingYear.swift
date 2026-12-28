// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Counts elapsed viewing time, never progress or the change in resume position.
/// The monotonic clock must agree with the media clock at the selected speed.
public struct ViewingClock: Sendable {
    private var anchor: (position: Int64, time: Double, speed: Double)?
    public init() {}

    public mutating func interrupt() { anchor = nil }

    public mutating func sample(position: Int64, time: Double, speed: Double, playing: Bool) -> Int {
        guard playing, time.isFinite, time >= 0, (0.1...8).contains(speed),
              (0...864_000_000).contains(position) else {
            interrupt()
            return 0
        }
        let prior = anchor
        guard let prior, speed == prior.speed, time > prior.time, position >= prior.position,
              time - prior.time <= 3 else {
            anchor = (position, time, speed)
            return 0
        }
        let elapsed = (time - prior.time) * 1000
        // Coalesce high frequency samples, including duplicate mini/fullscreen callbacks.
        if elapsed < 500 { return 0 }
        anchor = (position, time, speed)
        let advanced = Double(position - prior.position) / speed
        guard advanced > 0, abs(advanced - elapsed) <= max(200, elapsed * 0.35) else { return 0 }
        return Int(elapsed.rounded())
    }
}

public struct ViewingCredits: Codable, Sendable, Equatable {
    public let workID: String
    public let genres: [String]
    public let actors: [String]
    public let directors: [String]

    public init(workID: String, genres: [String], actors: [String], directors: [String]) {
        self.workID = workID
        self.genres = Self.clean(genres, limit: 6)
        self.actors = Self.clean(actors, limit: 16)
        self.directors = Self.clean(directors, limit: 6)
    }

    private static func clean(_ values: [String], limit: Int) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for raw in values.prefix(48) {
            let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !value.isEmpty, value.count <= 36,
                  !["未知", "暂无", "暂无数据", "内详", "佚名", "其他", "null", "unknown", "n/a"].contains(value.lowercased()),
                  value.rangeOfCharacter(from: CharacterSet(charactersIn: ":/\\?@=&<>#").union(.controlCharacters)) == nil,
                  seen.insert(value.lowercased()).inserted else { continue }
            result.append(value)
            if result.count == limit { break }
        }
        return result
    }
}

public struct ViewingYear: Sendable {
    public struct Rank: Sendable, Equatable {
        public let name: String
        public let milliseconds: Int
        public let works: Int
    }
    public let year: Int
    public let monthly: [Int]
    public let workCount: Int
    public let activeDays: Int
    public let genres: [Rank]
    public let actors: [Rank]
    public let directors: [Rank]
    public var total: Int { monthly.reduce(0, +) }
}

/// Local only. Keys are opaque identifiers, never titles, playback URLs or credentials.
public struct ViewingJournal: Codable, Sendable {
    private struct Record: Codable, Sendable {
        var credits: ViewingCredits
        var days: [Int: Int] = [:] // Local Gregorian YYYYMMDD -> wall milliseconds.
    }

    private var records: [String: Record] = [:]
    public init() {}
    public var isEmpty: Bool { records.isEmpty }

    public mutating func append(key: String, credits: ViewingCredits, milliseconds: Int, ending: Date,
                                timeZone: TimeZone = .current) {
        guard !key.isEmpty, !credits.workID.isEmpty, (1...60_000).contains(milliseconds),
              ending.timeIntervalSince1970.isFinite else { return }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        var remaining = milliseconds
        var end = ending
        while remaining > 0 {
            let moment = end.addingTimeInterval(-0.0005)
            let parts = calendar.dateComponents([.year, .month, .day], from: moment)
            guard let y = parts.year, (2000...2200).contains(y), let m = parts.month, let d = parts.day else { return }
            let id = y * 10_000 + m * 100 + d
            let elapsed = end.timeIntervalSince(calendar.startOfDay(for: moment)) * 1000
            let chunk = min(remaining, max(1, Int(elapsed.rounded())))
            if records[key]?.credits.workID != credits.workID { records[key] = Record(credits: credits) }
            if let old = records[key]?.credits, old != credits {
                records[key]?.credits = ViewingCredits(workID: credits.workID,
                    genres: credits.genres.isEmpty ? old.genres : credits.genres,
                    actors: credits.actors.isEmpty ? old.actors : credits.actors,
                    directors: credits.directors.isEmpty ? old.directors : credits.directors)
            }
            let previous = min(90_000_000, max(0, records[key]?.days[id] ?? 0))
            records[key]?.days[id] = min(90_000_000, previous + chunk)
            remaining -= chunk
            end = end.addingTimeInterval(-Double(chunk) / 1000)
        }
    }

    @discardableResult
    public mutating func retain(_ allowed: Set<String>) -> Bool {
        let previous = records.count
        records = records.filter { allowed.contains($0.key) }
        return records.count != previous
    }

    public var years: [Int] {
        Set(records.values.flatMap { $0.days.keys.map { $0 / 10_000 } }).filter { (2000...2200).contains($0) }.sorted(by: >)
    }

    public func report(year: Int) -> ViewingYear {
        var monthly = [Int](repeating: 0, count: 12)
        var days = Set<Int>()
        var works = Set<String>()
        var summaries: [(ViewingCredits, Int)] = []
        for record in records.values {
            var amount = 0
            for (date, duration) in record.days where date / 10_000 == year {
                let month = date / 100 % 100
                guard (1...12).contains(month), (1...31).contains(date % 100), (1...90_000_000).contains(duration) else { continue }
                monthly[month - 1] += duration
                amount += duration
                days.insert(date)
            }
            if amount > 0 {
                works.insert(record.credits.workID)
                summaries.append((record.credits, amount))
            }
        }
        func rank(_ field: KeyPath<ViewingCredits, [String]>) -> [ViewingYear.Rank] {
            var groups: [String: (time: Int, ids: Set<String>)] = [:]
            for (credit, duration) in summaries {
                for value in credit[keyPath: field] {
                    groups[value, default: (0, [])].time += duration
                    groups[value]?.ids.insert(credit.workID)
                }
            }
            return groups.map { ViewingYear.Rank(name: $0.key, milliseconds: $0.value.time, works: $0.value.ids.count) }
                .sorted {
                    if $0.milliseconds != $1.milliseconds { return $0.milliseconds > $1.milliseconds }
                    if $0.works != $1.works { return $0.works > $1.works }
                    return $0.name < $1.name
                }
        }
        return ViewingYear(year: year, monthly: monthly, workCount: works.count, activeDays: days.count,
                           genres: rank(\.genres), actors: rank(\.actors), directors: rank(\.directors))
    }
}
