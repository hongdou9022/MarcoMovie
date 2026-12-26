"""Build a CloudTV OTA index from already verified local build outputs. No upload."""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
ABIS = ('arm64-v8a', 'armeabi-v7a')
REPO = 'https://github.com/hongdou9022/MarcoMovie/releases/download/'


def require(ok, what):
    if not ok:
        raise ValueError(what)


def prepare(platform, channel, notes, dev):
    directory = ROOT / platform
    version = json.loads((directory / 'edition-versions.json').read_text('utf8'))[platform]
    name = version['versionName']
    tag = f'cloudtv-{platform}-v{name}'
    mobile = platform == 'android-mobile'
    prefix = 'mobile_' if mobile else ''
    artifacts = {}
    signer = None
    require(not dev or channel == 'preview', 'a local test feed cannot be stable')
    for abi in ABIS:
        result = json.loads((directory / 'build' / f'build-validation-{abi}.json').read_text('utf8'))
        filename = f'MarcoMovie-{name}-{platform}-{abi}.apk'
        apk = ROOT / 'dist' / filename
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        require(result['module'] == platform and result['abi'] == abi and
                result['package'] == ('com.cloud.movie' if mobile else 'com.cloud.movie.tv') and
                result[prefix+'apk'] == filename and result[prefix+'sha256'] == digest and
                result[prefix+'version'] == name and result[prefix+'version_code'] == version['versionCode']
                and result['min_sdk'] == 23, f'stale or mismatched build for {filename}')
        require(result['signature_verified'] and result['zipalign_verified'], 'unverified build')
        require(dev or result['signing'] == 'release-verified signing key', 'release signing required')
        signer = signer or result['signer_sha256']
        require(signer and signer == result['signer_sha256'], 'mixed signers across ABIs')
        with ZipFile(apk) as z:
            require(z.testzip() is None, 'corrupt APK')
            require({n.split('/')[1] for n in z.namelist() if n.startswith('lib/') and n.endswith('.so')}
                    == {abi}, 'unexpected native library architecture')
        size = apk.stat().st_size
        require(0 < size <= 128 * 1024 * 1024, 'APK size')
        artifacts[abi] = dict(size=size, sha256=digest, url=f'{REPO}{tag}/{filename}')
    feed = dict(schema=2, platform=platform, channel=channel, minSdk=23, artifacts=artifacts,
                notes=notes, **version)
    raw = (json.dumps(feed, ensure_ascii=False, indent=2)+'\n').encode('utf8')
    require(len(notes.encode('utf-16-le')) <= 16000 and len(raw) <= 32768, 'excessive notes')
    return raw, tag


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=['android-mobile','android-tv'])
    parser.add_argument('--channel', default='preview', choices=['preview','stable'])
    parser.add_argument('--notes', type=Path)
    parser.add_argument('--local-test', action='store_true',
                        help='verify development packages, only write a simulated index to dist')
    args = parser.parse_args()
    data, tag = prepare(args.platform, args.channel,
                        args.notes.read_text('utf8') if args.notes else '', args.local_test)
    out = ROOT / ('dist/local-ota' if args.local_test else 'updates') / f'{args.platform}-{args.channel}.json'
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(data)
    print('local test' if args.local_test else 'prepared release index', out.name, tag)


if __name__ == '__main__':
    main()
