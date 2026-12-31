import 'dart:async';
import 'dart:io';
import 'dart:isolate';

import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';

import 'windows_update_manifest.dart';

/// No loopback, LAN, link-local, shared, test, documentation, transition or
/// non-unicast destinations. Check the actual addresses, not just the DNS name.
bool isPublicUpdateAddress(InternetAddress address) {
  final b = address.rawAddress;
  if (address.type == InternetAddressType.IPv6) {
    return b[0] & 0xe0 == 0x20 &&
        !(b[0] == 0x20 && b[1] == 0x02) &&
        !(b[0] == 0x20 &&
            b[1] == 0x01 &&
            (b[2] < 2 || (b[2] == 0x0d && b[3] == 0xb8))) &&
        !(b[0] == 0x3f && b[1] == 0xff && b[2] < 0x10);
  }
  if (address.type != InternetAddressType.IPv4) return false;
  return !({0, 10, 127}.contains(b[0]) ||
      b[0] >= 224 ||
      b[0] == 100 && b[1] >= 64 && b[1] <= 127 ||
      b[0] == 169 && b[1] == 254 ||
      b[0] == 172 && b[1] >= 16 && b[1] <= 31 ||
      b[0] == 192 &&
          (b[1] == 168 ||
              b[1] == 0 && (b[2] == 0 || b[2] == 2) ||
              b[1] == 88 && b[2] == 99) ||
      b[0] == 198 && (b[1] == 18 || b[1] == 19 || b[1] == 51 && b[2] == 100) ||
      b[0] == 203 && b[1] == 0 && b[2] == 113);
}

const _timeout = Duration(seconds: 15);
const _invalid = FormatException('便携包校验失败');

/// Hash the completed file off the UI isolate, then check the signed ZIP's
/// root layout and PE machine type. Never unpack or execute its contents.
Future<void> _checkFile(String path, WindowsRelease release) async {
  final file = File(path);
  if (await file.length() != release.size ||
      (await sha256.bind(file.openRead()).first).toString() !=
          release.checksum) {
    throw _invalid;
  }
  final input = InputFileStream(path);
  try {
    if (input.readUint32() != 0x04034b50) {
      throw _invalid;
    }
    input.setPosition(0);
    final required = {'cloud_tv.exe', 'flutter_windows.dll', 'data/app.so'};
    final names = <String>{};
    for (final header in ZipDirectory().headers(input)) {
      final name = header.filename.replaceAll('\\', '/').toLowerCase();
      if (name.startsWith('/') ||
          name.contains(':') ||
          name.split('/').contains('..') ||
          !names.add(name)) {
        throw _invalid;
      }
      if (header.uncompressedSize > 0) required.remove(name);
      if (name == 'cloud_tv.exe') {
        if (header.uncompressedSize > 32 * 1024 * 1024) {
          throw _invalid;
        }
        final image =
            ByteData.sublistView(header.file!.getStream().toUint8List());
        if (image.lengthInBytes < 64 ||
            image.getUint16(0, Endian.little) != 0x5a4d) {
          throw _invalid;
        }
        final pe = image.getUint32(60, Endian.little);
        if (pe < 64 ||
            pe + 6 > image.lengthInBytes ||
            image.getUint32(pe, Endian.little) != 0x4550 ||
            image.getUint16(pe + 4, Endian.little) != 0x8664) {
          throw _invalid;
        }
      }
    }
    if (required.isNotEmpty) {
      throw _invalid;
    }
  } finally {
    await input.close();
  }
}

Future<void> _verifySaved(String path, WindowsRelease release) =>
    Isolate.run(() => _checkFile(path, release));

class WindowsUpdateDownload {
  WindowsUpdateDownload() : _client = HttpClient.new;
  @visibleForTesting
  WindowsUpdateDownload.forTesting(this._client);

  final HttpClient Function() _client;
  HttpClient? _open;
  bool _cancelled = false;

  void cancel() {
    _cancelled = true;
    _open?.close(force: true);
  }

  void _check(WindowsRelease release) {
    if (_cancelled || release.expired) {
      throw _invalid;
    }
  }

  Future<ConnectionTask<Socket>> _connect(
      Uri url, String? host, int? port) async {
    if (url.scheme != 'https' ||
        url.port != 443 ||
        host != null ||
        port != null) {
      throw _invalid;
    }
    final ips = await InternetAddress.lookup(url.host)
        .timeout(const Duration(seconds: 6));
    if (_cancelled || ips.isEmpty || !ips.every(isPublicUpdateAddress)) {
      throw _invalid;
    }
    // Dial the vetted IP without a second lookup; TLS must still verify the
    // original hostname and send that hostname via SNI.
    final ip = ips.firstWhere((ip) => ip.type == InternetAddressType.IPv4,
        orElse: () => ips.first);
    final task = await Socket.startConnect(ip, 443);
    Socket? socket;
    return ConnectionTask.fromSocket(task.socket.then((tcp) {
      socket = tcp;
      if (_cancelled) {
        tcp.destroy();
        throw _invalid;
      }
      return SecureSocket.secure(tcp, host: url.host);
    }), () {
      task.cancel();
      socket?.destroy();
    });
  }

  Future<void> _fetch(Uri uri, WindowsRelease release, File file,
      void Function(int) progress) async {
    var url = uri;
    for (var hop = 0; hop <= 1; hop++) {
      _check(release);
      // Never reuse a connection, authentication state or cookie jar, even
      // between the GitHub release URL and its short-lived asset URL.
      final client = _open = _client()
        ..autoUncompress = false
        ..findProxy = ((_) => 'DIRECT')
        ..connectionFactory = _connect
        ..connectionTimeout = const Duration(seconds: 8);
      try {
        final request = await client.getUrl(url).timeout(_timeout);
        request.followRedirects = false;
        request.headers.set(HttpHeaders.acceptEncodingHeader, 'identity');
        final response = await request.close().timeout(_timeout);
        if (response.isRedirect) {
          final location = response.headers.value(HttpHeaders.locationHeader);
          if (hop != 0 ||
              uri.toString() != release.url ||
              location == null ||
              !RegExp(r'^[!-~]+$').hasMatch(location) ||
              location.contains('\\') ||
              location.contains('#')) {
            throw _invalid;
          }
          url = Uri.parse(location);
          const cdn = {
            'release-assets.githubusercontent.com',
            'objects.githubusercontent.com'
          };
          if (!cdn.contains(url.host) ||
              !location.startsWith('https://${url.host}/') ||
              url.path.length <= 1) {
            throw _invalid;
          }
          continue;
        }
        if (response.statusCode != HttpStatus.ok ||
            (response.contentLength >= 0 &&
                response.contentLength != release.size) ||
            response.headers.contentType?.mimeType == 'text/html' ||
            (response.headers.value(HttpHeaders.contentEncodingHeader) ??
                    'identity') !=
                'identity') {
          throw _invalid;
        }
        final output = await file.open(mode: FileMode.write);
        try {
          var count = 0;
          const magic = [0x50, 0x4b, 3, 4];
          await for (final bytes in response.timeout(_timeout)) {
            _check(release);
            if (count + bytes.length > release.size) {
              throw _invalid;
            }
            for (var i = 0; i < bytes.length && count + i < magic.length; i++) {
              if (bytes[i] != magic[count + i]) {
                throw _invalid;
              }
            }
            await output.writeFrom(bytes);
            count += bytes.length;
            progress(count);
          }
          if (count != release.size) {
            throw _invalid;
          }
        } finally {
          await output.close();
        }
        return;
      } finally {
        client.close(force: true);
        _open = null;
      }
    }
    throw _invalid;
  }

  Future<File> save(WindowsRelease release, Directory directory,
      {required void Function(int route, int received) progress}) async {
    var route = 0;
    for (final uri in release.routes) {
      _check(release);
      route++;
      progress(route, 0);
      final folder = await directory.createTemp('CloudTV-');
      final file = File('${folder.path}/download.part');
      var published = false;
      try {
        await _fetch(uri, release, file, (n) => progress(route, n));
        _check(release);
        await _verifySaved(file.path, release);
        _check(release);
        final verified = await file.rename('${folder.path}/${release.name}');
        _check(release);
        published = true;
        return verified;
      } catch (_) {
        _check(release);
      } finally {
        if (!published) await folder.delete(recursive: true);
      }
    }
    throw _invalid;
  }
}
