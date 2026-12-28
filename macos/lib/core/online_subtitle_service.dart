// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:http/http.dart' as http;

import 'series_scraper.dart';

/// Online subtitle search, download, ZIP extraction, encoding normalization,
/// and staging service supporting Assrt (射手网) and OpenSubtitles REST v1
/// using strictly user-supplied tokens (zero built-in credentials).
class OnlineSubtitleService {
  OnlineSubtitleService._();

  static const int maxSubtitleBytes = 6 * 1024 * 1024;
  static const int _maxZipEntriesScanned = 512;
  static const int _maxZipCandidatesTried = 6;
  static const int maxFilenameUtf8Bytes = 255;
  static const String originalSubtitleCacheDir = 'online_subs_v1';
  static const String privateSubtitleCacheDir = 'online_subs_private_v1';

  static Future<void> clearPrivateSubtitleCache(Directory cacheDir) async {
    final dir = Directory(
      '${cacheDir.path}${Platform.pathSeparator}$privateSubtitleCacheDir',
    );
    try {
      if (await dir.exists()) {
        await dir.delete(recursive: true);
      }
    } catch (_) {}
  }

  static const String _userAgent =
      'MarcoMovie/1.0 (macOS; https://github.com/Pilipala9919/MarcoMovie)';

  static final RegExp _extraModifierBracketsRe = RegExp(
    r'\s*[\[【(（][^\]】)）]*(?:4k|8k|2160p|1080p|720p|hdr|dv|杜比|臻彩|原盘|蓝光|高码|修复|未删减|加长|导剪|导演剪辑|国粤|双语|国语|粤语|中字|台配|日配|沪语|高清|超清|抢先|完整版|全集|合集|更新|完结|夸克|阿里|百度|迅雷|115|uc|web-?dl|remux|hevc|x265|x264)[^\]】)）]*[\]】)）]',
    caseSensitive: false,
  );

  static final RegExp _trailingModifiersRe = RegExp(
    r'(?:[\s·•\-_/:：]+(?:未删减版?|加长版|导演剪辑版|导剪版|修复版|蓝光原盘|原盘|蓝光|杜比视界|臻彩|高码率?|国粤双语|双语版?|国语版?|粤语版?|台配版?|日配版?|沪语版?|完整版|抢先版|纯享版|高清版?|超清版?|全\d+集|更新至\d+集?|4k|8k|2160p|1080p|720p|hdr10?\+?|dv|hd|bd|tc|ts))+\s*$',
    caseSensitive: false,
  );

  static final RegExp _srtCueArrowRe = RegExp(
    r'^[ \t]*(\d{1,2}:\d{2}:\d{2})([,.])(\d{1,3})[ \t]*-->[ \t]*(\d{1,2}:\d{2}:\d{2})([,.])(\d{1,3})',
    multiLine: true,
  );

  static final RegExp _vttShortCueArrowRe = RegExp(
    r'^[ \t]*(\d{2}:\d{2})([,.])(\d{1,3})[ \t]*-->[ \t]*(\d{2}:\d{2})([,.])(\d{1,3})',
    multiLine: true,
  );

  static final RegExp _assDialogueRe = RegExp(
    r'^\s*(?:Dialogue|Format)\s*:',
    caseSensitive: false,
    multiLine: true,
  );

  /// Computes a clean default search query for pre-filling the online subtitle
  /// search field, stripping quality/edition/language tags while keeping core title.
  static String defaultOnlineSubtitleQuery(String rawTitle) {
    final cleaned = SeriesScraper.cleanSearchTitle(rawTitle);
    var stripped = cleaned.replaceAll(_extraModifierBracketsRe, ' ');
    stripped = stripped.replaceAll(_trailingModifiersRe, '');
    stripped = stripped.replaceAll(RegExp(r'\s+'), ' ').trim();
    return stripped.isNotEmpty ? stripped : cleaned;
  }

  /// Gently normalizes a manually edited query while preserving user-typed
  /// years, English titles, or `S01E01` season/episode markers.
  static String normalizeManualSubtitleQuery(String rawInput) {
    var norm = rawInput
        .replaceAll(RegExp(r'[\r\n\t]+'), ' ')
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
    if (norm.length > 120) {
      norm = norm.substring(0, 120).trim();
    }
    return norm;
  }

  static String resolveQuery(String rawQuery, {required bool manualQuery}) =>
      manualQuery
          ? normalizeManualSubtitleQuery(rawQuery)
          : defaultOnlineSubtitleQuery(rawQuery);

  /// Searches configured Assrt and/or OpenSubtitles REST APIs in parallel.
  static Future<OnlineSubtitleSearchResult> search({
    required String query,
    bool manualQuery = false,
    String assrtToken = '',
    String openSubtitlesApiKey = '',
    http.Client? client,
  }) async {
    final q = resolveQuery(query, manualQuery: manualQuery);
    final cleanAssrt = assrtToken.trim();
    final cleanOs = openSubtitlesApiKey.trim();
    final providers = <String>[
      if (cleanAssrt.isNotEmpty) 'assrt',
      if (cleanOs.isNotEmpty) 'opensubtitles',
    ];
    if (providers.isEmpty) {
      return OnlineSubtitleSearchResult(
        query: q,
        candidates: const <OnlineSubtitleCandidate>[],
        configuredProviders: providers,
        message: '请先在「设置 → 播放与渲染」填写射手网 (Assrt) Token 或 OpenSubtitles API Key',
      );
    }
    if (q.isEmpty) {
      return OnlineSubtitleSearchResult(
        query: q,
        candidates: const <OnlineSubtitleCandidate>[],
        configuredProviders: providers,
        message: '请输入剧名或关键词后再搜索',
      );
    }

    final ownedClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final results = await Future.wait<List<OnlineSubtitleCandidate>>([
        if (cleanAssrt.isNotEmpty)
          _searchAssrt(httpClient, q, cleanAssrt)
        else
          Future.value(const <OnlineSubtitleCandidate>[]),
        if (cleanOs.isNotEmpty)
          _searchOpenSubtitles(httpClient, q, cleanOs)
        else
          Future.value(const <OnlineSubtitleCandidate>[]),
      ]);
      final merged = <OnlineSubtitleCandidate>[
        ...results[0],
        ...results[1],
      ];
      return OnlineSubtitleSearchResult(
        query: q,
        candidates: merged,
        configuredProviders: providers,
        message: merged.isEmpty ? '未找到「$q」相关字幕，可尝试更换英文名或精简关键词' : '',
      );
    } finally {
      if (ownedClient) httpClient.close();
    }
  }

  static Future<List<OnlineSubtitleCandidate>> _searchAssrt(
    http.Client client,
    String query,
    String token,
  ) async {
    try {
      final uri = Uri.parse(
        'https://api.assrt.net/v1/sub/search'
        '?token=${Uri.encodeQueryComponent(token)}'
        '&q=${Uri.encodeQueryComponent(query)}'
        '&cnt=15&no_muxer=1',
      );
      final resp = await client.get(
        uri,
        headers: const <String, String>{
          'User-Agent': _userAgent,
          'Accept': 'application/json',
        },
      ).timeout(const Duration(seconds: 12));
      if (resp.statusCode < 200 || resp.statusCode >= 300) return const [];
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes, allowMalformed: true));
      if (decoded is! Map) return const [];
      final subObj = decoded['sub'];
      final subs = subObj is Map ? subObj['subs'] : null;
      if (subs is! List) return const [];
      final out = <OnlineSubtitleCandidate>[];
      for (final item in subs.whereType<Map>()) {
        final id = (item['id'] ?? '').toString().trim();
        if (id.isEmpty || id == '0') continue;
        final nativeName = (item['native_name'] ?? '').toString().trim();
        final videoName = (item['videoname'] ?? '').toString().trim();
        final name = nativeName.isNotEmpty
            ? nativeName
            : (videoName.isNotEmpty ? videoName : query);
        final fmt = (item['subtype'] ?? 'SRT').toString().trim();
        final langObj = item['lang'];
        final lang = langObj is Map
            ? (langObj['desc'] ?? '中文').toString().trim()
            : '简繁双语';
        out.add(OnlineSubtitleCandidate(
          provider: 'assrt',
          id: id,
          title: name,
          language: lang.isEmpty ? '中文' : lang,
          format: fmt.isEmpty ? 'SRT' : fmt.toUpperCase(),
        ));
      }
      return out;
    } catch (_) {
      return const [];
    }
  }

  static Future<List<OnlineSubtitleCandidate>> _searchOpenSubtitles(
    http.Client client,
    String query,
    String apiKey,
  ) async {
    try {
      final uri = Uri.parse(
        'https://api.opensubtitles.com/api/v1/subtitles'
        '?query=${Uri.encodeQueryComponent(query)}'
        '&languages=zh-cn,zh-tw,en',
      );
      final resp = await client.get(
        uri,
        headers: <String, String>{
          'Api-Key': apiKey,
          'User-Agent': _userAgent,
          'Accept': 'application/json',
        },
      ).timeout(const Duration(seconds: 12));
      if (resp.statusCode < 200 || resp.statusCode >= 300) return const [];
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes, allowMalformed: true));
      if (decoded is! Map) return const [];
      final data = decoded['data'];
      if (data is! List) return const [];
      final out = <OnlineSubtitleCandidate>[];
      for (final row in data.whereType<Map>().take(15)) {
        final attr = row['attributes'];
        if (attr is! Map) continue;
        final files = attr['files'];
        if (files is! List || files.isEmpty) continue;
        final firstFile = files.first;
        if (firstFile is! Map) continue;
        final fileId = (firstFile['file_id'] ?? '').toString().trim();
        if (fileId.isEmpty || fileId == '0') continue;
        final release = (attr['release'] ?? '').toString().trim();
        final fileName = (firstFile['file_name'] ?? '').toString().trim();
        final title = release.isNotEmpty
            ? release
            : (fileName.isNotEmpty ? fileName : query);
        final lang = (attr['language'] ?? 'zh').toString().trim();
        final ext = _extractExtension(fileName);
        out.add(OnlineSubtitleCandidate(
          provider: 'opensubtitles',
          id: fileId,
          title: title,
          language: lang.isEmpty ? 'zh' : lang,
          format: ext.isNotEmpty ? ext.toUpperCase() : 'SRT',
        ));
      }
      return out;
    } catch (_) {
      return const [];
    }
  }

  /// Resolves download URL for [candidate], downloads bytes (<= 6MB), extracts
  /// ZIP / normalizes encoding & cue syntax, and stages to [cacheDir].
  static Future<StagedOnlineSubtitle> downloadAndStage({
    required OnlineSubtitleCandidate candidate,
    required Directory cacheDir,
    String assrtToken = '',
    String openSubtitlesApiKey = '',
    bool privateSession = false,
    http.Client? client,
  }) async {
    final ownedClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      String downloadUrl = '';
      String fileName = 'subtitle_${candidate.id}.srt';

      if (candidate.provider == 'assrt') {
        final token = assrtToken.trim();
        if (token.isEmpty) {
          throw const FormatException('未配置射手网 (Assrt) Token');
        }
        final detailUri = Uri.parse(
          'https://api.assrt.net/v1/sub/detail'
          '?token=${Uri.encodeQueryComponent(token)}'
          '&id=${Uri.encodeQueryComponent(candidate.id)}',
        );
        final detailResp = await httpClient.get(
          detailUri,
          headers: const <String, String>{
            'User-Agent': _userAgent,
            'Accept': 'application/json',
          },
        ).timeout(const Duration(seconds: 12));
        if (detailResp.statusCode < 200 || detailResp.statusCode >= 300) {
          throw HttpException('射手网详情请求失败 (HTTP ${detailResp.statusCode})');
        }
        final decoded =
            jsonDecode(utf8.decode(detailResp.bodyBytes, allowMalformed: true));
        final subs = decoded is Map && decoded['sub'] is Map
            ? (decoded['sub'] as Map)['subs']
            : null;
        if (subs is List && subs.isNotEmpty && subs.first is Map) {
          final first = subs.first as Map;
          final fileList = first['filelist'];
          if (fileList is List && fileList.isNotEmpty) {
            int bestScore = -999;
            for (final f in fileList.whereType<Map>()) {
              final fn = (f['f'] ?? '').toString().trim();
              final url = (f['url'] ?? '').toString().trim();
              if (url.isEmpty) continue;
              final score = scoreSubtitleFileName(fn);
              if (score > bestScore) {
                bestScore = score;
                downloadUrl = url;
                if (fn.isNotEmpty) fileName = fn;
              }
            }
          }
          if (downloadUrl.isEmpty) {
            downloadUrl = (first['url'] ?? '').toString().trim();
            final fn = (first['filename'] ?? '').toString().trim();
            if (fn.isNotEmpty) fileName = fn;
          }
        }
      } else if (candidate.provider == 'opensubtitles') {
        final osKey = openSubtitlesApiKey.trim();
        if (osKey.isEmpty) {
          throw const FormatException('未配置 OpenSubtitles API Key');
        }
        final fileIdInt = int.tryParse(candidate.id);
        if (fileIdInt == null || fileIdInt <= 0) {
          throw const FormatException('无效的 OpenSubtitles 文件 ID');
        }
        final dlResp = await httpClient
            .post(
              Uri.parse('https://api.opensubtitles.com/api/v1/download'),
              headers: <String, String>{
                'Api-Key': osKey,
                'Content-Type': 'application/json',
                'Accept': 'application/json',
                'User-Agent': _userAgent,
              },
              body: jsonEncode(<String, dynamic>{'file_id': fileIdInt}),
            )
            .timeout(const Duration(seconds: 15));
        if (dlResp.statusCode < 200 || dlResp.statusCode >= 300) {
          throw HttpException(
            'OpenSubtitles 下载链接获取失败 (HTTP ${dlResp.statusCode})',
          );
        }
        final decoded =
            jsonDecode(utf8.decode(dlResp.bodyBytes, allowMalformed: true));
        if (decoded is Map) {
          downloadUrl = (decoded['link'] ?? '').toString().trim();
          final fn = (decoded['file_name'] ?? '').toString().trim();
          if (fn.isNotEmpty) fileName = fn;
        }
      } else {
        throw FormatException('不支持的字幕源：${candidate.provider}');
      }

      if (downloadUrl.isEmpty) {
        throw const HttpException('未获取到可用的直链字幕文件');
      }

      final downloadUri = validateSubtitleDownloadUri(downloadUrl);
      final bytes = await _downloadBytesBounded(httpClient, downloadUri);
      return await stageSubtitleBytes(
        cacheDir: cacheDir,
        rawBytes: bytes,
        fileName: fileName,
        candidate: candidate,
        privateSession: privateSession,
      );
    } finally {
      if (ownedClient) httpClient.close();
    }
  }

  /// Validates that an online subtitle direct-download URL uses public HTTP(S)
  /// without embedded credentials or loopback/private network targets.
  static Uri validateSubtitleDownloadUri(String rawUrl) {
    final uri = Uri.tryParse(rawUrl.trim());
    if (uri == null ||
        (uri.scheme != 'https' && uri.scheme != 'http') ||
        !uri.hasAuthority ||
        uri.host.trim().isEmpty ||
        uri.userInfo.isNotEmpty) {
      throw const FormatException('不安全或无效的字幕下载地址');
    }
    final cleanHost = uri.host
        .trim()
        .toLowerCase()
        .replaceAll('[', '')
        .replaceAll(']', '');
    if (cleanHost == 'localhost' ||
        cleanHost.endsWith('.localhost') ||
        cleanHost.endsWith('.local') ||
        cleanHost == '0.0.0.0') {
      throw const FormatException('禁止从本地或内网地址下载在线字幕');
    }
    final ip = InternetAddress.tryParse(cleanHost);
    if (ip != null) {
      if (ip.isLoopback || ip.isLinkLocal || ip.isMulticast) {
        throw const FormatException('禁止从本地或内网地址下载在线字幕');
      }
      final raw = ip.rawAddress;
      if (ip.type == InternetAddressType.IPv4 && raw.length == 4) {
        final b0 = raw[0];
        final b1 = raw[1];
        if (b0 == 0 ||
            b0 == 10 ||
            b0 == 127 ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 172 && b1 >= 16 && b1 <= 31) ||
            (b0 == 192 && b1 == 168)) {
          throw const FormatException('禁止从本地或内网地址下载在线字幕');
        }
      } else if (ip.type == InternetAddressType.IPv6 && raw.length == 16) {
        if ((raw[0] & 0xFE) == 0xFC) {
          throw const FormatException('禁止从本地或内网地址下载在线字幕');
        }
      }
    }
    return uri;
  }

  static Future<Uint8List> _downloadBytesBounded(
    http.Client httpClient,
    Uri downloadUri,
  ) async {
    final req = http.Request('GET', downloadUri)
      ..headers['User-Agent'] = _userAgent;
    final streamed =
        await httpClient.send(req).timeout(const Duration(seconds: 20));
    if (streamed.statusCode < 200 || streamed.statusCode >= 300) {
      throw HttpException('字幕文件下载失败 (HTTP ${streamed.statusCode})');
    }
    final declaredLen = streamed.contentLength;
    if (declaredLen != null && declaredLen > maxSubtitleBytes) {
      throw const FormatException('字幕文件超过 6MB 上限，无法在线加载');
    }
    final builder = BytesBuilder(copy: false);
    var total = 0;
    await for (final chunk
        in streamed.stream.timeout(const Duration(seconds: 20))) {
      total += chunk.length;
      if (total > maxSubtitleBytes) {
        throw const FormatException('字幕文件超过 6MB 上限，无法在线加载');
      }
      builder.add(chunk);
    }
    return builder.takeBytes();
  }

  /// Stages raw subtitle bytes (including ZIP archives) into a clean UTF-8
  /// file under `<cacheDir>/online_subs_v1/` with bounded filename length.
  static Future<StagedOnlineSubtitle> stageSubtitleBytes({
    required Directory cacheDir,
    required Uint8List rawBytes,
    required String fileName,
    OnlineSubtitleCandidate? candidate,
    bool privateSession = false,
  }) async {
    if (rawBytes.isEmpty) {
      throw const FormatException('字幕文件内容为空');
    }
    if (rawBytes.length > maxSubtitleBytes) {
      throw const FormatException('字幕文件超过 6MB 上限');
    }
    final hintName = fileName.trim().isNotEmpty
        ? fileName.trim()
        : (candidate?.title.trim() ?? 'subtitle.srt');

    if (_isZipArchive(rawBytes, hintName)) {
      return _stageBestFromZip(
        cacheDir: cacheDir,
        zipBytes: rawBytes,
        candidate: candidate,
        privateSession: privateSession,
      );
    }
    if (_isUnsupportedArchive(rawBytes, hintName)) {
      throw const FormatException(
        '暂不支持 RAR / 7Z 压缩包，请选择其他 SRT / ASS / VTT / ZIP 字幕',
      );
    }
    return _stageSingleSubtitle(
      cacheDir: cacheDir,
      rawBytes: rawBytes,
      rawFileName: hintName,
      candidate: candidate,
      privateSession: privateSession,
    );
  }

  static Future<StagedOnlineSubtitle> _stageBestFromZip({
    required Directory cacheDir,
    required Uint8List zipBytes,
    OnlineSubtitleCandidate? candidate,
    bool privateSession = false,
  }) async {
    final Archive archive;
    try {
      archive = ZipDecoder().decodeBytes(zipBytes);
    } on Object {
      throw const FormatException('无效或已损坏的 ZIP 字幕压缩包');
    }
    final entries = <({ArchiveFile file, String baseName, int score})>[];
    var scanned = 0;
    for (final file in archive.files) {
      if (++scanned > _maxZipEntriesScanned) break;
      if (!file.isFile) continue;
      final normalizedPath = file.name.replaceAll('\\', '/');
      if (normalizedPath.startsWith('__MACOSX/') ||
          normalizedPath.contains('/__MACOSX/')) {
        continue;
      }
      final base = normalizedPath.split('/').last.trim();
      if (base.isEmpty || base.startsWith('._')) continue;
      if (!_hasSubtitleExtension(base)) continue;
      if (file.size <= 0 || file.size > maxSubtitleBytes) continue;
      entries.add((
        file: file,
        baseName: base,
        score: scoreSubtitleFileName(base),
      ));
    }
    if (entries.isEmpty) {
      throw const FormatException('ZIP 压缩包内未找到有效的 SRT / ASS / VTT 字幕文件');
    }
    entries.sort((a, b) => b.score.compareTo(a.score));

    Object? lastError;
    var totalInflatedBytes = 0;
    for (final item in entries.take(_maxZipCandidatesTried)) {
      try {
        final bytes = item.file.content;
        totalInflatedBytes += bytes.length;
        if (bytes.length > maxSubtitleBytes ||
            totalInflatedBytes > maxSubtitleBytes * 2) {
          throw const FormatException('ZIP 字幕解压后超过安全大小上限');
        }
        return await _stageSingleSubtitle(
          cacheDir: cacheDir,
          rawBytes: bytes,
          rawFileName: item.baseName,
          candidate: candidate,
          privateSession: privateSession,
        );
      } catch (e) {
        lastError = e;
      }
    }
    throw lastError ?? const FormatException('ZIP 压缩包中的字幕均无法解析');
  }

  static Future<StagedOnlineSubtitle> _stageSingleSubtitle({
    required Directory cacheDir,
    required Uint8List rawBytes,
    required String rawFileName,
    OnlineSubtitleCandidate? candidate,
    bool privateSession = false,
  }) async {
    if (rawBytes.isEmpty || rawBytes.length > maxSubtitleBytes) {
      throw const FormatException('字幕文件大小无效');
    }
    if (_isObviousNonSubtitleBinary(rawBytes)) {
      throw const FormatException('下载内容不是有效的字幕文件');
    }

    final decoded = _decodeSubtitleText(rawBytes);
    final ext = _detectSubtitleFormat(rawFileName, decoded);
    if (ext == null) {
      throw const FormatException('未识别为有效的 SRT / ASS / SSA / VTT 字幕格式');
    }

    var normalizedText = decoded.text;
    if (decoded.needsUtf8Rewrite) {
      if (ext == 'srt') {
        normalizedText = _normalizeSrtText(normalizedText);
      } else if (ext == 'vtt') {
        normalizedText = _normalizeVttText(normalizedText);
      }
    }

    final subDirName =
        privateSession ? privateSubtitleCacheDir : originalSubtitleCacheDir;
    final subDir = Directory(
      '${cacheDir.path}${Platform.pathSeparator}$subDirName',
    );
    if (!await subDir.exists()) {
      await subDir.create(recursive: true);
    }

    final prefix = _buildCandidatePrefix(candidate, rawFileName);
    final safeName = privateSession
        ? '$prefix.$ext'
        : _buildBoundedFileName(prefix, rawFileName, ext);
    final outFile = File('${subDir.path}${Platform.pathSeparator}$safeName');

    // If decoded cleanly as UTF-8 / UTF-16, write clean UTF-8; if legacy GBK/Big5
    // bytes were passed through verbatim, keep original bytes so libmpv's
    // uchardet (`sub-codepage=auto`) renders Chinese without mojibake.
    final outBytes = decoded.preserveRawBytes
        ? rawBytes
        : Uint8List.fromList(utf8.encode(normalizedText));
    await outFile.writeAsBytes(outBytes, flush: true);

    final displayName = (candidate?.title.trim().isNotEmpty ?? false)
        ? candidate!.title.trim()
        : rawFileName;
    return StagedOnlineSubtitle(
      filePath: outFile.path,
      displayName: displayName,
      formatExt: ext,
    );
  }

  /// Scores subtitle filenames inside a ZIP or Assrt filelist: prefers
  /// Simplified Chinese / bilingual ASS & SRT over Traditional / English.
  static int scoreSubtitleFileName(String name) {
    final lower = name.toLowerCase();
    if (!_hasSubtitleExtension(lower)) return -1000;
    var score = 0;
    if (lower.endsWith('.ass') || lower.endsWith('.ssa')) {
      score += 30;
    } else if (lower.endsWith('.srt')) {
      score += 25;
    } else if (lower.endsWith('.vtt')) {
      score += 15;
    }
    if (lower.contains('chs') ||
        lower.contains('sc') ||
        lower.contains('zh-cn') ||
        lower.contains('zh_cn') ||
        lower.contains('简') ||
        lower.contains('gb')) {
      score += 40;
    }
    if (lower.contains('双语') ||
        lower.contains('bilingual') ||
        lower.contains('chs&eng') ||
        lower.contains('chs_eng') ||
        lower.contains('scjp') ||
        lower.contains('chsjp')) {
      score += 20;
    }
    if (lower.contains('cht') ||
        lower.contains('tc') ||
        lower.contains('big5') ||
        lower.contains('繁')) {
      score += 10;
    }
    if (lower.contains('eng') &&
        !lower.contains('chs') &&
        !lower.contains('简') &&
        !lower.contains('双语')) {
      score -= 10;
    }
    return score;
  }

  static bool _hasSubtitleExtension(String name) {
    final ext = _extractExtension(name);
    return ext == 'srt' || ext == 'ass' || ext == 'ssa' || ext == 'vtt';
  }

  static String _extractExtension(String name) {
    final lower = name.trim().toLowerCase();
    final dot = lower.lastIndexOf('.');
    if (dot <= 0 || dot >= lower.length - 1) return '';
    return lower.substring(dot + 1);
  }

  static bool _isZipArchive(Uint8List b, String fileName) {
    if (b.length >= 4 &&
        b[0] == 0x50 &&
        b[1] == 0x4B &&
        (b[2] == 0x03 || b[2] == 0x05 || b[2] == 0x07)) {
      return true;
    }
    return fileName.toLowerCase().endsWith('.zip');
  }

  static bool _isUnsupportedArchive(Uint8List b, String fileName) {
    final lower = fileName.toLowerCase();
    if (lower.endsWith('.rar') || lower.endsWith('.7z')) return true;
    // Rar!
    if (b.length >= 4 &&
        b[0] == 0x52 &&
        b[1] == 0x61 &&
        b[2] == 0x72 &&
        b[3] == 0x21) {
      return true;
    }
    // 7z
    if (b.length >= 6 &&
        b[0] == 0x37 &&
        b[1] == 0x7A &&
        b[2] == 0xBC &&
        b[3] == 0xAF &&
        b[4] == 0x27 &&
        b[5] == 0x1C) {
      return true;
    }
    return false;
  }

  static bool _isObviousNonSubtitleBinary(Uint8List b) {
    if (b.length < 4) return true;
    // PNG / JPEG / GIF / PDF / ELF / Mach-O / HTML error page
    if (b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) return true;
    if (b[0] == 0xFF && b[1] == 0xD8) return true;
    if (b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46) return true;
    if (b[0] == 0x25 && b[1] == 0x50 && b[2] == 0x44 && b[3] == 0x46) return true;
    return false;
  }

  static ({String text, bool needsUtf8Rewrite, bool preserveRawBytes})
      _decodeSubtitleText(Uint8List bytes) {
    // 1. UTF-8 BOM
    if (bytes.length >= 3 &&
        bytes[0] == 0xEF &&
        bytes[1] == 0xBB &&
        bytes[2] == 0xBF) {
      return (
        text: utf8.decode(bytes.sublist(3), allowMalformed: true),
        needsUtf8Rewrite: true,
        preserveRawBytes: false,
      );
    }
    // 2. UTF-16 LE BOM
    if (bytes.length >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE) {
      final units = <int>[];
      for (var i = 2; i + 1 < bytes.length; i += 2) {
        units.add(bytes[i] | (bytes[i + 1] << 8));
      }
      return (
        text: String.fromCharCodes(units),
        needsUtf8Rewrite: true,
        preserveRawBytes: false,
      );
    }
    // 3. UTF-16 BE BOM
    if (bytes.length >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF) {
      final units = <int>[];
      for (var i = 2; i + 1 < bytes.length; i += 2) {
        units.add((bytes[i] << 8) | bytes[i + 1]);
      }
      return (
        text: String.fromCharCodes(units),
        needsUtf8Rewrite: true,
        preserveRawBytes: false,
      );
    }
    // 4. Strict UTF-8 check
    try {
      final txt = utf8.decode(bytes, allowMalformed: false);
      return (
        text: txt,
        needsUtf8Rewrite: true,
        preserveRawBytes: false,
      );
    } catch (_) {
      // Likely GB18030 / GBK / Big5: sniff ASCII structural markers via latin1
      // while preserving raw bytes so libmpv's uchardet decodes CJK cleanly.
      return (
        text: latin1.decode(bytes),
        needsUtf8Rewrite: false,
        preserveRawBytes: true,
      );
    }
  }

  static String? _detectSubtitleFormat(
    String fileName,
    ({String text, bool needsUtf8Rewrite, bool preserveRawBytes}) decoded,
  ) {
    final text = decoded.text;
    final trimmed = text.trimLeft();
    if (trimmed.isEmpty) return null;
    if (trimmed.toLowerCase().startsWith('<!doctype html') ||
        trimmed.toLowerCase().startsWith('<html')) {
      return null;
    }
    if (trimmed.startsWith('WEBVTT')) return 'vtt';
    if (trimmed.contains('[Script Info]') || _assDialogueRe.hasMatch(trimmed)) {
      return _extractExtension(fileName) == 'ssa' ? 'ssa' : 'ass';
    }
    if (_srtCueArrowRe.hasMatch(trimmed)) {
      return _extractExtension(fileName) == 'vtt' ? 'vtt' : 'srt';
    }
    if (_vttShortCueArrowRe.hasMatch(trimmed)) {
      return 'vtt';
    }
    final ext = _extractExtension(fileName);
    if (ext == 'srt' || ext == 'ass' || ext == 'ssa' || ext == 'vtt') {
      return ext;
    }
    return null;
  }

  static String _normalizeSrtText(String text) {
    return text
        .replaceAll('\r\n', '\n')
        .replaceAll('\r', '\n')
        .replaceAllMapped(_srtCueArrowRe, (m) {
          final startTime = m.group(1)!;
          final startMs = m.group(3)!.padRight(3, '0');
          final endTime = m.group(4)!;
          final endMs = m.group(6)!.padRight(3, '0');
          return '$startTime,$startMs --> $endTime,$endMs';
        });
  }

  static String _normalizeVttText(String text) {
    final norm = text.replaceAll('\r\n', '\n').replaceAll('\r', '\n');
    return norm.trimLeft().startsWith('WEBVTT') ? norm : 'WEBVTT\n\n$norm';
  }

  static String _buildCandidatePrefix(
    OnlineSubtitleCandidate? cand,
    String fallbackName,
  ) {
    final provider = (cand?.provider ?? 'sub')
        .toLowerCase()
        .replaceAll(RegExp(r'[^a-z0-9]'), '');
    final cleanProvider = provider.isEmpty ? 'sub' : provider;
    final rawKey = cand != null
        ? '${cand.provider}|${cand.id}|$fallbackName'
        : 'file|$fallbackName';
    final hash = sha256.convert(utf8.encode(rawKey)).toString().substring(0, 12);
    return '${cleanProvider}_$hash';
  }

  static String _buildBoundedFileName(
    String prefix,
    String rawFileName,
    String ext,
  ) {
    final base = rawFileName
        .replaceAll(RegExp(r'[^A-Za-z0-9._\-]'), '_')
        .replaceAll(RegExp(r'_+'), '_')
        .replaceAll(RegExp(r'^\.+|\.+$'), '');
    var stem = base.isEmpty ? 'subtitle' : base;
    final dot = stem.lastIndexOf('.');
    if (dot > 0) stem = stem.substring(0, dot);
    final suffix = '.$ext';
    final maxStemLen =
        (maxFilenameUtf8Bytes - prefix.length - 2 - suffix.length).clamp(16, 120);
    if (stem.length > maxStemLen) {
      stem = stem.substring(0, maxStemLen);
    }
    return '${prefix}__$stem$suffix';
  }
}

class OnlineSubtitleCandidate {
  final String provider; // 'assrt' | 'opensubtitles'
  final String id;
  final String title;
  final String language;
  final String format;

  const OnlineSubtitleCandidate({
    required this.provider,
    required this.id,
    required this.title,
    required this.language,
    required this.format,
  });

  Map<String, dynamic> toJson() => <String, dynamic>{
        'provider': provider,
        'id': id,
        'title': title,
        'language': language,
        'format': format,
      };
}

class OnlineSubtitleSearchResult {
  final String query;
  final List<OnlineSubtitleCandidate> candidates;
  final List<String> configuredProviders;
  final String message;

  const OnlineSubtitleSearchResult({
    required this.query,
    required this.candidates,
    required this.configuredProviders,
    required this.message,
  });

  Map<String, dynamic> toJson() => <String, dynamic>{
        'query': query,
        'candidates': candidates.map((c) => c.toJson()).toList(growable: false),
        'configuredProviders': configuredProviders,
        'message': message,
      };
}

class StagedOnlineSubtitle {
  final String filePath;
  final String displayName;
  final String formatExt;

  const StagedOnlineSubtitle({
    required this.filePath,
    required this.displayName,
    required this.formatExt,
  });

  Map<String, dynamic> toJson() => <String, dynamic>{
        'filePath': filePath,
        'displayName': displayName,
        'formatExt': formatExt,
      };
}
