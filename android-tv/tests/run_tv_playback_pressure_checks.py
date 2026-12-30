"""CT-115/134. Replay TV events, queued recovery, and a blocked codec probe."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from run_tv_playback_ui_checks import ROOT, SRC, between, method, probe
from run_tv_traffic_io_checks import STUBS


def sources(read):
    def java(name):
        return read(SRC / (name + ".java"))

    movie, chrome, controls, hardware = map(java, ("MoviePlayer", "PlayerChrome", "PlaybackControls",
                                                 "TvHardwareCapability"))
    # Use CT-92's view doubles and actual listener/clock methods. Connect the real
    # onPlaybackStateChanged and network counter to CT-95's worker and UI queue.
    host = probe(read).split("    static void clocks(int api)")[0] + "}\n"
    template = Path(__file__).with_name("TvPlaybackPressureProbe.java.in").read_text("utf8")
    player, cases = template.split("// CASES")
    player += (between(movie, "public void onPlaybackStateChanged(", "@Override")
               + method(movie, "public long networkSpeedBytesPerSec("))
    host = (host.replace("static class MoviePlayer {", "static class MoviePlayer {" + player)
            .replace("static class Episode {", "static class Episode {String url;")
            .replace("static class Controls {", "static class Controls {Cms.Episode resolved;")
            .replace("static class MainActivity extends Activity {", """static class MainActivity extends Activity {
                final TvUidTraffic uidTraffic = new TvUidTraffic(Pressure.worker,
                        new Handler(Looper.getMainLooper()));""")
            .replace("import java.util.*;", "import java.util.*; import android.os.Handler; import android.os.Looper;")
            .replace("loadingSpeedMonitor=new View(),", "loadingSpeedText=new View(),")
            .replace("PlayerChrome(MainActivity a){this.a=a;", """NetworkSpeedMonitor loadingSpeedMonitor;
        PlayerChrome(MainActivity a){this.a=a;""" + between(chrome, "loadingSpeedMonitor =", "loadingPill.addOnAttach")))
    # Probe calls count hardware reports. Execute the original binding and the
    # locked-switch branch, including any forced preference write.
    binding = between(controls, "timeline = new SeekBar(a);", 'timeline.setTag("timeline");').split(";", 1)[1]
    if "void bindSeekPreview(" in controls:
        pc = java("PlaybackController")
        init = between(pc, "private static final ThreadPoolExecutor PLAYER_INIT =",
                       "private static void postPlayerHandoff(").replace("MainActivity", "Context")
        binding += (between(pc, "final boolean tvDevice = a.isTvDevice();", "\n")
                    + between(pc[pc.index("final boolean tvDevice = a.isTvDevice();"):], "submitPlayerInit(", "MoviePlayer candidate =")
                    + between(pc, "final TvHardwareCapability.Gate preview =", "Map<String, String> mediaHeaders =")
                    .replace("mpvCancelled", "a")
                    + "Handler.ui.add(() -> " + between(pc, "controls.bindSeekPreview(", ";") + "); });")
        cases = (cases.replace("// PLAYER_INIT", init + method(controls, "void bindSeekPreview("))
                 .replace("// SHUTDOWN", "PLAYER_INIT.shutdownNow();"))
    else:
        cases = cases[:cases.index("    static void blockedCodec(")] + cases[cases.index("    static void menu("):]
        cases = cases.replace("blockedCodec();", "")
    cases = (cases.replace("// POOL", method(java("MainActivity"), "private static ThreadPoolExecutor boundedTvPool("))
             .replace("// BIND", binding)
             .replace("// MORE", between(controls, "TvHardwareCapability.Report moreHwReport =", "uiItems.add("))
             .replace("// GATES", method(hardware, "static Gate gateFor(")
                      + method(hardware, "static boolean isGateUnlocked(")
                      + method(hardware, "static boolean isEffectiveEnabled(")
                      + (method(hardware, "static boolean enforceGate(") if "boolean enforceGate(" in hardware else "")))
    files = dict(STUBS, Probe=host, Pressure=cases)
    # Share one synthetic monotonic clock across the listener and worker.
    files["TvUidTraffic"] = java("TvUidTraffic").replace(
        "import android.os.SystemClock;", "import com.cloud.movie.tv.Probe.SystemClock;")
    files["android/os/Process"] = STUBS["android/os/Process"].rsplit("}", 1)[0] + """
        public static final int THREAD_PRIORITY_BACKGROUND = 10;
        public static void setThreadPriority(int priority) {}
    }"""
    files["NetworkSpeedMonitor"] = java("NetworkSpeedMonitor").replace(
        "import java.util.Locale;", "import java.util.Locale; import com.cloud.movie.tv.Probe.*;")
    for name in ("PlaybackOutputState", "TvMarkerTailGate", "WatchSpecs"):
        files[name] = java(name)
    return files


def run(ref=None, pre_ct115=False):
    def read(path):
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"], cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    print(ref or "working tree", flush=True)
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct115-") as tmp:
        files = []
        for name, body in sources(read).items():
            file = Path(tmp) / (name + ".java")
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(body, encoding="utf8")
            files.append(file)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", tmp, *files], check=True, cwd=ROOT)
        subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.Pressure", str(pre_ct115),
                        str("void bindSeekPreview(" in read(SRC / "PlaybackControls.java"))], check=True,
                       cwd=ROOT, timeout=40)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="also run against the pre-CT115 baseline (7051be7e)")
    parser.add_argument("--compare-preview-ref", help="also run against pre-CT134 (f6635013)")
    args = parser.parse_args()
    if args.compare_ref:
        run(args.compare_ref, pre_ct115=True)
    if args.compare_preview_ref:
        run(args.compare_preview_ref)
    run()
