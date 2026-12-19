"""Run this edition's production snapshot parser against the Web contract fixtures."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

tests = Path(__file__).resolve().parent
source = tests.parent / "src/main/java/com/pilipala/marcomovie"
jar = tests / "lib/json-20240303.jar"
if hashlib.sha256(jar.read_bytes()).hexdigest() != "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed":
    raise RuntimeError("JSON dependency digest mismatch")
jdk = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")
java = str(Path(jdk) / "bin/java") if jdk else "java"
with tempfile.TemporaryDirectory() as out:
    subprocess.run([java + "c", "-encoding", "UTF-8", "--release", "8", "-cp", jar,
                    "-d", out, source / "CloudTvSnapshot.java", tests / "CloudTvSnapshotChecks.java"], check=True)
    subprocess.run([java, "-cp", out + os.pathsep + str(jar),
                    "com.pilipala.marcomovie.CloudTvSnapshotChecks",
                    tests.parents[1] / "web/contracts/fixtures"], check=True)
