"""Offline CT-58 tests. --built uses dev APKs. --probe also checks packaged probe splits."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZIP_DEFLATED

import cloudtv_release as ota
from ct58.fixture import fixture_library
from ct58.stubs import sources

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('MARCOMOVIE_JDK') or os.environ.get('JAVA_HOME', 'missing-jdk')) / 'bin'
SDK = Path(os.environ.get('MARCOMOVIE_BUILD_TOOLS', 'missing-build-tools'))


def run(*args, cwd):
    return subprocess.check_output(args, cwd=cwd, encoding='utf8', errors='replace')


class OfflineRelease:
    use_built = False
    use_probe = False

    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory(prefix='ct58-')
        cls.addClassCleanup(tmp.cleanup)
        cls.root = Path(tmp.name)
        cls.platform = 'android-' + cls.edition
        cls.pkg = ota.PACKAGES[cls.platform]
        cls.module = ROOT / cls.platform
        cls.reports = cls.root / cls.platform / 'build'
        cls.reports.mkdir(parents=True)
        (cls.root / 'dist').mkdir()
        versions = (cls.module / 'edition-versions.json').read_bytes()
        (cls.reports.parent / 'edition-versions.json').write_bytes(versions)
        cls.version = json.loads(versions)[cls.platform]
        override = 'MARCOMOVIE_ANDROID_JAR' if cls.edition == 'mobile' else 'MARCOMOVIE_TV_ANDROID_JAR'
        platform = 'android-35' if cls.edition == 'mobile' else 'android-36'
        cls.sdk_jar = Path(os.environ.get(override) or ROOT / 'tools' / platform / 'android.jar')
        cls.prefix = 'mobile_' if cls.edition == 'mobile' else ''
        cls.keys = [cls.root / f'{name}.p12' for name in ('local', 'other')]
        for key in cls.keys:
            run(JDK / 'keytool', '-genkeypair', '-alias', 'fixture', '-keystore', key,
                '-storepass', 'fixture', '-keypass', 'fixture', '-keyalg', 'RSA', '-validity', '3',
                '-dname', f'CN=CT58 {cls.edition} {key.stem}', cwd=cls.root)
        cls.apks = {}
        for abi in ota.ABIS:
            name = ota.package_name(cls.version['versionName'], cls.edition, abi)
            path = cls.root / 'dist' / name
            cert = cls.build(path, abi, cls.keys[0])
            cls.apks[abi] = path
            sha = hashlib.sha256(path.read_bytes()).hexdigest()
            path.with_suffix('.apk.sha256').write_text(f'{sha}  {name}\n', encoding='ascii')
            report = dict(edition=cls.edition, module=cls.platform, abi=abi, package=cls.pkg,
                          min_sdk=23, signature_verified=True, zipalign_verified=True,
                          signing='independent local development key; not a store release', signer_sha256=cert)
            fields = dict(apk=name, sha256=sha, bytes=path.stat().st_size,
                          version=cls.version['versionName'], version_code=cls.version['versionCode'])
            report.update({cls.prefix + k: v for k, v in fields.items()})
            (cls.reports / f'build-validation-{abi}.json').write_text(json.dumps(report), encoding='utf8')
        cls.cert = cert
        cls.wrong = cls.root / 'wrong.apk'
        cls.other_cert = cls.build(cls.wrong, ota.ABIS[0], cls.keys[1])
        cls.unsigned = cls.root / 'unsigned-test.apk'
        cls.unsigned.write_bytes((cls.root / 'aligned.apk').read_bytes())
        cls.expected = dict(package=cls.pkg, edition=cls.edition, minSdk=23, **cls.version)
        with patch.object(ota, 'ROOT', cls.root):
            cls.feed = json.loads(ota.prepare(cls.platform, 'preview', 'CT-58', True)[0])

    @classmethod
    def build(cls, path, abi, key, *, package=None, edition=None, lib_abi=None, major=0, code=None):
        # Never install. Use the public native dependency already pinned by this edition.
        package = package or cls.pkg
        edition = edition or cls.edition
        code = cls.version['versionCode'] if code is None else code
        high = f'android:versionCodeMajor="{major}"' if major else ''
        manifest = cls.root / 'AndroidManifest.xml'
        manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="{package}" {high} android:versionName="{cls.version["versionName"]}"
            android:versionCode="{code}">
            <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
            <application android:hasCode="false" android:testOnly="true" android:label="CT58 fixture">
                <meta-data android:name="{package}.EDITION" android:value="{edition}"/>
            </application></manifest>''', encoding='utf8')
        unsigned = cls.root / 'unsigned.apk'
        aligned = cls.root / 'aligned.apk'
        run(SDK / 'aapt2', 'link', '-o', unsigned, '--manifest', manifest, '-I', cls.sdk_jar, cwd=cls.root)
        with ZipFile(unsigned, 'a') as apk:
            apk.writestr(f'lib/{abi}/libfixture.so', fixture_library(cls.edition, lib_abi or abi), ZIP_DEFLATED)
        run(SDK / 'zipalign', '-f', '4', unsigned, aligned, cwd=cls.root)
        signer = [JDK / 'java', '-jar', SDK / 'lib/apksigner.jar']
        run(*signer, 'sign', '--ks', key, '--ks-pass', 'pass:fixture',
            '--v4-signing-enabled', 'false', '--out', path, aligned, cwd=cls.root)
        out = run(*signer, 'verify', '--print-certs', path, cwd=cls.root)
        return next(line.split()[-1] for line in out.splitlines() if 'certificate SHA-256 digest:' in line)

    def setUp(self):
        root = patch.object(ota, 'ROOT', self.root)
        root.start()
        self.addCleanup(root.stop)

    def test_development_is_not_release(self):
        with self.assertRaisesRegex(ValueError, 'cannot be stable'):
            ota.prepare(self.platform, 'stable', '', True)
        report = self.reports / f'build-validation-{ota.ABIS[0]}.json'
        before = report.read_bytes()
        self.addCleanup(report.write_bytes, before)
        forged = dict(json.loads(before), signing='release-verified signing key')
        report.write_text(json.dumps(forged), encoding='utf8')
        for channel in ota.CHANNELS:
            with self.assertRaisesRegex(ValueError, 'release signing required'):
                ota.prepare(self.platform, channel, '', False)
        forged['signer_sha256'] = ota.RELEASE_SIGNER_SHA256
        report.write_text(json.dumps(forged), encoding='utf8')
        with self.assertRaisesRegex(ValueError, 'signer does not match'):
            ota.prepare(self.platform, 'preview', '', True)

    def test_unsigned_apk_and_wrong_checksum(self):
        abi = ota.ABIS[0]
        with self.assertRaisesRegex(ValueError, 'signature verification failed'):
            ota.verify_apk(self.unsigned, abi, self.expected)
        sidecar = self.apks[abi].with_suffix('.apk.sha256')
        self.addCleanup(sidecar.write_bytes, sidecar.read_bytes())
        sidecar.write_text('0' * 64 + '  ' + self.apks[abi].name, encoding='ascii')
        with self.assertRaisesRegex(ValueError, 'checksum sidecar'):
            ota.prepare(self.platform, 'preview', '', True)

    def test_manifest_and_native_payload(self):
        abi, other = ota.ABIS
        for kwargs, reason in [
            ({'package': 'local.ct58.foreign'}, 'identity'),
            ({'edition': 'tv' if self.edition == 'mobile' else 'mobile'}, 'edition'),
            ({'lib_abi': other}, 'architecture'),
            ({'major': 1}, 'versionCodeMajor'),
            ({'code': 0x7fffffff}, 'Unsupported Android versionCode'),
        ]:
            bad = self.root / 'bad.apk'
            self.build(bad, abi, self.keys[0], **kwargs)
            with self.assertRaisesRegex(ValueError, reason):
                ota.verify_apk(bad, abi, self.expected)
        with self.assertRaisesRegex(ValueError, 'architecture'):
            ota.verify_apk(self.apks[other], abi, self.expected)
        with self.assertRaisesRegex(ValueError, 'manifest mismatch'):
            ota.verify_apk(self.apks[abi], abi, dict(self.expected, versionCode=1))

    def test_reserved_version(self):
        version_file = self.reports.parent / 'edition-versions.json'
        self.addCleanup(version_file.write_bytes, version_file.read_bytes())
        for code, reason in [(0x7fffffff, 'invalid version'), (0x7ffffffe, 'stale or mismatched')]:
            version_file.write_text(json.dumps({self.platform: dict(self.version, versionCode=code)}), 'utf8')
            with self.assertRaisesRegex(ValueError, reason):
                ota.prepare(self.platform, 'preview', '', True)

    def test_reject_mixed_signers(self):
        abi = ota.ABIS[0]
        path = self.apks[abi]
        checksum = path.with_suffix('.apk.sha256')
        report = self.reports / f'build-validation-{abi}.json'
        for file in (path, checksum, report):
            self.addCleanup(file.write_bytes, file.read_bytes())
        path.write_bytes(self.wrong.read_bytes())
        with self.assertRaisesRegex(ValueError, 'stale or mismatched'):
            ota.prepare(self.platform, 'preview', '', True)
        sha = hashlib.sha256(path.read_bytes()).hexdigest()
        checksum.write_text(f'{sha}  {path.name}\n', encoding='ascii')
        fields = json.loads(report.read_bytes())
        fields.update({self.prefix+'bytes': path.stat().st_size, self.prefix+'sha256': sha,
                       'signer_sha256': self.other_cert})
        report.write_text(json.dumps(fields), encoding='utf8')
        with self.assertRaisesRegex(ValueError, 'mixed signers'):
            ota.prepare(self.platform, 'preview', '', True)

    def test_local_preview_and_failed_recheck(self):
        name = self.platform + '-preview.json'
        production = self.root / 'updates' / name
        production.parent.mkdir(exist_ok=True)
        production.write_bytes(b'untouched')
        self.addCleanup(production.unlink)
        preview = self.root / 'dist/local-ota' / name
        args = ['cloudtv_release.py', self.platform, '--local-test']
        with patch.object(sys, 'argv', args):
            ota.main()
            before = preview.read_bytes()
            self.assertEqual(json.loads(before), dict(self.feed, notes=''))
            path = self.apks[ota.ABIS[1]]
            self.addCleanup(path.write_bytes, path.read_bytes())
            path.write_bytes(self.wrong.read_bytes())
            with self.assertRaisesRegex(ValueError, 'stale or mismatched'):
                ota.main()
            self.assertEqual(preview.read_bytes(), before)
            self.assertEqual(production.read_bytes(), b'untouched')

    def test_previous_index(self):
        path = self.root / 'updates' / f'{self.platform}-preview.json'
        path.parent.mkdir(exist_ok=True)
        path.write_text(json.dumps(self.feed), encoding='utf8')
        self.addCleanup(path.unlink)
        ota.check_previous(dict(self.feed, notes='revised'))
        ota.check_previous(dict(self.feed, channel='stable'))
        with self.assertRaisesRegex(ValueError, 'rollback'):
            ota.check_previous(dict(self.feed, versionCode=1, versionName='0.0.1'))
        for changed in [dict(artifacts={}), dict(versionName='0.0.2'), dict(versionCode=999)]:
            with self.assertRaisesRegex(ValueError, 'cannot replace'):
                ota.check_previous(dict(self.feed, **changed))
        with self.assertRaisesRegex(ValueError, 'cannot replace'):
            ota.check_previous(dict(self.feed, channel='stable', artifacts={}))

    def probe_splits(self, host):
        # Reproduce a 32-bit-only last build with a native-free test host. Never
        # use a developer's signing configuration or the module's private folder.
        sandbox = self.root / 'probe'
        for edition in ('mobile', 'tv'):
            module = 'android-' + edition
            for rel in ('src/main/AndroidManifest.xml', 'edition-versions.json'):
                target = sandbox / module / rel
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(ROOT / module / rel, target)
        for rel in ('tests/device/UpdateIsolationProbe.java', 'build/classes.jar'):
            target = sandbox / self.platform / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(self.module / rel, target)
        name = 'unsigned-mobile.apk' if self.edition == 'mobile' else 'unsigned.apk'
        with ZipFile(host) as src, ZipFile(sandbox / self.platform / 'build' / name, 'w') as dst:
            for entry in src.infolist():
                if not entry.filename.startswith('META-INF/'):
                    dst.writestr(entry, src.read(entry))
        safe_env = {k: v for k, v in os.environ.items() if not k.startswith(
            ('MARCOMOVIE_SIGNING_', 'MARCOMOVIE_KEY_', 'MARCOMOVIE_STORE_', 'MARCOMOVIE_RELEASE'))}
        with patch.dict(os.environ, safe_env, clear=True):
            import build_update_isolation_probe as builder
            out = builder.build_for_single_edition(self.edition, sandbox)
        splits = {}
        with ZipFile(out / f'probe-{self.edition}.apk') as probe:
            for abi in ota.ABIS:
                splits[abi] = sandbox / f'{abi}.apk'
                splits[abi].write_bytes(probe.read(f'assets/{abi}/{self.edition}.apk'))
        return splits

    def test_update_manager(self):
        feed, apks, signer = self.feed, self.apks, self.cert
        if self.use_built:
            # Recheck the full local builds without writing any index or touching a device.
            with patch.object(ota, 'ROOT', ROOT):
                feed = json.loads(ota.prepare(self.platform, 'preview', '', True)[0])
            apks = {abi: ROOT / 'dist' / path.name for abi, path in self.apks.items()}
            report = self.module / 'build' / f'build-validation-{ota.ABIS[0]}.json'
            signer = json.loads(report.read_bytes())['signer_sha256']
        splits = self.probe_splits(apks['armeabi-v7a']) if self.use_probe else {}
        path = self.root / 'preview.json'
        path.write_text(json.dumps(feed), encoding='utf8')
        src = self.module / 'src/main/java' / self.pkg.replace('.', '/')
        test = self.root / 'UpgradeChecks.java'
        template = (ROOT / 'scripts/ct58/UpgradeChecks.java').read_text('utf8')
        test.write_text(template.replace('package fixture;', f'package {self.pkg};'), encoding='utf8')
        classes = self.root / 'classes'
        classes.mkdir()
        jar = self.module / 'tests/lib/json-20240303.jar'
        run(JDK / 'javac', '-encoding', 'UTF-8', '--release', '8', '-cp', jar, '-d', classes,
            *sources(self.root, self.pkg), src / 'UpdateManager.java', src / 'UpdatePolicy.java',
            src / 'UpdateRelease.java', test, cwd=self.root)
        for abi, other in [ota.ABIS, ota.ABIS[::-1]]:
            for api in (23, 35):
                with self.subTest(abi=abi, api=api):
                    cwd = self.root / f'{abi}-{api}'
                    cwd.mkdir()
                    with ZipFile(apks[other]) as source, ZipFile(cwd / 'relabeled.apk', 'w') as bad:
                        lib = min((i for i in source.infolist() if i.filename.startswith(f'lib/{other}/')
                                   and i.filename.endswith('.so')), key=lambda i: i.file_size)
                        bad.writestr(f'lib/{abi}/libfixture.so', source.read(lib))
                    print(run(JDK / 'java', '-Dfile.encoding=UTF-8', f'-Dabi={abi}', f'-Dsdk={api}',
                              '-cp', os.pathsep.join(map(str, [classes, jar])), self.pkg+'.UpgradeChecks',
                              path, apks[abi], apks[other], signer, self.other_cert,
                              *([splits[abi], splits[other]] if splits else []), cwd=cwd).strip(), flush=True)


class Mobile(OfflineRelease, unittest.TestCase):
    edition = 'mobile'


class TV(OfflineRelease, unittest.TestCase):
    edition = 'tv'


if __name__ == '__main__':
    if '--built' in sys.argv:
        sys.argv.remove('--built')
        OfflineRelease.use_built = True
    if '--probe' in sys.argv:
        sys.argv.remove('--probe')
        OfflineRelease.use_probe = True
    unittest.main(verbosity=2)
