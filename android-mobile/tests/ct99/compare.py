"""CT-99 standalone offline comparison. Only reads the two reference source trees."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
MOBILE = HERE.parents[1]
ROOT = MOBILE.parent


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def java_jars():
    # Do not call the download helpers in an offline probe.
    gson = next(d for d in json.loads((MOBILE / "dependencies.json").read_text("utf8"))
                if d["name"] == "Gson")
    deps = {
        MOBILE / "tests/lib/json-20240303.jar":
            "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed",
        ROOT / "tools/java-dependencies" / gson["url"].split("/")[-1]: gson["sha256"],
    }
    for path, expected in deps.items():
        if not path.is_file() or digest(path) != expected:
            raise RuntimeError(f"Missing or unverified local dependency: {path.name}")
    return os.pathsep.join(map(str, deps))


def clip(ffmpeg, out):
    # Same decoded PTS vector for all probes. No player or device clock is involved.
    video = out / "ct99.mp4"
    captions = out / "ct99.srt"
    captions.write_bytes("1\n00:00:00,000 --> 00:00:45,000\n离线校时\n双行字幕\n".encode())
    cmd = [ffmpeg, "-nostdin", "-loglevel", "error", "-threads", "1"]
    subprocess.run([*cmd, "-f", "lavfi", "-i", "testsrc2=s=320x180:r=50:d=45",
                    "-an", "-c:v", "libx264", "-threads", "1", "-preset", "veryfast",
                    "-profile:v", "baseline", "-g", "50", "-pix_fmt", "yuv420p", "-n", video],
                   cwd=out, check=True, timeout=90)
    raw = subprocess.check_output([*cmd, "-i", video, "-fps_mode", "passthrough", "-threads", "1",
                                   "-f", "framehash", "-hash", "sha256", "-"], cwd=out, timeout=90)
    (out / "frames.txt").write_bytes(raw)
    if b"#tb 0: 1/50" not in raw:
        raise ValueError("Unexpected video time base")
    frames = {}
    for line in raw.decode().splitlines():
        if line.startswith("#"):
            continue
        stream, dts, pts, duration, size, sha = map(str.strip, line.split(","))
        if (int(pts), int(duration), int(size)) != (len(frames), 1, 320 * 180 * 3 // 2):
            raise ValueError(line)
        frames[int(pts) * 20] = sha
    if len(frames) != 2250 or len(set(frames.values())) < 2200:
        raise ValueError("Incomplete or static clip")
    seeks = [43000, 31000, 5000]
    anchors = [0, 200, 29980, 30000, *seeks, 44980]
    return dict(mp4=digest(video), srt=digest(captions), pts=list(frames), seeks=seeks,
                anchors={ms: frames[ms] for ms in anchors})


def comments(per_ms):
    # Unique text doubles as a cross-application key, including simultaneous items.
    rows = [(200, 5)]
    if per_ms:
        rows.extend((ms, 1) for ms in range(500, 2000) for _ in range(per_ms))
        rows.extend((i * 1000, 1) for i in range(2, 29))
    else:
        rows.extend((500 + i * 80, 4 if i in (20, 110, 210) else 1) for i in range(358))
    rows.extend([(29980, 4), (30000, 5), (30020, 1), (31000, 1), (32000, 1),
                 (35000, 1), (38000, 1), (42000, 1), (43000, 1), (44000, 1)])
    return [dict(ms=t, mode=m, color={1: 0xffffff, 4: 0x66ccff, 5: 0xffcc00}[m],
                 text=f"校时{i:05d}") for i, (t, m) in enumerate(rows)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--old", type=Path, required=True)
    parser.add_argument("--panda", type=Path, required=True)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    old = args.old.resolve(strict=True) / "app/src/main/java/com/github/tvbox/osc"
    panda = args.panda.resolve(strict=True) / "src"
    jars = java_jars()
    build = MOBILE / "build/ct99"
    build.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(dir=build, prefix="run-"))
    print(out, flush=True)
    sample = clip(args.ffmpeg, out)
    sample.update(views=[[720, 405], [1280, 720]], font=21, travel=6000,
                  area=75, title="离线校时", regular=comments(0), burst=comments(8), dense=comments(20))
    fixture = out / "sample.json"
    fixture.write_bytes(json.dumps(sample, ensure_ascii=False, separators=(",", ":")).encode())

    def run(*command):
        return subprocess.check_output(command, cwd=out, text=True, encoding="utf8", timeout=90)

    src = MOBILE / "src/main/java/com/cloud/movie"
    core = ["DanmuProvider", "DanmuSegmentCache", "MobileDanmuMatch",
            "MobileDanmuProvider", "MobileDanmuTencent"]
    run("javac", "-J-Djava.io.tmpdir=" + str(out), "-proc:none", "-encoding", "UTF-8", "--release", "8", "-cp", jars,
        "-d", out, HERE / "NewProbe.java", *(src / (name + ".java") for name in core))
    java = ["java", "-Dfile.encoding=UTF-8", "-Djava.io.tmpdir=" + str(out),
            "-cp", str(out) + os.pathsep + jars]
    run(*java, HERE / "CompileOld.java", old, HERE / "OldProbe.java")
    probes = {
        "old": [*java, "OldProbe"],
        "panda": ["node", "--permission", f"--allow-fs-read={HERE}", f"--allow-fs-read={panda}",
                  f"--allow-fs-read={fixture}", HERE / "panda.mjs", panda],
        "new": [*java, "com.cloud.movie.NewProbe"],
    }
    results = {"sample": digest(fixture)}
    for name, command in probes.items():
        lines = run(*command, fixture).splitlines()
        results[name] = [json.loads(line) for line in lines]
        by_key = {(r["profile"], r["width"], r["pass"]): r for r in results[name]}
        if len(by_key) != 12 or len(lines) != len(by_key):
            raise ValueError(f"Incomplete probe: {name}")
        for profile in ("regular", "burst", "dense"):
            for width, _ in sample["views"]:
                cold, hot = (by_key[profile, width, phase] for phase in ("cold", "hot"))
                varying = {"pass", "calls", "reads"}
                if cold["first"] != 200 or any(cold.get(k) != hot.get(k)
                                                for k in (cold.keys() | hot.keys()) - varying):
                    raise ValueError(f"{name} inconsistent replay: {cold} / {hot}")
                print(name, cold, flush=True)
    if digest(fixture) != results["sample"]:
        raise ValueError("Input changed during replay")
    (out / "results.json").write_text(json.dumps(results, ensure_ascii=False, indent=2, sort_keys=True), "utf8")
    print("PASS CT99", results["sample"])


if __name__ == "__main__":
    main()
