// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:async';
import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';

import 'windows_module_pins.dart';

enum WindowsModule {
  node('Node.js 22.22.3', 'node.exe', nodeArtifacts),
  python('Python 3.11.9', 'python.exe', pythonArtifacts),
  html('HTML5', '', htmlArtifacts, 'html5lib', '网页容错解析，支持不规范标签'),
  yaml('YAML', '', yamlArtifacts, 'yaml', '读取 YAML 格式的片源配置'),
  jsonPath('JSONPath + JMESPath', '', jsonPathArtifacts,
      'jsonpath_ng.ext, jmespath', '从嵌套接口数据中筛选列表和字段'),
  regex('Regex', '', regexArtifacts, 'regex', '扩展正则表达式与多语言文本提取'),
  protobuf('Protobuf', '', protobufArtifacts, 'google.protobuf.message',
      '解析二进制接口数据'),
  brotli('Brotli', '', brotliArtifacts, 'brotli', '解压采用 br 编码的网页响应'),
  pillow('Pillow', '', pillowArtifacts, 'PIL.Image', '解码、裁剪和转换图片');

  const WindowsModule(this.label, this.exe, this.artifacts,
      [this.probe = '', this.description = '']);
  final String probe, description;
  bool get isAddon => probe.isNotEmpty;
  final String label;
  final String exe;
  final List<WindowsArtifact> artifacts;
}

class WindowsModules extends ChangeNotifier {
  WindowsModules({required this.root, required this.app});
  static final instance = WindowsModules(
    root: Directory(
        '${Platform.environment['LOCALAPPDATA'] ?? Platform.environment['APPDATA']}\\MarcoMovie\\modules'),
    app: File(Platform.resolvedExecutable).parent,
  );
  final Directory root, app;
  WindowsModule? busy;
  double progress = 0;
  String message = '';
  Directory directory(WindowsModule m) => Directory('${root.path}/${m.name}');
  File _off(WindowsModule m) => File('${root.path}/${m.name}.disabled');
  bool enabled(WindowsModule m) => !_off(m).existsSync();
  bool downloaded(WindowsModule m) =>
      File('${directory(m).path}/.verified').existsSync();

  String _site(WindowsModule m) =>
      '${directory(m).absolute.path}/Lib/site-packages';
  bool installed(WindowsModule m) => m.isAddon
      ? downloaded(m) && Directory(_site(m)).existsSync()
      : executable(m, includeDisabled: true) != null;

  List<String> runnerArgs(String script) {
    final paths = [
      for (final m in WindowsModule.values)
        if (m.isAddon && enabled(m) && installed(m)) _site(m)
    ];
    if (paths.isEmpty) return ['-I', script];
    // Keep isolated Python, pass paths as arguments, preserve the runner's argv.
    return [
      '-I',
      '-c',
      'import sys,runpy; sys.path.extend(sys.argv[2:]); sys.argv=sys.argv[1:2]; runpy.run_path(sys.argv[0],run_name="__main__")',
      script,
      ...paths
    ];
  }

  String? executable(WindowsModule m, {bool includeDisabled = false}) {
    if (m.isAddon || (!includeDisabled && !enabled(m))) return null;
    for (final base in [
      if (downloaded(m)) directory(m).path,
      '${app.path}/data/${m.name}',
      if (m == WindowsModule.node) '${app.path}/node',
    ]) {
      final file = File('$base/${m.exe}');
      if (file.existsSync() &&
          (m != WindowsModule.python ||
              (File('$base/python311.dll').existsSync() &&
                  File('$base/python311._pth').existsSync()))) {
        return file.absolute.path;
      }
    }
    return null;
  }

  Future<void> setEnabled(WindowsModule m, bool on) async {
    final marker = _off(m);
    if (on) {
      if (await marker.exists()) await marker.delete();
    } else {
      await marker.create(recursive: true);
    }
    notifyListeners();
  }

  static List<Uri> downloadUrls(WindowsArtifact a) {
    final upstream = Uri.https(a.host, a.path);
    final mirror = switch (a.host) {
      'nodejs.org' => Uri.https('cdn.npmmirror.com',
          a.path.replaceFirst('/dist/', '/binaries/node/')),
      'www.python.org' => Uri.https('cdn.npmmirror.com',
          a.path.replaceFirst('/ftp/python/', '/binaries/python/')),
      'files.pythonhosted.org' =>
        Uri.https('mirrors.aliyun.com', '/pypi${a.path}'),
      _ => null,
    };
    return [upstream, if (mirror != null) mirror];
  }

  static Future<Uint8List> _download(
      Uri url, void Function(double) report) async {
    final http = HttpClient()..connectionTimeout = const Duration(seconds: 12);
    try {
      final req = await http.getUrl(url);
      req.followRedirects = false;
      final response = await req.close().timeout(const Duration(seconds: 25));
      if (response.statusCode != 200) {
        throw HttpException('HTTP ${response.statusCode}');
      }
      final data = BytesBuilder(copy: false);
      await for (final chunk in response.timeout(const Duration(seconds: 20))) {
        data.add(chunk);
        if (data.length > 64 * 1024 * 1024) throw const FormatException('包体过大');
        if (response.contentLength > 0) {
          report(data.length / response.contentLength);
        }
      }
      return data.takeBytes();
    } finally {
      http.close(force: true);
    }
  }

  // Only files from the pinned archives reach the staging directory. No
  // URLs, commands or paths supplied by a subscription are used here.
  static void _unpack(String staging, WindowsArtifact a, Uint8List bytes) {
    if (sha256.convert(bytes).toString() != a.digest) {
      throw const FormatException('SHA-256 校验失败');
    }
    final archive = ZipDecoder().decodeBytes(bytes);
    for (final entry in archive) {
      if (!entry.isFile) continue;
      var path = entry.name.replaceAll('\\', '/');
      if (entry.isSymbolicLink ||
          path.contains(':') ||
          path.split('/').any((p) => p.isEmpty || p == '.' || p == '..')) {
        throw const FormatException('压缩包路径无效');
      }
      if (a.host == 'nodejs.org') {
        if (!{'node-v22.22.3-win-x64/node.exe', 'node-v22.22.3-win-x64/LICENSE'}
            .contains(path)) {
          continue;
        }
        path = path.split('/').last;
      } else if (a.path.endsWith('.whl')) {
        if (path.contains('.data/')) {
          final match = RegExp(r'^[^/]+\.data/(?:purelib|platlib)/(.+)$')
              .firstMatch(path);
          if (match == null) continue;
          path = match[1]!;
        }
        path = 'Lib/site-packages/$path';
      }
      final out = File('$staging/$path');
      out.parent.createSync(recursive: true);
      out.writeAsBytesSync(entry.content);
    }
  }

  // Keep the notifier, UI listeners and network state out of isolate captures.
  static Future<void> _extract(
          String path, WindowsArtifact artifact, Uint8List bytes) =>
      Isolate.run(() => _unpack(path, artifact, bytes));

  // Windows may briefly retain a handle after the runtime probe exits.
  static Future<T> retryFileOperation<T>(Future<T> Function() operation) async {
    for (var attempt = 0;; attempt++) {
      try {
        return await operation();
      } on FileSystemException catch (e) {
        if (attempt >= 7 || !{5, 32, 33}.contains(e.osError?.errorCode))
          rethrow;
        await Future<void>.delayed(Duration(milliseconds: 100 * (attempt + 1)));
      }
    }
  }

  static String describeError(Object e) {
    if (e is FormatException) return e.message;
    if (e is TimeoutException) return '下载超时，请检查网络或代理后重试';
    if (e is TlsException) return '安全连接失败，请检查系统时间、证书或代理';
    if (e is SocketException) return '无法连接下载站，请检查网络或代理后重试';
    if (e is HttpException) return '下载失败（${e.message}），请稍后重试';
    if (e is FileSystemException) {
      return switch (e.osError?.errorCode) {
        5 || 32 || 33 => '模块文件被占用或没有写入权限，请关闭使用该模块的程序后重试',
        112 => '磁盘空间不足，请清理后重试',
        _ => '模块文件读写失败，请检查磁盘空间和目录权限',
      };
    }
    if (e is ProcessException) return '无法启动模块，请检查系统权限和安全软件拦截记录';
    return '操作失败，请稍后重试';
  }

  Future<void> install(
    WindowsModule m, {
    Future<Uint8List> Function(WindowsArtifact, void Function(double))? fetch,
    Future<Uint8List> Function(Uri, void Function(double))? download,
  }) async {
    if (busy != null) throw StateError('已有模块正在安装');
    final python = m.isAddon ? executable(WindowsModule.python) : null;
    if (m.isAddon && python == null) {
      throw const FormatException('请先安装并启用 Python');
    }
    busy = m;
    progress = 0;
    message = '正在下载 ${m.label}';
    notifyListeners();
    Directory? tmp;
    String? downloading;
    try {
      await root.create(recursive: true);
      tmp = await root.createTemp('.install-');
      final staging = tmp;
      final path = staging.path;
      final files = m.artifacts;
      final preferred = <String, String>{};
      for (var i = 0; i < files.length; i++) {
        final artifact = files[i];
        downloading = artifact.path.split('/').last;
        void report(double v) {
          final amount = (i + v) / files.length;
          if (amount - progress >= 0.01) {
            progress = amount;
            notifyListeners();
          }
        }

        if (fetch != null) {
          await _extract(path, artifact, await fetch(artifact, report));
          continue;
        }
        final urls = downloadUrls(artifact);
        if (preferred[artifact.host] == urls.last.host) {
          urls.insert(0, urls.removeLast());
        }
        for (final url in urls) {
          message = '正在下载 ${m.label}（${i + 1}/${files.length}）· ${url.host}';
          progress = i / files.length;
          notifyListeners();
          try {
            final bytes = await (download ?? _download)(url, report);
            await _extract(path, artifact, bytes);
            preferred[artifact.host] = url.host;
            break;
          } catch (e) {
            if (url == urls.last ||
                !(e is TimeoutException ||
                    e is SocketException ||
                    e is HttpException ||
                    e is TlsException ||
                    e is FormatException)) rethrow;
          }
        }
      }
      downloading = null;
      if (m == WindowsModule.python) {
        await File('$path/python311._pth').writeAsString(
            'python311.zip\n.\nLib\\site-packages\nmarco_host\nimport site\n');
        await File('$path/Lib/site-packages/sitecustomize.py')
            .writeAsString(pythonSiteCustomize);
        await Directory('$path/marco_host').create();
        await File(
                '${app.path}/data/flutter_assets/assets/python-host/desktop_runner.py')
            .copy('$path/marco_host/desktop_runner.py');
      }
      message = '正在验证 ${m.label}';
      notifyListeners();
      final result = await Process.run(
          python ?? '$path/${m.exe}',
          m.isAddon
              ? [
                  '-I',
                  '-c',
                  'import sys; sys.path.append(sys.argv[1]); import ${m.probe}; print(sys.version.split()[0])',
                  '$path/Lib/site-packages'
                ]
              : m == WindowsModule.node
                  ? ['--version']
                  : [
                      '-I',
                      '-c',
                      'import requests, bs4, lxml.etree, pyquery, ssl, sqlite3, Cryptodome.Cipher.AES,sys; print(sys.version.split()[0])'
                    ],
          workingDirectory: path,
          includeParentEnvironment: false,
          environment: {
            'SystemRoot': Platform.environment['SystemRoot'] ?? r'C:\Windows'
          });
      if (result.exitCode != 0 ||
          result.stdout.toString().trim() !=
              (m == WindowsModule.node ? 'v22.22.3' : '3.11.9')) {
        throw const FormatException('运行验证未通过');
      }
      await File('$path/.verified').writeAsString(m.label);
      final dest = directory(m);
      final backup = Directory('$path.old');
      if (await dest.exists())
        await retryFileOperation(() => dest.rename(backup.path));
      try {
        await retryFileOperation(() => staging.rename(dest.path));
        tmp = null;
      } catch (_) {
        if (await backup.exists())
          await retryFileOperation(() => backup.rename(dest.path));
        rethrow;
      }
      await _cleanUp(backup);
      await setEnabled(m, true);
      message = '${m.label} 已安装并通过运行验证';
    } catch (e) {
      message = downloading == null
          ? describeError(e)
          : '$downloading · ${describeError(e)}';
      rethrow;
    } finally {
      busy = null;
      notifyListeners();
      if (tmp != null) await _cleanUp(tmp);
    }
  }

  static Future<void> _cleanUp(Directory dir) async {
    try {
      if (await dir.exists()) {
        await retryFileOperation(() => dir.delete(recursive: true));
      }
    } on FileSystemException {
      // A locked staging folder must not obscure the actual install result.
    }
  }

  Future<void> uninstall(WindowsModule m) async {
    if (busy != null || !downloaded(m)) return;
    final dest = directory(m);
    final removed = await dest
        .rename('${dest.path}.old-${DateTime.now().microsecondsSinceEpoch}');
    await removed.delete(recursive: true);
    message = '已卸载下载的 ${m.label}';
    notifyListeners();
  }
}
