// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

import 'catpaw_host.dart';
import 'cms_client.dart';
import 'models.dart';
import 'search_source_notice.dart';
import 'spider_gateway.dart';
import 'windows_routes.dart';

/// Only trusted classifications are rendered. Never interpolate exception
/// messages, request parameters, raw server output or subscription names.
String windowsSearchFailure(Object error, CmsSite site) {
  if (error is WindowsSearchWebPage) return '片源返回了网页';
  if (error is WindowsGatewayChanged) return '网关配对已更改，请重试';
  if (error is WindowsGatewayException) return '网关读取失败';
  if (error is SpiderGatewayTimeout) return '网关请求超时';
  if (error is TimeoutException) return '请求超时';
  if (error is SocketException) return '网络连接失败';
  if (error is HandshakeException) return '安全连接失败';
  if (error is HttpException) {
    // The CMS transport reports HTTP status as a standalone numeric code.
    final code = RegExp(r'^HTTP ([45]\d\d)$').firstMatch(error.message)?[1];
    if (code != null) return '服务器响应异常（HTTP $code）';
  }
  if (error is http.ClientException || error is HttpException) {
    return '网络请求失败';
  }
  if (error is GuardBootstrapException) {
    return switch (error.code) {
      'guard_artifact_integrity' => '插件文件校验失败',
      'guard_artifact_unsupported' => '插件版本不兼容',
      'guard_artifact_invalid' => '插件文件无法识别',
      'bootstrap_busy' => '插件正在加载',
      'bootstrap_timeout' => '插件解析超时',
      _ => '插件加载失败',
    };
  }
  if (error is DrpySourceException) {
    final stage = switch (error.code) {
      'drpy_verification_required' => '需要完成网站验证',
      'drpy_crypto_invalid' => '加密协议不兼容',
      'drpy_source_response' => '片源响应无法识别',
      'drpy_source_unavailable' => '片源暂时不可用',
      'drpy_http_connection_failed' => '片源连接失败',
      'drpy_http_timeout' => '片源请求超时',
      'drpy_execution_timeout' => '脚本执行超时',
      'drpy_http_response_failed' => '读取响应失败',
      'drpy_http_response' => '服务器响应异常',
      'drpy_http_redirect' || 'drpy_http_redirect_limit' => '请求跳转失败',
      'drpy_local_module_missing' => '本地规则缺少依赖',
      'drpy_host_error' => '本机脚本运行失败',
      'drpy_http_encoding' => '响应解码失败',
      'drpy_http_response_too_large' => '响应过大',
      _ => '片源请求失败',
    };
    if (const {'drpy_crypto_invalid', 'drpy_source_response'}
            .contains(error.code) &&
        CmsClient.canSuggestWindowsGateway(site)) {
      return '$stage，可在「蜘蛛扩展与网关」配对';
    }
    return stage;
  }
  return searchSourceNotice(error);
}

final _unsafeName = RegExp(
  r'[/\\:@?=#&%\r\n]|[a-z0-9]{24}|(?:[a-z0-9-]+\.)+[a-z]{2,}|'
  r'token|cookie|bearer|secret|password|authorization|account|api[_-]?key|'
  r'stacktrace|exception|用户名|账号|口令|密码|令牌|凭证|密钥|\d{7,}|(?:\d+\.){3}\d+',
  caseSensitive: false,
);

String windowsSearchLineLabel(CmsSite site, int number, String query) {
  final name = site.name.trim();
  if (name.isEmpty ||
      name.length > 48 ||
      _unsafeName.hasMatch(name) ||
      (query.isNotEmpty && name.toLowerCase().contains(query.toLowerCase()))) {
    return '片源 $number';
  }
  return name;
}

class WindowsSearchLine {
  WindowsSearchLine._(this.site, this.label, this._flight);
  final CmsSite site;
  final String label;
  final WindowsSearchFlight? _flight;
  String? _failure;
  bool _verification = false;
  int? _count;
  Timer? _timer;
  bool _slow = false;

  bool get waiting => _count == null && _failure == null;
  bool get failed => _failure != null;
  bool get verification => _verification;
  bool get canRetry =>
      !_verification &&
      (failed || (_slow && waiting && _flight?.pending == true));
  String get detail {
    final flight = _flight;
    final status = _failure ??
        (waiting
            ? '正在搜索'
            : _count == 0
                ? '没有匹配'
                : '找到 $_count 项');
    if (flight == null) return status;
    if (flight.cached) return '缓存 · $status';
    final path = flight.gateway ? '已配对网关' : '本机';
    if (waiting) {
      return _slow
          ? '$path · 已等待至少 ${WindowsSearchSession.slowAfter.inSeconds} 秒'
          : '$path · 正在搜索';
    }
    final ms = flight.elapsedMs;
    final elapsed =
        ms < 1000 ? '$ms 毫秒' : '${(ms / 1000).toStringAsFixed(1)} 秒';
    return '$path · $elapsed · $status';
  }

  String get notice => '$label · $detail';

  void _stop() {
    _timer?.cancel();
    _flight?.cancel();
  }
}

typedef _Batch = (CmsSite, List<CmsVideo>);

/// Per-search UI state, scoped to one submitted keyword and one catalogue.
/// Retries use the same single-site dispatch as a regular search, including
/// its permissions, exact filter, time budget and cancellation hooks.
class WindowsSearchSession extends ChangeNotifier {
  WindowsSearchSession(
    this._client,
    this._keyword,
    this._sites, {
    required bool Function() accepts,
    required this.exact,
  }) : _accepts = accepts {
    final counts = <String, int>{};
    for (final site in _sites) {
      counts[site.name] = (counts[site.name] ?? 0) + 1;
    }
    for (final (index, site) in _sites.indexed) {
      final name = windowsSearchLineLabel(site, index + 1, _keyword);
      _labels[keyOf(site)] = counts[site.name] == 1 || name != site.name
          ? name
          : '$name（${index + 1}）';
    }
  }
  static const slowAfter = Duration(seconds: 3);
  final _labels = <String, String>{};

  final CmsClient _client;
  final String _keyword;
  final List<CmsSite> _sites;
  final bool Function() _accepts;
  final bool exact;
  final _lines = <String, WindowsSearchLine>{};
  final _results = <String, List<(CmsSite, CmsVideo)>>{};
  final _listeners = <StreamSubscription<_Batch>>{};
  bool _closed = false;
  bool _posted = false;
  bool _started = false;
  int _running = 0;

  static String keyOf(CmsSite site) => '${site.subscriptionId}:${site.key}';
  bool get current => !_closed && _accepts();
  bool get searching => _running > 0;
  Iterable<WindowsSearchLine> get lines => _lines.values;
  Iterable<(CmsSite, CmsVideo)> get results =>
      _results.values.expand((rows) => rows);
  WindowsSearchLine? lineFor(CmsSite site) => _lines[keyOf(site)];

  void _update() {
    if (_posted || !current) return;
    _posted = true;
    scheduleMicrotask(() {
      _posted = false;
      if (current) notifyListeners();
    });
  }

  void start() {
    if (!current || _started) return;
    _started = true;
    _dispatch(_sites);
  }

  void retry(WindowsSearchLine line, {bool verified = false}) {
    if (!current ||
        lineFor(line.site) != line ||
        !(verified ? line.verification : line.canRetry)) {
      return;
    }
    line._stop();
    _dispatch([line.site], retry: line, verified: verified);
  }

  void verified(CmsSite site) {
    final line = lineFor(site);
    if (line != null && identical(line.site, site)) retry(line, verified: true);
  }

  String labelFor(CmsSite site) => _labels[keyOf(site)] ?? '片源';

  String? _responseError(WindowsSearchOutcome? outcome) => switch (outcome) {
        WindowsSearchOutcome.failure => '片源响应异常',
        WindowsSearchOutcome.ignore => '访问受限',
        _ => null,
      };

  void _dispatch(List<CmsSite> sites,
      {WindowsSearchLine? retry, bool verified = false}) {
    // The first batch stays open for other sites when a single row is
    // replaced. Only the dispatch still owning that row may publish to it.
    final dispatched = <String, WindowsSearchLine>{};
    bool accepts() =>
        current &&
        (retry == null ||
            identical(lineFor(retry.site), dispatched[keyOf(retry.site)]));
    bool valid(CmsSite site) =>
        accepts() && identical(lineFor(site), dispatched[keyOf(site)]);
    WindowsSearchLine begin(CmsSite site, WindowsSearchFlight? flight) {
      final key = keyOf(site);
      final line =
          WindowsSearchLine._(site, retry?.label ?? labelFor(site), flight);
      _lines[key] = dispatched[key] = line;
      if (flight != null) {
        flight.onGateway = _update;
        line._timer = Timer(slowAfter, () {
          if (!valid(site) || !line.waiting || !flight.pending) return;
          line._slow = true;
          _update();
        });
        flight.onEmpty = (envelope) {
          if (!valid(site)) return;
          line._timer?.cancel();
          line._failure = _responseError(envelope);
          if (!line.failed) {
            line._count = 0;
            _results.remove(key);
          }
          _update();
        };
      }
      _update();
      return line;
    }

    WindowsSearchLine dispatchedLine(CmsSite site) =>
        dispatched[keyOf(site)] ?? begin(site, null);
    void failed(CmsSite site, Object error) {
      if (!valid(site)) return;
      final line = dispatchedLine(site);
      line._timer?.cancel();
      line._failure = windowsSearchFailure(error, site);
      line._verification = CmsClient.needsSourceVerification(site, error);
      _update();
    }

    _running++;
    // Replace a retry button synchronously, including for a custom client
    // which does not implement per-site dispatch diagnostics.
    if (retry != null) begin(retry.site, null);
    final scope = WindowsSearchScope(accepts,
        exact: exact, sample: !verified, onDispatch: begin);
    final stream = scope.run(() =>
        _client.searchAcrossSites(sites, _keyword, onSourceError: failed));
    late final StreamSubscription<_Batch> subscription;
    subscription = stream.listen((batch) {
      final (site, videos) = batch;
      if (!valid(site)) return;
      final line = dispatchedLine(site);
      line._timer?.cancel();
      line._count = videos.length;
      line._failure = _responseError(line._flight?.envelope);
      line._verification = false;
      _results[keyOf(site)] = [for (final video in videos) (site, video)];
      _update();
    }, onError: (Object error) {
      for (final line in dispatched.values.toList()) {
        if (line.waiting) failed(line.site, error);
      }
    }, onDone: () {
      _listeners.remove(subscription);
      _running--;
      for (final line in dispatched.values) {
        line._timer?.cancel();
        if (!valid(line.site) || !line.waiting) continue;
        line._count = 0;
      }
      _update();
    });
    _listeners.add(subscription);
    _update();
  }

  void retire() {
    _closed = true;
    notifyListeners();
    dispose();
  }

  @override
  void dispose() {
    _closed = true;
    for (final line in _lines.values) {
      line._stop();
    }
    for (final sub in _listeners.toList()) {
      unawaited(sub.cancel());
    }
    _listeners.clear();
    super.dispose();
  }
}
