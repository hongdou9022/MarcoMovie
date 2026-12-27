"""Offline CLI checks. Never invoke the Android toolchain or use existing build outputs."""
from contextlib import ExitStack
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parent
BASE = '7754becc57ed7e3e4fdcede1eed619190aab3899'
COMPARE_BASE = '--compare-base' in sys.argv
ENTRIES = ('build_android_tv', 'build_android_mobile', 'build_android')
ARM32, ARM64 = 'armeabi-v7a', 'arm64-v8a'


class BuildCLI(unittest.TestCase):
    def setUp(self):
        base = SCRIPTS.parent / 'build/al14-lab'
        base.mkdir(parents=True, exist_ok=True)
        temp = tempfile.TemporaryDirectory(prefix='ct110-', dir=base)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.scripts = self.root / 'scripts'
        self.scripts.mkdir()
        # Only the entry points and their pure CLI dependencies are present.
        for module in (*ENTRIES, 'android_build_cli', 'android_package_names'):
            shutil.copyfile(SCRIPTS / f'{module}.py', self.scripts / f'{module}.py')

    def check_exit(self, entry, argv, status, **env):
        # No inherited SDK, PYTHONPATH, signing credentials or site packages.
        env.update(SYSTEMROOT=os.environ.get('SYSTEMROOT', ''), TEMP=str(self.root), TMP=str(self.root),
                   MARCOMOVIE_SIGNING_PROPERTIES=str(self.root / 'missing.properties'))
        before = {p: p.read_bytes() for p in self.root.rglob('*') if p.is_file()}
        result = subprocess.run(
            [sys.executable, '-B', '-S', '-X', 'utf8', self.scripts / f'{entry}.py', *argv],
            cwd=self.root, env=env, capture_output=True, encoding='utf8', timeout=10,
        )
        self.assertEqual(result.returncode, status, result.stderr)
        self.assertEqual(before, {p: p.read_bytes() for p in self.root.rglob('*') if p.is_file()})
        self.assertNotIn('Traceback', result.stderr)
        if status:
            self.assertIn('usage:', result.stderr)
        else:
            self.assertIn('--abi', result.stdout)
            self.assertIn(ARM32, result.stdout)
            self.assertIn(ARM64, result.stdout)
            self.assertEqual('--edition' in result.stdout, entry == 'build_android')

    def test_help_precedes_dependencies_and_environment(self):
        for entry in ENTRIES:
            for flag in ('-h', '--help'):
                with self.subTest(entry=entry, flag=flag):
                    self.check_exit(entry, [flag], 0)
                    self.check_exit(entry, [flag], 0, MARCOMOVIE_ABI=ARM32)
                    self.check_exit(entry, [flag], 0, MARCOMOVIE_ABI='invalid',
                                    MARCOMOVIE_ANDROID_EDITION='invalid')

    def test_invalid_arguments_stop_before_build(self):
        for entry in ENTRIES:
            for args in (['--unknown'], ['extra'], ['--ab', ARM32], ['--abi'], ['--abi='],
                         ['--abi', ''], ['--abi', '  '], ['--abi=arm64-v8'], ['--abi', ARM64, 'extra'],
                         ['--abi', ARM32, '--abi=' + ARM64], ['--abi=' + ARM64, '--abi', ARM64]):
                with self.subTest(entry=entry, args=args):
                    self.check_exit(entry, args, 2, MARCOMOVIE_ABI=ARM32)
            for value in ('invalid', '', '   '):
                with self.subTest(entry=entry, env=value):
                    self.check_exit(entry, [], 2, MARCOMOVIE_ABI=value)

    def test_edition_only_on_dispatcher(self):
        for entry in ENTRIES[:2]:
            self.check_exit(entry, ['--edition', 'all'], 2)
        for args in (['--edition'], ['--edition='], ['--edition=other'], ['--ed', 'tv'],
                     ['--edition', 'tv', '--edition=mobile'], ['--edition=tv', '--abi']):
            with self.subTest(args=args):
                self.check_exit('build_android', args, 2)
        self.check_exit('build_android', [], 2, MARCOMOVIE_ANDROID_EDITION='other')

    def route(self, entry, argv, **env):
        # Import the actual modules as the probe scripts do. Stub both build
        # boundaries and route the split validation reports to this case only.
        calls = []
        with ExitStack() as stack:
            stack.enter_context(patch.dict(sys.modules))
            stack.enter_context(patch.object(os, 'environ', env))
            stack.enter_context(patch.object(sys, 'argv', [entry + '.py', *argv]))
            stack.enter_context(patch('urllib.request.urlopen', side_effect=AssertionError('download')))
            child = stack.enter_context(patch('subprocess.run'))
            import build_android
            import build_android_mobile
            import build_android_tv

            self.assertEqual(build_android.BUILD, build_android.ROOT / 'android-tv/build')
            for module in (build_android_tv, build_android_mobile):
                edition = module.MODULE.name.removeprefix('android-')
                reports = self.root / module.MODULE.name / 'build'
                reports.mkdir(parents=True, exist_ok=True)
                stack.enter_context(patch.object(module, 'ROOT', self.root))
                stack.enter_context(patch.object(module, 'BUILD', reports))
                stack.enter_context(patch.object(module, 'build_one_abi',
                                                side_effect=lambda abi, ed=edition: calls.append((ed, abi))))

            def split(cmd, *, cwd, check):
                self.assertEqual(cwd, self.root)
                self.assertTrue(check)
                self.assertEqual(cmd[:3], [sys.executable, '-X', 'utf8'])
                self.assertEqual(len(cmd), 6)
                self.assertEqual(cmd[4], '--abi')
                module = next(m for m in (build_android_tv, build_android_mobile)
                              if Path(m.__file__).resolve() == Path(cmd[3]))
                abi = cmd[5]
                edition = module.MODULE.name.removeprefix('android-')
                calls.append((edition, abi))
                (module.BUILD / f'build-validation-{abi}.json').write_text(
                    json.dumps(dict(edition=edition, abi=abi)), encoding='utf8')

            child.side_effect = split
            sys.modules[entry].main()
            return calls

    @unittest.skipUnless(COMPARE_BASE, 'use --compare-base with local Git history')
    def test_baseline_requested_unintended_builds(self):
        for entry, edition in zip(ENTRIES, ('tv', 'mobile')):
            path = self.scripts / f'{entry}.py'
            path.write_bytes(subprocess.check_output(
                ['git', 'show', f'{BASE}:scripts/{entry}.py'], cwd=SCRIPTS.parent,
                env=dict(os.environ, GIT_NO_LAZY_FETCH='1')))
            spec = importlib.util.spec_from_file_location(entry, path)
            legacy = importlib.util.module_from_spec(spec)
            # Never run the old file as __main__. route() replaces both build
            # paths before the first call, including for -h and --help.
            with patch.dict(sys.modules, {entry: legacy}), patch.object(os, 'environ', {}):
                spec.loader.exec_module(legacy)
                for args in (['-h'], ['--help'], ['--unknown'], ['--abi'], ['--abi='], ['--abi', '']):
                    with self.subTest(entry=entry, args=args):
                        self.assertEqual(self.route(entry, args), [(edition, ARM32), (edition, ARM64)])
                self.assertEqual(self.route(entry, ['--help'], MARCOMOVIE_ABI=ARM64), [(edition, ARM64)])
                self.assertEqual(self.route(entry, ['--abi', ARM32, '--abi=' + ARM64]), [(edition, ARM32)])

    def test_single_abi_and_override(self):
        for entry, edition in zip(ENTRIES, ('tv', 'mobile')):
            for args, env, expected in ((['--abi', ARM32], ARM64, ARM32),
                                        (['--abi=' + ARM64], 'invalid', ARM64), ([], f' {ARM64} ', ARM64)):
                with self.subTest(entry=entry, args=args):
                    self.assertEqual(self.route(entry, args, MARCOMOVIE_ABI=env), [(edition, expected)])

    def test_split_commands_and_reports(self):
        for entry, edition in zip(ENTRIES, ('tv', 'mobile')):
            self.assertEqual(self.route(entry, []), [(edition, ARM32), (edition, ARM64)])
            report = self.root / f'android-{edition}/build/build-validation.json'
            self.assertEqual(json.loads(report.read_text(encoding='utf8')), dict(
                edition=edition, split_apks=[dict(edition=edition, abi=abi) for abi in (ARM32, ARM64)]))

    def test_dispatcher_does_not_leak_edition_to_child(self):
        tv = [('tv', ARM32), ('tv', ARM64)]
        mobile = [('mobile', ARM32), ('mobile', ARM64)]
        self.assertEqual(self.route('build_android', []), tv + mobile)
        self.assertEqual(self.route('build_android', ['--edition', 'tv']), tv)
        self.assertEqual(self.route('build_android', ['--edition=mobile']), mobile)
        self.assertEqual(self.route('build_android', ['--edition=all', '--abi', ARM64]),
                         [('tv', ARM64), ('mobile', ARM64)])
        self.assertEqual(self.route('build_android', [], MARCOMOVIE_ANDROID_EDITION=' TV ',
                                    MARCOMOVIE_ABI=ARM32), [('tv', ARM32)])
        self.assertEqual(self.route('build_android', ['--abi=' + ARM32, '--edition=mobile'],
                                    MARCOMOVIE_ANDROID_EDITION='tv', MARCOMOVIE_ABI=ARM64),
                         [('mobile', ARM32)])


if __name__ == '__main__':
    if COMPARE_BASE:
        sys.argv.remove('--compare-base')
    unittest.main(verbosity=2)
