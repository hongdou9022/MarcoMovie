"""Pure-JVM & Python verification checks for Android Mobile multi-repo source compatibility."""

import base64
import builtins
import hashlib
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JDK = resolve_jdk_bin()


def verify_python_runner_shims():
    """Verify pure-Python Crypto (ARC4, RSA, PKCS1_v1_5, PKCS1_OAEP, HMAC) and pyquery shims."""
    saved_modules = {}
    for k in list(sys.modules):
        if k.startswith(('Crypto', 'pyquery', 'lxml', 'bs4')):
            saved_modules[k] = sys.modules.pop(k)

    runner_path = ROOT / 'android-mobile/src/main/assets/python-native/android_runner.py'
    spec = importlib.util.spec_from_file_location('_mm_android_runner_test', runner_path)
    runner = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runner)

    orig_import = builtins.__import__

    def blocked_import(name, *a, **kw):
        if name.split('.')[0] in ('Crypto', 'pyquery', 'lxml', 'bs4') and name not in sys.modules:
            raise ImportError('isolated shim test: ' + name)
        return orig_import(name, *a, **kw)

    builtins.__import__ = blocked_import
    try:
        runner._install_crypto_shim()
        runner._install_lxml_and_bs4_shims()
    finally:
        builtins.__import__ = orig_import

    try:
        from Crypto.Cipher import ARC4, PKCS1_OAEP, PKCS1_v1_5
        from Crypto.Hash import HMAC, SHA256
        from Crypto.PublicKey import RSA
        from pyquery import PyQuery as pq

        # RFC 6229 40-bit RC4 test vector
        ks = ARC4.new(bytes.fromhex('0102030405')).encrypt(b'\x00' * 16)
        assert ks.hex() == 'b2396305f03dc027ccc3524a0a1118a8', f'ARC4 mismatch: {ks.hex()}'
        assert ARC4.new(b'k123').decrypt(ARC4.new(b'k123').encrypt(b'sample')) == b'sample'

        # Deterministic 1024-bit RSA keypair across SPKI / PKCS#1 / PKCS#8 DER & PEM formats
        def next_prime(x):
            x |= 1
            while not all(pow(a, x - 1, x) == 1 for a in (2, 3, 5, 7, 11)):
                x += 2
            return x

        p = next_prime((1 << 511) + 1234567)
        q = next_prime((1 << 511) + 9876543)
        n = p * q
        e = 65537
        d = pow(e, -1, (p - 1) * (q - 1))

        def der_len(length):
            if length < 0x80:
                return bytes([length])
            lb = length.to_bytes((length.bit_length() + 7) // 8, 'big')
            return bytes([0x80 | len(lb)]) + lb

        def der_int(val):
            b = val.to_bytes((val.bit_length() + 8) // 8, 'big')
            return b'\x02' + der_len(len(b)) + b

        def der_seq(items):
            body = b''.join(items)
            return b'\x30' + der_len(len(body)) + body

        pkcs1_pub = der_seq([der_int(n), der_int(e)])
        alg_id = bytes.fromhex('300d06092a864886f70d0101010500')
        spki_pub = der_seq([alg_id, b'\x03' + der_len(len(pkcs1_pub) + 1) + b'\x00' + pkcs1_pub])
        pkcs1_priv = der_seq([
            der_int(0), der_int(n), der_int(e), der_int(d),
            der_int(p), der_int(q), der_int(d % (p - 1)), der_int(d % (q - 1)), der_int(pow(q, -1, p)),
        ])
        pkcs8_priv = der_seq([der_int(0), alg_id, b'\x04' + der_len(len(pkcs1_priv)) + pkcs1_priv])

        for pub_in in (
            spki_pub,
            pkcs1_pub,
            '-----BEGIN PUBLIC KEY-----\n' + base64.b64encode(spki_pub).decode() + '\n-----END PUBLIC KEY-----',
            base64.b64encode(spki_pub).decode(),
        ):
            pub_k = RSA.import_key(pub_in)
            assert pub_k.n == n and pub_k.e == e and not pub_k.has_private()

        pem_rsa_begin = '-----BEGIN ' + 'RSA PRIVATE KEY-----'
        pem_rsa_end = '-----END ' + 'RSA PRIVATE KEY-----'
        pem_p8_begin = '-----BEGIN ' + 'PRIVATE KEY-----'
        pem_p8_end = '-----END ' + 'PRIVATE KEY-----'
        for priv_in in (
            pkcs1_priv,
            pkcs8_priv,
            pem_rsa_begin + '\n' + base64.b64encode(pkcs1_priv).decode() + '\n' + pem_rsa_end,
            pem_p8_begin + '\n' + base64.b64encode(pkcs8_priv).decode() + '\n' + pem_p8_end,
        ):
            priv_k = RSA.import_key(priv_in)
            assert priv_k.n == n and priv_k.d == d and priv_k.has_private()
            payload = b'{"vod_id":"42","token":"fixture"}'
            ct15 = PKCS1_v1_5.new(priv_k.public_key()).encrypt(payload)
            assert PKCS1_v1_5.new(priv_k).decrypt(ct15, None) == payload
            ct_oaep = PKCS1_OAEP.new(priv_k.public_key(), hashAlgo=SHA256).encrypt(payload)
            assert PKCS1_OAEP.new(priv_k, hashAlgo=SHA256).decrypt(ct_oaep) == payload

        assert HMAC.new(b'k', b'v', SHA256).hexdigest() == HMAC.new(b'k', b'v', hashlib.sha256).hexdigest()

        doc = pq(
            '<div class="wrap"><ul id="nav"><li class="item"><a href="/v/1" data-id="101">片名A<span>HD</span></a></li>'
            '<li class="item"><a href="/v/2" data-id="102">片名B</a></li></ul></div>'
        )
        items = list(doc('#nav > li.item').items())
        assert len(items) == 2
        assert items[0]('a').attr('href') == '/v/1'
        assert items[0]('a').attr.href == '/v/1'
        assert doc('a[data-id="102"]').text() == '片名B'
        assert doc('li.item:eq(-1) a').attr('href') == '/v/2'
        items[0].find('span').remove()
        assert items[0]('a').text() == '片名A'
        print('PASS Python android_runner shims (ARC4, RSA, PKCS1_v1_5, PKCS1_OAEP, HMAC, pyquery)')
    finally:
        for k in list(sys.modules):
            if k.startswith(('Crypto', 'pyquery', 'lxml', 'bs4')):
                sys.modules.pop(k, None)
        sys.modules.update(saved_modules)


def main():
    verify_python_runner_shims()
    with tempfile.TemporaryDirectory(prefix='mobile-source-compat-checks-') as tmp:
        work_dir = Path(tmp)
        classes_dir = work_dir / 'classes'
        runtime_cp = compile_real_android_sources(
            classes_dir=classes_dir,
            work_dir=work_dir,
            test_sources=[ROOT / 'android-mobile/tests/SourceCompatMultiRepoChecks.java'],
        )
        run_cp = os.pathsep.join(str(p) for p in runtime_cp)
        subprocess.run(
            [
                str(JDK / ('java' + SUFFIX)),
                '-Dfile.encoding=UTF-8',
                '-cp',
                run_cp,
                'com.pilipala.marcomovie.SourceCompatMultiRepoChecks',
                str(ROOT),
            ],
            cwd=ROOT,
            check=True,
        )


if __name__ == '__main__':
    main()
