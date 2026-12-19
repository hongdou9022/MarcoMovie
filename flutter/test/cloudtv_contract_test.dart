import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/cms_parser.dart';
import 'package:marco_movie/core/secure_credential_store.dart';

class _TestBackend implements SecureStorageBackend {
  final values = <String, String>{};
  @override
  Future<String?> read(String key) async => values[key];
  @override
  Future<void> write(String key, String value) async {
    values[key] = value;
  }

  @override
  Future<void> delete(String key) async {
    values.remove(key);
  }
}

void main() {
  test('two desktop vault clients observe rotation and revocation after acquiring a lock', () async {
    final root = await Directory.systemTemp.createTemp('ct_vault_test_');
    addTearDown(() => root.delete(recursive: true));
    final shared = _TestBackend();
    final first = DefaultSecureCredentialStore(
      dataDirectory: root,
      backend: shared,
    );
    final second = DefaultSecureCredentialStore(
      dataDirectory: root,
      backend: shared,
    );
    await first.write('test-session', 'initial');
    expect(await second.read('test-session'), 'initial');
    await first.write('test-session', 'rotated');
    expect(await second.readFresh('test-session'), 'rotated');
    await first.delete('test-session');
    expect(await second.readFresh('test-session'), isNull);
  });

  test('actual Windows parser consumes full web fixture preserving raw source identity', () {
    final raw = File('../web/contracts/fixtures/compatible.json')
        .readAsStringSync();
    final data = jsonDecode(raw) as Map<String, dynamic>;
    final expected = (data['sites'] as List)
        .cast<Map>()
        .map((v) => v['key'])
        .toList();
    final a = CmsParser.parseConfig(
      raw,
      origin: 'https://catalog.example.invalid/config.json',
    );
    final b = CmsParser.parseConfig(
      raw,
      origin: 'https://catalog.example.invalid/config.json',
    );
    expect(expected, isNotEmpty);
    expect(a.sites.map((s) => s.key), expected);
    expect(a.sites.map((s) => s.key), b.sites.map((s) => s.key));
  });
}
