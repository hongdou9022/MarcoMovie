"""Read real per-ABI libraries for parser-only update fixtures, independent of the last APK."""
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]


def fixture_library(edition, abi):
    deps = json.loads((ROOT / ('android-' + edition) / 'dependencies.json').read_text('utf8'))
    entry = next(item for item in deps if item['name'] == 'wrapper-android')
    aar = ROOT / 'tools/java-dependencies' / entry['url'].rsplit('/', 1)[1]
    if hashlib.sha256(aar.read_bytes()).hexdigest() != entry['sha256']:
        raise ValueError('unexpected test dependency')
    with ZipFile(aar) as source:
        return source.read(f'jni/{abi}/libquickjs-android-wrapper.so')
