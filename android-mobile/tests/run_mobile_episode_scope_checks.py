"""Run mobile routing and old-key guards directly from current sources."""
import os
from pathlib import Path
import subprocess
import tempfile

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/cloud/movie"
jar = tests / "lib/json-20240303.jar"
with tempfile.TemporaryDirectory() as output:
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", jar, "-d", output,
                    src / "LibraryWire.java", src / "MobileEpisodeScope.java",
                    tests / "MobileEpisodeScopeChecks.java"], check=True)
    subprocess.run(["java", "-cp", output + os.pathsep + str(jar),
                    "com.cloud.movie.MobileEpisodeScopeChecks"], check=True)
