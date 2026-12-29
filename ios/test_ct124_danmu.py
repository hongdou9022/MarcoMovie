"""Offline CT-124 checks. Apple-only QuickJS/XCTest coverage lives in the same Swift fixture."""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import prepare_ios


IOS = Path(__file__).resolve().parent
CORE = IOS / "Sources/MarcoIOSCore"
SERVICES = CORE / "Services"
STAGING = IOS / ".build"


def swift_section(path, start, end):
    text = path.read_text(encoding="utf-8")
    position = text.index(start)
    return text[position:text.index(end, position)]


class PortableDanmuTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        STAGING.mkdir(exist_ok=True)
        temp = tempfile.TemporaryDirectory(dir=STAGING)
        cls.addClassCleanup(temp.cleanup)
        cls.stage = Path(temp.name)
        cls.binary = cls.stage / ("fixture.exe" if os.name == "nt" else "fixture")

    def test_pinned_pair_and_notices(self):
        origin = IOS.parent / "shared/script-host/danmu"
        runner = (SERVICES / "PortableDanmuRunner.swift").read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory(dir=STAGING) as stage:
            source = Path(stage) / "fixture"
            target = Path(stage) / "bundle"
            source.mkdir()
            for name in ("protocol.js", "engine.js", "NOTICE.txt", "LICENSE.danmu_api"):
                shutil.copyfile(origin / name, source / name)
            prepare_ios.sync_portable_danmu(source, target)
            self.assertEqual({p.name for p in target.iterdir()}, {p.name for p in source.iterdir()})
            for name in ("protocol.js", "engine.js"):
                data = (target / name).read_bytes()
                self.assertEqual(data, (source / name).read_bytes().replace(b"\r\n", b"\n"))
                self.assertIn(hashlib.sha256(data).hexdigest(), runner)
                (source / name).write_bytes(data + b"\n")
                with self.assertRaisesRegex(ValueError, "Unreviewed"):
                    prepare_ios.sync_portable_danmu(source, target)
                self.assertEqual(data, (target / name).read_bytes())
                (source / name).write_bytes(data)

    def build_fixture(self):
        if self.binary.exists():
            return
        # Build the production Foundation code without the UIKit, Keychain or QuickJS dependencies.
        playback = SERVICES / "DanmuPlayback.swift"
        base = "".join([
            "import Foundation\n",
            swift_section(CORE / "Models/MarcoModels.swift", "public enum DanmuMode:", "public struct DanmuSourceEntry"),
            swift_section(SERVICES / "DanmuService.swift", "public struct DanmuMatchCandidate:", "// MARK: - 3-Way"),
            swift_section(playback, "extension DanmuSegmentCache", "enum DanmuIdentity"),
            swift_section(playback, "public struct DanmuTrack:", "extension DanmuService"),
        ])
        support = self.stage / "DanmuSupport.swift"
        support.write_text(base, encoding="utf-8")
        command = ["swiftc", "-parse-as-library", "-D", "CT124_PORTABLE"]
        if os.name == "nt" and os.getenv("SDKROOT"):
            command.extend(["-sdk", os.environ["SDKROOT"]])
        command.extend([
            support, SERVICES / "PortableDanmu.swift", SERVICES / "PortableDanmuHTTP.swift",
            SERVICES / "PortableDanmuCatalog.swift", CORE / "Playback/DanmuLanePlanner.swift",
            IOS / "Tests/MarcoIOSCoreTests/PortableDanmuTests.swift",
            IOS / "Tests/MarcoIOSCoreTests/DanmuWindowTests.swift", "-o", self.binary,
        ])
        build = subprocess.run(command, cwd=self.stage, capture_output=True, timeout=120)
        self.assertEqual(build.returncode, 0, build.stderr.decode("utf-8", errors="replace"))

    @unittest.skipUnless(shutil.which("swiftc"), "Swift compiler unavailable")
    def test_swift_catalog_http_and_rendering(self):
        self.build_fixture()
        fixtures = IOS.parent / "scripts/fixtures/ct125"
        run = subprocess.run([self.binary, fixtures / "reselection.json", fixtures / "timeline.json"],
                             cwd=self.stage, capture_output=True, timeout=30)
        self.assertEqual(run.returncode, 0, run.stderr.decode("utf-8", errors="replace"))
        self.assertIn(b"Swift CT124 OK", run.stdout)

    @unittest.skipUnless(shutil.which("swiftc") and shutil.which("node"), "Swift and Node required")
    def test_swift_shared_episode_selection(self):
        self.build_fixture()
        matrix = self.stage / "episodes.json"
        packet = subprocess.run(["node", IOS / "Tests/ct139_catalog.cjs"], cwd=self.stage,
                                capture_output=True, timeout=20, check=True)
        matrix.write_bytes(packet.stdout)
        run = subprocess.run([self.binary, matrix], cwd=self.stage, capture_output=True, timeout=30)
        self.assertEqual(run.returncode, 0, run.stderr.decode("utf-8", errors="replace"))
        self.assertIn(b"Swift CT139 OK", run.stdout)
