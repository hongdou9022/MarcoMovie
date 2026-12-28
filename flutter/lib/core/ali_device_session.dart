// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
import 'dart:convert';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';

/// Pure-Dart secp256k1 device keypair & deterministic RFC 6979 ECDSA signer
/// for Alipan (`api.alipan.com` / `api.aliyundrive.com`) device sessions
/// (`x-device-id` + `x-signature` + `/users/v1/users/device/create_session`).
class AliDeviceSigner {
  AliDeviceSigner._({
    required this.deviceId,
    required BigInt privateKey,
    required this.publicKeyHex,
  }) : _privateKey = privateKey;

  /// Official Alipan Web Pan application ID used in `x-signature` payloads.
  static const String appId = '5dde4e1bdf9e4966b387ba58f4b3fdc3';

  static final BigInt _p = BigInt.parse(
    'FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F',
    radix: 16,
  );
  static final BigInt _n = BigInt.parse(
    'FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141',
    radix: 16,
  );
  static final BigInt _halfN = _n >> 1;
  static final BigInt _gx = BigInt.parse(
    '79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798',
    radix: 16,
  );
  static final BigInt _gy = BigInt.parse(
    '483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8',
    radix: 16,
  );
  static final _EcPoint _g = _EcPoint(_gx, _gy);

  final String deviceId;
  final BigInt _privateKey;

  /// Uncompressed 65-byte secp256k1 public key encoded as 130 lowercase hex chars
  /// (`04` || X || Y), suitable for Alipan `create_session`'s `pubKey` field.
  final String publicKeyHex;

  /// Derives a stable device keypair for the given [deviceId] and [userId].
  /// If [deviceId] is empty, synthesizes a deterministic 24-char identifier.
  factory AliDeviceSigner.forDevice({
    required String deviceId,
    required String userId,
  }) {
    final effectiveDeviceId = deviceId.trim().isNotEmpty
        ? deviceId.trim()
        : _deriveDeviceId(userId);
    final seedDigest = sha256
        .convert(utf8.encode('marco-alipan-secp256k1:$effectiveDeviceId:$userId'))
        .bytes;
    final raw = _bytesToBigInt(seedDigest);
    final d = (raw % (_n - BigInt.one)) + BigInt.one;
    final q = _scalarMul(d, _g);
    final pubHex =
        '04${_bigIntToHex32(q.x)}${_bigIntToHex32(q.y)}';
    return AliDeviceSigner._(
      deviceId: effectiveDeviceId,
      privateKey: d,
      publicKeyHex: pubHex,
    );
  }

  /// Signs `$appId:$deviceId:$userId:$nonce` with SHA-256 + secp256k1 ECDSA
  /// and returns Alipan's 130-char hex `x-signature` (`r(64) || s(64) || "01"`).
  String signSession({
    required String userId,
    int nonce = 0,
  }) {
    final message = '$appId:$deviceId:$userId:$nonce';
    return signMessage(message);
  }

  /// Signs an arbitrary UTF-8 [message] with SHA-256 + RFC 6979 secp256k1 ECDSA
  /// and returns `r(64 hex) || s(64 hex) || "01"`.
  String signMessage(String message) {
    final hashBytes = Uint8List.fromList(sha256.convert(utf8.encode(message)).bytes);
    final z = _bytesToBigInt(hashBytes) % _n;
    final (:k, :rPoint) = _rfc6979Nonce(_privateKey, hashBytes);
    final r = rPoint.x % _n;
    if (r == BigInt.zero) {
      throw StateError('Invalid secp256k1 signature r == 0');
    }
    var s = (k.modInverse(_n) * (z + r * _privateKey)) % _n;
    if (s == BigInt.zero) {
      throw StateError('Invalid secp256k1 signature s == 0');
    }
    // Canonical low-S form (BIP-62).
    if (s > _halfN) {
      s = _n - s;
    }
    return '${_bigIntToHex32(r)}${_bigIntToHex32(s)}01';
  }

  /// Verifies an Alipan 130-char hex [signatureHex] (`r || s || suffix`)
  /// against [message] and uncompressed [publicKeyHex] (`04 || X || Y`).
  static bool verifyMessage({
    required String message,
    required String signatureHex,
    required String publicKeyHex,
  }) {
    if (signatureHex.length != 130 ||
        publicKeyHex.length != 130 ||
        !publicKeyHex.startsWith('04')) {
      return false;
    }
    final r = BigInt.tryParse(signatureHex.substring(0, 64), radix: 16);
    final s = BigInt.tryParse(signatureHex.substring(64, 128), radix: 16);
    final qx = BigInt.tryParse(publicKeyHex.substring(2, 66), radix: 16);
    final qy = BigInt.tryParse(publicKeyHex.substring(66, 130), radix: 16);
    if (r == null || s == null || qx == null || qy == null) return false;
    if (r <= BigInt.zero || r >= _n || s <= BigInt.zero || s >= _n) {
      return false;
    }
    // Verify public key lies on curve y^2 = x^3 + 7 (mod p).
    final lhs = (qy * qy) % _p;
    final rhs = (qx.modPow(BigInt.from(3), _p) + BigInt.from(7)) % _p;
    if (lhs != rhs) return false;

    final hashBytes = sha256.convert(utf8.encode(message)).bytes;
    final z = _bytesToBigInt(hashBytes) % _n;
    final w = s.modInverse(_n);
    final u1 = (z * w) % _n;
    final u2 = (r * w) % _n;
    final p1 = _scalarMul(u1, _g);
    final p2 = _scalarMul(u2, _EcPoint(qx, qy));
    final sum = _pointAdd(p1, p2);
    if (sum.isInfinity) return false;
    return (sum.x % _n) == r;
  }

  static String _deriveDeviceId(String userId) {
    final digest = sha256.convert(utf8.encode('marco-alipan-dev:$userId')).toString();
    return digest.substring(0, 24);
  }

  /// Deterministic ECDSA nonce per RFC 6979 (Section 3.2) using HMAC-SHA256.
  /// Returns both `(k, k*G)` so callers avoid a second scalar multiplication.
  static ({BigInt k, _EcPoint rPoint}) _rfc6979Nonce(
    BigInt privateKey,
    Uint8List h1,
  ) {
    final xBytes = _bigIntToBytes32(privateKey);
    var v = Uint8List(32)..fillRange(0, 32, 0x01);
    var k = Uint8List(32); // 0x00 * 32

    Uint8List hmacSha256(Uint8List key, List<int> data) =>
        Uint8List.fromList(Hmac(sha256, key).convert(data).bytes);

    k = hmacSha256(k, [...v, 0x00, ...xBytes, ...h1]);
    v = hmacSha256(k, v);
    k = hmacSha256(k, [...v, 0x01, ...xBytes, ...h1]);
    v = hmacSha256(k, v);

    for (var attempt = 0; attempt < 64; attempt++) {
      v = hmacSha256(k, v);
      final candidate = _bytesToBigInt(v);
      if (candidate >= BigInt.one && candidate < _n) {
        final rPoint = _scalarMul(candidate, _g);
        if (rPoint.x % _n != BigInt.zero) {
          return (k: candidate, rPoint: rPoint);
        }
      }
      k = hmacSha256(k, [...v, 0x00]);
      v = hmacSha256(k, v);
    }
    throw StateError('Unable to derive RFC 6979 nonce');
  }

  static _EcPoint _pointAdd(_EcPoint p1, _EcPoint p2) {
    if (p1.isInfinity) return p2;
    if (p2.isInfinity) return p1;
    if (p1.x == p2.x) {
      if ((p1.y + p2.y) % _p == BigInt.zero) {
        return _EcPoint.infinity;
      }
      return _pointDouble(p1);
    }
    final dy = (p2.y - p1.y) % _p;
    final dx = (p2.x - p1.x) % _p;
    final lam = (dy * dx.modInverse(_p)) % _p;
    final x3 = (lam * lam - p1.x - p2.x) % _p;
    final y3 = (lam * (p1.x - x3) - p1.y) % _p;
    return _EcPoint(x3, y3);
  }

  static _EcPoint _pointDouble(_EcPoint p) {
    if (p.isInfinity || p.y == BigInt.zero) return _EcPoint.infinity;
    final num = (BigInt.from(3) * p.x * p.x) % _p;
    final den = (BigInt.two * p.y) % _p;
    final lam = (num * den.modInverse(_p)) % _p;
    final x3 = (lam * lam - BigInt.two * p.x) % _p;
    final y3 = (lam * (p.x - x3) - p.y) % _p;
    return _EcPoint(x3, y3);
  }

  static _EcPoint _scalarMul(BigInt k, _EcPoint point) {
    var result = _EcPoint.infinity;
    var addend = point;
    var n = k;
    while (n > BigInt.zero) {
      if ((n & BigInt.one) != BigInt.zero) {
        result = _pointAdd(result, addend);
      }
      addend = _pointDouble(addend);
      n >>= 1;
    }
    return result;
  }

  static BigInt _bytesToBigInt(List<int> bytes) {
    var result = BigInt.zero;
    for (final b in bytes) {
      result = (result << 8) | BigInt.from(b & 0xFF);
    }
    return result;
  }

  static Uint8List _bigIntToBytes32(BigInt value) {
    final hex = _bigIntToHex32(value);
    final out = Uint8List(32);
    for (var i = 0; i < 32; i++) {
      out[i] = int.parse(hex.substring(i * 2, i * 2 + 2), radix: 16);
    }
    return out;
  }

  static String _bigIntToHex32(BigInt value) {
    final normalized = value < BigInt.zero ? (value % _p) : value;
    return normalized.toRadixString(16).padLeft(64, '0');
  }
}

class _EcPoint {
  const _EcPoint(this._x, this._y) : isInfinity = false;
  const _EcPoint._infinity()
      : _x = null,
        _y = null,
        isInfinity = true;

  static const _EcPoint infinity = _EcPoint._infinity();

  final BigInt? _x;
  final BigInt? _y;
  final bool isInfinity;

  BigInt get x => _x!;
  BigInt get y => _y!;
}

/// Process-local mapping from hashed Alipan credentials (SHA-256) to their
/// verified `user_id` so `CloudMediaLease.isCurrent` distinguishes benign
/// same-account `refresh_token` rotation from explicit logout or switching
/// to a different Alipan account. Never stores plaintext tokens.
abstract final class AliAccountTracker {
  static const int _maxEntries = 32;
  static final Map<String, String> _credDigestToAccount = <String, String>{};

  static String _digest(String credential) =>
      sha256.convert(utf8.encode(credential.trim())).toString();

  static void record({
    required String accountId,
    required String credential,
  }) {
    final acc = accountId.trim();
    final cred = credential.trim();
    if (acc.isEmpty || cred.isEmpty) return;
    final key = _digest(cred);
    _credDigestToAccount.remove(key);
    _credDigestToAccount[key] = acc;
    while (_credDigestToAccount.length > _maxEntries) {
      _credDigestToAccount.remove(_credDigestToAccount.keys.first);
    }
  }

  static bool belongsToAccount(String accountId, String credential) {
    final acc = accountId.trim();
    final cred = credential.trim();
    if (acc.isEmpty || cred.isEmpty) return false;
    return _credDigestToAccount[_digest(cred)] == acc;
  }
}
