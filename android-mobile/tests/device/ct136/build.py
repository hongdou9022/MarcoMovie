"""CT-136 mobile. Build a test-only unsigned instrumentation, or check saved am output."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
TESTS = HERE.parents[1]
BUILD = TESTS.parent / "build"
PACKAGE, TARGET = "local.ct136.drawm", "local.al14.mobile"
PROBE = "com.cloud.movie.Draw136"
ASSET = "ct136-drawm.json"
LAYOUTS = ("portrait", "landscape", "tablet", "inline")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def samples():
    shows = json.loads((TESTS / "fixtures/ct136-danmu.json").read_text(encoding="utf8"))
    records = []
    for show in shows:
        for episode in show["episodes"]:
            for sample in episode["samples"]:
                rows = sample["rows"]
                require(all(len(r) == 3 and all(type(v) is int for v in r)
                            and 0 <= r[0] < 60000 and 24 <= r[1] <= 4096 and r[1] % 12 == 0
                            and r[2] in (0, 1) for r in rows), "invalid timing, width or filter flag")
                require(all(a[0] <= b[0] for a, b in zip(rows, rows[1:])), "unsorted fixture")
                records.append([sample["minute"], rows])
    require([x[0] for x in records] == [0, 0, 0, 0, 0, 10, 20, 40, 45, 47]
            and sum(len(x[1]) for x in records) == 2796, "unexpected fixture revision")
    return records


def build(output, classes, records):
    sys.path.insert(0, str(TESTS))
    from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

    def offline(event, _):
        if event in {"urllib.Request", "socket.connect"}:
            raise RuntimeError("CT136 requires the local Android dependency cache")

    sys.addaudithook(offline)
    jdk = resolve_jdk_bin()
    tools = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    platform = Path(os.environ["MARCOMOVIE_ANDROID_JAR"])
    require(platform.is_file(), "missing local Android SDK jar")
    require(output.suffix == ".apk", "use --apk PATH.apk")
    BUILD.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct136-draw-", dir=BUILD) as tmp:
        work = Path(tmp)

        def run(*cmd, read=False):
            result = subprocess.run(cmd, check=True, cwd=work, timeout=180,
                                    stdout=subprocess.PIPE if read else None)
            if read:
                return result.stdout.decode("utf8", "replace")

        java = jdk / ("java" + SUFFIX)
        javac = [jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8",
                 "-target", "8", "-Xlint:-options"]
        check = work / "check"
        probe = work / "probe"
        check.mkdir()
        probe.mkdir()
        run(*javac, "-d", check, HERE / "Draw136Stats.java", HERE / "Draw136StatsChecks.java")
        run(java, "-cp", check, "com.cloud.movie.Draw136StatsChecks")
        if classes is None:
            classes = work / "app"
            compile_real_android_sources(classes, work, [])
        classes = classes.resolve()
        require(classes.exists(), "missing target classes")
        run(*javac, "-cp", os.pathsep.join(map(str, (platform, classes))),
            "-d", probe, HERE / "Draw136.java", HERE / "Draw136Stats.java")
        with zipfile.ZipFile(work / "probe.jar", "w") as jar:
            for item in sorted(probe.rglob("*.class")):
                require(item.name.startswith("Draw136"), "unexpected class")
                jar.write(item, item.relative_to(probe).as_posix())
        run(java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8",
            "--min-api", "23", "--lib", platform, "--classpath", classes,
            "--output", work, "probe.jar")
        manifest = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="{PACKAGE}" android:versionCode="1">
            <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
            <application android:allowBackup="false" android:testOnly="true"/>
            <instrumentation android:name="{PROBE}" android:targetPackage="{TARGET}"/>
        </manifest>"""
        (work / "AndroidManifest.xml").write_text(manifest, encoding="utf8")
        asset = json.dumps(records, separators=(",", ":")).encode("ascii")
        (work / "assets").mkdir()
        (work / "assets" / ASSET).write_bytes(asset)
        aapt = tools / ("aapt2" + SUFFIX)
        align = tools / ("zipalign" + SUFFIX)
        run(aapt, "link", "--manifest", "AndroidManifest.xml", "-I", platform,
            "-A", "assets", "-o", "raw.apk")
        with zipfile.ZipFile(work / "raw.apk", "a") as apk:
            apk.write(work / "classes.dex", "classes.dex")
        run(align, "4", "raw.apk", "unsigned.apk")
        run(align, "-c", "4", "unsigned.apk")
        tree = run(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", "unsigned.apk", read=True)
        require(tree.count("E: instrumentation") == 1 and all(s in tree for s in (PACKAGE, TARGET, PROBE))
                and "uses-permission" not in tree, "unexpected manifest")
        with zipfile.ZipFile(work / "unsigned.apk") as apk:
            require(apk.read("assets/" + ASSET) == asset and set(apk.namelist()) <=
                    {"classes.dex", "AndroidManifest.xml", "resources.arsc", "assets/" + ASSET},
                    "unexpected APK entries")
        dump = run(tools / ("dexdump" + SUFFIX), "classes.dex", read=True)
        defs = re.findall(r"Class descriptor\s*:\s*'([^']+)'", dump)
        require("Lcom/cloud/movie/Draw136;" in defs and all(
            d.startswith("Lcom/cloud/movie/Draw136") and "Checks" not in d for d in defs),
            "unexpected DEX definitions")
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(work / "unsigned.apk", output)
        print(f"UNSIGNED {output} target={TARGET} classes={len(defs)} rows=2796"
              f" sha256={hashlib.sha256(output.read_bytes()).hexdigest()}")


def verify(args, records):
    data = args.verify.read_bytes()
    text = data.decode("utf16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig")
    require("DRAW136 FAIL" not in text and "INSTRUMENTATION_FAILED" not in text
            and re.findall(r"INSTRUMENTATION_CODE:\s*(-?\d+)", text) == ["-1"], "failed or incomplete run")
    layouts = LAYOUTS[:3] if args.layout == "all" else [args.layout]
    sizes = dict(zip(LAYOUTS, ("720x1280", "1280x720", "1536x960", "720x405")))
    require(re.findall(r"DRAW136 MOUNT (\w+) (\d+x\d+)", text) == [(k, sizes[k]) for k in layouts],
            "missing or incorrect display attachment")
    rates = (1, 1.5) if args.rate == "all" else [float(args.rate)]
    ids = range(len(records)) if args.sample == "all" else [int(args.sample)]
    pending = {(layout, i, rate, records[i][0] * 60000 + half * 30000)
               for layout in layouts for i in ids for rate in rates for half in (0, 1)}
    count = len(pending)
    require(re.findall(r"DRAW136 COMPLETE windows=(\d+)", text) == [str(count)], "wrong window count")
    rows = []
    for line in text.splitlines():
        if "DRAW136 WINDOW " not in line:
            continue
        row = json.loads(line.split("DRAW136 WINDOW ", 1)[1])
        key = tuple(row[k] for k in ("layout", "id", "rate", "startMs"))
        require(key in pending, f"duplicate or unexpected {key}")
        pending.remove(key)
        half = row["startMs"] // 30000 % 2
        source = [r for r in records[row["id"]][1] if r[0] // 30000 == half]
        n = len(source)
        hits = sum(r[2] for r in source)
        first = next(r[0] % 30000 for r in source if not r[2])
        require((n, hits, n - hits) == (row["raw"], row["blocked"], row["eligible"]),
                f"fixture mismatch {key}")
        require(row["firstEligibleMs"] == first and row["fontPx"] > 0, f"invalid timing or font {key}")
        require(row["hiddenChecked"] == (args.hidden == "true") and row["stepMs"] == args.stepMs
                and row["early"] == 0 and row["inkIds"] > 0 and row["waterIds"] >= row["peak"] > 0
                and 0 <= row["firstInkMs"] < 30000 and row["firstInkDrawUs"] >= 0
                and 0 <= row["miss"] <= n - hits and 0 <= row["late"] <= n - hits - row["miss"]
                and 0 <= row["spill"] <= n - hits - row["miss"]
                and (half or min(row["prepUs"], row["firstDrawUs"], row["firstPixelUs"]) >= 0),
                f"inconsistent window {key}")
        rows.append(row)
    require(not pending, f"missing {len(pending)} windows")
    for layout in layouts:
        for rate in rates:
            group = [r for r in rows if r["layout"] == layout and r["rate"] == rate]
            print(layout, rate, "windows", len(group),
                  {k: sum(r[k] for r in group) for k in ("eligible", "miss", "late", "spill", "early")})
    if args.csv:
        import csv
        with args.csv.open("w", encoding="utf-8-sig", newline="") as out:
            writer = csv.DictWriter(out, fieldnames=list(rows[0]))
            writer.writeheader()
            writer.writerows(rows)
    print(f"Validated {count} saved DRAW136 windows")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    task = parser.add_mutually_exclusive_group(required=True)
    task.add_argument("--apk", type=Path, help="output aligned unsigned probe APK")
    task.add_argument("--verify", type=Path, help="saved am instrument -w -r output")
    parser.add_argument("--classes", type=Path, help="optional Android mobile classes.jar or classes directory")
    parser.add_argument("--layout", choices=("all", *LAYOUTS), default="all")
    parser.add_argument("--sample", choices=["all", *map(str, range(10))], default="all")
    parser.add_argument("--rate", choices=("all", "1", "1.5"), default="all")
    parser.add_argument("--stepMs", type=int, default=80)
    parser.add_argument("--hidden", choices=("true", "false"), default="true")
    parser.add_argument("--csv", type=Path)
    args = parser.parse_args()
    records = samples()
    if args.apk:
        build(args.apk, args.classes, records)
    else:
        verify(args, records)


if __name__ == "__main__":
    main()
