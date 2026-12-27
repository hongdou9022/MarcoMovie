"""Host-only guards for the two different Android installation probes. Never invoke ADB."""
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import run_android_upgrade as upgrade
import run_update_isolation_probe as parser_probe


class UpgradeSafety(unittest.TestCase):
    def setUp(self):
        self.build = SimpleNamespace(edition='mobile', package='local.ct66.mobile.p' + 'a' * 16,
                                     namespace='com.cloud.movie', hashes={'old': 'b' * 64})
        self.serial = '127.0.0.1:12345'
        self.device = upgrade.Device(self.serial, self.build, 'c' * 64)

    def test_nonlocal_or_production_package_refused_before_adb(self):
        with self.assertRaises(RuntimeError):
            upgrade.Device('USB', self.build, 'c' * 64)
        for invalid in ('com.cloud.movie', 'local.al14.mobile', 'local.ct66.tv.p' + 'a' * 16):
            self.build.package = invalid
            with self.assertRaises(RuntimeError):
                upgrade.Device(self.serial, self.build, 'c' * 64)

    def test_explicit_target_and_package_collision(self):
        listing = f'package:{self.device.qa}\npackage:{self.build.package}\n'
        with patch.object(upgrade.subprocess, 'run', return_value=SimpleNamespace(
                returncode=0, stdout=listing.encode(), stderr=b'')) as run:
            with self.assertRaisesRegex(RuntimeError, 'already present'):
                self.device.absent()
            self.assertEqual(run.call_count, 1)
            self.assertEqual(run.call_args.args[0][1:4], ['-s', self.serial, 'shell'])

    def test_foreground_change_and_unknown_owner(self):
        self.device.shell = Mock(return_value='mCurrentFocus=Window{abc u0 other/.MainActivity}')
        with self.assertRaisesRegex(RuntimeError, 'foreground'):
            self.device.foreground()
        with self.assertRaisesRegex(RuntimeError, 'not installed by this run'):
            self.device.owned()
        self.device.created = True
        self.device.sha = Mock(return_value='f' * 64)
        with self.assertRaisesRegex(RuntimeError, 'identity'):
            self.device.owned('old')
        self.device.sha.return_value = self.build.hashes['old']
        self.device.shell.return_value = f'package:{self.build.package} uid:12345'
        self.device.owned('old')
        self.device.shell.return_value = f'package:{self.build.package} uid:12346'
        with self.assertRaisesRegex(RuntimeError, 'UID'):
            self.device.owned('old')

    def test_tv_home_identifies_only_qa_nodes(self):
        self.build.edition = 'tv'
        self.build.package = 'local.ct66.tv.p' + 'b' * 16
        device = upgrade.Device(self.serial, self.build, 'c' * 64)
        device.foreground = Mock()

        def tree(*titles):
            return '<hierarchy>' + ''.join(
                f'<node package="{device.qa}" text="{text}"/>' for text in titles) + '</hierarchy>'

        device.adb = Mock(return_value=tree('未完待续'))
        device.home()
        device.adb.return_value = tree('继续观看', '我的收藏', '片库')
        device.home()
        device.adb.return_value = tree('继续观看', '我的收藏', '片库').replace(
            f'package="{device.qa}" text="片库"', 'package="other" text="片库"')
        with self.assertRaisesRegex(RuntimeError, 'home'):
            device.home()

    @patch('builtins.print')
    def test_fresh_install_never_replaces(self, _output):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'old.apk'
            path.write_bytes(b'offline')
            self.build.apks = {'old': path}
            self.build.hashes['old'] = upgrade.digest(path)
            self.device.absent = Mock()
            self.device.foreground = Mock()
            self.device.owned = Mock()
            self.device.adb = Mock(return_value='Success')
            self.device.install('old')
            self.device.absent.assert_called_once()
            flags = self.device.adb.call_args.args
            self.assertIn('-R', flags)
            self.assertFalse(set(flags) & {'-r', '-g', '-d'})
            self.device.owned.assert_called_once_with('old')

    @patch('builtins.print')
    def test_transport_success_is_not_package_success(self, _output):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'foreign.apk'
            path.write_bytes(b'offline')
            self.build.apks = {'foreign': path}
            self.build.hashes['foreign'] = upgrade.digest(path)
            self.device.foreground = Mock()
            self.device.owned = Mock()
            rejection = 'INSTALL_FAILED_UPDATE_INCOMPATIBLE'
            self.device.adb = Mock(return_value=f'Success\nFailure [{rejection}: fixture]')
            self.device.install('foreign', 'middle', rejection)
            self.assertEqual(self.device.owned.call_count, 2)
            with self.assertRaisesRegex(RuntimeError, 'outcome'):
                self.device.install('foreign', 'middle', 'INSTALL_FAILED_VERSION_DOWNGRADE')
            self.device.adb.return_value = 'Success'
            with self.assertRaisesRegex(RuntimeError, 'outcome'):
                self.device.install('foreign', 'middle', rejection)

    @patch('builtins.print')
    @patch.object(upgrade.time, 'sleep')
    def test_installer_timeout_is_not_a_cancellation(self, _sleep, _output):
        self.device.foreground = Mock()
        self.device.home = Mock()
        self.device.owned = Mock()
        self.device.shell = Mock(side_effect=[
            'INSTRUMENTATION_RESULT: ct66=ok_cancel_restricted_timeout_other_window',
            'INSTRUMENTATION_RESULT: ct66=ok_retry_restricted_cancelled',
        ])
        self.device.phase('cancel', 'middle')
        self.device.phase('retry', 'middle')
        self.assertEqual(self.device.errors, ['unconfirmed_cancel_restricted_timeout_other_window'])

    def test_parser_probe_stops_if_either_id_was_present(self):
        for edition, package in parser_probe.PACKAGES.items():
            for suffix in ('', '.test'):
                with self.subTest(edition=edition, suffix=suffix), patch.object(
                    sys, 'argv', ['probe', '--edition', edition, '--serial', 'emulator-5554']
                ), patch.object(parser_probe, 'run_adb', side_effect=[
                    '1', 'package:android\npackage:' + package + suffix
                ]) as adb:
                    with self.assertRaisesRegex(RuntimeError, 'clean disposable AVD'):
                        parser_probe.main()
                    self.assertEqual(adb.call_count, 2)
                    self.assertTrue(all(call.args[:2] == ('emulator-5554', 'shell')
                                        for call in adb.call_args_list))


if __name__ == '__main__':
    unittest.main(verbosity=2)
