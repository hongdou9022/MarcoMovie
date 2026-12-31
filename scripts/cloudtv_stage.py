"""Verify a single build-multiplatform artifact before signing the update index."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import shutil
import struct
import zipfile

import cloudtv_release as android
from cloudtv_release import ROOT, require
from verify_windows_package import REQUIRED, X64_BINARIES


def zip_files(package):
    entries = {}
    for f in package.infolist():
        name = f.filename.replace('\\', '/')
        if name.endswith('/'):
            continue
        require(':' not in name and not set(name.split('/')) & {'', '..', '.'} and name not in entries,
                'ambiguous archive name')
        entries[name] = f
    require(sum(entry.file_size for entry in entries.values()) <= 4 * 1024**3, 'archive too large')
    require(package.testzip() is None, 'archive CRC mismatch')
    return entries


def windows_identity(archive, version, build):
    # Recheck the released bytes on Linux after Windows checked the full bundle.
    with zipfile.ZipFile(archive) as package:
        entries = zip_files(package)
        for name in REQUIRED:
            require(name in entries and entries[name].file_size, f'missing Windows component {name}')
        for name in X64_BINARIES:
            with package.open(entries[name]) as pe:
                header = pe.read(64)
                require(len(header) == 64 and header[:2] == b'MZ', f'not PE: {name}')
                offset = int.from_bytes(header[60:64], 'little')
                require(64 <= offset <= 65536, 'invalid DOS header')
                pe.seek(offset)
                require(pe.read(6) == b'PE\0\0\x64\x86', f'not x64: {name}')
        require(entries['cloud_tv.exe'].file_size <= 64 * 1024**2, 'unexpected Windows runner size')
        exe = package.read(entries['cloud_tv.exe'])
        major, minor, patch = map(int, version.split('-', 1)[0].split('.'))
        # VS_FIXEDFILEINFO has two packed DWORDs, low word first on disk.
        fixed = struct.pack('<II4H', 0xFEEF04BD, 0x10000, minor, major, build, patch)
        require(fixed in exe and (version + '+' + str(build) + '\0').encode('utf-16le') in exe,
                'Windows file version disagrees with edition-versions.json')


def ios_identity(archive, version, build):
    with zipfile.ZipFile(archive) as package:
        entries = zip_files(package)
        plist, = [entry for name, entry in entries.items() if re.fullmatch(r'Payload/[^/]+\.app/Info\.plist', name)]
        require(plist.file_size < 2**20, 'oversized Info.plist')
        info = plistlib.loads(package.read(plist))
        require(info.get('CFBundleIdentifier') == 'com.cloud.movie' and
                info.get('CFBundleShortVersionString') == version and
                str(info.get('CFBundleVersion')) == str(build) and
                re.fullmatch(r'15(\.0){0,2}', str(info.get('MinimumOSVersion'))), 'iOS release identity')
        main = str(info.get('CFBundleExecutable', ''))
        require(main and '/' not in main and plist.filename[:-len('Info.plist')] + main in entries,
                'missing iOS runner')


def check_file(path):
    size = path.stat().st_size
    require(0 < size <= 2147483647 and path.is_file() and not path.is_symlink(), 'release asset size or type')
    with path.open('rb') as data:
        sha = hashlib.file_digest(data, 'sha256').hexdigest()
    sidecar = path.with_name(path.name + '.sha256')
    require(sidecar.read_text('ascii').split() == [sha, path.name], f'bad checksum: {path.name}')
    return dict(sha256=sha, size=size)


def stage(platform, channel, notes, directory, target, repository):
    require(channel in android.CHANNELS and platform in [*android.PACKAGES, 'windows', 'ios'], 'release platform')
    require(re.fullmatch(r'[a-zA-Z0-9-]+/[a-zA-Z0-9._-]+', repository), 'GitHub repository')
    require(len(notes.encode('utf-16le')) <= 4000, 'notes exceed 2000 UTF-16 code units')
    folder = 'flutter' if platform == 'windows' else platform
    fields = json.loads((ROOT / folder / 'edition-versions.json').read_text('utf8'))[platform]
    version = fields['versionName']
    build = fields['versionCode' if platform in android.PACKAGES else 'buildNumber']
    require(type(build) is int and 0 < build < 2147483647 and len(version) <= 48 and
            re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?', version)
            and (channel == 'preview' or '-' not in version), 'invalid build or version name')
    tag = f'cloudtv-{platform}-v{version}'
    release = f'https://github.com/{repository}/releases/'
    assets, files, legacy = {}, [], None
    if platform in android.PACKAGES:
        raw, old_tag = android.prepare(platform, channel, notes, False, artifact_root=directory)
        legacy = json.loads(raw)
        require(tag == old_tag, 'inconsistent Android tag')
        minimum = legacy['minSdk']
        for abi, item in legacy['artifacts'].items():
            filename = item['url'].rsplit('/', 1)[1]
            files.append(directory / 'dist' / filename)
            assets[abi] = dict(item, url=release + 'download/' + tag + '/' + filename)
        # The legacy clients intentionally pin the original repository.
        if repository != 'hongdou9022/MarcoMovie':
            legacy = None
    elif platform == 'windows':
        file = directory / f'MarcoMovie-{version}-windows-x64.zip'
        windows_identity(file, version, build)
        files.append(file)
        assets['x64'] = dict(check_file(file), url=release + 'download/' + tag + '/' + file.name)
        minimum = 10
    else:
        file = directory / f'MarcoMovie-{version}-ios15-unsigned.ipa'
        ios_identity(file, version, build)
        files.append(file)
        assets['arm64'] = dict(url=release + 'tag/' + tag)
        minimum = 15
    entry = dict(platform=platform, channel=channel, versionName=version, build=build,
                 minOS=minimum, notes=notes, artifacts=assets)
    staging = target / 'assets'
    staging.mkdir(parents=True, exist_ok=False)
    for path in files:
        digest = check_file(path)
        if platform != 'ios':
            expected, = [a for a in assets.values() if a['url'].endswith('/' + path.name)]
            require(all(expected[k] == v for k, v in digest.items()), 'asset identity changed')
        shutil.copyfile(path, staging / path.name)
        # Normalize line endings instead of ever uploading paths from the build machine.
        (staging / (path.name + '.sha256')).write_bytes(f"{digest['sha256']}  {path.name}\n".encode('ascii'))
    if legacy:
        (target / 'legacy.json').write_bytes(raw)
    (target / 'entry.json').write_text(json.dumps(entry, ensure_ascii=False), encoding='utf8')
    return entry


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('download', type=Path)
    parser.add_argument('stage', type=Path)
    args = parser.parse_args()
    entry = stage(os.environ['CLOUDTV_TARGET'], os.environ['CLOUDTV_CHANNEL'], os.getenv('CLOUDTV_NOTES', ''),
                  args.download, args.stage, os.environ['GITHUB_REPOSITORY'])
    print('Validated', entry['platform'], entry['versionName'], entry['build'])
