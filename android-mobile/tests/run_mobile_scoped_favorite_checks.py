"""Exercise the mobile selector with the real Favorites persistence format after compiling the app."""
import os
import subprocess
import tempfile
from pathlib import Path

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/pilipala/marcomovie"
sdk = Path(os.environ.get("MARCOMOVIE_ANDROID_JAR", tests.parents[1] / "tools/android-35/android.jar"))
classes = tests.parent / "build/classes"
if not (classes / "com/pilipala/marcomovie/MainActivity.class").is_file():
    raise SystemExit("Compile Android mobile first")
cp = os.pathsep.join(map(str, [tests / "lib/json-20240303.jar", classes, sdk]))
with tempfile.TemporaryDirectory(prefix="mobile-scoped-favorite-") as out:
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", out,
                    str(src / "MobileFavoriteScope.java"), str(src / "MobileSourceRules.java"),
                    str(src / "Favorites.java"), str(tests / "MobileScopedFavoriteChecks.java")], check=True)
    subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", out + os.pathsep + cp,
                    "com.pilipala.marcomovie.MobileScopedFavoriteChecks"], check=True)
