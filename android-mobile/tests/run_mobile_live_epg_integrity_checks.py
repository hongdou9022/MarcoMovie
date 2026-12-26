"""CT-47 XMLTV integrity checks; only short-lived loopback fixtures are contacted."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import os
import subprocess
import tempfile
import threading

from android_compile_support import SUFFIX, resolve_jdk_bin
from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
GOOD = (
    '<tv><programme start="20261119190000 +0800" stop="20261119193000 +0800" '
    'channel="c1"><title>新闻联播</title></programme></tv>'
).encode("utf-8")
HITS = {}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def do_GET(self):
        HITS[self.path] = HITS.get(self.path, 0) + 1
        hit = HITS[self.path]
        raw = GOOD
        if (self.path == "/recover" and hit == 1) or (self.path == "/expired" and hit == 2):
            raw = GOOD[:-5]
        self.send_response(206 if self.path == "/partial" else 200)
        if self.path == "/range":
            self.send_header("Content-Range", f"bytes 0-{len(raw) - 1}/{len(raw) + 7}")
        self.send_header("Content-Type", "application/xml; charset=utf-8")
        self.send_header("Content-Length", str(len(raw) + (17 if self.path == "/short" else 0)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(raw)
        self.wfile.flush()
        self.close_connection = True


def main():
    temp_root = ROOT / "android-mobile/build/test-temp"
    temp_root.mkdir(parents=True, exist_ok=True)
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        with tempfile.TemporaryDirectory(prefix="ct47-epg-", dir=temp_root) as tmp:
            classes = Path(tmp) / "classes"
            classes.mkdir()
            jar = ensure_json_jar()
            source_paths = [
                "shared/java/com/pilipala/source/Json.java",
                "shared/java/com/pilipala/source/Warehouse.java",
                "android-mobile/src/main/java/com/cloud/movie/MobileEmbyLibrary.java",
                "android-mobile/src/main/java/com/cloud/movie/Cms.java",
                "android-mobile/src/main/java/com/cloud/movie/RequestScope.java",
                "android-mobile/src/main/java/com/cloud/movie/LiveQualityPolicy.java",
                "android-mobile/src/main/java/com/cloud/movie/LiveCatalog.java",
                "android-mobile/src/main/java/com/cloud/movie/LiveEpgService.java",
                "android-mobile/src/main/java/com/cloud/movie/ProxyAddress.java",
                "android-mobile/tests/MobileLiveEpgIntegrityChecks.java",
            ]
            jdk = resolve_jdk_bin()
            subprocess.run([
                str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                "-Xlint:-options", "-cp", str(jar), "-d", str(classes),
                *[str(ROOT / path) for path in source_paths],
            ], cwd=ROOT, check=True)
            subprocess.run([
                str(jdk / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
                os.pathsep.join((str(classes), str(jar))), "com.cloud.movie.MobileLiveEpgIntegrityChecks",
                f"http://127.0.0.1:{server.server_port}/",
            ], cwd=ROOT, check=True)
            if HITS.get("/recover") != 2:
                raise AssertionError("background cooldown should avoid another HTTP request")
            print("PASS fixture confirms one failure and one explicit recovery request")
            if HITS.get("/dtd", 0) or HITS.get("/entity", 0):
                raise AssertionError("XML parsing must not request external DTDs or entities")
            print("PASS fixture confirms no external XML resource request")
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)


if __name__ == "__main__":
    main()
