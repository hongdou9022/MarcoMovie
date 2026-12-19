"""Unified CPython 3 spider host for Android native JNI and Desktop stdio bridge."""
from __future__ import annotations

import base64
import hashlib
import hmac as _stdlib_hmac
from html.parser import HTMLParser
import importlib.util
import inspect
import json
import os
import re
import socket
import ssl
import sys
import tempfile
import threading
import types
from urllib.parse import urlencode

_RUNTIME_HOME = ""
_CACERT_PATH = ""
_DEFAULT_SOCKET_TIMEOUT = 12.0
_DEFAULT_REQ_TIMEOUT = (8.0, 12.0)
_SESSION_POOL = []
_SESSION_POOL_MAX = 4
_SESSION_POOL_LOCK = threading.Lock()
_NET_LOCK = threading.Lock()


def _harden_requests_library():
    with _NET_LOCK:
        try:
            socket.setdefaulttimeout(_DEFAULT_SOCKET_TIMEOUT)
        except Exception:
            pass
        try:
            import requests
            import requests.adapters
            import requests.api
            import requests.certs
            import requests.utils
        except Exception:
            return
        if _CACERT_PATH and os.path.isfile(_CACERT_PATH):
            try:
                requests.certs.where = lambda: _CACERT_PATH
                requests.adapters.DEFAULT_CA_BUNDLE_PATH = _CACERT_PATH
                requests.utils.DEFAULT_CA_BUNDLE_PATH = _CACERT_PATH
            except Exception:
                pass
        if not getattr(requests.Session.request, "_mm_patched", False):
            orig_request = requests.Session.request

            def _patched_session_request(self, method, url, *args, **kwargs):
                if len(args) <= 6 and kwargs.get("timeout") is None:
                    kwargs["timeout"] = _DEFAULT_REQ_TIMEOUT
                return orig_request(self, method, url, *args, **kwargs)

            _patched_session_request._mm_patched = True
            requests.Session.request = _patched_session_request

        if not getattr(requests.api.request, "_mm_pooled", False):
            def _acquire_session():
                with _SESSION_POOL_LOCK:
                    if _SESSION_POOL:
                        return _SESSION_POOL.pop()
                sess = requests.Session()
                adapter = requests.adapters.HTTPAdapter(pool_connections=4, pool_maxsize=4)
                sess.mount("https://", adapter)
                sess.mount("http://", adapter)
                return sess

            def _release_session(sess):
                try:
                    sess.cookies.clear()
                except Exception:
                    pass
                with _SESSION_POOL_LOCK:
                    if len(_SESSION_POOL) < _SESSION_POOL_MAX:
                        _SESSION_POOL.append(sess)
                        return
                try:
                    sess.close()
                except Exception:
                    pass

            def _pooled_api_request(method, url, **kwargs):
                sess = _acquire_session()
                try:
                    if _CACERT_PATH and os.path.isfile(_CACERT_PATH):
                        sess.verify = _CACERT_PATH
                    sess.cookies.clear()
                    return sess.request(method=method, url=url, **kwargs)
                finally:
                    _release_session(sess)

            _pooled_api_request._mm_pooled = True
            requests.api.request = _pooled_api_request
            requests.request = _pooled_api_request


def configure_runtime(home_dir: str = "", cacert_path: str = "") -> None:
    """Configure runtime directories, socket timeout, and CA roots without C setenv()."""
    global _RUNTIME_HOME, _CACERT_PATH
    _RUNTIME_HOME = home_dir or ""
    _CACERT_PATH = cacert_path or ""
    try:
        socket.setdefaulttimeout(_DEFAULT_SOCKET_TIMEOUT)
    except Exception:
        pass
    if _RUNTIME_HOME and os.path.isdir(_RUNTIME_HOME):
        try:
            tempfile.tempdir = _RUNTIME_HOME
        except Exception:
            pass
    if _CACERT_PATH and os.path.isfile(_CACERT_PATH):
        try:
            ca = _CACERT_PATH
            ssl._create_default_https_context = (
                lambda *a, **kw: ssl.create_default_context(cafile=ca)
                if not a and "cafile" not in kw
                else ssl.create_default_context(*a, **kw)
            )
        except Exception:
            pass
    _harden_requests_library()


# ---------------------------------------------------------------------------
# Pure-Python Crypto shim (AES, ARC4, RSA, PKCS1_v1_5, PKCS1_OAEP, Hash, Padding)
# ---------------------------------------------------------------------------
def _der_read_len(data: bytes, pos: int) -> tuple[int, int]:
    if pos >= len(data):
        raise ValueError("Truncated DER length")
    first = data[pos]
    pos += 1
    if first < 0x80:
        return first, pos
    num_bytes = first & 0x7F
    if num_bytes == 0 or pos + num_bytes > len(data):
        raise ValueError("Invalid DER length")
    length = int.from_bytes(data[pos:pos + num_bytes], "big")
    return length, pos + num_bytes


def _der_read_tlv(data: bytes, pos: int) -> tuple[int, bytes, int]:
    if pos >= len(data):
        raise ValueError("Truncated DER tag")
    tag = data[pos]
    length, val_start = _der_read_len(data, pos + 1)
    val_end = val_start + length
    if val_end > len(data):
        raise ValueError("Truncated DER value")
    return tag, data[val_start:val_end], val_end


def _der_parse_sequence(body: bytes) -> list[tuple[int, bytes]]:
    items = []
    pos = 0
    while pos < len(body):
        tag, val, pos = _der_read_tlv(body, pos)
        items.append((tag, val))
    return items


def _der_int(val: bytes) -> int:
    return int.from_bytes(val, "big", signed=False)


def _pem_to_der(raw_key) -> bytes:
    if isinstance(raw_key, (bytes, bytearray)):
        raw_bytes = bytes(raw_key).strip()
        if raw_bytes.startswith(b"-----BEGIN"):
            text = raw_bytes.decode("ascii", errors="ignore")
        elif raw_bytes and raw_bytes[0] == 0x30:
            return raw_bytes
        else:
            text = raw_bytes.decode("ascii", errors="ignore")
    else:
        text = str(raw_key).strip()
    lines = [
        line.strip()
        for line in text.splitlines()
        if line.strip() and not line.strip().startswith("-----")
    ]
    b64 = "".join(lines)
    pad_len = (-len(b64)) % 4
    if pad_len:
        b64 += "=" * pad_len
    return base64.b64decode(b64)


def _install_crypto_shim():
    if "Crypto.PublicKey.RSA" in sys.modules and "Crypto.Cipher.ARC4" in sys.modules:
        return
    try:
        import Crypto.Cipher.AES  # noqa: F401
        import Crypto.Cipher.ARC4  # noqa: F401
        import Crypto.PublicKey.RSA  # noqa: F401
        import Crypto.Cipher.PKCS1_v1_5  # noqa: F401
        return
    except Exception:
        pass

    try:
        import pyaes
    except Exception:
        pyaes = None

    crypto_pkg = sys.modules.get("Crypto") or types.ModuleType("Crypto")
    crypto_pkg.__path__ = []
    cipher_pkg = sys.modules.get("Crypto.Cipher") or types.ModuleType("Crypto.Cipher")
    cipher_pkg.__path__ = []
    publickey_pkg = sys.modules.get("Crypto.PublicKey") or types.ModuleType("Crypto.PublicKey")
    publickey_pkg.__path__ = []
    util_pkg = sys.modules.get("Crypto.Util") or types.ModuleType("Crypto.Util")
    util_pkg.__path__ = []
    padding_mod = sys.modules.get("Crypto.Util.Padding") or types.ModuleType("Crypto.Util.Padding")
    hash_pkg = sys.modules.get("Crypto.Hash") or types.ModuleType("Crypto.Hash")
    hash_pkg.__path__ = []
    random_mod = sys.modules.get("Crypto.Random") or types.ModuleType("Crypto.Random")
    random_mod.__path__ = []
    aes_mod = sys.modules.get("Crypto.Cipher.AES") or types.ModuleType("Crypto.Cipher.AES")
    arc4_mod = types.ModuleType("Crypto.Cipher.ARC4")
    rsa_mod = types.ModuleType("Crypto.PublicKey.RSA")
    pkcs1_v15_mod = types.ModuleType("Crypto.Cipher.PKCS1_v1_5")
    pkcs1_oaep_mod = types.ModuleType("Crypto.Cipher.PKCS1_OAEP")

    def pad(data_to_pad: bytes, block_size: int = 16, style: str = "pkcs7") -> bytes:
        padding_len = block_size - (len(data_to_pad) % block_size)
        if style == "pkcs7":
            return data_to_pad + bytes([padding_len]) * padding_len
        if style == "x923":
            return data_to_pad + b"\x00" * (padding_len - 1) + bytes([padding_len])
        if style == "iso7816":
            return data_to_pad + b"\x80" + b"\x00" * (padding_len - 1)
        raise ValueError(f"Unsupported padding style: {style}")

    def unpad(padded_data: bytes, block_size: int = 16, style: str = "pkcs7") -> bytes:
        if not padded_data or len(padded_data) % block_size != 0:
            raise ValueError("Input data is not padded")
        if style == "iso7816":
            idx = padded_data.rfind(b"\x80")
            if idx < 0 or any(b != 0 for b in padded_data[idx + 1:]):
                raise ValueError("ISO7816 padding is incorrect")
            return padded_data[:idx]
        padding_len = padded_data[-1]
        if padding_len < 1 or padding_len > block_size:
            raise ValueError("Invalid padding length")
        if style == "pkcs7" and padded_data[-padding_len:] != bytes([padding_len]) * padding_len:
            raise ValueError("PKCS7 padding is incorrect")
        return padded_data[:-padding_len]

    padding_mod.pad = pad
    padding_mod.unpad = unpad

    class _AesCipher:
        def __init__(self, key: bytes, mode: int, iv: bytes | None = None):
            if pyaes is None:
                raise RuntimeError("pyaes is unavailable for AES operations")
            self._key = bytes(key)
            self._mode = mode
            self._iv = bytes(iv) if iv is not None else b"\x00" * 16

        def encrypt(self, plaintext: bytes) -> bytes:
            data = bytes(plaintext)
            if self._mode == aes_mod.MODE_ECB:
                op = pyaes.AESModeOfOperationECB(self._key)
                out = bytearray()
                for i in range(0, len(data), 16):
                    out.extend(op.encrypt(data[i:i + 16]))
                return bytes(out)
            if self._mode == aes_mod.MODE_CBC:
                op = pyaes.AESModeOfOperationCBC(self._key, iv=self._iv)
                out = bytearray()
                for i in range(0, len(data), 16):
                    out.extend(op.encrypt(data[i:i + 16]))
                return bytes(out)
            if self._mode == aes_mod.MODE_CFB:
                op = pyaes.AESModeOfOperationCFB(self._key, iv=self._iv, segment_size=16)
                out = bytearray()
                for i in range(0, len(data), 16):
                    chunk = data[i:i + 16]
                    if len(chunk) == 16:
                        out.extend(op.encrypt(chunk))
                    else:
                        out.extend(op.encrypt(chunk + b"\x00" * (16 - len(chunk)))[:len(chunk)])
                return bytes(out)
            if self._mode == aes_mod.MODE_OFB:
                op = pyaes.AESModeOfOperationOFB(self._key, iv=self._iv)
                return op.encrypt(data)
            if self._mode == aes_mod.MODE_CTR:
                ctr = pyaes.Counter(initial_value=int.from_bytes(self._iv, "big"))
                op = pyaes.AESModeOfOperationCTR(self._key, counter=ctr)
                return op.encrypt(data)
            raise ValueError(f"Unsupported AES mode: {self._mode}")

        def decrypt(self, ciphertext: bytes) -> bytes:
            data = bytes(ciphertext)
            if self._mode == aes_mod.MODE_ECB:
                op = pyaes.AESModeOfOperationECB(self._key)
                out = bytearray()
                for i in range(0, len(data), 16):
                    out.extend(op.decrypt(data[i:i + 16]))
                return bytes(out)
            if self._mode == aes_mod.MODE_CBC:
                op = pyaes.AESModeOfOperationCBC(self._key, iv=self._iv)
                out = bytearray()
                for i in range(0, len(data), 16):
                    out.extend(op.decrypt(data[i:i + 16]))
                return bytes(out)
            if self._mode == aes_mod.MODE_CFB:
                op = pyaes.AESModeOfOperationCFB(self._key, iv=self._iv, segment_size=16)
                out = bytearray()
                for i in range(0, len(data), 16):
                    chunk = data[i:i + 16]
                    if len(chunk) == 16:
                        out.extend(op.decrypt(chunk))
                    else:
                        out.extend(op.decrypt(chunk + b"\x00" * (16 - len(chunk)))[:len(chunk)])
                return bytes(out)
            if self._mode == aes_mod.MODE_OFB:
                op = pyaes.AESModeOfOperationOFB(self._key, iv=self._iv)
                return op.decrypt(data)
            if self._mode == aes_mod.MODE_CTR:
                ctr = pyaes.Counter(initial_value=int.from_bytes(self._iv, "big"))
                op = pyaes.AESModeOfOperationCTR(self._key, counter=ctr)
                return op.decrypt(data)
            raise ValueError(f"Unsupported AES mode: {self._mode}")

    aes_mod.MODE_ECB = 1
    aes_mod.MODE_CBC = 2
    aes_mod.MODE_CFB = 3
    aes_mod.MODE_OFB = 5
    aes_mod.MODE_CTR = 6
    aes_mod.block_size = 16
    aes_mod.new = lambda key, mode, iv=None, IV=None, **kw: _AesCipher(
        key, mode, iv if iv is not None else IV
    )

    class _Arc4Cipher:
        def __init__(self, key: bytes, drop: int = 0):
            key_bytes = bytes(key)
            if not key_bytes:
                raise ValueError("ARC4 key cannot be empty")
            s = list(range(256))
            j = 0
            klen = len(key_bytes)
            for i in range(256):
                j = (j + s[i] + key_bytes[i % klen]) & 0xFF
                s[i], s[j] = s[j], s[i]
            self._s = s
            self._i = 0
            self._j = 0
            if drop > 0:
                self._stream(drop)

        def _stream(self, n: int) -> bytes:
            s = self._s
            i = self._i
            j = self._j
            out = bytearray(n)
            for idx in range(n):
                i = (i + 1) & 0xFF
                j = (j + s[i]) & 0xFF
                s[i], s[j] = s[j], s[i]
                out[idx] = s[(s[i] + s[j]) & 0xFF]
            self._i = i
            self._j = j
            return bytes(out)

        def encrypt(self, data: bytes) -> bytes:
            raw = bytes(data)
            ks = self._stream(len(raw))
            return bytes(a ^ b for a, b in zip(raw, ks))

        def decrypt(self, data: bytes) -> bytes:
            return self.encrypt(data)

    arc4_mod.key_size = range(1, 257)
    arc4_mod.new = lambda key, *a, drop=0, **kw: _Arc4Cipher(key, drop=drop)

    class _RsaKey:
        def __init__(self, n: int, e: int, d: int | None = None, p: int | None = None, q: int | None = None, u: int | None = None):
            self.n = n
            self.e = e
            self.d = d
            self.p = p
            self.q = q
            self.u = u

        def size_in_bits(self) -> int:
            return self.n.bit_length()

        def size_in_bytes(self) -> int:
            return (self.n.bit_length() + 7) // 8

        def has_private(self) -> bool:
            return self.d is not None

        def can_encrypt(self) -> bool:
            return True

        def can_sign(self) -> bool:
            return self.d is not None

        def public_key(self) -> "_RsaKey":
            return _RsaKey(self.n, self.e)

        publickey = public_key

    def _import_rsa_key(extern_key, passphrase=None) -> _RsaKey:
        der = _pem_to_der(extern_key)
        tag, body, _ = _der_read_tlv(der, 0)
        if tag != 0x30:
            raise ValueError("RSA key is not an ASN.1 SEQUENCE")
        items = _der_parse_sequence(body)
        # SubjectPublicKeyInfo: SEQUENCE { AlgorithmIdentifier, BIT STRING }
        if len(items) == 2 and items[0][0] == 0x30 and items[1][0] == 0x03:
            bit_str = items[1][1]
            if not bit_str or bit_str[0] != 0:
                raise ValueError("Invalid RSA SubjectPublicKeyInfo bitstring")
            inner_tag, inner_body, _ = _der_read_tlv(bit_str[1:], 0)
            if inner_tag != 0x30:
                raise ValueError("Invalid inner RSAPublicKey")
            pub_items = _der_parse_sequence(inner_body)
            if len(pub_items) >= 2 and pub_items[0][0] == 0x02 and pub_items[1][0] == 0x02:
                return _RsaKey(_der_int(pub_items[0][1]), _der_int(pub_items[1][1]))
        # PKCS#1 RSAPublicKey: SEQUENCE { n INTEGER, e INTEGER }
        if len(items) == 2 and items[0][0] == 0x02 and items[1][0] == 0x02:
            return _RsaKey(_der_int(items[0][1]), _der_int(items[1][1]))
        # PKCS#8 PrivateKeyInfo: SEQUENCE { version INTEGER, AlgorithmIdentifier, OCTET STRING }
        if len(items) >= 3 and items[0][0] == 0x02 and items[1][0] == 0x30 and items[2][0] == 0x04:
            inner_tag, inner_body, _ = _der_read_tlv(items[2][1], 0)
            if inner_tag != 0x30:
                raise ValueError("Invalid inner PKCS#8 RSAPrivateKey")
            items = _der_parse_sequence(inner_body)
        # PKCS#1 RSAPrivateKey: SEQUENCE { version, n, e, d, p, q, dP, dQ, qInv }
        if len(items) >= 4 and all(it[0] == 0x02 for it in items[:4]):
            n = _der_int(items[1][1])
            e = _der_int(items[2][1])
            d = _der_int(items[3][1])
            p = _der_int(items[4][1]) if len(items) > 4 and items[4][0] == 0x02 else None
            q = _der_int(items[5][1]) if len(items) > 5 and items[5][0] == 0x02 else None
            u = _der_int(items[8][1]) if len(items) > 8 and items[8][0] == 0x02 else None
            return _RsaKey(n, e, d=d, p=p, q=q, u=u)
        raise ValueError("Unsupported RSA key DER structure")

    def _construct_rsa_key(rsa_components, consistency_check=True) -> _RsaKey:
        comps = list(rsa_components)
        if len(comps) < 2:
            raise ValueError("RSA.construct requires at least (n, e)")
        n = int(comps[0])
        e = int(comps[1])
        d = int(comps[2]) if len(comps) > 2 else None
        p = int(comps[3]) if len(comps) > 3 else None
        q = int(comps[4]) if len(comps) > 4 else None
        u = int(comps[5]) if len(comps) > 5 else None
        return _RsaKey(n, e, d=d, p=p, q=q, u=u)

    rsa_mod.RsaKey = _RsaKey
    rsa_mod.import_key = _import_rsa_key
    rsa_mod.importKey = _import_rsa_key
    rsa_mod.construct = _construct_rsa_key

    class _Pkcs1V15Cipher:
        def __init__(self, key: _RsaKey, randfunc=None):
            self._key = key
            self._randfunc = randfunc or os.urandom

        def encrypt(self, message: bytes) -> bytes:
            msg = bytes(message)
            k = self._key.size_in_bytes()
            ps_len = k - len(msg) - 3
            if ps_len < 8:
                raise ValueError("Plaintext is too long for RSA PKCS1_v1_5")
            ps = bytearray()
            while len(ps) < ps_len:
                chunk = self._randfunc(ps_len - len(ps) + 16)
                for b in chunk:
                    if b != 0:
                        ps.append(b)
                        if len(ps) == ps_len:
                            break
            em = b"\x00\x02" + bytes(ps) + b"\x00" + msg
            m_int = int.from_bytes(em, "big")
            exp = self._key.e if self._key.e is not None else self._key.d
            c_int = pow(m_int, exp, self._key.n)
            return c_int.to_bytes(k, "big")

        def decrypt(self, ciphertext: bytes, sentinel, expected_pt_len: int = 0):
            ct = bytes(ciphertext)
            k = self._key.size_in_bytes()
            if len(ct) != k:
                return sentinel
            c_int = int.from_bytes(ct, "big")
            if c_int >= self._key.n:
                return sentinel
            exp = self._key.d if self._key.d is not None else self._key.e
            m_int = pow(c_int, exp, self._key.n)
            em = m_int.to_bytes(k, "big")
            if em[0] != 0x00 or em[1] not in (0x01, 0x02):
                return sentinel
            sep = em.find(b"\x00", 2)
            if sep < 10:
                return sentinel
            pt = em[sep + 1:]
            if expected_pt_len and len(pt) != expected_pt_len:
                return sentinel
            return pt

    pkcs1_v15_mod.PKCS115_Cipher = _Pkcs1V15Cipher
    pkcs1_v15_mod.new = lambda key, randfunc=None: _Pkcs1V15Cipher(key, randfunc=randfunc)

    def _mgf1(seed: bytes, mask_len: int, hash_ctor) -> bytes:
        out = bytearray()
        counter = 0
        while len(out) < mask_len:
            h = hash_ctor(seed + counter.to_bytes(4, "big"))
            out.extend(h.digest())
            counter += 1
        return bytes(out[:mask_len])

    class _Pkcs1OaepCipher:
        def __init__(self, key: _RsaKey, hashAlgo=None, mgfunc=None, label: bytes = b"", randfunc=None):
            self._key = key
            self._hash_ctor = (lambda d=b"": hashAlgo.new(d)) if hashAlgo is not None else hashlib.sha1
            self._mgf = mgfunc or (lambda seed, mlen: _mgf1(seed, mlen, self._hash_ctor))
            self._label = bytes(label or b"")
            self._randfunc = randfunc or os.urandom

        def encrypt(self, message: bytes) -> bytes:
            msg = bytes(message)
            k = self._key.size_in_bytes()
            lhash = self._hash_ctor(self._label).digest()
            hlen = len(lhash)
            if len(msg) > k - 2 * hlen - 2:
                raise ValueError("Plaintext is too long for RSA OAEP")
            ps = b"\x00" * (k - len(msg) - 2 * hlen - 2)
            db = lhash + ps + b"\x01" + msg
            seed = self._randfunc(hlen)
            db_mask = self._mgf(seed, k - hlen - 1)
            masked_db = bytes(a ^ b for a, b in zip(db, db_mask))
            seed_mask = self._mgf(masked_db, hlen)
            masked_seed = bytes(a ^ b for a, b in zip(seed, seed_mask))
            em = b"\x00" + masked_seed + masked_db
            return pow(int.from_bytes(em, "big"), self._key.e, self._key.n).to_bytes(k, "big")

        def decrypt(self, ciphertext: bytes) -> bytes:
            ct = bytes(ciphertext)
            k = self._key.size_in_bytes()
            lhash = self._hash_ctor(self._label).digest()
            hlen = len(lhash)
            if len(ct) != k or self._key.d is None:
                raise ValueError("Incorrect OAEP decryption")
            em = pow(int.from_bytes(ct, "big"), self._key.d, self._key.n).to_bytes(k, "big")
            if em[0] != 0x00:
                raise ValueError("Incorrect OAEP decryption")
            masked_seed = em[1:1 + hlen]
            masked_db = em[1 + hlen:]
            seed_mask = self._mgf(masked_db, hlen)
            seed = bytes(a ^ b for a, b in zip(masked_seed, seed_mask))
            db_mask = self._mgf(seed, k - hlen - 1)
            db = bytes(a ^ b for a, b in zip(masked_db, db_mask))
            if db[:hlen] != lhash:
                raise ValueError("Incorrect OAEP decryption")
            idx = hlen
            while idx < len(db) and db[idx] == 0x00:
                idx += 1
            if idx >= len(db) or db[idx] != 0x01:
                raise ValueError("Incorrect OAEP decryption")
            return db[idx + 1:]

    pkcs1_oaep_mod.PKCS1OAEP_Cipher = _Pkcs1OaepCipher
    pkcs1_oaep_mod.new = lambda key, hashAlgo=None, mgfunc=None, label=b"", randfunc=None: _Pkcs1OaepCipher(
        key, hashAlgo=hashAlgo, mgfunc=mgfunc, label=label, randfunc=randfunc
    )

    def _make_hash_mod(name: str, ctor):
        mod = types.ModuleType(f"Crypto.Hash.{name}")
        mod.new = lambda data=b"": ctor(data)
        mod.digest_size = ctor().digest_size
        mod.block_size = ctor().block_size
        return mod

    md5_mod = _make_hash_mod("MD5", hashlib.md5)
    sha1_mod = _make_hash_mod("SHA1", hashlib.sha1)
    sha224_mod = _make_hash_mod("SHA224", hashlib.sha224)
    sha256_mod = _make_hash_mod("SHA256", hashlib.sha256)
    sha384_mod = _make_hash_mod("SHA384", hashlib.sha384)
    sha512_mod = _make_hash_mod("SHA512", hashlib.sha512)
    hmac_mod = types.ModuleType("Crypto.Hash.HMAC")
    hmac_mod.new = lambda key, msg=b"", digestmod=None: _stdlib_hmac.new(
        bytes(key),
        bytes(msg) if msg else b"",
        digestmod=(
            digestmod.new
            if hasattr(digestmod, "new")
            else (digestmod or hashlib.md5)
        ),
    )

    random_mod.get_random_bytes = os.urandom

    cipher_pkg.AES = aes_mod
    cipher_pkg.ARC4 = arc4_mod
    cipher_pkg.PKCS1_v1_5 = pkcs1_v15_mod
    cipher_pkg.PKCS1_OAEP = pkcs1_oaep_mod
    publickey_pkg.RSA = rsa_mod
    util_pkg.Padding = padding_mod
    hash_pkg.MD5 = md5_mod
    hash_pkg.SHA = sha1_mod
    hash_pkg.SHA1 = sha1_mod
    hash_pkg.SHA224 = sha224_mod
    hash_pkg.SHA256 = sha256_mod
    hash_pkg.SHA384 = sha384_mod
    hash_pkg.SHA512 = sha512_mod
    hash_pkg.HMAC = hmac_mod
    crypto_pkg.Cipher = cipher_pkg
    crypto_pkg.PublicKey = publickey_pkg
    crypto_pkg.Util = util_pkg
    crypto_pkg.Hash = hash_pkg
    crypto_pkg.Random = random_mod

    sys.modules["Crypto"] = crypto_pkg
    sys.modules["Crypto.Cipher"] = cipher_pkg
    sys.modules["Crypto.Cipher.AES"] = aes_mod
    sys.modules["Crypto.Cipher.ARC4"] = arc4_mod
    sys.modules["Crypto.Cipher.PKCS1_v1_5"] = pkcs1_v15_mod
    sys.modules["Crypto.Cipher.PKCS1_OAEP"] = pkcs1_oaep_mod
    sys.modules["Crypto.PublicKey"] = publickey_pkg
    sys.modules["Crypto.PublicKey.RSA"] = rsa_mod
    sys.modules["Crypto.Util"] = util_pkg
    sys.modules["Crypto.Util.Padding"] = padding_mod
    sys.modules["Crypto.Hash"] = hash_pkg
    sys.modules["Crypto.Hash.MD5"] = md5_mod
    sys.modules["Crypto.Hash.SHA"] = sha1_mod
    sys.modules["Crypto.Hash.SHA1"] = sha1_mod
    sys.modules["Crypto.Hash.SHA224"] = sha224_mod
    sys.modules["Crypto.Hash.SHA256"] = sha256_mod
    sys.modules["Crypto.Hash.SHA384"] = sha384_mod
    sys.modules["Crypto.Hash.SHA512"] = sha512_mod
    sys.modules["Crypto.Hash.HMAC"] = hmac_mod
    sys.modules["Crypto.Random"] = random_mod


# ---------------------------------------------------------------------------
# Pure-Python lxml.etree (HTML + XPath) and bs4 fallback (when absent)
# ---------------------------------------------------------------------------
_VOID_TAGS = frozenset(
    "area base br col embed hr img input link meta param source track wbr".split()
)


class _HtmlNode:
    def __init__(self, tag: str, attrs: dict[str, str] | None = None, parent: "_HtmlNode | None" = None):
        self.tag = tag.lower()
        self.attrib: dict[str, str] = dict(attrs or {})
        self.parent = parent
        self.children: list[_HtmlNode] = []
        self.text_parts: list[str] = []
        self.tail_parts: list[str] = []

    @property
    def text(self) -> str | None:
        val = "".join(self.text_parts)
        return val if val else None

    @property
    def tail(self) -> str | None:
        val = "".join(self.tail_parts)
        return val if val else None

    def get(self, key: str, default=None):
        return self.attrib.get(key, default)

    def itertext(self):
        if self.text_parts:
            yield "".join(self.text_parts)
        for child in self.children:
            yield from child.itertext()
            if child.tail_parts:
                yield "".join(child.tail_parts)

    def full_text(self) -> str:
        return "".join(self.itertext())

    def descendants(self):
        for child in self.children:
            yield child
            yield from child.descendants()

    def inner_html(self) -> str:
        parts = []
        if self.text_parts:
            parts.append("".join(self.text_parts))
        for child in self.children:
            parts.append(child.outer_html())
            if child.tail_parts:
                parts.append("".join(child.tail_parts))
        return "".join(parts)

    def outer_html(self) -> str:
        attr_str = "".join(
            f' {k}="{str(v).replace("&", "&amp;").replace(chr(34), "&quot;")}"'
            for k, v in self.attrib.items()
        )
        if self.tag in _VOID_TAGS:
            return f"<{self.tag}{attr_str}>"
        return f"<{self.tag}{attr_str}>{self.inner_html()}</{self.tag}>"

    def xpath(self, expr: str):
        expr = expr.strip()
        if not expr:
            return []
        if "|" in expr:
            out = []
            for branch in expr.split("|"):
                out.extend(self.xpath(branch.strip()))
            return out
        if expr.startswith("string(") and expr.endswith(")"):
            inner = self.xpath(expr[7:-1].strip())
            if not inner:
                return ""
            first = inner[0]
            return first.full_text() if isinstance(first, _HtmlNode) else str(first)

        # Tokenize steps preserving // vs /
        steps = []
        i = 0
        n = len(expr)
        if expr.startswith("."):
            i = 1
        while i < n:
            if expr.startswith("//", i):
                axis = "//"
                i += 2
            elif expr[i] == "/":
                axis = "/"
                i += 1
            else:
                axis = "/"
            start = i
            bracket_depth = 0
            quote_char = None
            while i < n:
                ch = expr[i]
                if quote_char:
                    if ch == quote_char:
                        quote_char = None
                elif ch in ("'", '"'):
                    quote_char = ch
                elif ch == "[":
                    bracket_depth += 1
                elif ch == "]":
                    bracket_depth = max(0, bracket_depth - 1)
                elif ch == "/" and bracket_depth == 0:
                    break
                i += 1
            steps.append((axis, expr[start:i]))

        current: list = [self]
        for axis, step in steps:
            if not step or step == ".":
                continue
            if step == "..":
                current = [node.parent for node in current if isinstance(node, _HtmlNode) and node.parent is not None]
                continue
            if step == "text()":
                out = []
                for node in current:
                    if isinstance(node, _HtmlNode):
                        if axis == "//":
                            for t in node.itertext():
                                if t:
                                    out.append(t)
                        else:
                            if node.text:
                                out.append(node.text)
                            for ch in node.children:
                                if ch.tail:
                                    out.append(ch.tail)
                current = out
                continue
            if step.startswith("@"):
                attr = step[1:]
                out = []
                for node in current:
                    if isinstance(node, _HtmlNode) and attr in node.attrib:
                        out.append(node.attrib[attr])
                current = out
                continue

            m = re.match(r"^([a-zA-Z0-9_:*.-]+)(.*)$", step)
            if not m:
                return []
            tag_name = m.group(1).lower()
            pred_raw = m.group(2)
            predicates = re.findall(r"\[([^\]]+)\]", pred_raw)

            next_nodes: list[_HtmlNode] = []
            for node in current:
                if not isinstance(node, _HtmlNode):
                    continue
                pool = list(node.descendants()) if axis == "//" else list(node.children)
                matched = [c for c in pool if tag_name == "*" or c.tag == tag_name]
                for pred in predicates:
                    matched = _apply_xpath_predicate(matched, pred.strip())
                next_nodes.extend(matched)
            current = next_nodes
        return current

    def __iter__(self):
        return iter(self.children)


def _apply_xpath_predicate(nodes: list[_HtmlNode], pred: str) -> list[_HtmlNode]:
    if not nodes:
        return []
    if pred.isdigit():
        idx = int(pred) - 1
        return [nodes[idx]] if 0 <= idx < len(nodes) else []
    if pred == "last()":
        return [nodes[-1]]
    m = re.match(r"^position\(\)\s*([<>]=?|=)\s*(\d+)$", pred)
    if m:
        op, num = m.group(1), int(m.group(2))
        out = []
        for i, n in enumerate(nodes, 1):
            if (op == "=" and i == num) or (op == ">" and i > num) or (op == ">=" and i >= num) or (op == "<" and i < num) or (op == "<=" and i <= num):
                out.append(n)
        return out
    m = re.match(r"^@([a-zA-Z0-9_:-]+)\s*=\s*['\"]([^'\"]*)['\"]$", pred)
    if m:
        k, v = m.group(1), m.group(2)
        return [n for n in nodes if n.attrib.get(k) == v]
    m = re.match(r"^contains\(\s*@([a-zA-Z0-9_:-]+)\s*,\s*['\"]([^'\"]*)['\"]\s*\)$", pred)
    if m:
        k, v = m.group(1), m.group(2)
        return [n for n in nodes if v in n.attrib.get(k, "")]
    m = re.match(r"^contains\(\s*(?:text\(\)|\.)\s*,\s*['\"]([^'\"]*)['\"]\s*\)$", pred)
    if m:
        v = m.group(1)
        return [n for n in nodes if v in n.full_text()]
    m = re.match(r"^@([a-zA-Z0-9_:-]+)$", pred)
    if m:
        k = m.group(1)
        return [n for n in nodes if k in n.attrib]
    return nodes


class _TreeBuilder(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.root = _HtmlNode("html")
        self.stack = [self.root]

    def handle_starttag(self, tag, attrs):
        tag_l = tag.lower()
        attr_map = {k.lower(): (v if v is not None else "") for k, v in attrs}
        node = _HtmlNode(tag_l, attr_map, parent=self.stack[-1])
        self.stack[-1].children.append(node)
        if tag_l not in _VOID_TAGS:
            self.stack.append(node)

    def handle_endtag(self, tag):
        tag_l = tag.lower()
        for i in range(len(self.stack) - 1, 0, -1):
            if self.stack[i].tag == tag_l:
                del self.stack[i:]
                break

    def handle_data(self, data):
        parent = self.stack[-1]
        if parent.children:
            parent.children[-1].tail_parts.append(data)
        else:
            parent.text_parts.append(data)


def _parse_html(content) -> _HtmlNode:
    if isinstance(content, bytes):
        content = content.decode("utf-8", errors="replace")
    builder = _TreeBuilder()
    builder.feed(str(content or ""))
    builder.close()
    return builder.root


def _css_match_simple(node: _HtmlNode, simple: str) -> bool:
    if not simple or simple == "*":
        return True
    s = simple.strip()
    s = re.sub(r":(?:first|last|eq\(-?\d+\)|gt\(-?\d+\)|lt\(-?\d+\))$", "", s)
    if not s or s == "*":
        return True
    tag_m = re.match(r"^([a-zA-Z0-9_-]+)", s)
    if tag_m and node.tag != tag_m.group(1).lower():
        return False
    id_m = re.search(r"#([a-zA-Z0-9_-]+)", s)
    if id_m and node.attrib.get("id") != id_m.group(1):
        return False
    for cls in re.findall(r"\.([a-zA-Z0-9_-]+)", s):
        if cls not in node.attrib.get("class", "").split():
            return False
    for attr_m in re.finditer(r"\[([a-zA-Z0-9_:-]+)(?:([*^$|~]?=)['\"]?([^'\"\]]*)['\"]?)?\]", s):
        ak, op, av = attr_m.group(1).lower(), attr_m.group(2), attr_m.group(3)
        if ak not in node.attrib:
            return False
        actual = node.attrib.get(ak, "")
        if op == "=" and actual != av:
            return False
        if op == "*=" and av not in actual:
            return False
        if op == "^=" and not actual.startswith(av):
            return False
        if op == "$=" and not actual.endswith(av):
            return False
        if op == "~=" and av not in actual.split():
            return False
    return True


def _css_select_nodes(roots: list[_HtmlNode], selector: str) -> list[_HtmlNode]:
    if not selector or not selector.strip():
        return list(roots)
    out: list[_HtmlNode] = []
    seen: set[int] = set()
    for branch in selector.split(","):
        branch = branch.strip()
        if not branch:
            continue
        tokens = re.findall(r">|\S+", branch)
        current = list(roots)
        direct_child = False
        for tok in tokens:
            if tok == ">":
                direct_child = True
                continue
            pseudo_m = re.search(r":(first|last|eq\((-?\d+)\)|gt\((-?\d+)\)|lt\((-?\d+)\))$", tok)
            base_tok = tok[:pseudo_m.start()] if pseudo_m else tok
            nxt: list[_HtmlNode] = []
            nxt_seen: set[int] = set()
            for root in current:
                pool = root.children if direct_child else root.descendants()
                for cand in pool:
                    if id(cand) not in nxt_seen and _css_match_simple(cand, base_tok):
                        nxt_seen.add(id(cand))
                        nxt.append(cand)
            direct_child = False
            if pseudo_m and nxt:
                p = pseudo_m.group(1)
                if p == "first":
                    nxt = [nxt[0]]
                elif p == "last":
                    nxt = [nxt[-1]]
                elif pseudo_m.group(2) is not None:
                    idx = int(pseudo_m.group(2))
                    actual = len(nxt) + idx if idx < 0 else idx
                    nxt = [nxt[actual]] if 0 <= actual < len(nxt) else []
                elif pseudo_m.group(3) is not None:
                    idx = int(pseudo_m.group(3))
                    nxt = nxt[idx + 1:]
                elif pseudo_m.group(4) is not None:
                    idx = int(pseudo_m.group(4))
                    nxt = nxt[:idx]
            current = nxt
            if not current:
                break
        for node in current:
            if id(node) not in seen:
                seen.add(id(node))
                out.append(node)
    return out


def _install_lxml_and_bs4_shims():
    if "lxml.etree" not in sys.modules:
        try:
            import lxml.etree  # noqa: F401
        except Exception:
            lxml_pkg = types.ModuleType("lxml")
            lxml_pkg.__path__ = []
            etree_mod = types.ModuleType("lxml.etree")
            html_mod = types.ModuleType("lxml.html")
            etree_mod.HTML = _parse_html
            etree_mod.fromstring = _parse_html
            etree_mod.tostring = lambda node, encoding="unicode", method="html", **kw: (
                node.full_text() if method == "text" else node.outer_html()
            )
            html_mod.fromstring = _parse_html
            lxml_pkg.etree = etree_mod
            lxml_pkg.html = html_mod
            sys.modules["lxml"] = lxml_pkg
            sys.modules["lxml.etree"] = etree_mod
            sys.modules["lxml.html"] = html_mod

    if "bs4" not in sys.modules:
        try:
            import bs4  # noqa: F401
        except Exception:
            bs4_mod = types.ModuleType("bs4")

            class _TagWrap:
                def __init__(self, node: _HtmlNode):
                    self._node = node

                @property
                def name(self):
                    return self._node.tag

                @property
                def attrs(self):
                    return self._node.attrib

                @property
                def text(self):
                    return self._node.full_text()

                def get_text(self, separator="", strip=False):
                    txt = separator.join(self._node.itertext())
                    return txt.strip() if strip else txt

                def get(self, key, default=None):
                    return self._node.attrib.get(key, default)

                def __getitem__(self, key):
                    return self._node.attrib[key]

                def find_all(self, name=None, attrs=None, class_=None, id=None, limit=None, **kw):
                    filters = dict(attrs or {})
                    if class_ is not None:
                        filters["class"] = class_
                    if id is not None:
                        filters["id"] = id
                    for k, v in kw.items():
                        filters[k.rstrip("_")] = v
                    out = []
                    for n in self._node.descendants():
                        if name and n.tag != str(name).lower():
                            continue
                        ok = True
                        for fk, fv in filters.items():
                            actual = n.attrib.get(fk, "")
                            if callable(fv):
                                if not fv(actual):
                                    ok = False
                                    break
                            elif fk == "class":
                                classes = actual.split()
                                if str(fv) not in classes and str(fv) != actual:
                                    ok = False
                                    break
                            elif actual != str(fv):
                                ok = False
                                break
                        if ok:
                            out.append(_TagWrap(n))
                            if limit and len(out) >= limit:
                                break
                    return out

                def find(self, name=None, attrs=None, class_=None, id=None, **kw):
                    res = self.find_all(name=name, attrs=attrs, class_=class_, id=id, limit=1, **kw)
                    return res[0] if res else None

                def select(self, selector: str):
                    # Basic tag / #id / .class / descendant CSS selector support
                    parts = [p.strip() for p in selector.split() if p.strip()]
                    nodes = [self._node]
                    for part in parts:
                        nxt = []
                        tag = None
                        req_id = None
                        req_classes = []
                        m = re.match(r"^([a-zA-Z0-9_-]+)?", part)
                        if m and m.group(1):
                            tag = m.group(1).lower()
                        id_m = re.search(r"#([a-zA-Z0-9_-]+)", part)
                        if id_m:
                            req_id = id_m.group(1)
                        req_classes = re.findall(r"\.([a-zA-Z0-9_-]+)", part)
                        for root in nodes:
                            for d in root.descendants():
                                if tag and d.tag != tag:
                                    continue
                                if req_id and d.attrib.get("id") != req_id:
                                    continue
                                if req_classes:
                                    cls_set = set(d.attrib.get("class", "").split())
                                    if not all(c in cls_set for c in req_classes):
                                        continue
                                nxt.append(d)
                        nodes = nxt
                    return [_TagWrap(n) for n in nodes]

                def select_one(self, selector: str):
                    res = self.select(selector)
                    return res[0] if res else None

            class BeautifulSoup(_TagWrap):
                def __init__(self, markup="", features="html.parser", **kw):
                    super().__init__(_parse_html(markup))

            bs4_mod.BeautifulSoup = BeautifulSoup
            sys.modules["bs4"] = bs4_mod

    if "pyquery" not in sys.modules:
        try:
            import pyquery  # noqa: F401
        except Exception:
            pq_mod = types.ModuleType("pyquery")

            class _AttrProxy:
                def __init__(self, owner: "PyQuery"):
                    self._owner = owner

                def __call__(self, name: str, value=None):
                    if not self._owner._nodes:
                        return None if value is None else self._owner
                    if value is None:
                        return self._owner._nodes[0].attrib.get(str(name).lower())
                    for n in self._owner._nodes:
                        n.attrib[str(name).lower()] = str(value)
                    return self._owner

                def __getattr__(self, name: str):
                    return self(name)

                def __getitem__(self, name: str):
                    return self(name)

            class PyQuery:
                def __init__(self, context=None, **kw):
                    if context is None:
                        self._nodes: list[_HtmlNode] = []
                    elif isinstance(context, PyQuery):
                        self._nodes = list(context._nodes)
                    elif isinstance(context, _HtmlNode):
                        self._nodes = [context]
                    elif isinstance(context, (list, tuple)):
                        self._nodes = [n for n in context if isinstance(n, _HtmlNode)]
                    else:
                        self._nodes = [_parse_html(context)]
                    self.attr = _AttrProxy(self)

                @property
                def length(self) -> int:
                    return len(self._nodes)

                def __len__(self) -> int:
                    return len(self._nodes)

                def __bool__(self) -> bool:
                    return bool(self._nodes)

                def __call__(self, selector: str) -> "PyQuery":
                    return self.find(selector)

                def __iter__(self):
                    return iter(self._nodes)

                def __getitem__(self, item):
                    if isinstance(item, slice):
                        return PyQuery(self._nodes[item])
                    return self._nodes[item]

                def __str__(self) -> str:
                    return self.outer_html()

                def find(self, selector: str) -> "PyQuery":
                    return PyQuery(_css_select_nodes(self._nodes, selector))

                def items(self, selector: str | None = None):
                    target = self.find(selector) if selector else self
                    for node in target._nodes:
                        yield PyQuery(node)

                def eq(self, index: int) -> "PyQuery":
                    actual = len(self._nodes) + index if index < 0 else index
                    if 0 <= actual < len(self._nodes):
                        return PyQuery(self._nodes[actual])
                    return PyQuery()

                def children(self, selector: str | None = None) -> "PyQuery":
                    kids = []
                    for n in self._nodes:
                        kids.extend(n.children)
                    if selector:
                        kids = [k for k in kids if _css_match_simple(k, selector)]
                    return PyQuery(kids)

                def parent(self) -> "PyQuery":
                    parents = []
                    seen = set()
                    for n in self._nodes:
                        if n.parent is not None and id(n.parent) not in seen:
                            seen.add(id(n.parent))
                            parents.append(n.parent)
                    return PyQuery(parents)

                def siblings(self, selector: str | None = None) -> "PyQuery":
                    sibs = []
                    seen = set()
                    for n in self._nodes:
                        if n.parent is None:
                            continue
                        for ch in n.parent.children:
                            if ch is not n and id(ch) not in seen:
                                if not selector or _css_match_simple(ch, selector):
                                    seen.add(id(ch))
                                    sibs.append(ch)
                    return PyQuery(sibs)

                def next(self) -> "PyQuery":
                    res = []
                    for n in self._nodes:
                        if n.parent is None:
                            continue
                        ch = n.parent.children
                        try:
                            idx = ch.index(n)
                            if idx + 1 < len(ch):
                                res.append(ch[idx + 1])
                        except ValueError:
                            pass
                    return PyQuery(res)

                def prev(self) -> "PyQuery":
                    res = []
                    for n in self._nodes:
                        if n.parent is None:
                            continue
                        ch = n.parent.children
                        try:
                            idx = ch.index(n)
                            if idx > 0:
                                res.append(ch[idx - 1])
                        except ValueError:
                            pass
                    return PyQuery(res)

                def filter(self, selector: str) -> "PyQuery":
                    return PyQuery([n for n in self._nodes if _css_match_simple(n, selector)])

                def remove(self, selector: str | None = None) -> "PyQuery":
                    targets = _css_select_nodes(self._nodes, selector) if selector else list(self._nodes)
                    for t in targets:
                        if t.parent is not None and t in t.parent.children:
                            t.parent.children.remove(t)
                    return self

                def text(self, squash_space: bool = True) -> str:
                    raw = " ".join(n.full_text() for n in self._nodes)
                    return re.sub(r"\s+", " ", raw).strip() if squash_space else raw

                def html(self) -> str:
                    if not self._nodes:
                        return ""
                    return self._nodes[0].inner_html()

                def outer_html(self) -> str:
                    return "".join(n.outer_html() for n in self._nodes)

            pq_mod.PyQuery = PyQuery
            sys.modules["pyquery"] = pq_mod


# ---------------------------------------------------------------------------
# Spider host state & compatibility shims
# ---------------------------------------------------------------------------
class _ProxyHostAdapter:
    def __init__(self):
        self._tls = threading.local()

    def set_base(self, base_url: str):
        self._tls.base_url = base_url or ""

    def proxy_url(self, params=None, local=True, legacy=False):
        base = getattr(self._tls, "base_url", "") or "http://127.0.0.1:9978/proxy?do=py"
        if not params:
            return base
        if isinstance(params, dict):
            q = urlencode(params)
            sep = "&" if "?" in base else "?"
            return f"{base}{sep}{q}" if q else base
        return base


_PROXY_HOST = _ProxyHostAdapter()


def _install_requests_fallback():
    if "requests" in sys.modules:
        return
    try:
        import requests  # noqa: F401
        return
    except Exception:
        pass
    import urllib.request
    import urllib.error
    import urllib.parse

    req_mod = types.ModuleType("requests")

    class _Response:
        def __init__(self, status_code: int, headers: dict[str, str], content: bytes, url: str):
            self.status_code = status_code
            self.headers = headers
            self.content = content
            self.url = url
            self.encoding = "utf-8"

        @property
        def text(self) -> str:
            return self.content.decode(self.encoding or "utf-8", errors="replace")

        def json(self):
            return json.loads(self.text)

    def _do_request(method: str, url: str, params=None, data=None, json_body=None, headers=None, timeout=15, **kw):
        if params:
            sep = "&" if "?" in url else "?"
            url = f"{url}{sep}{urllib.parse.urlencode(params)}"
        req_headers = dict(headers or {})
        body = None
        if json_body is not None:
            body = json.dumps(json_body).encode("utf-8")
            req_headers.setdefault("Content-Type", "application/json")
        elif data is not None:
            if isinstance(data, dict):
                body = urllib.parse.urlencode(data).encode("utf-8")
                req_headers.setdefault("Content-Type", "application/x-www-form-urlencoded")
            elif isinstance(data, bytes):
                body = data
            else:
                body = str(data).encode("utf-8")
        request = urllib.request.Request(url, data=body, headers=req_headers, method=method.upper())
        try:
            with urllib.request.urlopen(request, timeout=timeout or 15) as resp:
                return _Response(resp.status, dict(resp.headers.items()), resp.read(), resp.geturl())
        except urllib.error.HTTPError as err:
            return _Response(err.code, dict(err.headers.items()) if err.headers else {}, err.read(), url)

    class Session:
        def __init__(self):
            self.headers: dict[str, str] = {}

        def request(self, method: str, url: str, headers=None, **kw):
            merged = dict(self.headers)
            if headers:
                merged.update(headers)
            return _do_request(method, url, headers=merged, **kw)

        def get(self, url: str, **kw):
            return self.request("GET", url, **kw)

        def post(self, url: str, **kw):
            return self.request("POST", url, **kw)

    req_mod.request = _do_request
    req_mod.get = lambda url, **kw: _do_request("GET", url, **kw)
    req_mod.post = lambda url, **kw: _do_request("POST", url, **kw)
    req_mod.Session = Session
    sys.modules["requests"] = req_mod


def _install_spider_base_shims():
    _install_requests_fallback()
    import base.spider as spider_mod

    spider_mod._HOST = _PROXY_HOST
    if not hasattr(spider_mod.Spider, "getDependence"):
        spider_mod.Spider.getDependence = lambda self: []
    if not hasattr(spider_mod.Spider, "loadSpider"):
        spider_mod.Spider.loadSpider = lambda self, name: None
    if not hasattr(spider_mod.Spider, "setCache"):
        spider_mod.Spider.setCache = lambda self, key, value: None
    if not hasattr(spider_mod.Spider, "getCache"):
        spider_mod.Spider.getCache = lambda self, key: None

    if "base.localProxy" not in sys.modules:
        lp_mod = types.ModuleType("base.localProxy")

        class Proxy:
            @staticmethod
            def getUrl():
                return _PROXY_HOST.proxy_url()

        lp_mod.Proxy = Proxy
        sys.modules["base.localProxy"] = lp_mod


_SHIMS_READY = False
_SHIM_LOCK = threading.Lock()


def _ensure_shims():
    global _SHIMS_READY
    if _SHIMS_READY:
        return
    with _SHIM_LOCK:
        if _SHIMS_READY:
            return
        _install_crypto_shim()
        _install_lxml_and_bs4_shims()
        _install_spider_base_shims()
        _harden_requests_library()
        _SHIMS_READY = True


class _SpiderEntry:
    def __init__(self, instance, script_path: str, proxy_base: str):
        self.instance = instance
        self.script_path = script_path
        self.proxy_base = proxy_base
        self.lock = threading.RLock()


MAX_SPIDERS = 24
_SPIDERS: dict[str, _SpiderEntry] = {}
_SPIDERS_LOCK = threading.Lock()
_LOAD_LOCK = threading.RLock()


def _load_spider_instance(site_key: str, script_path: str, ext_json: str, proxy_base: str):
    with _LOAD_LOCK:
        _ensure_shims()
        script_dir = os.path.dirname(os.path.abspath(script_path))
        if script_dir and script_dir not in sys.path:
            sys.path.insert(0, script_dir)
        mod_name = f"_mm_spider_{hashlib.sha256((site_key + ':' + script_path).encode('utf-8')).hexdigest()[:16]}"
        spec = importlib.util.spec_from_file_location(mod_name, script_path)
        if spec is None or spec.loader is None:
            raise RuntimeError(f"Cannot load Python spider module: {script_path}")
        module = importlib.util.module_from_spec(spec)
        sys.modules[mod_name] = module
        spec.loader.exec_module(module)

        import base.spider as spider_mod

        spider_cls = getattr(module, "Spider", None)
        if not inspect.isclass(spider_cls):
            for _, obj in inspect.getmembers(module, inspect.isclass):
                if obj is not spider_mod.Spider and issubclass(obj, spider_mod.Spider):
                    spider_cls = obj
                    break
        if not inspect.isclass(spider_cls):
            raise RuntimeError("Python source does not define a Spider class")

        _PROXY_HOST.set_base(proxy_base)
        instance = spider_cls()
        if hasattr(instance, "init") and callable(instance.init):
            sig = inspect.signature(instance.init)
            if len(sig.parameters) == 0:
                instance.init()
            else:
                instance.init(ext_json or "")
        return _SpiderEntry(instance, script_path, proxy_base)


def _get_or_create(site_key: str, script_path: str, ext_json: str, proxy_base: str) -> _SpiderEntry:
    with _SPIDERS_LOCK:
        entry = _SPIDERS.get(site_key)
        if entry is not None and entry.script_path == script_path:
            if proxy_base:
                entry.proxy_base = proxy_base
            # Touch LRU order
            del _SPIDERS[site_key]
            _SPIDERS[site_key] = entry
            return entry
    created = _load_spider_instance(site_key, script_path, ext_json, proxy_base)
    evicted: list[_SpiderEntry] = []
    with _SPIDERS_LOCK:
        prev = _SPIDERS.pop(site_key, None)
        if prev is not None and prev is not created:
            evicted.append(prev)
        _SPIDERS[site_key] = created
        while len(_SPIDERS) > MAX_SPIDERS:
            oldest_key = next(iter(_SPIDERS))
            if oldest_key == site_key:
                break
            old_entry = _SPIDERS.pop(oldest_key, None)
            if old_entry is not None:
                evicted.append(old_entry)
    for old_entry in evicted:
        destroy = getattr(old_entry.instance, "destroy", None)
        if callable(destroy):
            try:
                destroy()
            except Exception:
                pass
    return created


def _encode_result(val) -> str:
    if val is None:
        return "{}"
    if isinstance(val, str):
        return val
    return json.dumps(val, ensure_ascii=False)


def call_spider(
    site_key: str,
    script_path: str,
    ext_json: str,
    proxy_base: str,
    method_name: str,
    args_json: str,
) -> str:
    try:
        entry = _get_or_create(site_key, script_path, ext_json, proxy_base)
        args = json.loads(args_json) if args_json else []
        if not isinstance(args, list):
            args = [args]
        with entry.lock:
            _PROXY_HOST.set_base(entry.proxy_base)
            if method_name == "init":
                return json.dumps({"ok": True, "data": "ok"}, ensure_ascii=False)
            fn = getattr(entry.instance, method_name, None)
            if fn is None and method_name == "action":
                return json.dumps({"ok": False, "error": "Spider does not implement action"}, ensure_ascii=False)
            if not callable(fn):
                return json.dumps({"ok": False, "error": f"Missing spider method: {method_name}"}, ensure_ascii=False)
            # Match argument arity gently for 2-arg vs 3-arg searchContent(key, quick[, pg])
            try:
                sig = inspect.signature(fn)
                has_varargs = any(p.kind == inspect.Parameter.VAR_POSITIONAL for p in sig.parameters.values())
                if not has_varargs and len(args) > len(sig.parameters):
                    args = args[:len(sig.parameters)]
            except Exception:
                pass
            res = fn(*args)
            return json.dumps({"ok": True, "data": _encode_result(res)}, ensure_ascii=False)
    except Exception as exc:
        return json.dumps({"ok": False, "error": f"{type(exc).__name__}: {exc}"}, ensure_ascii=False)


def call_proxy(site_key: str, params_json: str) -> str:
    try:
        with _SPIDERS_LOCK:
            entry = _SPIDERS.get(site_key)
        if entry is None:
            return json.dumps({"ok": False, "error": "Python spider session not active"}, ensure_ascii=False)
        params = json.loads(params_json) if params_json else {}
        with entry.lock:
            _PROXY_HOST.set_base(entry.proxy_base)
            fn = getattr(entry.instance, "localProxy", None) or getattr(entry.instance, "proxy", None)
            if not callable(fn):
                return json.dumps({"ok": False, "error": "Spider has no localProxy"}, ensure_ascii=False)
            result = fn(params)
            if not isinstance(result, (list, tuple)) or len(result) < 3:
                return json.dumps({"ok": False, "error": "Invalid localProxy return value"}, ensure_ascii=False)
            code = int(result[0])
            mime = str(result[1] or "application/octet-stream")
            raw_body = result[2]
            headers = result[3] if len(result) > 3 and isinstance(result[3], dict) else {}
            if isinstance(raw_body, bytes):
                body_bytes = raw_body
            elif isinstance(raw_body, bytearray):
                body_bytes = bytes(raw_body)
            elif raw_body is None:
                body_bytes = b""
            else:
                body_bytes = str(raw_body).encode("utf-8")
            return json.dumps(
                {
                    "ok": True,
                    "code": code,
                    "mime": mime,
                    "body_b64": base64.b64encode(body_bytes).decode("ascii"),
                    "headers": {str(k): str(v) for k, v in headers.items()},
                },
                ensure_ascii=False,
            )
    except Exception as exc:
        return json.dumps({"ok": False, "error": f"{type(exc).__name__}: {exc}"}, ensure_ascii=False)


def release_spider(site_key: str) -> None:
    with _SPIDERS_LOCK:
        entry = _SPIDERS.pop(site_key, None)
    if entry is not None:
        destroy = getattr(entry.instance, "destroy", None)
        if callable(destroy):
            try:
                destroy()
            except Exception:
                pass


def _stdio_loop():
    """Line-delimited JSON-RPC bridge for Desktop Flutter (Windows/macOS/Linux)."""
    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue
        req_id = ""
        try:
            req = json.loads(line)
            req_id = str(req.get("id", ""))
            op = req.get("op", "")
            if op == "ping":
                resp = {"id": req_id, "ok": True, "version": sys.version.split()[0]}
            elif op == "call":
                raw = call_spider(
                    str(req.get("siteKey", "")),
                    str(req.get("scriptPath", "")),
                    str(req.get("ext", "")),
                    str(req.get("proxyBase", "")),
                    str(req.get("method", "")),
                    json.dumps(req.get("args", []), ensure_ascii=False),
                )
                parsed = json.loads(raw)
                parsed["id"] = req_id
                resp = parsed
            elif op == "proxy":
                raw = call_proxy(
                    str(req.get("siteKey", "")),
                    json.dumps(req.get("params", {}), ensure_ascii=False),
                )
                parsed = json.loads(raw)
                parsed["id"] = req_id
                resp = parsed
            elif op == "release":
                release_spider(str(req.get("siteKey", "")))
                resp = {"id": req_id, "ok": True}
            elif op == "quit":
                resp = {"id": req_id, "ok": True}
                sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
                sys.stdout.flush()
                break
            else:
                resp = {"id": req_id, "ok": False, "error": f"Unknown op: {op}"}
        except Exception as exc:
            resp = {"id": req_id, "ok": False, "error": f"{type(exc).__name__}: {exc}"}
        sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    if "--stdio" in sys.argv:
        _stdio_loop()
