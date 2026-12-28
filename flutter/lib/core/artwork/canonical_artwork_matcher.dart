// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:io';
import 'dart:math' as math;
import 'dart:typed_data';

/// Parsed, normalized query identity for strict media artwork matching.
class CanonicalMediaQuery {
  final String rawTitle;
  final String cleanedTitle;
  final String coreTitle;
  final int? seasonNumber;
  final int? year;
  final bool preferTv;
  final bool isMotionComic;
  final bool expectsChineseScript;

  const CanonicalMediaQuery({
    required this.rawTitle,
    required this.cleanedTitle,
    required this.coreTitle,
    required this.seasonNumber,
    required this.year,
    required this.preferTv,
    required this.isMotionComic,
    required this.expectsChineseScript,
  });

  factory CanonicalMediaQuery.parse({
    required String title,
    String yearHint = '',
    String siteName = '',
    bool? preferTv,
    bool? isMotionComic,
  }) {
    final cleaned =
        CanonicalArtworkMatcher.cleanTitle(title, siteName: siteName);
    final effective = cleaned.isNotEmpty ? cleaned : title.trim();
    final season = CanonicalArtworkMatcher.extractSeasonNumber(title) ??
        CanonicalArtworkMatcher.extractSeasonNumber(effective);
    final core = CanonicalArtworkMatcher.normalizeCoreTitle(
      effective,
      stripSeason: season != null,
      siteName: siteName,
    );
    final extractedYear =
        CanonicalArtworkMatcher.extractYear(yearHint) ??
            CanonicalArtworkMatcher.extractYearFromTitle(title);
    final inferredTv = preferTv ??
        season != null ||
            RegExp(
              r'(?:第\s*[0-9一二三四五六七八九十百]+\s*[季部集期话]|更新至\s*(?:第\s*)?\d+|更至\s*(?:第\s*)?\d+|全\s*\d+\s*[集期话]|(?:电视|连续|网|短|韩|日|美|英|泰|港|台|国|国产)剧|剧集|番剧|动漫|综艺)',
            ).hasMatch(title);
    final motionComic =
        isMotionComic ?? CanonicalArtworkMatcher.isMotionComic(title);
    final hasCjk = CanonicalArtworkMatcher.containsCjk(effective);
    return CanonicalMediaQuery(
      rawTitle: title,
      cleanedTitle: effective,
      coreTitle: core,
      seasonNumber: season,
      year: extractedYear,
      preferTv: inferredTv,
      isMotionComic: motionComic,
      expectsChineseScript: hasCjk,
    );
  }
}

/// Evaluation verdict for one external candidate against a [CanonicalMediaQuery].
class CanonicalMatchVerdict {
  final bool accepted;
  final double score;
  final String reason;

  const CanonicalMatchVerdict({
    required this.accepted,
    required this.score,
    required this.reason,
  });

  static const CanonicalMatchVerdict empty = CanonicalMatchVerdict(
    accepted: false,
    score: -1000,
    reason: 'empty',
  );
}

/// Pure-Dart strict anti-mismatch title/year/form matcher.
///
/// Designed specifically to prevent the three catastrophic 0.7.7 failures:
/// 1. Reverse-substring false positives (`"地球"` matching `"流浪地球2"`).
/// 2. Cross-year homonym collisions (1994 remake vs 2024 release).
/// 3. Cross-medium / cross-season collisions (motion comic vs anime, S1 vs S2).
abstract final class CanonicalArtworkMatcher {
  static final RegExp _cjkRe = RegExp(r'[\u4E00-\u9FFF\u3400-\u4DBF]');
  static final RegExp _motionComicRe = RegExp(
    r'(?:动态漫(?:画)?|漫剧|有声漫(?:画)?|motion\s*comic)',
    caseSensitive: false,
  );
  static final RegExp _yearRe = RegExp(r'(?<!\d)(19\d{2}|20\d{2})(?!\d)');
  static final RegExp _bracketNoiseRe = RegExp(
    r'[\[\(（【]([^\]\)）】]{0,40})[\]\)）】]',
  );
  static final RegExp _metadataBracketInnerRe = RegExp(
    r'^(?:(?:19\d{2}|20\d{2}|4k|8k|2160p|1080p|720p|480p|uhd|fhd|hd|bd|ts|tc|cam|web-?dl|webrip|blu-?ray|remux|hdr\s*vivid|hdr10\+?|hdr|sdr|hlg|dolby(?:\s*(?:vision|atmos))?|dv|imax|hevc|avc|av1|h\.?265|h\.?264|x265|x264|10bit|8bit|aac|dts|atmos|(?:24|25|30|48|50|60|120)\s*(?:帧|fps)|臻彩(?:视界|max|超高清|版)?|杜比(?:视界|全景声|音效|版)?|菁彩(?:视界)?|帧绮映画|帧享(?:影音)?|极光|蓝光版?|原盘|原画|超高码率|高码(?:率|版)?|超高帧率|高帧率|秒播|备用线路|线路\s*\d+|国粤双语|国英双语|国台双语|国语版?|粤语版?|英语版?|日语版?|韩语版?|原声|双语|中英双字|中英字幕|简繁中字|简繁双字|简繁|中字版?|中文字幕|双字|未删减|无删减|完整版|加长版|导演剪辑版|修复版|超清版?|高清版?|抢先版|已完结|完结|连载中?|更新中|更新至(?:\s*(?:第\s*)?\d+\s*[集期话])?|更至(?:\s*(?:第\s*)?\d+\s*[集期话])?|全\s*\d+\s*[集期话]|全集|第\s*\d+\s*[集话]|玩偶|木偶|蜡笔|二小|夸克|阿里|迅雷|天翼|雷鲸|至臻|虎斑|欧歌|网盘|官源|独播|首发|无广告|弹幕版?)[\s/\\\-—–·•|+、]*)+$',
    caseSensitive: false,
  );
  static final RegExp _qualityNoiseRe = RegExp(
    r'(?<![a-zA-Z0-9\u4E00-\u9FFF])(?:4k\s*hdr|8k\s*hdr|4k\s*臻彩|4k版|8k版|4k|8k|2160p|1080p|720p|480p|uhd|fhd|hd|bd|ts|tc|cam|web-?dl|webrip|blu-?ray|remux|hdr\s*vivid|hdr10\+|hdr10|hdr|sdr|hlg|dolby(?:\s*(?:vision|atmos))?|dv|imax|hevc|avc|av1|h\.?265|h\.?264|x265|x264|10bit|8bit|aac|dts|atmos)(?![a-zA-Z0-9\u4E00-\u9FFF])',
    caseSensitive: false,
  );
  static final RegExp _frameRateNoiseRe = RegExp(
    r'(?<!\d)(?:24|25|30|48|50|60|120)\s*(?:帧率?|fps)(?:\s*臻彩)?(?![a-zA-Z0-9])',
    caseSensitive: false,
  );
  static final RegExp _invisibleMarksRe = RegExp(
    r'[\u200B-\u200F\uFE0E\uFE0F\uFEFF]',
  );
  static final RegExp _decorEmojiRe = RegExp(
    r'[❤♥♡🔥★☆⭐💎🎬📺⚡✨✅🎉👍🔴🟠🟡🟢🔵🟣🧸🦊🐇☁🌊🌸🍀🎯🏆👑]',
  );
  // Strip delimited trailing release years (1950–2035, e.g. "沙丘 2021") AND
  // glued modern CMS release years (2020–2035, e.g. "斗罗大陆2：绝世唐门2023"),
  // while preserving historical embedded-year titles like "请回答1988",
  // "神奇女侠1984", "我的1997", "2001太空漫游", "2046", "2012", and "1917".
  static final RegExp _delimitedTrailingYearRe = RegExp(
    r'(?:(?<=\S)[\s\-—–_·•|｜/]+(19[5-9]\d|20[0-3]\d)|(?<=[\u4E00-\u9FFF\u3400-\u4DBFa-zA-Z])(202\d|203[0-5]))$',
  );
  static final RegExp _titleBracketOrTrailingYearRe = RegExp(
    r'(?:[\[\(（【]\s*(19[2-9]\d|20[0-3]\d)\s*[\]\)）】]|(?<=\S)[\s\-—–_·•|｜/]+(19[5-9]\d|20[0-3]\d)(?:$|\s)|(?<=[\u4E00-\u9FFF\u3400-\u4DBFa-zA-Z])(202\d|203[0-5])$)',
  );
  static final RegExp _donghuaAnnualSuffixRe = RegExp(
    r'(?:年番\s*[0-9一二三四五六七八九十]*|动画版|动漫版)',
  );
  // Known pan/source/channel/quality leading prefixes separated from the real
  // show name by whitespace or delimiters (e.g. "玩偶剧集 不为人知的故事",
  // "臻彩视界 欢迎来龙餐馆", "4K 玩偶剧集_不为人知的故事").
  // Ambiguous words like "极速/极光/闪电/移动/南风/阿里/小米/多多/115/UC" REQUIRE
  // an explicit source/quality suffix so real titles like "极速 追杀" stay safe.
  static final RegExp _leadingSourcePrefixRe = RegExp(
    r'^(?:(?:玩偶|木偶|蜡笔|二小|欧歌|天翼|雷鲸|至臻|虎斑|夸克|迅雷|网盘|官源|精品|独家|热播|新剧|新片|帧享|帧绮)(?:哥哥|姐姐|剧集|电影|动漫|综艺|短剧|纪录片|4K|8K|资源|频道|专线|线路|影视|影院|合集|视界|映画|影音|率)?|(?:小米|闪电|多多|南风|阿里|百度|115|UC|移动|联通|电信|极光|极速|蓝光|原盘|高码)(?:哥哥|姐姐|剧集|电影|动漫|综艺|短剧|纪录片|4K|8K|资源|频道|专线|线路|影视|影院|合集|视界|映画|影音|率|网盘)|(?:臻彩视界|臻彩MAX|臻彩超高清|臻彩版?|杜比视界|杜比全景声|菁彩HDR|菁彩视界|菁彩|帧绮映画|帧享影音|蓝光原盘|蓝光4K|超清4K|4K原盘|4K剧集|4K电影|4K资源|4K臻彩|4KHDR|4K|8K|2160P|1080P|HDR10\+|HDR|高码率|高帧率|(?:24|25|30|48|50|60|120)\s*(?:帧|fps)|剧集|电影|动漫|综艺|短剧|纪录片))(?:\s+|[\s\-—–_·•|｜:/\\：、.]+)',
    caseSensitive: false,
  );
  static final RegExp _cnNoiseRe = RegExp(
    r'(?:(?<![\u4E00-\u9FFF])(?:臻彩视界|臻彩MAX|臻彩超高清|臻彩版?|杜比视界|杜比全景声|杜比音效|杜比版?|菁彩HDR|菁彩视界|菁彩|帧绮映画|帧享影音|帧享|极光4K|蓝光原盘|蓝光4K|超清4K|4K原盘|原盘|原画|超高码率|高码率|高码版?|高帧率|超高帧率|秒播|备用线路|线路\s*\d+|国粤双语|国英双语|国台双语|国语版?|粤语版?|英语版?|日语版?|韩语版?|原声版?|双语版?|中英双字|中英字幕|简繁中字|简繁双字|中文字幕|中字版?|简繁|双字|未删减|无删减|完整版|加长版|导演剪辑版|修复版|蓝光版?|超清版?|高清版?|抢先版|已完结|完结(?!篇)|连载中?|更新中|更新至\s*(?:第\s*)?\d+\s*[集期话]?|更至\s*(?:第\s*)?\d+\s*[集期话]?|更新至\s*(?:高清|超清|蓝光|4K|1080P|HD|TC|中字)?|更至|全\s*\d+\s*[集期话]?|全集|第\s*\d+\s*[集话])(?![\u4E00-\u9FFF]))',
    caseSensitive: false,
  );
  static final RegExp _seasonCnRe = RegExp(
    r'第\s*([0-9]{1,2}|[一二三四五六七八九十]+)\s*[季部期]',
  );
  static final RegExp _seasonEnRe = RegExp(
    r'(?:\bseason\s*|\bs)0?([1-9][0-9]?)\b',
    caseSensitive: false,
  );
  // Match both whitespace-delimited and Chinese-adjacent sequel digits
  // ("流浪地球2", "庆余年2", "速度与激情10") while ignoring non-sequel words.
  static final RegExp _trailingNumRe = RegExp(
    r'(?:^|\s|(?<=[\u4E00-\u9FFF\u3400-\u4DBF]))([2-9]|1[0-9])$',
  );
  static final RegExp _genericSiteWordsRe = RegExp(
    r'^(?:电影|剧集|影视|影院|资源|天堂|天空|星空|阳光|樱花|高分|豆瓣|合集|精选|热播|推荐|免费|高清|超清|蓝光|4K|8K|弹幕|动漫|综艺|短剧|在线|视频|直播|网盘)$',
    caseSensitive: false,
  );
  static final RegExp _nonCoreRe = RegExp(
    r'[^a-z0-9\u4E00-\u9FFF\u3400-\u4DBF\u3040-\u30FF\uAC00-\uD7AF]+',
  );

  static bool containsCjk(String text) => _cjkRe.hasMatch(text);

  static bool isMotionComic(String text) => _motionComicRe.hasMatch(text);

  /// Extracts a release year ONLY when bracketed `(2024)` / `【2024】` or
  /// cleanly delimited at the end of a title (`沙丘 2021`). Avoids misreading
  /// embedded-year titles like `"请回答1988"`, `"2001太空漫游"`, or `"2012"`.
  static int? extractYearFromTitle(String title) {
    final trimmed = title.trim();
    if (trimmed.isEmpty) return null;
    final matches =
        _titleBracketOrTrailingYearRe.allMatches(trimmed).toList(growable: false);
    for (var i = matches.length - 1; i >= 0; i--) {
      final raw = matches[i].group(1) ?? matches[i].group(2) ?? matches[i].group(3);
      final y = raw == null ? null : int.tryParse(raw);
      if (y != null && y >= 1920 && y <= 2035) return y;
    }
    return null;
  }

  static int? extractYear(String text) {
    final trimmed = text.trim();
    if (trimmed.isEmpty) return null;
    final matches = _yearRe.allMatches(trimmed).toList(growable: false);
    if (matches.isEmpty) return null;
    // Prefer the last plausible year token (often release year at end).
    for (var i = matches.length - 1; i >= 0; i--) {
      final y = int.tryParse(matches[i].group(1)!);
      if (y != null && y >= 1920 && y <= 2035) return y;
    }
    return null;
  }

  static int? _parseChineseNumeral(String raw) {
    final asInt = int.tryParse(raw);
    if (asInt != null && asInt > 0 && asInt <= 30) return asInt;
    const map = <String, int>{
      '一': 1,
      '二': 2,
      '两': 2,
      '三': 3,
      '四': 4,
      '五': 5,
      '六': 6,
      '七': 7,
      '八': 8,
      '九': 9,
      '十': 10,
    };
    if (map.containsKey(raw)) return map[raw];
    if (raw.startsWith('十') && raw.length == 2) {
      final ones = map[raw[1]];
      return ones != null ? 10 + ones : null;
    }
    return null;
  }

  static int? extractSeasonNumber(String text) {
    // Strip "更新至第08期" / "更至第08话" before checking season so episode
    // counters are never mistaken for a Season number (e.g. Season 8).
    final sanitized = text.replaceAll(
      RegExp(r'(?:更新至|更至)\s*第?\s*\d+\s*[集期话]'),
      ' ',
    );
    final cn = _seasonCnRe.firstMatch(sanitized);
    if (cn != null) {
      return _parseChineseNumeral(cn.group(1)!);
    }
    final en = _seasonEnRe.firstMatch(sanitized);
    if (en != null) {
      return int.tryParse(en.group(1)!);
    }
    return null;
  }

  static String _stripLeadingSitePrefix(String input, String siteName) {
    final cleanedSite = siteName
        .replaceAll(_invisibleMarksRe, '')
        .replaceAll(_decorEmojiRe, ' ')
        .trim();
    if (cleanedSite.isEmpty) return input;
    final splitTokens = cleanedSite
        .split(RegExp(r'[\s|｜/\\·•\-—–_:：()（）\[\]【】]+'))
        .map((e) => e.trim())
        .where((e) => e.length >= 2 && !_genericSiteWordsRe.hasMatch(e))
        .toList();
    final tokens = <String>[
      if (cleanedSite.length >= 2) cleanedSite,
      ...splitTokens,
    ].toSet().toList()
      ..sort((a, b) => b.length.compareTo(a.length));
    var current = input;
    for (final token in tokens) {
      final escaped = RegExp.escape(token);
      final re = RegExp(
        '^$escaped(?:哥哥|姐姐|剧集|电影|动漫|综艺|短剧|纪录片|4K|8K|资源|频道|专线|线路|影视|影院)?(?:\\s+|[\\s\\-—–_·•|｜:/\\\\：、.]+)',
        caseSensitive: false,
      );
      final match = re.firstMatch(current);
      if (match != null) {
        final rest = current.substring(match.end).trim();
        if (rest.length >= 2) {
          current = rest;
          break;
        }
      }
    }
    return current;
  }

  static String _processBracketsSafely(String input) {
    if (!_bracketNoiseRe.hasMatch(input)) return input;
    // Pass 1: strip brackets whose contents are clearly CMS metadata tags
    // (quality, codec, year, language, update count, source name), unless
    // stripping them would wipe out the entire meaningful title (e.g. "【1917】"
    // or "【1917】 4K").
    final pass1 = input.replaceAllMapped(_bracketNoiseRe, (m) {
      final inner = (m.group(1) ?? '').trim();
      if (inner.isEmpty) return ' ';
      if (_metadataBracketInnerRe.hasMatch(inner)) return ' ';
      return m.group(0)!;
    });
    final pass1Meaningful = pass1
        .replaceAll(_qualityNoiseRe, ' ')
        .replaceAll(_frameRateNoiseRe, ' ')
        .replaceAll(_cnNoiseRe, ' ')
        .replaceAll(RegExp(r'[\s\-—–_·•|｜:/\\：、.]+'), '')
        .trim();
    var s = pass1Meaningful.isNotEmpty
        ? pass1.replaceAll(RegExp(r'\s+'), ' ').trim()
        : input
            .replaceAllMapped(
              _bracketNoiseRe,
              (m) => ' ${(m.group(1) ?? '').trim()} ',
            )
            .replaceAll(RegExp(r'\s+'), ' ')
            .trim();
    // Pass 2: if non-metadata brackets remain (e.g. "【我推的孩子】 第二季",
    // "[REC]", or trailing remarks like "片名 (美版)"), unwrap brackets when
    // stripping would erase the real title, otherwise keep genuine subtitles
    // like "[Heaven's Feel]" or "(500) Days of Summer".
    if (_bracketNoiseRe.hasMatch(s)) {
      final strippedAll = s
          .replaceAll(_bracketNoiseRe, ' ')
          .replaceAll(_seasonCnRe, ' ')
          .replaceAll(_seasonEnRe, ' ')
          .replaceAll(RegExp(r'[\s\-—–_·•|｜:/\\：、.]+'), '')
          .trim();
      if (strippedAll.length < 2) {
        // The bracketed segment IS the title itself (e.g. "【我推的孩子】", "[REC]").
        s = s.replaceAllMapped(
          _bracketNoiseRe,
          (m) => ' ${(m.group(1) ?? '').trim()} ',
        );
      }
    }
    return s.replaceAll(RegExp(r'\s+'), ' ').trim();
  }

  static String _replaceNoiseGuarded(String input, RegExp pattern) {
    if (!pattern.hasMatch(input)) return input;
    final candidate = input
        .replaceAll(pattern, ' ')
        .replaceAll(RegExp(r'\s+'), ' ')
        .replaceAll(RegExp(r'^[\-—–_·•|｜:/\\：、.+]+|[\-—–_·•|｜:/\\：、.+]+$'), '')
        .trim();
    if (candidate.length >= 2) return candidate;
    // Allow 1-char CJK title only if original already had 1 CJK char outside noise
    if (candidate.length == 1 && containsCjk(candidate) && input.trim().length > 2) {
      return candidate;
    }
    return input;
  }

  /// Strips source/line prefixes (e.g. "玩偶剧集 不为人知的故事 更新至",
  /// "臻彩视界 欢迎来龙餐馆（臻彩） 4K HDR 60帧", "4K 玩偶剧集_不为人知的故事"),
  /// codec/language/framerate tags, delimited trailing release years, and
  /// metadata brackets while preserving real titles like "【我推的孩子】",
  /// "请回答1988", "4K人生", "犬夜叉 完结篇", and "2012".
  static String cleanTitle(String raw, {String siteName = ''}) {
    var s = raw
        .replaceAll(_invisibleMarksRe, '')
        .replaceAll(_decorEmojiRe, ' ')
        .trim();
    if (s.isEmpty) return '';
    s = _processBracketsSafely(s);
    s = s.replaceAll(RegExp(r'\s+'), ' ').trim();
    // Iteratively peel stacked leading site / source / quality prefixes (up to 4)
    // such as "4K 玩偶剧集 臻彩视界 剧名" or "玩偶剧集_不为人知的故事".
    for (var i = 0; i < 4; i++) {
      final before = s;
      if (siteName.trim().isNotEmpty) {
        s = _stripLeadingSitePrefix(s, siteName);
      }
      final m = _leadingSourcePrefixRe.firstMatch(s);
      if (m != null) {
        final rest = s.substring(m.end).trim();
        if (rest.length >= 2) {
          s = rest;
        }
      }
      if (s == before) break;
    }
    // Convert dot-delimited release tags (e.g. "流浪地球.4K.HDR.60fps") into
    // space-delimited tokens only when a dot precedes known release/quality tags.
    s = s.replaceAllMapped(
      RegExp(
        r'\.(?=(?:4k|8k|2160p|1080p|720p|480p|uhd|fhd|hd|bd|hdr|sdr|hlg|dv|dolby|hevc|av1|x26[45]|h\.?26[45]|10bit|web|blu|remux|aac|dts|atmos|(?:24|25|30|48|50|60|120)\s*(?:fps|帧)|臻彩|杜比|蓝光|国语|中字))',
        caseSensitive: false,
      ),
      (_) => ' ',
    );
    s = _replaceNoiseGuarded(s, _frameRateNoiseRe);
    s = _replaceNoiseGuarded(s, _qualityNoiseRe);
    s = _replaceNoiseGuarded(s, _cnNoiseRe);
    // Re-check site/source prefix once more in case a leading quality tag was
    // just stripped (e.g. "HDR 玩偶剧集 不为人知的故事").
    if (siteName.trim().isNotEmpty) {
      s = _stripLeadingSitePrefix(s, siteName);
    }
    final latePrefix = _leadingSourcePrefixRe.firstMatch(s);
    if (latePrefix != null) {
      final rest = s.substring(latePrefix.end).trim();
      if (rest.length >= 2) s = rest;
    }
    s = s.replaceAll(RegExp(r'\s+'), ' ').trim();
    final yearTrimmed = s.replaceAll(_delimitedTrailingYearRe, '').trim();
    if (yearTrimmed.length >= 2) {
      s = yearTrimmed;
    }
    s = s.replaceAll(RegExp(r'^[\-—–_·•|｜:/\\：、.]+|[\-—–_·•|｜:/\\：、.]+$'), '').trim();
    return s;
  }

  /// Replaces Unicode Roman numerals (`Ⅰ..Ⅵ`) and CJK-adjacent ASCII Roman
  /// numerals (`II`/`III`/`IV`) with Arabic digits so "斗罗大陆Ⅱ绝世唐门" and
  /// "斗罗大陆II绝世唐门" match "斗罗大陆2：绝世唐门".
  static String normalizeRomanNumerals(String input) {
    var s = input
        .replaceAll('Ⅰ', '1')
        .replaceAll('Ⅱ', '2')
        .replaceAll('Ⅲ', '3')
        .replaceAll('Ⅳ', '4')
        .replaceAll('Ⅴ', '5')
        .replaceAll('Ⅵ', '6');
    s = s.replaceAllMapped(
      RegExp(
        r'(?<=[\u4E00-\u9FFF\u3400-\u4DBF\s])(IV|III|II)(?=[\u4E00-\u9FFF\u3400-\u4DBF\s:：\-]|$)',
      ),
      (m) => switch (m.group(1)) {
        'II' => '2',
        'III' => '3',
        'IV' => '4',
        _ => m.group(0)!,
      },
    );
    return s;
  }

  static String normalizeCoreTitle(
    String raw, {
    bool stripSeason = false,
    String siteName = '',
  }) {
    var cleaned = cleanTitle(raw, siteName: siteName);
    if (cleaned.isEmpty) {
      cleaned = raw.replaceAll(RegExp(r'[\[\]\(\)（）【】]'), ' ').trim();
    }
    var s = normalizeRomanNumerals(cleaned);
    if (stripSeason) {
      s = s.replaceAll(_seasonCnRe, ' ');
      s = s.replaceAll(_seasonEnRe, ' ');
    }
    s = s.replaceAll(_donghuaAnnualSuffixRe, ' ');
    s = s.toLowerCase().replaceAll(_nonCoreRe, '');
    return s;
  }

  /// Splits a raw CMS title into refined editorial display components for
  /// cinematic typography fallback when no PNG ClearLogo is available.
  static ({String mainTitle, String eyebrow, String badge}) splitEditorialTitle(
    String raw, {
    String siteName = '',
  }) {
    final cleaned = cleanTitle(raw, siteName: siteName);
    if (cleaned.isEmpty) {
      return (mainTitle: raw.trim(), eyebrow: '', badge: '');
    }
    var working = cleaned;
    String badge = '';
    final seasonMatch = _seasonCnRe.firstMatch(working) ?? _seasonEnRe.firstMatch(working);
    if (seasonMatch != null) {
      final token = seasonMatch.group(0)!.trim();
      final rest = working.replaceFirst(token, '').replaceAll(RegExp(r'\s+'), ' ').trim();
      final trimmedRest =
          rest.replaceAll(RegExp(r'^[\-·•|:：]+|[\-·•|:：]+$'), '').trim();
      if (trimmedRest.isNotEmpty) {
        working = trimmedRest;
        badge = token;
      }
    }
    final colonMatch = RegExp(r'\s*[:：]\s*').firstMatch(working);
    if (colonMatch != null) {
      final left = working.substring(0, colonMatch.start).trim();
      final right = working.substring(colonMatch.end).trim();
      if (left.length >= 2 && right.length >= 2) {
        // Put franchise prefix on subtle eyebrow, memorable arc title as hero
        return (mainTitle: right, eyebrow: left, badge: badge);
      }
    }
    return (mainTitle: working, eyebrow: '', badge: badge);
  }

  /// Evaluates a candidate media item against [query].
  ///
  /// Candidates with `accepted == false` MUST be discarded.
  static CanonicalMatchVerdict evaluate({
    required CanonicalMediaQuery query,
    required String candidateTitle,
    String candidateOriginalTitle = '',
    List<String> candidateAliases = const <String>[],
    String candidateYear = '',
    bool? candidateIsTv,
    String candidateExtraContext = '',
    double minScore = 70.0,
    bool allowSeriesPremiereYear = false,
  }) {
    if (query.coreTitle.isEmpty) return CanonicalMatchVerdict.empty;

    final combinedContext =
        '$candidateTitle $candidateOriginalTitle ${candidateAliases.join(' ')} $candidateExtraContext';
    final candIsMotion = isMotionComic(combinedContext);
    if (query.isMotionComic != candIsMotion) {
      return const CanonicalMatchVerdict(
        accepted: false,
        score: -1000,
        reason: 'motion_comic_mismatch',
      );
    }

    // Strict season isolation when both sides declare an explicit season.
    final candSeason = extractSeasonNumber(candidateTitle) ??
        extractSeasonNumber(candidateOriginalTitle);
    if (query.seasonNumber != null &&
        candSeason != null &&
        query.seasonNumber != candSeason) {
      return const CanonicalMatchVerdict(
        accepted: false,
        score: -900,
        reason: 'season_mismatch',
      );
    }

    // Strict year gate: reject >= 2 years drift whenever both years are known,
    // except for multi-season TV series records (e.g. TMDB series-level
    // `first_air_date` of Season 1 matched against a Season 2+ query).
    final candYearInt =
        extractYear(candidateYear) ?? extractYear(candidateTitle);
    double yearScore = 0.0;
    if (query.year != null && candYearInt != null) {
      final diff = (query.year! - candYearInt).abs();
      final isMultiSeasonSeriesPremiere = allowSeriesPremiereYear &&
          candidateIsTv == true &&
          candSeason == null &&
          query.seasonNumber != null &&
          query.seasonNumber! >= 2 &&
          candYearInt <= query.year! + 1 &&
          (query.year! - candYearInt) <= (query.seasonNumber! * 2 + 6);
      if (diff == 0) {
        yearScore = 35.0;
      } else if (diff == 1) {
        yearScore = 12.0;
      } else if (isMultiSeasonSeriesPremiere) {
        yearScore = 8.0;
      } else {
        return CanonicalMatchVerdict(
          accepted: false,
          score: -800,
          reason: 'year_mismatch(${query.year}!=$candYearInt)',
        );
      }
    }

    // Evaluate against localized title, original title, and authoritative aliases.
    final titleNames = <String>[
      candidateTitle,
      if (candidateOriginalTitle.trim().isNotEmpty &&
          candidateOriginalTitle.trim() != candidateTitle.trim())
        candidateOriginalTitle,
      for (final alias in candidateAliases)
        if (alias.trim().isNotEmpty &&
            alias.trim() != candidateTitle.trim() &&
            alias.trim() != candidateOriginalTitle.trim())
          alias.trim(),
    ];

    double bestTitleScore = -1000.0;
    String bestTitleReason = 'title_mismatch';
    final qTrail = _trailingNumRe.firstMatch(query.cleanedTitle)?.group(1);
    // For franchise-colon titles carrying a sequel digit before the colon
    // (e.g. "斗罗大陆2：绝世唐门" -> eyebrow "斗罗大陆2", mainTitle "绝世唐门"),
    // domestic catalogs like Maoyan sometimes omit the franchise digit
    // ("斗罗大陆 绝世唐门", 2023). Allow matching that exact franchise+subtitle
    // core ONLY when release years also align within ±1 year.
    String? franchiseSubtitleAltCore;
    final qEditorial = splitEditorialTitle(query.cleanedTitle);
    if (qEditorial.eyebrow.length >= 2 && qEditorial.mainTitle.length >= 3) {
      final eyebrowNoDigit = normalizeRomanNumerals(qEditorial.eyebrow)
          .replaceFirst(RegExp(r'\s*[2-9]$'), '')
          .trim();
      if (eyebrowNoDigit.length >= 2 &&
          eyebrowNoDigit != normalizeRomanNumerals(qEditorial.eyebrow).trim()) {
        final alt = normalizeCoreTitle(
          '$eyebrowNoDigit${qEditorial.mainTitle}',
          stripSeason: query.seasonNumber != null,
        );
        if (alt.length >= 5 && alt != query.coreTitle) {
          franchiseSubtitleAltCore = alt;
        }
      }
    }
    for (final name in titleNames) {
      final strippedSeason = query.seasonNumber != null || candSeason != null;
      final candCore =
          normalizeCoreTitle(name, stripSeason: strippedSeason);
      if (candCore.isEmpty) continue;

      final cleanedCand = cleanTitle(name);
      final cTrail = _trailingNumRe.firstMatch(cleanedCand)?.group(1);
      final hasSequelConflict =
          qTrail != cTrail && (qTrail != null || cTrail != null);

      if (candCore == query.coreTitle) {
        if (hasSequelConflict && query.seasonNumber == null) {
          if (bestTitleScore < -600.0) {
            bestTitleScore = -600.0;
            bestTitleReason = 'sequel_number_mismatch';
          }
          continue;
        }
        bestTitleScore = 100.0;
        bestTitleReason = 'exact_title';
        break;
      }

      if (franchiseSubtitleAltCore != null &&
          candCore == franchiseSubtitleAltCore &&
          query.year != null &&
          candYearInt != null &&
          (query.year! - candYearInt).abs() <= 1 &&
          bestTitleScore < 96.0) {
        bestTitleScore = 96.0;
        bestTitleReason = 'franchise_subtitle_match';
        continue;
      }

      if (hasSequelConflict && query.seasonNumber == null) {
        if (bestTitleScore < -600.0) {
          bestTitleScore = -600.0;
          bestTitleReason = 'sequel_number_mismatch';
        }
        continue;
      }

      // Allow controlled subtitle extension on candidate ONLY (never reverse
      // substring where candidate is shorter than query!), e.g.:
      // query="庆余年", candidate="庆余年：范闲传" or "庆余年 第一季".
      if (candCore.startsWith(query.coreTitle)) {
        final ratio = query.coreTitle.length / candCore.length;
        final hasSubtitleSep = cleanedCand.contains(':') ||
            cleanedCand.contains('：') ||
            cleanedCand.contains(' ');
        if (ratio >= 0.72 || (hasSubtitleSep && query.coreTitle.length >= 2 && ratio >= 0.55)) {
          final score = 70.0 + (ratio * 20.0);
          if (score > bestTitleScore) {
            bestTitleScore = score;
            bestTitleReason = 'controlled_prefix';
          }
        }
      }
    }

    if (bestTitleScore < 0) {
      return CanonicalMatchVerdict(
        accepted: false,
        score: bestTitleScore,
        reason: bestTitleReason,
      );
    }

    var total = bestTitleScore + yearScore;
    if (candidateIsTv != null) {
      if (candidateIsTv == query.preferTv) {
        total += 15.0;
      } else {
        // Penalize Movie vs TV mismatch; require exact title + year alignment
        // or reject.
        if (bestTitleReason != 'exact_title') {
          return const CanonicalMatchVerdict(
            accepted: false,
            score: -500,
            reason: 'media_type_mismatch_non_exact',
          );
        }
        total -= 22.0;
      }
    }

    final accepted = total >= minScore;
    return CanonicalMatchVerdict(
      accepted: accepted,
      score: total,
      reason: accepted ? bestTitleReason : 'below_threshold($total)',
    );
  }
}

/// Verified, tightly cropped transparent PNG ClearLogo output.
class StrictClearLogoResult {
  final Uint8List pngBytes;
  final int width;
  final int height;
  final double borderTransparentRatio;
  final double strokeRatio;
  final double avgInkLuma;
  final bool isDarkInk;

  const StrictClearLogoResult({
    required this.pngBytes,
    required this.width,
    required this.height,
    required this.borderTransparentRatio,
    required this.strokeRatio,
    required this.avgInkLuma,
    required this.isDarkInk,
  });

  double get aspectRatio => height > 0 ? width / height : 1.0;
}

/// Pure-Dart strict transparent PNG ClearLogo verifier, fake-checkerboard
/// detector, dark-ink detector, and tight auto-trimmer.
///
/// Safe to execute inside `Isolate.run(...)`.
abstract final class StrictClearLogoVerifier {
  static const int minTrimmedWidth = 120;
  static const int minTrimmedHeight = 28;
  static const double minBorderTransparentRatio = 0.85;
  static const double minTrimmedAspectRatio = 1.25;
  static const double maxTrimmedAspectRatio = 7.50;
  static const double minStrokeRatio = 0.06;
  static const double maxStrokeRatio = 0.74;
  static const double darkInkLumaThreshold = 0.30;

  static const List<int> _pngSig = <int>[137, 80, 78, 71, 13, 10, 26, 10];
  static final Uint32List _crcTable = _buildCrcTable();

  static bool hasPngSignature(Uint8List bytes) {
    if (bytes.length < 33) return false;
    for (var i = 0; i < 8; i++) {
      if (bytes[i] != _pngSig[i]) return false;
    }
    return true;
  }

  /// Validates and trims [rawBytes]. Returns `null` on ANY quality violation.
  ///
  /// When [allowCompactTitleLogo] is `true` (used strictly for authoritative
  /// official ClearLogo endpoints such as TMDB / Bilibili / Metahub), stacked
  /// 2-line CJK calligraphy titles (`aspect >= 0.78`) and tightly cropped
  /// transparent PNGs with transparent corners are accepted while still
  /// rejecting 100% of opaque banners and fake checkerboards.
  static StrictClearLogoResult? verifyAndTrim(
    Uint8List rawBytes, {
    bool allowCompactTitleLogo = false,
  }) {
    final decoded = _decodePngToRgba(rawBytes);
    if (decoded == null) return null;
    final w = decoded.width;
    final h = decoded.height;
    final rgba = decoded.rgba;
    if (w < 48 || h < 20 || w > 4096 || h > 2048) return null;

    // 1. Perimeter transparency gate (outer 2px ring >= 85% transparent, or
    //    tight-cropped official ClearLogo with transparent corners & >=22%
    //    overall transparency).
    int borderTotal = 0;
    int borderTransparent = 0;
    for (int y = 0; y < h; y++) {
      final isTopOrBottom = y < 2 || y >= h - 2;
      for (int x = 0; x < w; x++) {
        if (!isTopOrBottom && x >= 2 && x < w - 2) continue;
        borderTotal++;
        final a = rgba[(y * w + x) * 4 + 3];
        if (a <= 16) borderTransparent++;
      }
    }
    final borderRatio =
        borderTotal > 0 ? (borderTransparent / borderTotal) : 0.0;
    if (borderRatio < minBorderTransparentRatio) {
      if (!allowCompactTitleLogo || borderRatio < 0.45) return null;
      int transparentCorners = 0;
      for (final pt in <(int, int)>[
        (0, 0),
        (w - 1, 0),
        (0, h - 1),
        (w - 1, h - 1),
      ]) {
        if (rgba[(pt.$2 * w + pt.$1) * 4 + 3] <= 16) {
          transparentCorners++;
        }
      }
      if (transparentCorners < 3) return null;
      int totalTransparent = 0;
      final totalPixels = w * h;
      for (int i = 3; i < rgba.length; i += 4) {
        if (rgba[i] <= 16) totalTransparent++;
      }
      if (totalTransparent / totalPixels < 0.22) return null;
    }

    // 2. Fake checkerboard transparency rejection on opaque corners/edges.
    if (_looksLikeFakeCheckerboard(rgba, w, h)) return null;

    // 3. Scan tight bounding box + stroke density + ink luma.
    int minX = w;
    int minY = h;
    int maxX = -1;
    int maxY = -1;
    int visibleInImage = 0;
    double lumaSum = 0.0;
    double chromaSum = 0.0;
    int brightCount = 0;
    int lumaCount = 0;

    for (int y = 0; y < h; y++) {
      final row = y * w;
      for (int x = 0; x < w; x++) {
        final idx = (row + x) * 4;
        final a = rgba[idx + 3];
        if (a >= 24) {
          if (x < minX) minX = x;
          if (x > maxX) maxX = x;
          if (y < minY) minY = y;
          if (y > maxY) maxY = y;
        }
        if (a >= 48) {
          visibleInImage++;
          final r = rgba[idx] / 255.0;
          final g = rgba[idx + 1] / 255.0;
          final b = rgba[idx + 2] / 255.0;
          final luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
          final maxC = math.max(r, math.max(g, b));
          final minC = math.min(r, math.min(g, b));
          lumaSum += luma;
          chromaSum += maxC - minC;
          if (luma >= 0.45) brightCount++;
          lumaCount++;
        }
      }
    }
    if (maxX < minX || maxY < minY || visibleInImage == 0) return null;

    final trimMinX = math.max(0, minX - 2);
    final trimMinY = math.max(0, minY - 2);
    final trimMaxX = math.min(w - 1, maxX + 2);
    final trimMaxY = math.min(h - 1, maxY + 2);
    final trimmedW = trimMaxX - trimMinX + 1;
    final trimmedH = trimMaxY - trimMinY + 1;

    final minW = allowCompactTitleLogo ? 84 : minTrimmedWidth;
    if (trimmedW < minW || trimmedH < minTrimmedHeight) return null;

    final aspect = trimmedW / trimmedH;
    final minAspect = allowCompactTitleLogo ? 0.78 : minTrimmedAspectRatio;
    if (aspect < minAspect || aspect > maxTrimmedAspectRatio) {
      return null;
    }

    final strokeRatio = visibleInImage / (trimmedW * trimmedH);
    final maxStroke = allowCompactTitleLogo ? 0.84 : maxStrokeRatio;
    if (strokeRatio < minStrokeRatio || strokeRatio > maxStroke) {
      return null;
    }

    final avgLuma = lumaCount > 0 ? (lumaSum / lumaCount) : 0.8;
    final avgChroma = lumaCount > 0 ? (chromaSum / lumaCount) : 0.0;
    final brightRatio = lumaCount > 0 ? (brightCount / lumaCount) : 1.0;
    // Only auto-recolor genuinely monochrome near-black wordmarks; never
    // flatten colorful gold/blue/red illustrated anime/drama ClearLogos!
    final darkInk = avgLuma < 0.24 && brightRatio < 0.12 && avgChroma < 0.16;

    final trimmedRgba = Uint8List(trimmedW * trimmedH * 4);
    for (int dy = 0; dy < trimmedH; dy++) {
      final src = ((trimMinY + dy) * w + trimMinX) * 4;
      final dst = dy * trimmedW * 4;
      trimmedRgba.setRange(dst, dst + trimmedW * 4, rgba, src);
    }

    final trimmedPng = encodeRgbaToPng(trimmedRgba, trimmedW, trimmedH);
    return StrictClearLogoResult(
      pngBytes: trimmedPng,
      width: trimmedW,
      height: trimmedH,
      borderTransparentRatio: borderRatio,
      strokeRatio: strokeRatio,
      avgInkLuma: avgLuma,
      isDarkInk: darkInk,
    );
  }

  static bool _looksLikeFakeCheckerboard(Uint8List rgba, int w, int h) {
    // Sample a horizontal band along row y=4; fake PNGs downloaded from stock
    // aggregators show alternating neutral gray / white opaque blocks.
    if (w < 32 || h < 16) return false;
    final y = math.min(4, h - 1);
    int opaqueNeutral = 0;
    int transitions = 0;
    int prevBucket = -1;
    final step = math.max(1, w ~/ 64);
    int sampled = 0;
    for (int x = 0; x < w; x += step) {
      final idx = (y * w + x) * 4;
      final r = rgba[idx];
      final g = rgba[idx + 1];
      final b = rgba[idx + 2];
      final a = rgba[idx + 3];
      sampled++;
      if (a > 240 && (r - g).abs() <= 6 && (g - b).abs() <= 6 && r >= 175) {
        opaqueNeutral++;
        final bucket = r >= 235 ? 1 : 0;
        if (prevBucket != -1 && prevBucket != bucket) {
          transitions++;
        }
        prevBucket = bucket;
      } else {
        prevBucket = -1;
      }
    }
    return sampled > 12 && opaqueNeutral > sampled * 0.7 && transitions >= 4;
  }

  static Uint32List _buildCrcTable() {
    final table = Uint32List(256);
    for (int n = 0; n < 256; n++) {
      int c = n;
      for (int k = 0; k < 8; k++) {
        c = (c & 1) != 0 ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1);
      }
      table[n] = c;
    }
    return table;
  }

  static int _crc32(List<int> bytes) {
    int crc = 0xFFFFFFFF;
    for (int i = 0; i < bytes.length; i++) {
      crc = _crcTable[(crc ^ bytes[i]) & 0xFF] ^ (crc >>> 8);
    }
    return (crc ^ 0xFFFFFFFF) & 0xFFFFFFFF;
  }

  static int _readU32(Uint8List b, int off) =>
      ((b[off] & 0xFF) << 24) |
      ((b[off + 1] & 0xFF) << 16) |
      ((b[off + 2] & 0xFF) << 8) |
      (b[off + 3] & 0xFF);

  static void _writeU32(BytesBuilder out, int value) {
    out.addByte((value >>> 24) & 0xFF);
    out.addByte((value >>> 16) & 0xFF);
    out.addByte((value >>> 8) & 0xFF);
    out.addByte(value & 0xFF);
  }

  static int _paeth(int a, int b, int c) {
    final p = a + b - c;
    final pa = (p - a).abs();
    final pb = (p - b).abs();
    final pc = (p - c).abs();
    if (pa <= pb && pa <= pc) return a;
    if (pb <= pc) return b;
    return c;
  }

  static Uint8List? _unfilterRow(
    int filterType,
    Uint8List src,
    int offset,
    int rowBytes,
    Uint8List? prev,
    int bpp,
  ) {
    final row = Uint8List(rowBytes);
    switch (filterType) {
      case 0:
        row.setRange(0, rowBytes, src, offset);
        return row;
      case 1:
        for (int i = 0; i < rowBytes; i++) {
          final left = i >= bpp ? row[i - bpp] : 0;
          row[i] = (src[offset + i] + left) & 0xFF;
        }
        return row;
      case 2:
        for (int i = 0; i < rowBytes; i++) {
          final up = prev != null ? prev[i] : 0;
          row[i] = (src[offset + i] + up) & 0xFF;
        }
        return row;
      case 3:
        for (int i = 0; i < rowBytes; i++) {
          final left = i >= bpp ? row[i - bpp] : 0;
          final up = prev != null ? prev[i] : 0;
          row[i] = (src[offset + i] + ((left + up) >> 1)) & 0xFF;
        }
        return row;
      case 4:
        for (int i = 0; i < rowBytes; i++) {
          final left = i >= bpp ? row[i - bpp] : 0;
          final up = prev != null ? prev[i] : 0;
          final ul = (prev != null && i >= bpp) ? prev[i - bpp] : 0;
          row[i] = (src[offset + i] + _paeth(left, up, ul)) & 0xFF;
        }
        return row;
      default:
        return null;
    }
  }

  static void _writeRgbaPixel({
    required Uint8List outRgba,
    required int outOffset,
    required Uint8List row,
    required int x,
    required int bitDepth,
    required int colorType,
    required Uint8List? palette,
    required Uint8List? trns,
  }) {
    if (colorType == 6) {
      final step = bitDepth == 16 ? 8 : 4;
      final s = x * step;
      outRgba[outOffset] = row[s];
      outRgba[outOffset + 1] = row[s + (bitDepth == 16 ? 2 : 1)];
      outRgba[outOffset + 2] = row[s + (bitDepth == 16 ? 4 : 2)];
      outRgba[outOffset + 3] = row[s + (bitDepth == 16 ? 6 : 3)];
      return;
    }
    if (colorType == 4) {
      final step = bitDepth == 16 ? 4 : 2;
      final s = x * step;
      final g = row[s];
      final a = row[s + (bitDepth == 16 ? 2 : 1)];
      outRgba[outOffset] = g;
      outRgba[outOffset + 1] = g;
      outRgba[outOffset + 2] = g;
      outRgba[outOffset + 3] = a;
      return;
    }
    if (colorType == 2) {
      final step = bitDepth == 16 ? 6 : 3;
      final s = x * step;
      final r = row[s];
      final g = row[s + (bitDepth == 16 ? 2 : 1)];
      final b = row[s + (bitDepth == 16 ? 4 : 2)];
      int a = 255;
      if (trns != null && trns.length >= 6) {
        final tr = bitDepth == 16 ? trns[0] : trns[1];
        final tg = bitDepth == 16 ? trns[2] : trns[3];
        final tb = bitDepth == 16 ? trns[4] : trns[5];
        if (r == tr && g == tg && b == tb) a = 0;
      }
      outRgba[outOffset] = r;
      outRgba[outOffset + 1] = g;
      outRgba[outOffset + 2] = b;
      outRgba[outOffset + 3] = a;
      return;
    }
    if (colorType == 3 && palette != null) {
      int idx;
      if (bitDepth == 8) {
        idx = row[x];
      } else {
        final ppb = 8 ~/ bitDepth;
        final b = row[x ~/ ppb];
        final shift = 8 - bitDepth * ((x % ppb) + 1);
        idx = (b >>> shift) & ((1 << bitDepth) - 1);
      }
      final p = idx * 3;
      if (p + 2 < palette.length) {
        outRgba[outOffset] = palette[p];
        outRgba[outOffset + 1] = palette[p + 1];
        outRgba[outOffset + 2] = palette[p + 2];
      }
      outRgba[outOffset + 3] =
          (trns != null && idx < trns.length) ? trns[idx] : 255;
      return;
    }
    if (colorType == 0) {
      int gray;
      if (bitDepth == 16) {
        gray = row[x * 2];
      } else if (bitDepth == 8) {
        gray = row[x];
      } else {
        final ppb = 8 ~/ bitDepth;
        final b = row[x ~/ ppb];
        final shift = 8 - bitDepth * ((x % ppb) + 1);
        final raw = (b >>> shift) & ((1 << bitDepth) - 1);
        gray = (raw * 255) ~/ ((1 << bitDepth) - 1);
      }
      int a = 255;
      if (trns != null && trns.length >= 2) {
        final tVal = bitDepth == 16 ? trns[0] : trns[1];
        if (gray == tVal) a = 0;
      }
      outRgba[outOffset] = gray;
      outRgba[outOffset + 1] = gray;
      outRgba[outOffset + 2] = gray;
      outRgba[outOffset + 3] = a;
    }
  }

  static ({Uint8List rgba, int width, int height})? _decodePngToRgba(
    Uint8List bytes,
  ) {
    if (!hasPngSignature(bytes)) return null;
    int offset = 8;
    int width = 0;
    int height = 0;
    int bitDepth = 0;
    int colorType = 0;
    int interlace = 0;
    bool seenIhdr = false;
    Uint8List? palette;
    Uint8List? trns;
    final idat = BytesBuilder(copy: false);

    while (offset + 12 <= bytes.length) {
      final length = _readU32(bytes, offset);
      final type = String.fromCharCodes(bytes.sublist(offset + 4, offset + 8));
      final dataStart = offset + 8;
      final dataEnd = dataStart + length;
      if (dataEnd + 4 > bytes.length) return null;

      if (type == 'IHDR') {
        if (seenIhdr || length != 13) return null;
        width = _readU32(bytes, dataStart);
        height = _readU32(bytes, dataStart + 4);
        bitDepth = bytes[dataStart + 8];
        colorType = bytes[dataStart + 9];
        final compression = bytes[dataStart + 10];
        final filter = bytes[dataStart + 11];
        interlace = bytes[dataStart + 12];
        if (width <= 0 ||
            height <= 0 ||
            width > 4096 ||
            height > 2048 ||
            (bitDepth != 1 &&
                bitDepth != 2 &&
                bitDepth != 4 &&
                bitDepth != 8 &&
                bitDepth != 16) ||
            compression != 0 ||
            filter != 0 ||
            (interlace != 0 && interlace != 1)) {
          return null;
        }
        seenIhdr = true;
      } else if (type == 'PLTE') {
        if (length == 0 || length % 3 != 0) return null;
        palette = Uint8List.sublistView(bytes, dataStart, dataEnd);
      } else if (type == 'tRNS') {
        trns = Uint8List.sublistView(bytes, dataStart, dataEnd);
      } else if (type == 'IDAT') {
        if (!seenIhdr) return null;
        idat.add(Uint8List.sublistView(bytes, dataStart, dataEnd));
      } else if (type == 'IEND') {
        break;
      }
      offset = dataEnd + 4;
    }

    if (!seenIhdr || idat.isEmpty) return null;
    // Must support alpha channel or transparency chunk.
    if ((colorType == 0 || colorType == 2) && trns == null) return null;
    if (colorType == 3 && (palette == null || trns == null || trns.isEmpty)) {
      return null;
    }

    final channels = switch (colorType) {
      0 => 1,
      2 => 3,
      3 => 1,
      4 => 2,
      6 => 4,
      _ => 0,
    };
    if (channels == 0) return null;
    final bitsPerPixel = channels * bitDepth;
    final bpp = math.max(1, (bitsPerPixel + 7) ~/ 8);

    Uint8List decompressed;
    try {
      decompressed = Uint8List.fromList(zlib.decode(idat.takeBytes()));
    } catch (_) {
      return null;
    }

    final rgba = Uint8List(width * height * 4);
    if (interlace == 0) {
      final rowBytes = (width * bitsPerPixel + 7) ~/ 8;
      if (decompressed.length < height * (1 + rowBytes)) return null;
      Uint8List? prev;
      int pos = 0;
      for (int y = 0; y < height; y++) {
        final ftype = decompressed[pos++];
        final row = _unfilterRow(ftype, decompressed, pos, rowBytes, prev, bpp);
        if (row == null) return null;
        pos += rowBytes;
        prev = row;
        for (int x = 0; x < width; x++) {
          _writeRgbaPixel(
            outRgba: rgba,
            outOffset: (y * width + x) * 4,
            row: row,
            x: x,
            bitDepth: bitDepth,
            colorType: colorType,
            palette: palette,
            trns: trns,
          );
        }
      }
    } else {
      const xStart = [0, 4, 0, 2, 0, 1, 0];
      const yStart = [0, 0, 4, 0, 2, 0, 1];
      const xStep = [8, 8, 4, 4, 2, 2, 1];
      const yStep = [8, 8, 8, 4, 4, 2, 2];
      int pos = 0;
      for (int p = 0; p < 7; p++) {
        final pw = (width - xStart[p] + xStep[p] - 1) ~/ xStep[p];
        final ph = (height - yStart[p] + yStep[p] - 1) ~/ yStep[p];
        if (pw <= 0 || ph <= 0) continue;
        final rowBytes = (pw * bitsPerPixel + 7) ~/ 8;
        if (pos + ph * (1 + rowBytes) > decompressed.length) return null;
        Uint8List? prev;
        for (int py = 0; py < ph; py++) {
          final ftype = decompressed[pos++];
          final row =
              _unfilterRow(ftype, decompressed, pos, rowBytes, prev, bpp);
          if (row == null) return null;
          pos += rowBytes;
          prev = row;
          final y = yStart[p] + py * yStep[p];
          for (int px = 0; px < pw; px++) {
            final x = xStart[p] + px * xStep[p];
            _writeRgbaPixel(
              outRgba: rgba,
              outOffset: (y * width + x) * 4,
              row: row,
              x: x,
              bitDepth: bitDepth,
              colorType: colorType,
              palette: palette,
              trns: trns,
            );
          }
        }
      }
    }
    return (rgba: rgba, width: width, height: height);
  }

  /// Encodes raw RGBA pixels into a valid PNG byte buffer.
  static Uint8List encodeRgbaToPng(Uint8List rgba, int width, int height) {
    final out = BytesBuilder(copy: false);
    out.add(_pngSig);

    void writeChunk(String type, List<int> data) {
      final typeBytes = type.codeUnits;
      _writeU32(out, data.length);
      out.add(typeBytes);
      out.add(data);
      final crcInput = Uint8List(4 + data.length);
      crcInput.setRange(0, 4, typeBytes);
      crcInput.setRange(4, 4 + data.length, data);
      _writeU32(out, _crc32(crcInput));
    }

    final ihdr = BytesBuilder(copy: false);
    _writeU32(ihdr, width);
    _writeU32(ihdr, height);
    ihdr.addByte(8);
    ihdr.addByte(6);
    ihdr.addByte(0);
    ihdr.addByte(0);
    ihdr.addByte(0);
    writeChunk('IHDR', ihdr.takeBytes());

    final rawScanlines = Uint8List(height * (1 + width * 4));
    final rowStride = width * 4;
    for (int y = 0; y < height; y++) {
      final dst = y * (1 + rowStride);
      rawScanlines[dst] = 0;
      rawScanlines.setRange(
        dst + 1,
        dst + 1 + rowStride,
        rgba,
        y * rowStride,
      );
    }
    writeChunk('IDAT', zlib.encode(rawScanlines));
    writeChunk('IEND', const <int>[]);
    return out.takeBytes();
  }
}
