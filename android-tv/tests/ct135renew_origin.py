"""Per-run VOD origin. No external media, forwarding, directory serving or request-header logging."""
import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import threading
import time

BUILD = Path(__file__).resolve().parents[1] / "build"
PORT, FAILED, COUNT = 18135, 62, 90


def fixture(directory):
    ffmpeg = os.environ.get("FFMPEG") or "ffmpeg"
    cmd = [ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-xerror", "-filter_threads", "1"]
    subprocess.run(cmd + [
        "-f", "lavfi", "-i", "testsrc=size=320x180:rate=12", "-f", "lavfi", "-i",
        "anullsrc=r=48000:cl=stereo", "-t", "180", "-c:v", "libx264", "-preset", "ultrafast",
        "-threads:v", "1", "-profile:v", "baseline", "-pix_fmt", "yuv420p", "-g", "24",
        "-keyint_min", "24", "-sc_threshold", "0", "-c:a", "aac", "-b:a", "32k", "-threads:a", "1",
        "-f", "hls", "-hls_time", "2", "-hls_list_size", "0", "-hls_playlist_type", "vod",
        "-hls_segment_filename", "%03d.ts", "index.m3u8"], cwd=directory, check=True, timeout=60)
    lines = (directory / "index.m3u8").read_text(encoding="ascii").splitlines()
    if ([x for x in lines if not x.startswith("#")] != [f"{n:03}.ts" for n in range(COUNT)]
            or lines.count("#EXTINF:2.000000,") != COUNT or lines[-1] != "#EXT-X-ENDLIST"):
        raise ValueError("expected 90 two-second VOD segments")
    segments = [(directory / f"{n:03}.ts").read_bytes() for n in range(COUNT)]
    if any(len(s) < 564 or len(s) % 188 or set(s[::188]) != {0x47} for s in segments):
        raise ValueError("bad transport stream alignment")
    subprocess.run(cmd + ["-protocol_whitelist", "file", "-threads", "1", "-i", "index.m3u8",
                          "-map", "0:v", "-map", "0:a", "-threads", "1", "-f", "null", "-"],
                   cwd=directory, check=True, timeout=60)
    lists = {key: ("\n".join(x if x.startswith("#") else key + "/" + x for x in lines)
                   + "\n").encode("ascii") for key in ("old", "new")}
    print(f"PASS decoded test card + silence segments={COUNT} seconds=180 bytes={sum(map(len, segments))}",
          flush=True)
    return lists, segments


class Origin(ThreadingHTTPServer):
    def __init__(self, media, run, status, port=0):
        if not re.fullmatch("[0-9a-f]{8}", run) or status not in (403, 404):
            raise ValueError("invalid run or status")
        self.prefix = f"/{run}/{status}/"
        self.lists, self.segments = media
        self.state = dict(run=run, status=status, oldLists=0, newLists=0, failed=0,
                          firstOld=-1, firstNew=-1, recoveredBytes=0)
        self.lock = threading.Lock()
        self.started = time.monotonic()
        super().__init__(("127.0.0.1", port), Handler)

    def serve(self, path, get, requested):
        p = self.state
        if not path.startswith(self.prefix):
            return 404, b"", "unknown", ""
        route = path[len(self.prefix):]
        if route == "proof":
            return 200, json.dumps(p).encode("ascii"), "proof", ""
        if route == "index.m3u8":
            key = "new" if p["failed"] else "old"
            if get:
                p[key + "Lists"] += 1
            return 200, self.lists[key], key + "_list", ""
        parsed = re.fullmatch(r"(old|new)/([0-9]{3})\.ts", route)
        if not parsed:
            return 404, b"", "unknown", ""
        key, index = parsed[1], int(parsed[2])
        if index >= COUNT or p[key + "Lists"] == 0:
            return 409, b"", "unissued", ""
        name = f"{key} index={index} mediaStartMs={index * 2000}"
        if key == "old" and index == FAILED:
            if get:
                p["failed"] += 1
            return p["status"], b"", name, ""
        data = self.segments[index]
        total = len(data)
        content_range = ""
        if requested is not None:
            match = re.fullmatch(r"bytes=([0-9]{1,10})-([0-9]{0,10})", requested)
            if not match or int(match[1]) >= total or (match[2] and int(match[2]) < int(match[1])):
                return 416, b"", name, f"bytes */{total}"
            first = int(match[1])
            last = min(total - 1, int(match[2] or total))
            data = data[first:last + 1]
            content_range = f"bytes {first}-{last}/{total}"
        if get:
            field = "first" + key.title()
            if p[field] == -1:
                p[field] = index
            if key == "new" and index == FAILED and len(data) == total:
                p["recoveredBytes"] = total
        return 206 if content_range else 200, data, name, content_range


class Handler(BaseHTTPRequestHandler):
    timeout = 5

    def log_message(self, *args):
        pass  # Never echo arbitrary paths, query strings, cookies or authorization headers.

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        origin = self.server
        get = self.command == "GET"
        requested = self.headers.get("Range")
        request = requested or "none"
        if requested is not None and not re.fullmatch(r"bytes=[0-9]{1,10}-[0-9]{0,10}", requested):
            request = "invalid"
        with origin.lock:
            status, data, label, span = origin.serve(self.path, get, requested)
            elapsed = int((time.monotonic() - origin.started) * 1000)
            print(f"t={elapsed} {self.command} {label} http={status} request={request} range={span or 'none'}"
                  f" bytes={len(data) if get else 0}", flush=True)
        self.send_response(status)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Type", "application/vnd.apple.mpegurl" if label.endswith("_list")
                         else "application/json" if label == "proof" else "video/mp2t")
        self.send_header("Content-Length", str(len(data)))
        if span:
            self.send_header("Content-Range", span)
        self.end_headers()
        if get:
            self.wfile.write(data)


@contextmanager
def running(media, run, status, port=0):
    with Origin(media, run, status, port) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server
        finally:
            server.shutdown()
            thread.join()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", required=True)
    parser.add_argument("--status", required=True, type=int, choices=[403, 404])
    args = parser.parse_args()
    if not re.fullmatch("[0-9a-f]{8}", args.run):
        parser.error("--run requires eight lowercase hex digits")
    BUILD.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct135renew-vod-") as tmp:
        media = fixture(Path(tmp))
        with running(media, args.run, args.status, PORT) as origin:
            print(f"READY 127.0.0.1:{PORT} run={args.run} status={args.status} lifetime=480s", flush=True)
            try:
                time.sleep(480)
            except KeyboardInterrupt:
                pass
            print("STOP", json.dumps(origin.state), flush=True)


if __name__ == "__main__":
    main()
