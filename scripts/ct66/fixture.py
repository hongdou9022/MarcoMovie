"""Build disposable, self-instrumenting APKs from one Android module. No signing config."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
from zipfile import ZIP_DEFLATED, ZipFile

from android_release_identity import RELEASE_SIGNER_SHA256
from ct58.fixture import fixture_library

ROOT = Path(__file__).resolve().parents[2]
ABI = 'arm64-v8a'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require(condition, description):
    if not condition:
        raise RuntimeError(description)


def run(*cmd, cwd, env=None):
    result = subprocess.run(cmd, cwd=cwd, env=env, capture_output=True,
                            encoding='utf8', errors='replace', timeout=300)
    if result.returncode:
        # No command lines, signing input, raw device output or persistent logs.
        if Path(cmd[0]).stem in ('javac', 'aapt2'):
            print('\n'.join(line for line in result.stderr.splitlines() if 'error:' in line)[:800])
        raise RuntimeError(f'{Path(cmd[0]).stem} failed')
    return result.stdout


class Build:
    def __init__(self, root, edition):
        self.root = root
        self.edition = edition
        self.module = ROOT / ('android-' + edition)
        self.namespace = {'mobile': 'com.cloud.movie', 'tv': 'com.cloud.movie.tv'}[edition]
        self.package = 'local.ct66.' + edition + '.p' + secrets.token_hex(8)
        self.sdk = Path(os.environ['MARCOMOVIE_BUILD_TOOLS'])
        self.bin = Path(os.environ.get('MARCOMOVIE_JDK') or os.environ['JAVA_HOME']) / 'bin'
        var = 'MARCOMOVIE_ANDROID_JAR' if edition == 'mobile' else 'MARCOMOVIE_TV_ANDROID_JAR'
        platform = 'android-35' if edition == 'mobile' else 'android-36'
        self.jar = Path(os.environ.get(var) or ROOT / 'tools' / platform / 'android.jar')
        self.signer = [self.bin / 'java', '-jar', self.sdk / 'lib/apksigner.jar']
        self.apks = {}
        self.hashes = {}
        self.certs = {}

    def dependencies(self):
        for name in ('dependencies', 'media-dependencies', 'torrent-dependencies', 'decoder-dependencies'):
            listing = self.module / (name + '.json')
            if not listing.exists():
                continue
            for item in json.loads(listing.read_bytes()):
                if not item.get('java_classes', True):
                    continue
                path = ROOT / 'tools/java-dependencies' / item['url'].rsplit('/', 1)[1]
                require(digest(path) == item['sha256'], 'unexpected Java dependency')
                if path.suffix == '.aar':
                    with ZipFile(path) as archive:
                        path = self.root / (path.stem + '.jar')
                        path.write_bytes(archive.read('classes.jar'))
                yield path

    def compile(self):
        src = self.module / 'src/main'
        generated = self.root / 'generated'
        generated.mkdir()
        run(self.sdk / 'aapt2', 'compile', '--dir', src / 'res', '-o', 'res.zip', cwd=self.root)
        run(self.sdk / 'aapt2', 'link', '--manifest', src / 'AndroidManifest.xml', '-I', self.jar,
            '--java', generated, '-o', 'resources.apk', 'res.zip', cwd=self.root)
        sources = []
        for file in (src / 'java').rglob('*.java'):
            if file.name in ('UpdateManager.java', 'UpdateApkProvider.java'):
                # Only rebind the installed identity, EDITION key and provider authority.
                data = file.read_text('utf8')
                data, count = re.subn('"' + re.escape(self.namespace) + r'(?="|\.EDITION"|\.updates")',
                                      '"' + self.package, data)
                require(count == (3 if file.name == 'UpdateManager.java' else 1),
                        'unexpected application identity references')
                (generated / file.name).write_text(data, 'utf8')
            else:
                sources.append(file)
        probe = Path(__file__).with_name('UpgradeProbe.java').read_text('utf8')
        (generated / 'UpgradeProbe.java').write_text(
            probe.replace('package fixture;', f'package {self.namespace};'), 'utf8')
        sources.append(self.module / 'tests/device/UpgradeData.java')
        sources.extend((ROOT / 'shared/java').rglob('*.java'))
        sources.extend(generated.rglob('*.java'))
        (self.root / 'sources.txt').write_text('\n'.join(f'"{p.as_posix()}"' for p in sources), 'utf8')
        deps = list(self.dependencies())
        classes = self.root / 'classes'
        classes.mkdir()
        run(self.bin / 'javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
            '-classpath', os.pathsep.join(map(str, [self.jar, *deps])), '-d', classes,
            '@sources.txt', cwd=self.root)
        with ZipFile(self.root / 'app.jar', 'w') as archive:
            for p in classes.rglob('*.class'):
                archive.write(p, p.relative_to(classes).as_posix())
        (self.root / 'dex').mkdir()
        run(self.bin / 'java', '-cp', self.sdk / 'lib/d8.jar', 'com.android.tools.r8.D8',
            '--release', '--min-api', '23', '--lib', self.jar, '--output', 'dex',
            'app.jar', *deps, cwd=self.root)

    def certificate(self, path):
        output = run(*self.signer, 'verify', '--print-certs', path, cwd=self.root)
        certs = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([\da-f]{64})$', output, re.M)
        require(len(certs) == 1 and certs[0] != RELEASE_SIGNER_SHA256, 'expected one non-release signer')
        return certs[0]

    def create(self):
        self.compile()
        env = dict(os.environ, CT66_TEMP_PASSWORD=secrets.token_hex(24))
        for key in ('test.p12', 'other.p12'):
            run(self.bin / 'keytool', '-genkeypair', '-alias', 'fixture', '-keystore', key,
                '-storepass:env', 'CT66_TEMP_PASSWORD', '-keyalg', 'RSA', '-validity', '2',
                '-dname', 'CN=Disposable CT66', env=env, cwd=self.root)
        library = fixture_library(self.edition, ABI)
        for variant, code in [('target', 3), ('foreign', 3), ('major', 3), ('middle', 2), ('old', 1)]:
            high = 'android:versionCodeMajor="1"' if variant == 'major' else ''
            manifest = f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="{self.package}" android:versionCode="{code}" {high} android:versionName="1.0.{code}">
                <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
                <uses-permission android:name="android.permission.INTERNET"/>
                <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
                <application android:label="CT66 {self.edition}" android:allowBackup="false"
                        android:testOnly="true" android:usesCleartextTraffic="true">
                    <meta-data android:name="{self.package}.EDITION" android:value="{self.edition}"/>
                    <provider android:name="{self.namespace}.UpdateApkProvider"
                        android:authorities="{self.package}.updates" android:exported="false"
                        android:grantUriPermissions="true"/>
                    <activity android:name="{self.namespace}.UpgradeProbe$Handoff" android:exported="false"/>
                </application>
                <instrumentation android:name="{self.namespace}.UpgradeProbe" android:targetPackage="{self.package}"/>
            </manifest>'''
            (self.root / 'AndroidManifest.xml').write_text(manifest, 'utf8')
            run(self.sdk / 'aapt2', 'link', '-o', 'unsigned.apk', '--manifest', 'AndroidManifest.xml',
                '-I', self.jar, cwd=self.root)
            with ZipFile(self.root / 'unsigned.apk', 'a', ZIP_DEFLATED) as apk:
                for dex in sorted((self.root / 'dex').glob('*.dex')):
                    apk.write(dex, dex.name)
                apk.writestr(f'lib/{ABI}/libfixture.so', library)
                if variant == 'old':
                    for name in ('target', 'foreign', 'major'):
                        apk.write(self.apks[name], 'assets/' + name + '.apk')
            run(self.sdk / 'zipalign', '-f', '4', 'unsigned.apk', 'aligned.apk', cwd=self.root)
            path = self.root / (variant + '.apk')
            key = 'other.p12' if variant == 'foreign' else 'test.p12'
            run(*self.signer, 'sign', '--ks', key, '--ks-pass', 'env:CT66_TEMP_PASSWORD',
                '--v4-signing-enabled', 'false', '--out', path, 'aligned.apk', env=env, cwd=self.root)
            info = run(self.sdk / 'aapt2', 'dump', 'badging', path, cwd=self.root)
            require(info.startswith(f"package: name='{self.package}' versionCode='{code}' versionName='1.0.{code}'")
                    and "native-code: 'arm64-v8a'" in info, 'unexpected fixture manifest')
            self.certs[variant] = self.certificate(path)
            self.apks[variant] = path
            self.hashes[variant] = digest(path)
        for name, cert in self.certs.items():
            require((cert == self.certs['target']) == (name != 'foreign'), 'incorrect fixture signer')
