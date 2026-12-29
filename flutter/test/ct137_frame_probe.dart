// SPDX-License-Identifier: GPL-3.0-only
// Loopback-only, with the same synthetic HEVC/AAC fixture used by
// native_cloud_playback_test. Never accept an arbitrary playback URL.
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter_test/flutter_test.dart';
import 'package:media_kit/media_kit.dart';

class Ct137FrameProbe {
  Ct137FrameProbe._(this._server);
  final HttpServer _server;
  int _served = 0;

  String get url => 'http://127.0.0.1:${_server.port}/sample.mkv';

  static Future<Ct137FrameProbe> open(String library) async {
    MediaKit.ensureInitialized(libmpv: library);
    final bytes = await File('test/fixtures/cloud-playback.mkv').readAsBytes();
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    final fixture = Ct137FrameProbe._(server);
    addTearDown(() => server.close(force: true));
    server.listen((req) async {
      final reply = req.response;
      try {
        if (req.uri.path != '/sample.mkv' ||
            !{'GET', 'HEAD'}.contains(req.method)) {
          reply.statusCode = 404;
          return;
        }
        final range = req.headers.value(HttpHeaders.rangeHeader);
        final match = range == null
            ? null
            : RegExp(r'^bytes=(\d+)-(\d*)$').firstMatch(range);
        final start = int.tryParse(match?[1] ?? '') ?? 0;
        final last = bytes.length - 1;
        final end = math.min(last, int.tryParse(match?[2] ?? '') ?? last);
        if (start > end || range != null && match == null) {
          reply.statusCode = 416;
          return;
        }
        reply.headers.set('accept-ranges', 'bytes');
        reply.headers.set('content-type', 'video/x-matroska');
        if (match != null) {
          reply.statusCode = 206;
          reply.headers
              .set('content-range', 'bytes $start-$end/${bytes.length}');
        }
        reply.contentLength = end - start + 1;
        if (req.method == 'GET') {
          fixture._served++;
          reply.add(bytes.sublist(start, end + 1));
        }
      } finally {
        await reply.close();
      }
    });
    return fixture;
  }

  // Time to the first verified decoded image, including the screenshot call.
  // No OS window/compositor or real source is involved.
  Future<int> capture(String resolved) async {
    expect(resolved, url);
    final before = _served;
    final player = Player(
        configuration: const PlayerConfiguration(vo: 'null', muted: true));
    try {
      final native = player.platform as NativePlayer;
      await native.setProperty('ao', 'null');
      await native.setProperty('vid', 'auto');
      final timer = Stopwatch()..start();
      await player.open(Media(resolved)).timeout(const Duration(seconds: 5));
      while (timer.elapsed < const Duration(seconds: 6)) {
        if ((player.state.width ?? 0) > 0 && (player.state.height ?? 0) > 0) {
          final image = await player
              .screenshot(format: 'image/png')
              .timeout(const Duration(seconds: 3));
          if (image != null && image.length > 32) {
            expect(image.take(8), [137, 80, 78, 71, 13, 10, 26, 10]);
            expect(_served, greaterThan(before));
            return timer.elapsedMilliseconds;
          }
        }
        await Future<void>.delayed(const Duration(milliseconds: 30));
      }
      throw StateError(
          'No decoded frame from local sample: ${player.state.width}×${player.state.height}, ${player.state.position}, GET count ${_served - before}');
    } finally {
      await player.dispose();
    }
  }
}
