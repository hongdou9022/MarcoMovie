part of 'windows_routes.dart';

/// Only explicit aggregate searches enter this scope. Detail recovery, provider
/// verification and manual URL resolution must not change the counters.
class WindowsSearchScope {
  WindowsSearchScope(this.accepts,
      {this.exact = false, this.sample = true, this.onDispatch});
  // A post-verification reload must not affect aggregate search statistics.
  final bool sample;
  final void Function(CmsSite, WindowsSearchFlight)? onDispatch;
  final bool Function() accepts;
  final bool exact;
  static final _key = Object();
  static WindowsSearchScope? get current =>
      Zone.current[_key] as WindowsSearchScope?;
  T run<T>(T Function() start) => runZoned(start, zoneValues: {_key: this});
}

/// Ephemeral diagnostics for one dispatched desktop search. No response,
/// keyword, device, account or configuration data is collected here.
class WindowsSearchFlight {
  WindowsSearchFlight(this._abort, {required this.cached});
  final Completer<void> _abort;
  final bool cached;
  final _clock = Stopwatch()..start();
  bool _gateway = false;
  bool get gateway => _gateway;
  void Function()? onGateway;
  void markGateway() {
    if (_gateway || !pending) return;
    _gateway = true;
    onGateway?.call();
  }

  bool get pending => _clock.isRunning && !_abort.isCompleted;
  int get elapsedMs => _clock.elapsedMilliseconds;
  WindowsSearchOutcome? envelope;
  void Function(WindowsSearchOutcome? envelope)? onEmpty;

  void cancel() {
    if (pending) _abort.complete();
    _clock.stop();
  }

  void finish() => _clock.stop();
}

enum WindowsSearchOutcome { hit, empty, failure, timeout, ignore }

class WindowsSearchTotals {
  const WindowsSearchTotals(
      {this.hits = 0,
      this.empty = 0,
      this.failed = 0,
      this.timeouts = 0,
      this.elapsed = 0});
  final int hits, empty, failed, timeouts, elapsed;
  int get ok => hits + empty;
  int get total => ok + failed + timeouts;
  int? get meanMs => ok > 0 ? (elapsed / ok).round() : null;
  WindowsSearchTotals add(WindowsSearchOutcome result, int ms) =>
      WindowsSearchTotals(
          hits: hits + (result == WindowsSearchOutcome.hit ? 1 : 0),
          empty: empty + (result == WindowsSearchOutcome.empty ? 1 : 0),
          failed: failed + (result == WindowsSearchOutcome.failure ? 1 : 0),
          timeouts: timeouts + (result == WindowsSearchOutcome.timeout ? 1 : 0),
          elapsed: elapsed +
              ((result == WindowsSearchOutcome.hit ||
                      result == WindowsSearchOutcome.empty)
                  ? ms
                  : 0));
}

/// The persisted index contains no query, result, raw response or URL. Counts
/// are immutable, so a dialog can check the exact snapshot before clearing it.
class WindowsSearchBook {
  WindowsSearchBook(this.routes);
  final WindowsRoutes routes;
  final _totals = <String, WindowsSearchTotals>{};
  final _responses = <String, (int, List<CmsVideo>)>{};
  final _clock = Stopwatch()..start();
  int _generation = 0;
  String _key(String site) => _digest(jsonEncode([routes.network, site]));
  WindowsSearchTotals? read(String site) =>
      routes.network.isEmpty ? null : _totals[_key(site)];
  void invalidate() {
    _generation++;
    _responses.clear();
  }

  List<List<Object>> dump() => [
        for (final e in _totals.entries)
          [
            e.key,
            e.value.hits,
            e.value.empty,
            e.value.failed,
            e.value.timeouts,
            e.value.elapsed
          ]
      ];
  void restore(Object? rows) {
    if (rows is! List) return;
    for (final r in rows.take(4096)) {
      if (r is List &&
          r.length == 6 &&
          r[0] is String &&
          RegExp(r'^[a-f0-9]{24}$').hasMatch(r[0]) &&
          r.skip(1).every((v) => v is int && v >= 0)) {
        _totals[r[0]] = WindowsSearchTotals(
            hits: r[1],
            empty: r[2],
            failed: r[3],
            timeouts: r[4],
            elapsed: r[5]);
      }
    }
  }

  Future<bool> clear(String site, WindowsSearchTotals observed) async {
    if (!identical(read(site), observed)) return false;
    _totals.remove(_key(site));
    await routes._flush();
    return true;
  }

  WindowsSearchAttempt begin(
          WindowsSearchScope scope, String site, String query,
          {String? gatewayScope}) =>
      WindowsSearchAttempt._(this, scope, site, query, gatewayScope);

  void _sample(String site, WindowsSearchOutcome result, int ms) {
    if (routes.network.isEmpty || result == WindowsSearchOutcome.ignore) return;
    final key = _key(site);
    final old = _totals.remove(key) ?? const WindowsSearchTotals();
    _totals[key] = old.add(result, ms);
    if (_totals.length > 4096) _totals.remove(_totals.keys.first);
    if (result == WindowsSearchOutcome.hit ||
        result == WindowsSearchOutcome.empty) {
      routes.observe(routes.network, site, search: ms);
    } else {
      unawaited(routes._flush());
    }
  }
}

class WindowsSearchAttempt {
  WindowsSearchAttempt._(
      this.book, this.scope, this.site, this.query, String? gatewayScope)
      : generation = book._generation,
        network = book.routes.network,
        // Pairing identity is process-local. The persisted totals retain their
        // original network/site key and never receive pairing or query data.
        cacheKey = _digest(jsonEncode([
          book.routes.network,
          site,
          query,
          if (gatewayScope != null) gatewayScope
        ]));
  final WindowsSearchBook book;
  final WindowsSearchScope scope;
  final String site, query, network, cacheKey;
  final int generation;
  final clock = Stopwatch()..start();
  bool _done = false;
  WindowsSearchOutcome? envelope;
  bool get current =>
      scope.accepts() &&
      generation == book._generation &&
      network == book.routes.network;
  bool _exact(CmsVideo video) => video.title.trim() == query.trim();
  List<CmsVideo> _filter(List<CmsVideo> all) =>
      scope.exact ? all.where(_exact).toList() : all;

  List<CmsVideo>? cached() {
    final value = book._responses[cacheKey];
    if (!current || value == null) return null;
    if (book._clock.elapsedMilliseconds - value.$1 >= 180000) {
      book._responses.remove(cacheKey);
      return null;
    }
    final filtered = _filter(value.$2);
    return filtered.isEmpty ? null : filtered;
  }

  List<CmsVideo> delivered(List<CmsVideo> all) {
    final visible = _filter(all);
    if (_done || !current) return visible;
    _done = true;
    final result = envelope ??
        (visible.isEmpty
            ? WindowsSearchOutcome.empty
            : WindowsSearchOutcome.hit);
    if (result == WindowsSearchOutcome.hit &&
        visible.isNotEmpty &&
        all.length <= 500) {
      book._responses.remove(cacheKey);
      book._responses[cacheKey] =
          (book._clock.elapsedMilliseconds, List.unmodifiable(all));
      if (book._responses.length > 256) {
        book._responses.remove(book._responses.keys.first);
      }
    }
    book._sample(site, result, clock.elapsedMilliseconds);
    return visible;
  }

  void error(Object error, {bool verification = false}) {
    if (_done || !current) return;
    _done = true;
    if (verification || envelope == WindowsSearchOutcome.ignore) return;
    final message = error.toString().toLowerCase();
    if (RegExp(
            r'captcha|验证码|verification_required|cancelled|canceled|已取消|繁忙|\bbusy\b')
        .hasMatch(message)) {
      return;
    }
    final timeout = error is TimeoutException ||
        RegExp('timeout|timed out|超时').hasMatch(message);
    book._sample(
        site,
        timeout ? WindowsSearchOutcome.timeout : WindowsSearchOutcome.failure,
        clock.elapsedMilliseconds);
  }
}
