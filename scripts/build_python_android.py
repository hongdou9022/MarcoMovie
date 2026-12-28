"""Build libmarco_python.so JNI bridge and stage pinned CPython 3.11 runtime for Android."""
from pathlib import Path
import hashlib
import os
import shutil
import subprocess
import urllib.request
import zipfile
from build_catpaw_android import toolchain
from native_elf import inspect_elf
from build_python_compat import SONAME as COMPAT_SONAME, build_compat

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / 'tools/python-android'
DEPS_CACHE = CACHE / 'deps'

PYTHON_VERSION = '3.11.17-0'
RUNTIME_SOURCES = ('android_runner.py', 'base/spider.py')
ASSET_PREFIX = 'assets/python-native/'
TARGETS = {
    'armeabi-v7a': (
        f'https://repo.maven.apache.org/maven2/com/chaquo/python/target/{PYTHON_VERSION}/target-{PYTHON_VERSION}-armeabi-v7a.zip',
        '7516b90fcb8a5a2df70e5f9899aab7e63fa43efa0455c3ba7b846ae54d70ee2c',
        'armv7a-linux-androideabi23',
    ),
    'arm64-v8a': (
        f'https://repo.maven.apache.org/maven2/com/chaquo/python/target/{PYTHON_VERSION}/target-{PYTHON_VERSION}-arm64-v8a.zip',
        '399b58d04898f2c7d5f0044e141bdf3818552e538e5f36d06d7fe0bebc298582',
        'aarch64-linux-android23',
    ),
}
STDLIB = (
    f'https://repo.maven.apache.org/maven2/com/chaquo/python/target/{PYTHON_VERSION}/target-{PYTHON_VERSION}-stdlib-pyc.zip',
    '5b853d5631b8f482f4f181af3d7b8162c17f440da5eafc5e1f64b23faf53f773',
)

# Official upstream GitHub release tag archives for pure-Python spider dependencies.
PURE_DEPS = [
    (
        'requests-2.32.3.zip',
        'https://github.com/psf/requests/archive/refs/tags/v2.32.3.zip',
        'ce709c9c71109afc6d0308b3975dab231c03fb414ac572bcbd55e40909f0a2b3',
        'requests-2.32.3/src/requests/',
        'requests/',
    ),
    (
        'urllib3-2.2.3.zip',
        'https://github.com/urllib3/urllib3/archive/refs/tags/2.2.3.zip',
        'c487db502a4a09b98621714e47bddd96e6ccffbeb38e544375f43eacfea34022',
        'urllib3-2.2.3/src/urllib3/',
        'urllib3/',
    ),
    (
        'certifi-2024.08.30.zip',
        'https://github.com/certifi/python-certifi/archive/refs/tags/2024.08.30.zip',
        '6201ea59652cd15b564f4b3972e9404a4ca422c3b7dc48e18fc34bf0eca0ad7e',
        'python-certifi-2024.08.30/certifi/',
        'certifi/',
    ),
    (
        'idna-3.10.zip',
        'https://github.com/kjd/idna/archive/refs/tags/v3.10.zip',
        '5fba374e05680d9be2fc4fa13124481d0318573b8612a0b8c9658bfc027566a5',
        'idna-3.10/idna/',
        'idna/',
    ),
    (
        'charset_normalizer-3.4.0.zip',
        'https://github.com/Ousret/charset_normalizer/archive/refs/tags/3.4.0.zip',
        '07847b2335e03f3996ed99ce62434186180dc2652c6ad795289616300b3b9110',
        'charset_normalizer-3.4.0/charset_normalizer/',
        'charset_normalizer/',
    ),
    (
        'soupsieve-2.6.zip',
        'https://github.com/facelessuser/soupsieve/archive/refs/tags/2.6.zip',
        '9b2efa86e539a7abc4aed4f242909dd9f8153fb158cc4295421fd0f8390e9b4a',
        'soupsieve-2.6/soupsieve/',
        'soupsieve/',
    ),
    (
        'pyaes-1.6.1.zip',
        'https://github.com/ricmoo/pyaes/archive/refs/tags/v1.6.1.zip',
        'e1e1170228c38bb71946462bbb6df692457020279c34b4b37de0ea8ec743e828',
        'pyaes-1.6.1/pyaes/',
        'pyaes/',
    ),
]


def _fetch_verified(dest: Path, url: str, expected_sha256: str) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if not dest.exists():
        req = urllib.request.Request(url, headers={'User-Agent': 'MarcoMovie-Build/1.0'})
        dest.write_bytes(urllib.request.urlopen(req, timeout=60).read())
    actual = hashlib.sha256(dest.read_bytes()).hexdigest()
    if actual != expected_sha256:
        raise RuntimeError(f'Python artifact digest mismatch for {dest.name}: {actual} != {expected_sha256}')
    return dest


def _write_runtime_zip(out_zip: Path, members):
    """Use only destination names and bytes, never the clock or unpacked file metadata."""
    if not members:
        raise RuntimeError(f'Empty Python runtime archive: {out_zip.name}')
    seen = set()
    for name, _ in members:
        if name in seen:
            raise RuntimeError(f'Duplicate Python runtime member: {out_zip.name}!{name}')
        seen.add(name)
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_zip, 'w') as dst:
        for name, data in sorted(members, key=lambda item: item[0]):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            dst.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)


def _build_site_packages_zip(out_zip: Path) -> bytes:
    members = []
    for filename, url, digest, src_prefix, dst_prefix in PURE_DEPS:
        archive = _fetch_verified(DEPS_CACHE / filename, url, digest)
        before = len(members)
        with zipfile.ZipFile(archive) as src:
            for info in src.infolist():
                if info.is_dir() or not info.filename.startswith(src_prefix):
                    continue
                rel = info.filename[len(src_prefix):]
                if not rel or '/__pycache__/' in rel or rel.endswith('.pyc'):
                    continue
                if not (rel.endswith('.py') or rel.endswith('.pem') or rel.endswith('py.typed')):
                    continue
                members.append((dst_prefix + rel, src.read(info)))
        if len(members) == before:
            raise RuntimeError(f'No Python package files under {filename}!{src_prefix}')
    _write_runtime_zip(out_zip, members)
    return out_zip.read_bytes()


def _build_dynload_zip(target, abi, out_zip):
    # Read by ZipInfo before extractall can collapse duplicate extension names.
    prefix = f'lib-dynload/{abi}/'
    members = []
    for info in target.infolist():
        if info.filename.startswith(prefix):
            name = info.filename[len(prefix):]
            if '/' not in name and name.endswith('.so'):
                if not info.file_size:
                    raise RuntimeError(f'Empty Python extension: {info.filename}')
                members.append((name, target.read(info)))
    _write_runtime_zip(out_zip, members)


def _validated_abis(abis):
    abis = tuple(abis)
    if not abis or len(set(abis)) != len(abis):
        raise ValueError(f'Expected distinct Python Android ABIs: {abis}')
    for abi in abis:
        if abi not in TARGETS:
            raise ValueError(f'Unsupported Python Android ABI: {abi}')
    return abis


def _runtime_seed(abis, read):
    """Hash the named archives copied or expanded by NativePythonEngine."""
    digest = hashlib.sha256(PYTHON_VERSION.encode('ascii'))
    dynloads = [f'lib-dynload-{abi}.zip' for abi in sorted(abis)]
    for name in ('stdlib-pyc.zip', 'site-packages.zip', *dynloads):
        data = read(name)
        if not data:
            raise RuntimeError(f'Empty Python runtime asset: {name}')
        digest.update(b'\0' + name.encode('ascii') + b'\0')
        digest.update(hashlib.sha256(data).digest())
    return (digest.hexdigest()[:16] + '\n').encode('ascii')


def _source_stamp(runtime_seed, read):
    digest = hashlib.sha256(runtime_seed)
    for name in RUNTIME_SOURCES:
        source = read(name)
        if not source.strip():
            raise RuntimeError(f'Empty Python asset: {name}')
        compile(source, ASSET_PREFIX + name, 'exec')
        digest.update(hashlib.sha256(source).digest())
    return (digest.hexdigest()[:16] + '\n').encode('ascii')


def _packaged_asset(resources, name):
    path = ASSET_PREFIX + name
    if resources.namelist().count(path) != 1:
        raise RuntimeError(f'Python asset missing or duplicated: {path}')
    return resources.read(path)


def packaged_runtime_seed(resources, abis):
    """Recompute the seed from the exact archives in aapt2 output or the final APK."""
    abis = _validated_abis(abis)
    names = resources.namelist()
    if names.count(ASSET_PREFIX + 'runtime-version.txt') != 1:
        raise RuntimeError('Python runtime-version.txt missing or duplicated')
    dynloads = sorted(n for n in names
                      if n.startswith(ASSET_PREFIX + 'lib-dynload-') and n.endswith('.zip'))
    if dynloads != sorted(f'{ASSET_PREFIX}lib-dynload-{abi}.zip' for abi in abis):
        raise RuntimeError(f'Unexpected Python dynload assets: {dynloads}')
    return _runtime_seed(abis, lambda name: _packaged_asset(resources, name))


def packaged_source_stamp(resources, runtime_seed):
    return _source_stamp(runtime_seed, lambda name: _packaged_asset(resources, name))


def build_for_module(module_dir: Path, abis=('armeabi-v7a',), *, stamp_at_packaging=False):
    """Build CPython JNI bridge and runtime assets isolated to a single Android edition module."""
    abis = _validated_abis(abis)
    module_dir = Path(module_dir)
    build_dir = module_dir / 'build/python'
    ndk = toolchain()
    clang = ndk / 'bin' / ('clang.exe' if os.name == 'nt' else 'clang')
    if not clang.exists():
        raise RuntimeError(f'NDK clang missing: {clang}')

    stdlib_zip = _fetch_verified(
        CACHE / f'target-{PYTHON_VERSION}-stdlib-pyc.zip', STDLIB[0], STDLIB[1]
    )
    site_zip = build_dir / 'site-packages.zip'
    _build_site_packages_zip(site_zip)

    native_libs = {}
    dynload_zips = {}
    bridge_src = module_dir / 'src/main/cpp/python_bridge.c'

    for abi in abis:
        url, digest, triple = TARGETS[abi]
        archive = _fetch_verified(CACHE / f'target-{PYTHON_VERSION}-{abi}.zip', url, digest)
        unpack = build_dir / 'unpack' / abi
        if unpack.exists():
            shutil.rmtree(unpack)
        unpack.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(archive) as z:
            dynload_zips[abi] = build_dir / f'lib-dynload-{abi}.zip'
            _build_dynload_zip(z, abi, dynload_zips[abi])
            z.extractall(unpack)

        inc_dir = unpack / 'include/python3.11'
        lib_dir = unpack / 'jniLibs' / abi
        libpython = lib_dir / 'libpython3.11.so'
        if not inc_dir.is_dir() or not libpython.is_file():
            raise RuntimeError(f'Incomplete CPython target archive for {abi}')

        out_so = build_dir / 'so' / abi / 'libmarco_python.so'
        out_so.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(
            list(
                map(
                    str,
                    [
                        clang,
                        '--target=' + triple,
                        '--sysroot=' + str(ndk / 'sysroot'),
                        '-shared',
                        '-fPIC',
                        '-O2',
                        '-I' + str(inc_dir),
                        '-Wl,--no-undefined',
                        '-Wl,-z,max-page-size=16384',
                        '-Wl,-soname,libmarco_python.so',
                        bridge_src,
                        libpython,
                        '-llog',
                        '-o',
                        out_so,
                    ],
                )
            ),
            check=True,
        )

        # Collect all JNI libraries for this ABI (never overwriting libc++_shared.so).
        abi_libs = {}
        for so in sorted(lib_dir.glob('*.so')):
            if so.name == 'libc++_shared.so':
                continue
            abi_libs[so.name] = so.read_bytes()
        abi_libs['libmarco_python.so'] = out_so.read_bytes()
        abi_libs[COMPAT_SONAME] = build_compat(ndk, build_dir, abi)

        if abi == 'arm64-v8a':
            for name, data in abi_libs.items():
                elf = inspect_elf(data)
                if elf['bits'] != 64 or not elf['compatible_16kb']:
                    raise RuntimeError(f'Python ARM64 library is not 16 KB page-aligned: {name}')

        for name, data in abi_libs.items():
            native_libs[f'lib/{abi}/{name}'] = data

    assets_root = build_dir / 'assets'
    target_dir = assets_root / 'python-native'
    if target_dir.exists():
        shutil.rmtree(target_dir)
    target_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(stdlib_zip, target_dir / 'stdlib-pyc.zip')
    shutil.copy2(site_zip, target_dir / 'site-packages.zip')
    for abi in abis:
        shutil.copy2(dynload_zips[abi], target_dir / f'lib-dynload-{abi}.zip')
    stamp = _runtime_seed(abis, lambda name: (target_dir / name).read_bytes())
    if not stamp_at_packaging:
        source_dir = module_dir / 'src/main/assets/python-native'
        stamp = _source_stamp(stamp, lambda name: (source_dir / name).read_bytes())
    (target_dir / 'runtime-version.txt').write_bytes(stamp)

    print(
        f'PASS built Android CPython {PYTHON_VERSION} bridge for {module_dir.name} '
        f'(abis={",".join(abis)}, libs={len(native_libs)}, stamp={stamp.decode("ascii").strip()})'
    )
    return native_libs, assets_root


def build():
    native_tv, assets_tv = build_for_module(ROOT / 'android-tv', abis=('armeabi-v7a',))
    native_mobile, assets_mobile = build_for_module(ROOT / 'android-mobile', abis=('armeabi-v7a', 'arm64-v8a'))
    return native_tv, native_mobile, assets_tv, assets_mobile


if __name__ == '__main__':
    build()
