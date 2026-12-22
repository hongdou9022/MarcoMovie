"""Clear Android artifact names, with byte-identical aliases for older updaters."""
import hashlib
from pathlib import Path
import re
import shutil


SPLIT_ABIS = ('armeabi-v7a', 'arm64-v8a')


def package_name(version, edition, abi=None):
    if not re.fullmatch(r'\d+\.\d+\.\d+(?:-[a-zA-Z0-9.]+)?', version):
        raise ValueError('Invalid package version')
    if edition not in ('tv', 'mobile', 'lite'):
        raise ValueError('Unknown Android edition')
    if abi is None:
        return f'MarcoMovie-{version}-android-{edition}.apk'
    if abi not in SPLIT_ABIS:
        raise ValueError('Unknown Android ABI')
    return f'MarcoMovie-{version}-android-{edition}-{abi}.apk'


def compatibility_alias(package, version, edition, abi=None):
    package = Path(package)
    if package.name != package_name(version, edition, abi):
        raise ValueError('Package name does not match edition')
    suffix = 'preview' if edition == 'tv' else edition
    abi_suffix = f'-{abi}' if abi else ''
    alias = package.with_name(f'MarcoMovie-{version}-{suffix}{abi_suffix}.apk')
    shutil.copyfile(package, alias)
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    if hashlib.sha256(alias.read_bytes()).hexdigest() != digest:
        raise ValueError('Compatibility alias differs from installer')
    alias.with_name(alias.name + '.sha256').write_text(digest + '  ' + alias.name + '\n', encoding='ascii')
    return alias
