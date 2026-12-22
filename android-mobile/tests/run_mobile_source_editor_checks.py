"""JVM checks for the mobile v2 source editor, queued revisions and real local projector."""
import os
import subprocess
import tempfile
from pathlib import Path

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/pilipala/marcomovie"
jar = tests / "lib/json-20240303.jar"

with tempfile.TemporaryDirectory(prefix="mobile-source-editor-") as out:
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", str(jar), "-d", out,
                    str(src / "LibraryWire.java"), str(src / "MobileEpisodeScope.java"),
                    str(src / "MobileSourceRules.java"), str(tests / "MobileSourceEditorChecks.java")], check=True)
    subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", out + os.pathsep + str(jar),
                    "com.pilipala.marcomovie.MobileSourceEditorChecks"], check=True)
