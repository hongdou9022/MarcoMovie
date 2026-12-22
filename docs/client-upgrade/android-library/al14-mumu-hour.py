"""Read-only MuMu checks for the two dedicated AL14 synthetic players."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from io import BytesIO
from pathlib import Path
import argparse
import json
import re
import subprocess
import time

from PIL import Image, ImageChops, ImageStat

SERIALS = {"mobile": "127.0.0.1:16448", "tv": "127.0.0.1:16480"}


def sample(kind, start):
    package = "local.al14.grid." + kind
    def adb(*args):
        return subprocess.check_output(
            ["adb", "-s", SERIALS[kind], *args],
            stderr=subprocess.DEVNULL, timeout=6)

    def shell(*args):
        return adb("shell", *args).decode("utf8", "replace")

    def focused():
        return any(re.search(r"\s" + re.escape(package) + "/", line)
                   for line in shell("dumpsys", "window").splitlines()
                   if "mCurrentFocus=" in line)

    def frame():
        if not focused():
            raise PermissionError
        raw = adb("exec-out", "screencap", "-p")
        if not focused():
            raise PermissionError
        with Image.open(BytesIO(raw)) as img:
            w, h = img.size
            return img.crop((w//8, h//8, 7*w//8, 7*h//8)).convert("L").resize(
                (240, 135), Image.Resampling.BOX)

    out = {"elapsed": round(time.monotonic()-start, 3), "ok": False}
    try:
        out["foreground"] = focused()
        if not out["foreground"]:
            return out
        pid = int(shell("pidof", package).strip())
        out["pid"] = pid
        out["audio"] = any(f"/{pid} " in s and "state:started" in s
                           for s in shell("dumpsys", "audio").splitlines())
        out["frameStart"] = round(time.monotonic()-start, 3)
        a = frame()
        time.sleep(.65)
        b = frame()
        out["frameEnd"] = round(time.monotonic()-start, 3)
        stats = [ImageStat.Stat(x) for x in (a, b)]
        out["mean"] = [round(s.mean[0], 2) for s in stats]
        out["stddev"] = [round(s.stddev[0], 2) for s in stats]
        diff = ImageChops.difference(a, b)
        out["mad"] = round(ImageStat.Stat(diff).mean[0], 4)
        out["changedFraction"] = round(sum(diff.histogram()[9:]) / (a.width*a.height), 6)
        out["motion"] = (min(out["mean"]) > 8 and min(out["stddev"]) > 5
                         and out["changedFraction"] >= .001)
        out["ok"] = out["audio"] and out["motion"]
    except Exception as exc:
        out["error"] = type(exc).__name__
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--once", action="store_true", help="Single round to stdout, no file")
    parser.add_argument("--label", default="hour", help="Name for this run in the local QA directory")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z0-9-]{1,48}", args.label):
        parser.error("Expected a lowercase run name")
    path = Path(__file__).resolve().parents[3] / "build/al14-lab" / (args.label + ".jsonl")
    with ThreadPoolExecutor(max_workers=2) as pool:
        start = time.monotonic()
        def take(i):
            row = {"minute": i, "utc": datetime.now(timezone.utc).isoformat(),
                   "elapsed": round(time.monotonic() - start, 3)}
            futures = {k: pool.submit(sample, k, start) for k in SERIALS}
            row.update({k: f.result() for k, f in futures.items()})
            return json.dumps(row, separators=(",", ":"))
        if args.once:
            print(take(0))
            return
        with path.open("x", encoding="utf8") as fp:
            print(take(0), file=fp, flush=True)
            # Anchor after both initial captures so each endpoint spans a full hour.
            anchor = time.monotonic()
            for i in range(1, 61):
                target = anchor + i*60
                while (delay := target - time.monotonic()) > 0:
                    time.sleep(delay)
                print(take(i), file=fp, flush=True)


if __name__ == "__main__":
    main()
