"""Offline Android TV resolver tests, with the app's pinned OkHttp and its minimal JVM path."""
from pathlib import Path
import hashlib
import json
import os
import subprocess
import tempfile

TESTS = Path(__file__).resolve().parent
TV = TESTS.parent
ROOT = TV.parent


def classpath():
    names = {"OkHttp", "Okio", "kotlin-stdlib"}
    for manifest in ("dependencies.json", "media-dependencies.json"):
        for item in json.loads((TV / manifest).read_text(encoding="utf-8")):
            if item["name"] in names:
                path = ROOT / "tools/java-dependencies" / item["url"].rsplit("/", 1)[1]
                if hashlib.sha256(path.read_bytes()).hexdigest() != item["sha256"]:
                    raise RuntimeError(f"Invalid dependency {path.name}")
                yield str(path)
                names.remove(item["name"])
    if names:
        raise RuntimeError(f"Unresolved TV dependencies {names}")


def main():
    jdk = Path(os.environ.get("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"
    jar = TESTS / "lib/json-20240303.jar"
    if hashlib.sha256(jar.read_bytes()).hexdigest() != "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed":
        raise RuntimeError("TV JSON library digest mismatch")
    src = TV / "src/main/java/com/cloud/movie/tv"
    shared = ROOT / "shared/java/com/pilipala/source"
    with tempfile.TemporaryDirectory(dir=ROOT) as work:
        minimal = work + os.pathsep + str(jar)
        cp = os.pathsep.join([minimal, *classpath()])
        hosts = Path(work) / "hosts"
        hosts.write_text("127.0.0.1 localhost\n", encoding="ascii")
        subprocess.run([jdk / "javac", "-encoding", "UTF-8", "--release", "8", "-cp", cp,
                        "-d", work, src / "Cms.java", src / "ProxyAddress.java",
                        src / "RequestScope.java", src / "TvDualStackHttp.java",
                        shared / "Json.java", shared / "Warehouse.java",
                        TESTS / "TvResolverChecks.java"], check=True)
        java = [jdk / "java", f"-Djdk.net.hosts.file={hosts}", "-cp"]
        subprocess.run([*java, minimal, "com.cloud.movie.tv.TvConnectTimeout"], check=True, timeout=10)
        store = Path(work) / "tv.p12"
        subprocess.run([jdk / "keytool", "-genkeypair", "-alias", "tv", "-keystore", store,
                        "-storetype", "PKCS12", "-storepass", "fixture-only", "-keyalg", "RSA",
                        "-dname", "CN=tv.test", "-ext", "SAN=dns:tv.test", "-validity", "2",
                        "-noprompt"], check=True)
        subprocess.run([*java, cp, "com.cloud.movie.tv.TvResolverChecks", store],
                       check=True, timeout=35)


if __name__ == "__main__":
    main()
