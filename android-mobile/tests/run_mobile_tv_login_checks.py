"""Run TV login over loopback TLS with fresh keys, a fake website session and no device."""
from pathlib import Path
import os
import subprocess
import tempfile

TEST = Path(__file__).resolve().parent
ROOT = TEST.parents[1]
MOBILE = ROOT / "android-mobile/src/main/java/com/cloud/movie"
TV = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
SDK = Path(os.environ.get("MARCOMOVIE_ANDROID_JAR", ROOT / "tools/android-35/android.jar"))
CP = os.pathsep.join(map(str, (TEST / "lib/json-20240303.jar", SDK)))
JDK = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")


def tool(name):
    return str(Path(JDK) / "bin" / (name + (".exe" if os.name == "nt" else ""))) if JDK else name


sources = [MOBILE / (name + ".java") for name in
           ("MobileMarcoClient", "MobileMarcoCodec", "MobileAccountOrigin", "MobileTvCloud")]
sources += [TV / "MarcoRemoteCodec.java", TV / "MarcoRemoteCert.java",
            TEST / "MobileTvLoginPeer.java", TEST / "MobileTvLoginChecks.java"]
with tempfile.TemporaryDirectory(prefix="mobile-tv-login-") as out:
    subprocess.run([tool("javac"), "-encoding", "UTF-8", "--release", "8", "-cp", CP,
                    "-d", out, *map(str, sources)], check=True)
    subprocess.run([tool("java"), "-Dfile.encoding=UTF-8", "-cp", out + os.pathsep + CP,
                    "com.cloud.movie.MobileTvLoginChecks"], timeout=40, check=True)
