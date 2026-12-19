import 'dart:convert';
import 'dart:typed_data';
import 'package:html/dom.dart' as dom;
import 'package:html/parser.dart' as html_parser;
import 'cms_parser.dart';
import 'csp_bridge.dart';
import 'models.dart';

/// Declarative data-only rule engine for TVBox `csp_XBPQ`, `csp_XYQ`, and
/// `csp_XPath*` subscription sources. Evaluates HTML/JSON extraction templates
/// from `site.ext` without executing any third-party code or bypassing challenges.
class CspRuleEngines {
  static const String _desktopUa =
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
      '(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
  static const String _mobileUa =
      'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 '
      '(KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1';

  static final Map<String, Map<String, dynamic>> _ruleCache = {};

  static bool isXbpqSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    return api == 'csp_xbpq' || api == 'csp_xbpqguard';
  }

  static bool isXyqSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    return api == 'csp_xyq' ||
        api == 'csp_xyqguard' ||
        api == 'csp_xyqhiker' ||
        api == 'csp_xyqhikerguard';
  }

  static bool isAppYsV2Site(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    return api == 'csp_appysv2' ||
        api == 'csp_appysv2guard' ||
        api == 'csp_appv2' ||
        api == 'csp_appv2guard' ||
        api == 'csp_appys' ||
        api == 'csp_appysguard';
  }

  static bool isXpathSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    return api == 'csp_xpath' ||
        api == 'csp_xpathguard' ||
        api == 'csp_xpathfilter' ||
        api == 'csp_xpathfilterguard' ||
        api == 'csp_xpathmac' ||
        api == 'csp_xpathmacfilter';
  }

  static bool isAppGetSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    if (api != 'csp_getapp' &&
        api != 'csp_appget' &&
        api != 'csp_getappguard' &&
        api != 'csp_appgetguard') {
      return false;
    }
    return site.ext.trim().isNotEmpty;
  }

  static bool isAppRjSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    return (api == 'csp_apprj' || api == 'csp_apprjguard') &&
        site.ext.trim().isNotEmpty;
  }

  static bool isJianpianSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    if (api != 'csp_jianpian' && api != 'csp_jianpianguard') return false;
    final ext = site.ext.trim();
    return ext.startsWith('http://') ||
        ext.startsWith('https://') ||
        ext.startsWith('{');
  }

  static bool isSp360Site(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    if (api != 'csp_sp360' && api != 'csp_sp360guard') return false;
    final ext = site.ext.trim();
    return ext.startsWith('http://') ||
        ext.startsWith('https://') ||
        ext.startsWith('{');
  }

  static bool isShareListSite(CmsSite site) {
    final api = site.api.trim().toLowerCase();
    if (api != 'csp_alishare' &&
        api != 'csp_quarkshare' &&
        api != 'csp_ucshare' &&
        api != 'csp_baidushare') {
      return false;
    }
    return _extractShareListUrl(site.ext) != null;
  }

  static bool supports(CmsSite site) {
    if (site.ext.trim().isEmpty) return false;
    return isXbpqSite(site) ||
        isXyqSite(site) ||
        isXpathSite(site) ||
        isAppYsV2Site(site) ||
        isAppGetSite(site) ||
        isAppRjSite(site) ||
        isJianpianSite(site) ||
        isSp360Site(site) ||
        isShareListSite(site);
  }

  static String _cacheKey(CmsSite site) => jsonEncode([
        site.subscriptionId,
        site.sourceKey,
        site.isEffectivelyPrivate,
        site.api.toLowerCase(),
        site.ext,
      ]);

  /// Strips `//` and `/* ... */` comments and trailing commas outside string
  /// literals, which are commonplace in community `XBPQ` and `XYQ` JSON rules.
  static Map<String, dynamic> parseLenientJsonObject(String raw) {
    final text = raw.replaceFirst('\uFEFF', '').trim();
    if (text.isEmpty) throw const FormatException('规则内容为空');
    try {
      final direct = jsonDecode(text);
      if (direct is Map) {
        return direct.map((k, v) => MapEntry(k.toString(), v));
      }
    } catch (_) {}

    final sb = StringBuffer();
    var inStr = false;
    var escaped = false;
    for (var i = 0; i < text.length; i++) {
      final ch = text[i];
      if (inStr) {
        sb.write(ch);
        if (escaped) {
          escaped = false;
        } else if (ch == r'\') {
          escaped = true;
        } else if (ch == '"') {
          inStr = false;
        }
        continue;
      }
      if (ch == '"') {
        inStr = true;
        sb.write(ch);
        continue;
      }
      if (ch == '/' && i + 1 < text.length) {
        final next = text[i + 1];
        if (next == '/') {
          i += 2;
          while (i < text.length && text[i] != '\n') {
            i++;
          }
          sb.write('\n');
          continue;
        }
        if (next == '*') {
          i += 2;
          while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) {
            i++;
          }
          i++;
          continue;
        }
      }
      sb.write(ch);
    }
    final cleaned = sb
        .toString()
        .replaceAllMapped(RegExp(r',\s*([}\]])'), (m) => m.group(1)!);
    final decoded = jsonDecode(cleaned);
    if (decoded is! Map) throw const FormatException('规则格式不是 JSON 对象');
    return decoded.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> _loadRule(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final key = _cacheKey(site);
    final cached = _ruleCache[key];
    if (cached != null) return cached;

    var ext = site.ext.trim();
    if (ext.isEmpty) throw const FormatException('缺少规则扩展配置');

    Map<String, dynamic>? rule;
    if (ext.startsWith('{')) {
      final parsed = parseLenientJsonObject(ext);
      final remoteUrl =
          (parsed['url'] ?? parsed['rule'] ?? parsed['json'] ?? '').toString().trim();
      if ((remoteUrl.startsWith('http://') || remoteUrl.startsWith('https://')) &&
          parsed.length <= 3 &&
          !parsed.containsKey('分类url') &&
          !parsed.containsKey('分类链接') &&
          !parsed.containsKey('cateUrl')) {
        final remoteRaw = await fetchText(remoteUrl, headers: site.headers);
        rule = {
          ...parseLenientJsonObject(remoteRaw),
          ...parsed,
        };
      } else {
        rule = parsed;
      }
    } else if (ext.startsWith('http://') || ext.startsWith('https://')) {
      final remoteRaw = await fetchText(ext, headers: site.headers);
      rule = parseLenientJsonObject(remoteRaw);
    } else {
      try {
        var b64 = ext.replaceAll('-', '+').replaceAll('_', '/');
        while (b64.length % 4 != 0) {
          b64 += '=';
        }
        final decoded = utf8.decode(base64Decode(b64), allowMalformed: true).trim();
        if (decoded.startsWith('{')) {
          rule = parseLenientJsonObject(decoded);
        } else if (decoded.startsWith('http://') || decoded.startsWith('https://')) {
          final remoteRaw = await fetchText(decoded, headers: site.headers);
          rule = parseLenientJsonObject(remoteRaw);
        }
      } catch (_) {}
    }

    if (rule == null) throw const FormatException('无法解析规则扩展配置');
    if (_ruleCache.length >= 64) {
      _ruleCache.remove(_ruleCache.keys.first);
    }
    _ruleCache[key] = rule;
    return rule;
  }

  static void _checkChallenge(String html) {
    if (html.isEmpty) return;
    if (RegExp(
          r'(?:SafeLineChallenge|__cdn_pow|sl-challenge-jwt|Checking your browser|challenges\.cloudflare\.com|<title>\s*Just a moment\.\.\.\s*</title>|cf-turnstile|系统安全验证|正在验证您的浏览器|人机验证|verify you are human|请完成滑块验证)',
          caseSensitive: false,
        ).hasMatch(html) ||
        RegExp(r'<input[^>]+(?:name|id)=["\x27]?(?:verify|validate|captcha)',
                caseSensitive: false)
            .hasMatch(html)) {
      throw const FormatException('该站点启用了人机验证，请稍后重试或切换其他片源');
    }
  }

  static Map<String, String> _headersForRule(
    CmsSite site,
    Map<String, dynamic> rule, {
    String? refererOrigin,
  }) {
    final out = <String, String>{
      'User-Agent': _desktopUa,
      ...site.headers,
    };
    final rawUa = (rule['请求头'] ??
            rule['请求头参数'] ??
            rule['ua'] ??
            rule['User-Agent'] ??
            '')
        .toString()
        .trim();
    if (rawUa == '手机' || rawUa.toLowerCase() == 'mobile' || rawUa == 'MOBILE_UA') {
      out['User-Agent'] = _mobileUa;
    } else if (rawUa == '电脑' || rawUa.toLowerCase() == 'pc' || rawUa == 'PC_UA') {
      out['User-Agent'] = _desktopUa;
    } else if (rawUa.contains('#')) {
      for (final part in rawUa.split('#')) {
        final sep = part.indexOf(r'$');
        if (sep > 0) {
          out[part.substring(0, sep).trim()] = part.substring(sep + 1).trim();
        }
      }
    } else if (rawUa.startsWith('Mozilla/') || rawUa.startsWith('okhttp/')) {
      out['User-Agent'] = rawUa;
    }
    if (refererOrigin != null &&
        refererOrigin.startsWith('http') &&
        !out.keys.any((k) => k.toLowerCase() == 'referer')) {
      out['Referer'] = refererOrigin.endsWith('/') ? refererOrigin : '$refererOrigin/';
    }
    return out;
  }

  static String _originOf(Map<String, dynamic> rule) {
    for (final k in const [
      '主页url',
      '首页推荐链接',
      'homeUrl',
      '分类url',
      '分类链接',
      'cateUrl',
      '搜索url',
      '搜索链接',
      'searchUrl',
    ]) {
      final raw = (rule[k] ?? '').toString().trim();
      final m = RegExp(r'^(https?://[^/?#\s\[]+)', caseSensitive: false).firstMatch(raw);
      if (m != null) return m.group(1)!;
    }
    return '';
  }

  static String _resolveHref(String baseOrigin, String raw, {String prefix = '', String suffix = ''}) {
    var v = raw.trim();
    if (v.isEmpty) return '';
    if (prefix.isNotEmpty && !v.startsWith('http://') && !v.startsWith('https://')) {
      v = '$prefix$v';
    }
    if (suffix.isNotEmpty && !v.endsWith(suffix)) {
      v = '$v$suffix';
    }
    if (v.startsWith('//')) return 'https:$v';
    if (v.startsWith('http://') || v.startsWith('https://')) return v;
    if (baseOrigin.isEmpty) return v;
    try {
      return Uri.parse(baseOrigin.endsWith('/') ? baseOrigin : '$baseOrigin/')
          .resolve(v)
          .toString();
    } catch (_) {
      return v;
    }
  }

  static String _safePic(String baseOrigin, String raw) {
    final resolved = _resolveHref(baseOrigin, raw);
    if (resolved.isEmpty || CmsParser.isBrokenPosterUrl(resolved)) return '';
    if (resolved.contains('sogoucdn.com') || resolved.contains('imagehub.cc')) {
      return '';
    }
    return resolved.startsWith('http://') || resolved.startsWith('https://')
        ? resolved
        : '';
  }

  static String _stripHtml(String input) {
    return input
        .replaceAll(RegExp(r'<[^>]*>'), ' ')
        .replaceAll('&nbsp;', ' ')
        .replaceAll('&amp;', '&')
        .replaceAll('&quot;', '"')
        .replaceAll('&lt;', '<')
        .replaceAll('&gt;', '>')
        .replaceAll('&#39;', "'")
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
  }

  static String _expandUrlTemplate(
    String template, {
    String cateId = '',
    int page = 1,
    String wd = '',
    String area = '',
    String year = '',
    String clazz = '',
    String by = '',
  }) {
    var raw = template.trim();
    String? firstPageAlt;
    final fpMatch = RegExp(r'\[firstPage=([^\]]+)\]').firstMatch(raw);
    if (fpMatch != null) {
      firstPageAlt = fpMatch.group(1)!;
      raw = raw.replaceRange(fpMatch.start, fpMatch.end, '');
    }
    if (page == 1 && firstPageAlt != null && firstPageAlt.trim().isNotEmpty) {
      raw = firstPageAlt.trim();
    }
    // Handle `;;...` XBPQ suffix flags
    final semiIdx = raw.indexOf(';;');
    if (semiIdx >= 0) raw = raw.substring(0, semiIdx);

    // Handle `[||fallback]` or `{catePg}` page-1 brackets like `[-{catePg}]`
    raw = raw.replaceAllMapped(RegExp(r'\[([^\[\]]*\{catePg\}[^\[\]]*)\]'), (m) {
      if (page <= 1) return '';
      return m.group(1)!.replaceAll('{catePg}', '$page');
    });

    return raw
        .replaceAll('{cateId}', Uri.encodeComponent(cateId))
        .replaceAll('{catePg}', '$page')
        .replaceAll('{pg}', '$page')
        .replaceAll('{wd}', Uri.encodeQueryComponent(wd))
        .replaceAll('{area}', Uri.encodeComponent(area))
        .replaceAll('{year}', Uri.encodeComponent(year))
        .replaceAll('{class}', Uri.encodeComponent(clazz))
        .replaceAll('{by}', Uri.encodeComponent(by));
  }

  // ---------------------------------------------------------------------------
  // Entry points called from CspBridge
  // ---------------------------------------------------------------------------

  static Future<(List<CmsCategory>, CmsListing)> fetchHome(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    if (isAppYsV2Site(site)) return _appYsV2Home(site, fetchText);
    if (isAppGetSite(site)) return _appGetHome(site, fetchText);
    if (isAppRjSite(site)) return _appRjHome(site, fetchText);
    if (isJianpianSite(site)) return _jianpianHome(site, fetchText);
    if (isSp360Site(site)) return _sp360Home(site, fetchText);
    if (isShareListSite(site)) return _shareListHome(site, fetchText);
    final rule = await _loadRule(site, fetchText);
    if (isXbpqSite(site)) return _xbpqHome(site, rule, fetchText);
    if (isXyqSite(site)) return _xyqHome(site, rule, fetchText);
    if (isXpathSite(site)) return _xpathHome(site, rule, fetchText);
    throw const FormatException('不支持的规则类型');
  }

  static Future<CmsListing> fetchCategory(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    if (isAppYsV2Site(site)) {
      return _appYsV2Category(site, categoryId, page, fetchText, filter: filter);
    }
    if (isAppGetSite(site)) {
      return _appGetCategory(site, categoryId, page, fetchText, filter: filter);
    }
    if (isAppRjSite(site)) {
      return _appRjCategory(site, categoryId, page, fetchText, filter: filter);
    }
    if (isJianpianSite(site)) {
      return _jianpianCategory(site, categoryId, page, fetchText, filter: filter);
    }
    if (isSp360Site(site)) {
      return _sp360Category(site, categoryId, page, fetchText, filter: filter);
    }
    if (isShareListSite(site)) {
      return _shareListCategory(site, categoryId, page, fetchText);
    }
    final rule = await _loadRule(site, fetchText);
    if (isXbpqSite(site)) {
      return _xbpqCategory(site, rule, categoryId, page, fetchText, filter: filter);
    }
    if (isXyqSite(site)) {
      return _xyqCategory(site, rule, categoryId, page, fetchText, filter: filter);
    }
    if (isXpathSite(site)) {
      return _xpathCategory(site, rule, categoryId, page, fetchText);
    }
    return const CmsListing();
  }

  static Future<CmsListing> fetchSearch(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final kw = keyword.trim();
    if (kw.isEmpty) return const CmsListing();
    if (isAppYsV2Site(site)) return _appYsV2Search(site, kw, page, fetchText);
    if (isAppGetSite(site)) return _appGetSearch(site, kw, page, fetchText);
    if (isAppRjSite(site)) return _appRjSearch(site, kw, page, fetchText);
    if (isJianpianSite(site)) return _jianpianSearch(site, kw, page, fetchText);
    if (isSp360Site(site)) return _sp360Search(site, kw, page, fetchText);
    if (isShareListSite(site)) return _shareListSearch(site, kw, page, fetchText);
    final rule = await _loadRule(site, fetchText);
    if (isXbpqSite(site)) return _xbpqSearch(site, rule, kw, page, fetchText);
    if (isXyqSite(site)) return _xyqSearch(site, rule, kw, page, fetchText);
    if (isXpathSite(site)) return _xpathSearch(site, rule, kw, page, fetchText);
    return const CmsListing();
  }

  static Future<CmsVideo> fetchDetail(
    CmsSite site,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    if (isAppYsV2Site(site)) return _appYsV2Detail(site, fallback, fetchText);
    if (isAppGetSite(site)) return _appGetDetail(site, fallback, fetchText);
    if (isAppRjSite(site)) return _appRjDetail(site, fallback, fetchText);
    if (isJianpianSite(site)) return _jianpianDetail(site, fallback, fetchText);
    if (isSp360Site(site)) return _sp360Detail(site, fallback, fetchText);
    if (isShareListSite(site)) return _shareListDetail(site, fallback);
    final rule = await _loadRule(site, fetchText);
    if (isXbpqSite(site)) return _xbpqDetail(site, rule, fallback, fetchText);
    if (isXyqSite(site)) return _xyqDetail(site, rule, fallback, fetchText);
    if (isXpathSite(site)) return _xpathDetail(site, rule, fallback, fetchText);
    return fallback;
  }

  static Future<CmsEpisode> resolveEpisodeForPlayback(
    CmsSite site,
    CmsEpisode episode,
    CspHttpTextFetcher fetchText,
  ) async {
    final rawUrl = episode.url.trim();
    if (RegExp(r'^https?://[^?#]+\.(?:m3u8?|mp4|flv|mkv|webm|ts)(?:[?#]|$)',
            caseSensitive: false)
        .hasMatch(rawUrl)) {
      return episode;
    }
    if (!rawUrl.startsWith('http://') && !rawUrl.startsWith('https://')) {
      return episode;
    }
    if (isAppYsV2Site(site) ||
        isAppGetSite(site) ||
        isAppRjSite(site) ||
        isJianpianSite(site) ||
        isSp360Site(site) ||
        isShareListSite(site)) {
      return episode;
    }
    try {
      final rule = await _loadRule(site, fetchText);
      final origin = _originOf(rule);
      final headers = _headersForRule(site, rule, refererOrigin: origin);
      final html = await fetchText(rawUrl, headers: headers);
      _checkChallenge(html);
      final mediaUrl = _extractPlayerMediaUrl(html, origin);
      if (mediaUrl.isNotEmpty) {
        return CmsEpisode(
          name: episode.name,
          url: mediaUrl,
          headers: {
            ...headers,
            ...episode.headers,
          },
        );
      }
    } catch (_) {}
    return episode;
  }

  static String _extractPlayerMediaUrl(String html, String origin) {
    final m = RegExp(
      r'var\s+player_(?:aaaa|data)\s*=\s*(\{[\s\S]*?\})\s*<',
      caseSensitive: false,
    ).firstMatch(html);
    if (m != null) {
      try {
        final obj = jsonDecode(m.group(1)!);
        if (obj is Map && obj['url'] != null) {
          var u = obj['url'].toString().trim();
          final enc = int.tryParse('${obj['encrypt'] ?? 0}') ?? 0;
          if (enc == 1) {
            u = Uri.decodeFull(u);
          } else if (enc == 2) {
            u = Uri.decodeFull(
              utf8.decode(base64Decode(u), allowMalformed: true),
            );
          }
          if (u.startsWith('http://') || u.startsWith('https://') || u.startsWith('//')) {
            return _resolveHref(origin, u);
          }
        }
      } catch (_) {}
    }
    final direct = RegExp(
      r'''["'](https?:\\/\\/|https?://)([^"'\s<>]+\.(?:m3u8|mp4)[^"'\s<>]*)["']''',
      caseSensitive: false,
    ).firstMatch(html);
    if (direct != null) {
      return '${direct.group(1)}${direct.group(2)}'.replaceAll(r'\/', '/');
    }
    return '';
  }

  // ===========================================================================
  // 1. XBPQ Engine (`before&&after` substring rules)
  // ===========================================================================

  static String _xbpqBetween(String source, String rule, {bool stripTags = false}) {
    if (source.isEmpty || rule.isEmpty) return '';
    // Support `||` fallback rules in XBPQ
    for (final alt in rule.split('||')) {
      final r = alt.trim();
      if (r.isEmpty) continue;
      final val = _xbpqSingleBetween(source, r);
      if (val.isNotEmpty) {
        return stripTags ? _stripHtml(val) : val.trim();
      }
    }
    return '';
  }

  static String _xbpqSingleBetween(String source, String rule) {
    // Strip `[替换:old>>new]` or `[不包含:...]` modifiers at end
    var core = rule;
    final replacements = <(String, String)>[];
    core = core.replaceAllMapped(RegExp(r'\[替换:([^\]]+)\]'), (m) {
      for (final seg in m.group(1)!.split('#')) {
        final idx = seg.indexOf('>>');
        if (idx >= 0) {
          replacements.add((seg.substring(0, idx), seg.substring(idx + 2)));
        }
      }
      return '';
    });
    core = core.replaceAll(RegExp(r'\[[^\]]*\]'), '');
    final parts = core.split('&&');
    String extracted = '';
    if (parts.length == 1) {
      extracted = source;
    } else if (parts.length == 2) {
      final left = parts[0];
      final right = parts[1];
      if (left.isEmpty) {
        final end = right.isEmpty ? source.length : source.indexOf(right);
        extracted = end < 0 ? '' : source.substring(0, end);
      } else {
        var searchFrom = 0;
        while (searchFrom < source.length) {
          final start = source.indexOf(left, searchFrom);
          if (start < 0) break;
          final afterLeft = start + left.length;
          final end = right.isEmpty
              ? source.length
              : source.indexOf(right, afterLeft);
          if (end < 0) break;
          final candidate = source.substring(afterLeft, end);
          if (candidate.trim().isNotEmpty) {
            extracted = candidate;
            break;
          }
          searchFrom = afterLeft;
        }
      }
    } else {
      var cur = source;
      for (var i = 0; i < parts.length - 1; i++) {
        final left = parts[i];
        final right = parts[i + 1];
        final start = left.isEmpty ? 0 : cur.indexOf(left);
        if (start < 0) {
          extracted = '';
          break;
        }
        final afterLeft = start + left.length;
        if (i == parts.length - 2) {
          final end = right.isEmpty ? cur.length : cur.indexOf(right, afterLeft);
          if (end < 0) {
            extracted = '';
            break;
          }
          extracted = cur.substring(afterLeft, end);
        } else {
          cur = cur.substring(afterLeft);
        }
      }
    }
    for (final rep in replacements) {
      extracted = extracted.replaceAll(rep.$1, rep.$2);
    }
    return extracted;
  }

  static List<String> _xbpqSplitArray(String source, String arrayRule) {
    if (source.isEmpty) return const [];
    if (arrayRule.isEmpty) {
      return _xbpqSplitByPair(source, '<li', '</li>');
    }
    for (final alt in arrayRule.split('||')) {
      final clean = alt.replaceAll(RegExp(r'\[[^\]]*\]'), '').trim();
      if (clean.isEmpty) continue;
      final parts = clean.split('&&');
      final left = parts[0];
      final right = parts.length > 1 ? parts[1] : '';
      final items = _xbpqSplitByPair(source, left, right);
      if (items.isNotEmpty) return items;
    }
    return const [];
  }

  static List<String> _xbpqSplitByPair(String source, String left, String right) {
    if (left.isEmpty) return [source];
    final out = <String>[];
    var pos = 0;
    while (pos < source.length) {
      final s = source.indexOf(left, pos);
      if (s < 0) break;
      final contentStart = s + left.length;
      if (right.isEmpty) {
        final nextS = source.indexOf(left, contentStart);
        out.add(source.substring(s, nextS < 0 ? source.length : nextS));
        pos = nextS < 0 ? source.length : nextS;
      } else {
        final e = source.indexOf(right, contentStart);
        if (e < 0) break;
        out.add(source.substring(s, e + right.length));
        pos = e + right.length;
      }
      if (out.length >= 200) break;
    }
    return out;
  }

  static List<CmsCategory> _xbpqParseCategories(Map<String, dynamic> rule, String homeHtml) {
    final cats = <CmsCategory>[];
    final manual = (rule['分类'] ?? '').toString().trim();
    if (manual.isNotEmpty) {
      if (manual.contains(r'$')) {
        for (final seg in manual.split('#')) {
          final p = seg.trim().split(r'$');
          if (p.length >= 2 && p[0].trim().isNotEmpty && p[1].trim().isNotEmpty) {
            cats.add(CmsCategory(id: p[1].trim(), name: p[0].trim()));
          }
        }
      } else if (manual.contains('&') && (rule['分类值'] ?? '').toString().trim().isNotEmpty) {
        final names = manual.split('&');
        final vals = rule['分类值'].toString().trim().split('&');
        for (var i = 0; i < names.length && i < vals.length; i++) {
          if (names[i].trim().isNotEmpty && vals[i].trim().isNotEmpty) {
            cats.add(CmsCategory(id: vals[i].trim(), name: names[i].trim()));
          }
        }
      }
    }
    if (cats.isEmpty && homeHtml.isNotEmpty) {
      final arrRule = (rule['分类数组'] ?? '').toString().trim();
      if (arrRule.isNotEmpty) {
        final blocks = _xbpqSplitArray(homeHtml, arrRule);
        final titleR = (rule['分类标题'] ?? '>&&</a').toString();
        final idR = (rule['分类ID'] ?? 'href="&&"').toString();
        for (final b in blocks) {
          final name = _xbpqBetween(b, titleR, stripTags: true);
          final id = _xbpqBetween(b, idR);
          if (name.isNotEmpty && id.isNotEmpty) {
            cats.add(CmsCategory(id: id, name: name));
          }
        }
      }
    }
    if (cats.isEmpty) {
      return const [
        CmsCategory(id: '1', name: '电影'),
        CmsCategory(id: '2', name: '电视剧'),
        CmsCategory(id: '3', name: '综艺'),
        CmsCategory(id: '4', name: '动漫'),
      ];
    }
    return cats;
  }

  static List<CmsVideo> _xbpqParseVideos(
    String html,
    Map<String, dynamic> rule,
    String origin, {
    bool isSearch = false,
  }) {
    var scope = html;
    final secondR = (isSearch ? (rule['搜索二次截取'] ?? '') : (rule['二次截取'] ?? ''))
        .toString()
        .trim();
    if (secondR.isNotEmpty) {
      final sub = _xbpqBetween(scope, secondR);
      if (sub.isNotEmpty) scope = sub;
    }
    final arrR = (isSearch
            ? (rule['搜索数组'] ?? rule['数组'] ?? '<a&&</a>')
            : (rule['数组'] ?? 'class="module-item"&&</div>||<li&&</li>'))
        .toString();
    final titleR = (isSearch
            ? (rule['搜索标题'] ?? rule['标题'] ?? 'title="&&"||alt="&&"')
            : (rule['标题'] ?? 'title="&&"||alt="&&"'))
        .toString();
    final picR = (isSearch
            ? (rule['搜索图片'] ?? rule['图片'] ?? 'data-original="&&"||data-src="&&"||src="&&"')
            : (rule['图片'] ?? 'data-original="&&"||data-src="&&"||src="&&"'))
        .toString();
    final remR = (isSearch
            ? (rule['搜索副标题'] ?? rule['副标题'] ?? '')
            : (rule['副标题'] ?? 'module-item-note">&&<||pic-text">&&<'))
        .toString();
    final linkR = (isSearch
            ? (rule['搜索链接'] ?? rule['链接'] ?? 'href="&&"')
            : (rule['链接'] ?? 'href="&&"'))
        .toString();
    final linkPre = (isSearch
            ? (rule['搜索链接前缀'] ?? rule['链接前缀'] ?? '')
            : (rule['链接前缀'] ?? ''))
        .toString();
    final linkSuf = (isSearch
            ? (rule['搜索链接后缀'] ?? rule['链接后缀'] ?? '')
            : (rule['链接后缀'] ?? ''))
        .toString();

    final blocks = _xbpqSplitArray(scope, arrR);
    final out = <CmsVideo>[];
    final seen = <String>{};
    for (final b in blocks) {
      final title = _xbpqBetween(b, titleR, stripTags: true);
      final rawLink = _xbpqBetween(b, linkR);
      if (title.isEmpty || rawLink.isEmpty) continue;
      final id = _resolveHref(origin, rawLink, prefix: linkPre, suffix: linkSuf);
      if (!seen.add(id)) continue;
      final pic = _safePic(origin, _xbpqBetween(b, picR));
      final rem = remR.isEmpty ? '' : _xbpqBetween(b, remR, stripTags: true);
      out.add(CmsVideo(id: id, title: title, poster: pic, remarks: rem));
    }
    return out;
  }

  static Future<(List<CmsCategory>, CmsListing)> _xbpqHome(
    CmsSite site,
    Map<String, dynamic> rule,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final homeUrl = _resolveHref(origin, (rule['主页url'] ?? origin).toString());
    String homeHtml = '';
    if (homeUrl.startsWith('http')) {
      try {
        homeHtml = await fetchText(homeUrl, headers: headers);
        _checkChallenge(homeHtml);
      } catch (e) {
        if (e is FormatException) rethrow;
      }
    }
    final cats = _xbpqParseCategories(rule, homeHtml);
    var videos = homeHtml.isEmpty ? const <CmsVideo>[] : _xbpqParseVideos(homeHtml, rule, origin);
    if (videos.isEmpty && cats.isNotEmpty) {
      final firstCat = await _xbpqCategory(site, rule, cats.first.id, 1, fetchText);
      videos = firstCat.videos;
    }
    return (cats, CmsListing(page: 1, pageCount: videos.isEmpty ? 1 : 2, videos: videos));
  }

  static Future<CmsListing> _xbpqCategory(
    CmsSite site,
    Map<String, dynamic> rule,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final tpl = (rule['分类url'] ?? '').toString().trim();
    if (tpl.isEmpty) return const CmsListing();
    final url = _resolveHref(
      origin,
      _expandUrlTemplate(
        tpl,
        cateId: categoryId,
        page: page < 1 ? 1 : page,
        area: filter != null && filter.area != '全部' ? filter.area : '',
        year: filter != null && filter.year != '全部' ? filter.year : '',
        clazz: filter != null && filter.genreLabel != '全部' ? filter.genreLabel : '',
      ),
    );
    if (!url.startsWith('http')) return const CmsListing();
    final html = await fetchText(url, headers: headers);
    _checkChallenge(html);
    final videos = _xbpqParseVideos(html, rule, origin);
    return CmsListing(
      page: page < 1 ? 1 : page,
      pageCount: videos.isNotEmpty ? page + 1 : page,
      videos: videos,
      sourceFiltered: filter?.hasSubFilter ?? false,
    );
  }

  static Future<CmsListing> _xbpqSearch(
    CmsSite site,
    Map<String, dynamic> rule,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    var tpl = (rule['搜索url'] ?? '').toString().trim();
    if (tpl.isEmpty && origin.isNotEmpty) {
      tpl = '$origin/index.php/vod/search.html?wd={wd}';
    }
    if (tpl.isEmpty) return const CmsListing();
    final url = _resolveHref(
      origin,
      _expandUrlTemplate(tpl, wd: keyword, page: page < 1 ? 1 : page),
    );
    if (!url.startsWith('http')) return const CmsListing();
    final raw = await fetchText(url, headers: headers);
    _checkChallenge(raw);
    if ('${rule['搜索模式'] ?? ''}' == '0' || raw.trimLeft().startsWith('{')) {
      try {
        final doc = jsonDecode(raw);
        final list = (doc is Map ? (doc['list'] ?? doc['data']) : null);
        if (list is List) {
          final pre = (rule['搜索链接前缀'] ?? rule['链接前缀'] ?? '$origin/index.php/vod/detail/id/').toString();
          final suf = (rule['搜索链接后缀'] ?? rule['链接后缀'] ?? '.html').toString();
          final videos = <CmsVideo>[];
          for (final it in list.whereType<Map>()) {
            final id = (it['id'] ?? it['vod_id'] ?? '').toString().trim();
            final name = (it['name'] ?? it['vod_name'] ?? '').toString().trim();
            if (id.isEmpty || name.isEmpty) continue;
            videos.add(CmsVideo(
              id: _resolveHref(origin, id, prefix: pre, suffix: suf),
              title: name,
              poster: _safePic(origin, (it['pic'] ?? it['vod_pic'] ?? '').toString()),
            ));
          }
          if (videos.isNotEmpty) return CmsListing(page: 1, pageCount: 1, videos: videos);
        }
      } catch (_) {}
    }
    final videos = _xbpqParseVideos(raw, rule, origin, isSearch: true);
    return CmsListing(page: page, pageCount: 1, videos: videos);
  }

  static void _validateRuleDetailHtml(String html) {
    final trimmed = html.trim();
    if (trimmed.isEmpty) {
      throw const FormatException('规则详情页内容为空');
    }
    _checkChallenge(trimmed);
    if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
      try {
        final decoded = jsonDecode(trimmed);
        if (decoded is Map || decoded is List) {
          throw const FormatException('规则详情页返回了 JSON 错误而非 HTML 页面');
        }
      } on FormatException catch (e) {
        if (e.message == '规则详情页返回了 JSON 错误而非 HTML 页面') rethrow;
      }
    }
    if (!RegExp(r'<[a-zA-Z!/?][^>]*>').hasMatch(trimmed)) {
      throw const FormatException('规则详情页未返回有效的 HTML 内容');
    }
    if (RegExp(
      r'<title[^>]*>\s*(?:(?:403|404|500|502|503|504)\b|[^<]*(?:bad\s+gateway|service\s+(?:temporarily\s+)?unavailable|internal\s+server\s+error))',
      caseSensitive: false,
    ).hasMatch(trimmed)) {
      throw const FormatException('规则详情页返回了源站错误页');
    }
  }

  static Future<CmsVideo> _xbpqDetail(
    CmsSite site,
    Map<String, dynamic> rule,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final detailUrl = _resolveHref(origin, fallback.id);
    if (!detailUrl.startsWith('http')) return fallback;
    final html = await fetchText(detailUrl, headers: headers);
    _validateRuleDetailHtml(html);

    final tabR = (rule['线路数组'] ?? 'class="module-tab-item&&</div>||data-dropdown-value=&&</div>').toString();
    final tabTitleR = (rule['线路标题'] ?? '<span>&&</span>||>&&<').toString();
    final playArrR = (rule['播放数组'] ?? 'class="module-play-list"&&</div>||class="stui-content__playlist&&</ul>').toString();
    final epItemR = (rule['播放列表'] ?? '<a&&/a>').toString();
    final epTitleR = (rule['播放标题'] ?? '>&&<').toString();
    final epLinkR = (rule['播放链接'] ?? 'href="&&"').toString();
    final epPre = (rule['播放链接前缀'] ?? '').toString();
    final epSuf = (rule['播放链接后缀'] ?? '').toString();

    final tabBlocks = _xbpqSplitArray(html, tabR);
    final tabNames = [
      for (final tb in tabBlocks) _xbpqBetween(tb, tabTitleR, stripTags: true),
    ].where((s) => s.isNotEmpty).toList();

    final playBlocks = _xbpqSplitArray(html, playArrR);
    final lines = <CmsLine>[];
    for (var i = 0; i < playBlocks.length; i++) {
      final epBlocks = _xbpqSplitArray(playBlocks[i], epItemR);
      final episodes = <CmsEpisode>[];
      for (var j = 0; j < epBlocks.length; j++) {
        final rawHref = _xbpqBetween(epBlocks[j], epLinkR);
        if (rawHref.isEmpty ||
            rawHref.startsWith('javascript:') ||
            rawHref.startsWith('magnet:')) {
          continue;
        }
        final epName = _xbpqBetween(epBlocks[j], epTitleR, stripTags: true);
        final epUrl = _resolveHref(origin, rawHref, prefix: epPre, suffix: epSuf);
        episodes.add(CmsEpisode(
          name: epName.isEmpty ? '第${j + 1}集' : epName,
          url: epUrl,
          headers: headers,
        ));
      }
      if (episodes.isNotEmpty) {
        lines.add(CmsLine(
          name: i < tabNames.length ? tabNames[i] : '线路 ${i + 1}',
          episodes: episodes,
        ));
      }
    }

    final descR = (rule['简介'] ?? 'class="video-info-content">&&</div>||name="description" content="&&"').toString();
    final yearR = (rule['影片年代'] ?? '').toString();
    final areaR = (rule['影片地区'] ?? '').toString();
    final actorR = (rule['主演'] ?? '').toString();
    final desc = _xbpqBetween(html, descR, stripTags: true);
    final year = yearR.isEmpty ? '' : _xbpqBetween(html, yearR, stripTags: true);
    final area = areaR.isEmpty ? '' : _xbpqBetween(html, areaR, stripTags: true);
    final actor = actorR.isEmpty ? '' : _xbpqBetween(html, actorR, stripTags: true);

    return CmsVideo(
      id: fallback.id,
      title: fallback.title,
      poster: fallback.poster,
      remarks: fallback.remarks,
      year: year.isEmpty ? fallback.year : year,
      area: area.isEmpty ? fallback.area : area,
      actor: actor.isEmpty ? fallback.actor : actor,
      description: desc.isEmpty ? fallback.description : desc,
      tag: fallback.tag,
      lines: lines,
    );
  }

  // ===========================================================================
  // 2. XYQ Engine (JSoup CSS + `&&` attribute extraction)
  // ===========================================================================

  static String _jsoupSelectValue(dom.Element root, String expr) {
    if (expr.trim().isEmpty) return '';
    for (final alt in expr.split('||')) {
      final clean = alt.trim();
      if (clean.isEmpty) continue;
      final parts = clean.split('&&');
      dom.Element? target = root;
      for (var i = 0; i < parts.length - 1; i++) {
        final sel = _normalizeCssSelector(parts[i]);
        if (sel.isEmpty) continue;
        try {
          target = target?.querySelector(sel);
        } catch (_) {
          target = null;
        }
        if (target == null) break;
      }
      if (target == null) continue;
      final attr = parts.last.trim();
      String val = '';
      if (attr.isEmpty || attr.toLowerCase() == 'text') {
        val = target.text.trim();
      } else if (attr.toLowerCase() == 'html') {
        val = target.innerHtml.trim();
      } else {
        val = (target.attributes[attr] ?? '').trim();
      }
      if (val.isNotEmpty) return val;
    }
    return '';
  }

  static String _normalizeCssSelector(String sel) {
    return sel
        .trim()
        .replaceAllMapped(RegExp(r':eq\((\d+)\)'), (m) => ':nth-child(${int.parse(m.group(1)!) + 1})');
  }

  static List<dom.Element> _jsoupSelectAll(dom.Element root, String expr) {
    for (final alt in expr.split('||')) {
      final clean = _normalizeCssSelector(alt.replaceFirst(RegExp(r'^body&&'), ''));
      if (clean.isEmpty) continue;
      final parts = clean.split('&&');
      List<dom.Element> current = [root];
      for (final p in parts) {
        final sel = _normalizeCssSelector(p);
        if (sel.isEmpty) continue;
        final next = <dom.Element>[];
        for (final el in current) {
          try {
            next.addAll(el.querySelectorAll(sel));
          } catch (_) {}
        }
        current = next;
        if (current.isEmpty) break;
      }
      if (current.isNotEmpty) return current;
    }
    return const [];
  }

  static List<CmsVideo> _xyqParseVideos(
    String html,
    Map<String, dynamic> rule,
    String origin, {
    bool isSearch = false,
  }) {
    final listSel = (isSearch
            ? (rule['搜索片单列表数组规则'] ??
                rule['搜索列表数组规则'] ??
                rule['分类片单列表数组规则'] ??
                rule['列表数组规则'] ??
                '')
            : (rule['分类片单列表数组规则'] ?? rule['列表数组规则'] ?? ''))
        .toString()
        .trim();
    if (listSel.isEmpty) return const [];
    final doc = html_parser.parse(html);
    final body = doc.body;
    if (body == null) return const [];

    final nodes = _jsoupSelectAll(body, listSel);
    final titleR = (isSearch
            ? (rule['搜索片单标题'] ?? rule['分类片单标题'] ?? rule['标题规则'] ?? 'a&&title||a&&Text')
            : (rule['分类片单标题'] ?? rule['标题规则'] ?? 'a&&title||a&&Text'))
        .toString();
    final picR = (isSearch
            ? (rule['搜索片单图片'] ??
                rule['分类片单图片'] ??
                rule['图片规则'] ??
                'img&&data-original||img&&data-src||img&&src')
            : (rule['分类片单图片'] ??
                rule['图片规则'] ??
                'img&&data-original||img&&data-src||img&&src'))
        .toString();
    final remR = (isSearch
            ? (rule['搜索片单副标题'] ?? rule['分类片单副标题'] ?? rule['集数规则'] ?? '')
            : (rule['分类片单副标题'] ?? rule['集数规则'] ?? ''))
        .toString();
    final linkR = (isSearch
            ? (rule['搜索片单链接'] ?? rule['分类片单链接'] ?? rule['链接规则'] ?? 'a&&href')
            : (rule['分类片单链接'] ?? rule['链接规则'] ?? 'a&&href'))
        .toString();
    final pre = (isSearch
            ? (rule['搜索片单链接加前缀'] ?? rule['分类片单链接加前缀'] ?? rule['链接前缀'] ?? '')
            : (rule['分类片单链接加前缀'] ?? rule['链接前缀'] ?? ''))
        .toString();
    final suf = (isSearch
            ? (rule['搜索片单链接加后缀'] ?? rule['分类片单链接加后缀'] ?? rule['链接后缀'] ?? '')
            : (rule['分类片单链接加后缀'] ?? rule['链接后缀'] ?? ''))
        .toString();

    final out = <CmsVideo>[];
    final seen = <String>{};
    for (final el in nodes) {
      final title = _stripHtml(_jsoupSelectValue(el, titleR));
      final rawHref = _jsoupSelectValue(el, linkR);
      if (title.isEmpty || rawHref.isEmpty) continue;
      final id = _resolveHref(origin, rawHref, prefix: pre, suffix: suf);
      if (!seen.add(id)) continue;
      final pic = _safePic(origin, _jsoupSelectValue(el, picR));
      final rem = remR.isEmpty ? '' : _stripHtml(_jsoupSelectValue(el, remR));
      out.add(CmsVideo(id: id, title: title, poster: pic, remarks: rem));
    }
    return out;
  }

  static Future<(List<CmsCategory>, CmsListing)> _xyqHome(
    CmsSite site,
    Map<String, dynamic> rule,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final cats = <CmsCategory>[];
    final namesRaw = (rule['分类名称'] ?? '').toString().trim();
    final valsRaw = (rule['分类值'] ?? '').toString().trim();
    final sep = namesRaw.contains(r'$') ? r'$' : '&';
    final names = namesRaw.split(sep);
    final vals = valsRaw.split(valsRaw.contains(r'$') ? r'$' : '&');
    for (var i = 0; i < names.length && i < vals.length; i++) {
      if (names[i].trim().isNotEmpty && vals[i].trim().isNotEmpty) {
        cats.add(CmsCategory(id: vals[i].trim(), name: names[i].trim()));
      }
    }
    if (cats.isEmpty) {
      cats.addAll(const [
        CmsCategory(id: '1', name: '电影'),
        CmsCategory(id: '2', name: '电视剧'),
        CmsCategory(id: '3', name: '综艺'),
        CmsCategory(id: '4', name: '动漫'),
      ]);
    }

    var videos = const <CmsVideo>[];
    final homeUrl = _resolveHref(origin, (rule['首页推荐链接'] ?? origin).toString());
    if (homeUrl.startsWith('http')) {
      try {
        final html = await fetchText(homeUrl, headers: headers);
        _checkChallenge(html);
        final homeListSel = (rule['首页片单列表数组规则'] ?? rule['首页列表数组规则'] ?? '')
            .toString()
            .trim();
        final homeRule = {
          ...rule,
          if (homeListSel.isNotEmpty) '分类片单列表数组规则': homeListSel,
          if (homeListSel.isNotEmpty) '列表数组规则': homeListSel,
          if ((rule['首页片单标题'] ?? '').toString().trim().isNotEmpty)
            '分类片单标题': rule['首页片单标题'],
          if ((rule['首页片单图片'] ?? '').toString().trim().isNotEmpty)
            '分类片单图片': rule['首页片单图片'],
          if ((rule['首页片单副标题'] ?? '').toString().trim().isNotEmpty)
            '分类片单副标题': rule['首页片单副标题'],
          if ((rule['首页片单链接'] ?? '').toString().trim().isNotEmpty)
            '分类片单链接': rule['首页片单链接'],
        };
        videos = _xyqParseVideos(html, homeRule, origin);
      } catch (e) {
        if (e is FormatException) rethrow;
      }
    }
    if (videos.isEmpty && cats.isNotEmpty) {
      videos = (await _xyqCategory(site, rule, cats.first.id, 1, fetchText)).videos;
    }
    return (cats, CmsListing(page: 1, pageCount: videos.isEmpty ? 1 : 2, videos: videos));
  }

  static Future<CmsListing> _xyqCategory(
    CmsSite site,
    Map<String, dynamic> rule,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final tpl = (rule['分类链接'] ?? '').toString().trim();
    if (tpl.isEmpty) return const CmsListing();
    final url = _resolveHref(
      origin,
      _expandUrlTemplate(
        tpl,
        cateId: categoryId,
        page: page < 1 ? 1 : page,
        area: filter != null && filter.area != '全部' ? filter.area : '',
        year: filter != null && filter.year != '全部' ? filter.year : '',
        clazz: filter != null && filter.genreLabel != '全部' ? filter.genreLabel : '',
      ),
    );
    if (!url.startsWith('http')) return const CmsListing();
    final html = await fetchText(url, headers: headers);
    _checkChallenge(html);
    final videos = _xyqParseVideos(html, rule, origin);
    return CmsListing(
      page: page < 1 ? 1 : page,
      pageCount: videos.isNotEmpty ? page + 1 : page,
      videos: videos,
    );
  }

  static Future<CmsListing> _xyqSearch(
    CmsSite site,
    Map<String, dynamic> rule,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final tpl = (rule['搜索链接'] ?? '').toString().trim();
    if (tpl.isEmpty) return const CmsListing();
    final url = _resolveHref(
      origin,
      _expandUrlTemplate(tpl.split(';').first, wd: keyword, page: page < 1 ? 1 : page),
    );
    if (!url.startsWith('http')) return const CmsListing();
    final html = await fetchText(url, headers: headers);
    _checkChallenge(html);
    final videos = _xyqParseVideos(html, rule, origin, isSearch: true);
    return CmsListing(page: page, pageCount: 1, videos: videos);
  }

  static Future<CmsVideo> _xyqDetail(
    CmsSite site,
    Map<String, dynamic> rule,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final url = _resolveHref(origin, fallback.id);
    if (!url.startsWith('http')) return fallback;
    final html = await fetchText(url, headers: headers);
    _validateRuleDetailHtml(html);
    final doc = html_parser.parse(html);
    final body = doc.body;
    if (body == null) {
      throw const FormatException('规则详情页无法解析');
    }

    final tabSel = (rule['线路列表数组规则'] ?? '.module-tab-item').toString();
    final tabTitleR = (rule['线路标题'] ?? 'Text').toString();
    final playSel = (rule['播放列表数组规则'] ?? '.module-play-list').toString();
    final epSel = (rule['选集列表数组规则'] ?? 'a').toString();
    final epTitleR = (rule['选集标题'] ?? 'a&&Text').toString();
    final epLinkR = (rule['选集链接'] ?? 'a&&href').toString();
    final epPre = (rule['选集链接加前缀'] ?? '').toString();
    final epSuf = (rule['选集链接加后缀'] ?? '').toString();

    final tabEls = _jsoupSelectAll(body, tabSel);
    final tabNames = [
      for (final t in tabEls) _stripHtml(_jsoupSelectValue(t, tabTitleR)),
    ].where((s) => s.isNotEmpty).toList();

    final playEls = _jsoupSelectAll(body, playSel);
    final lines = <CmsLine>[];
    for (var i = 0; i < playEls.length; i++) {
      final epEls = _jsoupSelectAll(playEls[i], epSel);
      final episodes = <CmsEpisode>[];
      for (var j = 0; j < epEls.length; j++) {
        final rawHref = _jsoupSelectValue(epEls[j], epLinkR);
        if (rawHref.isEmpty ||
            rawHref.startsWith('javascript:') ||
            rawHref.startsWith('magnet:')) {
          continue;
        }
        final epName = _stripHtml(_jsoupSelectValue(epEls[j], epTitleR));
        episodes.add(CmsEpisode(
          name: epName.isEmpty ? '第${j + 1}集' : epName,
          url: _resolveHref(origin, rawHref, prefix: epPre, suffix: epSuf),
          headers: headers,
        ));
      }
      if (episodes.isNotEmpty) {
        lines.add(CmsLine(
          name: i < tabNames.length ? tabNames[i] : '线路 ${i + 1}',
          episodes: episodes,
        ));
      }
    }

    final descSel = (rule['详情内容'] ?? '.video-info-content&&Text').toString();
    final desc = _stripHtml(_jsoupSelectValue(body, descSel));
    return CmsVideo(
      id: fallback.id,
      title: fallback.title,
      poster: fallback.poster,
      remarks: fallback.remarks,
      year: fallback.year,
      area: fallback.area,
      actor: fallback.actor,
      description: desc.isEmpty ? fallback.description : desc,
      tag: fallback.tag,
      lines: lines,
    );
  }

  // ===========================================================================
  // 3. XPath Engine (lightweight XPath -> package:html DOM conversion)
  // ===========================================================================

  static (String, String) _xpathToCssAndAttr(String rawXpath) {
    var xp = rawXpath.trim();
    if (xp.isEmpty) return ('', 'text');
    // Unwrap `concat('prefix', //xpath)` if simple
    final concatM = RegExp(r'^concat\((.+)\)$').firstMatch(xp);
    if (concatM != null) {
      for (final piece in concatM.group(1)!.split(',')) {
        final t = piece.trim();
        if (t.startsWith('/') || t.startsWith('.')) {
          xp = t;
          break;
        }
      }
    }
    var attr = 'text';
    if (xp.endsWith('/text()')) {
      xp = xp.substring(0, xp.length - 7);
      attr = 'text';
    } else {
      final attrM = RegExp(r'/@([A-Za-z0-9_:-]+)$').firstMatch(xp);
      if (attrM != null) {
        attr = attrM.group(1)!;
        xp = xp.substring(0, attrM.start);
      }
    }
    xp = xp.replaceFirst(RegExp(r'^\.?//+'), '');
    final steps = xp.split(RegExp(r'/+'));
    final cssParts = <String>[];
    for (var s in steps) {
      if (s.isEmpty || s == '.') continue;
      // Convert `tag[contains(@class, 'foo')]` -> `tag.foo`
      s = s.replaceAllMapped(
        RegExp(r'''\[\s*contains\(\s*@class\s*,\s*['"]([^'"]+)['"]\s*\)\s*\]'''),
        (m) => '.${m.group(1)!.trim().split(RegExp(r'\s+')).join('.')}',
      );
      // Convert `tag[@class='foo bar']` -> `tag.foo.bar`
      s = s.replaceAllMapped(
        RegExp(r'''\[\s*@class\s*=\s*['"]([^'"]+)['"]\s*\]'''),
        (m) => '.${m.group(1)!.trim().split(RegExp(r'\s+')).join('.')}',
      );
      // Convert `tag[@id='foo']` -> `tag#foo`
      s = s.replaceAllMapped(
        RegExp(r'''\[\s*@id\s*=\s*['"]([^'"]+)['"]\s*\]'''),
        (m) => '#${m.group(1)!.trim()}',
      );
      // Convert `tag[1]` -> `tag:nth-of-type(1)`
      s = s.replaceAllMapped(
        RegExp(r'\[(\d+)\]'),
        (m) => ':nth-of-type(${m.group(1)})',
      );
      // Convert remaining `[@attr='val']` -> `[attr="val"]`
      s = s.replaceAllMapped(
        RegExp(r'''\[\s*@([A-Za-z0-9_:-]+)\s*=\s*['"]([^'"]+)['"]\s*\]'''),
        (m) => '[${m.group(1)}="${m.group(2)}"]',
      );
      if (s == '*') s = '';
      if (s.isNotEmpty) cssParts.add(s);
    }
    return (cssParts.join(' '), attr);
  }

  static List<dom.Element> _xpathNodes(dom.Element root, String rawXpath) {
    final (css, _) = _xpathToCssAndAttr(rawXpath);
    if (css.isEmpty) return const [];
    try {
      return root.querySelectorAll(css);
    } catch (_) {
      return const [];
    }
  }

  static String _xpathString(dom.Element root, String rawXpath, {String regexGroup = ''}) {
    if (rawXpath.trim().isEmpty) return '';
    final (css, attr) = _xpathToCssAndAttr(rawXpath);
    dom.Element? el = root;
    if (css.isNotEmpty) {
      try {
        el = root.querySelector(css);
      } catch (_) {
        el = null;
      }
    }
    if (el == null) return '';
    var val = attr == 'text' ? el.text.trim() : (el.attributes[attr] ?? '').trim();
    if (val.isNotEmpty && regexGroup.trim().isNotEmpty) {
      final m = RegExp(regexGroup.trim()).firstMatch(val);
      if (m != null && m.groupCount >= 1) val = m.group(1) ?? val;
    }
    return val;
  }

  static List<CmsVideo> _xpathParseVideos(
    String html,
    Map<String, dynamic> rule,
    String origin, {
    required String prefixKey,
  }) {
    final nodeXp = (rule['${prefixKey}VodNode'] ?? rule['scVodNode'] ?? rule['homeVodNode'] ?? '').toString();
    if (nodeXp.trim().isEmpty) return const [];
    final doc = html_parser.parse(html);
    final body = doc.body;
    if (body == null) return const [];

    final nodes = _xpathNodes(body, nodeXp);
    final nameXp = (rule['${prefixKey}VodName'] ?? rule['scVodName'] ?? rule['homeVodName'] ?? '').toString();
    final idXp = (rule['${prefixKey}VodId'] ?? rule['scVodId'] ?? rule['homeVodId'] ?? '').toString();
    final idR = (rule['${prefixKey}VodIdR'] ?? rule['scVodIdR'] ?? rule['homeVodIdR'] ?? '').toString();
    final imgXp = (rule['${prefixKey}VodImg'] ?? rule['scVodImg'] ?? rule['homeVodImg'] ?? '').toString();
    final markXp = (rule['${prefixKey}VodMark'] ?? rule['scVodMark'] ?? rule['homeVodMark'] ?? '').toString();

    final out = <CmsVideo>[];
    for (final el in nodes) {
      final title = _stripHtml(_xpathString(el, nameXp));
      final id = _xpathString(el, idXp, regexGroup: idR);
      if (title.isEmpty || id.isEmpty) continue;
      final pic = _safePic(origin, _xpathString(el, imgXp));
      final rem = _stripHtml(_xpathString(el, markXp));
      out.add(CmsVideo(id: id, title: title, poster: pic, remarks: rem));
    }
    return out;
  }

  static Future<(List<CmsCategory>, CmsListing)> _xpathHome(
    CmsSite site,
    Map<String, dynamic> rule,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final cats = <CmsCategory>[];
    final manual = rule['cateManual'];
    if (manual is Map) {
      manual.forEach((k, v) {
        final n = k.toString().trim();
        final id = v.toString().trim();
        if (n.isNotEmpty && id.isNotEmpty) cats.add(CmsCategory(id: id, name: n));
      });
    }
    var videos = const <CmsVideo>[];
    final homeUrl = _resolveHref(origin, (rule['homeUrl'] ?? origin).toString());
    if (homeUrl.startsWith('http')) {
      try {
        final html = await fetchText(homeUrl, headers: headers);
        _checkChallenge(html);
        videos = _xpathParseVideos(html, rule, origin, prefixKey: 'home');
      } catch (e) {
        if (e is FormatException) rethrow;
      }
    }
    if (videos.isEmpty && cats.isNotEmpty) {
      videos = (await _xpathCategory(site, rule, cats.first.id, 1, fetchText)).videos;
    }
    return (cats, CmsListing(page: 1, pageCount: videos.isEmpty ? 1 : 2, videos: videos));
  }

  static Future<CmsListing> _xpathCategory(
    CmsSite site,
    Map<String, dynamic> rule,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final tpl = (rule['cateUrl'] ?? '').toString().trim();
    if (tpl.isEmpty) return const CmsListing();
    final url = _resolveHref(
      origin,
      _expandUrlTemplate(tpl, cateId: categoryId, page: page < 1 ? 1 : page),
    );
    if (!url.startsWith('http')) return const CmsListing();
    final html = await fetchText(url, headers: headers);
    _checkChallenge(html);
    final videos = _xpathParseVideos(html, rule, origin, prefixKey: 'cate');
    return CmsListing(
      page: page < 1 ? 1 : page,
      pageCount: videos.isNotEmpty ? page + 1 : page,
      videos: videos,
    );
  }

  static Future<CmsListing> _xpathSearch(
    CmsSite site,
    Map<String, dynamic> rule,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final tpl = (rule['searchUrl'] ?? '').toString().trim();
    if (tpl.isEmpty) return const CmsListing();
    final url = _resolveHref(
      origin,
      tpl.replaceAll('{wd}', Uri.encodeQueryComponent(keyword)).replaceAll('{pg}', '$page'),
    );
    if (!url.startsWith('http')) return const CmsListing();
    final raw = await fetchText(url, headers: headers);
    _checkChallenge(raw);
    if ('${rule['scVodNode'] ?? ''}'.startsWith('json:') || raw.trimLeft().startsWith('{')) {
      try {
        final doc = jsonDecode(raw);
        final list = doc is Map ? (doc['list'] ?? doc['data']) : null;
        if (list is List) {
          final videos = <CmsVideo>[];
          for (final it in list.whereType<Map>()) {
            final id = (it['id'] ?? it['vod_id'] ?? '').toString().trim();
            final name = (it['name'] ?? it['vod_name'] ?? '').toString().trim();
            if (id.isNotEmpty && name.isNotEmpty) {
              videos.add(CmsVideo(
                id: id,
                title: name,
                poster: _safePic(origin, (it['pic'] ?? it['vod_pic'] ?? '').toString()),
              ));
            }
          }
          if (videos.isNotEmpty) return CmsListing(page: 1, pageCount: 1, videos: videos);
        }
      } catch (_) {}
    }
    final videos = _xpathParseVideos(raw, rule, origin, prefixKey: 'sc');
    return CmsListing(page: page, pageCount: 1, videos: videos);
  }

  static Future<CmsVideo> _xpathDetail(
    CmsSite site,
    Map<String, dynamic> rule,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final origin = _originOf(rule);
    final headers = _headersForRule(site, rule, refererOrigin: origin);
    final dtTpl = (rule['dtUrl'] ?? '{vid}').toString();
    final detailUrl = _resolveHref(origin, dtTpl.replaceAll('{vid}', fallback.id));
    if (!detailUrl.startsWith('http')) return fallback;
    final html = await fetchText(detailUrl, headers: headers);
    _validateRuleDetailHtml(html);
    final doc = html_parser.parse(html);
    final body = doc.body;
    if (body == null) {
      throw const FormatException('规则详情页无法解析');
    }

    final fromNodes = _xpathNodes(body, (rule['dtFromNode'] ?? '').toString());
    final fromNameXp = (rule['dtFromName'] ?? '/text()').toString();
    final tabNames = [
      for (final f in fromNodes) _stripHtml(_xpathString(f, fromNameXp)),
    ].where((s) => s.isNotEmpty).toList();

    final urlNodes = _xpathNodes(body, (rule['dtUrlNode'] ?? '').toString());
    final subXp = (rule['dtUrlSubNode'] ?? '//a').toString();
    final idXp = (rule['dtUrlId'] ?? '/@href').toString();
    final idR = (rule['dtUrlIdR'] ?? '').toString();
    final epNameXp = (rule['dtUrlName'] ?? '/text()').toString();
    final playTpl = (rule['playUrl'] ?? '{playUrl}').toString();

    final lines = <CmsLine>[];
    for (var i = 0; i < urlNodes.length; i++) {
      final epEls = _xpathNodes(urlNodes[i], subXp);
      final episodes = <CmsEpisode>[];
      for (var j = 0; j < epEls.length; j++) {
        final pid = _xpathString(epEls[j], idXp, regexGroup: idR);
        if (pid.isEmpty || pid.startsWith('javascript:')) continue;
        final epName = _stripHtml(_xpathString(epEls[j], epNameXp));
        final epUrl = _resolveHref(origin, playTpl.replaceAll('{playUrl}', pid));
        episodes.add(CmsEpisode(
          name: epName.isEmpty ? '第${j + 1}集' : epName,
          url: epUrl,
          headers: headers,
        ));
      }
      if (episodes.isNotEmpty) {
        lines.add(CmsLine(
          name: i < tabNames.length ? tabNames[i] : '线路 ${i + 1}',
          episodes: episodes,
        ));
      }
    }

    final desc = _stripHtml(_xpathString(body, (rule['dtDesc'] ?? '').toString()));
    return CmsVideo(
      id: fallback.id,
      title: fallback.title,
      poster: fallback.poster,
      remarks: fallback.remarks,
      year: fallback.year,
      area: fallback.area,
      actor: fallback.actor,
      description: desc.isEmpty ? fallback.description : desc,
      tag: fallback.tag,
      lines: lines,
    );
  }

  // ===========================================================================
  // 4. AppYsV2 Engine (Pure HTTP JSON API: nav / video / video_detail / search)
  // ===========================================================================

  static ({String baseUrl, Map<String, String> headers}) _parseAppYsV2Config(
    CmsSite site,
  ) {
    var ext = site.ext.trim();
    var baseUrl = '';
    final headers = <String, String>{
      'User-Agent': 'okhttp/3.15',
      'Accept': 'application/json, text/plain, */*',
      ...site.headers,
    };
    if (ext.startsWith('{')) {
      try {
        final obj = parseLenientJsonObject(ext);
        baseUrl = (obj['url'] ?? obj['api'] ?? obj['host'] ?? '').toString().trim();
        final ua = (obj['ua'] ?? obj['User-Agent'] ?? '').toString().trim();
        if (ua.isNotEmpty) headers['User-Agent'] = ua;
      } catch (_) {}
    } else if (ext.startsWith('http://') || ext.startsWith('https://')) {
      baseUrl = ext.split(RegExp(r'[\s#]')).first.trim();
    }
    if (baseUrl.isEmpty ||
        (!baseUrl.startsWith('http://') && !baseUrl.startsWith('https://'))) {
      throw const FormatException('AppYsV2 缺少有效的 HTTP(S) 接口地址');
    }
    return (baseUrl: baseUrl, headers: headers);
  }

  static String _appYsEndpoint(String baseUrl, String suffix) {
    final trimmed = baseUrl.trim();
    if (trimmed.contains('v1.vod')) {
      final sep = trimmed.contains('?') ? '&' : '?';
      return switch (suffix) {
        'nav' => trimmed.replaceFirst('v1.vod', 'v1.vod/types'),
        'video' => '$trimmed${sep}limit=20',
        'detail' => trimmed.replaceFirst('v1.vod', 'v1.vod/detail'),
        'search' => '$trimmed${sep}limit=20',
        _ => trimmed,
      };
    }
    final cleanBase = trimmed.endsWith('/') ? trimmed : '$trimmed/';
    return '$cleanBase$suffix';
  }

  static List<CmsVideo> _parseAppYsVideoList(dynamic rawList) {
    if (rawList is! List) return const [];
    final out = <CmsVideo>[];
    for (final item in rawList.whereType<Map>()) {
      final id = (item['vod_id'] ?? item['id'] ?? '').toString().trim();
      final title = (item['vod_name'] ?? item['name'] ?? '').toString().trim();
      if (id.isEmpty || title.isEmpty) continue;
      final pic = (item['vod_pic'] ?? item['pic'] ?? '').toString().trim();
      final remarks = (item['vod_remarks'] ?? item['remarks'] ?? '').toString().trim();
      final year = (item['vod_year'] ?? item['year'] ?? '').toString().trim();
      final area = (item['vod_area'] ?? item['area'] ?? '').toString().trim();
      final actor = (item['vod_actor'] ?? item['actor'] ?? '').toString().trim();
      final desc = (item['vod_content'] ?? item['vod_blurb'] ?? '').toString().trim();
      final tag = (item['type_name'] ?? item['vod_class'] ?? '').toString().trim();
      out.add(CmsVideo(
        id: id,
        title: title,
        poster: pic.startsWith('http') ? pic : '',
        remarks: remarks,
        year: year,
        area: area,
        actor: actor,
        description: desc,
        tag: tag,
      ));
    }
    return out;
  }

  static Future<(List<CmsCategory>, CmsListing)> _appYsV2Home(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseAppYsV2Config(site);
    final navUrl = _appYsEndpoint(cfg.baseUrl, 'nav');
    final raw = await fetchText(navUrl, headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final cats = <CmsCategory>[];
    final list = decoded is Map
        ? (decoded['list'] ??
            (decoded['data'] is Map ? (decoded['data'] as Map)['typelist'] : decoded['data']))
        : null;
    if (list is List) {
      for (final item in list.whereType<Map>()) {
        final id = (item['type_id'] ?? item['id'] ?? '').toString().trim();
        final name = (item['type_name'] ?? item['name'] ?? '').toString().trim();
        if (id.isNotEmpty && name.isNotEmpty) {
          cats.add(CmsCategory(id: id, name: name));
        }
      }
    }
    var listing = const CmsListing();
    if (cats.isNotEmpty) {
      try {
        listing = await _appYsV2Category(site, cats.first.id, 1, fetchText);
      } catch (_) {}
    }
    return (cats, listing);
  }

  static Future<CmsListing> _appYsV2Category(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final cfg = _parseAppYsV2Config(site);
    final base = _appYsEndpoint(cfg.baseUrl, 'video');
    final uri = Uri.parse(base);
    final qp = <String, String>{
      ...uri.queryParameters,
      'tid': categoryId,
      if (cfg.baseUrl.contains('v1.vod')) 'type': categoryId,
      'pg': '${page < 1 ? 1 : page}',
      if (cfg.baseUrl.contains('v1.vod')) 'page': '${page < 1 ? 1 : page}',
      if (filter != null && filter.area != '全部' && filter.area.isNotEmpty)
        'area': filter.area,
      if (filter != null && filter.year != '全部' && filter.year.isNotEmpty)
        'year': filter.year,
      if (filter != null && filter.genreLabel != '全部' && filter.genreLabel.isNotEmpty)
        'class': filter.genreLabel,
    };
    final raw = await fetchText(
      uri.replace(queryParameters: qp).toString(),
      headers: cfg.headers,
    );
    final decoded = jsonDecode(raw);
    final rawList = decoded is Map
        ? (decoded['list'] ??
            (decoded['data'] is Map ? (decoded['data'] as Map)['list'] : decoded['data']))
        : null;
    final videos = _parseAppYsVideoList(rawList);
    final p = page < 1 ? 1 : page;
    final pageCount = decoded is Map
        ? (int.tryParse('${decoded['pagecount'] ?? ''}') ??
            (videos.isNotEmpty ? p + 1 : p))
        : (videos.isNotEmpty ? p + 1 : p);
    return CmsListing(page: p, pageCount: pageCount, videos: videos);
  }

  static Future<CmsListing> _appYsV2Search(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseAppYsV2Config(site);
    final base = _appYsEndpoint(cfg.baseUrl, 'search');
    final uri = Uri.parse(base);
    final qp = <String, String>{
      ...uri.queryParameters,
      'text': keyword,
      'wd': keyword,
      'pg': '${page < 1 ? 1 : page}',
    };
    final raw = await fetchText(
      uri.replace(queryParameters: qp).toString(),
      headers: cfg.headers,
    );
    final decoded = jsonDecode(raw);
    final rawList = decoded is Map
        ? (decoded['list'] ??
            (decoded['data'] is Map ? (decoded['data'] as Map)['list'] : decoded['data']))
        : null;
    final videos = _parseAppYsVideoList(rawList);
    return CmsListing(page: page < 1 ? 1 : page, pageCount: 1, videos: videos);
  }

  static Future<CmsVideo> _appYsV2Detail(
    CmsSite site,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseAppYsV2Config(site);
    final isV1Vod = cfg.baseUrl.contains('v1.vod');
    final base = _appYsEndpoint(cfg.baseUrl, isV1Vod ? 'detail' : 'video_detail');
    final uri = Uri.parse(base);
    final qp = <String, String>{
      ...uri.queryParameters,
      'id': fallback.id,
      if (isV1Vod) 'vod_id': fallback.id,
    };
    final raw = await fetchText(
      uri.replace(queryParameters: qp).toString(),
      headers: cfg.headers,
    );
    final decoded = jsonDecode(raw);
    Map? data;
    if (decoded is Map) {
      if (decoded['data'] is Map) {
        data = decoded['data'] as Map;
      } else if (decoded['list'] is List && (decoded['list'] as List).isNotEmpty && (decoded['list'] as List).first is Map) {
        data = (decoded['list'] as List).first as Map;
      } else {
        data = decoded;
      }
    }
    if (data == null) return fallback;

    final lines = <CmsLine>[];
    final withPlayer = data['vod_url_with_player'];
    if (withPlayer is List) {
      for (var i = 0; i < withPlayer.length; i++) {
        final entry = withPlayer[i];
        if (entry is! Map) continue;
        final lineName = (entry['name'] ?? entry['code'] ?? '线路 ${i + 1}')
            .toString()
            .trim();
        final urlStr = (entry['url'] ?? '').toString().trim();
        final episodes = _parsePlayUrlEpisodes(urlStr, cfg.headers);
        if (episodes.isNotEmpty) {
          lines.add(CmsLine(name: lineName, episodes: episodes));
        }
      }
    }
    if (lines.isEmpty) {
      final playList = data['vod_play_list'];
      final Iterable<MapEntry<String, dynamic>> entries = playList is Map
          ? playList.entries.map((e) => MapEntry(e.key.toString(), e.value))
          : playList is List
              ? playList.asMap().entries.map(
                    (e) => MapEntry('线路 ${e.key + 1}', e.value),
                  )
              : const Iterable<MapEntry<String, dynamic>>.empty();
      var idx = 0;
      for (final item in entries) {
        idx++;
        final entry = item.value;
        if (entry is! Map) continue;
        final playerInfo = entry['player_info'];
        final showName = playerInfo is Map
            ? (playerInfo['show'] ?? playerInfo['from'] ?? '').toString().trim()
            : '';
        final lineName = showName.isNotEmpty
            ? showName
            : (entry['name'] ?? entry['from'] ?? item.key).toString().trim();
        final episodes = <CmsEpisode>[];
        final rawUrls = entry['urls'];
        if (rawUrls is List) {
          for (var j = 0; j < rawUrls.length; j++) {
            final ep = rawUrls[j];
            if (ep is! Map) continue;
            final epUrl = (ep['url'] ?? '').toString().trim();
            if (epUrl.isEmpty) continue;
            final epName = (ep['name'] ?? '第${j + 1}集').toString().trim();
            episodes.add(CmsEpisode(
              name: epName.isEmpty ? '第${j + 1}集' : epName,
              url: epUrl,
              headers: cfg.headers,
            ));
          }
        }
        if (episodes.isEmpty) {
          final urlStr = (entry['url'] ?? '').toString().trim();
          if (urlStr.isNotEmpty) {
            episodes.addAll(_parsePlayUrlEpisodes(urlStr, cfg.headers));
          }
        }
        if (episodes.isNotEmpty) {
          lines.add(CmsLine(
            name: lineName.isNotEmpty ? lineName : '线路 $idx',
            episodes: episodes,
          ));
        }
      }
    }
    if (lines.isEmpty) {
      final fromStr = (data['vod_play_from'] ?? '').toString();
      final urlStr = (data['vod_play_url'] ?? '').toString();
      if (urlStr.trim().isNotEmpty) {
        final fromParts = fromStr.split(r'$$$');
        final urlParts = urlStr.split(r'$$$');
        for (var i = 0; i < urlParts.length; i++) {
          final episodes = _parsePlayUrlEpisodes(urlParts[i], cfg.headers);
          if (episodes.isEmpty) continue;
          final name = i < fromParts.length && fromParts[i].trim().isNotEmpty
              ? fromParts[i].trim()
              : '线路 ${i + 1}';
          lines.add(CmsLine(name: name, episodes: episodes));
        }
      }
    }

    final title = (data['vod_name'] ?? '').toString().trim();
    final pic = (data['vod_pic'] ?? '').toString().trim();
    final year = (data['vod_year'] ?? '').toString().trim();
    final area = (data['vod_area'] ?? '').toString().trim();
    final actor = (data['vod_actor'] ?? '').toString().trim();
    final desc = _stripHtml((data['vod_content'] ?? data['vod_blurb'] ?? '').toString());
    final remarks = (data['vod_remarks'] ?? '').toString().trim();
    return CmsVideo(
      id: fallback.id,
      title: title.isNotEmpty ? title : fallback.title,
      poster: pic.startsWith('http') ? pic : fallback.poster,
      remarks: remarks.isNotEmpty ? remarks : fallback.remarks,
      year: year.isNotEmpty ? year : fallback.year,
      area: area.isNotEmpty ? area : fallback.area,
      actor: actor.isNotEmpty ? actor : fallback.actor,
      description: desc.isNotEmpty ? desc : fallback.description,
      tag: fallback.tag,
      lines: lines,
    );
  }

  static List<CmsEpisode> _parsePlayUrlEpisodes(
    String raw,
    Map<String, String> headers,
  ) {
    final out = <CmsEpisode>[];
    var idx = 0;
    for (final seg in raw.split('#')) {
      final s = seg.trim();
      if (s.isEmpty) continue;
      idx++;
      final sep = s.indexOf(r'$');
      final name = sep > 0 ? s.substring(0, sep).trim() : '第$idx集';
      final url = sep > 0 ? s.substring(sep + 1).trim() : s;
      if (url.isEmpty) continue;
      out.add(CmsEpisode(
        name: name.isEmpty ? '第$idx集' : name,
        url: url,
        headers: headers,
      ));
    }
    return out;
  }

  // ===========================================================================
  // 5. AppGet / Getapp / QijiAppApi Engine (AES-128-CBC JSON API)
  // ===========================================================================

  static ({
    String apiBase,
    String key,
    String iv,
    String version,
    Map<String, String> headers,
  }) _parseAppGetConfig(CmsSite site) {
    final ext = site.ext.trim();
    var host = '';
    var apiPath = '';
    var key = '';
    var iv = '';
    var version = '119';
    final headers = <String, String>{
      'User-Agent': 'okhttp/3.12.11',
      'Accept': 'application/json, text/plain, */*',
      ...site.headers,
    };
    if (ext.startsWith('{')) {
      final obj = parseLenientJsonObject(ext);
      host = (obj['host'] ?? obj['site'] ?? obj['url'] ?? '').toString().trim();
      apiPath = (obj['api'] ?? '').toString().trim();
      key = (obj['datakey'] ?? obj['dataKey'] ?? obj['key'] ?? '')
          .toString()
          .trim();
      iv = (obj['dataiv'] ?? obj['dataIv'] ?? obj['iv'] ?? '').toString().trim();
      final ver = (obj['version'] ?? '').toString().trim();
      if (ver.isNotEmpty) version = ver;
      final ua = (obj['ua'] ?? obj['User-Agent'] ?? '').toString().trim();
      if (ua.isNotEmpty) headers['User-Agent'] = ua;
    } else if (ext.contains('|')) {
      final parts = ext.split('|').map((e) => e.trim()).toList();
      if (parts.isNotEmpty) host = parts[0];
      if (parts.length >= 2) key = parts[1];
      if (parts.length >= 3 && parts[2].isNotEmpty) iv = parts[2];
      if (parts.length >= 4 && parts[3].isNotEmpty) apiPath = parts[3];
    } else if (ext.startsWith('http://') || ext.startsWith('https://')) {
      host = ext;
    }
    if (iv.isEmpty) iv = key;
    if (host.endsWith('/')) host = host.substring(0, host.length - 1);
    if (!host.startsWith('http://') && !host.startsWith('https://')) {
      throw const FormatException('AppGet 缺少有效的站点地址');
    }

    // Aggregator mirrors sometimes rewrite relative `/api.php/qijiappapi`
    // against the mirror origin (`https://mirror.example/api.php/qijiappapi`).
    // Recover the `/api.php/...` path and re-attach it to `host`.
    var resolvedBase = '$host/api.php/getappapi';
    if (apiPath.isNotEmpty) {
      if (apiPath.startsWith('http://') || apiPath.startsWith('https://')) {
        final apiUri = Uri.tryParse(apiPath);
        final hostUri = Uri.tryParse(host);
        if (apiUri != null &&
            hostUri != null &&
            apiUri.host.toLowerCase() != hostUri.host.toLowerCase() &&
            apiUri.path.contains('.php')) {
          resolvedBase = '$host${apiUri.path}';
        } else {
          resolvedBase = apiPath;
        }
      } else if (apiPath.startsWith('/')) {
        resolvedBase = '$host$apiPath';
      } else {
        resolvedBase = '$host/$apiPath';
      }
    }
    if (resolvedBase.endsWith('/')) {
      resolvedBase = resolvedBase.substring(0, resolvedBase.length - 1);
    }
    return (
      apiBase: resolvedBase,
      key: key,
      iv: iv,
      version: version,
      headers: headers,
    );
  }

  static dynamic _decodeAppGetPayload(String raw, String key, String iv) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) {
      throw const FormatException('AppGet 响应为空');
    }
    final decoded = jsonDecode(trimmed);
    if (decoded is! Map) return decoded;
    final rawData = decoded['data'];
    if (rawData is Map || rawData is List) return rawData;
    if (rawData is String && rawData.trim().isNotEmpty) {
      final candidate = rawData.trim();
      if (candidate.startsWith('{') || candidate.startsWith('[')) {
        return jsonDecode(candidate);
      }
      if (key.isNotEmpty) {
        final kBytes = utf8.encode(key);
        final ivBytes = utf8.encode(iv.isNotEmpty ? iv : key);
        if (kBytes.length == 16 && ivBytes.length == 16) {
          var b64 = candidate.replaceAll(RegExp(r'\s+'), '');
          while (b64.length % 4 != 0) {
            b64 += '=';
          }
          final cipher = base64Decode(b64);
          final plain = CmsParser.aes128CbcDecrypt(
            Uint8List.fromList(cipher),
            Uint8List.fromList(kBytes),
            Uint8List.fromList(ivBytes),
          );
          if (plain != null) {
            final text = utf8.decode(plain, allowMalformed: true).trim();
            final start = text.indexOf('{');
            final listStart = text.indexOf('[');
            final cut = (start >= 0 && (listStart < 0 || start < listStart))
                ? start
                : listStart;
            return jsonDecode(cut >= 0 ? text.substring(cut) : text);
          }
        }
      }
    }
    return decoded;
  }

  static Future<(List<CmsCategory>, CmsListing)> _appGetHome(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseAppGetConfig(site);
    final initPaths = <String>[
      if (cfg.version == '120') '${cfg.apiBase}.index/initV120',
      '${cfg.apiBase}.index/initV119',
      if (cfg.version != '120') '${cfg.apiBase}.index/initV120',
      '${cfg.apiBase}.index/init',
    ];
    dynamic data;
    Object? lastError;
    for (final url in initPaths) {
      try {
        final raw = await fetchText(url, headers: cfg.headers);
        data = _decodeAppGetPayload(raw, cfg.key, cfg.iv);
        if (data is Map) break;
      } catch (e) {
        lastError = e;
      }
    }
    if (data is! Map) {
      throw lastError ?? const FormatException('AppGet 首页接口返回无效数据');
    }
    final cats = <CmsCategory>[];
    final typeList = data['type_list'] ?? data['class'];
    if (typeList is List) {
      for (final item in typeList.whereType<Map>()) {
        final id = (item['type_id'] ?? item['id'] ?? '').toString().trim();
        final name = (item['type_name'] ?? item['name'] ?? '').toString().trim();
        if (id.isNotEmpty && name.isNotEmpty && name != '推荐') {
          cats.add(CmsCategory(id: id, name: name));
        }
      }
    }
    final videos = _parseAppYsVideoList(
      data['recommend_list'] ?? data['banner_list'] ?? data['list'],
    );
    return (cats, CmsListing(page: 1, pageCount: 1, videos: videos));
  }

  static Future<CmsListing> _appGetCategory(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final cfg = _parseAppGetConfig(site);
    final p = page < 1 ? 1 : page;
    final uri = Uri.parse('${cfg.apiBase}.index/typeFilterVodList').replace(
      queryParameters: {
        'type_id': categoryId,
        'page': '$p',
        'area': (filter != null && filter.area != '全部') ? filter.area : '全部',
        'class': (filter != null && filter.genreLabel != '全部')
            ? filter.genreLabel
            : '全部',
        'year': (filter != null && filter.year != '全部') ? filter.year : '全部',
        'sort': '最新',
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final data = _decodeAppGetPayload(raw, cfg.key, cfg.iv);
    final list = data is Map
        ? (data['recommend_list'] ?? data['list'] ?? data['vod_list'])
        : data;
    final videos = _parseAppYsVideoList(list);
    return CmsListing(
      page: p,
      pageCount: videos.isNotEmpty ? p + 1 : p,
      videos: videos,
    );
  }

  static Future<CmsListing> _appGetSearch(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseAppGetConfig(site);
    final p = page < 1 ? 1 : page;
    final uri = Uri.parse('${cfg.apiBase}.index/searchList').replace(
      queryParameters: {
        'keywords': keyword,
        'type_id': '0',
        'page': '$p',
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final data = _decodeAppGetPayload(raw, cfg.key, cfg.iv);
    final list = data is Map
        ? (data['search_list'] ?? data['list'] ?? data['recommend_list'])
        : data;
    final videos = _parseAppYsVideoList(list);
    return CmsListing(page: p, pageCount: videos.isNotEmpty ? p + 1 : p, videos: videos);
  }

  static Future<CmsVideo> _appGetDetail(
    CmsSite site,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseAppGetConfig(site);
    final uri = Uri.parse('${cfg.apiBase}.index/vodDetail').replace(
      queryParameters: {'vod_id': fallback.id},
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = _decodeAppGetPayload(raw, cfg.key, cfg.iv);
    if (decoded is! Map) return fallback;
    final vod = decoded['vod'] is Map ? decoded['vod'] as Map : decoded;
    final lines = <CmsLine>[];
    final playList = decoded['vod_play_list'] ?? vod['vod_play_list'];
    if (playList is List) {
      for (var i = 0; i < playList.length; i++) {
        final item = playList[i];
        if (item is! Map) continue;
        final playerInfo = item['player_info'];
        final showName = playerInfo is Map
            ? (playerInfo['show'] ?? playerInfo['from'] ?? '').toString().trim()
            : '';
        final lineName = showName.isNotEmpty
            ? showName
            : (item['name'] ?? item['from'] ?? '线路 ${i + 1}').toString().trim();
        final episodes = <CmsEpisode>[];
        final urls = item['urls'];
        if (urls is List) {
          for (var j = 0; j < urls.length; j++) {
            final ep = urls[j];
            if (ep is! Map) continue;
            final epUrl = (ep['url'] ?? '').toString().trim();
            if (epUrl.isEmpty) continue;
            final epName = (ep['name'] ?? '第${j + 1}集').toString().trim();
            episodes.add(CmsEpisode(
              name: epName.isEmpty ? '第${j + 1}集' : epName,
              url: epUrl,
              headers: cfg.headers,
            ));
          }
        }
        if (episodes.isNotEmpty) {
          lines.add(CmsLine(name: lineName, episodes: episodes));
        }
      }
    }
    if (lines.isEmpty) {
      final fromStr = (vod['vod_play_from'] ?? '').toString();
      final urlStr = (vod['vod_play_url'] ?? '').toString();
      if (urlStr.trim().isNotEmpty) {
        final fromParts = fromStr.split(r'$$$');
        final urlParts = urlStr.split(r'$$$');
        for (var i = 0; i < urlParts.length; i++) {
          final eps = _parsePlayUrlEpisodes(urlParts[i], cfg.headers);
          if (eps.isEmpty) continue;
          final name = i < fromParts.length && fromParts[i].trim().isNotEmpty
              ? fromParts[i].trim()
              : '线路 ${i + 1}';
          lines.add(CmsLine(name: name, episodes: eps));
        }
      }
    }
    final title = (vod['vod_name'] ?? '').toString().trim();
    final pic = (vod['vod_pic'] ?? '').toString().trim();
    final desc = _stripHtml((vod['vod_content'] ?? vod['vod_blurb'] ?? '').toString());
    return CmsVideo(
      id: fallback.id,
      title: title.isNotEmpty ? title : fallback.title,
      poster: pic.startsWith('http') ? pic : fallback.poster,
      remarks: (vod['vod_remarks'] ?? '').toString().trim().isNotEmpty
          ? (vod['vod_remarks'] ?? '').toString().trim()
          : fallback.remarks,
      year: (vod['vod_year'] ?? '').toString().trim().isNotEmpty
          ? (vod['vod_year'] ?? '').toString().trim()
          : fallback.year,
      area: (vod['vod_area'] ?? '').toString().trim().isNotEmpty
          ? (vod['vod_area'] ?? '').toString().trim()
          : fallback.area,
      actor: (vod['vod_actor'] ?? '').toString().trim().isNotEmpty
          ? (vod['vod_actor'] ?? '').toString().trim()
          : fallback.actor,
      description: desc.isNotEmpty ? desc : fallback.description,
      tag: fallback.tag,
      lines: lines,
    );
  }

  // ===========================================================================
  // 6. AppRJ Engine (`/v3/type/top_type` + MacCMS JSON fallback)
  // ===========================================================================

  static String _parseAppRjHost(CmsSite site) {
    final ext = site.ext.trim();
    String candidate = '';
    if (ext.startsWith('{')) {
      try {
        final obj = parseLenientJsonObject(ext);
        final raw = obj['site'] ?? obj['host'] ?? obj['url'] ?? obj['api'];
        if (raw is List && raw.isNotEmpty) {
          candidate = raw.first.toString().trim();
        } else if (raw is String) {
          candidate = raw.trim();
        }
      } catch (_) {}
    } else {
      candidate = ext.split(RegExp(r'[\s,|]+')).first.trim();
    }
    if (candidate.endsWith('/')) {
      candidate = candidate.substring(0, candidate.length - 1);
    }
    if (!candidate.startsWith('http://') && !candidate.startsWith('https://')) {
      throw const FormatException('AppRJ 缺少有效的服务地址');
    }
    return candidate;
  }

  static Future<(List<CmsCategory>, CmsListing)> _appRjHome(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final host = _parseAppRjHost(site);
    final headers = <String, String>{
      'User-Agent': 'okhttp/3.12.11',
      ...site.headers,
    };
    try {
      final raw = await fetchText('$host/v3/type/top_type', headers: headers);
      final decoded = jsonDecode(raw);
      final list = decoded is Map ? (decoded['data']?['list'] ?? decoded['data']) : null;
      if (list is List && list.isNotEmpty) {
        final cats = <CmsCategory>[];
        for (final item in list.whereType<Map>()) {
          final id = (item['type_id'] ?? item['id'] ?? '').toString().trim();
          final name = (item['type_name'] ?? item['name'] ?? '').toString().trim();
          if (id.isNotEmpty && name.isNotEmpty) {
            cats.add(CmsCategory(id: id, name: name));
          }
        }
        if (cats.isNotEmpty) {
          final listing = await _appRjCategory(site, cats.first.id, 1, fetchText);
          return (cats, listing);
        }
      }
    } catch (_) {}
    // Fallback to standard MacCMS JSON API on same host
    final raw = await fetchText(
      '$host/api.php/provide/vod/?ac=detail&pg=1',
      headers: headers,
    );
    return (CmsParser.parseCategories(raw), CmsParser.parseListing(raw));
  }

  static Future<CmsListing> _appRjCategory(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final host = _parseAppRjHost(site);
    final p = page < 1 ? 1 : page;
    final headers = <String, String>{
      'User-Agent': 'okhttp/3.12.11',
      ...site.headers,
    };
    try {
      final uri = Uri.parse('$host/v3/home/type_search').replace(
        queryParameters: {
          'type_id': categoryId,
          'page': '$p',
          'limit': '24',
          if (filter != null && filter.area != '全部' && filter.area.isNotEmpty)
            'area': filter.area,
          if (filter != null && filter.year != '全部' && filter.year.isNotEmpty)
            'year': filter.year,
          if (filter != null &&
              filter.genreLabel != '全部' &&
              filter.genreLabel.isNotEmpty)
            'class': filter.genreLabel,
        },
      );
      final raw = await fetchText(uri.toString(), headers: headers);
      final decoded = jsonDecode(raw);
      final list = decoded is Map
          ? (decoded['data'] is Map ? decoded['data']['list'] : decoded['data'])
          : null;
      final videos = _parseAppYsVideoList(list);
      if (videos.isNotEmpty) {
        return CmsListing(page: p, pageCount: p + 1, videos: videos);
      }
    } catch (_) {}
    final raw = await fetchText(
      '$host/api.php/provide/vod/?ac=detail&t=${Uri.encodeQueryComponent(categoryId)}&pg=$p',
      headers: headers,
    );
    return CmsParser.parseListing(raw);
  }

  static Future<CmsListing> _appRjSearch(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final host = _parseAppRjHost(site);
    final p = page < 1 ? 1 : page;
    final headers = <String, String>{
      'User-Agent': 'okhttp/3.12.11',
      ...site.headers,
    };
    try {
      final uri = Uri.parse('$host/v3/home/search').replace(
        queryParameters: {'keyword': keyword, 'page': '$p', 'limit': '24'},
      );
      final raw = await fetchText(uri.toString(), headers: headers);
      final decoded = jsonDecode(raw);
      final list = decoded is Map
          ? (decoded['data'] is Map ? decoded['data']['list'] : decoded['data'])
          : null;
      final videos = _parseAppYsVideoList(list);
      if (videos.isNotEmpty) {
        return CmsListing(page: p, pageCount: p + 1, videos: videos);
      }
    } catch (_) {}
    final raw = await fetchText(
      '$host/api.php/provide/vod/?ac=detail&wd=${Uri.encodeQueryComponent(keyword)}&pg=$p',
      headers: headers,
    );
    return CmsParser.parseListing(raw);
  }

  static Future<CmsVideo> _appRjDetail(
    CmsSite site,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final host = _parseAppRjHost(site);
    final headers = <String, String>{
      'User-Agent': 'okhttp/3.12.11',
      ...site.headers,
    };
    final raw = await fetchText(
      '$host/api.php/provide/vod/?ac=detail&ids=${Uri.encodeQueryComponent(fallback.id)}',
      headers: headers,
    );
    final listing = CmsParser.parseListing(raw);
    return listing.videos.isNotEmpty ? listing.videos.first : fallback;
  }

  // ===========================================================================
  // 7. Jianpian Engine (Configured JSON API from `site.ext`)
  // ===========================================================================

  static Future<({String host, String imgHost, Map<String, String> headers})>
      _resolveJianpianConfig(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    var host = '';
    var imgHost = '';
    final headers = <String, String>{
      'User-Agent': _desktopUa,
      'Accept': 'application/json, text/plain, */*',
      ...site.headers,
    };
    final ext = site.ext.trim();
    if (ext.startsWith('{')) {
      try {
        final obj = parseLenientJsonObject(ext);
        final h = (obj['api'] ?? obj['host'] ?? obj['url'] ?? '').toString().trim();
        if (h.startsWith('http://') || h.startsWith('https://')) host = h;
        final img = (obj['imgDomain'] ?? obj['img'] ?? '').toString().trim();
        if (img.startsWith('http://') || img.startsWith('https://')) imgHost = img;
      } catch (_) {}
    } else if (ext.startsWith('http://') || ext.startsWith('https://')) {
      if (ext.toLowerCase().endsWith('.json')) {
        try {
          final raw = await fetchText(ext, headers: headers);
          final obj = parseLenientJsonObject(raw);
          final h = (obj['api'] ?? obj['host'] ?? obj['url'] ?? '').toString().trim();
          if (h.startsWith('http://') || h.startsWith('https://')) host = h;
          final img = (obj['imgDomain'] ?? obj['img'] ?? '').toString().trim();
          if (img.startsWith('http://') || img.startsWith('https://')) imgHost = img;
        } catch (_) {}
      } else {
        host = ext;
      }
    }
    if (host.endsWith('/')) host = host.substring(0, host.length - 1);
    if (!host.startsWith('http://') && !host.startsWith('https://')) {
      throw const FormatException('Jianpian 缺少有效的 API 地址');
    }
    if (imgHost.isEmpty) {
      final parsed = Uri.tryParse(host);
      if (parsed != null && parsed.host.startsWith('api.')) {
        imgHost = parsed
            .replace(host: 'img.${parsed.host.substring(4)}', path: '')
            .toString();
      } else {
        imgHost = host;
      }
    }
    if (imgHost.endsWith('/')) imgHost = imgHost.substring(0, imgHost.length - 1);
    return (host: host, imgHost: imgHost, headers: headers);
  }

  static String _resolveJianpianPoster(String imgHost, String raw) {
    final t = raw.trim();
    if (t.isEmpty) return '';
    if (t.startsWith('http://') || t.startsWith('https://')) return t;
    if (t.startsWith('//')) return 'https:$t';
    return '$imgHost${t.startsWith('/') ? '' : '/'}$t';
  }

  static Future<(List<CmsCategory>, CmsListing)> _jianpianHome(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = await _resolveJianpianConfig(site, fetchText);
    final raw = await fetchText(
      '${cfg.host}/api/v2/settings/homeCategory',
      headers: cfg.headers,
    );
    final decoded = jsonDecode(raw);
    final cats = <CmsCategory>[];
    final data = decoded is Map ? decoded['data'] : null;
    if (data is List) {
      for (final item in data.whereType<Map>()) {
        final id = (item['id'] ?? '').toString().trim();
        final name = (item['name'] ?? '').toString().trim();
        if (id.isNotEmpty && name.isNotEmpty && id != '88' && name != '首页') {
          cats.add(CmsCategory(id: id, name: name));
        }
      }
    }
    if (cats.isEmpty) {
      cats.addAll(const [
        CmsCategory(id: '1', name: '电影'),
        CmsCategory(id: '2', name: '电视剧'),
        CmsCategory(id: '3', name: '动漫'),
        CmsCategory(id: '4', name: '综艺'),
      ]);
    }
    final listing = await _jianpianCategory(site, cats.first.id, 1, fetchText);
    return (cats, listing);
  }

  static Future<CmsListing> _jianpianCategory(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final cfg = await _resolveJianpianConfig(site, fetchText);
    final p = page < 1 ? 1 : page;
    final uri = Uri.parse('${cfg.host}/api/crumb/list').replace(
      queryParameters: {
        'fcate_pid': categoryId.isEmpty ? '1' : categoryId,
        'category_id': '',
        'area': '0',
        'year': '0',
        'type': '0',
        'sort': 'hot',
        'page': '$p',
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final list = decoded is Map ? decoded['data'] : null;
    final videos = <CmsVideo>[];
    if (list is List) {
      for (final item in list.whereType<Map>()) {
        final id = (item['id'] ?? '').toString().trim();
        final title = (item['title'] ?? '').toString().trim();
        if (id.isEmpty || title.isEmpty) continue;
        final poster = _resolveJianpianPoster(
          cfg.imgHost,
          (item['path'] ?? item['tvimg'] ?? item['thumbnail'] ?? '').toString(),
        );
        final mask = (item['mask'] ?? '').toString().trim();
        final score = (item['score'] ?? '').toString().trim();
        final remarks = mask.isNotEmpty
            ? mask
            : (score.isNotEmpty && score != '0' ? '评分 $score' : '');
        videos.add(CmsVideo(
          id: id,
          title: title,
          poster: poster,
          remarks: remarks,
          doubanScore: double.tryParse(score),
        ));
      }
    }
    return CmsListing(
      page: p,
      pageCount: videos.length >= 10 ? p + 1 : p,
      videos: videos,
    );
  }

  static Future<CmsListing> _jianpianSearch(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = await _resolveJianpianConfig(site, fetchText);
    final p = page < 1 ? 1 : page;
    final uri = Uri.parse('${cfg.host}/api/v2/search/videoV2').replace(
      queryParameters: {
        'key': keyword,
        'category_id': '88',
        'page': '$p',
        'pageSize': '20',
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final list = decoded is Map ? decoded['data'] : null;
    final videos = <CmsVideo>[];
    if (list is List) {
      for (final item in list.whereType<Map>()) {
        final id = (item['id'] ?? '').toString().trim();
        final title = (item['title'] ?? '').toString().trim();
        if (id.isEmpty || title.isEmpty) continue;
        final poster = _resolveJianpianPoster(
          cfg.imgHost,
          (item['thumbnail'] ?? item['path'] ?? item['tvimg'] ?? '').toString(),
        );
        final mask = (item['mask'] ?? '').toString().trim();
        final score = (item['score'] ?? '').toString().trim();
        final desc = _stripHtml((item['description'] ?? '').toString());
        videos.add(CmsVideo(
          id: id,
          title: title,
          poster: poster,
          remarks: mask.isNotEmpty ? mask : score,
          description: desc,
          doubanScore: double.tryParse(score),
        ));
      }
    }
    return CmsListing(
      page: p,
      pageCount: videos.length >= 15 ? p + 1 : p,
      videos: videos,
    );
  }

  static Future<CmsVideo> _jianpianDetail(
    CmsSite site,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = await _resolveJianpianConfig(site, fetchText);
    final uri = Uri.parse('${cfg.host}/api/video/detailv2').replace(
      queryParameters: {'id': fallback.id},
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final data = decoded is Map ? decoded['data'] : null;
    if (data is! Map) return fallback;
    final lines = <CmsLine>[];
    final sources = data['source_list_source'];
    if (sources is List) {
      for (var i = 0; i < sources.length; i++) {
        final s = sources[i];
        if (s is! Map) continue;
        final lineName = (s['name'] ?? '线路 ${i + 1}').toString().trim();
        final eps = <CmsEpisode>[];
        final list = s['source_list'];
        if (list is List) {
          for (var j = 0; j < list.length; j++) {
            final ep = list[j];
            if (ep is! Map) continue;
            final epUrl = (ep['url'] ?? '').toString().trim();
            if (epUrl.isEmpty ||
                (!epUrl.startsWith('http://') && !epUrl.startsWith('https://'))) {
              continue;
            }
            final epName = (ep['source_name'] ?? ep['weight'] ?? '第${j + 1}集')
                .toString()
                .trim();
            eps.add(CmsEpisode(
              name: epName.isEmpty ? '第${j + 1}集' : epName,
              url: epUrl,
              headers: cfg.headers,
            ));
          }
        }
        if (eps.isNotEmpty) {
          lines.add(CmsLine(name: lineName, episodes: eps));
        }
      }
    }
    if (lines.isEmpty && data['m3u8_list'] is List) {
      final eps = <CmsEpisode>[];
      final m3u8s = data['m3u8_list'] as List;
      for (var j = 0; j < m3u8s.length; j++) {
        final ep = m3u8s[j];
        if (ep is! Map) continue;
        final epUrl = (ep['url'] ?? '').toString().trim();
        if (epUrl.startsWith('http://') || epUrl.startsWith('https://')) {
          eps.add(CmsEpisode(
            name: (ep['title'] ?? ep['source_name'] ?? '第${j + 1}集')
                .toString()
                .trim(),
            url: epUrl,
            headers: cfg.headers,
          ));
        }
      }
      if (eps.isNotEmpty) {
        lines.add(CmsLine(name: '默认线路', episodes: eps));
      }
    }
    final title = (data['title'] ?? '').toString().trim();
    final poster = _resolveJianpianPoster(
      cfg.imgHost,
      (data['thumbnail'] ?? data['tvimg'] ?? '').toString(),
    );
    final desc = _stripHtml((data['description'] ?? '').toString());
    final year = (data['year'] ?? '').toString().trim();
    final mask = (data['mask'] ?? '').toString().trim();
    final score = (data['score'] ?? '').toString().trim();
    return CmsVideo(
      id: fallback.id,
      title: title.isNotEmpty ? title : fallback.title,
      poster: poster.isNotEmpty ? poster : fallback.poster,
      remarks: mask.isNotEmpty ? mask : fallback.remarks,
      year: year.isNotEmpty ? year : fallback.year,
      area: fallback.area,
      actor: fallback.actor,
      description: desc.isNotEmpty ? desc : fallback.description,
      tag: fallback.tag,
      doubanScore: double.tryParse(score) ?? fallback.doubanScore,
      lines: lines,
    );
  }

  // ===========================================================================
  // 8. SP360 Engine (Configured catalog JSON API from `site.ext`)
  // ===========================================================================

  static const List<CmsCategory> _sp360Categories = [
    CmsCategory(id: '1', name: '电影'),
    CmsCategory(id: '2', name: '电视剧'),
    CmsCategory(id: '3', name: '综艺'),
    CmsCategory(id: '4', name: '动漫'),
  ];

  static ({
    Uri apiBase,
    Uri searchBase,
    Map<String, String> headers,
  }) _parseSp360Config(CmsSite site) {
    var apiStr = '';
    var searchStr = '';
    final ext = site.ext.trim();
    if (ext.startsWith('{')) {
      final obj = parseLenientJsonObject(ext);
      apiStr = (obj['api'] ?? obj['host'] ?? obj['url'] ?? '').toString().trim();
      searchStr = (obj['searchApi'] ?? obj['search'] ?? '').toString().trim();
    } else if (ext.startsWith('http://') || ext.startsWith('https://')) {
      apiStr = ext;
    }
    final apiUri = Uri.tryParse(apiStr);
    if (apiUri == null || !const {'http', 'https'}.contains(apiUri.scheme)) {
      throw const FormatException('SP360 缺少有效的配置地址');
    }
    final searchUri = Uri.tryParse(searchStr) ?? apiUri;
    return (
      apiBase: apiUri,
      searchBase: searchUri,
      headers: <String, String>{
        'User-Agent': _desktopUa,
        'Referer': '${apiUri.origin}/',
        'Accept': 'application/json, text/plain, */*',
        ...site.headers,
      },
    );
  }

  static String _normalizeSp360Poster(String raw) {
    final t = raw.trim();
    if (t.isEmpty) return '';
    if (t.startsWith('//')) return 'https:$t';
    return t;
  }

  static Future<(List<CmsCategory>, CmsListing)> _sp360Home(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final listing = await _sp360Category(site, '1', 1, fetchText);
    return (_sp360Categories, listing);
  }

  static Future<CmsListing> _sp360Category(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText, {
    CmsFilter? filter,
  }) async {
    final cfg = _parseSp360Config(site);
    final cat = categoryId.isEmpty ? '1' : categoryId;
    final p = page < 1 ? 1 : page;
    final uri = cfg.apiBase.resolve('/v1/filter/list').replace(
      queryParameters: {
        'catid': cat,
        'size': '24',
        'pageno': '$p',
        if (filter != null && filter.area != '全部' && filter.area.isNotEmpty)
          'area': filter.area,
        if (filter != null && filter.year != '全部' && filter.year.isNotEmpty)
          'year': filter.year,
        if (filter != null &&
            filter.genreLabel != '全部' &&
            filter.genreLabel.isNotEmpty)
          'cat': filter.genreLabel,
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final movies = decoded is Map && decoded['data'] is Map
        ? (decoded['data'] as Map)['movies']
        : null;
    final videos = <CmsVideo>[];
    if (movies is List) {
      for (final item in movies.whereType<Map>()) {
        final id = (item['id'] ?? '').toString().trim();
        final title = (item['title'] ?? '').toString().trim();
        if (id.isEmpty || title.isEmpty) continue;
        final poster = _normalizeSp360Poster(
          (item['cdncover'] ?? item['cover'] ?? '').toString(),
        );
        final score = (item['doubanscore'] ?? '').toString().trim();
        final upinfo = (item['upinfo'] ?? item['comment'] ?? '').toString().trim();
        final area = item['area'] is List
            ? (item['area'] as List).join('/')
            : (item['area'] ?? '').toString();
        final actor = item['actor'] is List
            ? (item['actor'] as List).take(5).join(' / ')
            : (item['actor'] ?? '').toString();
        videos.add(CmsVideo(
          id: '$cat\$$id',
          title: title,
          poster: poster,
          remarks: upinfo.isNotEmpty
              ? upinfo
              : (score.isNotEmpty ? '豆瓣 $score' : ''),
          year: (item['year'] ?? '').toString().trim(),
          area: area,
          actor: actor,
          description: _stripHtml((item['description'] ?? '').toString()),
          doubanScore: double.tryParse(score),
        ));
      }
    }
    return CmsListing(
      page: p,
      pageCount: videos.length >= 20 ? p + 1 : p,
      videos: videos,
    );
  }

  static Future<CmsListing> _sp360Search(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseSp360Config(site);
    final p = page < 1 ? 1 : page;
    final uri = cfg.searchBase.resolve('/index').replace(
      queryParameters: {
        'force_v': '1',
        'kw': keyword,
        'pageno': '$p',
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final rows = decoded is Map &&
            decoded['data'] is Map &&
            (decoded['data'] as Map)['longData'] is Map
        ? ((decoded['data'] as Map)['longData'] as Map)['rows']
        : null;
    final videos = <CmsVideo>[];
    if (rows is List) {
      for (final item in rows.whereType<Map>()) {
        final catId = (item['cat_id'] ?? '1').toString().trim();
        final enId = (item['en_id'] ?? item['id'] ?? '').toString().trim();
        final title = _stripHtml(
          (item['titleTxt'] ?? item['title'] ?? '').toString(),
        );
        if (enId.isEmpty || title.isEmpty) continue;
        final poster = _normalizeSp360Poster((item['cover'] ?? '').toString());
        final coverInfo = item['coverInfo'];
        final score = coverInfo is Map
            ? (coverInfo['score'] ?? '').toString().trim()
            : '';
        final remarks = coverInfo is Map
            ? (coverInfo['txt'] ?? coverInfo['quality'] ?? score)
                .toString()
                .trim()
            : '';
        videos.add(CmsVideo(
          id: '$catId\$$enId',
          title: title,
          poster: poster,
          remarks: remarks,
          year: (item['year'] ?? '').toString().trim(),
          description: _stripHtml((item['description'] ?? '').toString()),
          doubanScore: double.tryParse(score),
        ));
      }
    }
    return CmsListing(page: p, pageCount: 1, videos: videos);
  }

  static Future<CmsVideo> _sp360Detail(
    CmsSite site,
    CmsVideo fallback,
    CspHttpTextFetcher fetchText,
  ) async {
    final cfg = _parseSp360Config(site);
    final parts = fallback.id.split(r'$');
    final cat = parts.length >= 2 ? parts.first : '1';
    final id = parts.length >= 2 ? parts.sublist(1).join(r'$') : fallback.id;
    final uri = cfg.apiBase.resolve('/v1/detail').replace(
      queryParameters: {
        'cat': cat,
        'id': id,
      },
    );
    final raw = await fetchText(uri.toString(), headers: cfg.headers);
    final decoded = jsonDecode(raw);
    final data = decoded is Map ? decoded['data'] : null;
    if (data is! Map) return fallback;
    final lines = <CmsLine>[];
    final epDetail = data['allepidetail'];
    if (epDetail is Map && epDetail.isNotEmpty) {
      for (final entry in epDetail.entries) {
        final eps = <CmsEpisode>[];
        if (entry.value is List) {
          for (var j = 0; j < (entry.value as List).length; j++) {
            final ep = (entry.value as List)[j];
            if (ep is! Map) continue;
            final epUrl = (ep['url'] ?? '').toString().trim();
            if (epUrl.isEmpty) continue;
            final epNum = (ep['playlink_num'] ?? '${j + 1}').toString().trim();
            eps.add(CmsEpisode(name: '第$epNum集', url: epUrl));
          }
        }
        if (eps.isNotEmpty) {
          lines.add(CmsLine(name: entry.key.toString(), episodes: eps));
        }
      }
    }
    if (lines.isEmpty && data['playlinksdetail'] is Map) {
      final playLinks = data['playlinksdetail'] as Map;
      for (final entry in playLinks.entries) {
        if (entry.value is! Map) continue;
        final url = ((entry.value as Map)['default_url'] ?? '').toString().trim();
        if (url.isEmpty) continue;
        lines.add(CmsLine(
          name: entry.key.toString(),
          episodes: [CmsEpisode(name: '正片', url: url)],
        ));
      }
    }
    final title = (data['title'] ?? '').toString().trim();
    final poster = _normalizeSp360Poster(
      (data['cdncover'] ?? data['cover'] ?? '').toString(),
    );
    final desc = _stripHtml((data['description'] ?? '').toString());
    return CmsVideo(
      id: fallback.id,
      title: title.isNotEmpty ? title : fallback.title,
      poster: poster.isNotEmpty ? poster : fallback.poster,
      remarks: fallback.remarks,
      year: (data['pubdate'] ?? '').toString().trim().isNotEmpty
          ? (data['pubdate'] ?? '').toString().trim()
          : fallback.year,
      area: fallback.area,
      actor: fallback.actor,
      description: desc.isNotEmpty ? desc : fallback.description,
      tag: fallback.tag,
      lines: lines,
    );
  }

  // ===========================================================================
  // 9. Cloud Share-List Engine (`csp_QuarkShare` / `csp_AliShare` / `csp_UCShare`)
  // ===========================================================================

  static final Map<String, List<({String category, String title, String shareUrl})>>
      _shareListCache = {};

  static String? _extractShareListUrl(String ext) {
    final trimmed = ext.trim();
    if (trimmed.isEmpty) return null;
    for (final part in trimmed.split(r'$$$')) {
      final p = part.trim();
      if (!p.startsWith('http://') && !p.startsWith('https://')) continue;
      final lower = p.toLowerCase().split('?').first;
      if (RegExp(r'(?:^|/)(?:tokenm?|peizhi|wexfnwconfig|config_center)\.(?:json|txt)$')
          .hasMatch(lower)) {
        continue;
      }
      return p;
    }
    return null;
  }

  static String _shareUrlFromId(CmsSite site, String token) {
    final t = token.trim();
    if (t.startsWith('http://') || t.startsWith('https://')) return t;
    final api = site.api.trim().toLowerCase();
    if (api == 'csp_quarkshare') return 'https://pan.quark.cn/s/$t';
    if (api == 'csp_ucshare') return 'https://drive.uc.cn/s/$t';
    if (api == 'csp_baidushare') return 'https://pan.baidu.com/s/$t';
    return 'https://www.alipan.com/s/$t';
  }

  static const int _maxShareListEntries = 5000;

  static Future<List<({String category, String title, String shareUrl})>>
      _loadShareList(CmsSite site, CspHttpTextFetcher fetchText) async {
    final key = _cacheKey(site);
    final cached = _shareListCache[key];
    if (cached != null) return cached;
    final url = _extractShareListUrl(site.ext);
    if (url == null) throw const FormatException('缺少分享清单地址');
    final raw = await fetchText(url, headers: site.headers);
    final entries = <({String category, String title, String shareUrl})>[];
    var currentCategory = '精选分享';
    for (final rawLine in const LineSplitter().convert(raw)) {
      if (entries.length >= _maxShareListEntries) break;
      final line = rawLine.trim();
      if (line.isEmpty || line.startsWith('#') || line.startsWith('//')) {
        continue;
      }
      if (line.contains(',#genre#')) {
        final cat = line.split(',#genre#').first.trim();
        if (cat.isNotEmpty) currentCategory = cat;
        continue;
      }
      // Generic `Title,<shareUrl>` or `Title$<shareUrl>` lines.
      if (line.contains('http://') || line.contains('https://')) {
        final commaIdx = line.indexOf(',http');
        final dollarIdx = line.indexOf(r'$http');
        if (commaIdx > 0) {
          final title = line.substring(0, commaIdx).trim();
          final share = line.substring(commaIdx + 1).trim();
          if (title.isNotEmpty && share.isNotEmpty) {
            entries.add((category: currentCategory, title: title, shareUrl: share));
          }
          continue;
        }
        if (dollarIdx > 0) {
          final title = line.substring(0, dollarIdx).trim();
          final share = line.substring(dollarIdx + 1).trim();
          if (title.isNotEmpty && share.isNotEmpty) {
            entries.add((category: currentCategory, title: title, shareUrl: share));
          }
          continue;
        }
      }
      // PG / GaoTianLiuYun format: `<shareId> <category>|<title>`
      final wsMatch = RegExp(r'^(\S+)\s+(.+)$').firstMatch(line);
      if (wsMatch == null) continue;
      final token = wsMatch.group(1)!.trim();
      if (token.toLowerCase() == 'self') continue;
      final rest = wsMatch.group(2)!.trim();
      var category = currentCategory;
      var title = rest;
      final pipeIdx = rest.indexOf('|');
      if (pipeIdx > 0) {
        category = rest.substring(0, pipeIdx).trim();
        title = rest.substring(pipeIdx + 1).trim().replaceAll('|', ' · ');
      }
      if (title.isEmpty) continue;
      entries.add((
        category: category.isEmpty ? currentCategory : category,
        title: title,
        shareUrl: _shareUrlFromId(site, token),
      ));
    }
    if (_shareListCache.length >= 24) {
      _shareListCache.remove(_shareListCache.keys.first);
    }
    _shareListCache[key] = entries;
    return entries;
  }

  static CmsVideo _shareEntryToVideo(
    ({String category, String title, String shareUrl}) entry,
  ) {
    return CmsVideo(
      id: entry.shareUrl,
      title: entry.title,
      remarks: entry.category,
      tag: entry.category,
      lines: [
        CmsLine(
          name: '云盘分享',
          episodes: [
            CmsEpisode(
              name: entry.title,
              url: 'mmshare://${entry.shareUrl}',
            ),
          ],
        ),
      ],
    );
  }

  static Future<(List<CmsCategory>, CmsListing)> _shareListHome(
    CmsSite site,
    CspHttpTextFetcher fetchText,
  ) async {
    final entries = await _loadShareList(site, fetchText);
    final seenCats = <String>{};
    final cats = <CmsCategory>[];
    for (final e in entries) {
      if (seenCats.add(e.category)) {
        cats.add(CmsCategory(id: e.category, name: e.category));
      }
    }
    if (cats.isEmpty) {
      return (const <CmsCategory>[], const CmsListing());
    }
    final first = await _shareListCategory(site, cats.first.id, 1, fetchText);
    return (cats, first);
  }

  static Future<CmsListing> _shareListCategory(
    CmsSite site,
    String categoryId,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final entries = await _loadShareList(site, fetchText);
    final filtered = categoryId.isEmpty
        ? entries
        : entries.where((e) => e.category == categoryId).toList(growable: false);
    const pageSize = 30;
    final p = page < 1 ? 1 : page;
    final totalPages = (filtered.length / pageSize).ceil().clamp(1, 999);
    final start = (p - 1) * pageSize;
    if (start >= filtered.length) {
      return CmsListing(page: p, pageCount: totalPages, videos: const []);
    }
    final slice = filtered.sublist(
      start,
      (start + pageSize).clamp(0, filtered.length),
    );
    return CmsListing(
      page: p,
      pageCount: totalPages,
      videos: slice.map(_shareEntryToVideo).toList(growable: false),
    );
  }

  static Future<CmsListing> _shareListSearch(
    CmsSite site,
    String keyword,
    int page,
    CspHttpTextFetcher fetchText,
  ) async {
    final entries = await _loadShareList(site, fetchText);
    final kw = keyword.toLowerCase();
    final matched = entries
        .where((e) =>
            e.title.toLowerCase().contains(kw) ||
            e.category.toLowerCase().contains(kw))
        .take(40)
        .map(_shareEntryToVideo)
        .toList(growable: false);
    return CmsListing(page: 1, pageCount: 1, videos: matched);
  }

  static Future<CmsVideo> _shareListDetail(
    CmsSite site,
    CmsVideo fallback,
  ) async {
    if (fallback.lines.isNotEmpty) return fallback;
    final shareUrl = _shareUrlFromId(site, fallback.id);
    return CmsVideo(
      id: fallback.id,
      title: fallback.title,
      poster: fallback.poster,
      remarks: fallback.remarks,
      year: fallback.year,
      area: fallback.area,
      actor: fallback.actor,
      description: fallback.description,
      tag: fallback.tag,
      lines: [
        CmsLine(
          name: '云盘分享',
          episodes: [
            CmsEpisode(
              name: fallback.title.isEmpty ? '查看分享' : fallback.title,
              url: 'mmshare://$shareUrl',
            ),
          ],
        ),
      ],
    );
  }
}
