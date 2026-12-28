// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif
#if canImport(Vision)
import Vision
#endif

/// Hard filter eliminating same-name novel / physical book / publication covers from Baidu Baike,
/// Douban, Bing, and Vision OCR poster verification across all drama/movie artwork pipelines.
public enum BookCoverArtworkFilter {
    /// Core mandatory publishing & book-cover markers (case-insensitive substring match).
    public static let hardBlockedKeywords: [String] = [
        "文库",
        "青少版",
        "出版社",
        "小说",
        "原著",
        "名著",
        "isbn",
        "丛书",
        "书局",
        "书店",
        "实体书",
        "精装版",
        "平装版",
        "单行本",
        "典藏版",
        "珍藏版",
        "口袋书",
        "连环画",
        "电子书",
        "长篇小说",
        "中篇小说",
        "短篇小说",
        "畅销书",
        "人民文学",
        "中信出版",
        "译林出版",
        "南海出版",
        "作家出版",
        "中华书局",
        "商务印书馆",
        "上海译文",
        "广西师大",
        "北京联合出版",
        "磨铁图书",
        "新经典文化",
        "果麦文化",
        "读客图书",
        "豆瓣阅读",
        "微信读书",
        "起点中文网",
        "晋江文学",
        "番茄小说",
        "当当网",
    ]

    /// Strict book-cover OCR markers detected directly on poster cover art via Apple Vision.
    public static let strictOcrBookMarkers: [String] = [
        "文库",
        "青少版",
        "出版社",
        "小说",
        "原著",
        "名著",
        "isbn",
        "丛书",
        "书局",
        "书店",
        "实体书",
        "典藏版",
        "珍藏版",
        "精装",
        "平装",
        "微信读书",
        "豆瓣阅读",
        "起点中文网",
        "晋江文学",
        "人民文学",
        "译林",
        "商务印书馆",
        "中华书局",
        "作家出版",
        "南海出版",
        "中信出版",
    ]

    /// Bookstore / novel-platform URL tokens and Douban book cover path markers.
    public static let bookUrlTokens: [String] = [
        "book.douban.com",
        "/view/subject/",
        "dangdang.com",
        "weread.qq.com",
        "read.douban.com",
        "qidian.com",
        "jjwxc.net",
        "zongheng.com",
        "17k.com",
        "hongxiu.com",
        "xs8.cn",
        "fanqienovel.com",
        "kongfz.com",
        "bookschina.com",
    ]

    /// Strong Baidu Baike infobox indicators for a printed book / literature entry.
    private static let baikeStrongBookCues: [String] = [
        "出版社",
        "isbn",
        "出版时间",
        "出版年",
        "出版机构",
        "装帧",
        "开本",
        "文库",
        "青少版",
        "丛书",
        "长篇小说",
        "原著小说",
        "文学名著",
        "名著",
        "书号",
        "页数",
        "译者",
        "定价",
    ]

    /// Strong Baidu Baike film/TV/anime indicators.
    private static let baikeStrongFilmTvCues: [String] = [
        "电视剧",
        "网络剧",
        "网剧",
        "电视连续剧",
        "院线电影",
        "院线",
        "电影",
        "影片",
        "动画片",
        "动画电影",
        "网络动画",
        "动画",
        "动漫",
        "番剧",
        "纪录片",
        "综艺",
        "导演",
        "领衔主演",
        "主演",
        "编剧",
        "制片人",
        "首播时间",
        "首播",
        "上映时间",
        "上映",
        "在线播放平台",
        "集数",
        "单集片长",
        "片长",
        "剧情简介",
        "分集剧情",
        "出品公司",
    ]

    /// Baidu Baike idiom / dictionary / character-definition cues used to reject non-film/TV entries
    /// (e.g. same-name Chinese idioms, pinyin/radical dictionary pages, writing grid explanations).
    public static let baikeIdiomOrDictionaryCues: [String] = [
        "汉语成语",
        "成语",
        "拼音",
        "读音",
        "释义",
        "解释",
        "出处",
        "近义词",
        "反义词",
        "造句",
        "词语",
        "词典",
        "汉字",
        "部首",
        "笔画",
        "字典",
        "成语词典",
        "现代汉语",
        "米字格",
        "田字格",
        "基本解释",
        "英文翻译",
    ]

    /// Explicit lead-level idiom/dictionary cues that strongly identify a non-film/TV Baike entry
    /// when appearing in the page title or meta description.
    private static let baikeLeadExplicitIdiomCues: [String] = [
        "汉语成语",
        "成语",
        "词语",
        "拼音",
        "释义",
        "汉字",
    ]

    private static let baikeLeadBroadIdiomCues: [String] = [
        "汉语成语",
        "成语",
        "词语",
        "拼音",
        "读音",
        "释义",
        "汉字",
        "部首",
        "笔画",
        "词典",
        "字典",
        "成语词典",
        "现代汉语",
        "基本解释",
        "米字格",
        "田字格",
    ]

    private static let baikeLeadFilmTvCues: [String] = [
        "电影",
        "电视剧",
        "网剧",
        "网络剧",
        "动画",
        "动漫",
        "番剧",
        "纪录片",
        "综艺",
        "短剧",
        "特摄",
        "执导",
        "导演",
        "主演",
        "领衔主演",
        "上映",
        "首播",
        "剧集",
        "影片",
    ]

    private static let baikePolysemyCoreFilmTvCues: [String] = [
        "电影",
        "电视剧",
        "动画",
        "动漫",
        "网络剧",
        "网剧",
        "纪录片",
        "综艺",
        "剧集",
        "短剧",
        "特摄",
        "番剧",
    ]

    private static let baikePolysemySecondaryFilmTvCues: [String] = [
        "执导",
        "主演",
        "导演",
        "影片",
        "院线",
    ]

    private static let baikePolysemyRejectedCues: [String] = [
        "小说",
        "原著",
        "图书",
        "出版",
        "成语",
        "词语",
        "歌曲",
        "专辑",
        "单曲",
        "游戏",
        "公司",
        "人物",
        "汉字",
        "拼音",
        "释义",
        "文库",
        "青少版",
        "名著",
    ]

    /// Bare lowercase domain/host substrings for Weibo / Xiaohongshu gossip & fan-still image hosts.
    public static let socialGossipBlockedHostTokens: [String] = [
        "weibo.com",
        "weibo.cn",
        "sinaimg.cn",
        "sinaimg.com",
        "weibocdn.com",
        "xiaohongshu.com",
        "xhscdn.com",
        "xhscdn.net",
        "xhslink.com",
        "sns-img",
        "sns-webpic",
    ]

    /// Social gossip, fan-still, press-event, and Chinese idiom/dictionary poster impurity markers
    /// detected across URLs, page metadata, and Vision OCR.
    public static let socialGossipAndIdiomMarkers: [String] = [
        "微博追剧团",
        "追剧团",
        "路透",
        "生图",
        "发布会",
        "开机仪式",
        "杀青",
        "探班",
        "扫楼",
        "红毯",
        "饭拍",
        "站姐",
        "代拍",
        "机场图",
        "热搜",
        "成语",
        "拼音",
        "米字格",
        "田字格",
        "汉语成语",
        "释义",
        "近义词",
        "反义词",
        "造句",
        "字帖",
        "练字",
        "字典",
        "词典",
        "小红书",
        "小红书号",
        "微博正文",
        "新浪微博",
    ]

    /// Bing search negative terms appended to portrait & widescreen queries to suppress book covers.
    public static let bingNegativeQuerySuffix =
        " -出版社 -小说 -原著 -名著 -文库 -青少版 -ISBN -实体书 -当当"

    /// Bing search negative terms suppressing Weibo/Xiaohongshu gossip stills and Chinese idiom sheets.
    public static let bingGossipAndIdiomNegativeQuerySuffix: String =
        " -微博 -小红书 -路透 -生图 -追剧团 -发布会 -成语 -拼音 -米字格"

    private static let htmlTagRegex = try! NSRegularExpression(pattern: #"<[^>]+>"#, options: [])
    private static let metaDescriptionRegex = try! NSRegularExpression(
        pattern: #"<meta[^>]+(?:name|property)\s*=\s*["'](?:description|og:description)["'][^>]+content\s*=\s*["']([^"']+)["']"#,
        options: [.caseInsensitive]
    )
    private static let metaDescriptionContentFirstRegex = try! NSRegularExpression(
        pattern: #"<meta[^>]+content\s*=\s*["']([^"']+)["'][^>]+(?:name|property)\s*=\s*["'](?:description|og:description)["']"#,
        options: [.caseInsensitive]
    )
    private static let baikeAnchorRegex = try! NSRegularExpression(
        pattern: #"<a\b([^>]*)>([\s\S]*?)</a>"#,
        options: [.caseInsensitive]
    )
    private static let hrefAttrRegex = try! NSRegularExpression(
        pattern: #"\bhref\s*=\s*(?:"([^"]+)"|'([^']+)')"#,
        options: [.caseInsensitive]
    )
    private static let titleAttrRegex = try! NSRegularExpression(
        pattern: #"\btitle\s*=\s*(?:"([^"]+)"|'([^']+)')"#,
        options: [.caseInsensitive]
    )
    private static let fourDigitYearRegex = try! NSRegularExpression(
        pattern: #"(?:19|20)\d{2}"#,
        options: []
    )
    private static let jsonPolysemantKeyRegex = try! NSRegularExpression(
        pattern: #""(?:polysemant|polysemantList|subLemmaList)"\s*:\s*\["#,
        options: [.caseInsensitive]
    )

    private static let visionOcrQueue = DispatchQueue(
        label: "com.pilipala.marcoMovie.book-cover-ocr",
        qos: .utility
    )

    /// Returns `true` if `text` contains any hard-blocked book / novel / publisher marker.
    public static func containsBookCoverMarker(in text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let lower = trimmed.lowercased()
        return hardBlockedKeywords.contains { lower.contains($0) }
    }

    /// Returns `true` if recognized Vision OCR text on a candidate poster contains book/publisher markers.
    public static func containsBookCoverOcrMarker(in recognizedText: String) -> Bool {
        let trimmed = recognizedText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let lower = trimmed.lowercased()
        let compact = lower.replacingOccurrences(of: " ", with: "")
            .replacingOccurrences(of: "-", with: "")
            .replacingOccurrences(of: ":", with: "")
        if compact.contains("isbn") {
            return true
        }
        return strictOcrBookMarkers.contains { marker in
            lower.contains(marker) || compact.contains(marker)
        }
    }

    /// Returns `true` if `text` contains social gossip, fan-still, press-event, or idiom/dictionary markers.
    public static func containsSocialGossipOrIdiomMarker(in text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let lower = trimmed.lowercased()
        let compact = lower.unicodeScalars.filter { scalar in
            !CharacterSet.whitespacesAndNewlines.contains(scalar)
                && scalar != "-"
                && scalar != ":"
                && scalar != "_"
                && scalar != "|"
                && scalar != "/"
                && scalar != "·"
        }
        let compactText = String(String.UnicodeScalarView(compact))
        return socialGossipAndIdiomMarkers.contains { marker in
            lower.contains(marker) || compactText.contains(marker)
        }
    }

    /// Returns `true` if recognized Vision OCR text matches either book-cover or social-gossip/idiom markers.
    public static func containsImpurePosterOcrMarker(in recognizedText: String) -> Bool {
        containsBookCoverOcrMarker(in: recognizedText)
            || containsSocialGossipOrIdiomMarker(in: recognizedText)
    }

    /// Returns `true` if `urlString` points to a bookstore, novel site, or Douban book cover path.
    public static func isBookCoverUrl(_ urlString: String) -> Bool {
        let lower = urlString.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !lower.isEmpty else { return false }
        if bookUrlTokens.contains(where: { lower.contains($0) }) {
            return true
        }
        return containsBookCoverMarker(in: lower)
    }

    /// Returns `true` if `urlString` belongs to a blocked Weibo / Xiaohongshu host or contains
    /// social-gossip / fan-still / idiom markers (including URL-decoded path/query tokens).
    public static func isSocialGossipOrIdiomUrl(_ urlString: String) -> Bool {
        let trimmed = urlString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let lower = trimmed.lowercased()
        if socialGossipBlockedHostTokens.contains(where: { lower.contains($0) }) {
            return true
        }
        var decoded = trimmed
        for _ in 0..<2 {
            guard let next = decoded.removingPercentEncoding, next != decoded else { break }
            decoded = next
        }
        let decodedLower = decoded.lowercased()
        if decodedLower != lower,
           socialGossipBlockedHostTokens.contains(where: { decodedLower.contains($0) })
        {
            return true
        }
        return containsSocialGossipOrIdiomMarker(in: decodedLower)
    }

    /// Evaluates whether a Baidu Baike HTML entry is a novel / book / literature page
    /// rather than a TV drama, movie, or anime entry.
    public static func isLikelyBaiduBaikeBookPage(
        pageTitle: String,
        htmlPrefix: String
    ) -> Bool {
        let trimmedTitle = pageTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        if containsBookCoverMarker(in: trimmedTitle) {
            return true
        }

        let inspected = String(htmlPrefix.prefix(12_000))
        let nsRange = NSRange(inspected.startIndex..., in: inspected)
        let metaLower = extractMetaDescriptions(from: inspected).lowercased()

        // If the page's own meta description identifies it as a book/novel/literature edition
        // (without explicitly declaring it is a TV drama / film / anime adaptation), reject immediately.
        if !metaLower.isEmpty {
            let metaHasBookCue = containsBookCoverMarker(in: metaLower)
                || metaLower.contains("著作")
                || metaLower.contains("出版")
                || metaLower.contains("连载于")
            let metaDeclaresFilmTv = metaLower.contains("是电视剧")
                || metaLower.contains("电视剧")
                || metaLower.contains("网络剧")
                || metaLower.contains("电影")
                || metaLower.contains("动画")
                || metaLower.contains("动漫")
                || metaLower.contains("执导")
                || metaLower.contains("领衔主演")
            // Check if the opening sentence calls it a novel ("是...创作的...小说") even if later
            // mentioning a drama adaptation ("改编为电视剧").
            let leadSentence = String(metaLower.prefix(120))
            let leadIsBook = (leadSentence.contains("小说")
                || leadSentence.contains("原著")
                || leadSentence.contains("名著")
                || leadSentence.contains("出版社")
                || leadSentence.contains("文库")
                || leadSentence.contains("青少版")
                || leadSentence.contains("图书")
                || leadSentence.contains("著作"))
                && !leadSentence.contains("执导")
                && !leadSentence.contains("主演")
                && !leadSentence.contains("拍摄")
            if leadIsBook {
                return true
            }
            if metaHasBookCue && !metaDeclaresFilmTv {
                return true
            }
        }

        let plainText = htmlTagRegex.stringByReplacingMatches(
            in: inspected,
            range: nsRange,
            withTemplate: " "
        ).lowercased()

        let bookScore = baikeStrongBookCues.reduce(into: 0) { count, cue in
            if plainText.contains(cue) { count += 1 }
        }
        let filmScore = baikeStrongFilmTvCues.reduce(into: 0) { count, cue in
            if plainText.contains(cue) { count += 1 }
        }

        if plainText.contains("isbn") || plainText.contains("青少版") || plainText.contains("文库") {
            return filmScore < 3
        }
        if bookScore >= 2 && bookScore >= filmScore {
            return true
        }
        if bookScore >= 1 && filmScore == 0 {
            return true
        }
        return false
    }

    /// Positively verifies that a Baidu Baike page is a genuine film/TV/anime/documentary/variety entity,
    /// strictly rejecting books/novels, Chinese idioms/pinyin/dictionary pages, and non-film/TV entities.
    public static func isBaiduBaikeFilmTvEntityPage(
        pageTitle: String,
        htmlPrefix: String
    ) -> Bool {
        if isLikelyBaiduBaikeBookPage(pageTitle: pageTitle, htmlPrefix: htmlPrefix) {
            return false
        }

        let titleLower = pageTitle.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let inspected = String(htmlPrefix.prefix(12_000))
        let nsRange = NSRange(inspected.startIndex..., in: inspected)
        let metaLower = extractMetaDescriptions(from: inspected).lowercased()
        let plainText = htmlTagRegex.stringByReplacingMatches(
            in: inspected,
            range: nsRange,
            withTemplate: " "
        ).lowercased()

        let leadCombined = "\(titleLower) \(metaLower)"
        let fullSearchText = "\(leadCombined) \(plainText)"

        var idiomScore = baikeIdiomOrDictionaryCues.reduce(into: 0) { count, cue in
            if fullSearchText.contains(cue) { count += 1 }
        }
        for leadCue in baikeLeadExplicitIdiomCues {
            if titleLower.contains(leadCue) {
                idiomScore += 3
            } else if metaLower.contains(leadCue) {
                idiomScore += 2
            }
        }

        let filmScore = baikeStrongFilmTvCues.reduce(into: 0) { count, cue in
            if fullSearchText.contains(cue) { count += 1 }
        }

        guard filmScore > 0 else {
            return false
        }

        if idiomScore > 0 {
            let leadIdiomCount = baikeLeadBroadIdiomCues.reduce(into: 0) { count, cue in
                if leadCombined.contains(cue) { count += 1 }
            }
            let leadFilmCount = baikeLeadFilmTvCues.reduce(into: 0) { count, cue in
                if leadCombined.contains(cue) { count += 1 }
            }
            let leadFilmDominates = (leadIdiomCount == 0 && leadFilmCount >= 1)
                || (leadFilmCount >= 2 && leadFilmCount >= leadIdiomCount + 2)
            guard leadFilmDominates && filmScore >= idiomScore + 3 else {
                return false
            }
        }

        return true
    }

    /// Extracts the highest-scoring film/TV disambiguation (polysemy) URL from a Baidu Baike HTML page
    /// (supporting HTML `polysemantList`/`义项` anchors as well as SSR JSON `polysemant` arrays).
    /// Returns an absolute `https://baike.baidu.com<path>` URL when a positive film/TV match exists.
    public static func extractBaiduBaikeFilmTvPolysemyUrl(
        from html: String,
        targetTitle: String,
        year: String? = nil
    ) -> String? {
        guard !html.isEmpty else { return nil }
        let inspected = html.count > 500_000 ? String(html.prefix(500_000)) : html
        let normalizedTarget = normalizeBaikeComparisonKey(targetTitle)
        let targetLower = targetTitle.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let targetYear = extractFourDigitYear(from: year)

        var candidatesByUrl: [String: (score: Int, order: Int)] = [:]
        var nextOrder = 0

        func considerCandidate(url: String, itemText: String) {
            let score = scoreBaikePolysemyItemText(
                itemText,
                targetLower: targetLower,
                targetYear: targetYear
            )
            guard score > 0 else { return }
            if let existing = candidatesByUrl[url] {
                if score > existing.score {
                    candidatesByUrl[url] = (score, existing.order)
                }
            } else {
                candidatesByUrl[url] = (score, nextOrder)
                nextOrder += 1
            }
        }

        // 1. Parse HTML `<a ... href="/item/...">...</a>` polysemy/disambiguation links.
        let nsRange = NSRange(inspected.startIndex..., in: inspected)
        for match in baikeAnchorRegex.matches(in: inspected, range: nsRange) {
            guard let attrsRange = Range(match.range(at: 1), in: inspected),
                  let innerRange = Range(match.range(at: 2), in: inspected),
                  let fullMatchRange = Range(match.range, in: inspected)
            else {
                continue
            }
            let attrs = String(inspected[attrsRange])
            guard let rawHref = firstRegexCapture(in: attrs, regex: hrefAttrRegex) else {
                continue
            }
            let decodedHref = decodeBasicHtmlEntities(rawHref)
            guard let normalized = normalizeBaikePolysemyPath(decodedHref) else {
                continue
            }

            let titleAttr = firstRegexCapture(in: attrs, regex: titleAttrRegex)
                .map(decodeBasicHtmlEntities) ?? ""
            let innerHtml = String(inspected[innerRange])
            let innerPlain = decodeBasicHtmlEntities(
                htmlTagRegex.stringByReplacingMatches(
                    in: innerHtml,
                    range: NSRange(innerHtml.startIndex..., in: innerHtml),
                    withTemplate: " "
                )
            ).trimmingCharacters(in: .whitespacesAndNewlines)
            let combinedText = "\(titleAttr) \(innerPlain)".trimmingCharacters(in: .whitespacesAndNewlines)
            guard !combinedText.isEmpty else { continue }

            let normSlug = normalizeBaikeComparisonKey(normalized.decodedSlug)
            let normCombined = normalizeBaikeComparisonKey(combinedText)

            if !normalizedTarget.isEmpty {
                let slugMatchesTarget = isBaikeSlugMatchingTarget(normSlug: normSlug, normTarget: normalizedTarget)
                let textMatchesTarget = !normCombined.isEmpty && normCombined.contains(normalizedTarget)
                if !slugMatchesTarget && !textMatchesTarget {
                    // Only accept non-matching slugs when directly inside an explicit polysemy container,
                    // and never accept generic encyclopedia links like `/item/电影/<id>`.
                    let ctxStart = inspected.index(
                        fullMatchRange.lowerBound,
                        offsetBy: -600,
                        limitedBy: inspected.startIndex
                    ) ?? inspected.startIndex
                    let precedingLower = String(inspected[ctxStart..<fullMatchRange.lowerBound]).lowercased()
                    let inPolysemyContainer = precedingLower.contains("polysemant")
                        || precedingLower.contains("sublemmalist")
                        || precedingLower.contains("义项")
                        || precedingLower.contains("多义词")
                    let isGenericMediaSlug = baikePolysemyCoreFilmTvCues.contains(normSlug)
                    guard inPolysemyContainer && !isGenericMediaSlug else {
                        continue
                    }
                }
            }

            considerCandidate(url: normalized.absoluteUrl, itemText: combinedText)
        }

        // 2. Parse SSR JSON-embedded `polysemant` / `polysemantList` / `subLemmaList` arrays.
        for keyMatch in jsonPolysemantKeyRegex.matches(in: inspected, range: nsRange) {
            guard let keyRange = Range(keyMatch.range, in: inspected) else { continue }
            let arrayStart = inspected.index(before: keyRange.upperBound)
            guard let jsonSlice = extractBalancedJsonArray(in: inspected, startingAt: arrayStart),
                  let items = (try? JSONSerialization.jsonObject(with: Data(jsonSlice.utf8))) as? [[String: Any]]
            else {
                continue
            }
            for item in items {
                if (item["isCurrent"] as? Bool) == true
                    || (item["isCurrent"] as? NSNumber)?.intValue == 1
                    || (item["selected"] as? Bool) == true
                {
                    continue
                }
                let lemmaTitle = ((item["lemmaTitle"] as? String)
                    ?? (item["title"] as? String)
                    ?? (item["name"] as? String)
                    ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let lemmaDesc = ((item["lemmaDesc"] as? String)
                    ?? (item["desc"] as? String)
                    ?? (item["subTitle"] as? String)
                    ?? (item["summary"] as? String)
                    ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let rawLink = ((item["link"] as? String)
                    ?? (item["url"] as? String)
                    ?? (item["href"] as? String))?.trimmingCharacters(in: .whitespacesAndNewlines)

                let resolvedUrl: String?
                if let rawLink = rawLink,
                   !rawLink.isEmpty,
                   let normalized = normalizeBaikePolysemyPath(rawLink.replacingOccurrences(of: "\\/", with: "/"))
                {
                    resolvedUrl = normalized.absoluteUrl
                } else {
                    let lemmaIdStr: String? = {
                        if let s = item["lemmaId"] as? String {
                            let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
                            return !trimmed.isEmpty && trimmed.allSatisfy({ $0.isASCII && $0.isNumber }) ? trimmed : nil
                        }
                        if let num = item["lemmaId"] as? NSNumber {
                            let val = num.int64Value
                            return val > 0 ? String(val) : nil
                        }
                        return nil
                    }()
                    let slugSource = !lemmaTitle.isEmpty
                        ? lemmaTitle
                        : targetTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let lemmaId = lemmaIdStr,
                       !slugSource.isEmpty,
                       let encodedSlug = encodeBaikeItemSlug(slugSource)
                    {
                        resolvedUrl = "https://baike.baidu.com/item/\(encodedSlug)/\(lemmaId)"
                    } else {
                        resolvedUrl = nil
                    }
                }

                guard let url = resolvedUrl else { continue }
                let combinedText = "\(lemmaTitle) \(lemmaDesc)".trimmingCharacters(in: .whitespacesAndNewlines)
                guard !combinedText.isEmpty else { continue }
                considerCandidate(url: url, itemText: combinedText)
            }
        }

        return candidatesByUrl
            .sorted { lhs, rhs in
                if lhs.value.score != rhs.value.score {
                    return lhs.value.score > rhs.value.score
                }
                return lhs.value.order < rhs.value.order
            }
            .first?.key
    }

    /// Strict Douban item filter eliminating books (`target_type == "book"`), `/view/subject/` book covers,
    /// `book.douban.com` URLs, and publisher/novel/ISBN subtitles.
    public static func isBlockedDoubanItem(
        targetType: String,
        itemUrl: String,
        coverUrl: String,
        title: String,
        subtitle: String
    ) -> Bool {
        let lowerType = targetType.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !lowerType.isEmpty && lowerType != "movie" && lowerType != "tv" {
            return true
        }
        if isBookCoverUrl(itemUrl) || isBookCoverUrl(coverUrl) {
            return true
        }
        if containsBookCoverMarker(in: title) || containsBookCoverMarker(in: subtitle) {
            return true
        }
        return false
    }

    // MARK: - Private Baike Parsing Helpers

    private static func extractMetaDescriptions(from inspectedHtml: String) -> String {
        let nsRange = NSRange(inspectedHtml.startIndex..., in: inspectedHtml)
        var metaDescriptions: [String] = []
        for regex in [metaDescriptionRegex, metaDescriptionContentFirstRegex] {
            for match in regex.matches(in: inspectedHtml, range: nsRange) {
                if let r = Range(match.range(at: 1), in: inspectedHtml) {
                    metaDescriptions.append(decodeBasicHtmlEntities(String(inspectedHtml[r])))
                }
            }
        }
        return metaDescriptions.joined(separator: " ")
    }

    private static func firstRegexCapture(in text: String, regex: NSRegularExpression) -> String? {
        let range = NSRange(text.startIndex..., in: text)
        guard let match = regex.firstMatch(in: text, range: range) else { return nil }
        for group in 1..<match.numberOfRanges {
            let r = match.range(at: group)
            if r.location != NSNotFound, let swiftRange = Range(r, in: text) {
                return String(text[swiftRange])
            }
        }
        return nil
    }

    private static func decodeBasicHtmlEntities(_ raw: String) -> String {
        guard raw.contains("&") else { return raw }
        return raw
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&apos;", with: "'")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&nbsp;", with: " ")
    }

    private static func extractFourDigitYear(from raw: String?) -> String? {
        guard let raw = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
            return nil
        }
        let range = NSRange(raw.startIndex..., in: raw)
        guard let match = fourDigitYearRegex.firstMatch(in: raw, range: range),
              let swiftRange = Range(match.range, in: raw)
        else {
            return nil
        }
        return String(raw[swiftRange])
    }

    private static func normalizeBaikeComparisonKey(_ raw: String) -> String {
        let lower = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let kept = lower.unicodeScalars.filter { scalar in
            let v = scalar.value
            return (0x4E00...0x9FFF).contains(v)
                || (0x3400...0x4DBF).contains(v)
                || (0x3040...0x30FF).contains(v)
                || (0xAC00...0xD7AF).contains(v)
                || (0x61...0x7A).contains(v)
                || (0x30...0x39).contains(v)
        }
        return String(String.UnicodeScalarView(kept))
    }

    private static func isBaikeSlugMatchingTarget(normSlug: String, normTarget: String) -> Bool {
        guard !normSlug.isEmpty, !normTarget.isEmpty else { return false }
        if normSlug == normTarget || normSlug.contains(normTarget) {
            return true
        }
        return normSlug.count >= 2 && normTarget.contains(normSlug)
    }

    private static func encodeBaikeItemSlug(_ rawSlug: String) -> String? {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/?#")
        return rawSlug.addingPercentEncoding(withAllowedCharacters: allowed)
    }

    private static func normalizeBaikePolysemyPath(
        _ rawHref: String
    ) -> (absoluteUrl: String, decodedSlug: String)? {
        var working = rawHref.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !working.isEmpty else { return nil }

        let lower = working.lowercased()
        if lower.hasPrefix("https://baike.baidu.com/") {
            working = String(working.dropFirst("https://baike.baidu.com".count))
        } else if lower.hasPrefix("http://baike.baidu.com/") {
            working = String(working.dropFirst("http://baike.baidu.com".count))
        } else if lower.hasPrefix("//baike.baidu.com/") {
            working = String(working.dropFirst("//baike.baidu.com".count))
        } else if !working.hasPrefix("/item/") {
            return nil
        }

        if let hashIndex = working.firstIndex(of: "#") {
            working = String(working[..<hashIndex])
        }
        guard working.hasPrefix("/item/") else { return nil }

        let pathPart: String
        let queryPart: String?
        if let qIndex = working.firstIndex(of: "?") {
            pathPart = String(working[..<qIndex])
            queryPart = String(working[working.index(after: qIndex)...])
        } else {
            pathPart = working
            queryPart = nil
        }

        var afterItem = String(pathPart.dropFirst("/item/".count))
        if afterItem.hasSuffix("/") {
            afterItem.removeLast()
        }
        let segments = afterItem.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard !segments.isEmpty, !segments[0].isEmpty else { return nil }

        let rawSlug = segments[0]
        let decodedSlug = rawSlug.removingPercentEncoding ?? rawSlug
        guard !decodedSlug.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return nil
        }

        let isLemmaIdPath: Bool = {
            guard segments.count == 2, !segments[1].isEmpty else { return false }
            return segments[1].allSatisfy { $0.isASCII && $0.isNumber }
        }()
        let isForceQueryPath: Bool = {
            guard segments.count == 1, let query = queryPart else { return false }
            return query.split(separator: "&").contains { pair in
                pair.lowercased() == "force=1"
            }
        }()
        guard isLemmaIdPath || isForceQueryPath else { return nil }

        let safeSlug: String
        if rawSlug.unicodeScalars.allSatisfy({ $0.isASCII && $0 != " " }) {
            safeSlug = rawSlug
        } else {
            guard let encoded = encodeBaikeItemSlug(decodedSlug) else { return nil }
            safeSlug = encoded
        }

        var rebuiltPath = "/item/\(safeSlug)"
        if isLemmaIdPath {
            rebuiltPath += "/\(segments[1])"
        }
        if let query = queryPart, !query.isEmpty {
            rebuiltPath += "?\(query)"
        }
        return ("https://baike.baidu.com\(rebuiltPath)", decodedSlug)
    }

    private static func scoreBaikePolysemyItemText(
        _ text: String,
        targetLower: String,
        targetYear: String?
    ) -> Int {
        let lower = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !lower.isEmpty else { return 0 }

        var filmHits = 0
        var score = 0
        for cue in baikePolysemyCoreFilmTvCues where lower.contains(cue) {
            filmHits += 1
            score += 5
        }
        for cue in baikePolysemySecondaryFilmTvCues where lower.contains(cue) {
            filmHits += 1
            score += 2
        }
        if filmHits > 0, let year = targetYear, lower.contains(year) {
            score += 4
        }
        for cue in baikePolysemyRejectedCues where lower.contains(cue) {
            if !targetLower.isEmpty && targetLower.contains(cue) {
                continue
            }
            score -= 12
        }
        return filmHits > 0 ? score : min(0, score)
    }

    private static func extractBalancedJsonArray(
        in source: String,
        startingAt startIndex: String.Index
    ) -> String? {
        guard startIndex < source.endIndex, source[startIndex] == "[" else { return nil }
        var idx = startIndex
        var depth = 0
        var inString = false
        var escaped = false
        var scanned = 0
        let maxScanChars = 64_000

        while idx < source.endIndex && scanned < maxScanChars {
            let ch = source[idx]
            if inString {
                if escaped {
                    escaped = false
                } else if ch == "\\" {
                    escaped = true
                } else if ch == "\"" {
                    inString = false
                }
            } else {
                if ch == "\"" {
                    inString = true
                } else if ch == "[" {
                    depth += 1
                } else if ch == "]" {
                    depth -= 1
                    if depth == 0 {
                        return String(source[startIndex...idx])
                    }
                }
            }
            idx = source.index(after: idx)
            scanned += 1
        }
        return nil
    }

    #if canImport(CoreGraphics) && canImport(Vision)
    private static func recognizePosterOcrText(cgImage: CGImage) -> String {
        let maxDim: CGFloat = 640
        let width = CGFloat(cgImage.width)
        let height = CGFloat(cgImage.height)
        guard width >= 40, height >= 40 else { return "" }

        let targetImage: CGImage
        let longest = max(width, height)
        if longest > maxDim {
            let scale = maxDim / longest
            let dstW = max(1, Int((width * scale).rounded()))
            let dstH = max(1, Int((height * scale).rounded()))
            if let ctx = CGContext(
                data: nil,
                width: dstW,
                height: dstH,
                bitsPerComponent: 8,
                bytesPerRow: dstW * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) {
                ctx.interpolationQuality = .medium
                ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: dstW, height: dstH))
                targetImage = ctx.makeImage() ?? cgImage
            } else {
                targetImage = cgImage
            }
        } else {
            targetImage = cgImage
        }

        let request = VNRecognizeTextRequest()
        #if targetEnvironment(simulator) || os(macOS)
        request.usesCPUOnly = true
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        #else
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        #endif
        request.recognitionLanguages = ["zh-Hans", "zh-Hant", "en-US"]

        let handler = VNImageRequestHandler(cgImage: targetImage, options: [:])
        do {
            try handler.perform([request])
        } catch {
            return ""
        }

        let observations: [VNRecognizedTextObservation] = request.results ?? []
        return observations
            .compactMap { $0.topCandidates(1).first?.string }
            .joined(separator: " ")
    }

    /// Synchronous Vision OCR book-cover detector. Returns `true` when recognized text on the
    /// candidate cover matches book/publication markers (`文库`/`青少版`/`出版社`/`小说`/`原著`/`名著`/`ISBN`...).
    public static func isBookCoverByVisionOcr(cgImage: CGImage) -> Bool {
        let recognized = recognizePosterOcrText(cgImage: cgImage)
        return containsBookCoverOcrMarker(in: recognized)
    }

    /// Async off-main-thread Vision OCR book-cover check.
    public static func isBookCoverByVisionOcrAsync(cgImage: CGImage) async -> Bool {
        await withCheckedContinuation { continuation in
            visionOcrQueue.async {
                let isBook = Self.isBookCoverByVisionOcr(cgImage: cgImage)
                continuation.resume(returning: isBook)
            }
        }
    }

    /// Synchronous Vision OCR poster purity detector. Returns `true` when recognized text matches
    /// either book-cover markers or social-gossip / fan-still / idiom markers
    /// (`微博追剧团`/`路透`/`生图`/`发布会`/`成语`/`拼音`/`米字格`...).
    public static func isImpurePosterByVisionOcr(cgImage: CGImage) -> Bool {
        let recognized = recognizePosterOcrText(cgImage: cgImage)
        return containsImpurePosterOcrMarker(in: recognized)
    }

    /// Async off-main-thread Vision OCR poster purity check combining book-cover and social-gossip/idiom gates.
    public static func isImpurePosterByVisionOcrAsync(cgImage: CGImage) async -> Bool {
        await withCheckedContinuation { continuation in
            visionOcrQueue.async {
                let isImpure = Self.isImpurePosterByVisionOcr(cgImage: cgImage)
                continuation.resume(returning: isImpure)
            }
        }
    }
    #endif
}

/// Vision-backed textless key-art verifier ensuring Hero, Detail, Studio Helix, and Landscape key-art
/// posters do NOT carry burned-in movie/drama titles, theatrical billing blocks, streaming badges,
/// or prominent display typography that would collide with `CinemaDepthTitleView` ClearLogo (`艺术字`).
public enum TextlessPosterOcrVerifier {
    /// Normalized Vision OCR text observation (`[0, 1] x [0, 1]`, origin at bottom-left).
    public struct OcrTextBox: Equatable, Sendable {
        public let text: String
        public let confidence: Float
        public let minX: Double
        public let minY: Double
        public let width: Double
        public let height: Double

        public init(
            text: String,
            confidence: Float = 0.9,
            minX: Double = 0.1,
            minY: Double = 0.2,
            width: Double = 0.4,
            height: Double = 0.08
        ) {
            self.text = text
            self.confidence = confidence
            self.minX = minX
            self.minY = minY
            self.width = max(0.0, width)
            self.height = max(0.0, height)
        }

        #if canImport(CoreGraphics)
        public init(text: String, confidence: Float, boundingBox: CGRect) {
            self.text = text
            self.confidence = confidence
            self.minX = Double(boundingBox.origin.x)
            self.minY = Double(boundingBox.origin.y)
            self.width = max(0.0, Double(boundingBox.size.width))
            self.height = max(0.0, Double(boundingBox.size.height))
        }
        #endif
    }

    public struct EvaluationResult: Equatable, Sendable {
        public let isTextless: Bool
        public let rejectionReason: String?

        public init(isTextless: Bool, rejectionReason: String? = nil) {
            self.isTextless = isTextless
            self.rejectionReason = rejectionReason
        }
    }

    /// Theatrical poster billing, release-date, and streaming-platform watermark markers.
    public static let promoAndBillingMarkers: [String] = [
        "领衔主演",
        "特别主演",
        "联合主演",
        "友情出演",
        "特别出演",
        "特邀主演",
        "主演",
        "导演",
        "执导",
        "编剧",
        "监制",
        "制片人",
        "总制片",
        "出品人",
        "联合出品",
        "全网独播",
        "独播",
        "首播",
        "敬请期待",
        "即将上映",
        "全国上映",
        "影院相见",
        "正在热映",
        "火热开播",
        "会员抢先",
        "腾讯视频",
        "爱奇艺",
        "优酷",
        "芒果tv",
        "哔哩哔哩",
        "极光tv",
        "奇异果tv",
        "酷喵",
        "第一季",
        "第二季",
        "第三季",
        "第四季",
        "第五季",
        "大结局",
        "剧场版",
        "动态漫画",
        "动态漫",
        "directed by",
        "starring",
        "written by",
        "produced by",
        "screenplay by",
        "a film by",
        "based on",
        "in theaters",
        "in cinemas",
        "only in theaters",
        "only in cinemas",
        "coming soon",
        "now streaming",
        "original series",
        "a netflix",
        "netflix",
        "disney+",
        "apple tv+",
        "prime video",
        "max original",
        "dolby cinema",
        "season 1",
        "season 2",
        "season 3",
        "season 4",
    ]

    private static let latinStopWords: Set<String> = [
        "the", "and", "for", "with", "from", "into", "part", "vol", "volume",
    ]

    private static let visionQueue = DispatchQueue(
        label: "com.pilipala.marcoMovie.textless-poster-ocr",
        qos: .userInitiated
    )

    private static func isCjkKanaOrHangulScalar(_ v: UInt32) -> Bool {
        (0x4E00...0x9FFF).contains(v)
            || (0x3400...0x4DBF).contains(v)
            || (0x3040...0x30FF).contains(v)
            || (0xAC00...0xD7AF).contains(v)
    }

    private static func isAsciiAlphanumericScalar(_ v: UInt32) -> Bool {
        (0x30...0x39).contains(v)
            || (0x41...0x5A).contains(v)
            || (0x61...0x7A).contains(v)
    }

    private static func countMeaningfulScalars(in text: String) -> (cjk: Int, ascii: Int, total: Int) {
        var cjk = 0
        var ascii = 0
        for scalar in text.unicodeScalars {
            let v = scalar.value
            if isCjkKanaOrHangulScalar(v) {
                cjk += 1
            } else if isAsciiAlphanumericScalar(v) {
                ascii += 1
            }
        }
        return (cjk, ascii, cjk + ascii)
    }

    private static func compactNormalizedText(_ raw: String) -> String {
        var scalars = String.UnicodeScalarView()
        for scalar in raw.lowercased().unicodeScalars {
            let v = scalar.value
            if isCjkKanaOrHangulScalar(v) || isAsciiAlphanumericScalar(v) || v == 0x2B {
                scalars.append(scalar)
            }
        }
        return String(scalars)
    }

    private static func extractUniqueCjkScalars(in raw: String) -> [UInt32] {
        var seen = Set<UInt32>()
        var ordered: [UInt32] = []
        for scalar in raw.unicodeScalars {
            let v = scalar.value
            if isCjkKanaOrHangulScalar(v), seen.insert(v).inserted {
                ordered.append(v)
            }
        }
        return ordered
    }

    private static func extractLatinWords(in raw: String, minLength: Int) -> [String] {
        var words: [String] = []
        var current = String.UnicodeScalarView()
        let flush: () -> Void = {
            guard !current.isEmpty else { return }
            let word = String(current)
            current = String.UnicodeScalarView()
            if word.count >= minLength && !latinStopWords.contains(word) && !words.contains(word) {
                words.append(word)
            }
        }
        for scalar in raw.lowercased().unicodeScalars {
            if isAsciiAlphanumericScalar(scalar.value) {
                current.append(scalar)
            } else {
                flush()
            }
        }
        flush()
        return words
    }

    private static func containsPromoOrBillingMarker(joinedLower: String, joinedCompact: String) -> String? {
        for marker in promoAndBillingMarkers {
            if joinedLower.contains(marker) {
                return marker
            }
            let compactMarker = compactNormalizedText(marker)
            if compactMarker.count >= 2 && joinedCompact.contains(compactMarker) {
                return marker
            }
        }
        return nil
    }

    private static func matchesTitleText(
        candidateTitle: String,
        observations: [OcrTextBox],
        joinedLower: String,
        joinedCompact: String,
        recognizedCjkSet: Set<UInt32>,
        recognizedWordSet: Set<String>
    ) -> Bool {
        let trimmed = candidateTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }

        let titleCjk = extractUniqueCjkScalars(in: trimmed)
        let compactTitleCjk: String = {
            var view = String.UnicodeScalarView()
            for scalar in trimmed.unicodeScalars where isCjkKanaOrHangulScalar(scalar.value) {
                view.append(scalar)
            }
            return String(view)
        }()

        if compactTitleCjk.count >= 2 && joinedCompact.contains(compactTitleCjk) {
            return true
        }

        if titleCjk.count >= 4 {
            var matched = 0
            for v in titleCjk where recognizedCjkSet.contains(v) {
                matched += 1
            }
            let threshold = Int(ceil(Double(titleCjk.count) * 0.60))
            if matched >= max(2, threshold) {
                return true
            }
        } else if titleCjk.count == 2 || titleCjk.count == 3 {
            var matched = 0
            for v in titleCjk where recognizedCjkSet.contains(v) {
                matched += 1
            }
            if matched >= 2 {
                return true
            }
        } else if titleCjk.count == 1 {
            let targetScalar = titleCjk[0]
            for obs in observations where obs.confidence >= 0.35 && obs.height >= 0.042 {
                for s in obs.text.unicodeScalars where s.value == targetScalar {
                    return true
                }
            }
        }

        let longWords = extractLatinWords(in: trimmed, minLength: 3)
        if !longWords.isEmpty {
            var matchedWords = 0
            for w in longWords {
                if recognizedWordSet.contains(w) || (w.count >= 4 && joinedLower.contains(w)) {
                    matchedWords += 1
                }
            }
            if longWords.count == 1 {
                if matchedWords == 1 {
                    for obs in observations where obs.confidence >= 0.35 && obs.height >= 0.028 {
                        if obs.text.lowercased().contains(longWords[0]) {
                            return true
                        }
                    }
                }
            } else {
                let needed = max(2, Int(ceil(Double(longWords.count) * 0.60)))
                if matchedWords >= needed {
                    return true
                }
            }
        } else {
            let shortWords = extractLatinWords(in: trimmed, minLength: 2)
            if shortWords.count == 1 {
                let sw = shortWords[0]
                for obs in observations where obs.confidence >= 0.45 && obs.height >= 0.048 {
                    let obsWords = extractLatinWords(in: obs.text, minLength: 2)
                    if obsWords.contains(sw) {
                        return true
                    }
                }
            }
        }

        return false
    }

    /// Pure deterministic evaluator deciding whether OCR text observations belong to a genuinely
    /// textless key-art poster/still (`isTextless == true`) vs a titled/promotional poster (`false`).
    public static func evaluateObservations(
        _ observations: [OcrTextBox],
        targetTitle: String = "",
        originalTitle: String? = nil
    ) -> EvaluationResult {
        guard !observations.isEmpty else {
            return EvaluationResult(isTextless: true, rejectionReason: nil)
        }

        var confidentBoxes: [OcrTextBox] = []
        var joinedParts: [String] = []
        var recognizedCjkSet = Set<UInt32>()
        var recognizedWordSet = Set<String>()

        for obs in observations {
            let trimmed = obs.text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, obs.confidence >= 0.32 else { continue }
            confidentBoxes.append(obs)
            joinedParts.append(trimmed)
            for scalar in trimmed.unicodeScalars where isCjkKanaOrHangulScalar(scalar.value) {
                recognizedCjkSet.insert(scalar.value)
            }
            for word in extractLatinWords(in: trimmed, minLength: 2) {
                recognizedWordSet.insert(word)
            }
        }

        guard !confidentBoxes.isEmpty else {
            return EvaluationResult(isTextless: true, rejectionReason: nil)
        }

        let joinedRaw = joinedParts.joined(separator: " ")
        let joinedLower = joinedRaw.lowercased()
        let joinedCompact = compactNormalizedText(joinedRaw)

        // 1. Reject book covers, social-gossip fan photos, and Chinese idiom sheets
        if BookCoverArtworkFilter.containsImpurePosterOcrMarker(in: joinedRaw) {
            return EvaluationResult(isTextless: false, rejectionReason: "impure_book_or_gossip_marker")
        }

        // 2. Reject theatrical billing blocks, release banners, and streaming platform promo copy
        if let marker = containsPromoOrBillingMarker(joinedLower: joinedLower, joinedCompact: joinedCompact) {
            return EvaluationResult(isTextless: false, rejectionReason: "promo_or_billing_marker:\(marker)")
        }

        // 3. Reject burned-in work title (targetTitle / cleanedTitle / season-stripped lookup candidates / originalTitle)
        var candidateTitles: [String] = []
        func appendTitleVariants(_ raw: String) {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            if !candidateTitles.contains(trimmed) {
                candidateTitles.append(trimmed)
            }
            let cleaned = CanonicalTitleCleaner.clean(trimmed).trimmingCharacters(in: .whitespacesAndNewlines)
            if !cleaned.isEmpty && !candidateTitles.contains(cleaned) {
                candidateTitles.append(cleaned)
            }
            for lookup in CanonicalTitleCleaner.extractLookupCandidates(rawTitle: trimmed, year: nil) {
                let norm = lookup.trimmingCharacters(in: .whitespacesAndNewlines)
                if !norm.isEmpty && !candidateTitles.contains(norm) {
                    candidateTitles.append(norm)
                }
            }
        }
        appendTitleVariants(targetTitle)
        if let orig = originalTitle {
            appendTitleVariants(orig)
        }

        for titleVariant in candidateTitles {
            if matchesTitleText(
                candidateTitle: titleVariant,
                observations: confidentBoxes,
                joinedLower: joinedLower,
                joinedCompact: joinedCompact,
                recognizedCjkSet: recognizedCjkSet,
                recognizedWordSet: recognizedWordSet
            ) {
                return EvaluationResult(isTextless: false, rejectionReason: "burned_in_title_match")
            }
        }

        // 4. Reject large display headline typography & ClearLogo collision-zone (`minY < 0.58`) typography
        var totalCjk = 0
        var totalMeaningful = 0
        var lowerZoneLines = 0
        var lowerZoneChars = 0
        var totalBoxArea = 0.0

        for obs in confidentBoxes {
            let counts = countMeaningfulScalars(in: obs.text)
            let area = obs.width * obs.height

            if counts.cjk >= 1 && obs.confidence >= 0.65 && obs.height >= 0.092 {
                return EvaluationResult(isTextless: false, rejectionReason: "giant_single_cjk_glyph")
            }
            guard counts.cjk >= 1 || counts.total >= 2 else {
                continue
            }

            if counts.total >= 2 && (obs.height >= 0.055 || area >= 0.016) {
                return EvaluationResult(isTextless: false, rejectionReason: "prominent_display_typography")
            }
            if counts.cjk >= 2 && obs.height >= 0.044 {
                return EvaluationResult(isTextless: false, rejectionReason: "prominent_cjk_typography")
            }

            // Lower 58% of poster (`minY < 0.58` in bottom-left Vision coords) directly overlaps ClearLogo (`艺术字`)
            if obs.minY < 0.58 {
                if counts.cjk >= 2 && obs.height >= 0.028 {
                    return EvaluationResult(isTextless: false, rejectionReason: "clearlogo_zone_cjk_typography")
                }
                if counts.total >= 3 && (obs.height >= 0.035 || obs.width >= 0.25) {
                    return EvaluationResult(isTextless: false, rejectionReason: "clearlogo_zone_display_typography")
                }
                lowerZoneLines += 1
                lowerZoneChars += counts.total
            }

            totalCjk += counts.cjk
            totalMeaningful += counts.total
            totalBoxArea += area
        }

        if totalCjk >= 4 || totalMeaningful >= 10 || totalBoxArea >= 0.022 || (lowerZoneLines >= 2 && lowerZoneChars >= 6) {
            return EvaluationResult(isTextless: false, rejectionReason: "dense_poster_typography")
        }

        return EvaluationResult(isTextless: true, rejectionReason: nil)
    }

    #if canImport(CoreGraphics) && canImport(Vision)
    private static func recognizeTextBoxes(cgImage: CGImage) -> [OcrTextBox] {
        let maxDim: CGFloat = 720
        let width = CGFloat(cgImage.width)
        let height = CGFloat(cgImage.height)
        guard width >= 40, height >= 40 else { return [] }

        let targetImage: CGImage
        let longest = max(width, height)
        if longest > maxDim {
            let scale = maxDim / longest
            let dstW = max(1, Int((width * scale).rounded()))
            let dstH = max(1, Int((height * scale).rounded()))
            if let ctx = CGContext(
                data: nil,
                width: dstW,
                height: dstH,
                bitsPerComponent: 8,
                bytesPerRow: dstW * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) {
                ctx.interpolationQuality = .medium
                ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: dstW, height: dstH))
                targetImage = ctx.makeImage() ?? cgImage
            } else {
                targetImage = cgImage
            }
        } else {
            targetImage = cgImage
        }

        let request = VNRecognizeTextRequest()
        #if targetEnvironment(simulator) || os(macOS)
        request.usesCPUOnly = true
        #endif
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        if #available(iOS 16.0, macOS 13.0, *) {
            request.recognitionLanguages = ["zh-Hans", "zh-Hant", "en-US", "ja-JP", "ko-KR"]
        } else {
            request.recognitionLanguages = ["zh-Hans", "zh-Hant", "en-US"]
        }

        let handler = VNImageRequestHandler(cgImage: targetImage, options: [:])
        do {
            try handler.perform([request])
        } catch {
            return []
        }

        let rawResults: [VNRecognizedTextObservation] = request.results ?? []
        var out: [OcrTextBox] = []
        out.reserveCapacity(rawResults.count)
        for obs in rawResults {
            guard let top = obs.topCandidates(1).first else { continue }
            out.append(
                OcrTextBox(
                    text: top.string,
                    confidence: top.confidence,
                    boundingBox: obs.boundingBox
                )
            )
        }
        return out
    }

    /// Synchronous Vision OCR evaluation verifying whether `cgImage` is clean textless key-art.
    public static func verify(
        cgImage: CGImage,
        targetTitle: String = "",
        originalTitle: String? = nil
    ) -> EvaluationResult {
        let boxes = recognizeTextBoxes(cgImage: cgImage)
        return evaluateObservations(boxes, targetTitle: targetTitle, originalTitle: originalTitle)
    }

    /// Returns `true` synchronously when `cgImage` passes Vision OCR textless key-art verification.
    public static func isTextlessKeyArt(
        cgImage: CGImage,
        targetTitle: String = "",
        originalTitle: String? = nil
    ) -> Bool {
        verify(cgImage: cgImage, targetTitle: targetTitle, originalTitle: originalTitle).isTextless
    }

    /// Async off-main-thread Vision OCR verification returning `true` only when `cgImage` has no
    /// burned-in show title, billing block, promo badge, or ClearLogo-zone display typography.
    public static func isTextlessKeyArtAsync(
        cgImage: CGImage,
        targetTitle: String = "",
        originalTitle: String? = nil
    ) async -> Bool {
        await withCheckedContinuation { continuation in
            visionQueue.async {
                let clean = Self.isTextlessKeyArt(
                    cgImage: cgImage,
                    targetTitle: targetTitle,
                    originalTitle: originalTitle
                )
                continuation.resume(returning: clean)
            }
        }
    }
    #endif
}
