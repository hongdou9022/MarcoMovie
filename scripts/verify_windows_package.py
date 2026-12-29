"""Check the Windows x64 installer input and every file in its portable ZIP."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile


NATIVE_MANIFEST = 'data/flutter_assets/NativeAssetsManifest.json'
X64_BINARIES = (
    'cloud_tv.exe', 'flutter_windows.dll', 'dartjni.dll',
    'libmpv-2.dll', 'quickjs_c_bridge_plugin.dll',
    'data/node/node.exe', 'data/python/python.exe', 'data/python/python311.dll',
)
REQUIRED = (
    *X64_BINARIES,
    'data/app.so', 'data/icudtl.dat', 'native_assets.json', NATIVE_MANIFEST,
    'data/flutter_assets/assets/catpaw/host.cjs',
    'data/node/LICENSE', 'data/node/danmu/danmu_runner.cjs',
    'data/node/danmu/engine.js', 'data/node/danmu/protocol.js',
    'data/node/danmu/LICENSE.danmu_api', 'data/node/danmu/NOTICE.txt',
    'data/python/python311.zip', 'data/python/python311._pth',
    'data/python/Lib/site-packages/sitecustomize.py',
    'data/python/marco_host/desktop_runner.py',
)


def check_release(release: Path) -> None:
    for name in REQUIRED:
        path = release / name
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f'Missing or empty Windows runtime file: {name}')

    for name in X64_BINARIES:
        with (release / name).open('rb') as binary:
            header = binary.read(64)
            if len(header) != 64 or header[:2] != b'MZ':
                raise ValueError(f'Invalid Windows binary: {name}')
            binary.seek(int.from_bytes(header[60:64], 'little'))
            if binary.read(6) != b'PE\0\0\x64\x86':  # IMAGE_FILE_MACHINE_AMD64
                raise ValueError(f'Expected Windows x64 binary: {name}')

    manifest = (release / NATIVE_MANIFEST).read_bytes()
    if (release / 'native_assets.json').read_bytes() != manifest:
        raise ValueError('native_assets.json differs from the Flutter release manifest')
    document = json.loads(manifest)
    if (not isinstance(document, dict) or document.get('format-version') != [1, 0, 0]
            or not isinstance(document.get('native-assets'), dict)):
        raise ValueError(f'Invalid Flutter native assets manifest: {NATIVE_MANIFEST}')


def verify_package(release: Path, archive: Path) -> int:
    check_release(release)
    remaining = {p.relative_to(release).as_posix(): p for p in release.rglob('*') if p.is_file()}
    count = len(remaining)
    with zipfile.ZipFile(archive) as package:
        for member in package.infolist():
            name = member.filename.replace('\\', '/')
            if name.endswith('/'):
                continue
            source = remaining.pop(name, None)
            if source is None:
                raise ValueError(f'Unexpected or duplicate ZIP file: {name}')
            if member.file_size != source.stat().st_size:
                raise ValueError(f'ZIP file size mismatch: {name}')
            # Reading each member through EOF also verifies its ZIP CRC.
            with source.open('rb') as original, package.open(member) as packed:
                digest = hashlib.file_digest(original, 'sha256').digest()
                if hashlib.file_digest(packed, 'sha256').digest() != digest:
                    raise ValueError(f'ZIP content differs from Release: {name}')
    if remaining:
        raise ValueError(f'Missing ZIP file: {min(remaining)}')
    return count


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--release', type=Path, required=True)
    parser.add_argument('--zip', type=Path, required=True)
    args = parser.parse_args()
    checked = verify_package(args.release, args.zip)
    print(f'PASS Windows x64 runtime and {checked} ZIP files (size, CRC, SHA-256)')
