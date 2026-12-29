"""Offline regression checks for Windows installer input and portable ZIP parity."""
from pathlib import Path
import tempfile
import unittest
import warnings
import zipfile

from verify_windows_package import NATIVE_MANIFEST, REQUIRED, X64_BINARIES, check_release, verify_package


MANIFEST = b'{"format-version":[1,0,0],"native-assets":{}}'
PE_HEADER = b'MZ' + bytes(58) + (64).to_bytes(4, 'little') + b'PE\0\0\x64\x86'


class WindowsPackageTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.release = Path(temp.name) / 'Release'
        self.archive = Path(temp.name) / 'portable.zip'
        self.files = {name: b'fixture' for name in REQUIRED}
        self.files.update(dict.fromkeys(X64_BINARIES, PE_HEADER))
        self.files[NATIVE_MANIFEST] = self.files['native_assets.json'] = MANIFEST
        self.files['data/python/Lib/site-packages/sample.py'] = b'wrapped'
        for name, content in self.files.items():
            path = self.release / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)

    def pack(self):
        with zipfile.ZipFile(self.archive, 'w') as package:
            for name, content in self.files.items():
                package.writestr(name, content)

    def test_complete_package_allows_empty_native_assets_map(self):
        self.pack()
        self.assertEqual(verify_package(self.release, self.archive), len(self.files))

    def test_rejects_missing_or_empty_runtime_before_comparing_zip(self):
        for name in (
            'dartjni.dll', 'native_assets.json', NATIVE_MANIFEST, 'data/node/node.exe',
            'data/python/python.exe', 'data/python/marco_host/desktop_runner.py',
            'data/node/danmu/danmu_runner.cjs', 'data/node/danmu/engine.js',
            'data/node/danmu/protocol.js', 'data/node/danmu/NOTICE.txt',
            'data/node/danmu/LICENSE.danmu_api',
        ):
            with self.subTest(name=name):
                path = self.release / name
                path.unlink()
                with self.assertRaisesRegex(ValueError, 'Missing or empty'):
                    check_release(self.release)
                path.write_bytes(b'')
                with self.assertRaisesRegex(ValueError, 'Missing or empty'):
                    check_release(self.release)
                path.write_bytes(self.files[name])

    def test_rejects_wrong_jni_architecture(self):
        (self.release / 'dartjni.dll').write_bytes(PE_HEADER[:-2] + b'\x64\xaa')
        with self.assertRaisesRegex(ValueError, 'x64.*dartjni'):
            check_release(self.release)

    def test_rejects_test_manifest_or_invalid_release_manifest(self):
        (self.release / 'native_assets.json').write_bytes(b'{}')
        with self.assertRaisesRegex(ValueError, 'differs'):
            check_release(self.release)
        (self.release / NATIVE_MANIFEST).write_bytes(b'{}')
        with self.assertRaisesRegex(ValueError, 'Invalid Flutter'):
            check_release(self.release)

    def test_rejects_zip_missing_file_even_outside_required_list(self):
        del self.files['data/python/Lib/site-packages/sample.py']
        self.pack()
        with self.assertRaisesRegex(ValueError, 'Missing ZIP file.*sample.py'):
            verify_package(self.release, self.archive)

    def test_rejects_same_size_danmu_substitution_with_valid_crc(self):
        self.files['data/node/danmu/engine.js'] = b'changed'
        self.pack()
        with self.assertRaisesRegex(ValueError, 'differs.*engine.js'):
            verify_package(self.release, self.archive)

    def test_rejects_duplicate_entry_with_different_separators(self):
        self.files[r'data\node\node.exe'] = PE_HEADER
        # zipfile normalizes the separators while writing on Windows.
        with warnings.catch_warnings():
            warnings.filterwarnings('ignore', message='Duplicate name:', category=UserWarning)
            self.pack()
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            verify_package(self.release, self.archive)

    def test_reads_each_member_and_checks_crc(self):
        self.pack()
        self.archive.write_bytes(self.archive.read_bytes().replace(b'wrapped', b'corrupt', 1))
        with self.assertRaisesRegex(zipfile.BadZipFile, 'CRC'):
            verify_package(self.release, self.archive)


if __name__ == '__main__':
    unittest.main()
