"""Run the mobile client against the actual TV server on a loopback TLS socket."""
from pathlib import Path
import os
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[2]
MOBILE = ROOT / "android-mobile/src/main/java/com/cloud/movie"
TV = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
TEST = ROOT / "android-mobile/tests"
OUT = ROOT / "android-mobile/build/mobile-marco-checks"
OUT.mkdir(parents=True, exist_ok=True)
java_home = os.environ.get("JAVA_HOME") or os.environ.get("MARCOMOVIE_JDK")
suffix = ".exe" if os.name == "nt" else ""


def tool(name):
    if java_home:
        return str(Path(java_home) / "bin" / (name + suffix))
    return shutil.which(name) or name


sources = [MOBILE / "MobileMarcoCodec.java", MOBILE / "MobileMarcoClient.java", MOBILE / "MobileAccountOrigin.java"]
sources += [TV / f"{name}.java" for name in
            ("MarcoRemoteCodec", "MarcoRemoteCert", "MarcoRemoteServer", "MarcoRemoteMovieModel")]
sources += [TEST / "MobileMarcoTvHarness.java", TEST / "MobileMarcoClientChecks.java"]
subprocess.run([tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                "-Xlint:-options", "-d", str(OUT), *map(str, sources)], cwd=ROOT, check=True)
subprocess.run([tool("java"), "-Dfile.encoding=UTF-8", "-cp", str(OUT),
                "com.cloud.movie.MobileMarcoClientChecks"], cwd=ROOT, check=True)
