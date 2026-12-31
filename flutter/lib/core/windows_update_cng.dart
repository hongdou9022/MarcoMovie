import 'dart:ffi';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';

// Windows x64. Keep all allocations and CNG handles local to a single call.
typedef _P = Pointer<Void>;
typedef _Out = Pointer<Pointer<Void>>;

final _kernel = DynamicLibrary.open('kernel32.dll');
final _alloc =
    _kernel.lookupFunction<_P Function(Uint32, UintPtr), _P Function(int, int)>(
        'LocalAlloc');
final _free =
    _kernel.lookupFunction<_P Function(_P), _P Function(_P)>('LocalFree');

class _Buffers {
  final _owned = <_P>[];

  Pointer<T> reserve<T extends NativeType>(int bytes) {
    final p = _alloc(0x40, bytes); // LMEM_ZEROINIT
    if (p == nullptr) throw StateError('系统内存不足');
    _owned.add(p);
    return p.cast<T>();
  }

  _P bytes(List<int> value) {
    final p = reserve<Uint8>(value.length);
    p.asTypedList(value.length).setAll(0, value);
    return p.cast();
  }

  _P wide(String value) {
    final p = reserve<Uint16>(2 * (value.length + 1));
    p.asTypedList(value.length).setAll(0, value.codeUnits);
    return p.cast();
  }

  void dispose() {
    for (final p in _owned) {
      _free(p);
    }
  }
}

int windowsUpdateOsMajor() {
  final mem = _Buffers();
  try {
    final read = DynamicLibrary.open('ntdll.dll').lookupFunction<
        Int32 Function(Pointer<Uint32>),
        int Function(Pointer<Uint32>)>('RtlGetVersion');
    // RTL_OSVERSIONINFOW, including WCHAR szCSDVersion[128].
    final version = mem.reserve<Uint32>(276)..value = 276;
    if (read(version) != 0) throw StateError('无法读取 Windows 版本');
    return version[1];
  } finally {
    mem.dispose();
  }
}

final _cng = DynamicLibrary.open('bcrypt.dll');
final _open = _cng.lookupFunction<Int32 Function(_Out, _P, _P, Uint32),
    int Function(_Out, _P, _P, int)>('BCryptOpenAlgorithmProvider');
final _import = _cng.lookupFunction<
    Int32 Function(_P, _P, _P, _Out, _P, Uint32, Uint32),
    int Function(_P, _P, _P, _Out, _P, int, int)>('BCryptImportKeyPair');
final _verify = _cng.lookupFunction<
    Int32 Function(_P, _P, _P, Uint32, _P, Uint32, Uint32),
    int Function(_P, _P, _P, int, _P, int, int)>('BCryptVerifySignature');
final _destroy = _cng
    .lookupFunction<Int32 Function(_P), int Function(_P)>('BCryptDestroyKey');
final _close =
    _cng.lookupFunction<Int32 Function(_P, Uint32), int Function(_P, int)>(
        'BCryptCloseAlgorithmProvider');

bool verifyWindowsUpdateSignature(
    Uint8List payload, Uint8List signature, Uint8List modulus) {
  if (modulus.length != 384 || modulus.first < 128 || signature.length != 384) {
    return false;
  }
  final mem = _Buffers();
  try {
    final provider = mem.reserve<_P>(sizeOf<_P>());
    final key = mem.reserve<_P>(sizeOf<_P>());
    if (_open(provider, mem.wide('RSA'), nullptr, 0) != 0) return false;
    try {
      // BCRYPT_RSAKEY_BLOB header (native ULONGs), then big-endian e and n.
      final blob = Uint8List(24 + 3 + modulus.length);
      blob.buffer
          .asUint32List(0, 6)
          .setAll(0, [0x31415352, 3072, 3, 384, 0, 0]);
      blob.setAll(24, [1, 0, 1]);
      blob.setAll(27, modulus);
      if (_import(provider.value, nullptr, mem.wide('RSAPUBLICBLOB'), key,
              mem.bytes(blob), blob.length, 0) !=
          0) {
        return false;
      }
      try {
        final padding = mem.reserve<_P>(sizeOf<_P>())
          ..value = mem.wide('SHA256');
        final hash = sha256.convert(payload).bytes;
        return _verify(
                key.value,
                padding.cast(),
                mem.bytes(hash),
                hash.length,
                mem.bytes(signature),
                signature.length,
                2 /* BCRYPT_PAD_PKCS1 */) ==
            0;
      } finally {
        _destroy(key.value);
      }
    } finally {
      _close(provider.value, 0);
    }
  } finally {
    mem.dispose();
  }
}
