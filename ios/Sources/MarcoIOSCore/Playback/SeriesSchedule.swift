// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// Air dates are local civil dates. Never treat missing dates or a season total as releases.
public struct SeriesSchedule: Codable, Sendable {
    public let season: Int
    public let year: String
    public let dates: [Int: String]
    public let refreshed: Date

    public init(season: Int, year: String, dates: [Int: String], refreshed: Date = Date()) {
        self.season = season
        self.year = year.utf8.count == 4 && Int(year) != nil ? year : ""
        self.dates = dates.filter { (1...9999).contains($0.key) && Self.reminder(on: $0.value) != nil }
        self.refreshed = refreshed
    }

    public static func reminder(on day: String, timeZone: TimeZone = .current) -> Date? {
        guard day.utf8.count == 10 else { return nil }
        let parts = day.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]),
              (1900...2200).contains(y), (1...12).contains(m), (1...31).contains(d) else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let partsToUse = DateComponents(year: y, month: m, day: d, hour: 20)
        guard partsToUse.isValidDate(in: calendar) else { return nil }
        return calendar.date(from: partsToUse)
    }

    public static func day(_ date: Date, timeZone: TimeZone = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    public static func latestPublished(in remarks: String) -> Int? {
        let text = String(remarks.prefix(120))
        guard let range = text.range(of: #"(?:更新至|更新到|已更新|更至|全)\s*第?\s*[0-9]{1,4}\s*[集话話]"#,
                                     options: .regularExpression),
              let number = Int(text[range].filter(\.isNumber)), number > 0 else { return nil }
        return number
    }

    public func released(through today: String, remarks: String) -> Int? {
        let last = dates.filter { $0.value <= today }.keys.max() ?? 0
        let stated = Self.latestPublished(in: remarks) ?? 0
        let firstUpcoming = dates.filter { $0.value > today }.keys.min()
        if dates.isEmpty && stated == 0 { return nil }
        return max(last, min(stated, (firstUpcoming ?? 10_000) - 1))
    }

    public static func remaining(released: Int, current: Int?, complete: Bool) -> Int {
        guard let current, (1...9999).contains(current) else { return max(0, released) }
        return max(0, max(0, released) - (complete ? current : current - 1))
    }

    public static func pendingDays(_ days: [String], now: Date, timeZone: TimeZone = .current) -> [String] {
        Array(Set(days).filter { (reminder(on: $0, timeZone: timeZone) ?? .distantPast) > now }.sorted().prefix(32))
    }
}
