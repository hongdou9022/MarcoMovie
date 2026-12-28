"""Exercise the TV provider policy and actual category focus callback with JVM fakes."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin
from run_tv_legacy_preferences_checks import SRC, method


def run():
    compat = (SRC / "TvWebViewCompat.java").read_text("utf8")
    home = (SRC / "HomeScreen.java").read_text("utf8")
    for name in ("WebResolver", "WebViewJsEngine", "CatPawSettings"):
        source = (SRC / (name + ".java")).read_text("utf8")
        assert "TvWebViewCompat.create(" in source and "TvWebViewCompat.destroy(" in source
        assert "new WebView(" not in source
    assert ".commit(" not in compat and "getSharedPreferences(" not in compat
    probe = Path(__file__).with_name("TvWebViewTabProbe.java.in").read_text("utf8")
    signatures = ("static final class Snapshot", "static final class State",
                  "static long categoryFocusDebounceMs(", "void addTab(")
    probe = probe.replace("// HOME", "\n".join(method(home, key) for key in signatures))
    probe = probe.replace("// COMPAT", compat[compat.index("final class TvWebViewCompat"):])
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-webview-tab-") as directory:
        target = Path(directory) / "TvWebViewTabProbe.java"
        target.write_text(probe, encoding="utf8")
        subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "--release", "8",
                        "-d", directory, target], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", directory, "TvWebViewTabProbe"],
                       check=True, timeout=15)


if __name__ == "__main__":
    run()
