// SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:isolate';

import 'provider.dart';

typedef BuiltinReply = Map<String, dynamic>;
typedef BuiltinJob = Stream<BuiltinReply> Function(
    BuiltinReply query, DanmuCancelToken token);

/// One bounded operation per child. Only the packaged runtime and scripts are
/// used. In particular, do not use PATH, NODE_OPTIONS or a subscription's host.
class WindowsDanmuWorker {
  final String directory;
  WindowsDanmuWorker({String? runtime})
      : directory = runtime ??
            '${File(Platform.resolvedExecutable).parent.path}\\data\\node';

  static BuiltinReply _parse(String line) => jsonDecode(line) as BuiltinReply;

  static Future<BuiltinReply> _parseLarge(String line) =>
      Isolate.run(() => _parse(line));

  Stream<BuiltinReply> run(BuiltinReply query, DanmuCancelToken token) async* {
    token.throwIfCancelled();
    if (!Platform.isWindows) return;
    final node = '$directory\\node.exe';
    final script = '$directory\\danmu\\danmu_runner.cjs';
    final data = utf8.encode(jsonEncode(query));
    if (data.length > 16384) return;
    final child = await Process.start(
      node,
      ['--max-old-space-size=160', script],
      workingDirectory: directory,
      includeParentEnvironment: false,
      environment: {
        for (final key in ['SystemRoot', 'WINDIR', 'TEMP', 'TMP'])
          if (Platform.environment[key] != null)
            key: Platform.environment[key]!,
      },
    );
    void stop() => child.kill();
    token.onCancel(stop);
    final deadline = Timer(const Duration(seconds: 11), stop);
    final stderr = child.stderr.drain<void>();
    try {
      var completed = false;
      token.throwIfCancelled();
      child.stdin.add(data);
      await child.stdin.close();
      var bytes = 0;
      await for (final line in child.stdout
          .map((chunk) {
            bytes += chunk.length;
            if (bytes > 40 * 1024 * 1024) throw const FormatException();
            return chunk;
          })
          .transform(utf8.decoder)
          .transform(const LineSplitter())) {
        token.throwIfCancelled();
        final reply =
            line.length > 65536 ? await _parseLarge(line) : _parse(line);
        token.throwIfCancelled();
        if (reply['done'] is Map) completed = true;
        yield reply;
      }
      if (!completed) throw const FormatException('Incomplete danmu response');
    } finally {
      deadline.cancel();
      token.removeCancelHook(stop);
      stop();
      await stderr;
      await child.exitCode;
    }
  }
}
