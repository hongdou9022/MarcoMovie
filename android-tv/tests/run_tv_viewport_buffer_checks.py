"""Drive the production scroll, buffer and danmu callbacks on a deterministic JVM viewport."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"


def method(source, signature):
    start = source.index(signature)
    end = source.index("{", start) + 1
    depth = 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def main():
    scroll = (SRC / "TvScrollView.java").read_text("utf-8")
    buffer = (SRC / "TvExoLoadControl.java").read_text("utf-8")
    danmu = (SRC / "DanmakuView.java").read_text("utf-8")
    fixture = Path(__file__).with_name("TvViewportBufferProbe.java.in").read_text("utf-8")
    assert "selectedBytes = clampToLiveHeadroom(" in buffer
    assert "if (playing) cancelPausedFrame();" in danmu
    fixture = fixture.replace("// BUFFER", method(buffer, "static int clampToLiveHeadroom("))
    fixture = fixture.replace("// SCROLL", "\n".join(method(scroll, key) for key in [
        "static boolean shouldUseViewportCulling(", "static boolean sameRange(",
        "private void updateRange(", "protected void dispatchDraw(",
    ]).replace("android.graphics.Canvas", "Object"))
    fixture = fixture.replace("// DANMU", method(danmu, "private final Runnable pausedFrame") + ";\n" +
        "\n".join(method(danmu, key) for key in [
            "void onSeekSettled(", "private void scheduleFrame(", "private void cancelPausedFrame(",
        ]))
    with tempfile.TemporaryDirectory(prefix="tv-viewport-") as tmp:
        source = Path(tmp) / "TvViewportBufferProbe.java"
        source.write_text(fixture, "utf-8")
        jdk = resolve_jdk_bin()
        subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", source], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", tmp, source.stem], check=True)


if __name__ == "__main__":
    main()
