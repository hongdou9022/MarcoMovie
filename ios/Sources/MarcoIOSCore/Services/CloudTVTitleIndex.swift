// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation

/// All inputs are bundled titles. No search history or network service is used.
public actor CloudTVTitleIndex {
    public static let shared = CloudTVTitleIndex()
    private var rows: [(title: String, variants: [Variant])]?

    private static func compact(_ raw: String) -> String {
        raw.lowercased().filter { $0.isLetter || $0.isNumber }
    }

    private struct Variant {
        let literal: String
        let full: String
        let initials: String
        let parts: [String]

        init(_ name: String) {
            literal = CloudTVTitleIndex.compact(name)
            // Keep film-specific readings stable across system transliterators.
            let prepared = name.replacingOccurrences(of: #"([0-9]+)"#, with: " $1 ", options: .regularExpression)
                .replacingOccurrences(of: "地球", with: " di qiu ")
                .replacingOccurrences(of: "哪吒", with: " ne zha ")
                .replacingOccurrences(of: "甄嬛传", with: " zhen huan zhuan ")
                .replacingOccurrences(of: "正传", with: " zheng zhuan ")
                .replacingOccurrences(of: "重庆", with: " chong qing ")
                .replacingOccurrences(of: "长安", with: " chang an ")
                .replacingOccurrences(of: "重生", with: " chong sheng ")
            let text = (prepared.applyingTransform(.toLatin, reverse: false) ?? prepared)
                .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            parts = text.split { !$0.isLetter && !$0.isNumber }.map(String.init)
            full = parts.joined()
            initials = parts.map { $0.first?.isNumber == true ? $0 : String($0.prefix(1)) }.joined()
        }

        func score(_ key: String) -> Int? {
            if literal == key { return 0 }
            if full == key || initials == key { return 1 }
            if literal.hasPrefix(key) { return 2 }
            if full.hasPrefix(key) || initials.hasPrefix(key) { return 3 }
            // Allow a full syllable at either end, e.g. qingyn or lldiqiu.
            guard key.first == full.first, key.count >= 3, parts.count >= 2 else { return nil }
            var offsets: Set<String.Index> = [key.startIndex]
            for part in parts {
                var next = Set<String.Index>()
                for offset in offsets where key[offset] == part.first {
                    let afterInitial = key.index(after: offset)
                    if afterInitial == key.endIndex { return 4 }
                    next.insert(afterInitial)
                    if key[offset...].hasPrefix(part) {
                        let end = key.index(offset, offsetBy: part.count)
                        if end == key.endIndex { return 4 }
                        next.insert(end)
                    }
                }
                if next.isEmpty { return nil }
                offsets = next
            }
            return nil
        }
    }

    private static func load() -> [(title: String, variants: [Variant])] {
        #if SWIFT_PACKAGE
        let bundle = Bundle.module
        #else
        let bundle = Bundle.main
        #endif
        guard let url = bundle.url(forResource: "title-phrases", withExtension: "txt"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        var order = [String]()
        var aliases = [String: [String]]()
        for row in text.split(whereSeparator: \.isNewline) where !row.hasPrefix("#") {
            let names = row.split(separator: "\t").map(String.init)
            guard let title = names.first else { continue }
            if aliases[title] == nil { order.append(title) }
            aliases[title, default: []].append(contentsOf: names.dropFirst())
        }
        return order.map { title in
            (title, ([title] + (aliases[title] ?? [])).map(Variant.init))
        }
    }

    public func suggestions(_ query: String) -> [String] {
        guard !Task.isCancelled, query.utf8.count <= 192 else { return [] }
        let key = Self.compact(query)
        guard key.count >= 2 else { return [] }
        if rows == nil { rows = Self.load() }
        var buckets = Array(repeating: [String](), count: 5)
        for row in rows ?? [] {
            if Task.isCancelled { return [] }
            if let rank = row.variants.compactMap({ $0.score(key) }).min(), buckets[rank].count < 6 {
                buckets[rank].append(row.title)
            }
        }
        return Array(buckets.joined().prefix(6))
    }
}
