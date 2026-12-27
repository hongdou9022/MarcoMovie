"""CT-66. Run one disposable in-place upgrade on an explicitly assigned local MuMu."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from xml.etree import ElementTree

from ct66.fixture import Build, digest, require


class Device:
    def __init__(self, serial, build, qa_digest):
        require(re.fullmatch(r'127\.0\.0\.1:[1-9]\d{3,4}', serial), 'expected an assigned local MuMu')
        require(re.fullmatch(r'[0-9a-f]{64}', qa_digest), 'expected QA SHA-256')
        self.command = [os.environ.get('ADB', 'adb'), '-s', serial]
        self.build = build
        self.qa = 'local.al14.' + build.edition
        self.qa_digest = qa_digest
        self.package = build.package
        require(re.fullmatch(r'local\.ct66\.' + build.edition + r'\.p[0-9a-f]{16}', self.package),
                'unexpected package ID')
        self.created = False
        self.uid = None
        self.errors = []

    def adb(self, *args, check=True, binary=False):
        try:
            proc = subprocess.run([*self.command, *args], capture_output=True, timeout=150)
        except (OSError, subprocess.TimeoutExpired):
            raise RuntimeError('assigned device unavailable') from None
        require(not check or not proc.returncode, 'device command failed: ' + args[0])
        if binary:
            return proc.stdout
        return (proc.stdout + proc.stderr).decode('utf8', 'replace').strip()

    def shell(self, *args):
        return self.adb('shell', *args)

    def path(self, package):
        line = self.shell('pm', 'path', package)
        require(re.fullmatch(r'package:/data/app/[\w.+=~/\-]+/base\.apk', line), 'unexpected base APK')
        return line[8:]

    def sha(self, package):
        return self.shell('sha256sum', self.path(package)).split()[0]

    def absent(self):
        packages = self.shell('pm', 'list', 'packages', '-u', '--user', '0')
        require('package:' + self.qa in packages.splitlines(), 'missing QA package')
        require('package:' + self.package not in packages.splitlines(), 'fixture package already present')

    def foreground(self):
        window = self.shell('dumpsys', 'window')
        require(re.search(r'mCurrentFocus=.+?\s' + re.escape(self.qa + '/' + self.build.namespace)
                          + r'\.MainActivity[}\s]', window), 'QA not in foreground, stopped')

    def home(self):
        self.foreground()
        tree = self.adb('exec-out', 'uiautomator', 'dump', '/dev/tty')
        start, end = tree.find('<hierarchy'), tree.find('</hierarchy>')
        require(0 <= start < end, 'QA hierarchy unavailable')
        root = ElementTree.fromstring(tree[start:end + len('</hierarchy>')])
        labels = {node.get('text') for node in root.iter('node') if node.get('package') == self.qa}
        if self.build.edition == 'tv':
            # HomeScreen can show the managed-site library below the curated shelf.
            home = '未完待续' in labels or {'继续观看', '我的收藏', '片库'} <= labels
        else:
            home = '继续观看' in labels
        require(home, 'QA home not confirmed')
        self.foreground()

    def preflight(self):
        require(self.adb('get-state') == 'device' and self.shell('am', 'get-current-user') == '0'
                and self.shell('pm', 'list', 'users').count('UserInfo{') == 1, 'unexpected user or device')
        abis = self.shell('getprop', 'ro.product.cpu.abilist').split(',')
        require(abis[0] == 'x86_64' and 'arm64-v8a' in abis
                and self.shell('getprop', 'ro.dalvik.vm.native.bridge') == 'libnb.so'
                and '-R: disallow replacement' in self.adb('shell', 'pm', 'help', check=False), 'unsupported emulator')
        self.absent()
        self.home()
        require(self.sha(self.qa) == self.qa_digest, 'QA build changed')
        base = self.build.root / 'qa-public.apk'
        base.write_bytes(self.adb('exec-out', 'cat', self.path(self.qa), binary=True))
        require(digest(base) == self.qa_digest, 'QA hash mismatch')
        self.qa_cert = self.build.certificate(base)
        print(self.build.edition, 'QA identity and home checked, API',
              self.shell('getprop', 'ro.build.version.sdk'), flush=True)

    def owned(self, expected=None):
        require(self.created, 'fixture not installed by this run')
        sha = self.sha(self.package)
        names = ('old', 'middle', 'target') if expected is None else (expected,)
        require(any(self.build.hashes[name] == sha for name in names), 'installed APK identity changed')
        line = self.shell('pm', 'list', 'packages', '-U', '--user', '0', self.package)
        match = re.fullmatch('package:' + re.escape(self.package) + r' uid:(\d+)', line)
        require(match and (self.uid is None or match[1] == self.uid), 'installed UID changed')
        self.uid = match[1]

    def install(self, name, previous=None, rejection=None):
        path = self.build.apks[name]
        require(digest(path) == self.build.hashes[name], 'fixture bytes changed')
        require(name in ('old', 'middle', 'target', 'foreign'), 'unknown install candidate')
        if previous:
            self.owned(previous)
        else:
            require(name == 'old' and not self.created, 'unexpected first install')
            self.absent()
        self.foreground()
        result = self.adb('install', '--streaming', '--no-incremental', '--user', '0', '-t',
                          '-r' if previous else '-R', str(path), check=False)
        # Some MuMu builds report a successful transport and exit 0 before a package failure.
        failures = re.findall(r'\bINSTALL_[A-Z_]+\b', result)
        if rejection:
            self.owned(previous)
            require(failures == [rejection], 'unexpected package manager outcome: ' + name)
        else:
            require('Success' in result.splitlines() and not failures, 'install failed: ' + name)
            self.created = True
            self.owned(name)
        print(self.build.edition, rejection or name, 'verified', flush=True)

    def phase(self, phase, installed):
        self.owned(installed)
        self.foreground()
        output = self.shell('am', 'instrument', '-w', '-e', 'phase', phase,
                            self.package + '/' + self.build.namespace + '.UpgradeProbe')
        match = re.search(r'^INSTRUMENTATION_RESULT: ct66=(\w+)\s*$', output, re.M)
        require(match, 'no result for ' + phase)
        status = match[1]
        require(status.startswith('ok_' + phase + '_'), phase + ': ' + status)
        self.owned(installed)
        if phase in ('cancel', 'retry'):
            if status not in (f'ok_{phase}_allowed_cancelled', f'ok_{phase}_restricted_cancelled'):
                # Still verify the target installation, report failure after cleanup.
                status = status.replace('ok_', 'unconfirmed_', 1)
                self.errors.append(status)
            time.sleep(1)
            self.home()
        print(self.build.edition, status, flush=True)

    def exercise(self):
        self.preflight()
        self.build.create()
        require(self.qa_cert not in self.build.certs.values(), 'fixture must use a different signer')
        self.home()
        require(self.sha(self.qa) == self.qa_digest, 'QA changed while building')
        try:
            self.install('old')
            self.phase('seed', 'old')
            self.install('middle', 'old')
            self.phase('resume', 'middle')
            self.install('foreign', 'middle', 'INSTALL_FAILED_UPDATE_INCOMPATIBLE')
            self.install('old', 'middle', 'INSTALL_FAILED_VERSION_DOWNGRADE')
            self.phase('callback', 'middle')
            self.phase('lost', 'middle')
            self.phase('recover', 'middle')
            self.phase('cancel', 'middle')
            self.phase('retry', 'middle')
            self.install('target', 'middle')
            self.phase('final', 'target')
            self.phase('restart', 'target')
            require(not self.errors, 'unexpected result: ' + ', '.join(self.errors))
        finally:
            if self.created:
                self.owned()
                require(self.adb('uninstall', self.package) == 'Success', 'fixture cleanup failed')
                self.absent()
                print(self.build.edition, 'fixture removed', flush=True)
            require(self.sha(self.qa) == self.qa_digest, 'QA changed')
            self.home()
            print(self.build.edition, 'QA home and original APK confirmed', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--edition', required=True, choices=('mobile', 'tv'))
    parser.add_argument('--serial', required=True, help='assigned loopback MuMu serial')
    parser.add_argument('--qa-sha256', required=True, help='pinned SHA-256 of already installed QA base APK')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='ct66-') as tmp:
        build = Build(Path(tmp), args.edition)
        Device(args.serial, build, args.qa_sha256.lower()).exercise()


if __name__ == '__main__':
    main()
