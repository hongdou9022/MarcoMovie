"""AL14 host paths for the two separately compiled CloudTV applications."""
from pathlib import Path
import os


ROOT = Path(__file__).resolve().parents[3]
PACKAGES = {"mobile": "com.cloud.movie", "tv": "com.cloud.movie.tv"}


def evidence(name):
    folder = ROOT / "build" / "ct28"
    folder.mkdir(exist_ok=True, parents=True)
    return folder / name


class AndroidProject:
    def __init__(self, edition):
        self.edition = edition
        self.package = PACKAGES[edition]
        self.root = ROOT / ("android-" + edition)
        self.path = Path(*self.package.split("."))
        self.source = self.root / "src/main/java" / self.path
        self.classes = self.root / "build/classes"
        self.json = self.root / "tests/lib/json-20240303.jar"
        if not self.source.is_dir() or not self.json.is_file():
            raise SystemExit(f"Missing {self.source} or {self.json}")

    def classpath(self, work):
        cms = self.classes / self.path / "Cms.class"
        if not cms.is_file():
            raise SystemExit(f"Missing {cms}. Compile android-{self.edition} first.")
        env = "MARCOMOVIE_ANDROID_JAR" if self.edition == "mobile" else "MARCOMOVIE_TV_ANDROID_JAR"
        fallback = ROOT / "tools" / ("android-35" if self.edition == "mobile" else "android-36") / "android.jar"
        # The Android jar only contains JSON stubs. Use the host implementation first.
        jars = sorted((self.root / "build/aar").glob("*/classes.jar"))
        if not jars:
            jars = sorted((self.root / "build/test-dep-classes").glob("*.jar"))
        return os.pathsep.join(map(str, [work, self.json, self.classes, *jars, os.environ.get(env, fallback)]))
