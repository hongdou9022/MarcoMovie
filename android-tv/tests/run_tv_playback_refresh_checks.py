"""CT-134. Count TV speed and stream label work with a deterministic playback clock."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from run_tv_playback_ui_checks import ROOT, SRC, method


def run(ref=None):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    controls, history, watch, specs = map(read, ("PlaybackControls", "HistoryResumeMatcher",
                                                 "WatchStreamInfo", "WatchSpecs"))
    host = Path(__file__).with_name("TvPlaybackRefreshChecks.java.in").read_text("utf8")
    # Only instrument pure formatter entries in the temporary copies.
    clean = method(history, "static String cleanSearchTitle(").replace("{", "{ cleans++;", 1)
    summary = method(specs, "static String summary(")
    specs = specs.replace(summary, summary.replace("{", "{ TvPlaybackRefreshChecks.formats++;", 1))
    host = (host.replace("// CLEAN", clean)
            .replace("// SESSION", method(controls, "static final class TvDramaSpeedSession"))
            .replace("// SPEED", method(controls, "float effectivePlaybackSpeed("))
            .replace("// HEADER", method(controls, "private void updateWatchHeader("))
            .replace("// WATCH", "static " + watch[watch.index("final class WatchStreamInfo"):]))
    print(ref or "working tree", flush=True)
    with tempfile.TemporaryDirectory(dir=ROOT, prefix="tv-refresh-") as tmp:
        files = []
        for name, source in (("WatchSpecs", specs), ("TvPlaybackRefreshChecks", host)):
            path = Path(tmp) / (name + ".java")
            path.write_text(source, encoding="utf8")
            files.append(path)
        subprocess.run(["javac", "-encoding", "UTF-8", "--release", "8", "-d", tmp, *files], check=True)
        subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.TvPlaybackRefreshChecks",
                        str(bool(ref))], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="also check the pre-fix cost and behavior at 657826bc")
    args = parser.parse_args()
    if args.compare_ref:
        run(args.compare_ref)
    run()
