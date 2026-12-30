"""Inline HTTPS fixtures for TV personal folders, authorization and navigation."""
from pathlib import Path
import os
import subprocess
import tempfile
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"


def main():
    mine = " ".join((JAVA / "TvV17MineScreen.java").read_text("utf8").split())
    home = (JAVA / "HomeDock.java").read_text("utf8")
    settings = (JAVA / "SettingsScreen.java").read_text("utf8")
    playback = "".join((JAVA / "PlaybackController.java").read_text("utf8").split())
    assert playback.index("TvCloudShareResolver.isActiveLeaseUrl(ep.url)") < playback.index(
        "TvWebsiteDriveAccess.player(a,targetSite,targetFlag,targetId)")
    assert 'driveEntries == 0 ? null' in mine and 'action != null' in mine
    assert 'TvPersonalDrives.show(a)' in mine and 'TvPersonalDrives.show(a)' in home
    assert 'AccountPanel.show(' not in mine + home
    assert 'AccountPanel.show(' in settings and 'AlistAccounts.openManager(' in settings
    with tempfile.TemporaryDirectory(prefix="tv-personal-drives-") as tmp:
        work = Path(tmp)
        cp = compile_real_android_sources(work / "classes", work, [
            ROOT / "android-tv/tests/TvPersonalDrivesChecks.java"])
        subprocess.run([
            resolve_jdk_bin() / ("java" + SUFFIX), "-Dfile.encoding=UTF-8",
            "-cp", os.pathsep.join(map(str, cp)), "com.cloud.movie.tv.TvPersonalDrivesChecks",
        ], cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
