"""Offline CPython asset builds and packaged runtime checks. No SDK or network required."""
from contextlib import redirect_stdout
import hashlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

with patch.dict(os.environ, clear=True):
    import build_android_mobile as mobile
    import build_android_tv as tv
    import build_python_android as runtime


ARM32, ARM64 = 'armeabi-v7a', 'arm64-v8a'
PREFIX = 'assets/python-native/'
STAMP = 'runtime-version.txt'
SOURCES = {'android_runner.py': b'run = 1', 'base/spider.py': b'class Spider: pass'}


def archive_bytes(entries, alternate=False):
    data = io.BytesIO()
    with zipfile.ZipFile(data, 'w') as archive, warnings.catch_warnings():
        warnings.filterwarnings('ignore', 'Duplicate name:', UserWarning)
        for name, content in (reversed(entries) if alternate else entries):
            info = zipfile.ZipInfo(name, (2025 if alternate else 2001, 2, 3, 4, 5, 6))
            info.create_system = 0 if alternate else 3
            info.external_attr = (0o100755 if alternate else 0o100444) << 16
            info.comment = b'changed' if alternate else b''
            archive.writestr(info, content)
    return data.getvalue()


def resources(entries):
    data = archive_bytes([(PREFIX + name, content) for name, content in entries])
    return zipfile.ZipFile(io.BytesIO(data))


class RuntimeBuild(unittest.TestCase):
    def setUp(self):
        base = Path(__file__).resolve().parents[1] / 'build/al14-lab'
        base.mkdir(parents=True, exist_ok=True)
        temp = tempfile.TemporaryDirectory(prefix='ct111-', dir=base)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / 'cache'
        self.cache.mkdir()
        (self.root / 'bin').mkdir()
        (self.root / 'bin' / ('clang.exe' if os.name == 'nt' else 'clang')).touch()
        self.sources = self.root / 'src/main/assets/python-native'
        (self.sources / 'base').mkdir(parents=True)
        for name, content in SOURCES.items():
            (self.sources / name).write_bytes(content)
        self.package = [('lib/a.py', b'x = 1'), ('lib/py.typed', b''),
                        ('lib/a.pyc', b'ignored'), ('other/b.py', b'ignored')]
        self.extensions = [('_ssl.so', b'ssl'), ('zlib.so', b'zlib')]

    def stage(self, abis=(ARM32,), *, deferred=False, alternate=False, stdlib=b'PY',
              version=runtime.PYTHON_VERSION):
        def pinned(filename, content):
            path = self.cache / filename
            path.write_bytes(content)
            mtime = 1700000000 if alternate else 1100000000
            os.utime(path, (mtime, mtime))
            return 'https://offline.invalid/' + filename, hashlib.sha256(content).hexdigest()

        std = pinned(f'target-{version}-stdlib-pyc.zip', archive_bytes([('os.pyc', stdlib)]))
        deps = []
        for filename, files, dest in [('lib.zip', self.package, 'lib/'),
                                      ('ca.zip', [('lib/ca.pem', b'CA')], 'certifi/')]:
            deps.append((filename, *pinned(filename, archive_bytes(files, alternate)), 'lib/', dest))
        if alternate:
            deps.reverse()
        targets = {}
        for abi in (ARM32, ARM64):
            files = [('include/python3.11/Python.h', b'header'),
                     (f'jniLibs/{abi}/libpython3.11.so', b'libpython')]
            files.extend((f'lib-dynload/{abi}/{name}', data) for name, data in self.extensions)
            pin = pinned(f'target-{version}-{abi}.zip', archive_bytes(files, alternate))
            targets[abi] = (*pin, 'test-triple')

        def clang(command, *, check):
            self.assertTrue(check)
            Path(command[command.index('-o') + 1]).write_bytes(b'bridge')

        with (
            patch.multiple(runtime, CACHE=self.cache, DEPS_CACHE=self.cache, PURE_DEPS=deps,
                           TARGETS=targets, STDLIB=std, PYTHON_VERSION=version),
            patch.object(runtime, 'toolchain', return_value=self.root),
            patch.object(runtime, 'build_compat', side_effect=lambda ndk, path, abi: abi.encode('ascii')),
            patch.object(runtime, 'inspect_elf', return_value={'bits': 64, 'compatible_16kb': True}),
            patch('subprocess.run', side_effect=clang),
            patch('urllib.request.urlopen', side_effect=AssertionError('download')),
            patch('time.time', return_value=1730000000 if alternate else 1200000000),
            redirect_stdout(io.StringIO()),
        ):
            libs, assets = runtime.build_for_module(self.root, abis, stamp_at_packaging=deferred)
            for abi in abis:
                self.assertEqual(libs[f'lib/{abi}/libmarco_python_compat23.so'], abi.encode('ascii'))
        return {p.name: p.read_bytes() for p in (assets / 'python-native').iterdir()}

    def test_zip_bytes_ignore_clock_metadata_and_order(self):
        first = self.stage((ARM32, ARM64))
        second = self.stage((ARM64, ARM32), alternate=True)
        self.assertEqual(first, second)
        self.assertRegex(first[STAMP], rb'^[0-9a-f]{16}\n\Z')
        for name, expected in (
            ('site-packages.zip', {'lib/a.py': b'x = 1', 'lib/py.typed': b'', 'certifi/ca.pem': b'CA'}),
            (f'lib-dynload-{ARM32}.zip', dict(self.extensions)),
            (f'lib-dynload-{ARM64}.zip', dict(self.extensions)),
        ):
            with zipfile.ZipFile(io.BytesIO(first[name])) as archive:
                self.assertEqual(archive.namelist(), sorted(expected))
                for info in archive.infolist():
                    self.assertEqual(archive.read(info), expected[info.filename])
                    self.assertEqual(info.date_time, (1980, 1, 1, 0, 0, 0))
                    self.assertEqual(info.create_system, 3)
                    self.assertEqual(info.external_attr, 0o100644 << 16)
                    self.assertEqual(info.compress_type, zipfile.ZIP_DEFLATED)

    def test_each_runtime_input_invalidates_both_modes(self):
        for deferred in (False, True):
            def stamp(*args, **kwargs):
                return self.stage(*args, **kwargs, deferred=deferred)[STAMP]

            # The two fake ABI payloads are identical. Their names must still matter.
            versions = [stamp(), stamp((ARM64,)), stamp((ARM32, ARM64)),
                        stamp(version='3.11-next'), stamp(stdlib=b'PZ')]
            with patch.object(self, 'package', [('lib/a.py', b'x = 2'), ('lib/py.typed', b'')]):
                versions.append(stamp())
            with patch.object(self, 'extensions', [('_ssl.so', b'SSL'), ('zlib.so', b'zlib')]):
                versions.append(stamp())
            self.assertEqual(len(set(versions)), len(versions))
            self.assertEqual(stamp(alternate=True), versions[0])

    def test_staged_and_packaged_scripts(self):
        deferred = self.stage(deferred=True)
        stamps = []
        for source in (SOURCES, {**SOURCES, 'android_runner.py': b'run = 2'},
                       {**SOURCES, 'base/spider.py': b'class Other: pass'}):
            # TV must use the linked scripts even if the staging directory differs.
            with resources({**deferred, **source}.items()) as archive:
                seed = runtime.packaged_runtime_seed(archive, (ARM32,))
                self.assertEqual(seed, deferred[STAMP])
                final = tv.tv_python_stamp(archive, seed)
            for name, content in source.items():
                (self.sources / name).write_bytes(content)
            direct = self.stage()
            self.assertEqual(direct[STAMP], final)
            with resources({**direct, **source}.items()) as archive:
                mobile.verify_mobile_python_stamp(archive, (ARM32,))
            stamps.append(final)
        self.assertEqual(len(set(stamps)), 3)

    def test_reject_missing_duplicate_and_stale_packaged_assets(self):
        assets = {**self.stage(), **SOURCES}
        for name in assets:
            rest = [(n, data) for n, data in assets.items() if n != name]
            for changes in ([], [(name, assets[name])] * 2, [(name, b'')], [(name, b'x=9')]):
                with self.subTest(name=name, copies=len(changes)), resources(rest + changes) as archive:
                    with self.assertRaises(ValueError):
                        mobile.verify_mobile_python_stamp(archive, (ARM32,))
        for name, data in [('base/spider.py', b'x ='), (f'lib-dynload-{ARM64}.zip', b'extra')]:
            with resources({**assets, name: data}.items()) as archive, self.assertRaises(ValueError):
                mobile.verify_mobile_python_stamp(archive, (ARM32,))

    def test_reject_bad_build_inputs(self):
        with resources([]) as empty:
            for abis in ((), (ARM32, ARM32), ('unknown',)):
                with self.assertRaises(ValueError):
                    self.stage(abis)
                with self.assertRaises(ValueError):
                    runtime.packaged_runtime_seed(empty, abis)
        for attr, files in [('package', [('lib/a.pyc', b'ignored')]), ('extensions', []),
                            ('package', self.package * 2), ('extensions', self.extensions * 2),
                            ('extensions', [('_ssl.so', b'')])]:
            with self.subTest(attr=attr, files=files), patch.object(self, attr, files):
                with self.assertRaises(RuntimeError):
                    self.stage()
        (self.sources / 'base/spider.py').write_bytes(b'  ')
        with self.assertRaises(RuntimeError):
            self.stage()
        self.stage(deferred=True)


if __name__ == '__main__':
    unittest.main(verbosity=2)
