"""Compile Mobile CMS without Android tooling. All name lookups stay inside the fixture."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import os
import subprocess

TEST = Path(__file__).resolve().parent
ROOT = TEST.parents[1]
SRC = ROOT / "android-mobile/src/main/java/com/cloud/movie"
JDK = Path(os.environ.get("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"


def main():
    jar = TEST / "lib/json-20240303.jar"
    if sha256(jar.read_bytes()).hexdigest() != "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed":
        raise RuntimeError("Mobile JSON library digest mismatch")
    with TemporaryDirectory(dir=ROOT) as temp:
        hosts = Path(temp) / "hosts"
        hosts.write_text("127.0.0.1 cert.mobile.test localhost\n", encoding="ascii")
        store = Path(temp) / "server.p12"
        subprocess.run([JDK / "keytool", "-genkeypair", "-alias", "mobile", "-keyalg", "RSA",
                        "-keystore", store, "-storetype", "PKCS12", "-storepass", "fixture-only",
                        "-dname", "CN=cert.mobile.test", "-ext", "SAN=dns:cert.mobile.test",
                        "-validity", "2", "-noprompt"], check=True)
        shared = ROOT / "shared/java/com/pilipala/source"
        subprocess.run([JDK / "javac", "-encoding", "UTF-8", "--release", "8",
                        "-cp", jar, "-d", temp, SRC / "Cms.java", SRC / "ProxyAddress.java",
                        SRC / "RequestScope.java", shared / "Json.java", shared / "Warehouse.java",
                        TEST / "MobileResolverChecks.java"], check=True)
        subprocess.run([JDK / "java", f"-Djdk.net.hosts.file={hosts}", "-cp",
                        temp + os.pathsep + str(jar), "com.cloud.movie.MobileResolverChecks",
                        store], check=True, timeout=35)


if __name__ == "__main__":
    main()
