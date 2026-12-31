"""Offline, unprivileged tests of the production iOS update policy and reminders."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


IOS = Path(__file__).resolve().parent
SERVICES = IOS / "Sources/MarcoIOSCore/Services"
APP = IOS / "Sources/MarcoMovieIOS"


class UpdateTests(unittest.TestCase):
    def test_policy_is_the_only_ui_route(self):
        settings = (APP / "Features/Settings/SettingsDetailViewControllers.swift").read_text("utf-8")
        for source in APP.rglob("*.swift"):
            ui = source.read_text("utf-8")
            for old in (".checkForUpdate(", "trollStoreInstallUrl(", "officialDownloadPageUrl", "downloadVerifiedIpa("):
                self.assertNotIn(old, ui, source.name)
        self.assertIn("store.updates.check(manual: true", settings)
        notices = (APP / "App/RemoteNoticePresenter.swift").read_text("utf-8")
        self.assertIn("scopeResolved && !CloudTVAccount.usesStationUpdates", notices)
        self.assertLess(notices.index("guard permitsLegacyNotices else"), notices.index("restoreCachedBlockingIfNeeded()"))
        account = (SERVICES / "CloudTVAccount.swift").read_text("utf-8")
        self.assertIn("request(owner: expected, path: device.path)", account)
        self.assertIn('authorized("/api/v2/me/" + path', account)
        coordinator = (APP / "App/CloudTVUpdateCoordinator.swift").read_text("utf-8")
        self.assertIn("fresh.sameRelease(as: expected)", coordinator)
        self.assertIn("UIApplication.shared.open(fresh.url", coordinator)
        self.assertIn("MarcoScreenAwakeGuard.shared.isKeepingScreenAwake", coordinator)

    @unittest.skipUnless(shutil.which("swiftc"), "Swift compiler unavailable")
    def test_swift_policy(self):
        (IOS / ".build").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=IOS / ".build") as folder:
            stage = Path(folder)
            binary = stage / ("updates.exe" if os.name == "nt" else "updates")
            command = ["swiftc", "-parse-as-library", "-D", "CT145_PORTABLE"]
            if os.name == "nt" and os.getenv("SDKROOT"):
                command.extend(["-sdk", os.environ["SDKROOT"]])
            command.extend([SERVICES / "CloudTVUpdateKey.swift", SERVICES / "CloudTVUpdatePolicy.swift",
                            SERVICES / "CloudTVUpdateGate.swift", IOS / "Tests/MarcoIOSCoreTests/CloudTVUpdateTests.swift",
                            "-o", binary])
            build = subprocess.run(command, cwd=stage, capture_output=True, timeout=120)
            self.assertEqual(build.returncode, 0, build.stderr.decode("utf-8", errors="replace"))
            args = [binary]
            if shutil.which("node"):
                script = """
                import {createPublicKey} from 'node:crypto';
                import {signingFixture, payload, repository, release} from './web/tests/update-fixture.mjs';
                import {verifyIndex, matchUpdate} from './web/shared/update-policy.mjs';
                const signer = signingFixture();
                const now = Date.now();
                const pkcs1 = createPublicKey(signer.privateKey).export({format:'der', type:'pkcs1'}).toString('base64');
                const fixtures = [];
                for (const repo of [repository, "Movie-Club/Fork_2.0"]) {
                    const doc = repo === repository ? payload() :
                        {...payload(1, [release("ios", 155, "stable", {repo})]), repository:repo};
                    const envelope = signer.envelope(doc);
                    const signed = await verifyIndex(JSON.stringify(envelope), repo.toLowerCase(), now, signer.spki);
                    const response = matchUpdate({platform:'ios', channel:'stable', build:126, abi:'arm64', os:15},
                        {enabled:true, allowPreview:false, proxies:[]}, signed);
                    fixtures.push({response, pkcs1, now});
                }
                process.stdout.write(JSON.stringify(fixtures));
                """
                fixture = subprocess.run(["node", "--input-type=module", "-e", script], cwd=IOS.parent,
                                         capture_output=True, check=True, timeout=30)
                fixtures = json.loads(fixture.stdout)
                self.assertEqual(len(fixtures), 2)
                for i, item in enumerate(fixtures):
                    sample = stage / f"fixture{i}.json"
                    sample.write_text(json.dumps(item), encoding="utf-8")
                    args.append(sample)
            run = subprocess.run(args, cwd=stage, capture_output=True, timeout=40)
            self.assertEqual(run.returncode, 0, run.stderr.decode("utf-8", errors="replace"))
            self.assertIn(b"Swift CT145 OK", run.stdout)
            if len(args) > 1:
                self.assertEqual(run.stdout.count(b"Shared update fixture OK"), 2)
