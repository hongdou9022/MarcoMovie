"""CT41 offline production-code replay; optional Git baseline uses the identical Java harness.

No HTTP, Android device, external plugin, dependency download or official APK build is used.
"""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
TESTS = Path(__file__).resolve().parent
SOURCES = Path("android-mobile/src/main/java/com/cloud/movie")


def java_tool(name: str) -> str:
    jdk = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")
    if jdk:
        return str(Path(jdk) / "bin" / (name + (".exe" if os.name == "nt" else "")))
    return shutil.which(name) or name


def replay(ref: str | None = None) -> list[dict]:
    build = ROOT / "android-mobile/build/ct41-check"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="run-", dir=build) as output:
        folder = Path(output)
        source_paths = []
        for filename in ("DanmuProvider.java", "DanmuSegmentCache.java"):
            target = folder / filename
            if ref:
                result = subprocess.run(
                    ["git", "-C", str(ROOT), "show", f"{ref}:{(SOURCES / filename).as_posix()}"],
                    check=True, capture_output=True,
                )
                target.write_bytes(result.stdout)
            else:
                shutil.copyfile(ROOT / SOURCES / filename, target)
            source_paths.append(target)
        subprocess.run(
            [java_tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
             "-Xlint:-options", "-d", str(folder), *map(str, source_paths),
             str(TESTS / "MobileDanmuCt41Checks.java")],
            cwd=ROOT, check=True, timeout=60,
        )
        result = subprocess.run(
            [java_tool("java"), "-Dfile.encoding=UTF-8", "-cp", str(folder),
             "com.cloud.movie.MobileDanmuCt41Checks", *( ["--baseline"] if ref else [])],
            cwd=ROOT, capture_output=True, text=True,
            encoding="utf-8", errors="replace", timeout=60,
        )
        print(f"CT41_SOURCE {ref or 'working-tree'}")
        print(result.stdout, end="")
        if result.stderr:
            print(result.stderr, end="")
        result.check_returncode()
        return [json.loads(line.removeprefix("CT41_METRIC ")) for line in result.stdout.splitlines()
                if line.startswith("CT41_METRIC ")]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="Compile the Git ref in a temporary folder for metrics only")
    parser.add_argument("--compile-android", action="store_true",
                        help="Also compile all current mobile Java sources; does not build an APK")
    parser.add_argument("--output", type=Path, help="Optional JSON evidence file")
    args = parser.parse_args()
    if args.compile_android:
        from android_compile_support import compile_real_android_sources

        build = ROOT / "android-mobile/build/ct41-check"
        build.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="android-", dir=build) as output:
            folder = Path(output)
            compile_real_android_sources(folder / "classes", folder, [])
        print("PASS CT41 MOBILE complete Android Java source compilation (no APK)", flush=True)
    evidence = {"controlled": True, "deviceMeasurement": False, "current": replay()}
    if args.compare_ref:
        ref = subprocess.run(
            ["git", "-C", str(ROOT), "rev-parse", "--verify", f"{args.compare_ref}^{{commit}}"],
            check=True, capture_output=True, text=True, timeout=15,
        ).stdout.strip()
        evidence["baselineRef"] = ref
        evidence["baseline"] = replay(ref)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
