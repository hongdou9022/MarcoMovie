"""Check promotion input identity and workflow guards without GitHub, a keystore or an Apple device."""
import hashlib
import json
from pathlib import Path
import plistlib
import struct
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import cloudtv_stage as ci


class StageTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.input = Path(tmp.name)
        self.repo = "hongdou9022/MarcoMovie"

    def pack(self, name, entries):
        f = self.input / name
        with zipfile.ZipFile(f, 'w') as z:
            for name, data in entries.items():
                z.writestr(name, data)
        digest = hashlib.sha256(f.read_bytes()).hexdigest()
        f.with_name(f.name + '.sha256').write_bytes(f"{digest}  {f.name}\n".encode('ascii'))
        return f

    def stage(self, platform, channel="stable", notes="中文说明"):
        return ci.stage(platform, channel, notes, self.input, self.input / "ready", self.repo)

    def test_windows(self):
        version = json.loads((ci.ROOT / 'flutter/edition-versions.json').read_text('utf8'))['windows']
        v, build = version['versionName'], version['buildNumber']
        major, minor, patch = map(int, v.split('-', 1)[0].split('.'))
        pe = b'MZ' + bytes(58) + struct.pack('<I', 64) + b'PE\0\0\x64\x86'
        files = {k: (pe if k in ci.X64_BINARIES else b'fixture') for k in ci.REQUIRED}
        files['cloud_tv.exe'] += struct.pack('<II4H', 0xFEEF04BD, 0x10000, minor, major, build, patch)
        files['cloud_tv.exe'] += (v + '+' + str(build) + '\0').encode('utf-16le')
        f = self.pack(f'MarcoMovie-{v}-windows-x64.zip', files)
        entry = self.stage('windows', 'preview')
        self.assertEqual(entry['build'], build)
        self.assertEqual(entry['artifacts']['x64']['size'], f.stat().st_size)
        self.assertEqual((self.input / 'ready/assets' / f.name).read_bytes(), f.read_bytes())
        with self.assertRaises(ValueError):
            ci.windows_identity(f, v, build + 1)
        for error in [{'../hidden': b'bad'}, {'cloud_tv.exe': pe}, {'data/node/node.exe': b'x'}]:
            with self.assertRaises(ValueError):
                ci.windows_identity(self.pack(f.name, {**files, **error}), v, build)
        f.with_name(f.name + '.sha256').write_text('bad')
        with self.assertRaises(ValueError):
            ci.check_file(f)

    def test_ios(self):
        fields = json.loads((ci.ROOT / 'ios/edition-versions.json').read_text('utf8'))['ios']
        name, build = fields['versionName'], fields['buildNumber']
        root = 'Payload/Example.app/'
        info = dict(CFBundleIdentifier='com.cloud.movie', CFBundleExecutable='Example',
                    CFBundleVersion=str(build), CFBundleShortVersionString=name, MinimumOSVersion='15.0')
        path = self.pack(f'MarcoMovie-{name}-ios15-unsigned.ipa',
                         {root+'Info.plist': plistlib.dumps(info), root+'Example': b'fixture'})
        entry = self.stage('ios', 'preview')
        self.assertEqual(entry['minOS'], 15)
        self.assertEqual(entry['artifacts']['arm64'], {
            'url': f'https://github.com/{self.repo}/releases/tag/cloudtv-ios-v{name}'})
        with self.assertRaises(ValueError):
            ci.ios_identity(path, name, build + 1)
        info['CFBundleIdentifier'] = 'other.product'
        with self.assertRaises(ValueError):
            ci.ios_identity(self.pack(path.name, {root+'Info.plist': plistlib.dumps(info)}), name, build)

    def test_android_never_local_test(self):
        with patch.object(ci.android, 'prepare', side_effect=ValueError('unverified')) as validate:
            with self.assertRaisesRegex(ValueError, 'unverified'):
                self.stage('android-tv', 'preview')
            validate.assert_called_once_with('android-tv', 'preview', '中文说明', False, artifact_root=self.input)
        with self.assertRaises(ValueError):
            self.stage('android-mobile', 'preview', '🎬'*1001)
        with self.assertRaises(ValueError):
            self.stage('all')
        with self.assertRaises(ValueError):
            self.stage('ios', 'build-only')
        with self.assertRaises(FileNotFoundError):
            self.stage('android-mobile')

    def test_pipeline(self):
        flow = (ci.ROOT / '.github/workflows/build-multiplatform.yml').read_text('utf8')
        self.assertIn('default: build-only', flow)
        self.assertEqual(flow.count("from scripts.android_release_identity import RELEASE_SIGNER_SHA256"), 2)
        self.assertEqual(flow.count("build-validation-*.json"), 2)
        block = flow.split('  publish-cloudtv:\n')[1].split('  publish-release:\n')[0]
        self.assertIn("github.event_name == 'workflow_dispatch'", block)
        self.assertIn("github.ref == 'refs/heads/cloudtv'", block)
        self.assertIn('environment: cloudtv-release', block)
        self.assertIn('cancel-in-progress: false', block)
        self.assertNotIn('--force', block)
        steps = ['cloudtv_stage.py', 'secrets.CLOUDTV_UPDATE_KEY_PKCS8', 'cloudtv_sign.mjs',
                 'cloudtv_publish.mjs', 'git add -- updates/index.json', 'push origin HEAD:refs/heads/cloudtv']
        positions = [block.index(k) for k in steps]
        self.assertEqual(positions, sorted(positions))


if __name__ == '__main__':
    unittest.main()
