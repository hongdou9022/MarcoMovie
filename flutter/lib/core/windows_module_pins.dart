// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Windows x64 pins from prepare_catpaw_runtime.py and prepare_windows_python_runtime.py.
// Keep the package bytes and Python compatibility shim identical to the installer.
typedef WindowsArtifact = ({String host, String path, String digest});

const nodeArtifacts = <WindowsArtifact>[
  (
    host: 'nodejs.org',
    path: '/dist/v22.22.3/node-v22.22.3-win-x64.zip',
    digest: '6c8d54f635feff4df76c2ca80f45332eb2ff57d25226edce36592e51a177ee33'
  ),
];

const pythonArtifacts = <WindowsArtifact>[
  (
    host: 'www.python.org',
    path: '/ftp/python/3.11.9/python-3.11.9-embed-amd64.zip',
    digest: '009d6bf7e3b2ddca3d784fa09f90fe54336d5b60f0e0f305c37f400bf83cfd3b'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/a0/f4/c67b0b3f1b9245e8d266f0f112c500d50e5b4e83cb6f3b71b6528104182a/requests-2.34.2-py3-none-any.whl',
    digest: '2a0d60c172f83ac6ab31e4554906c0f3b3588d37b5cb939b1c061f4907e278e0'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/92/9d/c4e665119135114480843e7ab388fa94d8480650450e6f8e26b70d323a4c/urllib3-2.8.0-py3-none-any.whl',
    digest: '0cf3cae568d36aa9576b28dfb35f11328f1cb974ca7647d9475ebb86c75ac6e3'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/6d/39/5eec3296860b94ac20bb8ed807725b88f6adfab3f343df592afd975f5f86/certifi-2026.11.20-py3-none-any.whl',
    digest: '7422df25243767b9877031a2248cb14d09ddac9beee846f4cef3d5c9191d488f'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/58/a2/bb081bab032533a855d44de1d56f8e8426114ff1ba5d1f07a438a0a654f8/idna-3.20-py3-none-any.whl',
    digest: 'ab7ae7122974553370f0bdb919e1a960b2cd1bc1ef0276416d896db81c14582c'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/fc/ad/d07d7862a62ffa6d79d68074d14823243dd235a77c45262acbf6adeb28bf/charset_normalizer-3.5.2-py3-none-any.whl',
    digest: 'b6b751274acb69d77b3323d6b7dbaa3c7fdfc1eb829b7eb61d262f32e1af9685'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/88/c6/92fcd42f1ba33e1184263f25bfabf3d27c383410470f169e4b8163bf9c17/beautifulsoup4-4.15.0-py3-none-any.whl',
    digest: 'd6f88de62e1d4e38ecb1077eb9724cd0eff29d2a08ca16a401e9b9e93f117cf9'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/f6/f7/be207468cac6ad79389f36cf1fce4f2836960df91659979ec486c727bb2e/soupsieve-4.1.3-py3-none-any.whl',
    digest: '7a390d1a57d1ab7bb228531e9b8a750a5ebf87db774e0ef6faeeac057d22a5bf'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/49/d3/b8441a820a491ddfc024b0b0cf0393375b75ea13866d9c66727e54c2fc80/typing_extensions-4.16.0-py3-none-any.whl',
    digest: '481caa481374e813c1b176ada14e97f1f67a4539ce9cfeb3f350d78d6370c2e8'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/2f/d2/5eab7f15bdb63c5281f625a003e999ef3f843c35972c936b07ea868cb854/pyquery-2.1.0-py3-none-any.whl',
    digest: '74c9e65ea0cfbcf644a8c3fd438a3dedbcbbd497b9cb366a4f360dba72f8aebb'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/08/ae/f24b3aac56ba91a29c9d3a31c07a9ad4e9eb500e5d212742bb6d348edaef/cssselect-1.6.0-py3-none-any.whl',
    digest: '6df6eab9b264c0f2092a6e386b33610e1684a25e27925ecebe25e3d97cbf3525'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/f3/10/f375e028f5e3b10b4858010ffa391e66c7b61a410284bdc3e0f351edefc7/pycryptodome-4.6.0-cp39-abi3-win_amd64.whl',
    digest: '0500c66f8cc33db5450f24aedd10a6e430e4d83c377dbd8ca0e845ae27b4312f'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/45/5a/15531a0d307c96282fe8b639b3d74e8bd783e4ab4cb2b0781146ac4161b8/lxml-6.1.3-cp311-cp311-win_amd64.whl',
    digest: '7ae4949f212a53b007dbc355884fda122545c5764a54256c9217e419a62a6559'
  ),
];

const pythonSiteCustomize =
    r'''"""Site initialization for bundled Marco Movie Windows Python runtime."""
import importlib
import importlib.abc
import importlib.util
import sys


class _CryptodomeAliasFinder(importlib.abc.MetaPathFinder):
    def find_spec(self, fullname, path=None, target=None):
        if fullname != "Cryptodome" and not fullname.startswith("Cryptodome."):
            return None
        mapped = "Crypto" + fullname[len("Cryptodome"):]
        try:
            real_mod = importlib.import_module(mapped)
        except Exception:
            return None
        sys.modules[fullname] = real_mod
        return importlib.util.spec_from_loader(
            fullname,
            _AliasLoader(real_mod),
            is_package=hasattr(real_mod, "__path__"),
        )


class _AliasLoader(importlib.abc.Loader):
    def __init__(self, mod):
        self._mod = mod

    def create_module(self, spec):
        return self._mod

    def exec_module(self, module):
        return None


if "Cryptodome" not in sys.modules:
    try:
        sys.modules["Cryptodome"] = importlib.import_module("Crypto")
        sys.meta_path.append(_CryptodomeAliasFinder())
    except Exception:
        pass
''';

// Optional Python 3.11 extensions, Windows x64. Install each dependency group atomically.
const htmlArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/6c/dd/a834df6482147d48e225a49515aabc28974ad5a4ca3215c18a882565b028/html5lib-1.1-py2.py3-none-any.whl',
    digest: '0d78f8fde1c230e99fe37986a60526d7049ed4bf8a9fadbad5f00e22e58e041d'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/77/c6/040cbc72480d789a5f40d63fb484d3106554c4dfa2d2b70ad5022057750f/webencodings-0.6.1-py3-none-any.whl',
    digest: '7fab6269c8bf237c657876b52058ccb182e861518d1c695c1a9aaa8c1c105d5b'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/b7/ce/149a00dd41f10bc29e5921b496af8b574d8413afcd5e30dfa0ed46c2cc5e/six-1.17.0-py2.py3-none-any.whl',
    digest: '4721f391ed90541fddacab5acf947aa0d3dc7d27b2e1e8eda2be8970586c3274'
  ),
];
const yamlArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/c3/bc/97ed99d96263ae2e458d0ffbdfd5a6d172b754d51aa2b3b7c0103a3b6bf1/pyyaml-6.0.5-cp311-cp311-win_amd64.whl',
    digest: '7a96540ef91a14000deb0c261d0cd4e4c8c68615bcee32fbfbcdf3a61cee7b89'
  ),
];
const jsonPathArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/d6/77/626489efc6c6773bea612b93f9b8b4e817789c47251ec43a140948bb44f5/jsonpath_ng-1.18.0-py3-none-any.whl',
    digest: '9ac6c390bb4119d82504c047d430fb8785cb135458e5a1c2874a4246fa900f6a'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/a3/58/35da89ee790598a0700ea49b2a66594140f44dec458c07e8e3d4979137fc/ply-3.11-py2.py3-none-any.whl',
    digest: '096f9b8350b65ebd2fd1346b12452efe5b9607f7482813ffca50c22722a807ce'
  ),
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/14/2f/967ba146e6d58cf6a652da73885f52fc68001525b4197effc174321d70b4/jmespath-1.1.0-py3-none-any.whl',
    digest: 'a5663118de4908c91729bea0acadca56526eb2698e83de10cd116ae0f4e97c64'
  ),
];
const regexArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/2a/77/4d5865187363507591eba00bf6af7bbd500a14d7d2f9ae84c8086884198b/regex-2026.12.28-cp311-cp311-win_amd64.whl',
    digest: '925a3d12650f999ab933ad0fd272de1ebc161b3aad961fcecfe1824fe2adb5ba'
  ),
];
const protobufArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/42/58/ad17a11e101083565f338e9d21aa31bff4a10a81cbfec25f3dc6153bee11/protobuf-7.37.1-cp310-abi3-win_amd64.whl',
    digest: '95e9203bdda228df098d4edee78602d00d31939189cddebd488e2c3990834cc8'
  ),
];
const brotliArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/f4/6d/1001898f9e6666027f5357f846d8d7b80e743a3e49703d128cf8ed91abe8/brotli-1.2.1-cp311-cp311-win_amd64.whl',
    digest: '7248c282d7d6aef4ae89363da5fc3df7b9250eb04b252622955296eb5d0ea82f'
  ),
];
const pillowArtifacts = <WindowsArtifact>[
  (
    host: 'files.pythonhosted.org',
    path:
        '/packages/7d/f6/6e2d96413e4c9dbec12ea584d9e646d602877d4cce3ea669099f959deac6/pillow-13.0.0-cp311-cp311-win_amd64.whl',
    digest: 'd7710eb676e9bb68965cb045be0d333b4c0d7f9dfbaa7fbf121385b1588683d3'
  ),
];
