"""Exercise a TV sign-in bridge with the real phone client on loopback TLS sockets."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
TV = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
MOBILE = ROOT / "android-mobile/src/main/java/com/cloud/movie"
JAVA_HOME = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")


def java_tool(name):
    return str(Path(JAVA_HOME) / "bin" / (name + (".exe" if os.name == "nt" else ""))) if JAVA_HOME else name


sources = [TV / f"{name}.java" for name in
           ("MarcoRemoteCert", "MarcoRemoteCodec", "TvAccountOrigin", "TvLoginBridge")]
sources += [MOBILE / f"{name}.java" for name in
            ("MobileMarcoClient", "MobileMarcoCodec", "MobileAccountOrigin")]
sources.append(Path(__file__).with_name("TvLoginBridgeChecks.java").resolve())
with tempfile.TemporaryDirectory(prefix="tv-login-bridge-") as out:
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-Xlint:-options", "-d", out, *map(str, sources)], cwd=ROOT, check=True)
    subprocess.run([java_tool("java"), "-Dfile.encoding=UTF-8", "-cp", out,
                    "com.cloud.movie.tv.TvLoginBridgeChecks"], cwd=ROOT, check=True, timeout=40)
