"""Verify both isolated APKs against this iteration's development builds without touching ADB."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

docs = Path(__file__).resolve().parent
root = docs.parents[2]
lab = root / 'build/al14-lab'
tools = Path(os.environ.get('MARCOMOVIE_BUILD_TOOLS') or Path(os.environ['ANDROID_HOME']) / 'build-tools/35.0.0')
evidence = docs / 'al14-evidence'
parser = argparse.ArgumentParser()
parser.add_argument('--label', choices=['source', 'stability', 'phase2', 'ct07b', 'ct07c', 'ct07tv', 'ct10-13'], default='source')
parser.add_argument('--check', action='store_true', help='Verify APKs without replacing device records')
args = parser.parse_args()
label = args.label
danmu_kind = {'ct07b': 'mobile', 'ct07c': 'mobile', 'ct07tv': 'tv'}.get(label)
scope = '-' + danmu_kind if danmu_kind else ''
originals = json.loads((evidence / f'build-{label}{scope}.json').read_text(encoding='utf8'))
count_field = 'verifiedDexSoAndEngineFiles' if danmu_kind else 'verifiedDexAndSoFiles'


def run(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, timeout=90).decode('utf8', 'replace')


def verify(kind):
    expected = originals[kind]
    base = root / expected['path']
    apk = lab / kind / 'test.apk'
    package = 'local.al14.' + kind
    if hashlib.sha256(base.read_bytes()).hexdigest() != expected['sha256']:
        raise ValueError(f'Stale base APK evidence: {kind}')
    run(tools / 'zipalign.exe', '-c', '4', apk)
    signature = run('java', '-jar', tools / 'lib/apksigner.jar', 'verify', '--verbose', '--print-certs', apk)
    for v in ('v1', 'v2', 'v3'):
        if not re.search(r'Verified using ' + v + r' scheme[^:]*:\s*true', signature):
            raise ValueError(f'{kind} missing {v}')
    if 'certificate SHA-256 digest: ' + expected['certificateSha256'] not in signature:
        raise ValueError(f'{kind} signer mismatch')
    metadata = run(tools / 'aapt.exe', 'dump', 'badging', apk)
    fields = "package: name='{}' versionCode='{}' versionName='{}'".format(
        package, expected['versionCode'], expected['version'])
    manifest = run(tools / 'aapt.exe', 'dump', 'xmltree', apk, 'AndroidManifest.xml')
    if fields not in metadata or package + '.updates' not in manifest or expected['package'] + '.updates' in manifest:
        raise ValueError(f'{kind} package/provider mismatch')
    with zipfile.ZipFile(base) as src, zipfile.ZipFile(apk) as test:
        if test.testzip() is not None:
            raise ValueError(f'{kind} CRC failed')
        cert = 'res/raw/isrg_root_x1.crt'
        if test.read(cert) != (lab / 'ca.pem').read_bytes() or src.read(cert) == test.read(cert):
            raise ValueError(f'{kind} fixture trust boundary failed')
        def files(z):
            names = {n for n in z.namelist() if n.endswith(('.dex', '.so'))}
            if danmu_kind:
                names.add('assets/local_danmaku/engine.js')
            return names
        names = files(src)
        if not names or files(test) != names or any(src.read(n) != test.read(n) for n in names):
            raise ValueError(f'{kind} DEX, native library or bundled engine differs')
        if test.read('resources.arsc') != src.read('resources.arsc'):
            raise ValueError(f'{kind} resource table changed')
    return dict(package=package, baseSha256=expected['sha256'],
                isolatedSha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                **{count_field: len(names)}, sameSigner=True, verifiedSignatures=['v1','v2','v3'],
                zipCrc=True, zipalign4=True, separateProvider=True, testCAOnlyInFixture=True,
                installed=False, devicePlayback=False)


if __name__ == '__main__':
    editions = (danmu_kind,) if danmu_kind else ('mobile', 'tv')
    report = {kind: verify(kind) for kind in editions}
    output = evidence / f'{label}-qa.json'
    if args.check:
        recorded = json.loads(output.read_text(encoding='utf8'))
        for kind, info in report.items():
            for key, value in info.items():
                if key not in ('installed', 'devicePlayback') and recorded[kind].get(key) != value:
                    raise ValueError(f'{kind} differs from recorded evidence for {key}')
    else:
        output.write_bytes((json.dumps(report, indent=2) + '\n').encode())
    print({kind: item[count_field] for kind, item in report.items()})
