"""Run the real device settings decoder, lookup, cache and formatting without UIKit or a network."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


IOS = Path(__file__).resolve().parent
CORE = IOS / "Sources/MarcoIOSCore"
SERVICES = CORE / "Services"


class RatingTests(unittest.TestCase):
    def test_rating_entry_points(self):
        app = IOS / "Sources/MarcoMovieIOS"
        for path, method in (
            ("Features/Home/HomeViewController.swift", "ratingStrip.bind(video: video"),
            ("Features/Detail/VideoDetailViewController.swift", "ratingStrip.bind(video: displayVideo"),
            ("Features/Detail/SplitMiniPlayerViewController.swift", "ratingStrip.bind(video: displayVideo"),
            ("Player/CinemaPlayerViewController.swift", "ratingStrip.bind(video: context.video"),
        ):
            with self.subTest(path=path):
                source = (app / path).read_text(encoding="utf-8")
                self.assertIn(method, source)
                self.assertIn("CloudTVRatingStrip()", source)
        player = (app / "Player/CinemaPlayerViewController.swift").read_text(encoding="utf-8")
        self.assertIn("!context.isLive, !context.isPrivate, !context.demoPreviewMode", player)
        strip = (app / "DesignSystem/CloudTVRatingStrip.swift").read_text(encoding="utf-8")
        for control in ("scope.acceptsSite", ".marcoPrivacyDidChange", ".cloudTVRatingsChanged",
                        "self.input == input", "self.scope.ratingRevision == epoch", "isExternalLibrarySite"):
            self.assertIn(control, strip)

    @unittest.skipUnless(shutil.which("swiftc"), "Swift compiler unavailable")
    def test_provider_contracts(self):
        (IOS / ".build").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=IOS / ".build") as folder:
            stage = Path(folder)
            scope = (SERVICES / "CloudTVManaged.swift").read_text(encoding="utf-8")
            profile = scope[scope.index("public struct CloudTVMetadata:"):scope.index("struct CloudTVDrives:")]
            support = stage / "CloudTVMetadata.swift"
            state = scope[scope.index("public final class CloudTVScope:"):scope.index("    var language: String {")]
            state += scope[scope.index("    func activate("):scope.index("    func apply(drives:")] + "}\n"
            state += scope[scope.index("public extension Notification.Name {\n    static let cloudTVRatingsChanged"):]
            model = (CORE / "Models/MarcoModels.swift").read_text(encoding="utf-8")
            media = model[model.index("public struct ExternalSubtitleTrack:"):model.index("public struct SourceVerificationChallenge:")]
            media += model[model.index("public struct CmsVideo:"):model.index("public struct CmsListing:")]
            parser = (CORE / "Parser/CmsParser.swift").read_text(encoding="utf-8")
            client = (CORE / "Network/CmsClient.swift").read_text(encoding="utf-8")
            media += "enum CmsParser {\n" + parser[
                parser.index("    public static func isBrokenPosterUrl("):parser.index("    public static func upgradePosterUrlToHd(")
            ] + "}\n"
            media += "struct CmsClient {\n" + client[
                client.index("    func mergeVideoFallback("):client.index("    private func appendQuery(", client.index("    func mergeVideoFallback("))
            ] + "}\n"
            scraper = (SERVICES / "EpisodeScraperService.swift").read_text(encoding="utf-8")
            media += "enum SeriesScraperService {\n" + scraper[
                scraper.index("    public static func parseChineseInt("):scraper.index("    public static func normalizeWorkCoreTitle(")
            ] + "}\n"
            logo = (SERVICES / "StylizedTitleLogoService.swift").read_text(encoding="utf-8")
            media += "public enum StylizedTitleLogoService {\n"
            media += logo[logo.index("    public struct MdblistRatingResult:"):logo.index("    private static let mdblistLock")]
            media += logo[logo.index("    public static func parseMdblistJson("):logo.index("    private static func extractMdblistErrorMessage(")]
            media += "}\n"
            compat = (CORE / "Compatibility/URLSessionCompat.swift").read_text(encoding="utf-8")
            http = (SERVICES / "CloudTVRatingHTTP.swift").read_text(encoding="utf-8")
            support.write_text(http[:http.index("extension CloudTVRatingService")] + compat + profile + state + media,
                               encoding="utf-8")
            binary = stage / ("ratings.exe" if os.name == "nt" else "ratings")
            command = ["swiftc", "-parse-as-library", "-D", "CT144_PORTABLE"]
            if os.name == "nt" and os.getenv("SDKROOT"):
                command.extend(["-sdk", os.environ["SDKROOT"]])
            command.extend([support, SERVICES / "CanonicalTitleCleaner.swift", SERVICES / "CloudTVRatings.swift",
                            IOS / "Tests/MarcoIOSCoreTests/CloudTVRatingTests.swift", "-o", binary])
            build = subprocess.run(command, cwd=stage, capture_output=True, timeout=120)
            self.assertEqual(build.returncode, 0, build.stderr.decode("utf-8", errors="replace"))
            run = subprocess.run([binary], cwd=stage, capture_output=True, timeout=40)
            self.assertEqual(run.returncode, 0, run.stderr.decode("utf-8", errors="replace"))
            self.assertIn(b"Swift CT144 OK", run.stdout)
