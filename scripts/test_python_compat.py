"""Offline CT-114 checks. Pass --cache PATH to read an existing tools/python-android."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from build_catpaw_android import toolchain
from build_python_android import CACHE, PYTHON_VERSION, TARGETS
from build_python_compat import build_compat
from native_elf import inspect_elf

SCRIPTS = Path(__file__).resolve().parent
SONAME = 'libmarco_python_compat23.so'
ABIS = {
    'armeabi-v7a': ('arm-linux-androideabi', 32, 40, {'lockf64', 'preadv64', 'pwritev64', 'prlimit'}),
    'arm64-v8a': ('aarch64-linux-android', 64, 183, {'lockf', 'preadv', 'pwritev'}),
}
CACHE_DIR = CACHE


def dynamic_symbols(report):
    imports, exports = set(), set()
    for line in report.splitlines():
        fields = line.split()
        if len(fields) >= 8 and fields[0].endswith(':') and fields[4] in ('GLOBAL', 'WEAK'):
            (imports if fields[6] == 'UND' else exports).add(fields[7])
    return imports, exports


class PythonCompat(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        base = SCRIPTS.parent / 'build/al14-lab'
        base.mkdir(parents=True, exist_ok=True)
        temp = tempfile.TemporaryDirectory(dir=base, prefix='ct114-')
        cls.addClassCleanup(temp.cleanup)
        cls.root = Path(temp.name)
        env = patch.dict(os.environ, {k: temp.name for k in ('TEMP', 'TMP', 'TMPDIR')})
        env.start()
        cls.addClassCleanup(env.stop)
        cls.ndk = toolchain()
        cls.bin = cls.ndk / 'bin'
        cls.readelf = cls.bin / ('llvm-readelf.exe' if os.name == 'nt' else 'llvm-readelf')

    def report(self, *paths, extra=()):
        return subprocess.check_output([self.readelf, '-W', '--dyn-syms', *extra, *paths],
                                       encoding='utf-8')

    def test_reject_unsupported_before_build(self):
        output = self.root / 'invalid'
        for abi in ('x86', 'x86_64', '', '../arm64-v8a'):
            with self.assertRaises(ValueError):
                build_compat(self.ndk, output, abi)
        self.assertFalse(output.exists())

    def test_api23_elf(self):
        for abi, (triple, bits, machine, files) in ABIS.items():
            with self.subTest(abi=abi):
                exports = files | {'if_nameindex', 'if_freenameindex'}
                data = build_compat(self.ndk, self.root, abi)
                lib = self.root / 'so' / abi / SONAME
                self.assertEqual(data, lib.read_bytes())
                elf = inspect_elf(data)
                self.assertEqual((elf['bits'], elf['machine']), (bits, machine))
                self.assertTrue(elf['compatible_16kb'])
                report = self.report(lib, extra=('-d', '-V', '-n'))
                self.assertRegex(report, r'NT_ANDROID_TYPE_IDENT\s+description data: 17 00 00 00')
                self.assertRegex(report, r'\(FLAGS_1\)[^\n]*\bGLOBAL\b')
                self.assertEqual(re.findall(r'\(SONAME\).*?\[(.*?)\]', report), [SONAME])
                self.assertEqual(re.findall(r'\(NEEDED\).*?\[(.*?)\]', report), ['libc.so'])
                self.assertNotRegex(report, r'\((?:VERDEF|TEXTREL|RPATH|RUNPATH)\)|LIBC_N')
                imports, defined = dynamic_symbols(report)
                self.assertEqual(defined, exports)
                self.assertEqual(report.count('(*global*)'), len(exports))
                self.assertIn('syscall@LIBC', imports)
                self.assertEqual('prlimit64@LIBC' in imports, bits == 32)
                sysroot = self.ndk / 'sysroot/usr/lib' / triple
                _, api23 = dynamic_symbols(self.report(sysroot / '23/libc.so'))
                _, api24 = dynamic_symbols(self.report(sysroot / '24/libc.so'))
                self.assertFalse(imports - {name.replace('@@', '@') for name in api23})
                self.assertFalse(exports & {name.split('@')[0] for name in api23})
                self.assertTrue({name + '@@LIBC_N' for name in exports} <= api24)

    def test_pinned_runtime(self):
        # Never fetch, import or execute an archive member. Compare every versioned
        # bionic reference in both the JNI libraries and the extension modules.
        for abi, (triple, _, _, files) in ABIS.items():
            with self.subTest(abi=abi):
                archive = CACHE_DIR / f'target-{PYTHON_VERSION}-{abi}.zip'
                self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), TARGETS[abi][1])
                folder = self.root / abi
                folder.mkdir()
                with zipfile.ZipFile(archive) as z:
                    for i, member in enumerate(z.infolist()):
                        if member.filename.endswith('.so'):
                            (folder / f'{i}.so').write_bytes(z.read(member))
                libs = list(folder.glob('*.so'))
                self.assertTrue(libs)
                imports, _ = dynamic_symbols(self.report(*libs))
                sysroot = self.ndk / 'sysroot/usr/lib' / triple / '23'
                libraries = ('libc.so', 'libdl.so', 'libm.so', 'libz.so')
                _, system = dynamic_symbols(self.report(*(sysroot / lib for lib in libraries)))
                required = {name for name in imports if '@LIBC' in name}
                missing = required - {name.replace('@@', '@') for name in system}
                expected = files | {'if_nameindex', 'if_freenameindex'}
                self.assertEqual(missing, {name + '@LIBC_N' for name in expected})
                self.assertEqual('prlimit@LIBC' in required, abi == 'arm64-v8a')

    @unittest.skipUnless(os.name == 'nt', 'freestanding Windows host runner')
    def test_host_functions(self):
        # Preserve Android ILP32 and LP64 types in LLVM bitcode before emitting
        # Windows objects (Windows x64 itself uses 32-bit long). No CRT or SDK.
        clang = self.bin / 'clang.exe'
        for arch in ('i686', 'x86_64'):
            with self.subTest(arch=arch):
                bc = self.root / f'{arch}.bc'
                obj = bc.with_suffix('.obj')
                exe = bc.with_suffix('.exe')
                subprocess.run([
                    clang, f'--target={arch}-linux-android23', '-Wall', '-Wextra', '-Werror',
                    '-std=c11', '-O2', '-ffreestanding', '-fno-stack-protector', '-emit-llvm', '-c',
                    SCRIPTS / 'native/test_python_api23_compat.c', '-o', bc,
                ], check=True)
                subprocess.run([clang, f'--target={arch}-pc-windows-msvc', '-Wno-override-module',
                                '-c', bc, '-o', obj], check=True)
                subprocess.run([self.bin / 'ld.lld.exe', '-flavor', 'link', '/nodefaultlib',
                                '/subsystem:console', '/entry:check_compat', f'/out:{exe}', obj], check=True)
                result = subprocess.run([exe], timeout=10)
                self.assertEqual(result.returncode, 0, f'test_python_api23_compat.c:{result.returncode}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, add_help=False)
    parser.add_argument('--cache', type=Path, default=CACHE)
    args, remaining = parser.parse_known_args()
    CACHE_DIR = args.cache
    unittest.main(argv=[sys.argv[0], *remaining])
