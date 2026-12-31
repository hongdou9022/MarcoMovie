"""Prepare a CloudTV OTA index from local Android build outputs. No upload."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile

from android_package_names import package_name
from android_release_identity import RELEASE_SIGNER_SHA256, verify_apk

ROOT = Path(__file__).resolve().parents[1]
ABIS = ('arm64-v8a', 'armeabi-v7a')
PACKAGES = {'android-mobile': 'com.cloud.movie', 'android-tv': 'com.cloud.movie.tv'}
CHANNELS = ('preview', 'stable')
REPO = 'https://github.com/hongdou9022/MarcoMovie/releases/download/'


def require(ok, what):
    if not ok:
        raise ValueError(what)


def check_previous(feed):
    """Channels share a tag per version, but advance independently."""
    platform = feed['platform']
    for channel in CHANNELS:
        path = ROOT / 'updates' / f'{platform}-{channel}.json'
        if not path.exists():
            continue
        old = json.loads(path.read_text('utf8'))
        require(old['schema'] == 2 and old['platform'] == platform and old['channel'] == channel
                and type(old['versionCode']) is int, f'invalid existing index: {path.name}')
        if channel == feed['channel']:
            require(feed['versionCode'] >= old['versionCode'], f'rollback: {path.name}')
        if old['versionCode'] == feed['versionCode'] or old['versionName'] == feed['versionName']:
            require(all(old[k] == feed[k] for k in ('versionCode', 'versionName', 'minSdk', 'artifacts')),
                    f'cannot replace an existing Android build: {path.name}')


def prepare(platform, channel, notes, dev, *, artifact_root=None):
    require(platform in PACKAGES and channel in CHANNELS, 'unknown platform or channel')
    require(not dev or channel == 'preview', 'a local test feed cannot be stable')
    directory = ROOT / platform
    artifacts_dir = ROOT if artifact_root is None else Path(artifact_root)
    version = json.loads((directory / 'edition-versions.json').read_text('utf8'))[platform]
    name, code = version['versionName'], version['versionCode']
    require(type(code) is int and 0 < code < 0x7fffffff and isinstance(name, str)
            and name.isascii() and len(name) <= 48 and '..' not in name
            and re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[a-zA-Z0-9.]+)?', name), 'invalid version')
    tag = f'cloudtv-{platform}-v{name}'
    edition = platform.removeprefix('android-')
    prefix = 'mobile_' if edition == 'mobile' else ''
    identity = dict(package=PACKAGES[platform], edition=edition, versionName=name,
                    versionCode=code, minSdk=23)
    artifacts = {}
    signer = None
    for abi in ABIS:
        report = artifacts_dir / platform / 'build' / f'build-validation-{abi}.json'
        result = json.loads(report.read_text('utf8'))
        filename = package_name(name, edition, abi)
        apk = artifacts_dir / 'dist' / filename
        size = apk.stat().st_size
        require(0 < size <= 128 * 1024 * 1024, 'APK size')
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        require(result['module'] == platform and result['abi'] == abi and
                result['package'] == identity['package'] and result['edition'] == edition and
                result[prefix+'apk'] == filename and result[prefix+'sha256'] == digest and
                result[prefix+'bytes'] == size and result[prefix+'version'] == name and
                result[prefix+'version_code'] == code and result['min_sdk'] == 23,
                f'stale or mismatched build for {filename}')
        require(apk.with_suffix('.apk.sha256').read_text('ascii').split() == [digest, filename],
                f'checksum sidecar mismatch: {filename}')
        require(result['signature_verified'] is True and result['zipalign_verified'] is True,
                'unverified build')
        actual = verify_apk(apk, abi, identity)
        require(actual == result['signer_sha256'], 'APK signer does not match build report')
        if dev:
            require(actual != RELEASE_SIGNER_SHA256, 'local tests require development APKs')
        else:
            require(actual == RELEASE_SIGNER_SHA256 and result['signing'] == 'release-verified signing key',
                    'release signing required')
        require(signer is None or signer == actual, 'mixed signers across ABIs')
        signer = actual
        artifacts[abi] = dict(size=size, sha256=digest, url=f'{REPO}{tag}/{filename}')
    feed = dict(schema=2, platform=platform, channel=channel, minSdk=23, artifacts=artifacts,
                notes=notes, versionName=name, versionCode=code)
    raw = (json.dumps(feed, ensure_ascii=False, indent=2)+'\n').encode('utf8')
    require(len(notes.encode('utf-16-le')) <= 16000 and len(raw) <= 32768, 'excessive notes')
    if not dev:
        check_previous(feed)
    return raw, tag


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=PACKAGES)
    parser.add_argument('--channel', default='preview', choices=CHANNELS)
    parser.add_argument('--notes', type=Path)
    parser.add_argument('--local-test', action='store_true',
                        help='verify development packages, only write a simulated index to dist')
    args = parser.parse_args()
    data, tag = prepare(args.platform, args.channel,
                        args.notes.read_text('utf8') if args.notes else '', args.local_test)
    out = ROOT / ('dist/local-ota' if args.local_test else 'updates') / f'{args.platform}-{args.channel}.json'
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as staging:
        staged = Path(staging) / out.name
        staged.write_bytes(data)
        staged.replace(out)
    print('local test' if args.local_test else 'prepared release index', out.name, tag)


if __name__ == '__main__':
    main()
