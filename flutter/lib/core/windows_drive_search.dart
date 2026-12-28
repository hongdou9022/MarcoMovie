import 'models.dart';
import 'csp_bridge.dart';

/// Only use evidence on the listing. Do not contact a provider or request
/// details to decide whether a result should be shown.
class WindowsDriveSearch {
  WindowsDriveSearch(this.configured);
  final Set<String> configured;

  static const _providers = {
    'quark': '夸克|夸父|quark|kuake|qkpan|qk4k|(?<![a-z0-9])qk(?![a-z0-9])',
    'uc':
        '优汐|优视|優視|神马网盘|uctv|ucpan|ucdrive|uc4k|ucsearch|(?<![a-z0-9])uc(?![a-z0-9])',
    'baidu': '百度|百盘|摆渡|baidu|bdpan|bdwp',
    'ali': '阿里|阿狸|阿雲|阿盤|阿盘|alipan|aliyun|(?<![a-z0-9])ali(?![a-z0-9])',
    'thunder': '迅雷|xunlei|thunder',
    'pikpak': 'pikpak',
    'guangya': '光鸭|guangya',
    '189': '天翼|tianyi|pan189',
    '139': '移动云|移动网盘|移动原画|和彩云|pan139',
    '123': 'pan123',
    '115': 'pan115',
  };
  static const _hosts = {
    'pan.quark.cn': 'quark',
    'drive.uc.cn': 'uc',
    'pan.baidu.com': 'baidu',
    'yun.baidu.com': 'baidu',
    'alipan.com': 'ali',
    'aliyundrive.com': 'ali',
    '115.com': '115',
    '115cdn.com': '115',
    'cloud.189.cn': '189',
    'yun.139.com': '139',
    '123pan.com': '123',
    '123684.com': '123',
    '123912.com': '123',
    'pan.xunlei.com': 'thunder',
    'mypikpak.com': 'pikpak',
    'guangyapan.com': 'guangya',
  };
  static final _providerPattern = RegExp(_providers.entries
      .map((e) =>
          '(${e.value}${int.tryParse(e.key) == null ? '' : '|(?<![a-z0-9])${e.key}(?=pan|网盘|云|盘|原画|超清)'})')
      .join('|'));
  static final _direct = RegExp('直链|直连播放|秒播|免登|免授权|非网盘');
  static final _cloud = RegExp('网盘|云盘|盘搜|搜盘|四盘|多盘|盘源');
  static final _badge = RegExp(r'[【\[（(「┃|]([^】\]）)」┃|]{1,36})(?:[】\]）)」]|$)');
  static final _media = RegExp(r'\.(m3u8|mp4|flv|mkv|ts|webm|mpd|mov|avi)$',
      caseSensitive: false);
  static final _scheme = RegExp(
      r'^(rtsp[s]?|rtmp[set]?|rtmfp|udp|rtp|mms[h]?|srt|rist|webrtc|file|content)://',
      caseSensitive: false);

  static Set<String> _labels(String text, {bool bare = true}) {
    if (text.isEmpty) return const {};
    final lower = text.trim().toLowerCase();
    if (bare && _providers.containsKey(lower)) return {lower};
    final found = <String>{};
    for (final m in _providerPattern.allMatches(lower)) {
      for (var i = 1; i <= m.groupCount; i++) {
        if (m[i] != null) {
          found.add(_providers.keys.elementAt(i - 1));
          break;
        }
      }
    }
    return found;
  }

  static String? _share(String text) {
    if (!text.contains('://')) return null;
    final uri = Uri.tryParse(text);
    if (uri == null) return null;
    if (uri.scheme == 'push' || uri.scheme == 'mmshare') {
      var inner = text.substring(text.indexOf('://') + 3);
      if (!inner.contains('://') && inner.contains('%')) {
        try {
          inner = Uri.decodeComponent(inner);
        } on FormatException {
          return null;
        }
      }
      if (inner.startsWith('http://') || inner.startsWith('https://')) {
        return _share(inner);
      }
      return _labels(uri.host).firstOrNull;
    }
    if (uri.scheme == 'mmcloudlib') return uri.queryParameters['provider'];
    if (uri.scheme == 'mmquark' || uri.scheme == 'mmwogg') return 'quark';
    if (uri.scheme == 'mmcloud') return uri.host;
    if (uri.scheme != 'https' && uri.scheme != 'http') return null;
    return _hosts[uri.host] ??
        _hosts[uri.host.replaceFirst(RegExp(r'^www\.'), '')];
  }

  static bool _stream(String text) {
    if (_scheme.hasMatch(text)) return true;
    if (!text.startsWith('http://') && !text.startsWith('https://')) {
      return false;
    }
    return _media.hasMatch(Uri.tryParse(text)?.path ?? '') &&
        _share(text) == null;
  }

  static Set<String> _site(CmsSite site) {
    final api = site.api.toLowerCase();
    if (_direct.hasMatch(site.name) || site.name.contains('直连')) {
      return const {};
    }
    final names = {
      ..._labels(site.name),
      ..._labels(site.originalKey ?? '', bare: false),
      if (!site.key.startsWith('ct@')) ..._labels(site.key, bare: false)
    };
    if (names.isNotEmpty) return names;
    if (api.startsWith('csp_')) {
      final keys =
          _labels(api.substring(4).replaceFirst(RegExp(r'guard$'), ''));
      if (keys.isNotEmpty) return keys;
    }
    if (_cloud.hasMatch(site.name) ||
        CspBridge.isNetdiskSite(site) ||
        api.contains('mogg') ||
        api.contains('muou') ||
        site.name.contains('玩偶') ||
        site.name.contains('木偶')) {
      return _providers.keys.toSet();
    }
    return const {};
  }

  bool _visible(CmsVideo video, Set<String> fallback) {
    if (_stream(video.id)) return true;
    final lines = <String>{};
    for (final line in video.lines) {
      final links = <String>{};
      for (final episode in line.episodes) {
        if (_stream(episode.url)) return true;
        final key = _share(episode.url);
        if (key != null) links.add(key);
      }
      if (links.isNotEmpty) {
        lines.addAll(links);
      } else {
        if (_direct.hasMatch(line.name)) return true;
        final keys = _labels(line.name);
        lines.addAll(keys.isEmpty && _cloud.hasMatch(line.name)
            ? _providers.keys
            : keys);
      }
    }
    if (lines.isNotEmpty) return lines.any(configured.contains);
    final share = _share(video.id);
    if (share != null) return configured.contains(share);
    if (_direct.hasMatch(video.remarks) ||
        _direct.hasMatch(video.searchPlayFrom)) {
      return true;
    }
    final from = _labels(video.searchPlayFrom);
    if (from.isNotEmpty) return from.any(configured.contains);
    final hints = _labels('${video.remarks} ${video.tag}', bare: false);
    if (hints.isNotEmpty) return hints.any(configured.contains);
    final badges = {
      for (final match in _badge.allMatches(video.title)) ..._labels(match[1]!)
    };
    if (badges.isNotEmpty) return badges.any(configured.contains);
    if (fallback.isNotEmpty) return fallback.any(configured.contains);
    return !_cloud.hasMatch(video.remarks) ||
        _providers.keys.any(configured.contains);
  }

  List<CmsVideo> filter(CmsSite site, List<CmsVideo> rows) {
    if (rows.isEmpty ||
        site.isExternalMediaLibrary ||
        site.isEmby ||
        RegExp(r'^(?:alist|emby|plex|jellyfin|cloudlib)://')
            .hasMatch(site.api)) {
      return rows;
    }
    final fallback = _site(site);
    return rows
        .where((video) => _visible(video, fallback))
        .toList(growable: false);
  }
}
